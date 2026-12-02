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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketnetscan.AppState
import app.pocketnetscan.net.PortResult
import app.pocketnetscan.net.Ports
import app.pocketnetscan.tr

/** Ports tab: TCP port scanner with presets and service banners. */
@Composable
fun PortScreen(app: AppState) {
    val scan by app.portScan.collectAsState()
    val handed by app.portTarget.collectAsState()
    val links by app.links.collectAsState()
    val selected by app.selectedNet.collectAsState()
    val link = links.firstOrNull { it.id == selected && it.scannable } ?: links.firstOrNull { it.scannable }
    var target by rememberSaveable { mutableStateOf("") }
    var spec by rememberSaveable { mutableStateOf(Ports.Preset.COMMON.spec) }
    var preset by rememberSaveable { mutableStateOf<Ports.Preset?>(Ports.Preset.COMMON) }
    LaunchedEffect(handed) { if (handed.isNotEmpty()) { target = handed; app.portTarget.value = "" } }
    // suggest the gateway once, as long as nothing else was entered
    LaunchedEffect(link?.gateway) { if (target.isEmpty() && handed.isEmpty() && link?.gateway != null) target = AppState.fmt(link.gateway) }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle(tr("Portscanner"))
                OutlinedTextField(target, { target = it }, Modifier.fillMaxWidth(), label = { Text(tr("Ziel (IP oder Name)")) },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (p in Ports.Preset.entries) Chip(tr(p.label), preset == p) { preset = p; spec = p.spec }
                }
                OutlinedTextField(spec, { spec = it; preset = Ports.Preset.entries.firstOrNull { p -> p.spec == it } }, Modifier.fillMaxWidth(),
                    label = { Text(tr("Ports")) }, maxLines = 3, placeholder = { Text("22,80,443,8000-8100") })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (scan.running) {
                        Button({ app.stopPortScan() }, colors = ButtonDefaults.buttonColors(containerColor = C.bad)) { Text(tr("Stopp")) }
                    } else {
                        Button({ app.startPortScan(target, spec) }) { Text(tr("Scan starten")) }
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(tr("über {0}", link?.let { "${it.kind.label} (${it.iface})" } ?: "–"), color = C.dim, fontSize = 13.sp)
                }
                if (scan.running && scan.total > 0) LinearProgressIndicator(
                    progress = { scan.done / scan.total.toFloat() }, Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
                if (scan.error.isNotEmpty()) Hint(scan.error, C.bad)
                if (scan.total > 0 && scan.error.isEmpty()) {
                    Card {
                        Column {
                            Text(scan.target + if (scan.resolved.isNotEmpty() && scan.resolved != scan.target) "  (${scan.resolved})" else "",
                                color = C.text, fontFamily = Mono, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(4.dp))
                            ChipRow {
                                Tag(tr("{0} offen", scan.results.size), C.good)
                                Tag(tr("{0} geschlossen", scan.closed), C.dim)
                                Tag(tr("{0} gefiltert", scan.filtered), C.mid)
                                Tag(tr("{0} / {1}", scan.done, scan.total), C.dim)
                            }
                            if (!scan.running && scan.filtered == scan.total) {
                                Spacer(Modifier.height(6.dp))
                                Text(tr("Keine Antwort auf allen Ports: Gerät aus, falsche Adresse oder eine Firewall verwirft alles."), color = C.dim, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
        items(scan.results, key = { it.port }) { PortRow(it) }
        item { Text(tr("Nur Geräte scannen, für die du berechtigt bist."), color = C.dim, fontSize = 11.sp, modifier = Modifier.padding(vertical = 8.dp)) }
    }
}

@Composable
private fun PortRow(r: PortResult) {
    Card {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${r.port}", Modifier.width(64.dp), color = C.good, fontFamily = Mono, fontWeight = FontWeight.Bold)
                Text(tr(r.service).ifEmpty { tr("unbekannt") }, Modifier.weight(1f), color = if (r.service.isEmpty()) C.dim else C.text)
                Text("${r.millis} ms", color = C.dim, fontFamily = Mono, fontSize = 12.sp)
            }
            if (r.banner.isNotEmpty()) Text(r.banner, color = C.dim, fontFamily = Mono, fontSize = 12.sp, maxLines = 2)
        }
    }
}
