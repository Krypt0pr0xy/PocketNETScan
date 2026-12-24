package app.pocketnetscan.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Height
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketnetscan.desktop.DesktopCheckup
import app.pocketnetscan.desktop.DesktopState
import app.pocketnetscan.desktop.PdfReport
import app.pocketnetscan.net.Dns
import app.pocketnetscan.net.HttpCheck
import app.pocketnetscan.net.InternetCheck
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.NetSecurity
import app.pocketnetscan.net.SpeedTest
import app.pocketnetscan.net.SubnetCalc
import app.pocketnetscan.tr
import app.pocketnetscan.ui.C
import app.pocketnetscan.ui.Card
import app.pocketnetscan.ui.Chip
import app.pocketnetscan.ui.ChipRow
import app.pocketnetscan.ui.Hint
import app.pocketnetscan.ui.KV
import app.pocketnetscan.ui.LabeledToggle
import app.pocketnetscan.ui.Mono
import app.pocketnetscan.ui.SectionTitle
import app.pocketnetscan.ui.StartStop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Tool(val label: String, val desc: String, val icon: ImageVector) {
    CHECKUP("Netzwerk komplett testen", "Alle gewählten Tests nacheinander, am Ende ein Bericht", Icons.Filled.Checklist),
    PING("Ping", "Einzeln oder dauernd, mit Grafik, Verlust und Jitter", Icons.Filled.NetworkPing),
    INTERNET("Internet-Check", "Gateway, DNS, Internet, Anmeldeseite, öffentliche IP", Icons.Filled.Public),
    SPEED("Speedtest", "Download, Upload und Ping ins Internet (Cloudflare)", Icons.Filled.NetworkCheck),
    SECURITY("Netz-Sicherheit", "WLAN-Verschlüsselung, Fake-Hotspot, ARP-Spoofing, DNS- und HTTPS-Manipulation", Icons.Filled.Shield),
    TRACE("Traceroute", "Alle Router bis zum Ziel", Icons.Filled.Route),
    MTU("MTU-Test", "Größtes Paket ohne Fragmentierung", Icons.Filled.Height),
    IPV6("IPv6", "Eigene Adressen, Router, Geräte im Netz (Nachbarn)", Icons.Filled.Hub),
    DNS("DNS-Abfrage", "A, AAAA, MX, TXT, PTR … mit wählbarem Server", Icons.Filled.Dns),
    HTTP("Web und Zertifikat", "HTTP-Status, Weiterleitungen, Titel, TLS-Zertifikat", Icons.Filled.Lock),
    CALC("Subnetz-Rechner", "IPv4 und IPv6", Icons.Filled.Calculate),
    WOL("Wake-on-LAN", "Geräte über das Netz einschalten", Icons.Filled.Power),
}

