package app.pocketnetscan

import app.pocketnetscan.net.Dns
import app.pocketnetscan.net.HttpCheck
import app.pocketnetscan.net.IcmpResult.Status
import app.pocketnetscan.net.MtuTest
import app.pocketnetscan.net.PortScanner
import app.pocketnetscan.net.PortState
import app.pocketnetscan.net.Traceroute
import app.pocketnetscan.stack.ArpScan
import app.pocketnetscan.stack.FrameLink
import app.pocketnetscan.stack.LanAdapter
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runners.MethodSorters
import java.io.DataInputStream
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Frames over the stdin/stdout of tests/stack/netlab.sh. */
private class ProcessLink(private val p: Process) : FrameLink {
    override val mac = byteArrayOf(0x02, 0x50, 0x4e, 0x53, 0x00, 0x01)   // locally administered
    private val q = LinkedBlockingQueue<ByteArray>()
    private val out = p.outputStream

    init {
        thread(isDaemon = true) {
            val inp = DataInputStream(p.inputStream.buffered())
            try { while (true) { val n = inp.readUnsignedShort(); val f = ByteArray(n); inp.readFully(f); q.offer(f) } } catch (_: Exception) {}
        }
        thread(isDaemon = true) { p.errorStream.bufferedReader().forEachLine { System.err.println("[lab] $it") } }
    }

