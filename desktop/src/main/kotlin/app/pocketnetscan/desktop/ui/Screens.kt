package app.pocketnetscan.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketnetscan.desktop.DesktopState
import app.pocketnetscan.desktop.Iface
import app.pocketnetscan.net.Band
import app.pocketnetscan.net.Host
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.Mac
import app.pocketnetscan.net.NetMap
import app.pocketnetscan.net.Ports
import app.pocketnetscan.net.WifiMath
import app.pocketnetscan.tr
import app.pocketnetscan.ui.C
import app.pocketnetscan.ui.Card
import app.pocketnetscan.ui.Chip
import app.pocketnetscan.ui.ChipRow
import app.pocketnetscan.ui.Hint
import app.pocketnetscan.ui.KV
import app.pocketnetscan.ui.Mono
import app.pocketnetscan.ui.NetMapCard
import app.pocketnetscan.ui.SectionTitle
import app.pocketnetscan.ui.StartStop
import app.pocketnetscan.ui.Tag
import app.pocketnetscan.ui.typeIcon

@Composable
fun Page(content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) =
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Spacer(Modifier.size(8.dp)) }
        content()
        item { Spacer(Modifier.size(20.dp)) }
    }

// ---------------- network ----------------
@Composable
fun NetworkScreen(s: DesktopState, openTool: (Tool) -> Unit, onPortScan: (String) -> Unit) {
    val ifs by s.ifaces.collectAsState()
    val sel by s.selected.collectAsState()
    val scan by s.hostScan.collectAsState()
    val cur = ifs.firstOrNull { it.name == sel }
    var range by remember { mutableStateOf("") }
    var auto by remember { mutableStateOf(true) }
    var map by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(cur?.subnet) { if (auto || range.isEmpty()) cur?.subnet?.let { range = it.toString() } }
    Page {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(tr("Netzwerke des PCs"), Modifier.weight(1f))
                TextButton({ s.refreshIfaces() }) { Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(6.dp)); Text(tr("Aktualisieren")) }
            }
        }
        if (ifs.isEmpty()) item { Hint(tr("Keine Netzwerkschnittstelle gefunden.")) }
        items(ifs, key = { "if" + it.name }) { l -> IfaceCard(l, l.name == sel) { s.selected.value = l.name; auto = true } }
        item {
            OutlinedButton({ openTool(Tool.CHECKUP) }, Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Checklist, null, tint = C.accent); Spacer(Modifier.width(8.dp)); Text(tr("Netzwerk komplett testen"))
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle(tr("Geräte im Netz suchen"))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(range, { range = it; auto = false }, Modifier.weight(1f), singleLine = true, label = { Text(tr("Bereich")) },
                        placeholder = { Text("192.168.1.0/24, 10.0.0.1-50") })
                    StartStop(scan.running, { s.startHostScan(range) }, { s.stopHostScan() }, tr("Suchen"))
                }
                if (scan.running) {
                    LinearProgressIndicator({ if (scan.total > 0) scan.done.toFloat() / scan.total else 0f }, Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
                    Text(scan.phase, color = C.dim, fontSize = 12.sp)
                }
                if (scan.error.isNotEmpty()) Hint(scan.error, C.bad)
                Text(tr("Nur Netze scannen, für die du berechtigt bist."), color = C.dim, fontSize = 11.sp)
            }
        }
        if (scan.hosts.isNotEmpty()) item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(tr("Geräte ({0})", scan.hosts.size), Modifier.weight(1f))
                ChipRow { Chip(tr("Liste"), !map) { map = false }; Chip(tr("Netzkarte"), map) { map = true } }
            }
        }
        if (map && scan.hosts.isNotEmpty()) item(key = "map") {
            val hosts = scan.hosts
            NetMapCard(key = listOf(hosts.map { it.ip to it.type }, ifs.map { it.name to it.ipv4 }, sel), build = {
                val nets = ifs.filter { it.ipv4 != null }.map { NetMap.Net(it.name, tr(it.kind.label) + if (it.ssid.isNotEmpty()) " · ${it.ssid}" else " · ${it.name}",
                    it.subnet?.toString() ?: it.name, it.up, it.gateway) }
                NetMap.build(nets, hosts, sel, cur?.ipv4, tr("Dieser PC"))
            }, onOpen = { ip -> map = false; open = ip })
        }
        if (!map) items(scan.hosts, key = { "h" + it.ip }) { h ->
            HostRow(h, open == h.ip, { open = if (open == h.ip) null else h.ip }, { onPortScan(h.address) })
        }
    }
}