@Composable
fun ToolsScreen(s: DesktopState, tool: Tool?, onOpen: (Tool?) -> Unit) {
    if (tool == null) {
        Page {
            item { SectionTitle(tr("Werkzeuge")) }
            items(Tool.entries) { t ->
                Card(Modifier.clickable { onOpen(t) }, highlight = t == Tool.CHECKUP) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(t.icon, null, tint = C.accent, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.width(14.dp))
                        Column { Text(tr(t.label), color = C.text, fontWeight = FontWeight.SemiBold); Text(tr(t.desc), color = C.dim, fontSize = 12.sp) }
                    }
                }
            }
        }
        return
    }
    Column {
        Row(Modifier.padding(start = 8.dp, top = 8.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ onOpen(null) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Zurück"), tint = C.text) }
            Text(tr(tool.label), Modifier.weight(1f), color = C.text, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
        }
        Page {
            when (tool) {
                Tool.CHECKUP -> checkup(s)
                Tool.PING -> ping(s)
                Tool.INTERNET -> internet(s)
                Tool.SPEED -> speed(s)
                Tool.SECURITY -> security(s)
                Tool.TRACE -> trace(s)
                Tool.MTU -> mtu(s)
                Tool.IPV6 -> ipv6(s)
                Tool.DNS -> dns(s)
                Tool.HTTP -> http(s)
                Tool.CALC -> calc()
                Tool.WOL -> wol(s)
            }
        }
    }
}

@Composable
private fun TargetRow(initial: String, label: String, running: Boolean, onStart: (String) -> Unit, onStop: (() -> Unit)?, startLabel: String = tr("Start")) {
    var t by remember { mutableStateOf(initial) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(t, { t = it }, Modifier.weight(1f), singleLine = true, label = { Text(label) })
        StartStop(running, { onStart(t.trim()) }, onStop, startLabel)
    }
}

@Composable
private fun StepRow(sym: String, col: Color, title: String, detail: String, right: String = "") {
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(sym, Modifier.width(28.dp), color = col, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Column(Modifier.weight(1f)) {
                Text(title, color = C.text, fontWeight = FontWeight.SemiBold)
                if (detail.isNotEmpty()) SelectionContainer { Text(detail, color = C.dim, fontSize = 12.sp) }
            }
            if (right.isNotEmpty()) Text(right, color = C.dim, fontFamily = Mono, fontSize = 12.sp)
        }
    }
}

// ---------------- ping ----------------
private fun LazyListScope.ping(s: DesktopState) {
    item {
        val st by s.ping.collectAsState()
        var endless by remember { mutableStateOf(false) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TargetRow(s.current()?.gateway?.let { Ipv4.format(it) } ?: "1.1.1.1", tr("Ziel (IP oder Name)"), st.running, { s.startPing(it, if (endless) 0 else 10) }, { s.stopPing() })
            LabeledToggle(tr("Dauernd pingen"), endless, { endless = it })
            if (st.error.isNotEmpty()) Hint(st.error, C.bad)
            if (st.sent > 0) Card {
                Column {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        Stat(tr("Gesendet"), "${st.sent}"); Stat(tr("Verlust"), "${st.lost}")
                        Stat("min", f1(st.min)); Stat(tr("Mittel"), f1(st.avg)); Stat("max", f1(st.max)); Stat("Jitter", f1(st.jitter))
                    }
                    PingGraph(st.lines.map { it.ms })
                }
            }
        }
    }
    item {
        val st by s.ping.collectAsState()
        Column { for (l in st.lines.takeLast(40).reversed()) Text("${l.seq}  ${l.text}", color = if (l.ms == null) C.bad else C.dim, fontFamily = Mono, fontSize = 12.sp) }
    }
}

private fun f1(v: Double) = if (v.isNaN()) "–" else "%.1f".format(v)

@Composable
private fun Stat(label: String, v: String) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Text(label, color = C.dim, fontSize = 11.sp); Text(v, color = C.text, fontFamily = Mono, fontWeight = FontWeight.Bold)
}

@Composable
private fun PingGraph(ms: List<Double?>) {
    val vals = ms.takeLast(120)
    val accent = C.accent; val bad = C.bad; val line = C.line
    Canvas(Modifier.fillMaxWidth().height(90.dp).padding(top = 8.dp)) {
        val max = (vals.filterNotNull().maxOrNull() ?: 1.0).coerceAtLeast(1.0)
        val w = size.width / 120f
        drawLine(line, Offset(0f, size.height), Offset(size.width, size.height))
        vals.forEachIndexed { i, v ->
            val x = i * w
            if (v == null) drawRect(bad, Offset(x, 0f), Size(w * 0.7f, size.height))
            else { val h = (v / max * size.height).toFloat().coerceAtLeast(2f); drawRect(accent, Offset(x, size.height - h), Size(w * 0.7f, h)) }
        }
    }
}

