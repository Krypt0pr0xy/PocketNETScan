package app.pocketnetscan.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Height
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketnetscan.AppState
import app.pocketnetscan.net.Hop
import app.pocketnetscan.net.IcmpResult
import app.pocketnetscan.net.InternetCheck
import app.pocketnetscan.net.NetSecurity
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.V6
import app.pocketnetscan.tr

/** Entries of the tools list; label and description are German UI texts (translated with [tr]). */
enum class Tool(val label: String, val desc: String, val icon: ImageVector) {
    CHECKUP("Netzwerk komplett testen", "Alle gewählten Tests nacheinander, am Ende ein Bericht", Icons.Filled.Checklist),
    CONSOLE("Konsole", "Seriell (USB), SSH und Telnet für Switches und Router", Icons.Filled.Terminal),
    PING("Ping", "Einzeln oder dauernd, mit Grafik, Verlust und Jitter", Icons.Filled.NetworkPing),
    INTERNET("Internet-Check", "Gateway, DNS, Internet, Anmeldeseite, öffentliche IP", Icons.Filled.Public),
    SPEED("Speedtest", "Download, Upload und Ping ins Internet (Cloudflare)", Icons.Filled.NetworkCheck),
    SECURITY("Netz-Sicherheit", "WLAN-Verschlüsselung, Fake-Hotspot, ARP-Spoofing, DNS- und HTTPS-Manipulation", Icons.Filled.Shield),
    TRACE("Traceroute", "Alle Router bis zum Ziel", Icons.Filled.Route),
    MTU("MTU-Test", "Größtes Paket ohne Fragmentierung", Icons.Filled.Height),
    IPV6("IPv6", "Eigene Adressen, Router, Geräte im Netz (Nachbarn)", Icons.Filled.Hub),
    PERF("Durchsatz (iperf3)", "Client und Server, kompatibel zu iperf3", Icons.Filled.Speed),
    DNS("DNS-Abfrage", "A, AAAA, MX, TXT, PTR … mit wählbarem Server", Icons.Filled.Dns),
    HTTP("Web und Zertifikat", "HTTP-Status, Weiterleitungen, Titel, TLS-Zertifikat", Icons.Filled.Lock),
    SNMP("SNMP / Switch-Ports", "Systeminfo und Port-Tabelle von Switches, Routern, Druckern", Icons.Filled.Router),
    CALC("Subnetz-Rechner", "IPv4 und IPv6", Icons.Filled.Calculate),
    WOL("Wake-on-LAN", "Geräte über das Netz einschalten", Icons.Filled.Power),
}

/** Tools tab: list of tools, or the opened tool. */
@Composable
fun ToolsScreen(app: AppState) {
    val open by app.openTool.collectAsState()
    val tool = open
    if (tool == null) {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { SectionTitle(tr("Werkzeuge")) }
            items(Tool.entries) { t ->
                Card(Modifier.clickable { app.toolTarget.value = ""; app.openTool.value = t }, highlight = t == Tool.CHECKUP) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(t.icon, null, tint = C.accent, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(tr(t.label), color = C.text, fontWeight = FontWeight.SemiBold)
                            Text(tr(t.desc), color = C.dim, fontSize = 12.sp)
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }
        return
    }
    BackHandler { app.openTool.value = null }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ app.openTool.value = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Zurück"), tint = C.text) }
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                FitText(tr(tool.label), color = C.text, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                FitText(tr("über {0}", app.tools.via), color = C.dim, fontSize = 12.sp)
            }
        }
        if (tool == Tool.CONSOLE) { ConsoleScreen(app); return@Column }
        // key: every tool keeps its own saved inputs
        key(tool) { LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (tool) {
                Tool.CONSOLE -> {}
                Tool.PING -> pingTool(app)
                Tool.INTERNET -> internetTool(app)
                Tool.SECURITY -> securityTool(app)
                Tool.SPEED -> speedTool(app)
                Tool.CHECKUP -> checkupTool(app)
                Tool.TRACE -> traceTool(app)
                Tool.MTU -> mtuTool(app)
                Tool.IPV6 -> ipv6Tool(app)
                Tool.PERF -> perfTool(app)
                Tool.DNS -> dnsTool(app)
                Tool.HTTP -> httpTool(app)
                Tool.SNMP -> snmpTool(app)
                Tool.CALC -> calcTool()
                Tool.WOL -> wolTool(app)
            }
            item { Spacer(Modifier.height(12.dp)) }
        } }
    }
}

