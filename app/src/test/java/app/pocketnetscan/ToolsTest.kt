package app.pocketnetscan

import app.pocketnetscan.net.Dns
import app.pocketnetscan.net.HttpCheck
import app.pocketnetscan.net.IcmpResult
import app.pocketnetscan.net.IcmpResult.Status
import app.pocketnetscan.net.InternetCheck
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.MtuTest
import app.pocketnetscan.net.PingStats
import app.pocketnetscan.net.Prober
import app.pocketnetscan.net.SubnetCalc
import app.pocketnetscan.net.Traceroute
import app.pocketnetscan.net.Wol
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.SocketFactory
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

class PingStatsTest {
    @Test fun stats() {
        val s = PingStats()
        listOf(10.0, 12.0, null, 8.0).forEach { s.add(it) }
        assertEquals(4, s.sent)
        assertEquals(3, s.received)
        assertEquals(25.0, s.lossPercent, 0.001)
        assertEquals(8.0, s.min, 0.001); assertEquals(12.0, s.max, 0.001); assertEquals(10.0, s.avg, 0.001)
        assertEquals(3.0, s.jitter, 0.001) // |12-10| = 2, |8-12| = 4 → 3
        assertTrue(PingStats().avg.isNaN())
    }
}

/**
 * Fake network like tests/icmp/netns.sh: phone → router 10.1.0.1 → router 10.9.0.1 → target,
 * path MTU [pathMtu] at the second router, own link 1500.
 */
private class FakeNet(val target: Long, val pathMtu: Int = 1500, val blackHole: Boolean = false, val unreachableAt: Int = 0) : Prober {
    val routers = listOf(Ipv4.parse("10.1.0.1")!!, Ipv4.parse("10.9.0.1")!!)
    var count = 0
    override suspend fun probe(dst: Long, ttl: Int, payload: Int, df: Boolean, timeoutMs: Int): IcmpResult {
        count++
        val size = payload + 28
        if (df && size > 1500) return IcmpResult(Status.TOO_BIG_LOCAL, mtu = 1500)
        if (df && size > pathMtu) return if (blackHole) IcmpResult(Status.TIMEOUT) else IcmpResult(Status.FRAG_NEEDED, 900, routers[1], 4, pathMtu)
        if (ttl in 1..routers.size) {
            if (unreachableAt == ttl) return IcmpResult(Status.UNREACH, 500, routers[ttl - 1], 1)
            return IcmpResult(Status.TTL_EXCEEDED, 1000 * ttl, routers[ttl - 1])
        }
        return if (dst == target) IcmpResult(Status.OK, 3000, target, ttl = 61) else IcmpResult(Status.TIMEOUT)
    }
}

class TraceMtuTest {
    private val target = Ipv4.parse("203.0.113.7")!!

    @Test fun traceReachesTarget() = runBlocking {
        val hops = Traceroute.run(FakeNet(target), target, probes = 2)
        assertEquals(3, hops.size)
        assertEquals(Ipv4.parse("10.1.0.1"), hops[0].from)
        assertEquals(Ipv4.parse("10.9.0.1"), hops[1].from)
        assertTrue(hops[2].reachedTarget)
        assertEquals(2, hops[0].answers.size)
    }

    @Test fun traceStopsAtUnreachable() = runBlocking {
        val hops = Traceroute.run(FakeNet(target, unreachableAt = 2), target)
        assertEquals(2, hops.size)
        assertNotNull(hops[1].unreachable)
    }

    @Test fun traceStopsAtMaxHops() = runBlocking {
        val other = Ipv4.parse("198.51.100.1")!!
        assertEquals(5, Traceroute.run(FakeNet(target), other, maxHops = 5, probes = 1).size)
    }

    @Test fun mtuFullPath() = runBlocking {
        val r = MtuTest.run(FakeNet(target), target, 1500)
        assertEquals(1500, r.pathMtu)
        assertEquals(2, r.probes) // smallest + full size
    }

    @Test fun mtuReportedByRouter() = runBlocking {
        val net = FakeNet(target, pathMtu = 1400)
        val r = MtuTest.run(net, target, 1500)
        assertEquals(1400, r.pathMtu)
        assertEquals(Ipv4.parse("10.9.0.1"), r.limitedBy)
        assertTrue("uses the reported MTU, not a long search: ${r.probes}", r.probes <= 4)
    }

    @Test fun mtuBlackHole() = runBlocking {
        val r = MtuTest.run(FakeNet(target, pathMtu = 1492, blackHole = true), target, 1500)
        assertEquals(1492, r.pathMtu)
    }

    @Test fun mtuNoAnswer() = runBlocking {
        val r = MtuTest.run(FakeNet(target), Ipv4.parse("198.51.100.1")!!, 1500)
        assertEquals(0, r.pathMtu)
    }
}

