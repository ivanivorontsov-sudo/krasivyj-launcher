package org.ivanivorontsov.launcher.ui

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Upstream resolvers (official AdGuard DNS endpoints). IPv6 addresses are the fallback for IPv6-only mobile
 * networks and for networks where the IPv4 anycast addresses are filtered. The last working resolver is tried
 * first, so a dead one costs one timeout once, not for every query.
 */
internal class DnsUpstream(
    private val servers: List<String>,
    private val protect: (DatagramSocket) -> Boolean = { true },
    private val timeoutMs: Int = 1_200,
    private val port: Int = 53,
) {
    @Volatile private var preferred = 0

    fun forward(query: ByteArray): ByteArray? {
        if (query.size < 12 || servers.isEmpty()) return null
        val queryId = DnsPacketCodec.u16(query, 0)
        val start = preferred
        for (k in servers.indices) {
            val index = (start + k) % servers.size
            val answer = ask(servers[index], query, queryId)
            if (answer != null) { preferred = index; return answer }
        }
        return null
    }

    /** One protected UDP socket per attempt: a late answer from an earlier attempt cannot be mistaken for this one. */
    private fun ask(server: String, query: ByteArray, queryId: Int): ByteArray? {
        try {
            val address = InetAddress.getByName(server) // literal address: no lookup
            DatagramSocket().use { socket ->
                if (!protect(socket)) return null
                socket.soTimeout = timeoutMs
                socket.connect(address, port)
                socket.send(DatagramPacket(query, query.size, address, port))
                val buffer = ByteArray(MAX_DNS_PACKET)
                val received = DatagramPacket(buffer, buffer.size)
                // A stray datagram with another id is skipped until the timeout expires.
                while (true) {
                    socket.receive(received)
                    if (received.length >= 12) {
                        val candidate = received.data.copyOf(received.length)
                        if (DnsPacketCodec.u16(candidate, 0) == queryId && (candidate[2].toInt() and 0x80) != 0) return candidate
                    }
                    received.length = buffer.size
                }
            }
        } catch (_: Exception) {
            return null
        }
        return null
    }

    companion object {
        const val MAX_DNS_PACKET = 4_096
        val DEFAULT_SERVERS = listOf("94.140.14.14", "94.140.15.15", "2a10:50c0::ad1:ff", "2a10:50c0::ad2:ff")
        val FAMILY_SERVERS = listOf("94.140.14.15", "94.140.15.16", "2a10:50c0::bad1:ff", "2a10:50c0::bad2:ff")
    }
}

/**
 * Packet path of the DNS-only VPN, free of Android classes so it is unit-tested on the JVM.
 *  - UDP/53 queries to the virtual DNS server are resolved upstream and answered with a valid IPv4/UDP packet
 *    (SERVFAIL if no resolver answers, so the client does not wait for its own timeout);
 *  - any TCP segment to the virtual server (DNS over TCP, DNS-over-TLS probes of Android's Private DNS) gets an
 *    immediate RST, so Android falls back to plain UDP at once instead of waiting for a connect timeout;
 *  - everything else is ignored.
 */
internal class DnsProxy(
    private val resolve: (ByteArray) -> ByteArray?,
    private val mtu: Int = 1_500,
    private val onUpstream: (Boolean) -> Unit = {},
) {
    enum class Kind { DNS_QUERY, TCP, IGNORE }

    fun classify(packet: ByteArray, length: Int): Kind {
        if (length < 20 || length > packet.size) return Kind.IGNORE
        if (((packet[0].toInt() ushr 4) and 0x0F) != 4) return Kind.IGNORE
        return when (packet[9].toInt() and 0xFF) {
            17 -> if (DnsPacketCodec.parseIpv4UdpDns(packet, length) != null) Kind.DNS_QUERY else Kind.IGNORE
            6 -> Kind.TCP
            else -> Kind.IGNORE
        }
    }

    /** Fast, non-blocking answer for [Kind.TCP]. */
    fun tcpReset(packet: ByteArray, length: Int): ByteArray? = DnsPacketCodec.buildTcpReset(packet, length)

    /** May block on the network: call from a worker thread. Returns the packet to write to the tunnel. */
    fun answer(packet: ByteArray, length: Int): ByteArray? {
        val request = DnsPacketCodec.parseIpv4UdpDns(packet, length) ?: return null
        val response = resolve(request.dnsPayload)
        onUpstream(response != null)
        val body = response ?: DnsPacketCodec.buildServFail(request.dnsPayload) ?: return null
        val reply = DnsPacketCodec.buildIpv4UdpReply(request, body)
        if (reply.size <= mtu) return reply
        // Larger than the tunnel MTU: tell the client to retry/shrink rather than write an oversized packet.
        val fail = DnsPacketCodec.buildServFail(request.dnsPayload) ?: return null
        onUpstream(false)
        return DnsPacketCodec.buildIpv4UdpReply(request, fail)
    }
}
