package org.ivanivorontsov.launcher.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Whole packet path of the DNS-only VPN: tunnel packet -> upstream -> tunnel packet. */
class DnsProxyTest {
    private val client = byteArrayOf(10, 111, 0, 2)
    private val server = byteArrayOf(10, 111, 0, 1)

    companion object {
        fun dnsQuery(name: String, id: Int = 0xBEEF, type: Int = 1): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            out.write(byteArrayOf((id ushr 8).toByte(), id.toByte(), 1, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            for (label in name.split('.')) { out.write(label.length); out.write(label.toByteArray()) }
            out.write(0); out.write(byteArrayOf(0, type.toByte(), 0, 1))
            return out.toByteArray()
        }

        /** An answer echoing the question with one A record. */
        fun dnsAnswer(query: ByteArray, ip: ByteArray = byteArrayOf(93, 0xB8.toByte(), 0xD8.toByte(), 34)): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            out.write(query)
            val b = out.toByteArray()
            b[2] = 0x81.toByte(); b[3] = 0x80.toByte(); b[7] = 1
            val tail = byteArrayOf(0xC0.toByte(), 0x0C, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4) + ip
            return b + tail
        }

        fun ipv4Udp(src: ByteArray, dst: ByteArray, sport: Int, dport: Int, payload: ByteArray): ByteArray {
            val total = 28 + payload.size
            val p = ByteArray(total)
            p[0] = 0x45; put16(p, 2, total); p[8] = 64; p[9] = 17
            System.arraycopy(src, 0, p, 12, 4); System.arraycopy(dst, 0, p, 16, 4)
            put16(p, 10, onesComplement(p, 0, 20))
            put16(p, 20, sport); put16(p, 22, dport); put16(p, 24, 8 + payload.size)
            System.arraycopy(payload, 0, p, 28, payload.size)
            return p
        }

        fun ipv4Tcp(src: ByteArray, dst: ByteArray, sport: Int, dport: Int, flags: Int, seq: Long, ack: Long, payload: ByteArray = ByteArray(0)): ByteArray {
            val total = 40 + payload.size
            val p = ByteArray(total)
            p[0] = 0x45; put16(p, 2, total); p[8] = 64; p[9] = 6
            System.arraycopy(src, 0, p, 12, 4); System.arraycopy(dst, 0, p, 16, 4)
            put16(p, 10, onesComplement(p, 0, 20))
            put16(p, 20, sport); put16(p, 22, dport)
            put16(p, 24, (seq ushr 16).toInt()); put16(p, 26, seq.toInt() and 0xFFFF)
            put16(p, 28, (ack ushr 16).toInt()); put16(p, 30, ack.toInt() and 0xFFFF)
            p[32] = 0x50; p[33] = flags.toByte(); put16(p, 34, 65535)
            System.arraycopy(payload, 0, p, 40, payload.size)
            return p
        }

        fun put16(b: ByteArray, o: Int, v: Int) { b[o] = (v ushr 8).toByte(); b[o + 1] = v.toByte() }
        fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
        fun onesComplement(b: ByteArray, off: Int, len: Int): Int {
            var sum = 0; var i = off
            while (i < off + len) { sum += (u16(b, i)); i += 2 }
            while (sum ushr 16 != 0) sum = (sum and 0xFFFF) + (sum ushr 16)
            return sum.inv() and 0xFFFF
        }
    }