// ---------------- internet ----------------
private fun LazyListScope.internet(s: DesktopState) {
    item {
        val st by s.internet.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Prüft Schritt für Schritt, wo die Verbindung abbricht. Die öffentliche IP wird bei Cloudflare (1.1.1.1) abgefragt."), color = C.dim, fontSize = 12.sp)
            StartStop(st.running, { s.startInternet() }, null, tr("Prüfen"))
            if (st.running) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
        }
    }
    item {
        val st by s.internet.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (x in st.steps) {
                val (sym, col) = when (x.state) { InternetCheck.State.OK -> "✓" to C.good; InternetCheck.State.WARN -> "!" to C.mid; InternetCheck.State.FAIL -> "✕" to C.bad; InternetCheck.State.SKIP -> "–" to C.dim }
                StepRow(sym, col, tr(x.title), tr(x.detail), if (x.ms > 0) "${x.ms} ms" else "")
            }
        }
    }
}

// ---------------- speed ----------------
private fun LazyListScope.speed(s: DesktopState) {
    item {
        val st by s.speed.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Misst Download, Upload und Ping ins Internet beim nächsten Server von Cloudflare (speed.cloudflare.com), über das gewählte Netz. Verbraucht je nach Leitung einige 100 MB."), color = C.dim, fontSize = 12.sp)
            StartStop(st.running, { s.startSpeed() }, { s.stopSpeed() }, tr("Speedtest starten"))
        }
    }
    item {
        val st by s.speed.collectAsState()
        val p = st.progress; val r = st.result
        if (!st.running && r == null && st.error.isEmpty()) return@item
        Card {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (st.running && p != null) {
                    val label = when (p.phase) { SpeedTest.Phase.INFO -> tr("Verbinde …"); SpeedTest.Phase.PING -> tr("Ping"); SpeedTest.Phase.DOWNLOAD -> tr("Download"); SpeedTest.Phase.UPLOAD -> tr("Upload"); SpeedTest.Phase.DONE -> tr("Fertig") }
                    Gauge(p.mbps, label, if (p.phase == SpeedTest.Phase.UPLOAD) C.warm else C.accent)
                    LinearProgressIndicator({ p.fraction }, Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
                } else if (st.running) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
                if (!st.running && r != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        Big(tr("Download"), DesktopCheckup.mbps(r.downMbps), "Mbit/s", C.accent); Big(tr("Upload"), DesktopCheckup.mbps(r.upMbps), "Mbit/s", C.warm)
                        Big(tr("Ping"), "%.0f".format(r.pingMs), "ms", C.text); Big(tr("Jitter"), "%.1f".format(r.jitterMs), "ms", C.text)
                    }
                    Text(listOfNotNull(r.colo.takeIf { it.isNotEmpty() }?.let { "Cloudflare $it" }, r.ip.takeIf { it.isNotEmpty() }, "%.0f MB ↓ · %.0f MB ↑".format(r.downMb, r.upMb)).joinToString(" · "), color = C.dim, fontSize = 12.sp)
                }
                if (st.error.isNotEmpty()) Hint(tr("Speedtest fehlgeschlagen: {0}", st.error), C.bad)
            }
        }
    }
}

@Composable
private fun Big(label: String, value: String, unit: String, color: Color) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Text(label, color = C.dim, fontSize = 12.sp); Text(value, color = color, fontSize = 34.sp, fontWeight = FontWeight.Bold, fontFamily = Mono); Text(unit, color = C.dim, fontSize = 11.sp)
}

@Composable
private fun Gauge(mbps: Double, label: String, color: Color) {
    val line = C.line
    Box(Modifier.width(260.dp).height(150.dp), contentAlignment = Alignment.BottomCenter) {
        Canvas(Modifier.size(260.dp, 150.dp)) {
            val stroke = 18.dp.toPx(); val d = size.width - stroke; val tl = Offset(stroke / 2, stroke / 2)
            drawArc(line, 180f, 180f, false, tl, Size(d, d), style = Stroke(stroke, cap = StrokeCap.Round))
            val f = (kotlin.math.log10(1 + mbps) / 3.0).coerceIn(0.0, 1.0).toFloat()
            drawArc(color, 180f, 180f * f, false, tl, Size(d, d), style = Stroke(stroke, cap = StrokeCap.Round))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(DesktopCheckup.mbps(mbps), color = C.text, fontSize = 36.sp, fontWeight = FontWeight.Bold, fontFamily = Mono)
            Text("Mbit/s · $label", color = C.dim, fontSize = 12.sp)
        }
    }
}

