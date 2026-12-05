package app.pocketnetscan

import app.pocketnetscan.net.Band
import app.pocketnetscan.net.Banner
import app.pocketnetscan.net.HostRange
import app.pocketnetscan.net.HostScanner
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.PortScanner
import app.pocketnetscan.net.PortState
import app.pocketnetscan.net.Ports
import app.pocketnetscan.net.Subnet
import app.pocketnetscan.net.WifiAp
import app.pocketnetscan.net.WifiMath
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withPermit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class WifiMathTest {
    @Test fun portTags() {
        assertEquals("SSH", Ports.short(22))
        assertEquals("Drucker", Ports.short(9100))          // details in brackets dropped
        assertEquals("8123", Ports.short(8123))             // "Home Assistant" too long for a tag
        assertEquals("12345", Ports.short(12345))           // unknown port
        assertEquals("SMB", Ports.short(139))               // last part of "NetBIOS/SMB"
        assertEquals("Printer", Ports.short(9100) { if (it == "Drucker (RAW)") "Printer (RAW)" else it })
        assertTrue(Ports.quick.all { Ports.name(it).isNotEmpty() })
    }

    @Test fun channels() {
        assertEquals(1, WifiMath.channel(2412))
        assertEquals(6, WifiMath.channel(2437))
        assertEquals(13, WifiMath.channel(2472))
        assertEquals(14, WifiMath.channel(2484))
        assertEquals(36, WifiMath.channel(5180))
        assertEquals(100, WifiMath.channel(5500))
        assertEquals(165, WifiMath.channel(5825))
        assertEquals(1, WifiMath.channel(5955))   // 6 GHz
        assertEquals(37, WifiMath.channel(6135))
        assertEquals(2, WifiMath.channel(5935))
    }

    @Test fun bands() {
        assertEquals(Band.GHZ_2_4, WifiMath.band(2437))
        assertEquals(Band.GHZ_5, WifiMath.band(5180))
        assertEquals(Band.GHZ_6, WifiMath.band(6135))
    }

    @Test fun security() {
        assertEquals("WPA2", WifiMath.security("[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]"))
        assertEquals("WPA2/WPA3", WifiMath.security("[RSN-PSK+SAE-CCMP][ESS]"))
        assertEquals("WPA3", WifiMath.security("[RSN-SAE-CCMP][ESS][MFPR]"))
        assertEquals("WPA/WPA2", WifiMath.security("[WPA-PSK-CCMP+TKIP][WPA2-PSK-CCMP+TKIP][ESS]"))
        assertEquals("WPA2-Enterprise", WifiMath.security("[WPA2-EAP/SHA1-CCMP][RSN-EAP/SHA1-CCMP][ESS]"))
        assertEquals("WEP", WifiMath.security("[WEP][ESS]"))
        assertEquals("Offen", WifiMath.security("[ESS]"))
        assertEquals("OWE", WifiMath.security("[RSN-OWE-CCMP][ESS]"))
    }

    @Test fun qualityAndBars() {
        assertEquals(100, WifiMath.quality(-40))
        assertEquals(50, WifiMath.quality(-75))
        assertEquals(0, WifiMath.quality(-105))
        assertEquals(4, WifiMath.bars(-50))
        assertEquals(0, WifiMath.bars(-90))
    }

    @Test fun span() {
        val ap = WifiAp("x", "aa", -60, 5180, 5210, 80, "", 5)
        assertEquals(5170 to 5250, WifiMath.span(ap))
        val ap24 = WifiAp("y", "bb", -60, 2437, 2437, 20, "", 4)
        assertEquals(2426 to 2448, WifiMath.span(ap24))
    }
}

class Ipv4Test {
    @Test fun parseFormat() {
        assertEquals(0xC0A80101L, Ipv4.parse("192.168.1.1"))
        assertEquals("192.168.1.1", Ipv4.format(0xC0A80101L))
        assertEquals("255.255.255.255", Ipv4.format(Ipv4.parse("255.255.255.255")!!))
        assertNull(Ipv4.parse("256.1.1.1"))
        assertNull(Ipv4.parse("1.2.3"))
        assertNull(Ipv4.parse("01.2.3.4"))
        assertNull(Ipv4.parse("a.b.c.d"))
    }

    @Test fun subnet() {
        val s = Subnet.parse("192.168.1.77/24")!!
        assertEquals("192.168.1.0/24", s.toString())
        assertEquals("192.168.1.1", Ipv4.format(s.firstHost))
        assertEquals("192.168.1.254", Ipv4.format(s.lastHost))
        assertEquals(254L, s.hostCount)
        assertEquals("192.168.1.255", Ipv4.format(s.broadcast))
        assertTrue(s.contains(Ipv4.parse("192.168.1.200")!!))
        assertEquals(2L, Subnet.parse("10.0.0.0/31")!!.hostCount)
        assertEquals(1L, Subnet.parse("10.0.0.9/32")!!.hostCount)
        assertEquals(4094L, Subnet.parse("10.1.2.3/20")!!.hostCount)
        assertEquals("10.1.0.0/20", Subnet.parse("10.1.2.3/20").toString())
    }

    @Test fun ranges() {
        assertEquals(254L, HostRange.parse("192.168.1.0/24")!!.count)
        val r = HostRange.parse("192.168.1.10-50")!!
        assertEquals("192.168.1.10", Ipv4.format(r.first)); assertEquals("192.168.1.50", Ipv4.format(r.last))
        assertEquals(512L, HostRange.parse("10.0.0.0-10.0.1.255")!!.count)
        assertEquals(1L, HostRange.parse("10.0.0.5")!!.count)
        assertNull(HostRange.parse("10.0.0.50-10"))
        assertNull(HostRange.parse("foo"))
    }
}