private fun ByteArrayOutputStream.u16(v: Int) { write(v shr 8); write(v and 255) }
private fun ByteArrayOutputStream.u32(v: Long) { u16((v shr 16).toInt()); u16((v and 0xFFFF).toInt()) }
private fun ByteArrayOutputStream.name(n: String) { for (l in n.split('.')) { write(l.length); write(l.toByteArray()) }; write(0) }

/** DNS answer for example.ch with one record of every type; [truncated] sets the TC bit. */
fun dnsAnswer(query: ByteArray, truncated: Boolean = false): ByteArray {
    val b = ByteArrayOutputStream()
    b.write(query, 0, 2); b.u16(if (truncated) 0x8780 else 0x8580); b.u16(1)
    val recs = if (truncated) emptyList() else listOf<Pair<Int, ByteArrayOutputStream.() -> Unit>>(
        Dns.A to { write(byteArrayOf(192.toByte(), 0, 2, 10)) },
        Dns.AAAA to { write(InetAddress.getByName("2001:db8::10").address) },
        Dns.MX to { u16(10); name("mail.example.ch") },
        Dns.TXT to { val t = "v=spf1 -all".toByteArray(); write(t.size); write(t) },
        Dns.SOA to { name("ns1.example.ch"); name("hostmaster.example.ch"); u32(2026113001); u32(3600); u32(600); u32(86400); u32(300) },
        Dns.SRV to { u16(0); u16(5); u16(5060); name("sip.example.ch") },
        Dns.CAA to { write(0); write(5); write("issue".toByteArray()); write("letsencrypt.org".toByteArray()) },
    )
    b.u16(recs.size); b.u16(0); b.u16(0)
    b.write(query, 12, query.size - 12)
    for ((type, data) in recs) {
        b.u16(0xC00C); b.u16(type); b.u16(1); b.u32(300)
        val rd = ByteArrayOutputStream().apply(data)
        b.u16(rd.size()); b.write(rd.toByteArray())
    }
    return b.toByteArray()
}

class DnsToolTest {
    @Test fun allTypes() {
        val q = Dns.query("example.ch", Dns.ANY, id = 42, recursion = true)
        val m = Dns.parse(dnsAnswer(q))!!
        assertEquals(42, m.id); assertEquals("NOERROR", m.rcodeName); assertTrue(m.authoritative); assertTrue(m.recursionAvailable)
        val byType = m.answers.associate { it.type to it.data }
        assertEquals("192.0.2.10", byType[Dns.A])
        assertEquals("2001:db8::10", byType[Dns.AAAA])
        assertEquals("10 mail.example.ch", byType[Dns.MX])
        assertEquals("\"v=spf1 -all\"", byType[Dns.TXT])
        assertEquals("ns1.example.ch hostmaster.example.ch 2026113001 3600 600 86400 300", byType[Dns.SOA])
        assertEquals("0 5 5060 sip.example.ch", byType[Dns.SRV])
        assertEquals("0 issue \"letsencrypt.org\"", byType[Dns.CAA])
        assertEquals(300L, m.answers[0].ttl)
    }

    @Test fun reverse() {
        assertEquals("10.2.0.192.in-addr.arpa", Dns.reverseOf("192.0.2.10"))
        assertEquals("1.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.8.b.d.0.1.0.0.2.ip6.arpa", Dns.reverseOf("2001:db8::1"))
        assertNull(Dns.reverseOf("example.ch"))
    }

    /** Server answers truncated over UDP and fully over TCP on the same port. */
    @Test fun lookupWithTcpFallback() = runBlocking {
        val lo = InetAddress.getLoopbackAddress()
        val tcp = ServerSocket(0, 5, lo)
        val udp = DatagramSocket(tcp.localPort, lo)
        thread(isDaemon = true) {
            try {
                val buf = ByteArray(512)
                while (true) {
                    val p = DatagramPacket(buf, buf.size); udp.receive(p)
                    val a = dnsAnswer(buf.copyOf(p.length), truncated = true)
                    udp.send(DatagramPacket(a, a.size, p.address, p.port))
                }
            } catch (_: Exception) {}
        }
        thread(isDaemon = true) {
            try {
                while (true) tcp.accept().use { s ->
                    val i = DataInputStream(s.getInputStream())
                    val q = ByteArray(i.readUnsignedShort()); i.readFully(q)
                    val a = dnsAnswer(q)
                    s.getOutputStream().write(byteArrayOf((a.size shr 8).toByte(), a.size.toByte()) + a)
                }
            } catch (_: Exception) {}
        }
        val r = Dns.lookup(lo, "example.ch", Dns.A, port = tcp.localPort, timeoutMs = 1500)
        udp.close(); tcp.close()
        assertTrue(r.viaTcp)
        assertEquals("192.0.2.10", r.message!!.answers.first { it.type == Dns.A }.data)
    }