// ---------------- security ----------------
private fun LazyListScope.security(s: DesktopState) {
    item {
        val st by s.security.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Ist dieses Netz sicher (Hotel, Café, fremder Router)? Prüft WLAN-Verschlüsselung, Fake-Hotspots, ARP-Spoofing, gefälschtes DNS, abgefangenes HTTPS und IPv6-Router – wie die Netz-Sicherheit von PocketAP."), color = C.dim, fontSize = 12.sp)
            StartStop(st.running, { s.runSecurity() }, null, tr("Prüfen"))
            if (st.running) { LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line); Text(st.phase, color = C.dim, fontSize = 12.sp) }
        }
    }
    item {
        val st by s.security.collectAsState()
        val r = st.risk ?: return@item
        val col = when (r.stage) { 1 -> C.good; 2 -> C.mid; 3 -> C.warm; else -> C.bad }
        Card {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(st.network, color = C.dim, fontSize = 12.sp)
                Text(tr("Risiko: {0}", tr(r.label)) + " (${r.stage}/4)", color = col, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Text(tr(r.text), color = C.text, fontSize = 13.sp)
                if (r.protectedStage != r.stage) Text(tr("Mit dem aktiven Schutz: {0}", tr(r.protectedLabel)), color = C.good, fontSize = 13.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (st.known) tr("Vertrautes Netz (Zuhause, Büro)") else tr("Fremdes Netz"), color = C.dim, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    OutlinedButton({ s.setTrusted(st.key, !st.known) }) { Text(if (st.known) tr("Nicht mehr vertrauen") else tr("Als vertraut merken")) }
                }
            }
        }
    }
    item {
        val st by s.security.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (i in st.items) {
                val (sym, col) = when (i.level) { NetSecurity.Level.OK -> "✓" to C.good; NetSecurity.Level.INFO -> "i" to C.dim; NetSecurity.Level.WARN -> "!" to C.mid; NetSecurity.Level.BAD -> "✕" to C.bad }
                StepRow(sym, col, i.title, i.text)
            }
            st.risk?.let { r ->
                SectionTitle(tr("Schutz"))
                for (a in r.advice) Card {
                    Column {
                        Row { Text(tr(a.title), color = C.text, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Text(tr(a.need), color = when (a.need) { "nötig" -> C.bad; "empfohlen" -> C.mid; "aktiv" -> C.good; else -> C.dim }, fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                        Text(tr(a.text), color = C.dim, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

// ---------------- traceroute / MTU / IPv6 ----------------
private fun LazyListScope.trace(s: DesktopState) {
    item {
        val st by s.trace.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TargetRow("1.1.1.1", tr("Ziel (IP oder Name)"), st.running, { s.startTrace(it) }, { s.stopTrace() })
            if (st.error.isNotEmpty()) Hint(st.error, C.bad)
            if (!app.pocketnetscan.desktop.LinuxPath.icmp.usesPingSocket) Hint(tr("Ping-Sockets sind gesperrt (net.ipv4.ping_group_range): es wird der Befehl ping benutzt."), C.mid)
        }
    }
    item {
        val st by s.trace.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (h in st.hops) Row {
                Text("${h.ttl}", Modifier.width(30.dp), color = C.dim, fontFamily = Mono)
                Text(h.fromText.ifEmpty { "*" } + if (h.name.isNotEmpty()) "  ${h.name}" else "", Modifier.weight(1f), color = C.text, fontFamily = Mono, fontSize = 13.sp)
                val ms = h.answers.filter { it.rttUs > 0 }.map { "%.1f".format(it.rttUs / 1000.0) }
                Text(if (ms.isEmpty()) "* *" else ms.joinToString(" ") + " ms", color = C.dim, fontFamily = Mono, fontSize = 12.sp)
            }
        }
    }
}

private fun LazyListScope.mtu(s: DesktopState) {
    item {
        val st by s.mtu.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TargetRow("1.1.1.1", tr("Ziel (IP oder Name)"), st.running, { s.startMtu(it) }, null)
            if (st.error.isNotEmpty()) Hint(st.error, C.bad)
            st.result?.let { r -> Card { Column { Text("MTU ${r.pathMtu}", color = C.accent, fontSize = 22.sp, fontWeight = FontWeight.Bold); if (r.note.isNotEmpty()) Text(tr(r.note), color = C.dim, fontSize = 12.sp) } } }
            for (l in st.log) Text(l, color = C.dim, fontFamily = Mono, fontSize = 12.sp)
        }
    }
}

private fun LazyListScope.ipv6(s: DesktopState) {
    item {
        val st by s.v6.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            s.current()?.let { l -> Card { Column { Text(tr("Dieses Netz"), color = C.text, fontWeight = FontWeight.SemiBold); if (l.ipv6.isEmpty()) Text(tr("Keine IPv6-Adresse: In diesem Netz ist IPv6 aus."), color = C.mid, fontSize = 13.sp)
                for (a in l.ipv6) KV(when { app.pocketnetscan.net.V6.isGlobal(a) -> tr("öffentlich (Internet)"); app.pocketnetscan.net.V6.isUla(a) -> tr("lokal (ULA)"); else -> tr("Link-lokal") }, a)
                if (l.gateway6.isNotEmpty()) KV(tr("IPv6-Router"), l.gateway6) } } }
            Text(tr("Sucht Geräte mit IPv6 im lokalen Netz: ein Ping an alle Geräte (ff02::1) und alle Router (ff02::2). Bei Adressen mit EUI-64 steht auch die MAC-Adresse drin."), color = C.dim, fontSize = 12.sp)
            StartStop(st.running, { s.scanV6() }, null, tr("Nachbarn suchen"))
            if (st.error.isNotEmpty()) Hint(st.error, C.mid)
            for (h in st.hosts) Card { Row { Text(h.address, Modifier.weight(1f), color = C.text, fontFamily = Mono, fontSize = 13.sp)
                Text(listOf(if (h.router) "Router" else "", h.vendor, if (h.ms > 0) "%.1f ms".format(h.ms) else "").filter { it.isNotEmpty() }.joinToString(" · "), color = C.dim, fontSize = 12.sp) } }
        }
    }
}

// ---------------- DNS / web ----------------
private fun LazyListScope.dns(s: DesktopState) {
    item {
        val st by s.dns.collectAsState()
        var name by remember { mutableStateOf("google.ch") }
        var server by remember { mutableStateOf("") }
        var type by remember { mutableStateOf(Dns.A) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr("Name oder Adresse")) })
            OutlinedTextField(server, { server = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr("DNS-Server (leer = vom Netz)")) })
            ChipRow { for ((t, n) in listOf(Dns.A to "A", Dns.AAAA to "AAAA", Dns.MX to "MX", Dns.TXT to "TXT", Dns.NS to "NS", Dns.CNAME to "CNAME", Dns.PTR to "PTR", Dns.SOA to "SOA")) Chip(n, type == t) { type = t } }
            Button({ s.lookup(name, type, server) }, enabled = !st.running) { Text(tr("Abfragen")) }
            if (st.error.isNotEmpty()) Hint(st.error, C.bad)
            st.response?.let { r ->
                val m = r.message
                Card { Column {
                    KV(tr("Server"), r.server + if (r.viaTcp) " (TCP)" else ""); KV(tr("Zeit"), "${r.ms} ms")
                    if (m == null) Text(r.error, color = C.bad) else {
                        KV(tr("Antwort"), m.rcodeName + if (m.authoritative) " · " + tr("autoritativ") else "")
                        for (rec in m.records) SelectionContainer { Text("${rec.section.name.take(3)}  ${rec.name}  ${rec.typeName}  ${rec.data}  TTL ${rec.ttl}", color = C.text, fontFamily = Mono, fontSize = 12.sp) }
                    }
                } }
            }
        }
    }
}

