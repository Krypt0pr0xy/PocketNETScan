package app.pocketnetscan.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketnetscan.AppState
import app.pocketnetscan.net.AndroidPath
import app.pocketnetscan.term.SavedHost
import app.pocketnetscan.term.SecretStore
import app.pocketnetscan.tools.Share
import app.pocketnetscan.tr
import app.pocketnetscan.usb.LineSettings

private data class Preset(val label: String, val s: LineSettings)
private val presets = listOf(
    Preset("Cisco / HP / Aruba / Juniper / Fortinet", LineSettings(9600)),
    Preset("MikroTik / Ubiquiti / Linux", LineSettings(115200)),
    Preset("Huawei / H3C", LineSettings(9600)),
)

/** Console tool: serial (USB), SSH and Telnet sessions with a terminal view. */
@Composable
fun ConsoleScreen(app: AppState) {
    val st by app.console.state.collectAsState()
    if (st.connected || st.busy) Terminal(app) else ConsoleSetup(app)
}

@Composable
private fun ConsoleSetup(app: AppState) {
    val ctx = LocalContext.current
    val st by app.console.state.collectAsState()
    // "ssh://host:port" or "telnet://host:port" from the device list opens that mode with host and port filled in
    val target = remember { app.toolTarget.value }
    val scheme = target.substringBefore("://", "")
    val addr = target.substringAfter("://")
    var mode by rememberSaveable { mutableIntStateOf(when (scheme) { "ssh" -> 1; "telnet" -> 2; else -> 0 }) }
    var devices by remember { mutableStateOf(app.console.serialDevices()) }
    var dev by rememberSaveable { mutableStateOf(devices.firstOrNull()?.name ?: "") }
    var baud by rememberSaveable { mutableStateOf("9600") }
    var bits by rememberSaveable { mutableIntStateOf(8) }
    var parity by rememberSaveable { mutableStateOf('N') }
    var stop by rememberSaveable { mutableIntStateOf(1) }
    var host by rememberSaveable { mutableStateOf(if (scheme.isEmpty()) target else addr.substringBeforeLast(':')) }
    var port by rememberSaveable { mutableStateOf(if (scheme.isEmpty()) "" else addr.substringAfterLast(':', "")) }
    var user by rememberSaveable { mutableStateOf("admin") }
    var pass by rememberSaveable { mutableStateOf("") }
    var key by rememberSaveable { mutableStateOf("") }
    var save by rememberSaveable { mutableStateOf(false) }
    var saveName by rememberSaveable { mutableStateOf("") }
    var saved by remember { mutableStateOf(app.console.saved()) }
    val path = app.currentLink()?.path ?: AndroidPath(null, "System")

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChipRow {
            Chip(tr("Seriell (USB)"), mode == 0) { mode = 0; devices = app.console.serialDevices() }
            Chip("SSH", mode == 1) { mode = 1; if (port.isEmpty() || port == "23") port = "22" }
            Chip("Telnet", mode == 2) { mode = 2; if (port.isEmpty() || port == "22") port = "23" }
        }
        if (st.info.isNotEmpty()) Hint(tr(st.info), C.mid)
        when (mode) {
            0 -> {
                if (devices.isEmpty()) Hint(tr("Kein USB-Seriell-Adapter gefunden (FTDI, CP210x, CH340, PL2303, CDC-ACM). Konsolenkabel einstecken."), C.dim)
                for (d in devices) Card(highlight = d.name == dev) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text(d.driver, color = C.text, fontWeight = FontWeight.SemiBold); Text(d.id, color = C.dim, fontSize = 12.sp) }
                        TextButton({ dev = d.name }) { Text(if (d.name == dev) tr("gewählt") else tr("wählen")) }
                    }
                }
                TextButton({ devices = app.console.serialDevices(); if (dev.isEmpty()) dev = devices.firstOrNull()?.name ?: "" }) { Text(tr("Neu suchen")) }
                for (p in presets) Chip(p.label, baud == p.s.baud.toString() && bits == 8 && parity == 'N' && stop == 1) { baud = p.s.baud.toString(); bits = 8; parity = 'N'; stop = 1 }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (b in listOf("9600", "19200", "38400", "57600", "115200")) Chip(b, baud == b) { baud = b }
                }
                ChipRow {
                    OutlinedTextField(baud, { baud = it.filter(Char::isDigit).take(7) }, Modifier.width(120.dp), singleLine = true, label = { Text("Baud") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Chip("8", bits == 8) { bits = 8 }; Chip("7", bits == 7) { bits = 7 }
                    Chip("N", parity == 'N') { parity = 'N' }; Chip("E", parity == 'E') { parity = 'E' }; Chip("O", parity == 'O') { parity = 'O' }
                    Chip("1", stop == 1) { stop = 1 }; Chip("2", stop == 2) { stop = 2 }
                }
                Button({ app.console.openSerial(dev, LineSettings(baud.toIntOrNull() ?: 9600, bits, parity, stop)) }, enabled = dev.isNotEmpty()) { Text(tr("Verbinden")) }
            }
            else -> {
                OutlinedTextField(host, { host = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr("Host (IP oder Name)")) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) }, Modifier.width(100.dp), singleLine = true, label = { Text(tr("Port")) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    if (mode == 1) OutlinedTextField(user, { user = it }, Modifier.weight(1f), singleLine = true, label = { Text(tr("Benutzer")) })
                }
                if (mode == 1) {
                    OutlinedTextField(pass, { pass = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr("Passwort")) },
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth().height(90.dp), label = { Text(tr("Privater Schlüssel (optional, PEM/OpenSSH)")) })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LabeledToggle(tr("Speichern als"), save, { save = it }, checkbox = true)
                        Spacer(Modifier.width(6.dp))
                        OutlinedTextField(saveName, { saveName = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text(host) })
                    }
                }
                Text(tr("über {0}", path.label), color = C.dim, fontSize = 12.sp)
                Button({
                    val p = port.toIntOrNull() ?: if (mode == 1) 22 else 23
                    if (mode == 1) {
                        if (save) { app.console.save(SavedHost(saveName.ifBlank { host }, "ssh", host.trim(), p, user.trim()), pass); saved = app.console.saved() }
                        app.console.openSsh(path, host.trim(), p, user.trim(), pass, key.ifBlank { null })
                    } else app.console.openTelnet(path, host.trim(), p)
                }, enabled = host.isNotBlank()) { Text(tr("Verbinden")) }
                if (mode == 1 && saved.isNotEmpty()) {
                    SectionTitle(tr("Gespeichert"))
                    for (h in saved) Card {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(h.name, color = C.text, fontWeight = FontWeight.SemiBold)
                                Text("${h.user}@${h.host}:${h.port}", color = C.dim, fontSize = 12.sp, fontFamily = Mono)
                            }
                            TextButton({ app.console.openSsh(path, h.host, h.port, h.user, SecretStore.decrypt(h.secret), null) }) { Text(tr("Verbinden")) }
                            TextButton({ app.console.remove(h.name); saved = app.console.saved() }) { Text(tr("Löschen"), color = C.bad) }
                        }
                    }
                }
            }
        }
        val last = app.console.lastLog()
        if (last != null && last.exists()) TextButton({
            val copy = java.io.File(Share.dir(ctx), last.name).also { last.copyTo(it, true) }
            Share.file(ctx, copy, "text/plain", tr("Konsolen-Mitschnitt"))
        }) { Text(tr("Letzten Mitschnitt teilen")) }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun Terminal(app: AppState) {
    val ctx = LocalContext.current
    val st by app.console.state.collectAsState()
    val lines = remember(st.version) { app.console.buffer.snapshot() }
    val list = rememberLazyListState()
    var input by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(lines.size, st.version) { if (lines.isNotEmpty()) list.scrollToItem(lines.size - 1) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(st.title, Modifier.weight(1f), color = if (st.connected) C.good else C.dim, fontSize = 13.sp, maxLines = 1)
            TextButton({
                val f = app.console.setLogging(!st.logging)
                if (st.logging && f != null) { val copy = java.io.File(Share.dir(ctx), f.name).also { f.copyTo(it, true) }; Share.file(ctx, copy, "text/plain", tr("Konsolen-Mitschnitt")) }
            }) { Text(if (st.logging) tr("Log teilen") else tr("Log"), fontSize = 13.sp) }
            TextButton({ app.console.buffer.clear() }) { Text(tr("Leeren"), fontSize = 13.sp) }
            TextButton({ app.console.close() }) { Text(tr("Trennen"), color = C.bad, fontSize = 13.sp) }
        }
        if (st.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF05070A)).padding(horizontal = 6.dp), state = list) {
            itemsIndexed(lines) { _, l -> Text(l.ifEmpty { " " }, color = Color(0xFFD8E2EC), fontFamily = Mono, fontSize = 12.sp, softWrap = true) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            fun key(label: String, bytes: ByteArray) = @Composable { OutlinedButton({ app.console.sendBytes(bytes) }) { Text(label, fontSize = 12.sp) } }
            key("⏎", byteArrayOf(13))()
            key("Tab", byteArrayOf(9))()
            key("?", "?".toByteArray())()
            key(tr("Leer"), " ".toByteArray())()
            key("^C", byteArrayOf(3))()
            key("^Z", byteArrayOf(26))()
            key("Esc", byteArrayOf(27))()
            key("↑", byteArrayOf(27, '['.code.toByte(), 'A'.code.toByte()))()
            key("↓", byteArrayOf(27, '['.code.toByte(), 'B'.code.toByte()))()
            OutlinedButton({ app.console.sendBreak() }) { Text("Break", fontSize = 12.sp) }
        }
        Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(input, { input = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text(tr("Befehl")) },
                textStyle = androidx.compose.ui.text.TextStyle(fontFamily = Mono, fontSize = 13.sp, color = C.text),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Send, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onSend = { app.console.send(input + "\r"); input = "" }))
            Spacer(Modifier.width(6.dp))
            Button({ app.console.send(input + "\r"); input = "" }) { Text(tr("Senden")) }
        }
    }
}
