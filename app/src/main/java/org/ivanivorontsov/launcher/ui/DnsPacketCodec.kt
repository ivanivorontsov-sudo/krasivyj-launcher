package org.ivanivorontsov.launcher.ui

/** Parsed IPv4 UDP packet addressed to the local DNS proxy. */
internal data class DnsUdpRequest(
    val sourceIp: ByteArray,
    val destinationIp: ByteArray,
    val sourcePort: Int,
    val dnsPayload: ByteArray
)

/**
 * Small, dependency-free IPv4/UDP codec for the DNS-only VPN.
 * It deliberately ignores fragments and non-DNS traffic instead of forwarding arbitrary packets.
 */
internal object DnsPacketCodec {
    fun parseIpv4UdpDns(packet: ByteArray, packetLength: Int): DnsUdpRequest? {
        if (packetLength < 28 || packetLength > packet.size) return null
        if (((packet[0].toInt() ushr 4) and 0x0F) != 4) return null

        val ipHeaderLength = (packet[0].toInt() and 0x0F) * 4
        if (ipHeaderLength < 20 || packetLength < ipHeaderLength + 8) return null

        val ipTotalLength = u16(packet, 2)
        if (ipTotalLength < ipHeaderLength + 8 || ipTotalLength > packetLength) return null

        // Fragmented UDP datagrams need reassembly; never misinterpret a fragment as a DNS query.
        val fragmentFlagsAndOffset = u16(packet, 6)
        if ((fragmentFlagsAndOffset and 0x3FFF) != 0) return null

        if ((packet[9].toInt() and 0xFF) != 17) return null // UDP only.

        val sourcePort = u16(packet, ipHeaderLength)
        val destinationPort = u16(packet, ipHeaderLength + 2)
        if (destinationPort != 53) return null

        val udpLength = u16(packet, ipHeaderLength + 4)
        if (udpLength < 20 || udpLength > ipTotalLength - ipHeaderLength) return null

        val dnsLength = udpLength - 8
        if (dnsLength < 12) return null

        return DnsUdpRequest(
            sourceIp = packet.copyOfRange(12, 16),
            destinationIp = packet.copyOfRange(16, 20),
            sourcePort = sourcePort,
            dnsPayload = packet.copyOfRange(ipHeaderLength + 8, ipHeaderLength + 8 + dnsLength)
        )
    }

    /** Builds a reply from the virtual DNS server back to the original client. */
    fun buildIpv4UdpReply(request: DnsUdpRequest, dnsPayload: ByteArray): ByteArray {
        require(request.sourceIp.size == 4 && request.destinationIp.size == 4)
        require(dnsPayload.size >= 12)
        val udpLength = 8 + dnsPayload.size
        val totalLength = 20 + udpLength
        require(totalLength <= 65_535)

        val packet = ByteArray(totalLength)
        packet[0] = 0x45
        put16(packet, 2, totalLength)
        packet[8] = 64
        packet[9] = 17
        System.arraycopy(request.destinationIp, 0, packet, 12, 4)
        System.arraycopy(request.sourceIp, 0, packet, 16, 4)
        put16(packet, 10, checksum(packet, 0, 20))
        put16(packet, 20, 53)
        put16(packet, 22, request.sourcePort)
        put16(packet, 24, udpLength)
        System.arraycopy(dnsPayload, 0, packet, 28, dnsPayload.size)
        // A zero UDP checksum is valid for IPv4.
        return packet
    }

    /** Produces a syntactically valid SERVFAIL response when both upstreams time out. */
    fun buildServFail(query: ByteArray): ByteArray? {
        if (query.size < 12) return null
        val response = query.copyOf()
        val queryFlags = u16(query, 2)
        // Preserve opcode, RD and CD. Set QR, RA and RCODE=SERVFAIL; clear answer/authority/additional counts.
        val responseFlags = (queryFlags and 0x7910) or 0x8082
        put16(response, 2, responseFlags)
        put16(response, 6, 0)
        put16(response, 8, 0)
        put16(response, 10, 0)
        return response
    }


