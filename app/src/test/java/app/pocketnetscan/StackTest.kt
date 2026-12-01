package app.pocketnetscan

import app.pocketnetscan.net.IcmpResult.Status
import app.pocketnetscan.stack.ArpScan
import app.pocketnetscan.stack.B
import app.pocketnetscan.stack.Dhcp
import app.pocketnetscan.stack.Eth
import app.pocketnetscan.stack.FrameLink
import app.pocketnetscan.stack.IpConfig
import app.pocketnetscan.stack.LanAdapter
import app.pocketnetscan.stack.Lldp
import app.pocketnetscan.stack.NetStack
import app.pocketnetscan.stack.PcapWriter
import app.pocketnetscan.stack.StackSocketFactory
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random

/** Ethernet hub in memory: every frame goes to all other ports; [loss] drops frames at random. */
class Hub(var loss: Double = 0.0, seed: Int = 1) {
    private val ports = mutableListOf<Port>()
    private val rnd = Random(seed)
    var mtu = 1500

    inner class Port(override val mac: ByteArray) : FrameLink {
        val q = LinkedBlockingQueue<ByteArray>()
        override val mtu: Int get() = this@Hub.mtu
        override fun send(frame: ByteArray) {
            synchronized(this@Hub) { if (loss > 0 && rnd.nextDouble() < loss) return }
            for (p in ports) if (p !== this) p.q.offer(frame.copyOf())
        }
        override fun receive(timeoutMs: Int): ByteArray? = q.poll(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        override fun close() {}
    }

    fun port(n: Int): Port = Port(byteArrayOf(2, 0, 0, 0, 0, n.toByte())).also { ports += it }
    /** Puts a frame on the wire as if a switch sent it. */
    fun inject(f: ByteArray) = ports.forEach { it.q.offer(f.copyOf()) }
}

private fun ip(s: String) = app.pocketnetscan.net.Ipv4.parse(s)!!

class StackTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(60)
    private val closeMe = mutableListOf<AutoCloseable>()
    @After fun tearDown() = closeMe.forEach { try { it.close() } catch (_: Exception) {} }

    private fun stack(hub: Hub, n: Int, addr: String, vlan: Int = 0) = NetStack(hub.port(n)).apply {
        config = IpConfig(ip(addr), 24, ip("10.0.0.1"))
        this.vlan = vlan
        closeMe += this
    }

    @Test fun arpAndPing() {
        val hub = Hub()
        val a = stack(hub, 1, "10.0.0.10"); stack(hub, 2, "10.0.0.20")
        assertArrayEquals(byteArrayOf(2, 0, 0, 0, 0, 2), a.resolve(ip("10.0.0.20")))
        val r = a.ping(ip("10.0.0.20"))
        assertEquals(Status.OK, r.status)
        assertEquals(64, r.ttl)
        assertEquals(Status.TIMEOUT, a.ping(ip("10.0.0.99"), timeoutMs = 300).status.let { if (it == Status.UNREACH) Status.TIMEOUT else it })
    }

    @Test fun fragmentationBothWays() {
        val hub = Hub()
        val a = stack(hub, 1, "10.0.0.10"); stack(hub, 2, "10.0.0.20")
        // 4000 byte echo without DF: fragmented out, the reply comes back fragmented and is reassembled
        assertEquals(Status.OK, a.ping(ip("10.0.0.20"), payload = 4000).status)
        assertEquals(Status.TOO_BIG_LOCAL, a.ping(ip("10.0.0.20"), payload = 4000, df = true).status)
        assertEquals(Status.OK, a.ping(ip("10.0.0.20"), payload = 1472, df = true).status)
    }

    @Test fun udp() {
        val hub = Hub()
        val a = stack(hub, 1, "10.0.0.10"); val b = stack(hub, 2, "10.0.0.20")
        val srv = b.udp(5000)
        val cli = a.udp()
        cli.send(NetStack.addr(ip("10.0.0.20")), 5000, "hallo".toByteArray())
        val got = srv.receive(1000)!!
        assertEquals("hallo", String(got.data))
        assertEquals(cli.localPort, got.port)
        srv.send(got.from, got.port, "zurück".toByteArray())
        assertEquals("zurück", String(cli.receive(1000)!!.data))
    }

