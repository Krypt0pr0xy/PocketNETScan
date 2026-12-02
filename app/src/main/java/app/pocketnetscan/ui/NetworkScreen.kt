package app.pocketnetscan.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.DeviceUnknown
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.LaptopMac
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import app.pocketnetscan.net.DeviceType
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { SectionTitle(tr("Netzwerke des Handys")) }
        if (links.isEmpty()) item { Hint(tr("Keine Netzwerkverbindung. WLAN verbinden oder USB-LAN-Adapter einstecken.")) }
        items(links, key = { "l" + it.id }) { l ->
            LinkCard(l, selectedNow = l.id == link?.id) {
                if (l.scannable) { app.selectedNet.value = l.id; autoRange = true }
            }
        }
        if (usb.isNotEmpty()) {
            item { SectionTitle(tr("USB-Geräte")) }
            items(usb, key = { "u" + it.id }) { u -> UsbCard(u) }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle(tr("Geräte im Netz suchen"))
                OutlinedTextField(range, { range = it; autoRange = false }, Modifier.fillMaxWidth(),
                    label = { Text(tr("Bereich")) }, singleLine = true,
                    placeholder = { Text("192.168.1.0/24, 10.0.0.1-50") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (scan.running) {
                        Button({ app.stopHostScan() }, colors = ButtonDefaults.buttonColors(containerColor = C.bad)) { Text(tr("Stopp")) }
                    } else {
                        Button({ app.startHostScan(range) }, enabled = link != null || range.isNotBlank()) { Text(tr("Scan starten")) }
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(when {
                        scan.running && scan.done < scan.total -> tr("{0} / {1} geprüft · {2} gefunden", scan.done, scan.total, scan.hosts.size)
                        scan.running -> tr("{0} · {1} gefunden", scan.phase, scan.hosts.size)
                        scan.finishedAt > 0 -> tr("{0} Geräte gefunden", scan.hosts.size)
                        else -> tr("über {0}", link?.let { "${it.kind.label} (${it.iface})" } ?: "–")
                    }, color = C.dim, fontSize = 13.sp)
                }
                if (scan.running && scan.done < scan.total) LinearProgressIndicator(
                    progress = { scan.done / scan.total.toFloat() }, Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
                else if (scan.running) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
                if (scan.error.isNotEmpty()) Hint(scan.error, C.bad)
                if (scan.arpReadable == false) Text(tr("MAC-Adressen: Dieses Android lässt Apps die ARP-Tabelle nicht lesen. MACs kommen hier nur von Windows-PCs und NAS (NetBIOS). Vollständiger ARP-Scan: USB-Adapter im Tab LAN übernehmen."),
                    color = C.dim, fontSize = 11.sp)
                Text(tr("Nur Netze scannen, für die du berechtigt bist."), color = C.dim, fontSize = 11.sp)
            }
        }
        items(scan.hosts, key = { "h" + it.ip }) { h ->
            HostRow(h, link, open == h.ip, onClick = { open = if (open == h.ip) null else h.ip }, onPortScan = { onPortScan(h.address) },
                onTool = { t, target -> app.openToolWith(t, target) }, note = prof.let { app.activeProfile()?.noteFor(h) },
                onNote = { n, t -> app.saveNote(h, n, t) })
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun LinkCard(l: NetLink, selectedNow: Boolean, onSelect: () -> Unit) {
    Card(Modifier.clickable(onClick = onSelect), highlight = selectedNow) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (l.scannable) RadioButton(selectedNow, null, colors = RadioButtonDefaults.colors(selectedColor = C.accent))
                Column(Modifier.weight(1f)) {
                    Text(tr(l.kind.label) + if (l.ssid.isNotEmpty()) " · ${l.ssid}" else "", color = C.text, fontWeight = FontWeight.SemiBold)
                    Text(l.iface, color = C.dim, fontSize = 12.sp, fontFamily = Mono)
                }
                if (l.kind == NetLink.Kind.WIFI && l.rssi != 0) {
                    Column(horizontalAlignment = Alignment.End) {
                        Text("${l.rssi} dBm", color = C.signal(l.rssi), fontFamily = Mono, fontSize = 13.sp)
                        Text(tr("{0} Mbit/s · Kanal {1}", l.linkMbps, WifiMath.channel(l.frequency)), color = C.dim, fontSize = 12.sp)
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            KV(tr("IPv4"), l.ipv4?.let { "${Ipv4.format(it)}/${l.prefix}" } ?: "–")
            l.subnet?.let { KV(tr("Netz"), tr("{0} ({1} Adressen)", it, it.hostCount)) }
            KV(tr("Gateway"), AppState.fmt(l.gateway))
            KV("DNS", l.dns.joinToString(", ").ifEmpty { "–" })
            if (l.dhcpServer != null) KV(tr("DHCP-Server"), AppState.fmt(l.dhcpServer))
            if (l.domain.isNotEmpty()) KV(tr("Domäne"), l.domain)
            if (l.mtu > 0) KV("MTU", "${l.mtu}")
            for (v6 in l.ipv6) KV(when { app.pocketnetscan.net.V6.isGlobal(v6) -> "IPv6"; app.pocketnetscan.net.V6.isUla(v6) -> tr("IPv6 lokal"); else -> "IPv6 Link" }, v6)
            l.gateway6?.let { KV(tr("IPv6-Router"), (it.hostAddress ?: "").substringBefore('%')) }
            if (l.kind == NetLink.Kind.ETHERNET) {
                Spacer(Modifier.height(4.dp))
                Text(tr("Hinweis: Android erlaubt am USB-LAN-Adapter nur DHCP. Für feste IP, VLAN und LLDP den Adapter im Tab LAN übernehmen."),
                    color = C.dim, fontSize = 11.sp)
            }
        }
    }
}

private fun typeIcon(t: DeviceType): ImageVector = when (t) {
    DeviceType.ROUTER -> Icons.Filled.Router
    DeviceType.NETWORK -> Icons.Filled.SettingsEthernet
    DeviceType.PRINTER -> Icons.Filled.Print
    DeviceType.NAS -> Icons.Filled.Storage
    DeviceType.CAMERA -> Icons.Filled.Videocam
    DeviceType.MEDIA -> Icons.Filled.Tv
    DeviceType.WINDOWS -> Icons.Filled.DesktopWindows
    DeviceType.APPLE_COMPUTER -> Icons.Filled.LaptopMac
    DeviceType.PHONE -> Icons.Filled.PhoneAndroid
    DeviceType.IOT -> Icons.Filled.Lightbulb
    DeviceType.SERVER -> Icons.Filled.Dns
    DeviceType.VIRTUAL -> Icons.Filled.Cloud
    DeviceType.UNKNOWN -> Icons.Filled.DeviceUnknown
}

@Composable
private fun HostRow(h: Host, link: NetLink?, open: Boolean, onClick: () -> Unit, onPortScan: () -> Unit, onTool: (Tool, String) -> Unit,
                    note: app.pocketnetscan.data.DeviceNote?, onNote: (String, String) -> Unit) {
    Card(Modifier.clickable(onClick = onClick)) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(typeIcon(h.type), tr(h.type.label), tint = if (h.type == DeviceType.UNKNOWN) C.line else C.accent, modifier = Modifier.size(26.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    // address with role tags; the tags wrap below the address on narrow screens
                    ChipRow {
                        Text(h.address, color = C.text, fontFamily = Mono, fontWeight = FontWeight.SemiBold)
                        if (AppState.isGateway(link, h.ip)) Tag(tr("Gateway"), C.warm)
                        if (AppState.isSelf(link, h.ip)) Tag(tr("dieses Handy"), C.accent)
                        if (link?.dns?.contains(h.address) == true) Tag("DNS", C.mid)
                    }
                    val shown = note?.name?.ifEmpty { null } ?: h.displayName
                    if (shown.isNotEmpty()) Text(shown, color = if (note?.name?.isNotEmpty() == true) C.warm else C.text, fontSize = 13.sp, maxLines = 1)
                    if (note?.note?.isNotEmpty() == true) Text(note.note, color = C.warm, fontSize = 12.sp, maxLines = 2)
                    val sub = listOf(h.vendor.ifEmpty { if (h.randomMac) tr("private (zufällige) MAC") else "" }, h.upnpModel, h.appleModel)
                        .filter { it.isNotEmpty() }.distinct().joinToString(" · ")
                    if (sub.isNotEmpty()) Text(sub, color = C.dim, fontSize = 12.sp, maxLines = 1)
                    if (h.mac.isNotEmpty()) Text(h.mac, color = C.dim, fontSize = 12.sp, fontFamily = Mono)
                }
                Spacer(Modifier.width(8.dp))
                Text(if (h.millis > 0) "${h.millis} ms" else "", color = C.dim, fontFamily = Mono, fontSize = 12.sp)
            }
            if (open) {
                Spacer(Modifier.height(6.dp))
                KV(tr("Gefunden per"), h.sources.joinToString(", ") { s ->
                    if (s == FoundBy.TCP) tr("TCP-Port {0} {1}", h.probePort, Ports.name(h.probePort)).trim() else tr(s.label)
                }, mono = false)
                if (h.type != DeviceType.UNKNOWN) KV(tr("Typ"), tr(h.type.label) + tr(" (vermutet)"), mono = false)
                if (h.millis > 0) KV(tr("Antwortzeit"), "${h.millis} ms")
                if (h.mac.isNotEmpty()) KV("MAC", h.mac + if (h.randomMac) tr(" (privat)") else "")
                if (h.vendor.isNotEmpty()) KV(tr("Hersteller"), h.vendor, mono = false)
                if (h.mdns.isNotEmpty()) KV("Bonjour", h.mdns)
                if (h.netbios.isNotEmpty()) KV("NetBIOS", if (h.workgroup.isNotEmpty()) tr("{0} (Arbeitsgruppe {1})", h.netbios, h.workgroup) else h.netbios)
                if (h.upnpName.isNotEmpty()) KV("UPnP", h.upnpName, mono = false)
                if (h.upnpModel.isNotEmpty()) KV(tr("Modell"), h.upnpModel, mono = false)
                if (h.server.isNotEmpty()) KV(tr("System"), h.server, mono = false)
                if (h.name.isNotEmpty()) KV("DNS", h.name)
                if (h.appleModel.isNotEmpty()) KV(tr("Apple-Modell"), h.appleModel)
                if (h.snmpName.isNotEmpty()) KV(tr("SNMP-Name"), h.snmpName, mono = false)
                if (h.snmpDescr.isNotEmpty()) KV(tr("SNMP-System"), h.snmpDescr.take(160), mono = false)
                if (h.snmpLocation.isNotEmpty()) KV(tr("Standort"), h.snmpLocation, mono = false)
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
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(nName, { nName = it }, Modifier.weight(1f), singleLine = true, label = { Text(tr("Eigener Name")) })
                    OutlinedTextField(nText, { nText = it }, Modifier.weight(1.4f), singleLine = true, label = { Text(tr("Notiz")) })
                    TextButton({ onNote(nName, nText) }) { Text(tr("Merken")) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onPortScan) { Text(tr("Ports")) }
                    TextButton({ onTool(Tool.CONSOLE, h.address) }) { Text("SSH") }
                    TextButton({ onTool(Tool.PING, h.address) }) { Text(tr("Ping")) }
                    TextButton({ onTool(Tool.HTTP, h.address) }) { Text(tr("Web")) }
                    if (h.snmpName.isNotEmpty() || h.snmpDescr.isNotEmpty()) TextButton({ onTool(Tool.SNMP, h.address) }) { Text(tr("SNMP-Ports")) }
                    if (h.mac.isNotEmpty() && !h.randomMac) TextButton({ onTool(Tool.WOL, h.mac) }) { Text(tr("Wake-on-LAN")) }
                }
            }
        }
    }
}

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
