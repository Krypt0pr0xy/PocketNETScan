package app.pocketnetscan.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketnetscan.AppState
import app.pocketnetscan.Tab
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.Mac
import app.pocketnetscan.stack.Dhcp
import app.pocketnetscan.stack.IpConfig
import app.pocketnetscan.stack.LanAdapter
import app.pocketnetscan.stack.Neighbor
import app.pocketnetscan.tools.Share
import app.pocketnetscan.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** LAN tab: USB adapters with the own driver (Phase 4). */
@Composable
fun LanScreen(app: AppState) {
    val ctx = LocalContext.current
    val cands by app.lan.candidates.collectAsState()
    val adapters by app.lan.adapters.collectAsState()
    val err by app.lan.error.collectAsState()
    LaunchedEffect(Unit) { app.lan.refresh() }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionTitle(tr("USB-Netzwerkadapter"))
                Text(tr("Mit dem eigenen Treiber gehen feste IP, VLAN, LLDP/CDP, ARP-Scan, DHCP-Test und Mitschnitt. Android gibt den Adapter dafür ab; WLAN bleibt aktiv."),
                    color = C.dim, fontSize = 12.sp)
                if (err.isNotEmpty()) Hint(tr(err), C.bad)
                if (cands.isEmpty()) Hint(tr("Kein USB-Gerät eingesteckt. USB-C-Netzwerkadapter anschließen (OTG muss am Handy erlaubt sein)."), C.dim)
                for (c in cands.filter { !it.active }) {
                    Card {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(c.title, color = C.text, fontWeight = FontWeight.SemiBold)
                                Text(c.id + if (c.driver != null) " · " + tr("Treiber: {0}", c.driver) else " · " + tr("kein Netzwerk-Treiber"), color = C.dim, fontSize = 12.sp)
                            }
                            if (c.driver != null) Button({ app.lan.take(c.deviceName) }) { Text(tr("Übernehmen")) }
                        }
                    }
                }
            }
        }
        items(adapters, key = { it.id }) { a -> AdapterCard(app, a) }
        if (adapters.isNotEmpty()) item { LanToolsPanel(app, adapters) }
        item {
            Row {
                TextButton({ Share.text(ctx, "pocketnetscan_usb_${Share.stamp()}.txt", app.lan.logText(), tr("USB-Protokoll")) }) { Text(tr("Protokoll teilen")) }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun AdapterCard(app: AppState, a: LanAdapter) {
    val st by a.state.collectAsState()
    var static by rememberSaveable(a.id) { mutableStateOf(false) }
    var ip by rememberSaveable(a.id + "ip") { mutableStateOf("") }
    var prefix by rememberSaveable(a.id + "pf") { mutableStateOf("24") }
    var gw by rememberSaveable(a.id + "gw") { mutableStateOf("") }
    var dns by rememberSaveable(a.id + "dns") { mutableStateOf("") }
    var vlan by rememberSaveable(a.id + "vl") { mutableStateOf("") }
    var formErr by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    Card(highlight = st.link?.up == true) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(a.title, color = C.text, fontWeight = FontWeight.Bold)
                    Text(a.driverInfo, color = C.dim, fontSize = 12.sp)
                }
                val l = st.link
                Tag(when { l == null -> tr("Link ?"); l.up -> if (l.mbps > 0) "${l.mbps} Mbit/s" + if (!l.fullDuplex) tr(" halb") else "" else tr("Link"); else -> tr("kein Kabel") },
                    if (l?.up == true) C.good else C.bad)
            }
            KV("MAC", a.stack.mac.joinToString(":") { "%02x".format(it) })
            KV(tr("IPv4"), if (st.config.ip != 0L) "${Ipv4.format(st.config.ip)}/${st.config.prefix}" else "–")
            if (st.config.gateway != 0L) KV(tr("Gateway"), Ipv4.format(st.config.gateway))
            if (st.config.dns.isNotEmpty()) KV("DNS", st.config.dns.joinToString(", ") { Ipv4.format(it) })
            if (st.vlan > 0) KV("VLAN", "${st.vlan}")
            st.v6?.let { v ->
                for (x in v.addresses) KV("IPv6", x)
                KV("IPv6 Link", v.linkLocal)
                if (v.router.isNotEmpty()) KV(tr("IPv6-Router"), v.router + if (v.routerMac.isNotEmpty()) " (${v.routerMac})" else "")
                if (v.dns.isNotEmpty()) KV(tr("DNS (IPv6)"), v.dns.joinToString(", "))
                if (v.raSeen == 0L) Text(tr("IPv6: kein Router meldet sich (keine Router-Ankündigung). Das Netz hat wohl nur IPv4."), color = C.dim, fontSize = 11.sp)
                else {
                    if (v.mtu > 0) KV(tr("IPv6-MTU"), "${v.mtu}")
                    val d = v.dhcp6
                    when {
                        d.startsWith("addr:") -> KV("DHCPv6", tr("Adresse {0}", d.substringAfter(':')))
                        d == "dns" -> KV("DHCPv6", tr("DNS-Server erhalten"))
                        d == "nodns" -> KV("DHCPv6", tr("Antwort ohne DNS-Server"))
                        d == "noserver" -> Text(tr("Router meldet DHCPv6, aber kein DHCPv6-Server antwortet."), color = C.mid, fontSize = 11.sp)
                        d.startsWith("noaddr:") -> Text(tr("DHCPv6-Server gibt keine Adresse: {0}", d.substringAfter(':').ifBlank { "-" }), color = C.mid, fontSize = 11.sp)
                        d.startsWith("err:") -> Text(tr("DHCPv6-Fehler: {0}", d.substringAfter(':')), color = C.mid, fontSize = 11.sp)
                        v.managed || v.other -> Text(tr("DHCPv6 läuft …"), color = C.dim, fontSize = 11.sp)
                    }
                    if (v.addresses.isEmpty()) Text(tr("Router-Ankündigung ohne automatisches Präfix: keine öffentliche IPv6-Adresse."), color = C.mid, fontSize = 11.sp)
                }
                if (v.conflict.isNotEmpty()) Text(tr("IPv6-Adresskonflikt: {0}", v.conflict), color = C.bad, fontSize = 12.sp)
            }
            KV(tr("Rahmen"), tr("{0} empfangen · {1} gesendet", st.framesIn, st.framesOut))
            if (st.status.isNotEmpty()) Text(tr(st.status), color = C.dim, fontSize = 12.sp)
            if (st.conflict.isNotEmpty()) Hint(tr("Adresskonflikt: {0}", st.conflict), C.bad)
            if (st.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Chip(tr("DHCP"), !static) { static = false; a.startDhcp() }
                Chip(tr("Feste IP"), static) { static = true }
                Spacer(Modifier.weight(1f))
                OutlinedTextField(vlan, { vlan = it.filter(Char::isDigit).take(4) }, Modifier.width(96.dp), singleLine = true, label = { Text("VLAN") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                TextButton({ a.setVlan(vlan.toIntOrNull() ?: 0) }) { Text(tr("Setzen")) }
            }
            if (static) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(ip, { ip = it }, Modifier.weight(1f), singleLine = true, label = { Text(tr("IP-Adresse")) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    OutlinedTextField(prefix, { prefix = it.filter(Char::isDigit).take(2) }, Modifier.width(80.dp), singleLine = true, label = { Text(tr("Präfix")) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(gw, { gw = it }, Modifier.weight(1f), singleLine = true, label = { Text(tr("Gateway")) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    OutlinedTextField(dns, { dns = it }, Modifier.weight(1f), singleLine = true, label = { Text("DNS") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                }
                if (formErr.isNotEmpty()) Text(formErr, color = C.bad, fontSize = 12.sp)
                Button({
                    val i = Ipv4.parse(ip.trim()); val p = prefix.toIntOrNull()
                    if (i == null || p == null || p !in 1..32) { formErr = tr("IP-Adresse oder Präfix ungültig"); return@Button }
                    formErr = ""
                    val cfg = IpConfig(i, p, Ipv4.parse(gw.trim()) ?: 0, dns.split(',', ' ').mapNotNull { Ipv4.parse(it.trim()) })
                    scope.launch(Dispatchers.IO) { a.setStatic(cfg) }
                }) { Text(tr("Übernehmen")) }
            }
            if (st.neighbors.isEmpty()) Text(tr("Switch-Port: warte auf LLDP/CDP (Switches senden alle 30–60 s) …"), color = C.dim, fontSize = 12.sp)
            for (n in st.neighbors) NeighborCard(n)
            Row {
                TextButton({ app.selectedNet.value = app.links.value.firstOrNull { it.ownPath === a.path }?.id; app.tabRequest.value = Tab.NET.ordinal }) { Text(tr("Im Netzwerk-Tab scannen")) }
                Spacer(Modifier.weight(1f))
                TextButton({ app.lan.stop(a.id) }) { Text(tr("Freigeben"), color = C.bad) }
            }
        }
    }
}

@Composable
private fun NeighborCard(n: Neighbor) {
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Tag(n.protocol, C.accent)
            Spacer(Modifier.width(8.dp))
            Text(n.sysName.ifEmpty { n.chassis }, color = C.text, fontWeight = FontWeight.SemiBold)
        }
        Text(tr("Port {0}", n.portId) + if (n.portDescr.isNotEmpty()) " · ${n.portDescr}" else "", color = C.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        if (n.vlan > 0) KV(tr("VLAN (nativ)"), "${n.vlan}")
        if (n.voiceVlan > 0) KV(tr("Voice-VLAN"), "${n.voiceVlan}")
        if (n.vlanNames.isNotEmpty()) KV(tr("VLAN-Namen"), n.vlanNames.joinToString(", "), mono = false)
        if (n.mgmtIp.isNotEmpty()) KV(tr("Management-IP"), n.mgmtIp)
        if (n.poe.isNotEmpty()) KV("PoE", tr(n.poe), mono = false)
        if (n.duplex.isNotEmpty()) KV(tr("Port-Modus"), tr(n.duplex), mono = false)
        if (n.capabilities.isNotEmpty()) KV(tr("Fähigkeiten"), n.capabilities, mono = false)
        if (n.platform.isNotEmpty()) KV(tr("Plattform"), n.platform, mono = false)
        if (n.vtpDomain.isNotEmpty()) KV("VTP", n.vtpDomain)
        if (n.chassis.isNotEmpty() && n.chassis != n.sysName) KV(tr("Chassis"), n.chassis)
        if (n.sysDescr.isNotEmpty()) Text(n.sysDescr, color = C.dim, fontSize = 11.sp, maxLines = 3)
    }
}

@Composable
private fun LanToolsPanel(app: AppState, adapters: List<LanAdapter>) {
    val ctx = LocalContext.current
    val st by app.lanTools.state.collectAsState()
    var idx by rememberSaveable { mutableIntStateOf(0) }
    val a = adapters.getOrNull(idx) ?: adapters.first()
    val ast by a.state.collectAsState()
    var probeIp by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("all") }
    var host by rememberSaveable { mutableStateOf("") }
    var promisc by rememberSaveable { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(tr("LAN-Werkzeuge"))
        if (adapters.size > 1) ChipRow {
            adapters.forEachIndexed { i, ad -> Chip(ad.title.substringBefore(" ("), i == idx) { idx = i } }
        }
        if (st.busy.isNotEmpty()) { Text(tr(st.busy), color = C.dim, fontSize = 12.sp); LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line) }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton({ app.lanTools.dhcpTest(a) }) { Text(tr("DHCP-Test")) }
            OutlinedButton({ app.lanTools.arpScan(a) }, enabled = ast.config.ip != 0L) { Text(tr("ARP-Scan")) }
            OutlinedButton({ app.lanTools.duplicates(a) }, enabled = ast.config.ip != 0L) { Text(tr("Doppelte IPs")) }
        }
        st.offers?.let { offers ->
            Card {
                Column {
                    Text(when (offers.size) {
                        0 -> tr("Kein DHCP-Server antwortet.")
                        1 -> tr("1 DHCP-Server antwortet.")
                        else -> tr("{0} DHCP-Server antworten – möglicherweise ein fremder (Rogue-)Server!", offers.size)
                    }, color = if (offers.size == 1) C.good else C.bad, fontWeight = FontWeight.SemiBold)
                    for (o in offers) {
                        Spacer(Modifier.height(6.dp))
                        KV(tr("Server"), Dhcp.ipStr(o.serverId ?: 0))
                        KV(tr("Angebot"), "${Dhcp.ipStr(o.yiaddr)}/${o.prefix}")
                        for ((code, v) in o.options) if (code != 53 && code != 54) KV(tr(Dhcp.optionNames[code] ?: "Option {0}", code), Dhcp.describe(code, v))
                        if (o.file.isNotEmpty()) KV(tr("Bootdatei"), o.file)
                        if (o.siaddr != 0L) KV(tr("Next-Server"), Dhcp.ipStr(o.siaddr))
                    }
                }
            }
        }
        st.duplicates?.let { d ->
            Hint(if (d.isEmpty()) tr("Keine doppelten IP-Adressen gefunden.") else d.entries.joinToString("\n") { (ip, macs) -> tr("{0} wird von {1} benutzt", Ipv4.format(ip), macs.joinToString(", ")) },
                if (d.isEmpty()) C.good else C.bad)
        }
        st.arp?.let { rows ->
            Card {
                Column {
                    Text(tr("{0} Geräte per ARP", rows.size), color = C.text, fontWeight = FontWeight.SemiBold)
                    rows.forEachIndexed { i, r ->
                        if (i > 0) androidx.compose.material3.HorizontalDivider(color = C.line, thickness = 0.5.dp)
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(Ipv4.format(r.ip), color = C.text, fontFamily = Mono, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                                Text(r.vendor.ifEmpty { if (Mac.isRandom(r.mac)) tr("Zufällige MAC (privat)") else tr("Hersteller unbekannt") },
                                    color = C.dim, fontSize = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                            Text(r.mac, color = C.dim, fontFamily = Mono, fontSize = 12.sp, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(probeIp, { probeIp = it }, Modifier.weight(1f), singleLine = true, label = { Text(tr("Ist diese IP frei?")) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            OutlinedButton({ app.lanTools.probe(a, probeIp) }) { Text(tr("Prüfen")) }
        }
        if (st.probe.isNotEmpty()) Text(tr(st.probe), color = C.accent, fontSize = 13.sp)

        SectionTitle(tr("Mitschnitt (pcap)"))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((k, l) in listOf("all" to "Alles", "arp" to "ARP", "dhcp" to "DHCP", "lldp" to "LLDP/CDP", "host" to "Eine IP")) Chip(tr(l), filter == k) { filter = k }
        }
        if (filter == "host") OutlinedTextField(host, { host = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr("IP-Adresse")) })
        LabeledToggle(tr("Alle Rahmen (Promiscuous)"), promisc, { promisc = it })
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (ast.capturing) Button({ app.lanTools.stopCapture(a) }, colors = ButtonDefaults.buttonColors(containerColor = C.bad)) { Text(tr("Stopp ({0})", ast.captureFrames)) }
            else Button({ app.lanTools.startCapture(ctx, a, filter, host, promisc) }) { Text(tr("Mitschnitt starten")) }
            Spacer(Modifier.width(8.dp))
            val f = st.captureFile
            if (!ast.capturing && f != null && f.exists()) TextButton({
                val copy = java.io.File(Share.dir(ctx), f.name).also { f.copyTo(it, overwrite = true) }
                Share.file(ctx, copy, "application/vnd.tcpdump.pcap", tr("Mitschnitt"))
            }) { Text(tr("Teilen ({0} KB)", f.length() / 1024)) }
        }
        Text(tr("Hinweis: Am Switch-Port sieht man ohne Port-Spiegelung nur Broadcasts, Multicasts und den eigenen Verkehr."), color = C.dim, fontSize = 11.sp)
    }
}