/** Text field for a target (address or name), prefilled once from [initial]. */
@Composable
fun TargetField(value: String, onChange: (String) -> Unit, label: String = tr("Ziel (IP oder Name)")) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
}

/** IPv4 / IPv6 choice for ping, traceroute and MTU test (an IPv6 address is always IPv6). */
@Composable
fun FamilyChips(app: AppState) {
    val v6 by app.tools.preferV6.collectAsState()
    ChipRow {
        Chip("IPv4", !v6) { app.tools.setPreferV6(false) }
        Chip("IPv6", v6) { app.tools.setPreferV6(true) }
    }
}

/** Start button that turns into a red stop button while running. */
@Composable
fun StartStop(running: Boolean, onStart: () -> Unit, onStop: (() -> Unit)?, startLabel: String = tr("Start")) {
    if (running && onStop != null) Button(onStop, colors = ButtonDefaults.buttonColors(containerColor = C.bad)) { Text(tr("Stopp")) }
    else Button(onStart, enabled = !running) { Text(if (running) tr("Läuft …") else startLabel) }
}

private fun f1(v: Double) = if (v.isNaN()) "–" else "%.1f".format(v)

// ---------------- Ping ----------------
private fun LazyListScope.pingTool(app: AppState) {
    item {
        val st by app.tools.ping.collectAsState()
        var target by rememberSaveable { mutableStateOf(app.toolTarget.value.ifEmpty { app.currentLink()?.gateway?.let { Ipv4.format(it) } ?: "" }) }
        var endless by rememberSaveable { mutableStateOf(true) }
        var size by rememberSaveable { mutableStateOf("56") }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TargetField(target, { target = it })
            FamilyChips(app)
            ChipRow {
                Chip(tr("Dauer-Ping"), endless) { endless = true }
                Chip(tr("4 Pakete"), !endless) { endless = false }
                Spacer(Modifier.width(4.dp))
                OutlinedTextField(size, { size = it.filter(Char::isDigit).take(4) }, Modifier.width(110.dp), label = { Text(tr("Bytes")) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                StartStop(st.running, { app.tools.startPing(target, if (endless) 0 else 4, 1000, (size.toIntOrNull() ?: 56).coerceIn(0, 8972)) }, { app.tools.stopPing() })
                Spacer(Modifier.width(12.dp))
                if (st.ip.isNotEmpty()) Text(st.ip, color = C.dim, fontFamily = Mono, fontSize = 13.sp)
            }
            if (st.error.isNotEmpty()) Hint(st.error, C.bad)
            if (st.sent > 0) {
                Card {
                    Column {
                        ChipRow {
                            Tag(tr("{0} gesendet", st.sent))
                            Tag(tr("{0} % Verlust", "%.0f".format(st.loss)), if (st.loss == 0.0) C.good else if (st.loss < 10) C.mid else C.bad)
                            if (st.ttl > 0) Tag("TTL ${st.ttl}", C.dim)
                        }
                        Spacer(Modifier.height(6.dp))
                        KV(tr("Min / Mittel / Max"), "${f1(st.min)} / ${f1(st.avg)} / ${f1(st.max)} ms")
                        KV(tr("Jitter"), "${f1(st.jitter)} ms")
                        if (st.ttl > 0) KV(tr("System (TTL)"), osFromTtl(st.ttl), mono = false)
                        PingChart(st.lines.takeLast(60).map { it.ms })
                    }
                }
            }
        }
    }
    item {
        val st by app.tools.ping.collectAsState()
        Column {
            for (l in st.lines.takeLast(30).reversed()) {
                Row {
                    Text("#${l.seq}", Modifier.width(52.dp), color = C.dim, fontFamily = Mono, fontSize = 12.sp)
                    Text(l.text, color = if (l.ms != null) C.text else C.bad, fontFamily = Mono, fontSize = 12.sp)
                }
            }
        }
    }
}

/** Initial TTL of the answering system, guessed from the received TTL. */
fun osFromTtl(ttl: Int): String = when {
    ttl <= 64 -> tr("Linux, macOS, Android, iOS oder Gerät (Start-TTL 64), {0} Router dazwischen", 64 - ttl)
    ttl <= 128 -> tr("Windows (Start-TTL 128), {0} Router dazwischen", 128 - ttl)
    else -> tr("Netzwerkgerät, z. B. Switch/Router (Start-TTL 255), {0} Router dazwischen", 255 - ttl)
}

@Composable
private fun PingChart(values: List<Double?>) {
    if (values.isEmpty()) return
    val top = (values.filterNotNull().maxOrNull() ?: 10.0).coerceAtLeast(5.0) * 1.15
    Text(tr("Antwortzeit (Skala bis {0} ms)", "%.0f".format(top)), color = C.dim, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
    Canvas(Modifier.fillMaxWidth().height(90.dp).padding(top = 4.dp)) {
        val n = 60
        val w = size.width / n
        values.forEachIndexed { i, v ->
            val x = i * w
            if (v == null) drawRect(C.bad, Offset(x, 0f), Size(w * 0.7f, size.height))
            else {
                val h = (v / top).toFloat().coerceIn(0.02f, 1f) * size.height
                drawRect(C.signal(if (v < 20) -50 else if (v < 80) -65 else -75), Offset(x, size.height - h), Size(w * 0.7f, h))
            }
        }
    }
}

// ---------------- Internet check ----------------
private fun LazyListScope.internetTool(app: AppState) {
    item {
        val st by app.tools.internet.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Prüft Schritt für Schritt, wo die Verbindung abbricht. Die öffentliche IP wird bei Cloudflare (1.1.1.1) abgefragt."), color = C.dim, fontSize = 12.sp)
            StartStop(st.running, { app.tools.startInternet() }, null, tr("Prüfen"))
            if (st.running) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
        }
    }
    item {
        val st by app.tools.internet.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (s in st.steps) {
                Card {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val (sym, col) = when (s.state) {
                            InternetCheck.State.OK -> "✓" to C.good
                            InternetCheck.State.WARN -> "!" to C.mid
                            InternetCheck.State.FAIL -> "✕" to C.bad
                            InternetCheck.State.SKIP -> "–" to C.dim
                        }
                        Text(sym, Modifier.width(26.dp), color = col, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Column(Modifier.weight(1f)) {
                            Text(tr(s.title), color = C.text, fontWeight = FontWeight.SemiBold)
                            Text(tr(s.detail), color = C.dim, fontSize = 12.sp, fontFamily = Mono)
                        }
                        if (s.ms > 0) Text("${s.ms} ms", color = C.dim, fontFamily = Mono, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

// ---------------- network security ----------------
private fun LazyListScope.securityTool(app: AppState) {
    item {
        val st by app.tools.security.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Ist dieses Netz sicher (Hotel, Café, fremder Router)? Prüft WLAN-Verschlüsselung, Fake-Hotspots, ARP-Spoofing, gefälschtes DNS, abgefangenes HTTPS und IPv6-Router – wie die Netz-Sicherheit von PocketAP."), color = C.dim, fontSize = 12.sp)
            StartStop(st.running, { app.tools.runSecurity() }, null, tr("Prüfen"))
            if (st.running) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
                if (st.phase.isNotEmpty()) Text(st.phase, color = C.dim, fontSize = 12.sp)
            }
        }
    }
    item {
        val st by app.tools.security.collectAsState()
        val r = st.risk ?: return@item
        val col = when (r.stage) { 1 -> C.good; 2 -> C.mid; 3 -> C.warm; else -> C.bad }
        Card {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(st.network, color = C.dim, fontSize = 12.sp)
                Text(tr("Risiko: {0}", tr(r.label)) + " (${r.stage}/4)", color = col, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text(tr(r.text), color = C.text, fontSize = 13.sp)
                if (r.protectedStage != r.stage) Text(tr("Mit dem aktiven Schutz: {0}", tr(r.protectedLabel)), color = C.good, fontSize = 13.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (st.known) tr("Vertrautes Netz (Zuhause, Büro)") else tr("Fremdes Netz"), color = C.dim, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Button({ app.tools.setTrusted(st.key, !st.known) }, colors = ButtonDefaults.buttonColors(containerColor = C.cardHi, contentColor = C.text)) {
                        Text(if (st.known) tr("Nicht mehr vertrauen") else tr("Als vertraut merken"), fontSize = 12.sp)
                    }
                }
            }
        }
    }
    item {
        val st by app.tools.security.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (i in st.items) Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val (sym, col) = when (i.level) {
                        NetSecurity.Level.OK -> "✓" to C.good
                        NetSecurity.Level.INFO -> "i" to C.dim
                        NetSecurity.Level.WARN -> "!" to C.mid
                        NetSecurity.Level.BAD -> "✕" to C.bad
                    }
                    Text(sym, Modifier.width(26.dp), color = col, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Column(Modifier.weight(1f)) {
                        Text(i.title, color = C.text, fontWeight = FontWeight.SemiBold)
                        if (i.text.isNotEmpty()) Text(i.text, color = C.dim, fontSize = 12.sp)
                    }
                }
            }
        }
    }
    item {
        val st by app.tools.security.collectAsState()
        val r = st.risk ?: return@item
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(tr("Schutz"), color = C.text, fontWeight = FontWeight.SemiBold)
            for (a in r.advice) Card {
                Column {
                    Row {
                        Text(tr(a.title), color = C.text, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        val nc = when (a.need) { "nötig" -> C.bad; "empfohlen" -> C.mid; "aktiv" -> C.good; else -> C.dim }
                        Text(tr(a.need), color = nc, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    Text(tr(a.text), color = C.dim, fontSize = 12.sp)
                }
            }
        }
    }
}

// ---------------- IPv6 ----------------
private fun LazyListScope.ipv6Tool(app: AppState) {
    item {
        val l = app.currentLink()
        Card {
            Column {
                Text(tr("Dieses Netz"), color = C.text, fontWeight = FontWeight.SemiBold)
                val v6 = l?.ipv6 ?: emptyList()
                if (v6.isEmpty()) Text(tr("Keine IPv6-Adresse: In diesem Netz ist IPv6 aus."), color = C.mid, fontSize = 13.sp)
                for (a in v6) {
                    val kind = when { V6.isGlobal(a) -> tr("öffentlich (Internet)"); V6.isUla(a) -> tr("lokal (ULA)"); V6.isLinkLocal(a) -> tr("Link-lokal"); else -> "" }
                    KV(kind, a)
                }
                l?.gateway6?.let { KV(tr("IPv6-Router"), (it.hostAddress ?: "").substringBefore('%')) }
                val dns6 = l?.dns?.filter { ':' in it } ?: emptyList()
                if (dns6.isNotEmpty()) KV(tr("DNS (IPv6)"), dns6.joinToString(", "))
                if (v6.isNotEmpty() && v6.none { V6.isGlobal(it) }) Hint(tr("Nur Link-lokale/lokale Adressen: kein IPv6-Internet. Der Router verteilt kein öffentliches Präfix."), C.mid)
            }
        }
    }
    item {
        val st by app.tools.v6.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Sucht Geräte mit IPv6 im lokalen Netz: ein Ping an alle Geräte (ff02::1) und alle Router (ff02::2). Bei Adressen mit EUI-64 steht auch die MAC-Adresse drin."), color = C.dim, fontSize = 12.sp)
            StartStop(st.running, { app.tools.scanV6() }, null, tr("Nachbarn suchen"))
            if (st.running) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
            if (st.error.isNotEmpty()) Hint(st.error, C.mid)
            if (st.done && st.hosts.isNotEmpty()) Text(tr("{0} Geräte antworten", st.hosts.size), color = C.text, fontWeight = FontWeight.SemiBold)
        }
    }
    item {
        val st by app.tools.v6.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (h in st.hosts) Card(Modifier.clickable { app.toolTarget.value = h.address; app.openTool.value = Tool.PING }) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(h.address, Modifier.weight(1f), color = C.text, fontFamily = Mono, fontSize = 12.sp)
                        if (h.router) Tag(tr("Router"), C.accent)
                        if (h.own) Tag(tr("dieses Handy"), C.dim)
                        if (h.ms > 0) Text(" %.1f ms".format(h.ms), color = C.dim, fontFamily = Mono, fontSize = 12.sp)
                    }
                    if (h.name.isNotEmpty()) Text(h.name, color = C.dim, fontSize = 12.sp)
                    if (h.mac.isNotEmpty()) Text("MAC ${h.mac}" + if (h.vendor.isNotEmpty()) " · ${h.vendor}" else "", color = C.dim, fontSize = 12.sp, fontFamily = Mono)
                }
            }
            if (st.hosts.isNotEmpty()) Text(tr("Antippen = Ping an dieses Gerät."), color = C.dim, fontSize = 11.sp)
        }
    }
}