    @Test fun udpQueryIsForwardedAndAnsweredWithAValidPacket() {
        val query = dnsQuery("example.com")
        var seen: ByteArray? = null
        val proxy = DnsProxy({ q -> seen = q; dnsAnswer(q) })
        val packet = ipv4Udp(client, server, 40_001, 53, query)
        assertEquals(DnsProxy.Kind.DNS_QUERY, proxy.classify(packet, packet.size))
        val reply = proxy.answer(packet, packet.size)!!
        assertArrayEquals(query, seen)
        // IP header: valid checksum, swapped addresses, UDP 53 -> client port.
        assertEquals(0, onesComplement(reply, 0, 20).let { if (it == 0xFFFF) 0 else it })
        assertArrayEquals(server, reply.copyOfRange(12, 16)); assertArrayEquals(client, reply.copyOfRange(16, 20))
        assertEquals(53, u16(reply, 20)); assertEquals(40_001, u16(reply, 22))
        assertEquals(reply.size - 20, u16(reply, 24))
        val dns = reply.copyOfRange(28, reply.size)
        assertEquals(0xBEEF, u16(dns, 0)); assertTrue(u16(dns, 2) and 0x8000 != 0); assertEquals(1, u16(dns, 6))
        assertArrayEquals(byteArrayOf(93, 0xB8.toByte(), 0xD8.toByte(), 34), dns.copyOfRange(dns.size - 4, dns.size))
    }

    @Test fun unreachableUpstreamGivesServfailImmediatelyNotSilence() {
        val flagsSeen = mutableListOf<Boolean>()
        val proxy = DnsProxy({ null }, onUpstream = { flagsSeen += it })
        val query = dnsQuery("example.com", id = 0x1234)
        val packet = ipv4Udp(client, server, 1111, 53, query)
        val reply = proxy.answer(packet, packet.size)!!
        val dns = reply.copyOfRange(28, reply.size)
        assertEquals(0x1234, u16(dns, 0)); assertEquals(2, u16(dns, 2) and 0xF)
        assertEquals(listOf(false), flagsSeen)
    }

    @Test fun oversizedAnswerBecomesServfailInsteadOfAnOversizedPacket() {
        val proxy = DnsProxy({ q -> dnsAnswer(q) + ByteArray(1600) }, mtu = 1500)
        val packet = ipv4Udp(client, server, 1111, 53, dnsQuery("example.com"))
        val reply = proxy.answer(packet, packet.size)!!
        assertTrue(reply.size <= 1500); assertEquals(2, u16(reply, 30) and 0xF)
    }

    @Test fun tcpToTheVirtualServerIsResetAtOnce() {
        val proxy = DnsProxy({ null })
        // DNS-over-TLS probe: SYN to :853.
        val syn = ipv4Tcp(client, server, 50_000, 853, flags = 0x02, seq = 1000, ack = 0)
        assertEquals(DnsProxy.Kind.TCP, proxy.classify(syn, syn.size))
        val rst = proxy.tcpReset(syn, syn.size)!!
        assertEquals(40, rst.size); assertEquals(6, rst[9].toInt())
        assertArrayEquals(server, rst.copyOfRange(12, 16)); assertArrayEquals(client, rst.copyOfRange(16, 20))
        assertEquals(853, u16(rst, 20)); assertEquals(50_000, u16(rst, 22))
        assertEquals(0x14, rst[33].toInt() and 0xFF) // RST+ACK
        assertEquals(1001L, DnsPacketCodec.u32(rst, 28)) // acks SYN
        assertEquals(0, onesComplement(rst, 0, 20).let { if (it == 0xFFFF) 0 else it })
        // TCP checksum verifies against pseudo header.
        val pseudo = ByteArray(12 + 20)
        System.arraycopy(rst, 12, pseudo, 0, 8); pseudo[9] = 6; put16(pseudo, 10, 20); System.arraycopy(rst, 20, pseudo, 12, 20)
        assertEquals(0xFFFF, onesComplement(pseudo, 0, pseudo.size).inv() and 0xFFFF)
    }

    @Test fun resetUsesPeerAckNumberAndNeverAnswersAReset() {
        val ackSeg = ipv4Tcp(client, server, 50_000, 53, flags = 0x10, seq = 5, ack = 777)
        val rst = DnsPacketCodec.buildTcpReset(ackSeg, ackSeg.size)!!
        assertEquals(0x04, rst[33].toInt() and 0xFF); assertEquals(777L, DnsPacketCodec.u32(rst, 24))
        val incomingRst = ipv4Tcp(client, server, 50_000, 53, flags = 0x04, seq = 5, ack = 0)
        assertNull(DnsPacketCodec.buildTcpReset(incomingRst, incomingRst.size))
    }

