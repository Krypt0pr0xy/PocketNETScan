package app.pocketnetscan.ui

import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.DeviceUnknown
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.LaptopMac
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.DeviceHub
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import app.pocketnetscan.net.DeviceType
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketnetscan.AppState
import app.pocketnetscan.net.FoundBy
import app.pocketnetscan.net.Host
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.NetLink
import app.pocketnetscan.net.NetMap
import app.pocketnetscan.net.Ports
import app.pocketnetscan.net.UsbItem
import app.pocketnetscan.net.WifiMath
import app.pocketnetscan.tr

/** Network tab: the phone's networks and the device scan of the selected one. */
@Composable
fun NetworkScreen(app: AppState, onPortScan: (String) -> Unit) {
    val links by app.links.collectAsState()
    val selected by app.selectedNet.collectAsState()
    val scan by app.hostScan.collectAsState()
    val prof by app.profiles.collectAsState()
    val usb by app.usb.collectAsState()
    LaunchedEffect(links) { app.refreshUsb() }
    val link = links.firstOrNull { it.id == selected && it.scannable } ?: links.firstOrNull { it.scannable }
    var range by rememberSaveable { mutableStateOf("") }
    // prefill the range from the chosen network, unless the user typed something else
    var autoRange by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(link?.subnet) { if (autoRange || range.isEmpty()) link?.subnet?.let { range = it.toString() } }
    var open by remember { mutableStateOf<Long?>(null) }
    var showMap by rememberSaveable { mutableStateOf(false) }
    // network cards start collapsed (one summary line), so the device list is visible right away
    var expanded by rememberSaveable { mutableStateOf(setOf<String>()) }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        item { SectionTitle(tr("Netzwerke des Handys")) }
        if (links.isEmpty()) item { Hint(tr("Keine Netzwerkverbindung. WLAN verbinden oder USB-LAN-Adapter einstecken.")) }
        items(links, key = { "l" + it.id }) { l ->
            Spacer(Modifier.height(8.dp))
            LinkCard(l, selectedNow = l.id == link?.id, expanded = l.id in expanded,
                onExpand = { expanded = if (l.id in expanded) expanded - l.id else expanded + l.id }) {
                if (l.scannable) { app.selectedNet.value = l.id; autoRange = true }
            }
        }
        if (usb.isNotEmpty()) {
            item { SectionTitle(tr("USB-Geräte")) }
            items(usb, key = { "u" + it.id }) { u -> UsbCard(u); Spacer(Modifier.height(8.dp)) }
        }
        item {
            androidx.compose.material3.OutlinedButton({ app.openToolWith(Tool.CHECKUP, "") },
                Modifier.fillMaxWidth().padding(top = 8.dp)) {
                androidx.compose.material3.Icon(Icons.Filled.Checklist, null, tint = C.accent)
                Spacer(Modifier.width(8.dp))
                Text(tr("Netzwerk komplett testen"))
            }
        }
        item {
            Column(Modifier.padding(top = 8.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle(tr("Geräte im Netz suchen"))
                // range and start button in one row, status below
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(range, { range = it; autoRange = false }, Modifier.weight(1f),
                        label = { Text(tr("Bereich")) }, singleLine = true,
                        placeholder = { Text("192.168.1.0/24, 10.0.0.1-50") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    if (scan.running) {
                        Button({ app.stopHostScan() }, colors = ButtonDefaults.buttonColors(containerColor = C.bad)) { Text(tr("Stopp")) }
                    } else {
                        Button({ app.startHostScan(range) }, enabled = link != null || range.isNotBlank()) { Text(tr("Scannen")) }
                    }
                }
                Text(when {
                    scan.running && scan.done < scan.total -> tr("{0} / {1} geprüft · {2} gefunden", scan.done, scan.total, scan.hosts.size)
                    scan.running -> tr("{0} · {1} gefunden", scan.phase, scan.hosts.size)
                    scan.finishedAt > 0 -> tr("{0} Geräte gefunden", scan.hosts.size)
                    else -> tr("über {0}", link?.let { "${it.kind.label} (${it.iface})" } ?: "–")
                }, color = C.dim, fontSize = 13.sp)
                if (scan.running && scan.done < scan.total) LinearProgressIndicator(
                    progress = { scan.done / scan.total.toFloat() }, Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
                else if (scan.running) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
                if (scan.error.isNotEmpty()) Hint(scan.error, C.bad)
                if (scan.arpReadable == false) Text(tr("MAC-Adressen: Dieses Android lässt Apps die ARP-Tabelle nicht lesen. MACs kommen hier nur von Windows-PCs und NAS (NetBIOS). Vollständiger ARP-Scan: USB-Adapter im Tab LAN übernehmen."),
                    color = C.dim, fontSize = 11.sp)
                Text(tr("Nur Netze scannen, für die du berechtigt bist."), color = C.dim, fontSize = 11.sp)
            }
        }
        if (scan.hosts.isNotEmpty()) item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(tr("Geräte ({0})", scan.hosts.size), Modifier.weight(1f))
                Chip(tr("Liste"), !showMap) { showMap = false }
                Spacer(Modifier.width(6.dp))
                Chip(tr("Netzkarte"), showMap) { showMap = true }
            }
        }
        if (showMap && scan.hosts.isNotEmpty()) item(key = "map") {
            val hosts = scan.hosts
            NetMapCard(key = listOf(hosts.map { it.ip to it.type }, links.map { it.id to it.ipv4 }, link?.id),
                build = {
                    val nets = links.map { l ->
                        NetMap.Net(l.id, tr(l.kind.label) + if (l.ssid.isNotEmpty()) " · ${l.ssid}" else "",
                            l.subnet?.toString() ?: l.iface, l.ipv4 != null, l.gateway)
                    }
                    NetMap.build(nets, hosts, link?.id, link?.ipv4, tr("Dieses Handy"))
                },
                onOpen = { ip -> showMap = false; open = ip })
        }
        if (!showMap) itemsIndexed(scan.hosts, key = { _, h -> "h" + h.ip }) { i, h ->
            HostRow(h, link, open == h.ip, first = i == 0, last = i == scan.hosts.lastIndex,
                onClick = { open = if (open == h.ip) null else h.ip }, onPortScan = { onPortScan(h.address) },
                onTool = { t, target -> app.openToolWith(t, target) }, note = prof.let { app.activeProfile()?.noteFor(h) },
                onNote = { n, t -> app.saveNote(h, n, t) })
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

/**
 * One network of the phone. Collapsed it shows a summary line (address, gateway); the chevron
 * opens all details. Tapping the card selects the network for the device scan.
 */
@Composable
private fun LinkCard(l: NetLink, selectedNow: Boolean, expanded: Boolean, onExpand: () -> Unit, onSelect: () -> Unit) {
    Card(Modifier.clickable(onClick = onSelect), highlight = selectedNow) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (l.scannable) RadioButton(selectedNow, null, colors = RadioButtonDefaults.colors(selectedColor = C.accent))
                Column(Modifier.weight(1f)) {
                    Text(tr(l.kind.label) + if (l.ssid.isNotEmpty()) " · ${l.ssid}" else "", color = C.text, fontWeight = FontWeight.SemiBold)
                    val summary = listOfNotNull(l.ipv4?.let { "${Ipv4.format(it)}/${l.prefix}" }, l.gateway?.let { "GW " + AppState.fmt(it) })
                    Text(summary.joinToString(" · ").ifEmpty { l.iface }, color = C.dim, fontSize = 12.sp)
                }
                if (l.kind == NetLink.Kind.WIFI && l.rssi != 0) Text("${l.rssi} dBm", color = C.signal(l.rssi), fontFamily = Mono, fontSize = 13.sp)
                IconButton(onExpand) {
                    Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, tr(if (expanded) "Weniger" else "Details"), tint = C.dim)
                }
            }
            if (expanded) {
                Spacer(Modifier.height(4.dp))
                KV(tr("Schnittstelle"), l.iface)
                if (l.kind == NetLink.Kind.WIFI && l.linkMbps > 0) KV(tr("Verbindung"), tr("{0} Mbit/s · Kanal {1}", l.linkMbps, WifiMath.channel(l.frequency)), mono = false)
                KV(tr("IPv4"), l.ipv4?.let { "${Ipv4.format(it)}/${l.prefix}" } ?: "–", copy = l.ipv4?.let { Ipv4.format(it) })
                l.subnet?.let { KV(tr("Netz"), tr("{0} ({1} Adressen)", it, it.hostCount)) }
                KV(tr("Gateway"), AppState.fmt(l.gateway), copy = l.gateway?.let { AppState.fmt(it) })
                KV("DNS", l.dns.joinToString(", ").ifEmpty { "–" }, copy = l.dns.joinToString(", ").ifEmpty { null })
                if (l.dhcpServer != null) KV(tr("DHCP-Server"), AppState.fmt(l.dhcpServer))
                if (l.domain.isNotEmpty()) KV(tr("Domäne"), l.domain)
                if (l.mtu > 0) KV("MTU", "${l.mtu}")
                for (v6 in l.ipv6) KV(when { app.pocketnetscan.net.V6.isGlobal(v6) -> "IPv6"; app.pocketnetscan.net.V6.isUla(v6) -> tr("IPv6 lokal"); else -> "IPv6 Link" }, v6, copy = v6)
                l.gateway6?.let { KV(tr("IPv6-Router"), (it.hostAddress ?: "").substringBefore('%')) }
                if (l.kind == NetLink.Kind.ETHERNET) {
                    Spacer(Modifier.height(4.dp))
                    Text(tr("Hinweis: Android erlaubt am USB-LAN-Adapter nur DHCP. Für feste IP, VLAN und LLDP den Adapter im Tab LAN übernehmen."),
                        color = C.dim, fontSize = 11.sp)
                }
            }
        }
    }
}

