package app.pocketnetscan

import app.pocketnetscan.net.Ber
import app.pocketnetscan.net.DeviceType
import app.pocketnetscan.net.Discovered
import app.pocketnetscan.net.DnsSd
import app.pocketnetscan.net.FoundBy
import app.pocketnetscan.net.Host
import app.pocketnetscan.net.HostRange
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.MdnsService
import app.pocketnetscan.net.Oui
import app.pocketnetscan.net.Snmp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.concurrent.thread

private fun hex(b: ByteArray) = b.joinToString(" ") { "%02x".format(it) }

private val oidOrder = Comparator<String> { a, b ->
    val x = a.split('.').map { it.toLong() }; val y = b.split('.').map { it.toLong() }
    for (i in 0 until minOf(x.size, y.size)) if (x[i] != y[i]) return@Comparator x[i].compareTo(y[i])
    x.size - y.size
}

/** Tiny SNMP agent (v1/v2c, GET/GETNEXT/GETBULK) on loopback, answering from [mib]. */
private class FakeAgent(val community: String, mibIn: Map<String, ByteArray>) {
    val mib: java.util.TreeMap<String, ByteArray> = java.util.TreeMap<String, ByteArray>(oidOrder).apply { putAll(mibIn) }
    val socket = DatagramSocket(0, InetAddress.getLoopbackAddress())
    val port get() = socket.localPort
    var requests = 0

    init {
        thread(isDaemon = true) {
            val buf = ByteArray(4096)
            try {
                while (true) {
                    val p = DatagramPacket(buf, buf.size)
                    socket.receive(p)
                    requests++
                    val a = answer(buf.copyOf(p.length)) ?: continue
                    socket.send(DatagramPacket(a, a.size, p.address, p.port))
                }
            } catch (_: Exception) {}
        }
    }

    fun answer(req: ByteArray): ByteArray? {
        val msg = Ber.read(req, 0).children()
        val version = msg[0].long()
        if (String(msg[1].bytes()) != community) return null   // wrong community: agents stay silent
        val pdu = msg[2]
        val f = pdu.children()
        val oids = f[3].children().map { it.children()[0].oid() }
        val out = mutableListOf<Pair<String, ByteArray>>()
        fun next(o: String) = mib.keys.firstOrNull { oidOrder.compare(it, o) > 0 }
        when (pdu.tag) {
            Snmp.GET -> oids.forEach { o -> out += o to (mib[o] ?: Ber.tlv(Ber.NO_SUCH_OBJECT, ByteArray(0))) }
            Snmp.GETNEXT -> oids.forEach { o -> val n = next(o); out += if (n == null) o to Ber.tlv(Ber.END_OF_MIB, ByteArray(0)) else n to mib[n]!! }
            Snmp.GETBULK -> {
                var cur = oids[0]
                repeat(f[2].long().toInt()) {
                    val n = next(cur)
                    if (n == null) { out += cur to Ber.tlv(Ber.END_OF_MIB, ByteArray(0)); return@repeat }
                    out += n to mib[n]!!; cur = n
                }
            }
        }
        val vbs = out.map { (o, v) -> Ber.seq(Ber.oid(o), v) }.toTypedArray()
        return Ber.seq(Ber.int(version), Ber.octets(community.toByteArray()),
            Ber.tlv(Snmp.RESPONSE, Ber.int(f[0].long()) + Ber.int(0) + Ber.int(0) + Ber.seq(*vbs)))
    }

    fun close() = socket.close()
}

private fun str(s: String) = Ber.octets(s.toByteArray())