private fun LazyListScope.http(s: DesktopState) {
    item {
        val st by s.http.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TargetRow(st.input.ifEmpty { "https://www.google.ch" }, tr("Adresse"), st.running, { s.checkHttp(it) }, null, tr("Prüfen"))
            val r = st.result ?: return@Column
            if (r.error.isNotEmpty()) Hint(r.error, C.bad)
            for (x in r.steps) StepRow(if (x.status in 200..399) "✓" else "!", if (x.status in 200..399) C.good else C.mid, "${x.status} ${x.reason}", x.url + if (x.location.isNotEmpty()) " → ${x.location}" else "", "${x.ms} ms")
            if (r.title.isNotEmpty() || r.server.isNotEmpty()) Card { Column { if (r.title.isNotEmpty()) KV(tr("Titel"), r.title); if (r.server.isNotEmpty()) KV("Server", r.server); if (r.contentType.isNotEmpty()) KV(tr("Inhalt"), r.contentType) } }
            r.tls?.let { t -> Card { Column {
                Text(if (t.trusted && t.hostnameOk) tr("Zertifikat gültig") else tr("Zertifikat ungültig: {0}", t.trustError.ifEmpty { tr("Name passt nicht zum Zertifikat") }),
                    color = if (t.trusted && t.hostnameOk) C.good else C.bad, fontWeight = FontWeight.SemiBold)
                KV("TLS", "${t.protocol} · ${t.cipher}")
                for (c in t.chain) { KV(tr("Für"), c.subject); KV(tr("Aussteller"), c.issuer); KV(tr("Gültig bis"), HttpCheck.date(c.notAfter) + " (" + tr("{0} Tage", c.daysLeft) + ")") }
            } } }
        }
    }
}