/** Port tags shown in a collapsed device row. */
private const val MAX_PORT_TAGS = 5

internal fun typeIcon(t: DeviceType): ImageVector = when (t) {
    DeviceType.ROUTER -> Icons.Filled.Router
    DeviceType.NETWORK -> Icons.Filled.DeviceHub
    DeviceType.PRINTER -> Icons.Filled.Print
    DeviceType.NAS -> Icons.Filled.Storage
    DeviceType.CAMERA -> Icons.Filled.Videocam
    DeviceType.MEDIA -> Icons.Filled.Tv
    DeviceType.CHROMECAST -> Icons.Filled.Cast
    DeviceType.WINDOWS -> Icons.Filled.DesktopWindows
    DeviceType.APPLE_COMPUTER -> Icons.Filled.LaptopMac
    DeviceType.PHONE -> Icons.Filled.PhoneAndroid
    DeviceType.IOT -> Icons.Filled.Lightbulb
    DeviceType.SERVER -> Icons.Filled.Dns
    DeviceType.VIRTUAL -> Icons.Filled.Cloud
    DeviceType.UNKNOWN -> Icons.Filled.DeviceUnknown
}

/**
 * One device as a compact row of the grouped device list: type icon, name (own name, Bonjour,
 * NetBIOS, UPnP or DNS name), address and vendor, response time. Tapping opens the details,
 * notes and actions below the row.
 */
