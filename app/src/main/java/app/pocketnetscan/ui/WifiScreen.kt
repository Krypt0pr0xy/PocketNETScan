package app.pocketnetscan.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.pocketnetscan.AppState
import app.pocketnetscan.net.Band
import app.pocketnetscan.net.WifiAp
import app.pocketnetscan.net.WifiMath
import app.pocketnetscan.tr
import kotlinx.coroutines.delay

private enum class Sort(val label: String) { SIGNAL("Signal"), NAME("Name"), CHANNEL("Kanal") }

@Composable
fun WifiScreen(app: AppState) {
    val ctx = LocalContext.current
    val st by app.wifi.state.collectAsState()
    val perms = remember {
        buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }.toTypedArray()
    }
    fun granted() = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    var hasPerm by remember { mutableStateOf(granted()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasPerm = granted()
        if (hasPerm) { app.wifi.start(); app.wifi.scan() }
    }
    LaunchedEffect(hasPerm) { if (hasPerm) { app.wifi.start(); if (st.aps.isEmpty()) app.wifi.scan() } }

    var band by rememberSaveable { mutableStateOf<Band?>(null) }
    var sort by rememberSaveable { mutableStateOf(Sort.SIGNAL) }
    var graph by rememberSaveable { mutableStateOf(false) }
    var expanded by remember { mutableStateOf<String?>(null) }
    // seconds since the last results, ticking
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }

    val shown = st.aps.filter { band == null || it.band == band }.let { l ->
        when (sort) {
            Sort.SIGNAL -> l.sortedByDescending { it.rssi }
            Sort.NAME -> l.sortedWith(compareBy({ it.ssid.isEmpty() }, { it.ssid.lowercase() }, { -it.rssi }))
            Sort.CHANNEL -> l.sortedWith(compareBy({ it.frequency }, { -it.rssi }))
        }
    }

    val walk by app.wifi.walk.collectAsState()
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (walk.bssid.isNotEmpty()) item { WalkCard(app, walk) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!hasPerm) {
                    Hint(tr("Android zeigt WLAN-Netze nur mit Standort-Berechtigung. Die App speichert und sendet keinen Standort."))
                    Button({ launcher.launch(perms) }) { Text(tr("Berechtigung erteilen")) }
                } else {
                    if (!st.locationOn) {
                        Hint(tr("Der Standort ist ausgeschaltet. Ohne Standort liefert Android keine WLAN-Liste."))
                        OutlinedButton({ ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }) { Text(tr("Standort einschalten")) }
                    }
                    if (!st.wifiOn) Hint(tr("WLAN ist ausgeschaltet."))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button({ app.wifi.scan() }, enabled = !st.scanning) { Text(if (st.scanning) tr("Scanne …") else tr("Scannen")) }
                        Spacer(Modifier.width(12.dp))
                        Text(tr("Auto"), color = C.dim, fontSize = 13.sp)
                        Spacer(Modifier.width(6.dp))
                        Switch(st.auto, { app.wifi.setAuto(it) }, colors = SwitchDefaults.colors(checkedTrackColor = C.accent))
                        Spacer(Modifier.weight(1f))
                        Column(horizontalAlignment = Alignment.End) {
                            Text(tr("{0} Netze", shown.size), color = C.text, fontSize = 13.sp)
                            if (st.lastScan > 0) Text(tr("vor {0} s", ((now - st.lastScan) / 1000).coerceAtLeast(0)), color = C.dim, fontSize = 12.sp)
                        }
                    }
                    if (st.throttled) Hint(tr("Android hat den Scan abgelehnt (höchstens 4 Scans in 2 Minuten). Angezeigt werden die letzten Ergebnisse. Abschalten: Entwickleroptionen → „WLAN-Scan-Drosselung“."), C.mid)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip(tr("Alle"), band == null) { band = null }
                    for (b in listOf(Band.GHZ_2_4, Band.GHZ_5, Band.GHZ_6)) Chip(b.label, band == b) { band = b }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Chip(tr("Liste"), !graph) { graph = false }
                    Chip(tr("Kanäle"), graph) { graph = true }
                    Spacer(Modifier.weight(1f))
                    if (!graph) TextButton({ sort = Sort.entries[(sort.ordinal + 1) % Sort.entries.size] }) {
                        Text(tr("Sortierung: {0}", tr(sort.label)), fontSize = 13.sp)
                    }
                }
            }
        }
        if (graph) {
            val bands = if (band != null) listOf(band!!) else listOf(Band.GHZ_2_4, Band.GHZ_5, Band.GHZ_6)
            for (b in bands) {
                val inBand = st.aps.filter { it.band == b }
                if (inBand.isEmpty()) continue
                item(key = "g$b") {
                    Card {
                        Column {
                            Text(b.label, color = C.text, fontWeight = FontWeight.SemiBold)
                            ChannelGraph(b, inBand)
                            val mine = st.aps.filter { it.connected }.map { it.ssid }.toSet()
                            val best = WifiMath.recommend(st.aps, b, st.aps.filter { it.ssid in mine && it.ssid.isNotEmpty() }.map { it.bssid }.toSet()).take(3)
                            if (best.isNotEmpty()) Text(tr("Empfohlene Kanäle (am wenigsten belegt): {0}", best.joinToString(", ") { it.first.toString() }),
                                color = C.good, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
        } else {
            items(shown, key = { it.bssid }) { ap ->
                ApRow(ap, app.oui.vendorGuess(ap.bssid), expanded == ap.bssid, app.wifi.historyOf(ap.bssid), { app.wifi.startWalk(ap) }) {
                    expanded = if (expanded == ap.bssid) null else ap.bssid }
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected, onClick, { Text(label, fontSize = 13.sp) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = C.accent.copy(alpha = 0.2f), selectedLabelColor = C.accent))
}

@Composable
private fun ApRow(ap: WifiAp, vendor: Pair<String, Boolean>, open: Boolean, history: List<Pair<Long, Int>>, onWalk: () -> Unit, onClick: () -> Unit) {
    Card(Modifier.clickable(onClick = onClick), highlight = ap.connected) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SignalBars(WifiMath.bars(ap.rssi), C.signal(ap.rssi))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(ap.ssid.ifEmpty { tr("‹verstecktes Netz›") }, color = if (ap.ssid.isEmpty()) C.dim else C.text,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(tr("Kanal {0} · {1} · {2} MHz", ap.channel, ap.band.label, ap.widthMhz) +
                        if (vendor.first.isNotEmpty()) " · ${vendor.first}" else "", color = C.dim, fontSize = 12.sp, maxLines = 1)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${ap.rssi} dBm", color = C.signal(ap.rssi), fontFamily = Mono, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (ap.connected) Tag(tr("verbunden"), C.accent)
                        Tag(tr(ap.security), if (ap.security == "Offen" || ap.security == "WEP") C.bad else C.dim)
                    }
                }
            }
            if (open) {
                Spacer(Modifier.height(8.dp))
                KV("BSSID", ap.bssid)
                if (vendor.first.isNotEmpty()) KV(tr("Hersteller"), vendor.first + if (vendor.second) tr(" (vermutet, abgeleitete BSSID)") else "", mono = false)
                KV(tr("Frequenz"), tr("{0} MHz (Mitte {1} MHz)", ap.frequency, ap.centerFreq))
                KV(tr("Kanalbreite"), "${ap.widthMhz} MHz")
                KV(tr("Standard"), WifiMath.standardLabel(ap.standard), mono = false)
                KV(tr("Signal"), tr("{0} dBm · {1} %", ap.rssi, ap.quality))
                KV(tr("Sicherheit"), tr(ap.security), mono = false)
                if (ap.wps) KV("WPS", tr("aktiv"), mono = false)
                KV(tr("Rohdaten"), ap.capabilities)
                if (history.size > 1) { Text(tr("Signalverlauf"), color = C.dim, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)); RssiChart(history.map { it.second }) }
                TextButton(onWalk) { Text(tr("Signal verfolgen (beim Herumgehen)")) }
            }
        }
    }
}