@Composable
private fun IfaceCard(l: Iface, selected: Boolean, onSelect: () -> Unit) {
    Card(Modifier.clickable(onClick = onSelect), highlight = selected) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(l.title, color = C.text, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (selected) Tag(tr("gewählt"), C.accent)
                Spacer(Modifier.width(6.dp))
                Tag(if (l.up) tr("verbunden") else tr("getrennt"), if (l.up) C.good else C.dim)
            }
            KV("IPv4", l.ipv4?.let { "${Ipv4.format(it)}/${l.prefix}" } ?: "–")
            l.gateway?.let { KV(tr("Router"), Ipv4.format(it)) }
            if (l.dns.isNotEmpty()) KV(tr("DNS-Server"), l.dns.joinToString(", "))
            if (l.ipv6.isNotEmpty()) KV("IPv6", l.ipv6.joinToString("\n"))
            if (l.mac.isNotEmpty()) KV("MAC", l.mac)
            if (l.ssid.isNotEmpty()) KV(tr("WLAN"), "${l.ssid} · ${l.signal} dBm · ${l.freq} MHz")
            if (l.speedMbps > 0) KV("Link", "${l.speedMbps} Mbit/s")
            KV("MTU", "${l.mtu}" + if (l.driver.isNotEmpty()) " · ${tr("Treiber")} ${l.driver}" else "")
        }
    }
}

@Composable
private fun HostRow(h: Host, open: Boolean, onClick: () -> Unit, onPortScan: () -> Unit) {
    Card(Modifier.clickable(onClick = onClick)) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(typeIcon(h.type), null, tint = C.accent, modifier = Modifier.size(26.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(h.displayName.ifEmpty { h.address }, color = C.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOf(h.address, h.vendor.ifEmpty { if (h.randomMac) tr("Zufällige MAC (privat)") else "" }, tr(h.type.label))
                        .filter { it.isNotEmpty() }.joinToString(" · "), color = C.dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (h.openPorts.isNotEmpty()) Text(h.openPorts.take(6).joinToString(" "), color = C.dim, fontFamily = Mono, fontSize = 11.sp)
                Spacer(Modifier.width(8.dp))
                Text(if (h.millis > 0) "${h.millis} ms" else "", color = C.dim, fontFamily = Mono, fontSize = 12.sp)
            }
            if (open) Column(Modifier.padding(start = 38.dp, top = 6.dp)) {
                KV("IPv4", h.address)
                if (h.mac.isNotEmpty()) KV("MAC", h.mac)
                if (h.vendor.isNotEmpty()) KV(tr("Hersteller"), h.vendor)
                if (h.name.isNotEmpty()) KV("DNS", h.name)
                if (h.mdns.isNotEmpty()) KV("mDNS", h.mdns)
                if (h.netbios.isNotEmpty()) KV("NetBIOS", h.netbios + if (h.workgroup.isNotEmpty()) " (${h.workgroup})" else "")
                if (h.upnpName.isNotEmpty() || h.upnpModel.isNotEmpty()) KV("UPnP", listOf(h.upnpName, h.upnpModel).filter { it.isNotEmpty() }.joinToString(" · "))
                if (h.snmpDescr.isNotEmpty()) KV("SNMP", h.snmpDescr)
                if (h.services.isNotEmpty()) KV(tr("Dienste"), h.services.joinToString("\n") { "${it.type} ${it.instance}".trim() })
                if (h.openPorts.isNotEmpty()) KV(tr("Offene Ports"), h.openPorts.joinToString("\n") { "$it ${Ports.name(it, h)}".trim() })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onPortScan) { Text(tr("Portscan")) }
                    h.openPorts.firstOrNull { it in setOf(80, 443, 8080, 8443) }?.let { p ->
                        OutlinedButton({ browse((if (p == 443 || p == 8443) "https" else "http") + "://${h.address}:$p") }) { Text(tr("Web öffnen")) }
                    }
                }
            }
        }
    }
}

fun browse(url: String) { try { ProcessBuilder("xdg-open", url).start() } catch (_: Exception) {} }