    @Test fun lookupTimeout() = runBlocking {
        val silent = DatagramSocket(0, InetAddress.getLoopbackAddress())
        val r = Dns.lookup(InetAddress.getLoopbackAddress(), "example.ch", Dns.A, port = silent.localPort, timeoutMs = 300)
        silent.close()
        assertNull(r.message)
        assertEquals("Keine Antwort vom Server", r.error)
    }
}

class CalcTest {
    @Test fun v4() {
        val c = SubnetCalc.v4("10.0.0.5 255.255.252.0")!!
        assertEquals(22, c.prefix)
        assertEquals("10.0.0.0", Ipv4.format(c.network))
        assertEquals("10.0.3.255", Ipv4.format(c.broadcast))
        assertEquals(1022L, c.hosts)
        assertEquals("0.0.3.255", Ipv4.format(c.wildcard))
        assertEquals("privat (RFC 1918)", c.kind)
        assertEquals(24, SubnetCalc.v4("192.168.1.7")!!.prefix)
        assertEquals(32, SubnetCalc.v4("8.8.8.8")!!.prefix)
        assertEquals("Carrier-NAT (RFC 6598)", SubnetCalc.v4("100.64.1.1/10")!!.kind)
        assertNull(SubnetCalc.v4("10.0.0.1 255.0.255.0")) // mask with holes
        assertNull(SubnetCalc.v4("10.0.0.1/33"))
    }

    @Test fun v6() {
        val c = SubnetCalc.v6("2001:db8:abcd:12::1/48")!!
        assertEquals("2001:db8:abcd::", c.network)
        assertEquals("2001:db8:abcd:ffff:ffff:ffff:ffff:ffff", c.last)
        assertEquals("Global Unicast (öffentlich)", c.kind)
        assertEquals("Link-Local (fe80::/10)", SubnetCalc.v6("fe80::1/64")!!.kind)
        assertEquals("Unique Local (privat, fc00::/7)", SubnetCalc.v6("fd00::1/64")!!.kind)
        assertNull(SubnetCalc.v6("10.0.0.1/24"))
    }

    @Test fun compress() {
        assertEquals("2001:db8::1", SubnetCalc.compress("2001:db8:0:0:0:0:0:1"))
        assertEquals("::", SubnetCalc.compress("0:0:0:0:0:0:0:0"))
        // two equally long zero runs: RFC 5952 shortens the first one
        assertEquals("2001:0:1::1:0:0", SubnetCalc.compress("2001:0:1:0:0:1:0:0"))
        assertEquals("2001:db8:1:2:3:4:5:6", SubnetCalc.compress("2001:db8:1:2:3:4:5:6"))
    }

    @Test fun wol() {
        val p = Wol.packet("00:15:5D:01:02:03")!!
        assertEquals(102, p.size)
        assertTrue(p.take(6).all { it == 0xFF.toByte() })
        assertEquals(0x5D.toByte(), p[6 + 16 * 6 - 4])
        assertNull(Wol.packet("00:15"))
    }

    @Test fun wolOverUdp() = runBlocking {
        val rx = DatagramSocket(0, InetAddress.getLoopbackAddress())
        rx.soTimeout = 1000
        assertTrue(Wol.send("00:15:5d:01:02:03", null, target = InetAddress.getLoopbackAddress(), port = rx.localPort))
        val p = DatagramPacket(ByteArray(200), 200); rx.receive(p); rx.close()
        assertEquals(102, p.length)
    }
}

class HttpCheckTest {
    @get:org.junit.Rule val timeout: org.junit.rules.Timeout = org.junit.rules.Timeout.seconds(20)