@Composable
private fun HostRow(h: Host, link: NetLink?, open: Boolean, first: Boolean, last: Boolean, onClick: () -> Unit, onPortScan: () -> Unit,
                    onTool: (Tool, String) -> Unit, note: app.pocketnetscan.data.DeviceNote?, onNote: (String, String) -> Unit) {
    val ctx = LocalContext.current
    val copy = rememberCopy()
    // SSH/Telnet open the own console, everything else the app for the URL (browser, file manager …)
    val runAction: (Ports.Action) -> Unit = { a -> if (a.inApp) onTool(Tool.CONSOLE, a.url) else openUrl(ctx, a.url) }
    // rows of one list: rounded only at the top of the first and the bottom of the last row
    val shape = RoundedCornerShape(topStart = if (first) 12.dp else 0.dp, topEnd = if (first) 12.dp else 0.dp,
        bottomStart = if (last) 12.dp else 0.dp, bottomEnd = if (last) 12.dp else 0.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(if (open) C.cardHi else C.card)) {
        if (!first) HorizontalDivider(Modifier.padding(start = 60.dp), color = C.line, thickness = 0.5.dp)
        Column(Modifier.clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val known = h.type != DeviceType.UNKNOWN
                Box(Modifier.size(36.dp).clip(CircleShape).background(if (known) C.accent.copy(alpha = 0.14f) else C.line.copy(alpha = 0.5f)),
                    contentAlignment = Alignment.Center) {
                    Icon(typeIcon(h.type), tr(h.type.label), tint = if (known) C.accent else C.dim, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    val own = note?.name?.isNotEmpty() == true
                    val title = note?.name?.ifEmpty { null } ?: h.displayName.ifEmpty { h.name }
                    // name with role tags; the tags wrap below the name on narrow screens
                    ChipRow {
                        Text(title.ifEmpty { if (known) tr(h.type.label) else h.address },
                            color = if (own) C.warm else if (title.isEmpty() && known) C.dim else C.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        if (AppState.isGateway(link, h.ip)) Tag(tr("Gateway"), C.warm)
                        if (AppState.isSelf(link, h.ip)) Tag(tr("dieses Handy"), C.accent)
                        if (link?.dns?.contains(h.address) == true) Tag("DNS", C.mid)
                    }
                    val vendor = h.vendor.ifEmpty { if (h.randomMac) tr("private MAC") else "" }
                    // "IceWhale · IceWhale ZimaCube" → "IceWhale · ZimaCube"
                    val model = if (vendor.isNotEmpty() && h.upnpModel.startsWith(vendor, true)) h.upnpModel.substring(vendor.length).trim() else h.upnpModel
                    val sub = listOf(if (title.isEmpty() && !known) "" else h.address, vendor, model, h.appleModel, h.castModel)
                        .filter { it.isNotEmpty() }.distinct().joinToString(" · ")
                    if (sub.isNotEmpty()) Text(sub, color = C.dim, fontSize = 12.sp)
                    if (note?.note?.isNotEmpty() == true) Text(note.note, color = C.warm, fontSize = 12.sp)
                    // open service ports as small tags (first few; all of them in the details)
                    if (h.openPorts.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        // one tag per service (139 and 445 are both "SMB")
                        val tags = h.openPorts.groupBy { p -> Ports.short(p, h) { tr(it) } }   // label -> its ports
                        val labels = tags.keys.toList()
                        ChipRow(spacing = 4.dp) {
                            // a tap on a tag opens the service (web page, SSH …) directly
                            for (l in labels.take(MAX_PORT_TAGS)) {
                                val act = tags.getValue(l).firstNotNullOfOrNull { Ports.action(it, h.address, h) }
                                Box(if (act != null) Modifier.clip(RoundedCornerShape(4.dp)).clickable { runAction(act) } else Modifier) { Tag(l, C.accent, 10.sp) }
                            }
                            if (labels.size > MAX_PORT_TAGS) Tag("+${labels.size - MAX_PORT_TAGS}", fontSize = 10.sp)
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                if (h.millis > 0) Text("${h.millis} ms", color = C.dim, fontFamily = Mono, fontSize = 12.sp)
                Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = C.dim, modifier = Modifier.size(20.dp))
            }
            if (open) {
                Spacer(Modifier.height(6.dp))
                KV("IP", h.address, copy = h.address)
                KV(tr("Gefunden per"), h.sources.joinToString(", ") { s ->
                    if (s == FoundBy.TCP) tr("TCP-Port {0} {1}", h.probePort, Ports.name(h.probePort)).trim() else tr(s.label)
                }, mono = false)
                if (h.type != DeviceType.UNKNOWN) KV(tr("Typ"), tr(h.type.label) + tr(" (vermutet)"), mono = false)
                if (h.millis > 0) KV(tr("Antwortzeit"), "${h.millis} ms")
                if (h.mac.isNotEmpty()) KV("MAC", h.mac + if (h.randomMac) tr(" (privat)") else "", copy = h.mac)
                if (h.vendor.isNotEmpty()) KV(tr("Hersteller"), h.vendor, mono = false)
                if (h.mdns.isNotEmpty()) KV("Bonjour", h.mdns, copy = h.mdns)
                if (h.netbios.isNotEmpty()) KV("NetBIOS", if (h.workgroup.isNotEmpty()) tr("{0} (Arbeitsgruppe {1})", h.netbios, h.workgroup) else h.netbios, copy = h.netbios)
                if (h.upnpName.isNotEmpty()) KV("UPnP", h.upnpName, mono = false)
                if (h.upnpModel.isNotEmpty()) KV(tr("Modell"), h.upnpModel, mono = false)
                if (h.server.isNotEmpty()) KV(tr("System"), h.server, mono = false)
                if (h.name.isNotEmpty()) KV("DNS", h.name, copy = h.name)
                if (h.appleModel.isNotEmpty()) KV(tr("Apple-Modell"), h.appleModel)
                if (h.snmpName.isNotEmpty()) KV(tr("SNMP-Name"), h.snmpName, mono = false)
                if (h.snmpDescr.isNotEmpty()) KV(tr("SNMP-System"), h.snmpDescr.take(160), mono = false)
                if (h.snmpLocation.isNotEmpty()) KV(tr("Standort"), h.snmpLocation, mono = false)
                if (h.openPorts.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(tr("Offene Ports"), color = C.dim, fontSize = 12.sp)
                    for (p in h.openPorts) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("$p", Modifier.width(56.dp), color = C.text, fontSize = 13.sp, fontFamily = Mono)
                        Text(tr(Ports.name(p, h)), Modifier.weight(1f), color = C.text, fontSize = 13.sp)
                        Ports.action(p, h.address, h)?.let { act -> TextButton({ runAction(act) }) { Text(tr(act.label)) } }
                    }
                }
                val svc = h.services.filter { it.type != "_device-info._tcp" }
                if (svc.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(tr("Dienste (Bonjour)"), color = C.dim, fontSize = 12.sp)
                    for (sv in svc) Row {
                        Text(tr(sv.label), Modifier.width(170.dp), color = C.text, fontSize = 13.sp)
                        Text(sv.instance + if (sv.port > 0) " :${sv.port}" else "", color = C.dim, fontSize = 12.sp, maxLines = 1)
                    }
                }
                var nName by rememberSaveable(h.ip) { mutableStateOf(note?.name ?: "") }
                var nText by rememberSaveable(h.ip.toString() + "n") { mutableStateOf(note?.note ?: "") }
                // own name and note for this device (saved in the active profile)
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(nName, { nName = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr("Eigener Name")) })
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(nText, { nText = it }, Modifier.weight(1f), singleLine = true, label = { Text(tr("Notiz")) })
                    TextButton({ onNote(nName, nText) }) { Text(tr("Merken")) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onPortScan) { Text(tr("Ports")) }
                    TextButton({ copy(deviceSummary(h, note)) }) { Text(tr("Alles kopieren")) }
                    TextButton({ onTool(Tool.CONSOLE, "ssh://${h.address}:22") }) { Text("SSH") }
                    TextButton({ onTool(Tool.PING, h.address) }) { Text(tr("Ping")) }
                    TextButton({ onTool(Tool.HTTP, h.address) }) { Text(tr("Web")) }
                    if (h.snmpName.isNotEmpty() || h.snmpDescr.isNotEmpty()) TextButton({ onTool(Tool.SNMP, h.address) }) { Text(tr("SNMP-Ports")) }
                    if (h.mac.isNotEmpty() && !h.randomMac) TextButton({ onTool(Tool.WOL, h.mac) }) { Text(tr("Wake-on-LAN")) }
                }
            }
        }
    }
}