/** A 3-port switch. */
private fun switchMib(): Map<String, ByteArray> = buildMap {
    put("1.3.6.1.2.1.1.1.0", str("Cisco IOS Software, C2960X Software"))
    put("1.3.6.1.2.1.1.2.0", Ber.oid("1.3.6.1.4.1.9.1.1208"))
    put("1.3.6.1.2.1.1.3.0", Ber.int(8640000 + 366100, Ber.TIMETICKS))
    put("1.3.6.1.2.1.1.4.0", str("IT"))
    put("1.3.6.1.2.1.1.5.0", str("sw-rack1"))
    put("1.3.6.1.2.1.1.6.0", str("Serverraum Rack 1"))
    val ports = listOf(Triple("GigabitEthernet1/0/1", "Uplink Core", 1), Triple("GigabitEthernet1/0/2", "Drucker 2.OG", 2), Triple("Vlan1", "", 1))
    ports.forEachIndexed { i, (name, alias, oper) ->
        val idx = 10101 + i
        put("1.3.6.1.2.1.2.2.1.2.$idx", str(name))
        put("1.3.6.1.2.1.2.2.1.5.$idx", Ber.int(1_000_000_000, Ber.GAUGE32))
        put("1.3.6.1.2.1.2.2.1.6.$idx", Ber.octets(byteArrayOf(0, 0x1b, 0x2c, 0, 0, (i + 1).toByte())))
        put("1.3.6.1.2.1.2.2.1.7.$idx", Ber.int(1))
        put("1.3.6.1.2.1.2.2.1.8.$idx", Ber.int(oper.toLong()))
        put("1.3.6.1.2.1.31.1.1.1.1.$idx", str("Gi1/0/${i + 1}"))
        put("1.3.6.1.2.1.31.1.1.1.15.$idx", Ber.int(1000, Ber.GAUGE32))
        put("1.3.6.1.2.1.31.1.1.1.18.$idx", str(alias))
    }
    put("1.3.6.1.2.1.4.1.0", Ber.int(1)) // something after the interface tables
}

class SnmpTest {
    @Test fun knownRequestBytes() {
        // SNMPv2c GetRequest sysDescr.0, community "public", request-id 1 (as captured from net-snmp, with minimal integers)
        val expected = "30 26 02 01 01 04 06 70 75 62 6c 69 63 a0 19 02 01 01 02 01 00 02 01 00 30 0e 30 0c 06 08 2b 06 01 02 01 01 01 00 05 00"
        assertEquals(expected, hex(Snmp("public", true).request(Snmp.GET, listOf("1.3.6.1.2.1.1.1.0"), 1)))
    }

    @Test fun oidRoundTrip() {
        for (o in listOf("1.3.6.1.2.1.1.1.0", "1.3.6.1.4.1.9.1.1208", "1.3.6.1.4.1.2636.3.1.2.1.1", "2.999.4294967295.128.16383")) {
            assertEquals(o, Ber.read(Ber.oid(o), 0).oid())
        }
        assertEquals(-129L, Ber.read(Ber.int(-129), 0).long())
        assertEquals(4_000_000_000L, Ber.read(Ber.int(4_000_000_000, Ber.GAUGE32), 0).long())
        assertEquals("3 T 02:01:01", Snmp.ticks((3 * 86400 + 7261) * 100L))
    }

    @Test fun longLength() {
        val big = ByteArray(300) { 'x'.code.toByte() }
        val n = Ber.read(Ber.octets(big), 0)
        assertEquals(300, n.len)
    }

    @Test fun systemAndInterfacesV2c() = runBlocking {
        val agent = FakeAgent("geheim", switchMib())
        val c = Snmp("geheim", true, port = agent.port, timeoutMs = 500)
        val lo = InetAddress.getLoopbackAddress()
        val sys = c.system(lo)!!
        assertEquals("sw-rack1", sys.name)
        assertEquals("Serverraum Rack 1", sys.location)
        assertEquals("1.3.6.1.4.1.9.1.1208", sys.objectId)
        assertEquals("1 T 01:01:01", sys.uptime)
        val ifs = c.interfaces(lo)
        assertEquals(3, ifs.size)
        assertEquals("Gi1/0/1", ifs[0].name)
        assertEquals("Uplink Core", ifs[0].alias)
        assertEquals(true, ifs[0].up)
        assertEquals(false, ifs[1].up)
        assertEquals(1000L, ifs[0].mbps)
        assertEquals("00:1b:2c:00:00:01", ifs[0].mac)
        agent.close()
    }

    @Test fun walkV1UsesGetNext() = runBlocking {
        val agent = FakeAgent("public", switchMib())
        val rows = Snmp("public", false, port = agent.port, timeoutMs = 500).walk(InetAddress.getLoopbackAddress(), Snmp.IF_DESCR)
        assertEquals(3, rows.size)
        assertEquals(4, agent.requests) // 3 rows + the one that leaves the table
        agent.close()
    }

