package org.ivanivorontsov.launcher.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsPacketCodecTest {
    private val sourceIp = byteArrayOf(10, 111, 0, 2)
    private val dnsIp = byteArrayOf(10, 111, 0, 1)
    private val dnsQuery = byteArrayOf(
        0x12, 0x34, 0x01, 0x00, // ID, recursion desired
        0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
    )

    @Test fun parsesDnsUdpOnlyAndKeepsClientTuple() {
        val parsed = DnsPacketCodec.parseIpv4UdpDns(makePacket(), 40)
        assertNotNull(parsed)
        assertArrayEquals(sourceIp, parsed!!.sourceIp)
        assertArrayEquals(dnsIp, parsed.destinationIp)
        assertEquals(53_123, parsed.sourcePort)
        assertArrayEquals(dnsQuery, parsed.dnsPayload)
    }

    @Test fun ignoresNonDnsAndNonUdpPackets() {
        assertNull(DnsPacketCodec.parseIpv4UdpDns(makePacket(destinationPort = 443), 40))
        assertNull(DnsPacketCodec.parseIpv4UdpDns(makePacket(protocol = 6), 40))
    }

    @Test fun ignoresTruncatedAndFragmentedPackets() {
        assertNull(DnsPacketCodec.parseIpv4UdpDns(makePacket(), 30))
        assertNull(DnsPacketCodec.parseIpv4UdpDns(makePacket(fragmentOffset = 1), 40))
    }

    @Test fun replySwapsAddressesAndPorts() {
        val request = DnsPacketCodec.parseIpv4UdpDns(makePacket(), 40)!!
        val reply = DnsPacketCodec.buildIpv4UdpReply(request, dnsQuery)
        assertArrayEquals(dnsIp, reply.copyOfRange(12, 16))
        assertArrayEquals(sourceIp, reply.copyOfRange(16, 20))
        assertEquals(53, u16(reply, 20))
        assertEquals(53_123, u16(reply, 22))
        assertEquals(40, u16(reply, 2))
    }

    @Test fun servfailHasResponseBitAndRcodeTwo() {
        val response = DnsPacketCodec.buildServFail(dnsQuery)!!
        assertEquals(0x12, response[0].toInt() and 0xFF)
        assertEquals(0x34, response[1].toInt() and 0xFF)
        val flags = u16(response, 2)
        assertTrue((flags and 0x8000) != 0)
        assertTrue((flags and 0x0080) != 0)
        assertEquals(2, flags and 0x000F)
        assertEquals(0, u16(response, 6))
        assertEquals(0, u16(response, 8))
        assertEquals(0, u16(response, 10))
    }

    private fun makePacket(
        destinationPort: Int = 53,
        protocol: Int = 17,
        fragmentOffset: Int = 0
    ): ByteArray {
        val packet = ByteArray(40)
        packet[0] = 0x45
        put16(packet, 2, 40)
        put16(packet, 6, fragmentOffset)
        packet[8] = 64
        packet[9] = protocol.toByte()
        System.arraycopy(sourceIp, 0, packet, 12, 4)
        System.arraycopy(dnsIp, 0, packet, 16, 4)
        put16(packet, 20, 53_123)
        put16(packet, 22, destinationPort)
        put16(packet, 24, 20)
        System.arraycopy(dnsQuery, 0, packet, 28, 12)
        return packet
    }

    private fun u16(bytes: ByteArray, offset: Int) =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private fun put16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 8).toByte()
        bytes[offset + 1] = value.toByte()
    }
}