// ---------------- WLAN ----------------
@Composable
fun WifiScreen(s: DesktopState) {
    val st by s.wifi.collectAsState()
    LaunchedEffect(Unit) { if (st.aps.isEmpty()) s.scanWifi() }
    Page {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(tr("WLAN ({0} Netze)", st.aps.size), Modifier.weight(1f))
                StartStop(st.running, { s.scanWifi() }, null, tr("Scannen"))
            }
        }
        if (st.error.isNotEmpty()) item { Hint(st.error, C.mid) }
        if (st.aps.isNotEmpty()) item {
            Card {
                Column {
                    Text(tr("Empfohlene Kanäle"), color = C.text, fontWeight = FontWeight.SemiBold)
                    for (b in listOf(Band.GHZ_2_4, Band.GHZ_5)) {
                        val best = WifiMath.recommend(st.aps, b).take(3)
                        if (best.isNotEmpty()) KV(b.label, best.joinToString(", ") { it.first.toString() })
                    }
                }
            }
        }
        items(st.aps, key = { it.bssid + it.frequency }) { ap ->
            Card(highlight = ap.connected) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${ap.rssi}", Modifier.width(48.dp), color = C.signal(ap.rssi), fontFamily = Mono, fontWeight = FontWeight.Bold)
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(ap.ssid.ifEmpty { tr("‹versteckt›") }, color = C.text, fontWeight = FontWeight.SemiBold)
                            if (ap.connected) { Spacer(Modifier.width(6.dp)); Tag(tr("verbunden"), C.good) }
                        }
                        Text(listOf(ap.bssid, s.oui.vendorGuess(ap.bssid).first).filter { it.isNotEmpty() }.joinToString(" · "), color = C.dim, fontSize = 12.sp)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("${ap.band.label} · K${ap.channel}", color = C.text, fontSize = 12.sp)
                        Tag(ap.security, if (app.pocketnetscan.net.NetSecurity.secRank(ap.security) <= 1) C.bad else if (app.pocketnetscan.net.NetSecurity.secRank(ap.security) == 2) C.mid else C.dim)
                    }
                }
            }
        }
    }
}

// ---------------- port scan ----------------
@Composable
fun PortScreen(s: DesktopState) {
    val st by s.portScan.collectAsState()
    val pre by s.portTarget.collectAsState()
    var target by remember { mutableStateOf("") }
    var spec by remember { mutableStateOf(Ports.Preset.COMMON.spec) }
    var preset by remember { mutableStateOf<Ports.Preset?>(Ports.Preset.COMMON) }
    LaunchedEffect(pre) { if (pre.isNotEmpty()) { target = pre; s.portTarget.value = "" } }
    LaunchedEffect(Unit) { if (target.isEmpty()) s.current()?.gateway?.let { target = Ipv4.format(it) } }
    Page {
        item { SectionTitle(tr("Portscan")) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(target, { target = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr("Ziel (IP oder Name)")) })
                ChipRow { for (p in Ports.Preset.entries) Chip(tr(p.label), preset == p) { preset = p; spec = p.spec } }
                OutlinedTextField(spec, { spec = it; preset = Ports.Preset.entries.firstOrNull { p -> p.spec == it } }, Modifier.fillMaxWidth(), label = { Text(tr("Ports")) }, maxLines = 3)
                StartStop(st.running, { s.startPortScan(target, spec) }, { s.stopPortScan() }, tr("Scan starten"))
                if (st.running) LinearProgressIndicator({ if (st.total > 0) st.done.toFloat() / st.total else 0f }, Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
                if (st.error.isNotEmpty()) Hint(st.error, C.bad)
                if (st.total > 0) Text(tr("{0} offen · {1} geschlossen · {2} gefiltert", st.results.size, st.closed, st.filtered) +
                    if (st.resolved.isNotEmpty()) " · ${st.resolved}" else "", color = C.dim, fontSize = 12.sp)
            }
        }
        items(st.results, key = { "p" + it.port }) { r ->
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${r.port}", Modifier.width(70.dp), color = C.accent, fontFamily = Mono, fontWeight = FontWeight.Bold)
                    Column(Modifier.weight(1f)) {
                        Text(tr(r.service).ifEmpty { "–" }, color = C.text)
                        if (r.banner.isNotEmpty()) SelectionContainer { Text(r.banner, color = C.dim, fontFamily = Mono, fontSize = 11.sp, maxLines = 3) }
                    }
                    Text("${r.millis} ms", color = C.dim, fontFamily = Mono, fontSize = 12.sp)
                    Ports.action(r.port, st.resolved.ifEmpty { st.target })?.let { a ->
                        if (a.url.startsWith("http")) TextButton({ browse(a.url) }) { Text(tr(a.label)) }
                    }
                }
            }
        }
    }
}

@Composable
fun Divider() = HorizontalDivider(color = C.line, thickness = 0.5.dp)

@Composable
fun MacText(mac: String) = Text(mac + if (Mac.isRandom(mac)) " ⓡ" else "", color = C.dim, fontFamily = Mono, fontSize = 12.sp)