    @Test fun wrongCommunityTimesOut() = runBlocking {
        val agent = FakeAgent("geheim", switchMib())
        assertNull(Snmp("public", true, port = agent.port, timeoutMs = 200, retries = 0).system(InetAddress.getLoopbackAddress()))
        agent.close()
    }

    @Test fun scanMany() = runBlocking {
        val agent = FakeAgent("public", switchMib())
        val res = Snmp.scan(listOf(InetAddress.getLoopbackAddress()), port = agent.port, waitMs = 500)
        assertEquals("sw-rack1", res[Ipv4.parse("127.0.0.1")]?.name)
        agent.close()
    }
}

private fun ByteArrayOutputStream.u16(v: Int) { write(v shr 8); write(v and 255) }
private fun ByteArrayOutputStream.name(n: String) { for (l in n.split('.')) { val b = l.toByteArray(); write(b.size); write(b) }; write(0) }
private fun ByteArrayOutputStream.rr(name: String, type: Int, rd: ByteArray) { name(name); u16(type); u16(1); u16(0); u16(120); u16(rd.size); write(rd) }
private fun rdName(n: String) = ByteArrayOutputStream().apply { name(n) }.toByteArray()

/** mDNS responder of a printer: answers the meta query and the _ipp._tcp browse. */
private fun printerResponder(): DatagramSocket {
    val s = DatagramSocket(0, InetAddress.getLoopbackAddress())
    thread(isDaemon = true) {
        val buf = ByteArray(2048)
        try {
            while (true) {
                val p = DatagramPacket(buf, buf.size)
                s.receive(p)
                val q = buf.copyOf(p.length)
                val qname = app.pocketnetscan.net.Dns.readName(q, 12).first
                val b = ByteArrayOutputStream()
                b.write(q, 0, 2); b.u16(0x8400); b.u16(0)
                if (qname == DnsSd.META) {
                    b.u16(2); b.u16(0); b.u16(0)
                    b.rr(DnsSd.META, 12, rdName("_ipp._tcp.local"))
                    b.rr(DnsSd.META, 12, rdName("_http._tcp.local"))
                } else {
                    val inst = "Drucker Buero._ipp._tcp.local"
                    val srv = ByteArrayOutputStream().apply { u16(0); u16(0); u16(631); name("brother.local") }.toByteArray()
                    val txt = ByteArrayOutputStream().apply { for (t in listOf("ty=Brother HL-L2350DW", "rp=ipp/print")) { write(t.length); write(t.toByteArray()) } }.toByteArray()
                    b.u16(1); b.u16(0); b.u16(2)
                    b.rr("_ipp._tcp.local", 12, rdName(inst))
                    b.rr(inst, 33, srv)
                    b.rr(inst, 16, txt)
                }
                val a = b.toByteArray()
                s.send(DatagramPacket(a, a.size, p.address, p.port))
            }
        } catch (_: Exception) {}
    }
    return s
}

class DnsSdTest {
    @Test fun browsePrinter() = runBlocking {
        val r = printerResponder()
        val res = DnsSd.browse(listOf(InetAddress.getLoopbackAddress()), port = r.localPort, multicast = null, waitMs = 500)
        r.close()
        val svc = res[Ipv4.parse("127.0.0.1")]!!
        val ipp = svc.first { it.type == "_ipp._tcp" }
        assertEquals("Drucker Buero", ipp.instance)
        assertEquals(631, ipp.port)
        assertEquals("Brother HL-L2350DW", ipp.txt["ty"])
        assertEquals("Drucker (IPP)", ipp.label)
    }

    @Test fun labels() {
        assertEquals("Chromecast", DnsSd.label("_googlecast._tcp"))
        assertEquals("foo", DnsSd.label("_foo._tcp"))
    }
}

class DeviceTypeTest {
    private val ip = Ipv4.parse("192.168.1.50")!!
    private fun h(vendor: String = "", services: List<String> = emptyList(), netbios: String = "", upnp: String = "", snmp: String = "",
                  mac: String = "", port: Int = 0) =
        Host(ip, 1, FoundBy.PING, probePort = port, vendor = vendor, netbios = netbios, upnpModel = upnp, snmpDescr = snmp, mac = mac,
            services = services.map { MdnsService(it, "x") })