    /** 3 MB through the java.net.Socket on the own stack, with 3 % loss in both directions. */
    @Test fun tcpBulkWithLoss() {
        val hub = Hub(loss = 0.03, seed = 7)
        val a = stack(hub, 1, "10.0.0.10"); val b = stack(hub, 2, "10.0.0.20")
        val accept = b.listen(8080)
        val data = Random(3).nextBytes(3 * 1024 * 1024)
        val received = ByteArrayOutputStream()
        val server = thread {
            val c = accept.poll(10, TimeUnit.SECONDS)!!
            val buf = ByteArray(65536)
            while (true) { val n = c.read(buf, 0, buf.size, 20_000); if (n < 0) break; received.write(buf, 0, n) }
            c.write("OK".toByteArray(), 0, 2)
            c.close()
        }
        val s = StackSocketFactory(a) { null }.createSocket()
        s.connect(InetSocketAddress(NetStack.addr(ip("10.0.0.20")), 8080), 3000)
        s.soTimeout = 20_000
        s.getOutputStream().write(data)
        s.shutdownOutput()
        val reply = s.getInputStream().readBytes()
        server.join(30_000)
        s.close()
        assertEquals("OK", String(reply))
        assertEquals(data.size, received.size())
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(data), MessageDigest.getInstance("SHA-256").digest(received.toByteArray()))
    }

    @Test fun refusedAndSynScan() {
        val hub = Hub()
        val a = stack(hub, 1, "10.0.0.10"); val b = stack(hub, 2, "10.0.0.20")
        b.listen(22)
        val e = runCatching { a.connect(ip("10.0.0.20"), 23, 1000) }.exceptionOrNull()
        assertTrue("$e", e is java.net.ConnectException && e.message!!.contains("refused"))
        assertEquals(true, a.synProbe(ip("10.0.0.20"), 22, 1000))
        assertEquals(false, a.synProbe(ip("10.0.0.20"), 23, 1000))
        assertNull(a.synProbe(ip("10.0.0.99"), 22, 300))
    }

    @Test fun vlanSeparates() {
        val hub = Hub()
        val a = stack(hub, 1, "10.0.0.10", vlan = 10)
        stack(hub, 2, "10.0.0.20", vlan = 10)
        stack(hub, 3, "10.0.0.30", vlan = 0)
        assertEquals(Status.OK, a.ping(ip("10.0.0.20")).status)
        assertFalse(a.ping(ip("10.0.0.30"), timeoutMs = 300).status == Status.OK)
    }

    @Test fun arpScanAndConflict() {
        val hub = Hub()
        val a = stack(hub, 1, "10.0.0.10"); stack(hub, 2, "10.0.0.20"); stack(hub, 3, "10.0.0.30")
        val found = ArpScan.scan(a, (1L..254L).map { ip("10.0.0.0") + it }, 300)
        assertEquals(setOf(ip("10.0.0.20"), ip("10.0.0.30")), found.keys)
        assertEquals("02:00:00:00:00:03", found[ip("10.0.0.30")])
        assertEquals("02:00:00:00:00:02", ArpScan.probe(a, ip("10.0.0.20"), 300))
        assertNull(ArpScan.probe(a, ip("10.0.0.77"), 300))
        // a second device with our address
        stack(hub, 4, "10.0.0.10")
        a.arpRequest(ip("10.0.0.10"), ip("10.0.0.10"))
        Thread.sleep(200)
        assertNotNull(a.conflict)
    }

    /** Minimal DHCP server on a stack (test helper). */
    private fun dhcpServer(s: NetStack, offer: String, router: String) = thread(isDaemon = true) {
        val u = s.udp(67)
        while (true) {
            val r = u.receive(500) ?: continue
            val p = Dhcp.parse(r.data) ?: continue
            val type = if (p.type == Dhcp.DISCOVER) Dhcp.OFFER else if (p.type == Dhcp.REQUEST) Dhcp.ACK else continue
            val reply = Dhcp.build(type, p.xid, p.chaddr)
            reply[0] = 2
            B.put32(reply, 16, ip(offer)); B.put32(reply, 20, s.config.ip)
            // replace options: type, server id, mask, router, dns, lease
            val o = ByteArrayOutputStream()
            fun opt(c: Int, d: ByteArray) { o.write(c); o.write(d.size); o.write(d) }
            fun ip4(x: String) = ByteArray(4).also { B.put32(it, 0, ip(x)) }
            opt(53, byteArrayOf(type.toByte())); opt(54, ip4(Dhcp.ipStr(s.config.ip))); opt(1, ip4("255.255.255.0"))
            opt(3, ip4(router)); opt(6, ip4("10.0.0.53")); opt(51, byteArrayOf(0, 0, 0x0e, 0x10)); opt(15, "firma.lan".toByteArray()); o.write(255)
            val full = reply.copyOf(240) + o.toByteArray()
            u.send(InetAddress.getByName("255.255.255.255"), 68, full)
        }
    }

    @Test fun dhcpClientAndRogueServer() {
        val hub = Hub()
        val good = stack(hub, 2, "10.0.0.1"); val rogue = stack(hub, 3, "10.0.0.250")
        dhcpServer(good, "10.0.0.100", "10.0.0.1")
        val client = NetStack(hub.port(1)).also { closeMe += it }
        val lease = Dhcp.obtain(client, 5000)!!
        assertEquals(ip("10.0.0.100"), lease.config.ip)
        assertEquals(ip("10.0.0.1"), lease.config.gateway)
        assertEquals(listOf(ip("10.0.0.53")), lease.config.dns)
        assertEquals(3600L, lease.leaseSec)
        assertEquals("firma.lan", lease.config.domain)
        dhcpServer(rogue, "10.0.0.200", "10.0.0.250")
        Thread.sleep(300)   // let the second server open its port before the DISCOVER goes out
        val offers = Dhcp.test(client, 1500)
        assertEquals(setOf(ip("10.0.0.1"), ip("10.0.0.250")), offers.mapNotNull { it.serverId }.toSet())
        assertEquals("Router", Dhcp.optionNames[3])
        assertEquals("1 h 0 min", Dhcp.describe(51, byteArrayOf(0, 0, 0x0e, 0x10)))
    }

    @Test fun lldpCdpAndAdapter() {
        val hub = Hub()
        val adapter = LanAdapter("t", "Test", "Hub", hub.port(1)).also { closeMe += it }
        hub.inject(lldpFrame())
        hub.inject(cdpFrame())
        Thread.sleep(300)
        val ns = adapter.state.value.neighbors
        val l = ns.first { it.protocol == "LLDP" }
        assertEquals("sw-rack1", l.sysName)
        assertEquals("Gi1/0/7", l.portId)
        assertEquals("Büro 2.07", l.portDescr)
        assertEquals(20, l.vlan)
        assertEquals(30, l.voiceVlan)
        assertEquals("10.0.0.2", l.mgmtIp)
        assertEquals("Bridge/Switch, Router", l.capabilities)
        assertEquals("1000BASE-T Vollduplex", l.duplex)
        assertTrue(l.poe, l.poe.startsWith("PoE aktiv, Klasse 4"))
        assertEquals("00:1b:2c:00:00:01", l.chassis)
        val c = ns.first { it.protocol == "CDP" }
        assertEquals("sw-core.firma.lan", c.chassis)
        assertEquals("GigabitEthernet1/0/24", c.portId)
        assertEquals(99, c.vlan)
        assertEquals("cisco WS-C2960X-48FPD-L", c.platform)
        assertEquals("10.0.0.3", c.mgmtIp)
        assertEquals("Router, Switch", c.capabilities)
    }

    @Test fun pcapFile() {
        val hub = Hub()
        val adapter = LanAdapter("t", "Test", "Hub", hub.port(1)).also { closeMe += it }
        adapter.stack.config = IpConfig(ip("10.0.0.10"), 24)
        stack(hub, 2, "10.0.0.20")
        val f = File.createTempFile("cap", ".pcap")
        adapter.startCapture(f, PcapWriter.filterFor("all"), false)
        adapter.ping(ip("10.0.0.20"))
        val n = adapter.stopCapture()
        assertTrue("frames $n", n >= 4) // ARP request/reply, echo, echo reply
        val b = f.readBytes()
        assertEquals(0xA1B2C3D4L, B.u32le(b, 0))
        assertEquals(1L, B.u32le(b, 20))   // linktype Ethernet
        f.delete()
    }
}

