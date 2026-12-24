package app.pocketnetscan.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.pocketnetscan.I18n
import app.pocketnetscan.desktop.ui.NetworkScreen
import app.pocketnetscan.desktop.ui.Page
import app.pocketnetscan.desktop.ui.PortScreen
import app.pocketnetscan.desktop.ui.Tool
import app.pocketnetscan.desktop.ui.ToolsScreen
import app.pocketnetscan.desktop.ui.WifiScreen
import app.pocketnetscan.desktop.ui.browse
import app.pocketnetscan.tr
import app.pocketnetscan.ui.AppTheme
import app.pocketnetscan.ui.C
import app.pocketnetscan.ui.Card
import app.pocketnetscan.ui.Chip
import app.pocketnetscan.ui.ChipRow
import app.pocketnetscan.ui.Hint
import app.pocketnetscan.ui.KV
import app.pocketnetscan.ui.SectionTitle
import app.pocketnetscan.ui.Themes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AppInfo {
    val version: String = AppInfo::class.java.`package`?.implementationVersion
        ?: try { java.util.jar.Manifest(AppInfo::class.java.getResourceAsStream("/META-INF/MANIFEST.MF")).mainAttributes.getValue("PNS-Version") } catch (_: Exception) { null } ?: "dev"
}

enum class Tab(val label: String, val icon: ImageVector) {
    NET("Netzwerk", Icons.Filled.Lan), WIFI("WLAN", Icons.Filled.Wifi), PORTS("Ports", Icons.Filled.TrackChanges),
    TOOLS("Werkzeuge", Icons.Filled.Build), REPORTS("Berichte", Icons.Filled.Description), SETTINGS("Einstellungen", Icons.Filled.Settings),
}

fun main() {
    Store.get("lang").takeIf { it.isNotEmpty() }?.let { I18n.lang = it }
    Themes.palette = if (Store.get("theme") == "light") Themes.LIGHT else Themes.DARK
    val s = DesktopState()
    application {
        val icon = remember { DesktopState::class.java.getResourceAsStream("/icon.png")?.use { org.jetbrains.skia.Image.makeFromEncoded(it.readBytes()).toComposeImageBitmap() } }
        Window(onCloseRequest = ::exitApplication, title = "PocketNETScan", state = rememberWindowState(size = DpSize(1150.dp, 820.dp)),
            icon = icon?.let { androidx.compose.ui.graphics.painter.BitmapPainter(it) }) {
            AppTheme { App(s) }
        }
    }
}

@Composable
fun App(s: DesktopState) {
    var tab by remember { mutableStateOf(Tab.NET) }
    var tool by remember { mutableStateOf<Tool?>(null) }
    var langVer by remember { mutableStateOf(0) }
    val report by s.openReport.collectAsState()
    Row(Modifier.fillMaxSize().background(C.bg)) {
        NavigationRail(containerColor = C.card, header = {
            Text("PNS", Modifier.padding(vertical = 12.dp), color = C.accent, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        }) {
            for (t in Tab.entries) NavigationRailItem(tab == t, { if (tab == t && t == Tab.TOOLS) tool = null; tab = t }, { Icon(t.icon, null) },
                label = { Text(tr(t.label), fontSize = 11.sp) },
                colors = NavigationRailItemDefaults.colors(selectedIconColor = C.accent, selectedTextColor = C.accent, indicatorColor = C.accent.copy(alpha = 0.15f),
                    unselectedIconColor = C.dim, unselectedTextColor = C.dim))
        }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, top = 14.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Pocket", color = C.text, fontWeight = FontWeight.Bold, fontSize = 24.sp)
                Text("NETScan", color = C.accent, fontWeight = FontWeight.Bold, fontSize = 24.sp)
                Spacer(Modifier.weight(1f))
                Text(tr("über {0}", s.via), color = C.dim, fontSize = 12.sp)
            }
            Box(Modifier.fillMaxSize()) {
                androidx.compose.runtime.key(langVer) {
                    when (tab) {
                        Tab.NET -> NetworkScreen(s, { tool = it; tab = Tab.TOOLS }, { s.portTarget.value = it; tab = Tab.PORTS })
                        Tab.WIFI -> WifiScreen(s)
                        Tab.PORTS -> PortScreen(s)
                        Tab.TOOLS -> ToolsScreen(s, tool) { tool = it }
                        Tab.REPORTS -> ReportsScreen(s)
                        Tab.SETTINGS -> SettingsScreen(s) { langVer++ }
                    }
                }
            }
        }
    }
    report?.let { PdfViewer(s, it) }
}

