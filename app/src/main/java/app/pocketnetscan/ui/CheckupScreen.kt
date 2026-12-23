package app.pocketnetscan.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketnetscan.AppState
import app.pocketnetscan.data.Report
import app.pocketnetscan.net.SpeedTest
import app.pocketnetscan.tools.Checkup
import app.pocketnetscan.tools.Share
import app.pocketnetscan.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// ---------------- speed test ----------------
internal fun LazyListScope.speedTool(app: AppState) {
    item {
        val st by app.tools.speed.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Misst Download, Upload und Ping ins Internet beim nächsten Server von Cloudflare (speed.cloudflare.com), über das gewählte Netz. Verbraucht je nach Leitung einige 100 MB."), color = C.dim, fontSize = 12.sp)
            StartStop(st.running, { app.tools.startSpeed() }, { app.tools.stopSpeed() }, tr("Speedtest starten"))
        }
    }
    item {
        val st by app.tools.speed.collectAsState()
        val p = st.progress
        val r = st.result
        if (!st.running && r == null && st.error.isEmpty()) return@item
        Card {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (st.running && p != null) {
                    val label = when (p.phase) {
                        SpeedTest.Phase.INFO -> tr("Verbinde …"); SpeedTest.Phase.PING -> tr("Ping"); SpeedTest.Phase.DOWNLOAD -> tr("Download")
                        SpeedTest.Phase.UPLOAD -> tr("Upload"); SpeedTest.Phase.DONE -> tr("Fertig")
                    }
                    Gauge(p.mbps, label, if (p.phase == SpeedTest.Phase.UPLOAD) C.warm else C.accent)
                    LinearProgressIndicator({ p.fraction }, Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
                    if (p.pingMs > 0) Text(tr("Ping {0} ms", "%.0f".format(p.pingMs)), color = C.dim, fontSize = 12.sp)
                } else if (st.running) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
                }
                if (!st.running && r != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        Big(tr("Download"), Checkup.mbps(r.downMbps), "Mbit/s", C.accent)
                        Big(tr("Upload"), Checkup.mbps(r.upMbps), "Mbit/s", C.warm)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        Big(tr("Ping"), "%.0f".format(r.pingMs), "ms", C.text)
                        Big(tr("Jitter"), "%.1f".format(r.jitterMs), "ms", C.text)
                    }
                    Text(listOfNotNull(r.colo.takeIf { it.isNotEmpty() }?.let { "Cloudflare $it" }, r.ip.takeIf { it.isNotEmpty() },
                        tr("über {0}", st.via), "%.0f MB ↓ · %.0f MB ↑".format(r.downMb, r.upMb)).joinToString(" · "),
                        color = C.dim, fontSize = 11.sp)
                }
                if (st.error.isNotEmpty()) Hint(tr("Speedtest fehlgeschlagen: {0}", st.error), C.bad)
            }
        }
    }
}

@Composable
private fun Big(label: String, value: String, unit: String, color: androidx.compose.ui.graphics.Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = C.dim, fontSize = 12.sp)
        Text(value, color = color, fontSize = 30.sp, fontWeight = FontWeight.Bold, fontFamily = Mono)
        Text(unit, color = C.dim, fontSize = 11.sp)
    }
}

/** Half-circle speedometer, logarithmic up to 1000 Mbit/s. */
@Composable
private fun Gauge(mbps: Double, label: String, color: androidx.compose.ui.graphics.Color) {
    val line = C.line
    Box(Modifier.width(220.dp).height(130.dp), contentAlignment = Alignment.BottomCenter) {
        Canvas(Modifier.size(220.dp, 130.dp)) {
            val stroke = 16.dp.toPx()
            val d = size.width - stroke
            val tl = Offset(stroke / 2, stroke / 2)
            drawArc(line, 180f, 180f, false, tl, Size(d, d), style = Stroke(stroke, cap = StrokeCap.Round))
            val f = (kotlin.math.log10(1 + mbps) / 3.0).coerceIn(0.0, 1.0).toFloat()
            drawArc(color, 180f, 180f * f, false, tl, Size(d, d), style = Stroke(stroke, cap = StrokeCap.Round))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(Checkup.mbps(mbps), color = C.text, fontSize = 32.sp, fontWeight = FontWeight.Bold, fontFamily = Mono)
            Text("Mbit/s · $label", color = C.dim, fontSize = 12.sp)
        }
    }
}

