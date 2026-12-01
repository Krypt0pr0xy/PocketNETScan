package app.pocketnetscan

import app.pocketnetscan.net.Discovered
import app.pocketnetscan.net.Dns
import app.pocketnetscan.net.FoundBy
import app.pocketnetscan.net.Host
import app.pocketnetscan.net.HostRange
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.Mac
import app.pocketnetscan.net.Mdns
import app.pocketnetscan.net.Neighbors
import app.pocketnetscan.net.NetBios
import app.pocketnetscan.net.Oui
import app.pocketnetscan.net.Ssdp
import app.pocketnetscan.net.UsbInfo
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

/** Answers every datagram on loopback with [answer] (like a device on the network). */
private fun responder(answer: (ByteArray) -> ByteArray): DatagramSocket {
    val s = DatagramSocket(0, InetAddress.getLoopbackAddress())
    thread(isDaemon = true) {
        val buf = ByteArray(2048)
        try {
            while (true) {
                val p = DatagramPacket(buf, buf.size)
                s.receive(p)
                val a = answer(p.data.copyOf(p.length))
                s.send(DatagramPacket(a, a.size, p.address, p.port))
            }
        } catch (_: Exception) {}
    }
    return s
}

private fun ByteArrayOutputStream.u16(v: Int) { write(v shr 8); write(v and 255) }

/** NetBIOS node status answer as Windows sends it. */
fun netbiosAnswer(mac: ByteArray): ByteArray {
    val b = ByteArrayOutputStream()
    b.u16(0x4E53); b.u16(0x8400); b.u16(0); b.u16(1); b.u16(0); b.u16(0)
    b.write(NetBios.encodeName("*", 0))
    b.u16(0x21); b.u16(1); b.u16(0); b.u16(0)
    val names = listOf(Triple("DESKTOP-RACK01", 0x00, 0x0400), Triple("FIRMA", 0x00, 0x8400), Triple("DESKTOP-RACK01", 0x20, 0x0400))
    b.u16(1 + names.size * 18 + 46)
    b.write(names.size)
    for ((n, suffix, flags) in names) {
        b.write(n.padEnd(15, ' ').toByteArray()); b.write(suffix); b.u16(flags)
    }
    b.write(mac)
    b.write(ByteArray(40))
    return b.toByteArray()
}

/** mDNS answer to a reverse query, with a compressed name (pointer to the question). */
fun mdnsAnswer(query: ByteArray, host: String): ByteArray {
    val b = ByteArrayOutputStream()
    b.write(query, 0, 2); b.u16(0x8400); b.u16(1); b.u16(1); b.u16(0); b.u16(0)
    b.write(query, 12, query.size - 12)   // question
    b.u16(0xC00C); b.u16(Dns.PTR); b.u16(1); b.u16(0); b.u16(120)
    val rd = ByteArrayOutputStream()
    for (l in host.split('.')) { rd.write(l.length); rd.write(l.toByteArray()) }
    rd.write(0)
    b.u16(rd.size()); b.write(rd.toByteArray())
    return b.toByteArray()
}

class NetBiosTest {
    @Test fun request() {
        val r = NetBios.request()
        assertEquals(50, r.size)
        assertEquals("CK" + "A".repeat(30), String(r, 13, 32))
    }

    @Test fun parse() {
        val info = NetBios.parse(netbiosAnswer(byteArrayOf(0x00, 0x15, 0x5d, 0x01, 0x02, 0x03)))!!
        assertEquals("DESKTOP-RACK01", info.name)
        assertEquals("FIRMA", info.group)
        assertEquals("00:15:5d:01:02:03", info.mac)
        assertNull(NetBios.parse(ByteArray(5)))
        assertNull(NetBios.parse(NetBios.request())) // a request is not an answer
    }

    @Test fun sambaZeroMac() {
        assertEquals("", NetBios.parse(netbiosAnswer(ByteArray(6)))!!.mac)
    }