class PortsTest {
    @Test fun portActions() {
        assertEquals("http://10.0.0.1/", Ports.action(80, "10.0.0.1")?.url)
        assertEquals("https://10.0.0.1:8443/", Ports.action(8443, "10.0.0.1")?.url)
        assertEquals("http://10.0.0.1:8123/", Ports.action(8123, "10.0.0.1")?.url)
        val ssh = Ports.action(22, "10.0.0.1")!!
        assertTrue(ssh.inApp); assertEquals("ssh://10.0.0.1:22", ssh.url)
        assertEquals("smb://10.0.0.1/", Ports.action(445, "10.0.0.1")?.url)
        assertNull(Ports.action(53, "10.0.0.1"))
    }

    @Test fun parse() {
        assertEquals(listOf(22, 80, 443), Ports.parse("443, 22,80"))
        assertEquals((8000..8010).toList(), Ports.parse("8000-8010"))
        assertEquals(listOf(22, 8000, 8001), Ports.parse("8000-8001,22,22"))
        assertNull(Ports.parse("0"))
        assertNull(Ports.parse("70000"))
        assertNull(Ports.parse("100-50"))
        assertNull(Ports.parse(""))
        assertEquals(65535, Ports.parse("1-65535")!!.size)
    }

    @Test fun presetsAreValid() {
        for (p in Ports.Preset.entries) assertNotNull(p.label, Ports.parse(p.spec))
    }

    @Test fun banner() {
        assertEquals("SSH-2.0-OpenSSH_9.6", Banner.summarize("SSH-2.0-OpenSSH_9.6\r\n"))
        assertEquals("HTTP 200 OK · nginx/1.24", Banner.summarize("HTTP/1.1 200 OK\r\nServer: nginx/1.24\r\nContent-Type: text/html\r\n\r\n"))
        assertEquals("HTTP 401 Unauthorized", Banner.summarize("HTTP/1.0 401 Unauthorized\r\n\r\n"))
        assertEquals("", Banner.summarize("\r\n"))
    }
}

/** Real sockets on localhost: open port with banner, closed port. */
class ScannerTest {
    @Test fun portScanLocalhost() = runBlocking {
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val open = server.localPort
        val t = thread(isDaemon = true) {
            try {
                while (true) server.accept().use { it.getOutputStream().write("SSH-2.0-TestServer\r\n".toByteArray()); Thread.sleep(50) }
            } catch (_: Exception) {}
        }
        // a port that is very likely closed: open one and close it again
        val closed = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).let { val p = it.localPort; it.close(); p }
        val res = PortScanner(timeoutMs = 500).scan(InetAddress.getLoopbackAddress(), listOf(open, closed))
        server.close(); t.join(1000)
        val o = res.first { it.port == open }
        assertEquals(PortState.OPEN, o.state)
        assertEquals("SSH-2.0-TestServer", o.banner)
        assertEquals(PortState.CLOSED, res.first { it.port == closed }.state)
    }

    @Test fun hostScanFindsListeningHost() = runBlocking {
        // TCP probe: a listening (or refusing) port on 127.0.0.1 proves the host exists, without ping
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val ip = Ipv4.parse("127.0.0.1")!!
        val h = HostScanner(usePing = false, probePorts = listOf(server.localPort), timeoutMs = 500).probe(ip)
        server.close()
        assertNotNull(h)
        assertEquals("127.0.0.1", h!!.address)
    }

    /** Socket factory for a network without devices: every connect blocks until its timeout, like a missing host. */
    private object DeadNet : javax.net.SocketFactory() {
        class DeadSocket : java.net.Socket() {
            override fun connect(endpoint: java.net.SocketAddress, timeout: Int) { Thread.sleep(timeout.toLong()); throw java.net.SocketTimeoutException() }
        }
        override fun createSocket() = DeadSocket()
        override fun createSocket(h: String, p: Int) = DeadSocket()
        override fun createSocket(h: String, p: Int, l: InetAddress, lp: Int) = DeadSocket()
        override fun createSocket(h: InetAddress, p: Int) = DeadSocket()
        override fun createSocket(h: InetAddress, p: Int, l: InetAddress, lp: Int) = DeadSocket()
    }

    @Test fun hostScanOfEmptyNetIsFast() = runBlocking {
        // a /24 where nobody answers: 254 hosts x 13 probe ports, each connect waits 700 ms.
        // With only the 64 IO threads this took ~40 s on the phone (minutes with name lookups on top).
        val t0 = System.currentTimeMillis()
        val found = HostScanner(factory = DeadNet, usePing = false).scan(HostRange.parse("10.9.8.0/24")!!)
        val s = (System.currentTimeMillis() - t0) / 1000.0
        assertTrue("found nothing", found.isEmpty())
        assertTrue("scan took $s s", s < 10)
    }

    @Test fun quickPortCheckOfSilentHostsIsFast() = runBlocking {
        // the quick port check after the scan: 40 devices that drop every packet, 8 at a time
        val t0 = System.currentTimeMillis()
        val sem = kotlinx.coroutines.sync.Semaphore(8)
        val q = PortScanner(factory = DeadNet, timeoutMs = 600, parallel = 16, grabBanner = false)
        kotlinx.coroutines.coroutineScope {
            (1..40).map { i -> async { sem.withPermit { q.scan(Ipv4.toInet(Ipv4.parse("10.9.8.$i")!!), Ports.quick) } } }.awaitAll()
        }
        val s = (System.currentTimeMillis() - t0) / 1000.0
        assertTrue("port check took $s s", s < 10)
    }
}