    /** Tiny web server: / redirects to /start, /start shows a page with a title. */
    private fun web(): ServerSocket {
        val s = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            try {
                while (true) s.accept().use { c ->
                    val req = c.getInputStream().bufferedReader().readLine() ?: ""
                    val resp = if (req.startsWith("GET / ")) "HTTP/1.1 301 Moved Permanently\r\nLocation: /start\r\nServer: TestWeb/1.0\r\n\r\n"
                        else "HTTP/1.1 200 OK\r\nServer: TestWeb/1.0\r\nContent-Type: text/html\r\n\r\n<html><head><title> Switch &amp; Co\n Login </title></head></html>"
                    c.getOutputStream().write(resp.toByteArray())
                }
            } catch (_: Exception) {}
        }
        return s
    }

    @Test fun redirectAndTitle() = runBlocking {
        val s = web()
        val r = HttpCheck.check("127.0.0.1:${s.localPort}")
        s.close()
        assertEquals("", r.error)
        assertEquals(listOf(301, 200), r.steps.map { it.status })
        assertEquals("Switch & Co Login", r.title)
        assertEquals("TestWeb/1.0", r.server)
    }

    @Test fun normalize() {
        assertEquals("http://192.168.1.1", HttpCheck.normalize("192.168.1.1").toString())
        assertEquals("https://firma.ch/x", HttpCheck.normalize("https://firma.ch/x").toString())
        assertNull(HttpCheck.normalize("ftp://x"))
        assertNull(HttpCheck.normalize(""))
    }

    @Test fun hostnameMatch() {
        assertTrue(HttpCheck.matches("www.firma.ch", listOf("*.firma.ch")))
        assertFalse(HttpCheck.matches("a.b.firma.ch", listOf("*.firma.ch")))
        assertFalse(HttpCheck.matches("firma.ch", listOf("*.firma.ch")))
        assertTrue(HttpCheck.matches("Firma.CH", listOf("firma.ch")))
    }

    @Test fun tlsSelfSigned() {
        val ks = KeyStore.getInstance("PKCS12")
        javaClass.getResourceAsStream("/test-tls.p12")!!.use { ks.load(it, "testtest".toCharArray()) }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "testtest".toCharArray()) }
        val ctx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
        val server = ctx.serverSocketFactory.createServerSocket(0, 5, InetAddress.getLoopbackAddress()) as SSLServerSocket
        // keeps accepting after a rejected handshake (the client aborts the first one on purpose)
        thread(isDaemon = true) {
            while (!server.isClosed) try { server.accept().use { it.soTimeout = 3000; it.getInputStream().read() } } catch (_: Exception) {}
        }

        fun connect(trust: X509TrustManager): HttpCheck.Tls {
            val plain = SocketFactory.getDefault().createSocket(InetAddress.getLoopbackAddress(), server.localPort)
            plain.soTimeout = 3000
            val (ssl, info) = HttpCheck.tlsHandshake(plain, "localhost", server.localPort, trust = trust)
            assertEquals(info.trusted, ssl != null)   // no connection over an untrusted certificate
            ssl?.close()
            return info
        }
        val sys = connect(HttpCheck.systemTrust())
        assertFalse(sys.trusted)          // unknown CA
        assertTrue(sys.trustError.isNotEmpty())
        assertTrue(sys.hostnameOk)
        val leaf = sys.chain.first()
        assertTrue(leaf.selfSigned)
        assertEquals("localhost", leaf.subject)
        assertTrue(leaf.names.contains("localhost") && leaf.names.contains("127.0.0.1"))
        assertTrue(leaf.daysLeft > 3650)
        assertTrue(leaf.keyInfo.startsWith("RSA 2048"))

        // the same certificate, trusted explicitly → valid
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
        val ok = connect(tmf.trustManagers.filterIsInstance<X509TrustManager>().first())
        assertTrue(ok.trusted)
        assertTrue(ok.protocol.startsWith("TLS"))
        server.close()
        assertNotNull(ks.getCertificate("test") as X509Certificate)
    }
}

class InternetCheckTest {
    @Test fun stepsWithoutInternet() = runBlocking {
        val gw = Ipv4.parse("192.168.1.1")!!
        val prober = Prober { dst, _, _, _, _ -> if (dst == gw) IcmpResult(Status.OK, 2000, gw) else IcmpResult(Status.TIMEOUT) }
        val steps = mutableListOf<InternetCheck.Step>()
        InternetCheck.run(InternetCheck.Env(prober, gw, emptyList(), { null }, SocketFactory.getDefault(), { null })) { steps += it }
        assertEquals(InternetCheck.State.OK, steps.first().state)               // gateway answers
        assertEquals(InternetCheck.State.FAIL, steps[1].state)                  // no DNS server
        assertTrue(steps.filter { it.title.contains("1.1.1.1") || it.title.contains("8.8.8.8") }.all { it.state == InternetCheck.State.FAIL })
        assertEquals(InternetCheck.State.FAIL, steps.first { it.title == "Name auflösen" }.state)
        assertEquals(InternetCheck.State.FAIL, steps.first { it.title == "Web (HTTP)" }.state)
        assertEquals(InternetCheck.State.SKIP, steps.last().state)
    }

    @Test fun captivePortal() = runBlocking {
        val prober = Prober { dst, _, _, _, _ -> IcmpResult(Status.OK, 1000, dst) }
        val steps = mutableListOf<InternetCheck.Step>()
        InternetCheck.run(InternetCheck.Env(prober, 1L, emptyList(), { InetAddress.getByName("192.0.2.1") }, SocketFactory.getDefault(),
            { url -> if ("generate_204" in url) 302 to "" else 200 to "fl=1\nip=198.51.100.9\nloc=CH\ncolo=ZRH\n" })) { steps += it }
        assertEquals(InternetCheck.State.WARN, steps.first { it.title == "Web (HTTP)" }.state)
        assertEquals("198.51.100.9 (CH, Cloudflare ZRH)", steps.last().detail)
    }
}
