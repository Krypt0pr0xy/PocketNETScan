import app.pocketnetscan.desktop.DesktopCheckup
import app.pocketnetscan.desktop.LinuxProber
import app.pocketnetscan.desktop.PdfReport
import app.pocketnetscan.desktop.Wifi
import app.pocketnetscan.net.IcmpResult
import app.pocketnetscan.net.Ipv4
import kotlinx.coroutines.runBlocking
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopTest {
    @Test fun nmcliList() {
        val aps = Wifi.parseNmcli("*:AA\\:BB\\:CC\\:DD\\:EE\\:01:Mein\\: Netz:5180 MHz:80:WPA2 WPA3\n :AA\\:BB\\:CC\\:DD\\:EE\\:02:Offen:2412 MHz:40:\n :AA\\:BB\\:CC\\:DD\\:EE\\:03:Firma:2437 MHz:60:WPA2 802.1X\n")
        assertEquals(3, aps.size)
        assertEquals("Mein: Netz", aps[0].ssid); assertEquals("aa:bb:cc:dd:ee:01", aps[0].bssid)
        assertTrue(aps[0].connected); assertEquals(-60, aps[0].rssi); assertEquals(36, aps[0].channel)
        assertEquals("WPA2/WPA3", aps[0].security); assertEquals("Offen", aps[1].security)
        assertTrue(aps[2].security.endsWith("Enterprise", true), aps[2].security)
    }

    @Test fun pingLoopback() = runBlocking {
        val r = LinuxProber().probe(Ipv4.parse("127.0.0.1")!!, 0, 56, false, 1000)
        assertEquals(IcmpResult.Status.OK, r.status)
    }

    @Test fun checkupPdf() {
        app.pocketnetscan.I18n.lang = "de"
        val lines = DesktopCheckup.Step.entries.map { DesktopCheckup.Line(it, DesktopCheckup.State.OK, "Zusammenfassung ✓ ↓ 100 · ä", List(30) { i -> "Zeile $i " + "x".repeat(150) }) }
        val f = File.createTempFile("pns", ".pdf")
        PdfReport.checkup(DesktopCheckup.Run(false, lines, "LAN (eth0)", 1_000, 61_000), f)
        Loader.loadPDF(f).use { d -> assertTrue(d.numberOfPages > 3); assertTrue("Netzwerk" in PDFTextStripper().getText(d)) }
        f.delete()
    }

    @Test fun ping6Text() {
        val ok = LinuxProber.parsePing6("64 bytes from 2606:4700:4700::1111: icmp_seq=1 ttl=58 time=6.12 ms")
        assertEquals(IcmpResult.Status.OK, ok.status); assertEquals("2606:4700:4700::1111", ok.from6); assertEquals(6120, ok.rttUs)
        val hop = LinuxProber.parsePing6("From 2a02:168::1 icmp_seq=1 Time exceeded: Hop limit")
        assertEquals(IcmpResult.Status.TTL_EXCEEDED, hop.status); assertEquals("2a02:168::1", hop.from6)
        assertEquals(IcmpResult.Status.TIMEOUT, LinuxProber.parsePing6("").status)
    }
}