    @Test fun guesses() {
        assertEquals(DeviceType.ROUTER, DeviceType.guess(h(), isGateway = true))
        assertEquals(DeviceType.NETWORK, DeviceType.guess(h(snmp = "Cisco IOS Software, C2960X")))
        assertEquals(DeviceType.PRINTER, DeviceType.guess(h(services = listOf("_ipp._tcp"))))
        assertEquals(DeviceType.PRINTER, DeviceType.guess(h(port = 9100)))
        assertEquals(DeviceType.NAS, DeviceType.guess(h(vendor = "Synology Incorporated")))
        assertEquals(DeviceType.CAMERA, DeviceType.guess(h(vendor = "Hangzhou Hikvision Digital Technology")))
        assertEquals(DeviceType.CHROMECAST, DeviceType.guess(h(services = listOf("_googlecast._tcp"))))
        assertEquals(DeviceType.WINDOWS, DeviceType.guess(h(netbios = "DESKTOP-1")))
        assertEquals(DeviceType.IOT, DeviceType.guess(h(vendor = "Espressif")))
        assertEquals(DeviceType.NETWORK, DeviceType.guess(h(vendor = "Ubiquiti")))
        assertEquals(DeviceType.PHONE, DeviceType.guess(h(mac = "da:a1:19:00:00:01")))
        assertEquals(DeviceType.SERVER, DeviceType.guess(h(vendor = "Raspberry Pi Trading")))
        assertEquals(DeviceType.UNKNOWN, DeviceType.guess(h()))
        val mac = Host(ip, 1, FoundBy.MDNS, services = listOf(MdnsService("_device-info._tcp", "MacBook", txt = mapOf("model" to "MacBookPro18,3"))))
        assertEquals(DeviceType.APPLE_COMPUTER, DeviceType.guess(mac))
        assertEquals("MacBookPro18,3", mac.appleModel)
    }

    /** Cases from the device test 21.12.2026: Shelly Gen3, ZimaOS and a Linux Samba server all answer NetBIOS. */
    @Test fun netbiosIsNotAlwaysWindows() {
        assertEquals(DeviceType.IOT, DeviceType.guess(h(netbios = "SHELLY1PMMINIG3")))
        assertEquals(DeviceType.IOT, DeviceType.guess(Host(ip, 1, FoundBy.MDNS, mdns = "Shelly1PMMiniG3-48F6EEBB0634.local")))
        val zima = Host(ip, 1, FoundBy.PING, netbios = "ZIMAOS", upnpModel = "IceWhale Technology ZimaCube ZimaOS v1.6.2",
            services = listOf(MdnsService("_device-info._tcp", "ZIMAOS", txt = mapOf("model" to "TimeCapsule6,106"))))
        assertEquals(DeviceType.NAS, DeviceType.guess(zima))
        val samba = Host(ip, 1, FoundBy.PING, netbios = "CLAUDEWORKSPACE", openPorts = listOf(22, 445),
            services = listOf(MdnsService("_device-info._tcp", "claudeWorkspace", txt = mapOf("model" to "MacSamba"))))
        assertEquals(DeviceType.SERVER, DeviceType.guess(samba))
        assertEquals(DeviceType.WINDOWS, DeviceType.guess(Host(ip, 1, FoundBy.PING, netbios = "DESKTOP-1", openPorts = listOf(445, 3389))))
    }

    /** Report 23.12.2026: "Chromecast/1.6.18" in the SSDP server header → Chromecast, name from the cast service. */
    @Test fun chromecast() {
        val tv = Host(ip, 1, FoundBy.MDNS, mdns = "Android-3.local", server = "Linux/4.9.237-1-6pre, UPnP/1.0, Chromecast/1.6.18",
            services = listOf(MdnsService("_androidtvremote2._tcp", "M387_QL (3)", 6466),
                MdnsService("_googlecast._tcp", "M387_QL-a058dbe593a", 8009, mapOf("fn" to "Wohnzimmer", "md" to "M387_QL"))))
        assertEquals(DeviceType.CHROMECAST, DeviceType.guess(tv))
        assertEquals("Wohnzimmer", tv.displayName)
        assertEquals("M387_QL", tv.castModel)
        assertEquals(DeviceType.CHROMECAST, DeviceType.guess(Host(ip, 1, FoundBy.SSDP, server = "Linux, UPnP/1.0, Chromecast/1.5")))
        assertEquals("Wohnzimmer-PC", Host(ip, 1, FoundBy.MDNS, mdns = "Wohnzimmer-PC.local").displayName)
    }