    /**
     * RST for a TCP segment sent to the virtual DNS server (RFC 793 reset generation):
     * with ACK set the reset takes the peer's ack number as its sequence; otherwise it is RST+ACK acknowledging
     * the segment. Never answers a RST.
     */
    fun buildTcpReset(packet: ByteArray, length: Int): ByteArray? {
        if (length < 40 || length > packet.size) return null
        if (((packet[0].toInt() ushr 4) and 0x0F) != 4) return null
        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || length < ihl + 20 || (packet[9].toInt() and 0xFF) != 6) return null
        val total = u16(packet, 2)
        if (total < ihl + 20 || total > length) return null
        if ((u16(packet, 6) and 0x1FFF) != 0) return null
        val tcpHeader = ((packet[ihl + 12].toInt() and 0xF0) ushr 4) * 4
        if (tcpHeader < 20 || total < ihl + tcpHeader) return null
        val flags = packet[ihl + 13].toInt() and 0xFF
        if ((flags and 0x04) != 0) return null // incoming RST
        val payload = total - ihl - tcpHeader
        val seq = u32(packet, ihl + 4)
        val ack = u32(packet, ihl + 8)
        val hasAck = (flags and 0x10) != 0
        val out = ByteArray(40)
        out[0] = 0x45
        put16(out, 2, 40)
        out[8] = 64
        out[9] = 6
        System.arraycopy(packet, 16, out, 12, 4) // src = original destination
        System.arraycopy(packet, 12, out, 16, 4) // dst = original source
        put16(out, 10, checksum(out, 0, 20))
        put16(out, 20, u16(packet, ihl + 2)) // source port = original destination port
        put16(out, 22, u16(packet, ihl))
        if (hasAck) {
            put32(out, 24, ack)
            out[33] = 0x04 // RST
        } else {
            val consumed = payload + (if ((flags and 0x02) != 0) 1 else 0) + (if ((flags and 0x01) != 0) 1 else 0)
            put32(out, 28, (seq + consumed) and 0xFFFFFFFFL)
            out[33] = 0x14 // RST + ACK
        }
        out[32] = 0x50 // 20-byte header
        val sum = tcpChecksum(out)
        put16(out, 36, sum)
        return out
    }

    private fun tcpChecksum(p: ByteArray): Int {
        // Pseudo-header (src, dst, zero, proto, tcp length) + 20-byte TCP header.
        val pseudo = ByteArray(12 + 20)
        System.arraycopy(p, 12, pseudo, 0, 8)
        pseudo[9] = 6
        put16(pseudo, 10, 20)
        System.arraycopy(p, 20, pseudo, 12, 20)
        pseudo[12 + 16] = 0; pseudo[12 + 17] = 0
        val r = checksum(pseudo, 0, pseudo.size)
        return r
    }

    internal fun u32(bytes: ByteArray, offset: Int): Long =
        (u16(bytes, offset).toLong() shl 16) or u16(bytes, offset + 2).toLong()

    private fun put32(bytes: ByteArray, offset: Int, value: Long) {
        put16(bytes, offset, ((value ushr 16) and 0xFFFF).toInt())
        put16(bytes, offset + 2, (value and 0xFFFF).toInt())
    }

    internal fun u16(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private fun put16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 8).toByte()
        bytes[offset + 1] = value.toByte()
    }

    private fun checksum(bytes: ByteArray, offset: Int, length: Int): Int {
        var sum = 0
        var index = offset
        while (index < offset + length) {
            val high = (bytes[index].toInt() and 0xFF) shl 8
            val low = if (index + 1 < offset + length) bytes[index + 1].toInt() and 0xFF else 0
            sum += high or low
            index += 2
        }
        while ((sum ushr 16) != 0) sum = (sum and 0xFFFF) + (sum ushr 16)
        val result = sum.inv() and 0xFFFF
        return if (result == 0) 0xFFFF else result
    }
}