    @Test fun scanOverUdp() = runBlocking {
        val dev = responder { netbiosAnswer(byteArrayOf(0x00, 0x15, 0x5d, 0x01, 0x02, 0x03)) }
        val res = NetBios.scan(listOf(InetAddress.getLoopbackAddress()), waitMs = 500, port = dev.localPort)
        dev.close()
        assertEquals("DESKTOP-RACK01", res[Ipv4.parse("127.0.0.1")]?.name)
    }
}

class DnsMdnsTest {
    @Test fun reverseName() {
        assertEquals("20.1.168.192.in-addr.arpa", Dns.reverseName(Ipv4.parse("192.168.1.20")!!))
    }

    @Test fun parseCompressed() {
        val q = Dns.query("20.1.168.192.in-addr.arpa", Dns.PTR, id = 7)
        val a = Dns.answers(mdnsAnswer(q, "drucker-buero.local"))
        assertEquals(1, a.size)
        assertEquals("20.1.168.192.in-addr.arpa", a[0].name)
        assertEquals("drucker-buero.local", a[0].data)
        assertTrue(Dns.answers(ByteArray(3)).isEmpty())
    }

    @Test fun pointerLoopDoesNotHang() {
        val d = byteArrayOf(0, 0, 0x84.toByte(), 0, 0, 0, 0, 1, 0, 0, 0, 0, 0xC0.toByte(), 12)
        assertTrue(Dns.answers(d).isEmpty())
    }

    @Test fun mdnsOverUdp() = runBlocking {
        val dev = responder { q -> mdnsAnswer(q, "nas.local") }
        val res = Mdns.names(listOf(InetAddress.getLoopbackAddress()), waitMs = 500, port = dev.localPort)
        dev.close()
        assertEquals("nas.local", res[Ipv4.parse("127.0.0.1")])
    }
}

class SsdpTest {
    private val answer = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nLOCATION: http://192.168.1.1:49000/igddesc.xml\r\n" +
        "SERVER: FRITZ!Box 7590 UPnP/1.0 AVM FRITZ!Box 7590 154.07.57\r\nST: upnp:rootdevice\r\nUSN: uuid:abc::upnp:rootdevice\r\n\r\n"

    @Test fun parse() {
        val a = Ssdp.parse(answer.toByteArray())!!
        assertEquals("http://192.168.1.1:49000/igddesc.xml", a.location)
        assertTrue(a.server.startsWith("FRITZ!Box"))
        assertEquals("upnp:rootdevice", a.st)
        assertNull(Ssdp.parse("M-SEARCH * HTTP/1.1\r\n\r\n".toByteArray()))
    }

    @Test fun description() {
        val xml = """<?xml version="1.0"?><root><device><deviceType>urn:x</deviceType>
            <friendlyName>NAS Keller</friendlyName><manufacturer>Synology &amp; Co</manufacturer>
            <modelName>DS920+</modelName><modelNumber>DS920+</modelNumber></device></root>"""
        val d = Ssdp.parseDescription(xml, "Linux")
        assertEquals("NAS Keller", d.friendlyName)
        assertEquals("Synology & Co", d.manufacturer)
        assertEquals("DS920+", d.model)
    }

    @Test fun searchOverUdp() = runBlocking {
        val dev = responder { answer.toByteArray() }
        val res = Ssdp.search(waitMs = 500, target = InetAddress.getLoopbackAddress(), port = dev.localPort)
        dev.close()
        assertEquals("upnp:rootdevice", res[Ipv4.parse("127.0.0.1")]?.st)
    }
}

class MacOuiTest {
    // unit tests run in the module directory
    private val oui by lazy { File("src/main/assets/oui.txt.gz").inputStream().use { Oui.load(it) } }