/** Channel occupancy: every AP as an arc over its channel width, height = signal level. */
@Composable
private fun ChannelGraph(band: Band, aps: List<WifiAp>) {
    // visible range per band in MHz, and channel labels
    val (lo, hi, labels) = when (band) {
        Band.GHZ_2_4 -> Triple(2400, 2495, (1..13).map { it to 2407 + it * 5 })
        Band.GHZ_5 -> Triple(5150, 5895, listOf(36, 52, 64, 100, 116, 132, 149, 165, 177).map { it to 5000 + it * 5 })
        else -> Triple(5945, 7125, listOf(1, 33, 65, 97, 129, 161, 193, 225).map { it to 5950 + it * 5 })
    }
    val minDb = -95f
    val maxDb = -25f
    Canvas(Modifier.fillMaxWidth().height(200.dp).padding(top = 8.dp)) {
        val left = 34f
        val bottom = size.height - 28f
        val w = size.width - left
        fun x(f: Int) = left + (f - lo) / (hi - lo).toFloat() * w
        fun y(db: Float) = bottom - ((db - minDb) / (maxDb - minDb)).coerceIn(0f, 1f) * bottom
        val paint = android.graphics.Paint().apply { color = C.dim.toArgbInt(); textSize = 26f; isAntiAlias = true }
        // dB grid
        for (db in listOf(-90, -80, -70, -60, -50, -40, -30)) {
            val yy = y(db.toFloat())
            drawLine(C.line, Offset(left, yy), Offset(size.width, yy), 1f)
            drawContext.canvas.nativeCanvas.drawText("$db", 0f, yy + 8f, paint)
        }
        for ((ch, f) in labels) {
            val xx = x(f)
            drawContext.canvas.nativeCanvas.drawText("$ch", xx - 10f, size.height - 4f, paint)
        }
        val namePaint = android.graphics.Paint().apply { textSize = 24f; isAntiAlias = true }
        aps.sortedBy { it.rssi }.forEach { ap ->
            val (f0, f1) = WifiMath.span(ap)
            val col = C.signal(ap.rssi)
            val top = y(ap.rssi.toFloat())
            val p = Path().apply {
                moveTo(x(f0), bottom)
                cubicTo(x(f0) + (x(f1) - x(f0)) * 0.15f, top, x(f1) - (x(f1) - x(f0)) * 0.15f, top, x(f1), bottom)
            }
            drawPath(p, col.copy(alpha = 0.12f))
            drawPath(p, col, style = Stroke(if (ap.connected) 4f else 2f))
            namePaint.color = col.toArgbInt()
            val label = ap.ssid.ifEmpty { "?" }.take(14)
            drawContext.canvas.nativeCanvas.drawText(label, (x(f0) + x(f1)) / 2 - namePaint.measureText(label) / 2, top - 6f, namePaint)
        }
    }
}