    @Test fun otherTrafficIsIgnored() {
        val proxy = DnsProxy({ throw AssertionError("must not resolve") })
        val icmp = ByteArray(28).also { it[0] = 0x45; put16(it, 2, 28); it[9] = 1 }
        assertEquals(DnsProxy.Kind.IGNORE, proxy.classify(icmp, icmp.size))
        val v6 = ByteArray(60).also { it[0] = 0x60 }
        assertEquals(DnsProxy.Kind.IGNORE, proxy.classify(v6, v6.size))
        val udpOther = ipv4Udp(client, server, 1, 443, ByteArray(20))
        assertEquals(DnsProxy.Kind.IGNORE, proxy.classify(udpOther, udpOther.size))
        assertEquals(DnsProxy.Kind.IGNORE, proxy.classify(ByteArray(5), 5))
    }

    @Test fun slowQueryDoesNotBlockOthers() {
        // Mirrors the service: queries run on a pool. A stuck lookup must not delay a fast one.
        val release = CountDownLatch(1)
        val proxy = DnsProxy({ q -> if (q[13].toInt() == 's'.code) { release.await(5, TimeUnit.SECONDS); dnsAnswer(q) } else dnsAnswer(q) })
        val slow = ipv4Udp(client, server, 1, 53, dnsQuery("slow.test"))
        val fast = ipv4Udp(client, server, 2, 53, dnsQuery("fast.test"))
        val pool = Executors.newFixedThreadPool(4)
        val done = CountDownLatch(1)
        pool.execute { proxy.answer(slow, slow.size) }
        pool.execute { proxy.answer(fast, fast.size); done.countDown() }
        assertTrue("fast lookup waited for the slow one", done.await(2, TimeUnit.SECONDS))
        release.countDown(); pool.shutdownNow()
    }

    // ---------- real sockets: upstream client against a local UDP DNS server ----------

    private fun fakeServer(handler: (ByteArray) -> ByteArray?): Pair<DatagramSocket, Thread> {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val t = thread(isDaemon = true) {
            val buf = ByteArray(4096)
            while (!socket.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                try { socket.receive(p) } catch (_: Exception) { break }
                val q = p.data.copyOf(p.length)
                handler(q)?.let { socket.send(DatagramPacket(it, it.size, p.address, p.port)) }
            }
        }
        return socket to t
    }

    @Test fun upstreamFallsBackToTheNextResolverAndRemembersIt() {
        val (dead, _) = fakeServer { null } // never answers
        val (alive, _) = fakeServer { q -> dnsAnswer(q) }
        // Same loopback address, two ports are not expressible by one `port` -> use two upstream objects chained.
        val first = DnsUpstream(listOf("127.0.0.1"), port = dead.localPort, timeoutMs = 200)
        val second = DnsUpstream(listOf("127.0.0.1"), port = alive.localPort, timeoutMs = 200)
        val chain: (ByteArray) -> ByteArray? = { q -> first.forward(q) ?: second.forward(q) }
        val proxy = DnsProxy(chain)
        val packet = ipv4Udp(client, server, 7, 53, dnsQuery("example.com", id = 0x4242))
        val reply = proxy.answer(packet, packet.size)!!
        assertEquals(0x4242, u16(reply, 28)); assertEquals(1, u16(reply, 34))
        dead.close(); alive.close()
    }

    @Test fun upstreamIgnoresAnswersWithAWrongId() {
        val (srv, _) = fakeServer { q -> val bad = dnsAnswer(q); bad[0] = 0; bad[1] = 1; bad }
        val up = DnsUpstream(listOf("127.0.0.1"), port = srv.localPort, timeoutMs = 300)
        assertNull(up.forward(dnsQuery("example.com", id = 0x4242)))
        srv.close()
    }