// ---------------- reports ----------------
private fun reportTitle(f: File): String {
    val kind = when (f.name.substringBefore('_')) { "netzwerktest" -> tr("Netzwerktest"); "netzwerkbericht" -> tr("Netzwerkbericht"); else -> f.nameWithoutExtension }
    return kind + " · " + SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date(f.lastModified()))
}

@Composable
fun ReportsScreen(s: DesktopState) {
    val ver by s.reportsChanged.collectAsState()
    val files = remember(ver) { s.reports() }
    val scope = rememberCoroutineScope()
    var ask by remember { mutableStateOf<File?>(null) }
    Page {
        item { SectionTitle(tr("Berichte")) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button({ scope.launch { val f = PdfReport.newFile("netzwerkbericht"); withContext(Dispatchers.IO) { PdfReport.network(s, f) }; s.reportsChanged.value++; s.openReport.value = f } }) {
                    Text(tr("Netzwerkbericht erstellen"))
                }
                TextButton({ browse(Store.reports.absolutePath) }) { Text(tr("Ordner öffnen")) }
            }
        }
        item { Text(tr("Der Bericht enthält die Netzwerke des PCs, den letzten Netzwerk- und Portscan und die WLAN-Liste. Berichte des Netzwerktests kommen auch hierher."), color = C.dim, fontSize = 12.sp) }
        item { SectionTitle(tr("Gespeicherte Berichte")) }
        if (files.isEmpty()) item { Text(tr("Noch keine Berichte gespeichert."), color = C.dim, fontSize = 12.sp) }
        items(files, key = { it.name }) { f ->
            Card(Modifier.clickable { s.openReport.value = f }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.PictureAsPdf, null, tint = C.accent)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(reportTitle(f), color = C.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${(f.length() + 1023) / 1024} KB · ${f.name}", color = C.dim, fontSize = 11.sp)
                    }
                    IconButton({ browse(f.absolutePath) }) { Icon(Icons.Filled.OpenInNew, tr("Extern öffnen"), tint = C.dim) }
                    IconButton({ ask = f }) { Icon(Icons.Filled.Delete, tr("Löschen"), tint = C.dim) }
                }
            }
        }
    }
    ask?.let { f ->
        AlertDialog({ ask = null }, confirmButton = { TextButton({ f.delete(); s.reportsChanged.value++; ask = null }) { Text(tr("Löschen")) } },
            dismissButton = { TextButton({ ask = null }) { Text(tr("Abbrechen")) } }, title = { Text(tr("Bericht löschen?")) }, text = { Text(reportTitle(f)) },
            containerColor = C.card)
    }
}