// ---- LLDP / CDP test frames built byte by byte after IEEE 802.1AB and Cisco's CDP format ----
private fun tlv(o: ByteArrayOutputStream, type: Int, v: ByteArray) { val h = (type shl 9) or v.size; o.write(h shr 8); o.write(h and 255); o.write(v) }
private fun bytes(vararg x: Int) = x.map { it.toByte() }.toByteArray()

fun lldpFrame(): ByteArray {
    val o = ByteArrayOutputStream()
    tlv(o, 1, bytes(4) + B.mac("00:1b:2c:00:00:01"))                 // chassis: MAC
    tlv(o, 2, bytes(5) + "Gi1/0/7".toByteArray())                    // port: interface name
    tlv(o, 3, bytes(0, 120))
    tlv(o, 4, "Büro 2.07".toByteArray())
    tlv(o, 5, "sw-rack1".toByteArray())
    tlv(o, 6, "Cisco IOS Software, C2960X".toByteArray())
    tlv(o, 7, bytes(0, 0x14, 0, 0x14))                               // bridge + router
    tlv(o, 8, bytes(5, 1, 10, 0, 0, 2, 2, 0, 0, 0, 1, 0))           // mgmt IPv4 10.0.0.2
    tlv(o, 127, bytes(0x00, 0x80, 0xC2, 1, 0, 20))                   // PVID 20
    tlv(o, 127, bytes(0x00, 0x12, 0x0F, 1, 3, 0x6C, 0x01, 0, 30))   // MAC/PHY: 1000BASE-T FD
    tlv(o, 127, bytes(0x00, 0x12, 0x0F, 2, 0x0F, 1, 5, 0, 0, 0, 0x01, 0x2C))   // PoE enabled, class 4, 30.0 W
    tlv(o, 127, bytes(0x00, 0x12, 0xBB, 2, 1, 0x00, 30 shl 1, 0))     // LLDP-MED voice VLAN 30
    tlv(o, 0, ByteArray(0))
    return Eth.build(B.mac("01:80:c2:00:00:0e"), B.mac("00:1b:2c:00:00:07"), Eth.LLDP, o.toByteArray())
}

