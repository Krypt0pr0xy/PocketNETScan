package app.pocketnetscan.desktop

import app.pocketnetscan.net.Band
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.Ports
import app.pocketnetscan.net.WifiMath
import app.pocketnetscan.tr
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDFont
import org.apache.pdfbox.pdmodel.font.PDType0Font
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A4 PDF reports (same content as the Android app's): network report and "Netzwerk komplett testen". */
object PdfReport {
    private const val M = 40f

    private class W(val doc: PDDocument) {
        private val fonts = listOf("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", "/usr/share/fonts/TTF/DejaVuSans.ttf",
            "/usr/share/fonts/dejavu/DejaVuSans.ttf", "/usr/share/fonts/noto/NotoSans-Regular.ttf", "/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf",
            "/usr/share/fonts/liberation/LiberationSans-Regular.ttf", "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf")
        private val monos = listOf("/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf", "/usr/share/fonts/TTF/DejaVuSansMono.ttf",
            "/usr/share/fonts/dejavu/DejaVuSansMono.ttf", "/usr/share/fonts/liberation/LiberationMono-Regular.ttf", "/usr/share/fonts/truetype/liberation/LiberationMono-Regular.ttf")
        private val boldF = listOf("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", "/usr/share/fonts/TTF/DejaVuSans-Bold.ttf", "/usr/share/fonts/dejavu/DejaVuSans-Bold.ttf",
            "/usr/share/fonts/liberation/LiberationSans-Bold.ttf", "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf")
        private fun load(list: List<String>): PDFont? = list.map(::File).firstOrNull { it.isFile }?.let { try { PDType0Font.load(doc, it) } catch (_: Exception) { null } }
        val unicode: Boolean
        val body: PDFont; val mono: PDFont; val bold: PDFont
        init {
            val b = load(fonts)
            unicode = b != null
            body = b ?: PDType1Font(Standard14Fonts.FontName.HELVETICA)
            mono = load(monos) ?: if (unicode) body else PDType1Font(Standard14Fonts.FontName.COURIER)
            bold = load(boldF) ?: if (unicode) body else PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD)
        }
        private var page: PDPage? = null
        private var cs: PDPageContentStream? = null
        private var y = 0f
        private var no = 0
        private val h = PDRectangle.A4.height; private val w = PDRectangle.A4.width

        /** Without a Unicode font: symbols the standard fonts cannot draw. */
        fun clean(t: String): String = if (unicode) t else t.replace("✓", "OK").replace("✕", "X").replace("↓", "down").replace("↑", "up").replace("→", "->")
            .replace("…", "...").replace("·", "-").filter { it.code < 256 || it in "–„“€" }

        private fun newPage() {
            cs?.close()
            no++
            page = PDPage(PDRectangle.A4).also { doc.addPage(it) }
            cs = PDPageContentStream(doc, page)
            y = h - M
            text("PocketNETScan · " + tr("Seite {0}", no), M, 20f, body, 8f, 0.4f)
        }
        private fun text(t: String, x: Float, yy: Float, f: PDFont, size: Float, gray: Float = 0f) {
            val c = cs!!
            c.beginText(); c.setNonStrokingColor(gray, gray, gray); c.setFont(f, size); c.newLineAtOffset(x, yy)
            try { c.showText(clean(t)) } catch (_: Exception) { c.showText(clean(t).filter { it.code < 128 }) }
            c.endText()
        }
        private fun need(dy: Float) { if (cs == null || y - dy < M) newPage() }
        fun title(t: String) { need(26f); y -= 18f; text(t, M, y, bold, 15f); y -= 8f }
        fun section(t: String) {
            need(32f); y -= 16f; text(t, M, y, bold, 11.5f); y -= 4f
            cs!!.setStrokingColor(0.6f, 0.6f, 0.6f); cs!!.moveTo(M, y); cs!!.lineTo(w - M, y); cs!!.stroke(); y -= 4f
        }
        fun line(t: String, monospace: Boolean = false) {
            val f = if (monospace) mono else body
            val size = if (monospace) 8.5f else 9.5f
            val max = w - 2 * M
            var rest = clean(t)
            while (rest.isNotEmpty()) {
                var n = rest.length
                while (n > 1 && width(f, rest.substring(0, n), size) > max) n--
                need(13f); y -= 12f
                text(rest.substring(0, n), M, y, f, size)
                rest = rest.substring(n)
            }
        }
        private fun width(f: PDFont, s: String, size: Float) = try { f.getStringWidth(s) / 1000 * size } catch (_: Exception) { s.length * size * 0.6f }
        fun kv(k: String, v: String) { need(13f); y -= 12f; text(k, M, y, body, 8.5f, 0.4f); text(v, M + 120, y, body, 9.5f) }
        fun finish() { cs?.close(); cs = null }
    }

    private fun date(t: Long = System.currentTimeMillis()) = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date(t))
    fun newFile(prefix: String): File = File(Store.reports, "${prefix}_${SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.ROOT).format(Date())}.pdf")

    fun checkup(run: DesktopCheckup.Run, out: File) = PDDocument().use { doc ->
        val w = W(doc)
        w.title(tr("Netzwerktest"))
        w.kv(tr("Erstellt"), date(run.started)); w.kv(tr("Netz"), run.network); w.kv(tr("Dauer"), "${(run.finished - run.started).coerceAtLeast(0) / 1000} s")
        w.kv(tr("Gerät"), "PC " + (try { File("/proc/sys/kernel/hostname").readText().trim() } catch (_: Exception) { "" }))
        w.section(tr("Übersicht"))
        for (l in run.lines) w.line("${DesktopCheckup.stateSym(l.state)}  ${tr(l.step.label)}: ${l.summary}")
        for (l in run.lines.filter { it.details.isNotEmpty() }) {
            w.section(DesktopCheckup.stateSym(l.state) + "  " + tr(l.step.label))
            for (d in l.details) w.line(d, monospace = l.step == DesktopCheckup.Step.DEVICES || l.step == DesktopCheckup.Step.TRACE)
        }
        w.finish(); doc.save(out)
    }

    fun network(s: DesktopState, out: File) = PDDocument().use { doc ->
        val w = W(doc)
        w.title(tr("Netzwerkbericht"))
        w.kv(tr("Erstellt"), date())
        w.section(tr("Netzwerke des PCs"))
        for (l in s.ifaces.value) {
            w.line(l.title + if (!l.up) " · " + tr("getrennt") else "")
            w.kv("IPv4", l.ipv4?.let { "${Ipv4.format(it)}/${l.prefix}" } ?: "–")
            w.kv(tr("Gateway"), l.gateway?.let { Ipv4.format(it) } ?: "–")
            w.kv("DNS", l.dns.joinToString(", ").ifEmpty { "–" })
            if (l.mac.isNotEmpty()) w.kv("MAC", l.mac)
            if (l.speedMbps > 0) w.kv("Link", "${l.speedMbps} Mbit/s")
        }
        val hs = s.hostScan.value
        if (hs.hosts.isNotEmpty()) {
            w.section(tr("Geräte ({0}) im Bereich {1}", hs.hosts.size, hs.range))
            for (h in hs.hosts) {
                w.line("%-15s %-17s %s".format(h.address, h.mac, listOf(h.displayName, h.vendor, tr(h.type.label)).filter { it.isNotEmpty() }.joinToString(" · ")), monospace = true)
                if (h.openPorts.isNotEmpty()) w.line("    " + tr("Ports: {0}", h.openPorts.joinToString(", ") { "$it ${Ports.short(it, h) { x -> tr(x) }}".trim() }), monospace = true)
            }
        }
        val ps = s.portScan.value
        if (ps.results.isNotEmpty()) {
            w.section(tr("Offene Ports auf {0}", ps.target))
            for (r in ps.results) w.line("%5d  %-20s %s".format(r.port, r.service, r.banner).trimEnd(), monospace = true)
        }
        val aps = s.wifi.value.aps
        if (aps.isNotEmpty()) {
            w.section(tr("WLAN ({0} Netze)", aps.size))
            for (ap in aps.take(60)) w.line("%4d dBm  K%-4d %-8s %-12s %s".format(ap.rssi, ap.channel, ap.band.label, ap.security, ap.ssid.ifEmpty { "‹versteckt›" }), monospace = true)
            for (b in listOf(Band.GHZ_2_4, Band.GHZ_5)) {
                val best = WifiMath.recommend(aps, b).take(3)
                if (best.isNotEmpty()) w.line(tr("Empfohlene Kanäle {0}: {1}", b.label, best.joinToString(", ") { it.first.toString() }))
            }
        }
        w.finish(); doc.save(out)
    }
}