    /** Report 23.12.2026: a MacBook (AirPlay receiver on port 5000) was shown as "TV" with a "Synology" tag. */
    @Test fun macWithAirPlayIsNoTvAndNoSynology() {
        val mac = Host(ip, 1, FoundBy.MDNS, mdns = "MacBook-Air-von-Test.local", openPorts = listOf(5000),
            services = listOf(MdnsService("_airplay._tcp", "MacBook Air von Test"), MdnsService("_raop._tcp", "x@MacBook Air")))
        assertEquals(DeviceType.APPLE_COMPUTER, DeviceType.guess(mac))
        assertEquals("AirPlay", app.pocketnetscan.net.Ports.name(5000, mac))
        assertEquals("AirPlay", app.pocketnetscan.net.Ports.short(5000, mac))
        assertEquals(null, app.pocketnetscan.net.Ports.action(5000, "192.168.1.50", mac))
        val byModel = Host(ip, 1, FoundBy.MDNS, services = listOf(MdnsService("_airplay._tcp", "Wohnzimmer", txt = mapOf("model" to "Mac14,2"))))
        assertEquals(DeviceType.APPLE_COMPUTER, DeviceType.guess(byModel))
        val tv = Host(ip, 1, FoundBy.MDNS, services = listOf(MdnsService("_airplay._tcp", "TV", txt = mapOf("model" to "AppleTV11,1"))))
        assertEquals(DeviceType.MEDIA, DeviceType.guess(tv))
        val lgTv = Host(ip, 1, FoundBy.MDNS, services = listOf(MdnsService("_airplay._tcp", "LG webOS TV", txt = mapOf("model" to "OLED55"))))
        assertEquals(DeviceType.MEDIA, DeviceType.guess(lgTv))
        val syno = Host(ip, 1, FoundBy.PING, vendor = "Synology Incorporated", openPorts = listOf(5000, 5001))
        assertEquals("Synology DSM", app.pocketnetscan.net.Ports.name(5000, syno))
        assertEquals("Web/UPnP", app.pocketnetscan.net.Ports.name(5000, Host(ip, 1, FoundBy.PING)))
    }

    @Test fun mergeSetsTypeAndSnmp() {
        val oui = File("src/main/assets/oui.txt.gz").inputStream().use { Oui.load(it) }
        val sw = Ipv4.parse("192.168.1.2")!!
        val d = Discovered(snmp = mapOf(sw to Snmp.SystemInfo("Cisco IOS Software", "", "", "", "sw-rack1", "Rack 1")),
            services = mapOf(ip to listOf(MdnsService("_ipp._tcp", "Drucker", 631))), gateway = Ipv4.parse("192.168.1.1"))
        val res = d.merge(emptyList(), HostRange.parse("192.168.1.0/24")!!, oui)
        val s = res.first { it.ip == sw }
        assertEquals(DeviceType.NETWORK, s.type)
        assertEquals("sw-rack1", s.displayName)
        assertEquals(FoundBy.SNMP, s.foundBy)
        assertEquals(DeviceType.PRINTER, res.first { it.ip == ip }.type)
        assertEquals("Drucker", res.first { it.ip == ip }.displayName)
    }

    @Test fun derivedBssidVendor() {
        val oui = File("src/main/assets/oui.txt.gz").inputStream().use { Oui.load(it) }
        assertEquals("Raspberry Pi Foundation" to false, oui.vendorGuess("b8:27:eb:00:00:01"))
        // extra SSID of the same AP: locally administered bit set on the first byte (b8 -> ba)
        assertEquals("Raspberry Pi Foundation" to true, oui.vendorGuess("ba:27:eb:00:00:01"))
        assertFalse(oui.vendorGuess("12:34:56:00:00:01").first.isNotEmpty() && !oui.vendorGuess("12:34:56:00:00:01").second)
        assertNotNull(oui.vendorGuess("zz"))
        assertTrue(oui.vendorGuess("zz").first.isEmpty())
    }
}