    @Test fun upstreamListsContainFamilyIpv4AndIpv6() {
        assertEquals(listOf("94.140.14.15", "94.140.15.16"), DnsUpstream.FAMILY_SERVERS.take(2))
        assertTrue(DnsUpstream.FAMILY_SERVERS.drop(2).all { it.startsWith("2a10:50c0::bad") })
        assertEquals(listOf("94.140.14.14", "94.140.15.15"), DnsUpstream.DEFAULT_SERVERS.take(2))
    }

    // ---------- live end-to-end against AdGuard (DNS_LIVE=1) ----------

    private fun firstA(dns: ByteArray): String? {
        // Skip header + question, then read answers; return the first A record as text.
        var i = 12
        while (dns[i].toInt() != 0) i += (dns[i].toInt() and 0xFF) + 1
        i += 5
        repeat(u16(dns, 6)) {
            if ((dns[i].toInt() and 0xC0) == 0xC0) i += 2 else { while (dns[i].toInt() != 0) i += (dns[i].toInt() and 0xFF) + 1; i++ }
            val type = u16(dns, i); val len = u16(dns, i + 8); i += 10
            if (type == 1 && len == 4) return (0 until 4).joinToString(".") { (dns[i + it].toInt() and 0xFF).toString() }
            i += len
        }
        return null
    }

    @Test fun liveFamilyResolvesNormalSitesAndFiltersAdultOnes() {
        assumeTrue("set DNS_LIVE=1 to run against the real AdGuard servers", System.getenv("DNS_LIVE") == "1")
        // DNS_LIVE_BRIDGE=1: UDP/53 to AdGuard is filtered on the dev box, so a local UDP->DoH bridge to the real
        // family.adguard-dns.com / dns.adguard-dns.com stands in for the two IPv4 addresses (ports 15353 / 15354).
        val bridge = System.getenv("DNS_LIVE_BRIDGE") == "1"
        fun up(family: Boolean) = if (bridge) DnsUpstream(listOf("127.0.0.1"), port = if (family) 15353 else 15354, timeoutMs = 5000)
            else DnsUpstream((if (family) DnsUpstream.FAMILY_SERVERS else DnsUpstream.DEFAULT_SERVERS).take(2), timeoutMs = 3000)
        val family = DnsProxy(up(true)::forward)
        val normal = ipv4Udp(client, server, 40_001, 53, dnsQuery("example.com"))
        val ok = family.answer(normal, normal.size)!!
        val dnsOk = ok.copyOfRange(28, ok.size)
        println("LIVE example.com -> rcode=${u16(dnsOk, 2) and 0xF} A=${firstA(dnsOk)}")
        assertEquals(0, u16(dnsOk, 2) and 0xF); assertNotNull(firstA(dnsOk))
        val adult = ipv4Udp(client, server, 40_002, 53, dnsQuery("pornhub.com"))
        val blocked = family.answer(adult, adult.size)!!.let { it.copyOfRange(28, it.size) }
        println("LIVE family pornhub.com -> rcode=${u16(blocked, 2) and 0xF} A=${firstA(blocked)}")
        val standard = DnsProxy(up(false)::forward)
        val open = standard.answer(adult, adult.size)!!.let { it.copyOfRange(28, it.size) }
        println("LIVE default pornhub.com -> rcode=${u16(open, 2) and 0xF} A=${firstA(open)}")
        assertFalse("Family DNS must not return the real address", firstA(blocked) == firstA(open) && firstA(open) != null)
    }

    @Test fun liveIpv6UpstreamAnswers() {
        assumeTrue(System.getenv("DNS_LIVE_V6") == "1")
        val up = DnsUpstream(listOf(DnsUpstream.FAMILY_SERVERS[2]), timeoutMs = 3000)
        assertNotNull(up.forward(dnsQuery("example.com")))
    }
}