// ---------------- subnet calc / WoL ----------------
private fun LazyListScope.calc() {
    item {
        var input by remember { mutableStateOf("192.168.1.10/24") }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr("Adresse/Präfix oder Adresse Maske")) })
            ChipRow { for (p in listOf(8, 16, 22, 24, 27, 30)) Chip("/$p", input.endsWith("/$p")) { input = input.substringBefore('/').substringBefore(' ') + "/$p" } }
            val rows = SubnetCalc.v4(input)?.rows() ?: SubnetCalc.v6(input)?.rows()
            if (rows == null) Hint(tr("Eingabe nicht erkannt."), C.dim) else Card { Column { for ((k, v) in rows) KV(tr(k), tr(v)) } }
        }
    }
}

private fun LazyListScope.wol(s: DesktopState) {
    item {
        var mac by remember { mutableStateOf("") }
        val msg by s.wolMsg.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(mac, { mac = it }, Modifier.weight(1f), singleLine = true, label = { Text(tr("MAC-Adresse")) })
                Button({ s.wake(mac) }) { Text(tr("Aufwecken")) }
            }
            if (msg.isNotEmpty()) Hint(msg)
            val hosts = s.hostScan.value.hosts.filter { it.mac.isNotEmpty() && !it.randomMac }
            if (hosts.isNotEmpty()) { Text(tr("Aus dem letzten Netzwerkscan"), color = C.dim, fontSize = 12.sp)
                for (h in hosts) Card(Modifier.clickable { mac = h.mac }) { Text("${h.displayName.ifEmpty { h.address }} · ${h.mac}", color = C.text, fontSize = 13.sp) } }
        }
    }
}