    @Test fun normalize() {
        assertEquals("b8:27:eb:12:34:56", Mac.normalize("B8-27-EB-12-34-56"))
        assertEquals("b8:27:eb:12:34:56", Mac.normalize("b827.eb12.3456"))
        assertNull(Mac.normalize("12:34"))
        assertTrue(Mac.isRandom("da:a1:19:00:00:01"))
        assertFalse(Mac.isRandom("b8:27:eb:00:00:01"))
    }

    @Test fun vendors() {
        assertTrue(oui.size > 30000)
        assertEquals("Raspberry Pi Foundation", oui.vendor("B8:27:EB:01:02:03"))
        assertEquals("VMware", oui.vendor("00:0c:29:aa:bb:cc"))
        assertEquals("", oui.vendor("da:a1:19:00:00:01")) // private MAC: no manufacturer
    }

    @Test fun neighborTables() {
        val proc = """IP address       HW type     Flags       HW address            Mask     Device
192.168.1.1      0x1         0x2         aa:bb:cc:dd:ee:ff     *        wlan0
192.168.1.9      0x1         0x0         00:00:00:00:00:00     *        wlan0
"""
        assertEquals(mapOf(Ipv4.parse("192.168.1.1")!! to "aa:bb:cc:dd:ee:ff"), Neighbors.parseProcArp(proc))
        val ip = "192.168.1.1 dev wlan0 lladdr aa:bb:cc:dd:ee:ff REACHABLE\n192.168.1.5 dev wlan0  FAILED\n" +
            "192.168.1.7 dev wlan0 lladdr 11:22:33:44:55:66 STALE\nfe80::1 dev wlan0 lladdr aa:bb:cc:dd:ee:ff router STALE\n"
        val m = Neighbors.parseIpNeigh(ip)
        assertEquals(2, m.size)
        assertEquals("11:22:33:44:55:66", m[Ipv4.parse("192.168.1.7")])
    }

    @Test fun usbChips() {
        assertEquals("Realtek RTL8153 (1 Gbit/s)", UsbInfo.chip(0x0bda, 0x8153))
        assertEquals("ASIX AX88179 (1 Gbit/s)", UsbInfo.chip(0x0b95, 0x1790))
        assertEquals("", UsbInfo.chip(0x1234, 0x5678))
    }
}

class MergeTest {
    @Test fun merge() {
        val range = HostRange.parse("192.168.1.0/24")!!
        val gw = Ipv4.parse("192.168.1.1")!!
        val pc = Ipv4.parse("192.168.1.20")!!
        val outside = Ipv4.parse("10.0.0.1")!!
        val oui = File("src/main/assets/oui.txt.gz").inputStream().use { Oui.load(it) }
        val d = Discovered(
            arp = mapOf(gw to "b8:27:eb:00:00:01"),
            netbios = mapOf(pc to NetBios.Info("PC-20", "FIRMA", "00:15:5d:01:02:03"), outside to NetBios.Info("X", "", "")),
            mdns = mapOf(gw to "router.local"),
            ssdp = mapOf(gw to Ssdp.Answer("http://192.168.1.1/x.xml", "Linux UPnP", "upnp:rootdevice")),
            upnp = mapOf(gw to Ssdp.Device("Router", "AVM", "FRITZ!Box 7590", "Linux UPnP")),
        )
        val res = d.merge(listOf(Host(gw, 3, FoundBy.PING)), range, oui)
        assertEquals(2, res.size) // outside of the range is not added
        val g = res.first { it.ip == gw }
        assertEquals("b8:27:eb:00:00:01", g.mac)
        assertEquals("Raspberry Pi Foundation", g.vendor)
        assertEquals("router", g.displayName)
        assertEquals("AVM FRITZ!Box 7590", g.upnpModel)
        val p = res.first { it.ip == pc }
        assertEquals(FoundBy.NETBIOS, p.foundBy)
        assertEquals("PC-20", p.displayName)
        assertEquals("Microsoft", p.vendor)
        assertNotNull(p.sources)
    }
}