    override fun send(frame: ByteArray) = synchronized(out) { out.write(byteArrayOf((frame.size shr 8).toByte(), frame.size.toByte())); out.write(frame); out.flush() }
    override fun receive(timeoutMs: Int): ByteArray? = q.poll(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
    override fun close() { p.destroy() }
}

private fun ip(s: String) = app.pocketnetscan.net.Ipv4.parse(s)!!

/**
 * The own stack against the real Linux network stack (ARP, ICMP from a router, fragmentation,
 * TCP interoperability, DHCP, DNS, LLDP). Skipped where user namespaces are not available.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class KernelStackTest {
    companion object {
        private var proc: Process? = null
        private lateinit var adapter: LanAdapter

        @BeforeClass @JvmStatic fun start() {
            val script = File("../tests/stack/netlab.sh").absoluteFile
            val ok = script.exists() && runCatching { ProcessBuilder("unshare", "-Urn", "true").start().waitFor() == 0 }.getOrDefault(false)
            assumeTrue("user namespaces not available", ok)
            proc = ProcessBuilder("bash", script.path).start()
            adapter = LanAdapter("lab", "Lab", "netns", ProcessLink(proc!!)) { System.err.println("[stack] $it") }
            Thread.sleep(800)
            adapter.startDhcp()
            val end = System.currentTimeMillis() + 15_000
            while (adapter.state.value.config.ip == 0L && System.currentTimeMillis() < end) Thread.sleep(100)
        }

        @AfterClass @JvmStatic fun stop() { if (proc != null) { adapter.close(); proc?.destroy() } }
    }

    private val path get() = adapter.path
    private val s get() = adapter.stack

    @Test fun a_dhcp() {
        val st = adapter.state.value
        assertEquals(ip("10.7.0.100"), st.config.ip)
        assertEquals(ip("10.7.0.1"), st.config.gateway)
        assertEquals(listOf(ip("10.7.0.1")), st.config.dns)
        assertEquals("lab", st.config.domain)
        assertEquals("", st.conflict)
    }

    @Test fun b_pingKernelAndRouter() {
        val r = s.ping(ip("10.7.0.1"))
        assertEquals(Status.OK, r.status); assertEquals(64, r.ttl)
        val far = s.ping(ip("10.8.0.2"))
        assertEquals(Status.OK, far.status); assertEquals(63, far.ttl)
    }

    @Test fun c_icmpErrorsFromLinux() {
        val ttl = s.ping(ip("10.8.0.2"), ttl = 1)
        assertEquals(Status.TTL_EXCEEDED, ttl.status); assertEquals(ip("10.7.0.1"), ttl.from)
        val frag = s.ping(ip("10.8.0.2"), payload = 1401 - 28, df = true)
        assertEquals(Status.FRAG_NEEDED, frag.status); assertEquals(1400, frag.mtu); assertEquals(ip("10.7.0.1"), frag.from)
        val un = s.ping(ip("10.9.0.1"))
        assertEquals(Status.UNREACH, un.status); assertEquals(0, un.code)
    }

    @Test fun d_fragmentedEcho() {
        assertEquals(Status.OK, s.ping(ip("10.7.0.1"), payload = 3000).status)
        assertEquals(Status.OK, s.ping(ip("10.8.0.2"), payload = 3000).status)   // Linux fragments again for MTU 1400
    }

    @Test fun e_dnsOverStack() = runBlocking {
        assertEquals("10.7.0.1", path.resolve("lab.test")?.hostAddress)
        assertEquals("10.8.0.2", path.resolve("srv.lab.test")?.hostAddress)
        assertEquals(null, path.resolve("gibtsnicht.lab.test"))
    }

    @Test fun f_httpThroughSocketFactory() = runBlocking {
        val r = HttpCheck.check("http://10.7.0.1:8080/", path.socketFactory)
        assertEquals("", r.error)
        assertEquals(200, r.steps.last().status)
        assertEquals("Lab Switch", r.title)
        assertEquals("LabHTTP/1.0", r.server)
        val byName = HttpCheck.check("http://lab.test:8080/", path.socketFactory)
        assertEquals("Lab Switch", byName.title)
    }

    @Test fun g_bulkUpload() {
        val data = ByteArray(5 * 1024 * 1024) { (it * 31 + 7).toByte() }
        val sock = path.socketFactory.createSocket()
        sock.connect(InetSocketAddress(ip("10.7.0.1").let { app.pocketnetscan.stack.NetStack.addr(it) }, 8081), 3000)
        sock.soTimeout = 30_000
        val t0 = System.nanoTime()
        sock.getOutputStream().write(data)
        sock.shutdownOutput()
        val hash = String(sock.getInputStream().readBytes())
        val ms = (System.nanoTime() - t0) / 1e6
        sock.close()
        System.err.println("upload 5 MiB: %.0f ms, %.1f Mbit/s".format(ms, data.size * 8 / ms / 1000))
        assertEquals(MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }, hash)
    }

    @Test fun h_bulkDownload() {
        val sock = path.socketFactory.createSocket(app.pocketnetscan.stack.NetStack.addr(ip("10.7.0.1")), 8082)
        sock.soTimeout = 30_000
        val t0 = System.nanoTime()
        val got = sock.getInputStream().readBytes()
        val ms = (System.nanoTime() - t0) / 1e6
        sock.close()
        System.err.println("download 5 MiB: %.0f ms, %.1f Mbit/s".format(ms, got.size * 8 / ms / 1000))
        assertEquals(5 * 1024 * 1024, got.size)
        val block = ByteArray(65536) { (it % 256).toByte() }
        assertTrue((0 until 80).all { b -> (0 until 65536 step 997).all { got[b * 65536 + it] == block[it] } })
    }

    @Test fun i_portScanConnectAndSyn() = runBlocking {
        val res = PortScanner(path.socketFactory, timeoutMs = 1000, grabBanner = false)
            .scan(app.pocketnetscan.stack.NetStack.addr(ip("10.7.0.1")), listOf(8080, 8081, 9999))
        assertEquals(PortState.OPEN, res.first { it.port == 8080 }.state)
        assertEquals(PortState.CLOSED, res.first { it.port == 9999 }.state)
        assertEquals(true, s.synProbe(ip("10.7.0.1"), 8080, 1000))
        assertEquals(false, s.synProbe(ip("10.7.0.1"), 9999, 1000))
    }

    @Test fun j_arpScan() {
        val found = ArpScan.scan(s, (1L..20L).map { ip("10.7.0.0") + it }, 500)
        assertEquals(setOf(ip("10.7.0.1")), found.keys)
    }

    @Test fun k_lldpFromLinux() {
        val end = System.currentTimeMillis() + 3000
        while (adapter.state.value.neighbors.isEmpty() && System.currentTimeMillis() < end) Thread.sleep(100)
        val n = adapter.state.value.neighbors.first { it.protocol == "LLDP" }
        assertEquals("lab-switch", n.sysName)
        assertEquals("ge-0/0/12", n.portId)
        assertEquals(42, n.vlan)
    }

    @Test fun l_tracerouteAndMtuWithAppLogic() = runBlocking {
        val hops = Traceroute.run(path.prober, ip("10.8.0.2"), probes = 1)
        assertEquals(listOf(ip("10.7.0.1"), ip("10.8.0.2")), hops.map { it.from })
        val m = MtuTest.run(path.prober, ip("10.8.0.2"), 1500)
        assertEquals(1400, m.pathMtu)
        assertEquals(ip("10.7.0.1"), m.limitedBy)
    }

    @Test fun m_dhcpTestSeesServer() {
        val offers = adapter.dhcpTest(2000)
        assertEquals(listOf(ip("10.7.0.1")), offers.mapNotNull { it.serverId })
    }

    // ---------------- IPv6 ----------------
    private fun a6(t: String) = java.net.InetAddress.getByName(t).address

    private fun waitV6() {
        val end = System.currentTimeMillis() + 8000
        while (s.v6Info().addresses.isEmpty() && System.currentTimeMillis() < end) Thread.sleep(100)
    }

    @Test fun n_slaacFromRouterAdvertisement() {
        waitV6()
        val end = System.currentTimeMillis() + 10_000
        while (!s.v6Info().dhcp6.startsWith("addr:") && System.currentTimeMillis() < end) Thread.sleep(100)
        val v = s.v6Info()
        // EUI-64 of 02:50:4e:53:00:01 → ::50:4eff:fe53:1, plus the DHCPv6 address (M flag)
        assertEquals(listOf("2001:db8:7:0:50:4eff:fe53:1/64", "2001:db8:7::100/128"), v.addresses)
        assertEquals("addr:2001:db8:7::100", v.dhcp6)
        assertTrue(v.managed && v.other)
        assertEquals("fe80::50:4eff:fe53:1", v.linkLocal)
        assertTrue(v.router.startsWith("fe80::"))
        assertEquals(listOf("2001:db8:7::1"), v.dns)
        assertEquals(1500, v.mtu)
        assertEquals("", v.conflict)
    }

    @Test fun o_ping6KernelRouterAndServer() {
        waitV6()
        val r = s.ping6(a6("2001:db8:7::1"))
        assertEquals(Status.OK, r.status); assertEquals(64, r.ttl); assertEquals("2001:db8:7::1", r.fromText)
        s.ping6(a6("2001:db8:8::2"), timeoutMs = 3000)   // warm-up: neighbour discovery behind the router
        val far = s.ping6(a6("2001:db8:8::2"))
        assertEquals(Status.OK, far.status); assertEquals(63, far.ttl)
        // link-local to the router (answers from its link-local address)
        val ll = s.ping6(a6(s.v6Info().router))
        assertEquals(Status.OK, ll.status)
    }

    @Test fun p_icmp6ErrorsFromLinux() {
        waitV6()
        val hop = s.ping6(a6("2001:db8:8::2"), hops = 1)
        assertEquals(Status.TTL_EXCEEDED, hop.status); assertEquals("2001:db8:7::1", hop.fromText)
        val big = s.ping6(a6("2001:db8:8::2"), payload = 1401 - 48)
        assertEquals(Status.FRAG_NEEDED, big.status); assertEquals(1400, big.mtu); assertEquals("2001:db8:7::1", big.fromText)
        val local = s.ping6(a6("2001:db8:8::2"), payload = 2000)
        assertEquals(Status.TOO_BIG_LOCAL, local.status)
        val none = s.ping6(a6("2001:db8:9::1"))
        assertEquals(Status.UNREACH, none.status); assertEquals("2001:db8:7::1", none.fromText)
    }

    @Test fun q_traceMtuAndSweepOverIpv6WithAppLogic() = runBlocking {
        waitV6()
        val p6 = path.prober6!!
        val dst = app.pocketnetscan.net.V6.parse("2001:db8:8::2")!!
        val hops = Traceroute.runWith({ t, p, df, to -> p6.probe6(dst, t, p, df, to) }, probes = 1)
        assertEquals(listOf("2001:db8:7::1", "2001:db8:8::2"), hops.map { it.fromText })
        val m = MtuTest.runWith({ t, p, df, to -> p6.probe6(dst, t, p, df, to) }, 1500, 48, 1280)
        assertEquals(1400, m.pathMtu); assertEquals("2001:db8:7::1", m.limitedByText)
        val found = (p6 as app.pocketnetscan.net.Sweeper6).sweep6(app.pocketnetscan.net.V6.parse("ff02::1")!!, 800)
        assertTrue(found.any { it.first.isLinkLocalAddress })   // the Linux router
    }

    @Test fun r_udpAndDnsOverIpv6() = runBlocking {
        waitV6()
        val u = s.udp()
        try {
            u.send(java.net.InetAddress.getByName("2001:db8:7::1"), 53, Dns.query("v6.lab.test", Dns.AAAA, 4711, recursion = true))
            val r = u.receive(3000)!!
            assertEquals("2001:db8:7::1", app.pocketnetscan.net.V6.text(r.from.address))
            assertEquals("2001:db8:8::2", Dns.parse(r.data)!!.answers.first().data)
        } finally { u.close() }
        // a name with only an IPv6 address: A fails, AAAA answers
        assertEquals("2001:db8:8::2", path.resolve("v6.lab.test")?.let { app.pocketnetscan.net.V6.text(it.address) })
        assertEquals("2001:db8:7::1", path.resolve6("lab.test")?.let { app.pocketnetscan.net.V6.text(it.address) })
        // the DHCPv6 address answers pings from the router
        assertEquals(Status.OK, s.ping6(a6("2001:db8:7::1"), payload = 8).status)
    }

    @Test fun s_tcpOverIpv6() = runBlocking {
        waitV6()
        val r = HttpCheck.check("http://[2001:db8:7::1]:8080/", path.socketFactory)
        assertEquals("", r.error); assertEquals("Lab Switch", r.title)
        val res = PortScanner(path.socketFactory, timeoutMs = 1000, grabBanner = false)
            .scan(java.net.InetAddress.getByName("2001:db8:7::1"), listOf(8080, 9999))
        assertEquals(PortState.OPEN, res.first { it.port == 8080 }.state)
        assertEquals(PortState.CLOSED, res.first { it.port == 9999 }.state)
        // download from the router, upload to the server behind the MTU 1400 link (packet too big → smaller segments)
        val down = path.socketFactory.createSocket(java.net.InetAddress.getByName("2001:db8:7::1"), 8082)
        down.soTimeout = 30_000
        assertEquals(5 * 1024 * 1024, down.getInputStream().readBytes().size)
        down.close()
        val data = ByteArray(2 * 1024 * 1024) { (it * 13 + 1).toByte() }
        val up = path.socketFactory.createSocket()
        up.connect(InetSocketAddress(java.net.InetAddress.getByName("2001:db8:8::2"), 8081), 5000)
        up.soTimeout = 30_000
        up.getOutputStream().write(data); up.shutdownOutput()
        val hash = String(up.getInputStream().readBytes())
        up.close()
        assertEquals(MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }, hash)
        assertEquals(1400, s.pathMtu6(a6("2001:db8:8::2")))
    }
}