fun cdpFrame(): ByteArray {
    val t = ByteArrayOutputStream()
    fun ctlv(type: Int, v: ByteArray) { t.write(type shr 8); t.write(type and 255); val l = v.size + 4; t.write(l shr 8); t.write(l and 255); t.write(v) }
    ctlv(0x01, "sw-core.firma.lan".toByteArray())
    ctlv(0x02, bytes(0, 0, 0, 1, 1, 1, 0xCC, 0, 4, 10, 0, 0, 3))
    ctlv(0x03, "GigabitEthernet1/0/24".toByteArray())
    ctlv(0x04, bytes(0, 0, 0, 0x09))
    ctlv(0x06, "cisco WS-C2960X-48FPD-L".toByteArray())
    ctlv(0x0A, bytes(0, 99))
    ctlv(0x0B, bytes(1))
    val cdp = bytes(2, 180, 0, 0) + t.toByteArray()
    val llc = bytes(0xAA, 0xAA, 3, 0, 0, 0x0C, 0x20, 0x00) + cdp
    val f = ByteArray(14 + llc.size)
    System.arraycopy(Lldp.CDP_MAC, 0, f, 0, 6)
    System.arraycopy(B.mac("00:1b:2c:00:00:18"), 0, f, 6, 6)
    B.put16(f, 12, llc.size)
    System.arraycopy(llc, 0, f, 14, llc.size)
    return f
}