/** Shows a PDF in the window (PDFBox renders the pages); Ctrl + mouse wheel zooms. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun PdfViewer(s: DesktopState, f: File) {
    var pages by remember(f) { mutableStateOf<List<ImageBitmap>?>(null) }
    var error by remember(f) { mutableStateOf("") }
    var zoom by remember(f) { mutableStateOf(1f) }
    LaunchedEffect(f) {
        try {
            pages = withContext(Dispatchers.IO) {
                Loader.loadPDF(f).use { doc -> val r = PDFRenderer(doc); (0 until doc.numberOfPages).map { r.renderImageWithDPI(it, 110f).toComposeImageBitmap() } }
            }
        } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
    }
    Column(Modifier.fillMaxSize().background(C.bg)) {
        Row(Modifier.fillMaxWidth().background(C.card).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ s.openReport.value = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Zurück"), tint = C.text) }
            Column(Modifier.weight(1f)) {
                Text(reportTitle(f), color = C.text, fontWeight = FontWeight.SemiBold)
                pages?.let { Text(tr("{0} Seiten", it.size), color = C.dim, fontSize = 11.sp) }
            }
            ChipRow { Chip("−", false) { zoom = (zoom / 1.2f).coerceAtLeast(0.4f) }; Chip("${(zoom * 100).toInt()} %", false) { zoom = 1f }; Chip("+", false) { zoom = (zoom * 1.2f).coerceAtMost(4f) } }
            TextButton({ browse(f.absolutePath) }) { Text(tr("Extern öffnen")) }
            TextButton({ f.delete(); s.reportsChanged.value++; s.openReport.value = null }) { Text(tr("Löschen")) }
        }
        if (error.isNotEmpty()) Hint(tr("PDF kann nicht geöffnet werden: {0}", error), C.bad)
        val ps = pages
        if (ps == null && error.isEmpty()) Text(tr("Lädt …"), Modifier.padding(20.dp), color = C.dim)
        if (ps != null) LazyColumn(Modifier.fillMaxSize().onPointerEvent(PointerEventType.Scroll) { e ->
            if (e.keyboardModifiers.isCtrlPressed) { val d = e.changes.first().scrollDelta.y; zoom = (if (d < 0) zoom * 1.1f else zoom / 1.1f).coerceIn(0.4f, 4f) }
        }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Spacer(Modifier.size(8.dp)) }
            items(ps.size) { i -> Image(ps[i], tr("Seite {0}", i + 1), Modifier.width((700 * zoom).dp).background(Color.White)) }
            item { Spacer(Modifier.size(20.dp)) }
        }
    }
}

// ---------------- settings ----------------
@Composable
fun SettingsScreen(s: DesktopState, onLang: () -> Unit) {
    Page {
        item { SectionTitle(tr("Einstellungen")) }
        item {
            Card { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("Sprache"), color = C.text, fontWeight = FontWeight.SemiBold)
                ChipRow { Chip("Deutsch", I18n.lang == "de") { I18n.lang = "de"; Store.set("lang", "de"); onLang() }; Chip("English", I18n.lang == "en") { I18n.lang = "en"; Store.set("lang", "en"); onLang() } }
                Text(tr("Design"), color = C.text, fontWeight = FontWeight.SemiBold)
                ChipRow { Chip(tr("Dunkel"), Themes.palette.dark) { Themes.palette = Themes.DARK; Store.set("theme", "dark") }; Chip(tr("Hell"), !Themes.palette.dark) { Themes.palette = Themes.LIGHT; Store.set("theme", "light") } }
            } }
        }
        item {
            Card { Column {
                Text("PocketNETScan " + AppInfo.version, color = C.text, fontWeight = FontWeight.SemiBold)
                Text(tr("Netzwerk-Werkzeugkasten für Linux – dieselben Prüfungen wie die Android-App."), color = C.dim, fontSize = 12.sp)
                KV("ICMP", if (LinuxPath.icmp.usesPingSocket) tr("Ping-Socket (ohne root)") else tr("Befehl ping"))
                KV("WLAN", if (Wifi.available()) "NetworkManager (nmcli)" else tr("nicht verfügbar (nmcli fehlt)"))
                KV(tr("Berichte"), Store.reports.absolutePath)
                KV(tr("Einstellungen"), Store.config.absolutePath)
                Text(tr("Internet wird nur für Werkzeuge benutzt, die es prüfen (Internet-Check, Speedtest, Netz-Sicherheit). Keine Werbung, keine Analyse, keine Daten an Dritte."), color = C.dim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                TextButton({ browse("https://github.com/Krypt0pr0xy/PocketNETScan") }) { Text("GitHub") }
            } }
        }
    }
}
