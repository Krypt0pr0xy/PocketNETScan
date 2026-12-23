package app.pocketnetscan.ui

import app.pocketnetscan.update.UpdateCheck
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import app.pocketnetscan.BuildConfig
import app.pocketnetscan.I18n
import app.pocketnetscan.data.Csv
import app.pocketnetscan.data.Profile
import app.pocketnetscan.data.Report
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.tools.Share
import app.pocketnetscan.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Settings, profiles, export and about (top bar ⚙). */
@Composable
fun MoreScreen(app: AppState) {
    val ctx = LocalContext.current
    val data by app.profiles.collectAsState()
    val scope = rememberCoroutineScope()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var newName by rememberSaveable { mutableStateOf("") }
    var applyLan by rememberSaveable { mutableStateOf(true) }
    var showLicences by rememberSaveable { mutableStateOf(false) }
    var msg by rememberSaveable { mutableStateOf("") }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // ---- profiles ----
        SectionTitle(tr("Profile (Kunde / Standort)"))
        Text(tr("Ein Profil speichert feste IP, VLAN, SNMP-Community, Notizen und Gerätenotizen. Aktivieren setzt die Werte auf den LAN-Adapter (eigener Treiber)."),
            color = C.dim, fontSize = 12.sp)
        for (p in data.profiles) {
            val active = p.name == data.active
            Card(Modifier.clickable { editing = if (editing == p.name) null else p.name }, highlight = active) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, color = C.text, fontWeight = FontWeight.SemiBold)
                            Text(listOfNotNull(p.ip.ifEmpty { null }?.let { "$it/${p.prefix}" }, if (p.vlan > 0) "VLAN ${p.vlan}" else null,
                                tr("{0} Gerätenotizen", p.devices.size)).joinToString(" · "), color = C.dim, fontSize = 12.sp)
                        }
                        if (active) Tag(tr("aktiv"), C.warm) else TextButton({ app.activateProfile(p.name, applyLan) }) { Text(tr("Aktivieren")) }
                    }
                    if (editing == p.name) ProfileEditor(app, p) { editing = null }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(newName, { newName = it }, Modifier.weight(1f), singleLine = true, label = { Text(tr("Neues Profil")) })
            Button({ if (newName.isNotBlank()) { app.saveProfile(Profile(newName.trim(), snmpCommunity = app.snmpCommunity.value)); editing = newName.trim(); newName = "" } }) { Text(tr("Anlegen")) }
        }
        LabeledToggle(tr("Beim Aktivieren feste IP und VLAN auf den LAN-Adapter setzen"), applyLan, { applyLan = it }, checkbox = true)
        if (data.active.isNotEmpty()) TextButton({ app.activateProfile("", false) }) { Text(tr("Kein Profil aktiv")) }

        // ---- export ----
        SectionTitle(tr("Bericht und Export"))
        fun export(name: String, text: String) { Share.text(ctx, name, text, tr("Export")) }
        ChipRow {
            OutlinedButton({ export("wlan_${Share.stamp()}.csv", Csv.wifi(app.wifi.state.value.aps) { app.oui.vendorGuess(it).first }) }) { Text(tr("WLAN (CSV)")) }
            OutlinedButton({ export("geraete_${Share.stamp()}.csv", Csv.hosts(app.hostScan.value.hosts) { app.activeProfile()?.noteFor(it) }) }) { Text(tr("Geräte (CSV)")) }
        }
        ChipRow {
            OutlinedButton({ val s = app.portScan.value; export("ports_${Share.stamp()}.csv", Csv.ports(s.target, s.results)) }) { Text(tr("Ports (CSV)")) }
            OutlinedButton({ export("arp_${Share.stamp()}.csv", Csv.arp((app.lanTools.state.value.arp ?: emptyList()).map { Triple(it.ip, it.mac, it.vendor) })) }) { Text(tr("ARP (CSV)")) }
        }
        Button({
            scope.launch {
                val f = Reports.newFile(ctx, "netzwerkbericht")
                try { withContext(Dispatchers.IO) { Report.build(app, f, app.activeProfile()) }; Reports.show(f) }
                catch (e: Exception) { msg = e.message ?: "Fehler" }
            }
        }) { Text(tr("Bericht als PDF")) }
        Text(tr("Der Bericht enthält die Netzwerke des Handys, LAN-Adapter mit Switch-Port, den letzten Netzwerk- und Portscan und die WLAN-Liste."), color = C.dim, fontSize = 11.sp)
        SectionTitle(tr("Gespeicherte Berichte"))
        ReportList()
        if (msg.isNotEmpty()) Hint(msg, C.bad)

        // ---- language ----
        SectionTitle(tr("Sprache"))
        ChipRow {
            Chip("Deutsch", I18n.lang == "de") { I18n.set("de", ctx) }
            Chip("English", I18n.lang == "en") { I18n.set("en", ctx) }
        }

        // ---- design (same styles as the other Pocket apps) ----
        SectionTitle(tr("Design"))
        ChipRow { ThemeStyle.entries.forEach { st -> Chip(tr(st.label), Themes.style == st) { Themes.set(ctx, style = st) } } }
        ChipRow { ThemeMode.entries.forEach { m -> Chip(tr(m.label), Themes.mode == m) { Themes.set(ctx, mode = m) } } }

        // ---- about ----
        SectionTitle(tr("Über"))
        Card {
            Column {
                Text("PocketNETScan ${BuildConfig.VERSION_NAME}", color = C.text, fontWeight = FontWeight.Bold)
                Text(tr("Netzwerk-Werkzeugkasten für Systemtechniker: WLAN, Netzwerk- und Portscan, eigener USB-LAN-Treiber mit LLDP/CDP, VLAN und DHCP-Test, Konsole, Durchsatztest."),
                    color = C.dim, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                Text(tr("Internet wird nur für Werkzeuge benutzt, die es prüfen (Internet-Check: Cloudflare 1.1.1.1 und Google für Erreichbarkeit). Keine Werbung, keine Analyse, keine Daten an Dritte."),
                    color = C.dim, fontSize = 12.sp)
                UpdateCheck(auto = false)
                TextButton({ showLicences = !showLicences }) { Text(tr("Lizenzen")) }
                if (showLicences) Text(LICENCES, color = C.dim, fontSize = 11.sp, fontFamily = Mono)
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun ProfileEditor(app: AppState, p: Profile, done: () -> Unit) {
    var name by rememberSaveable(p.name) { mutableStateOf(p.name) }
    var notes by rememberSaveable(p.name + "n") { mutableStateOf(p.notes) }
    var ip by rememberSaveable(p.name + "i") { mutableStateOf(p.ip) }
    var prefix by rememberSaveable(p.name + "p") { mutableStateOf(p.prefix.toString()) }
    var gw by rememberSaveable(p.name + "g") { mutableStateOf(p.gateway) }
    var dns by rememberSaveable(p.name + "d") { mutableStateOf(p.dns) }
    var vlan by rememberSaveable(p.name + "v") { mutableStateOf(if (p.vlan > 0) p.vlan.toString() else "") }
    var snmp by rememberSaveable(p.name + "s") { mutableStateOf(p.snmpCommunity) }
    var err by rememberSaveable { mutableStateOf("") }
    Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr("Name")) })
        OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth(), label = { Text(tr("Notizen")) }, minLines = 2)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(ip, { ip = it }, Modifier.weight(1f), singleLine = true, label = { Text(tr("Feste IP (leer = DHCP)")) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            OutlinedTextField(prefix, { prefix = it.filter(Char::isDigit).take(2) }, Modifier.width(80.dp), singleLine = true, label = { Text(tr("Präfix")) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(gw, { gw = it }, Modifier.weight(1f), singleLine = true, label = { Text(tr("Gateway")) })
            OutlinedTextField(dns, { dns = it }, Modifier.weight(1f), singleLine = true, label = { Text("DNS") })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(vlan, { vlan = it.filter(Char::isDigit).take(4) }, Modifier.width(100.dp), singleLine = true, label = { Text("VLAN") })
            OutlinedTextField(snmp, { snmp = it }, Modifier.weight(1f), singleLine = true, label = { Text(tr("SNMP-Community")) })
        }
        if (p.devices.isNotEmpty()) {
            Text(tr("Gerätenotizen"), color = C.dim, fontSize = 12.sp)
            for (d in p.devices) Text("${d.key}  ${d.name}  ${d.note}", color = C.text, fontSize = 12.sp, fontFamily = Mono)
        }
        if (err.isNotEmpty()) Text(err, color = C.bad, fontSize = 12.sp)
        Row {
            Button({
                if (ip.isNotBlank() && Ipv4.parse(ip.trim()) == null) { err = tr("IP-Adresse ungültig"); return@Button }
                app.saveProfile(p.copy(name = name.trim().ifEmpty { p.name }, notes = notes, ip = ip.trim(), prefix = prefix.toIntOrNull()?.coerceIn(1, 32) ?: 24,
                    gateway = gw.trim(), dns = dns.trim(), vlan = vlan.toIntOrNull()?.coerceIn(0, 4094) ?: 0, snmpCommunity = snmp.trim().ifEmpty { "public" }), p.name)
                done()
            }) { Text(tr("Speichern")) }
            Spacer(Modifier.weight(1f))
            TextButton({ app.deleteProfile(p.name); done() }) { Text(tr("Löschen"), color = C.bad) }
        }
    }
}

private const val LICENCES = """PocketNETScan – eigener Code.

JSch (com.github.mwiede:jsch) – SSH
Copyright (c) 2002-2018 ymnk, JCraft, Inc.; 2018-2024 Matthias Wiedemann
BSD-artige Lizenz (JSch License): Weitergabe in Quell- und Binärform mit oder ohne Änderung erlaubt, sofern der Copyright-Hinweis, diese Bedingungen und der Haftungsausschluss erhalten bleiben. Die Namen der Autoren dürfen nicht ohne Erlaubnis zur Werbung benutzt werden. THE SOFTWARE IS PROVIDED "AS IS" WITHOUT ANY WARRANTY.

AndroidX, Jetpack Compose, Kotlin, kotlinx.coroutines – Apache License 2.0.

Herstellerliste der MAC-Adressen: IEEE Registration Authority, öffentliche MA-L-Liste (standards-oui.ieee.org).

Die USB-Treiber (ASIX AX88179, CDC-ECM/NCM, FTDI, CP210x, CH340, PL2303) sind eigene Implementierungen; Register und Abläufe richten sich nach den öffentlichen Linux-Treibern."""