// ---------------- full network test ----------------
private fun LazyListScope.checkup(s: DesktopState) {
    val ck = s.checkup
    item {
        val chosen by ck.chosen.collectAsState()
        val run by ck.run.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(tr("Prüft das gewählte Netz in einem Durchgang mit den ausgewählten Tests und erstellt am Ende einen Bericht (PDF oder Text)."), color = C.dim, fontSize = 12.sp)
            if (!run.running) for (st in DesktopCheckup.Step.entries) LabeledToggle(tr(st.label) + " – " + tr(st.desc), st in chosen, { ck.choose(st, it) })
            if (run.running) Button({ ck.stop() }, colors = ButtonDefaults.buttonColors(containerColor = C.bad)) { Text(tr("Stopp")) }
            else Button({ ck.start() }, enabled = chosen.isNotEmpty()) { Text(tr("Netzwerk testen")) }
            if (run.running) LinearProgressIndicator({ run.lines.count { it.state !in setOf(DesktopCheckup.State.WAIT, DesktopCheckup.State.RUN) } / run.lines.size.coerceAtLeast(1).toFloat() },
                Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
        }
    }
    item {
        val run by ck.run.collectAsState()
        val scope = rememberCoroutineScope()
        if (run.lines.isEmpty()) return@item
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!run.running && run.finished > 0) {
                val (txt, col) = when (run.worst) { DesktopCheckup.State.FAIL -> tr("Probleme gefunden") to C.bad; DesktopCheckup.State.WARN -> tr("Auffälligkeiten gefunden") to C.mid; else -> tr("Alles in Ordnung") to C.good }
                Card { Column {
                    Text(txt, color = col, fontWeight = FontWeight.Bold, fontSize = 20.sp); Text(run.network, color = C.dim, fontSize = 12.sp)
                    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({ scope.launch { val f = PdfReport.newFile("netzwerktest"); withContext(Dispatchers.IO) { PdfReport.checkup(run, f) }; s.reportsChanged.value++; s.openReport.value = f } }) { Text(tr("PDF-Bericht anzeigen")) }
                        OutlinedButton({ val f = java.io.File(app.pocketnetscan.desktop.Store.reports, "netzwerktest_${System.currentTimeMillis()}.txt"); f.writeText(ck.text()); browse(f.absolutePath) }) { Text(tr("Als Text")) }
                    }
                } }
            }
            for (l in run.lines) CheckLine(l)
        }
    }
}

@Composable
private fun CheckLine(l: DesktopCheckup.Line) {
    var open by remember(l.step) { mutableStateOf(false) }
    Card(if (l.details.isNotEmpty()) Modifier.clickable { open = !open } else Modifier) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val col = when (l.state) { DesktopCheckup.State.OK -> C.good; DesktopCheckup.State.WARN -> C.mid; DesktopCheckup.State.FAIL -> C.bad; DesktopCheckup.State.RUN -> C.accent; else -> C.dim }
                Text(DesktopCheckup.stateSym(l.state), Modifier.width(28.dp), color = col, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Column(Modifier.weight(1f)) {
                    Text(tr(l.step.label), color = C.text, fontWeight = FontWeight.SemiBold)
                    Text(when (l.state) { DesktopCheckup.State.RUN -> tr("läuft …"); DesktopCheckup.State.WAIT -> tr("wartet"); else -> l.summary }, color = C.dim, fontSize = 12.sp)
                }
                if (l.details.isNotEmpty()) Text(if (open) "▲" else "▼", color = C.dim, fontSize = 12.sp)
            }
            if (open) SelectionContainer { Column(Modifier.padding(start = 28.dp, top = 4.dp)) { for (d in l.details) Text(d, color = C.dim, fontSize = 12.sp, fontFamily = Mono) } }
        }
    }
}