// ---------------- Traceroute ----------------
private fun LazyListScope.traceTool(app: AppState) {
    item {
        val st by app.tools.trace.collectAsState()
        var target by rememberSaveable { mutableStateOf(app.toolTarget.value.ifEmpty { "google.ch" }) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TargetField(target, { target = it })
            FamilyChips(app)
            Row(verticalAlignment = Alignment.CenterVertically) {
                StartStop(st.running, { app.tools.startTrace(target) }, { app.tools.stopTrace() })
                Spacer(Modifier.width(12.dp))
                if (st.ip.isNotEmpty()) Text(st.ip, color = C.dim, fontFamily = Mono, fontSize = 13.sp)
            }
            if (st.error.isNotEmpty()) Hint(st.error, C.bad)
            if (st.running) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
            if (!st.running && st.hops.isNotEmpty()) {
                val last = st.hops.last()
                Text(when {
                    last.reachedTarget -> tr("Ziel nach {0} Stationen erreicht.", last.ttl)
                    last.unreachable != null -> tr("Abbruch: {0}", tr(last.unreachable!!.unreachText))
                    else -> tr("Ziel nicht erreicht (nach {0} Stationen).", last.ttl)
                }, color = C.dim, fontSize = 12.sp)
            }
        }
    }
    item {
        val st by app.tools.trace.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { for (h in st.hops) HopRow(h) }
    }
}

