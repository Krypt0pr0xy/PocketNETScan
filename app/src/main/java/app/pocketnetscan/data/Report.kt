package app.pocketnetscan.data

import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import app.pocketnetscan.AppState
import app.pocketnetscan.net.Band
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.Ports
import app.pocketnetscan.net.WifiMath
import app.pocketnetscan.tr
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** PDF report (A4) of the current state: network, LAN adapters with switch port, devices, ports, WLAN. */
object Report {
    private const val W = 595; private const val H = 842; private const val M = 40

    private class Writer(private val doc: PdfDocument) {
        private var page: PdfDocument.Page? = null
        private var y = 0f
        private var no = 0
        private val body = Paint().apply { textSize = 9.5f; isAntiAlias = true }
        private val mono = Paint(body).apply { typeface = Typeface.MONOSPACE; textSize = 8.5f }
        private val head = Paint(body).apply { textSize = 14f; typeface = Typeface.DEFAULT_BOLD }
        private val sub = Paint(body).apply { textSize = 11f; typeface = Typeface.DEFAULT_BOLD }
        private val dim = Paint(body).apply { color = 0xFF666666.toInt(); textSize = 8f }

        private fun newPage() {
            page?.let { doc.finishPage(it) }
            no++
            page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, no).create())
            y = M.toFloat()
            page!!.canvas.drawText("PocketNETScan · ${tr("Seite {0}", no)}", M.toFloat(), (H - 20).toFloat(), dim)
        }

        private fun need(h: Float) { if (page == null || y + h > H - M) newPage() }

        fun title(t: String) { need(24f); y += 16f; page!!.canvas.drawText(t, M.toFloat(), y, head); y += 8f }
        fun section(t: String) { need(30f); y += 14f; page!!.canvas.drawText(t, M.toFloat(), y, sub); y += 4f; page!!.canvas.drawLine(M.toFloat(), y, (W - M).toFloat(), y, dim); y += 4f }
        fun line(t: String, monospace: Boolean = false) {
            val p = if (monospace) mono else body
            // wrap long lines
            var rest = t
            while (rest.isNotEmpty()) {
                val n = p.breakText(rest, true, (W - 2 * M).toFloat(), null).coerceAtLeast(1)
                need(13f); y += 12f
                page!!.canvas.drawText(rest.substring(0, n), M.toFloat(), y, p)
                rest = rest.substring(n)
            }
        }
        fun kv(k: String, v: String) { need(13f); y += 12f; page!!.canvas.drawText(k, M.toFloat(), y, dim); page!!.canvas.drawText(v, (M + 120).toFloat(), y, body) }
        fun finish() { page?.let { doc.finishPage(it) } }
    }

    /** Report of a "Netzwerk komplett testen" run. */
    fun checkup(run: app.pocketnetscan.tools.Checkup.Run, out: File) {
        val doc = PdfDocument()
        val w = Writer(doc)
        w.title(tr("Netzwerktest"))
        w.kv(tr("Erstellt"), SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date(run.started)))
        w.kv(tr("Netz"), run.network)
        w.kv(tr("Dauer"), "${(run.finished - run.started).coerceAtLeast(0) / 1000} s")
        w.section(tr("Übersicht"))
        for (l in run.lines) w.line("${app.pocketnetscan.tools.Checkup.stateSym(l.state)}  ${tr(l.step.label)}: ${l.summary}")
        for (l in run.lines.filter { it.details.isNotEmpty() }) {
            w.section(app.pocketnetscan.tools.Checkup.stateSym(l.state) + "  " + tr(l.step.label))
            for (d in l.details) w.line(d, monospace = l.step == app.pocketnetscan.tools.Checkup.Step.DEVICES || l.step == app.pocketnetscan.tools.Checkup.Step.TRACE)
        }
        w.finish()
        out.outputStream().use { doc.writeTo(it) }
        doc.close()
    }

    fun build(app: AppState, out: File, profile: Profile?) {
        val doc = PdfDocument()
        val w = Writer(doc)
        w.title(tr("Netzwerkbericht"))
        w.kv(tr("Erstellt"), SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date()))
        if (profile != null) { w.kv(tr("Profil"), profile.name); if (profile.notes.isNotEmpty()) w.line(profile.notes) }

        w.section(tr("Netzwerke des Handys"))
        for (l in app.links.value) {
            w.line("${tr(l.kind.label)} (${l.iface})" + if (l.ssid.isNotEmpty()) " · ${l.ssid}" else "")
            w.kv("IPv4", l.ipv4?.let { "${Ipv4.format(it)}/${l.prefix}" } ?: "–")
            w.kv(tr("Gateway"), l.gateway?.let { Ipv4.format(it) } ?: "–")
            w.kv("DNS", l.dns.joinToString(", ").ifEmpty { "–" })
            if (l.vlan > 0) w.kv("VLAN", "${l.vlan}")
        }

        for (a in app.lan.adapters.value) {
            val s = a.state.value
            w.section(tr("LAN-Adapter: {0}", a.title))
            w.kv(tr("Treiber"), a.driverInfo)
            w.kv("Link", s.link?.let { if (it.up) "${it.mbps} Mbit/s" else tr("kein Kabel") } ?: "?")
            w.kv("IPv4", if (s.config.ip != 0L) "${Ipv4.format(s.config.ip)}/${s.config.prefix}" else "–")
            if (s.conflict.isNotEmpty()) w.line(tr("Adresskonflikt: {0}", s.conflict))
            for (n in s.neighbors) {
                w.line("${n.protocol}: ${n.sysName.ifEmpty { n.chassis }} · Port ${n.portId} ${n.portDescr}")
                if (n.vlan > 0 || n.voiceVlan > 0) w.line("  VLAN ${n.vlan}" + if (n.voiceVlan > 0) ", Voice-VLAN ${n.voiceVlan}" else "")
                if (n.mgmtIp.isNotEmpty()) w.line("  Management-IP ${n.mgmtIp}")
                if (n.poe.isNotEmpty()) w.line("  ${n.poe}")
            }
        }

        val hs = app.hostScan.value
        if (hs.hosts.isNotEmpty()) {
            w.section(tr("Geräte ({0}) im Bereich {1}", hs.hosts.size, hs.range))
            for (h in hs.hosts) {
                val note = profile?.noteFor(h)
                w.line("%-15s %-17s %s".format(h.address, h.mac, listOf(note?.name ?: h.displayName, h.vendor, h.type.label).filter { it.isNotEmpty() }.joinToString(" · ")), monospace = true)
                if (h.openPorts.isNotEmpty()) w.line("    " + tr("Ports: {0}", h.openPorts.joinToString(", ") { "$it ${Ports.short(it, h) { s -> tr(s) }}".trim() }), monospace = true)
                if (note != null && note.note.isNotEmpty()) w.line("    ${note.note}", monospace = true)
            }
        }

        val ps = app.portScan.value
        if (ps.results.isNotEmpty()) {
            w.section(tr("Offene Ports auf {0}", ps.target))
            for (r in ps.results) w.line("%5d  %-20s %s".format(r.port, r.service, r.banner).trimEnd(), monospace = true)
        }

        val aps = app.wifi.state.value.aps
        if (aps.isNotEmpty()) {
            w.section(tr("WLAN ({0} Netze)", aps.size))
            for (ap in aps.take(60)) w.line("%4d dBm  K%-4d %-8s %-12s %s".format(ap.rssi, ap.channel, ap.band.label, ap.security, ap.ssid.ifEmpty { "‹versteckt›" }), monospace = true)
            for (b in listOf(Band.GHZ_2_4, Band.GHZ_5)) {
                val best = WifiMath.recommend(aps, b).take(3)
                if (best.isNotEmpty()) w.line(tr("Empfohlene Kanäle {0}: {1}", b.label, best.joinToString(", ") { it.first.toString() }))
            }
        }
        w.finish()
        out.outputStream().use { doc.writeTo(it) }
        doc.close()
    }
}