/** All known facts about a device as plain text, for "Alles kopieren". */
private fun deviceSummary(h: Host, note: app.pocketnetscan.data.DeviceNote?): String = buildList {
    note?.name?.takeIf { it.isNotEmpty() }?.let { add(it) }
    h.displayName.takeIf { it.isNotEmpty() }?.let { add(it) }
    add("IP: ${h.address}")
    if (h.mac.isNotEmpty()) add("MAC: ${h.mac}")
    if (h.vendor.isNotEmpty()) add(tr("Hersteller") + ": " + h.vendor)
    if (h.type != DeviceType.UNKNOWN) add(tr("Typ") + ": " + tr(h.type.label))
    if (h.name.isNotEmpty()) add("DNS: ${h.name}")
    if (h.upnpModel.isNotEmpty()) add(tr("Modell") + ": " + h.upnpModel)
    if (h.openPorts.isNotEmpty()) add(tr("Offene Ports") + ": " + h.openPorts.joinToString(", ") { "$it ${tr(Ports.name(it, h))}".trim() })
    note?.note?.takeIf { it.isNotEmpty() }?.let { add(tr("Notiz") + ": " + it) }
}.distinct().joinToString("\n")

@Composable
private fun UsbCard(u: UsbItem) {
    Card {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(u.chip.ifEmpty { u.name.ifEmpty { tr("USB-Gerät") } }, Modifier.weight(1f), color = C.text, fontWeight = FontWeight.SemiBold)
                Text(u.id, color = C.dim, fontFamily = Mono, fontSize = 12.sp)
            }
            if (u.chip.isNotEmpty() && u.name.isNotEmpty()) Text(u.name, color = C.dim, fontSize = 12.sp)
            if (u.kind.isNotEmpty()) Text(tr(u.kind), color = C.dim, fontSize = 12.sp)
            if (u.chip.isEmpty() && u.kind.startsWith("Netzwerk").not()) Text(tr("Chip nicht in der Liste. Bitte die Kennung {0} melden.", u.id), color = C.dim, fontSize = 11.sp)
        }
    }
}