@Composable
private fun HopRow(h: Hop) {
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${h.ttl}", Modifier.width(30.dp), color = C.accent, fontFamily = Mono, fontWeight = FontWeight.Bold)
            Column(Modifier.weight(1f)) {
                Text(h.fromText.ifEmpty { "* * *" }, color = if (h.fromText.isNotEmpty()) C.text else C.dim, fontFamily = Mono, fontSize = if (':' in h.fromText) 12.sp else 14.sp)
                if (h.name.isNotEmpty()) Text(h.name, color = C.dim, fontSize = 12.sp)
            }
            Text(h.answers.joinToString("  ") { if (it.status == IcmpResult.Status.TIMEOUT || it.rttUs == 0) "*" else "%.1f".format(it.ms) } +
                if (h.answers.any { it.status != IcmpResult.Status.TIMEOUT && it.rttUs != 0 }) " ms" else "",
                color = C.dim, fontFamily = Mono, fontSize = 12.sp)
        }
    }
}

// ---------------- MTU ----------------
private fun LazyListScope.mtuTool(app: AppState) {
    item {
        val st by app.tools.mtu.collectAsState()
        var target by rememberSaveable { mutableStateOf(app.toolTarget.value.ifEmpty { "1.1.1.1" }) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Sucht das größte Paket, das mit „nicht fragmentieren“ beim Ziel ankommt. Typisch: 1500 (Ethernet), 1492 (PPPoE/DSL), weniger bei VPN."), color = C.dim, fontSize = 12.sp)
            TargetField(target, { target = it })
            FamilyChips(app)
            StartStop(st.running, { app.tools.startMtu(target) }, null, tr("Testen"))
            if (st.error.isNotEmpty()) Hint(st.error, C.bad)
            if (st.running) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
            st.result?.let { r ->
                Card(highlight = r.pathMtu > 0) {
                    Column {
                        if (r.pathMtu > 0) {
                            Text(tr("Pfad-MTU: {0} Bytes", r.pathMtu), color = C.text, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            KV(tr("Ping-Größe"), tr("{0} Bytes Nutzdaten (ping -s)", r.pathMtu - r.overhead))
                            KV("TCP-MSS", tr("{0} Bytes", r.pathMtu - r.overhead - 12))
                            if (r.limitedByText.isNotEmpty()) KV(tr("Begrenzt durch"), r.limitedByText)
                        } else Text(tr(r.note), color = C.bad)
                        KV(tr("Versuche"), "${r.probes}")
                    }
                }
            }
            for (l in st.log) Text(l, color = C.dim, fontFamily = Mono, fontSize = 12.sp)
        }
    }
}