// ---------------- full network test ----------------
internal fun LazyListScope.checkupTool(app: AppState) {
    item {
        val chosen by app.checkup.chosen.collectAsState()
        val run by app.checkup.run.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(tr("Prüft das gewählte Netz in einem Durchgang mit den ausgewählten Tests und erstellt am Ende einen Bericht (PDF oder Text)."), color = C.dim, fontSize = 12.sp)
            if (!run.running) for (s in Checkup.Step.entries)
                LabeledToggle(tr(s.label) + " – " + tr(s.desc), s in chosen, { app.checkup.choose(s, it) }, Modifier.fillMaxWidth(), checkbox = true, color = C.text)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (run.running) Button({ app.checkup.stop() }, colors = ButtonDefaults.buttonColors(containerColor = C.bad)) { Text(tr("Stopp")) }
                else Button({ app.checkup.start() }, enabled = chosen.isNotEmpty()) { Text(tr("Netzwerk testen")) }
            }
            if (run.running) {
                val done = run.lines.count { it.state !in setOf(Checkup.State.WAIT, Checkup.State.RUN) }
                LinearProgressIndicator({ done / run.lines.size.coerceAtLeast(1).toFloat() }, Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)
            }
        }
    }
    item {
        val run by app.checkup.run.collectAsState()
        if (run.lines.isEmpty()) return@item
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!run.running && run.finished > 0) {
                val (txt, col) = when (run.worst) {
                    Checkup.State.FAIL -> tr("Probleme gefunden") to C.bad
                    Checkup.State.WARN -> tr("Auffälligkeiten gefunden") to C.mid
                    else -> tr("Alles in Ordnung") to C.good
                }
                Card {
                    Column {
                        Text(txt, color = col, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(run.network, color = C.dim, fontSize = 12.sp)
                        ReportButtons(app)
                    }
                }
            }
            for (l in run.lines) CheckLine(l)
        }
    }
    item {
        val run by app.checkup.run.collectAsState()
        if (run.running) return@item
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SectionTitle(tr("Gespeicherte Berichte"))
            ReportList(10)
        }
    }
}

@Composable
private fun CheckLine(l: Checkup.Line) {
    var open by remember(l.step) { mutableStateOf(false) }
    Card(if (l.details.isNotEmpty()) Modifier.clickable { open = !open } else Modifier) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val col = when (l.state) {
                    Checkup.State.OK -> C.good; Checkup.State.WARN -> C.mid; Checkup.State.FAIL -> C.bad
                    Checkup.State.RUN -> C.accent; else -> C.dim
                }
                Text(Checkup.stateSym(l.state), Modifier.width(26.dp), color = col, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Column(Modifier.weight(1f)) {
                    Text(tr(l.step.label), color = C.text, fontWeight = FontWeight.SemiBold)
                    Text(when (l.state) { Checkup.State.RUN -> tr("läuft …"); Checkup.State.WAIT -> tr("wartet"); else -> l.summary },
                        color = C.dim, fontSize = 12.sp)
                }
                if (l.details.isNotEmpty()) Text(if (open) "▲" else "▼", color = C.dim, fontSize = 12.sp)
            }
            if (open) Column(Modifier.padding(start = 26.dp, top = 4.dp)) {
                for (d in l.details) Text(d, color = C.dim, fontSize = 11.sp, fontFamily = Mono)
            }
        }
    }
}

@Composable
private fun ReportButtons(app: AppState) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var msg by remember { mutableStateOf("") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
        Button({
            scope.launch {
                val f = Reports.newFile(ctx, "netzwerktest")
                try { withContext(Dispatchers.IO) { Report.checkup(app.checkup.run.value, f) }; Reports.show(f) }
                catch (e: Exception) { msg = e.message ?: "?" }
            }
        }) { Text(tr("PDF-Bericht anzeigen")) }
        OutlinedButton({ Share.text(ctx, "netzwerktest_${Share.stamp()}.txt", app.checkup.text(), tr("Netzwerktest")) }) { Text(tr("Als Text")) }
    }
    if (msg.isNotEmpty()) Hint(msg, C.bad)
}