private fun androidx.compose.ui.graphics.Color.toArgbInt(): Int = android.graphics.Color.argb(
    (alpha * 255).toInt(), (red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt())

/** dBm over time, -100 at the bottom, -30 at the top. */
@Composable
fun RssiChart(values: List<Int>) {
    Canvas(Modifier.fillMaxWidth().height(70.dp).padding(vertical = 4.dp)) {
        if (values.size < 2) return@Canvas
        val w = size.width / (values.size - 1)
        fun y(v: Int) = size.height - ((v + 100).coerceIn(0, 70) / 70f) * size.height
        for (db in listOf(-90, -70, -50)) drawLine(C.line, Offset(0f, y(db)), Offset(size.width, y(db)), 1f)
        val p = Path().apply { values.forEachIndexed { i, v -> if (i == 0) moveTo(0f, y(v)) else lineTo(i * w, y(v)) } }
        drawPath(p, C.accent, style = Stroke(3f))
    }
}

@Composable
private fun WalkCard(app: AppState, w: app.pocketnetscan.net.WifiScanner.Walk) {
    Card(highlight = true) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Signal verfolgen"), color = C.dim, fontSize = 12.sp)
                    Text(w.ssid.ifEmpty { w.bssid }, color = C.text, fontWeight = FontWeight.SemiBold)
                }
                Text(w.rssi?.let { "$it dBm" } ?: "–", color = w.rssi?.let { C.signal(it) } ?: C.dim, fontSize = 30.sp, fontWeight = FontWeight.Bold, fontFamily = Mono)
            }
            RssiChart(app.wifi.historyOf(w.bssid).map { it.second })
            Text(if (w.connected) tr("Verbundenes Netz: Messung zweimal pro Sekunde.") else tr("Fremdes Netz: Werte kommen aus WLAN-Scans (Android erlaubt nur wenige pro Minute)."),
                color = C.dim, fontSize = 11.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Ton"), color = C.dim, fontSize = 13.sp)
                Switch(w.sound, { app.wifi.setWalkSound(it) }, colors = SwitchDefaults.colors(checkedTrackColor = C.accent))
                Spacer(Modifier.weight(1f))
                TextButton({ app.wifi.stopWalk() }) { Text(tr("Beenden")) }
            }
        }
    }
}
