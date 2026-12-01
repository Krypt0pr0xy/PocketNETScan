package app.pocketnetscan.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketnetscan.AppState
import app.pocketnetscan.net.Dns
import app.pocketnetscan.net.HttpCheck
import app.pocketnetscan.net.SubnetCalc
import app.pocketnetscan.tr
import kotlinx.coroutines.launch

// ---------------- DNS ----------------
private val dnsTypes = listOf(Dns.A, Dns.AAAA, Dns.CNAME, Dns.MX, Dns.TXT, Dns.NS, Dns.SOA, Dns.PTR, Dns.SRV, Dns.CAA)

fun LazyListScope.dnsTool(app: AppState) {
    item {
        val st by app.tools.dns.collectAsState()
        var name by rememberSaveable { mutableStateOf(app.toolTarget.value.ifEmpty { "google.ch" }) }
        var type by rememberSaveable { mutableIntStateOf(Dns.A) }
        var server by rememberSaveable { mutableStateOf("") }
        val netDns = app.currentLink()?.dns?.firstOrNull() ?: ""
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TargetField(name, { name = it; if (Dns.reverseOf(it.trim()) != null && type == Dns.A) type = Dns.PTR }, tr("Name oder IP-Adresse"))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (t in dnsTypes) Chip(Dns.typeName(t), type == t) { type = t }
            }
            OutlinedTextField(server, { server = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(tr("DNS-Server (leer = {0})", netDns.ifEmpty { tr("vom Netz") })) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (s in listOf("1.1.1.1", "8.8.8.8", "9.9.9.9")) Chip(s, server == s) { server = if (server == s) "" else s }
            }
            StartStop(st.running, { app.tools.lookup(name, type, server) }, null, tr("Abfragen"))
            if (st.error.isNotEmpty()) Hint(st.error, C.bad)
            st.response?.let { r ->
                val m = r.message
                Card {
                    Column {
                        if (m == null) Text(tr(r.error), color = C.bad)
                        else {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Tag(m.rcodeName, if (m.rcode == 0) C.good else C.bad)
                                Tag("${r.ms} ms")
                                if (m.authoritative) Tag(tr("autoritativ"), C.accent)
                                if (r.viaTcp) Tag("TCP")
                            }
                            Spacer(Modifier.height(4.dp))
                            KV(tr("Server"), r.server)
                            KV(tr("Abfrage"), "${st.query} ${Dns.typeName(st.type)}")
                            if (m.records.isEmpty()) Text(tr("Keine Einträge."), color = C.dim, fontSize = 13.sp)
                            for (sec in Dns.Section.entries) {
                                val recs = m.records.filter { it.section == sec }
                                if (recs.isEmpty()) continue
                                SectionTitle(when (sec) { Dns.Section.ANSWER -> tr("Antwort"); Dns.Section.AUTHORITY -> tr("Zuständig"); else -> tr("Zusätzlich") })
                                for (rec in recs) {
                                    Row {
                                        Text(rec.typeName, Modifier.width(52.dp), color = C.accent, fontFamily = Mono, fontSize = 12.sp)
                                        Column(Modifier.weight(1f)) {
                                            Text(rec.data, color = C.text, fontFamily = Mono, fontSize = 13.sp)
                                            Text("${rec.name} · TTL ${rec.ttl}", color = C.dim, fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------- HTTP / TLS ----------------
fun LazyListScope.httpTool(app: AppState) {
    item {
        val st by app.tools.http.collectAsState()
        var input by rememberSaveable { mutableStateOf(app.toolTarget.value.ifEmpty { "https://" }) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TargetField(input, { input = it }, tr("Adresse (z. B. 192.168.1.1, https://firma.ch)"))
            StartStop(st.running, { app.tools.checkHttp(input) }, null, tr("Prüfen"))
            if (st.running) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
            st.result?.let { r ->
                if (r.error.isNotEmpty()) Hint(tr(r.error), C.bad)
                if (r.steps.isNotEmpty()) Card {
                    Column {
                        for (s in r.steps) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Tag("${s.status}", when (s.status) { in 200..299 -> C.good; in 300..399 -> C.mid; else -> C.bad })
                                Spacer(Modifier.width(8.dp))
                                Text(s.url, Modifier.weight(1f), color = C.text, fontFamily = Mono, fontSize = 12.sp, maxLines = 2)
                                Text("${s.ms} ms", color = C.dim, fontFamily = Mono, fontSize = 12.sp)
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        if (r.title.isNotEmpty()) KV(tr("Titel"), r.title, mono = false)
                        if (r.server.isNotEmpty()) KV("Server", r.server, mono = false)
                        if (r.contentType.isNotEmpty()) KV(tr("Inhalt"), r.contentType)
                    }
                }
                r.tls?.let { t -> TlsCard(t) }
            }
        }
    }
}

@Composable
private fun TlsCard(t: HttpCheck.Tls) {
    val leaf = t.chain.firstOrNull() ?: return
    val ok = t.trusted && t.hostnameOk && leaf.daysLeft >= 0
    Card(highlight = ok) {
        Column {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Tag(if (ok) tr("Zertifikat gültig") else tr("Zertifikat NICHT gültig"), if (ok) C.good else C.bad)
                if (t.protocol.isNotEmpty()) Tag(t.protocol)
            }
            Spacer(Modifier.height(4.dp))
            KV(tr("Für"), leaf.subject)
            KV(tr("Namen"), leaf.names.take(8).joinToString(", ") + if (leaf.names.size > 8) " …" else "")
            KV(tr("Aussteller"), leaf.issuer, mono = false)
            KV(tr("Gültig"), tr("{0} bis {1}", HttpCheck.date(leaf.notBefore), HttpCheck.date(leaf.notAfter)))
            KV(tr("Restlaufzeit"), if (leaf.daysLeft >= 0) tr("{0} Tage", leaf.daysLeft) else tr("abgelaufen seit {0} Tagen", -leaf.daysLeft))
            KV(tr("Schlüssel"), leaf.keyInfo)
            if (t.cipher.isNotEmpty()) KV(tr("Verschlüsselung"), t.cipher)
            if (leaf.selfSigned) Text(tr("Selbst signiert (typisch für Router, Switches, Drucker)."), color = C.mid, fontSize = 12.sp)
            if (!t.hostnameOk) Text(tr("Der Name passt nicht zum Zertifikat."), color = C.bad, fontSize = 12.sp)
            if (!t.trusted) Text(tr("Nicht vertrauenswürdig: {0}", t.trustError), color = C.bad, fontSize = 12.sp)
            if (leaf.daysLeft in 0..29) Text(tr("Läuft bald ab."), color = C.mid, fontSize = 12.sp)
            KV("SHA-256", leaf.sha256.take(47) + "…")
            if (t.chain.size > 1) KV(tr("Kette"), t.chain.joinToString(" → ") { it.subject }, mono = false)
        }
    }
}

// ---------------- SNMP ----------------
fun LazyListScope.snmpTool(app: AppState) {
    item {
        val st by app.tools.snmp.collectAsState()
        var target by rememberSaveable { mutableStateOf(app.toolTarget.value) }
        var community by rememberSaveable { mutableStateOf(app.snmpCommunity.value) }
        var v2c by rememberSaveable { mutableStateOf(true) }
        val onlyUp by app.tools.snmpOnlyUp.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TargetField(target, { target = it })
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(community, { community = it }, Modifier.weight(1f), singleLine = true, label = { Text(tr("Community")) })
                Chip("v2c", v2c) { v2c = true }
                Chip("v1", !v2c) { v2c = false }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                StartStop(st.running, { app.snmpCommunity.value = community; app.tools.querySnmp(target, community, v2c) }, null, tr("Abfragen"))
                Spacer(Modifier.width(12.dp))
                Text(tr("Community gilt auch für den Netzwerkscan."), color = C.dim, fontSize = 11.sp)
            }
            if (st.running) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
            if (st.error.isNotEmpty()) Hint(st.error, C.bad)
            st.system?.let { sys ->
                Card {
                    Column {
                        Text(sys.name.ifEmpty { st.target }, color = C.text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        if (sys.descr.isNotEmpty()) Text(sys.descr, color = C.dim, fontSize = 12.sp, maxLines = 4)
                        Spacer(Modifier.height(4.dp))
                        if (sys.location.isNotEmpty()) KV(tr("Standort"), sys.location, mono = false)
                        if (sys.contact.isNotEmpty()) KV(tr("Kontakt"), sys.contact, mono = false)
                        if (sys.uptime.isNotEmpty()) KV(tr("Laufzeit"), sys.uptime)
                        if (sys.objectId.isNotEmpty()) KV("sysObjectID", sys.objectId)
                    }
                }
            }
            if (st.ifaces.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle(tr("Ports ({0} up / {1})", st.ifaces.count { it.up == true }, st.ifaces.size))
                    Spacer(Modifier.weight(1f))
                    Chip(tr("nur aktive"), onlyUp) { app.tools.snmpOnlyUp.value = !onlyUp }
                }
            }
        }
    }
    item {
        val st by app.tools.snmp.collectAsState()
        val onlyUp by app.tools.snmpOnlyUp.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (i in st.ifaces.filter { !onlyUp || it.up == true }) {
                Card {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val col = when { i.adminUp == false -> C.dim; i.up == true -> C.good; else -> C.bad }
                        Text("●", Modifier.width(18.dp), color = col)
                        Column(Modifier.weight(1f)) {
                            Text(i.name.ifEmpty { i.descr }, color = C.text, fontFamily = Mono, fontSize = 13.sp)
                            val sub = listOf(i.alias, if (i.name.isNotEmpty() && i.descr != i.name) i.descr else "").filter { it.isNotEmpty() }.joinToString(" · ")
                            if (sub.isNotEmpty()) Text(sub, color = C.dim, fontSize = 11.sp, maxLines = 1)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(when { i.adminUp == false -> tr("abgeschaltet"); i.up == true -> speedText(i.mbps); else -> tr("down") },
                                color = col, fontSize = 12.sp)
                            if (i.mac.isNotEmpty()) Text(i.mac, color = C.dim, fontFamily = Mono, fontSize = 10.sp)
                        }
                    }
                }
            }
        }
    }
}

private fun speedText(mbps: Long) = when {
    mbps <= 0 -> tr("up")
    mbps >= 1000 && mbps % 1000 == 0L -> "${mbps / 1000} Gbit/s"
    else -> "$mbps Mbit/s"
}

// ---------------- throughput ----------------
fun LazyListScope.perfTool(app: AppState) {
    item {
        val st by app.tools.perf.collectAsState()
        var target by rememberSaveable { mutableStateOf(app.toolTarget.value) }
        var port by rememberSaveable { mutableStateOf("5201") }
        var secs by rememberSaveable { mutableStateOf("10") }
        var par by rememberSaveable { mutableIntStateOf(1) }
        var reverse by rememberSaveable { mutableStateOf(false) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Misst den TCP-Durchsatz gegen einen iperf3-Server (z. B. auf einem PC: iperf3 -s) oder gegen ein zweites Handy mit PocketNETScan als Server."), color = C.dim, fontSize = 12.sp)
            TargetField(target, { target = it }, tr("iperf3-Server"))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) }, Modifier.width(90.dp), singleLine = true, label = { Text("Port") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                OutlinedTextField(secs, { secs = it.filter(Char::isDigit).take(3) }, Modifier.width(90.dp), singleLine = true, label = { Text(tr("Sekunden")) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                for (n in listOf(1, 4, 8)) Chip("×$n", par == n) { par = n }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip(tr("Upload (Handy sendet)"), !reverse) { reverse = false }
                Chip(tr("Download (-R)"), reverse) { reverse = true }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (st.running) Button({ app.tools.stopPerf() }, colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = C.bad)) { Text(tr("Stopp")) }
                else {
                    Button({ app.tools.startPerfClient(target, port.toIntOrNull() ?: 5201, secs.toIntOrNull() ?: 10, par, reverse) }, enabled = target.isNotBlank()) { Text(tr("Test starten")) }
                    OutlinedButton({ app.tools.startPerfServer() }) { Text(tr("Als Server")) }
                }
            }
            if (st.info.isNotEmpty()) Hint(st.info, C.accent)
            if (st.error.isNotEmpty()) Hint(tr(st.error), C.bad)
            if (st.intervals.isNotEmpty()) Card {
                Column {
                    Text(tr("Mbit/s pro Sekunde"), color = C.dim, fontSize = 12.sp)
                    val max = (st.intervals.maxOrNull() ?: 1.0).coerceAtLeast(1.0)
                    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(90.dp)) {
                        val w = size.width / maxOf(st.intervals.size, 10)
                        st.intervals.forEachIndexed { i, v ->
                            val h = (v / max).toFloat() * size.height
                            drawRect(C.accent, androidx.compose.ui.geometry.Offset(i * w, size.height - h), androidx.compose.ui.geometry.Size(w * 0.8f, h))
                        }
                    }
                    Text("%.1f Mbit/s".format(st.intervals.last()), color = C.text, fontFamily = Mono)
                }
            }
            st.result?.let { r ->
                Card(highlight = true) {
                    Column {
                        Text("%.1f Mbit/s".format(r.mbps), color = C.text, fontWeight = FontWeight.Bold, fontSize = 22.sp)
                        KV(tr("Richtung"), if (r.reverse) tr("Download (Server → Handy)") else tr("Upload (Handy → Server)"), mono = false)
                        KV(tr("Gesendet"), "%.1f MB · %.1f Mbit/s".format(r.sentBytes / 1e6, r.senderMbps))
                        KV(tr("Empfangen"), "%.1f MB".format(r.receivedBytes / 1e6))
                        KV(tr("Dauer"), "%.1f s · %d Stream(s)".format(r.seconds, r.streams))
                    }
                }
            }
            Text(tr("Nur TCP. Über WLAN oder einen USB-Adapter (eigener Treiber: Durchsatz durch den Handy-Prozessor begrenzt)."), color = C.dim, fontSize = 11.sp)
        }
    }
}

// ---------------- subnet calculator ----------------
fun LazyListScope.calcTool() {
    item {
        var input by rememberSaveable { mutableStateOf("192.168.1.10/24") }
        val v4 = remember(input) { SubnetCalc.v4(input) }
        val v6 = remember(input) { if (v4 == null) SubnetCalc.v6(input) else null }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(tr("Adresse/Präfix oder Adresse Maske")) }, placeholder = { Text("10.0.0.5 255.255.252.0 · 2001:db8::1/48") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (p in listOf(8, 16, 22, 24, 27, 30)) Chip("/$p", input.endsWith("/$p")) {
                    input = input.substringBefore('/').substringBefore(' ') + "/$p"
                }
            }
            val rows = v4?.rows() ?: v6?.rows()
            if (rows == null) Hint(tr("Eingabe nicht erkannt."), C.dim)
            else Card { Column { for ((k, v) in rows) KV(tr(k), tr(v)) } }
        }
    }
}

// ---------------- Wake-on-LAN ----------------
fun LazyListScope.wolTool(app: AppState) {
    item {
        val devices by app.tools.wolDevices.collectAsState()
        var name by rememberSaveable { mutableStateOf("") }
        var mac by rememberSaveable { mutableStateOf(app.toolTarget.value) }
        var msg by remember { mutableStateOf("") }
        val scope = rememberCoroutineScope()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Sendet das „Magic Packet“ an das ganze Netz (Broadcast, Port 9 und 7). Im BIOS/UEFI und am Netzwerkadapter muss Wake-on-LAN aktiv sein."),
                color = C.dim, fontSize = 12.sp)
            OutlinedTextField(mac, { mac = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr("MAC-Adresse")) },
                placeholder = { Text("aa:bb:cc:dd:ee:ff") })
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr("Name (zum Speichern)")) })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ scope.launch { msg = if (app.tools.wake(mac)) tr("Gesendet an {0}", mac) else tr("Ungültige MAC-Adresse") } }) { Text(tr("Aufwecken")) }
                TextButton({ msg = if (app.tools.addWol(name, mac)) tr("Gespeichert") else tr("Ungültige MAC-Adresse") }) { Text(tr("Speichern")) }
            }
            if (msg.isNotEmpty()) Text(msg, color = C.accent, fontSize = 13.sp)
            if (devices.isNotEmpty()) SectionTitle(tr("Gespeicherte Geräte"))
            for (d in devices) {
                Card {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(d.name, color = C.text, fontWeight = FontWeight.SemiBold)
                            Text(d.mac, color = C.dim, fontFamily = Mono, fontSize = 12.sp)
                        }
                        TextButton({ scope.launch { msg = if (app.tools.wake(d.mac)) tr("Gesendet an {0}", d.name) else tr("Fehler") } }) { Text(tr("Aufwecken")) }
                        TextButton({ app.tools.removeWol(d.mac) }) { Text(tr("Löschen"), color = C.bad) }
                    }
                }
            }
        }
    }
}
