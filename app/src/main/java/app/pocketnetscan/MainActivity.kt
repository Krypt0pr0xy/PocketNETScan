package app.pocketnetscan

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Cable
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketnetscan.ui.PdfViewerHost
import app.pocketnetscan.ui.AppTheme
import app.pocketnetscan.ui.C
import app.pocketnetscan.ui.HeatmapScreen
import app.pocketnetscan.ui.LanScreen
import app.pocketnetscan.ui.MoreScreen
import app.pocketnetscan.ui.NavEntry
import app.pocketnetscan.ui.BottomNav
import app.pocketnetscan.ui.SideNav
import app.pocketnetscan.ui.Tag
import app.pocketnetscan.ui.NetworkScreen
import app.pocketnetscan.ui.PortScreen
import app.pocketnetscan.ui.ToolsScreen
import app.pocketnetscan.ui.WifiScreen
import app.pocketnetscan.ui.Themes
import app.pocketnetscan.update.UpdateCheck
import androidx.compose.foundation.background

/** Main tabs; the label is the German UI text (translated with [tr]). */
enum class Tab(val label: String, val icon: ImageVector) {
    WIFI("WLAN", Icons.Filled.Wifi),
    MAP("Karte", Icons.Filled.Map),
    NET("Netzwerk", Icons.Filled.Lan),
    LAN("LAN", Icons.Filled.Cable),       // USB-LAN adapter
    PORTS("Ports", Icons.Filled.Radar),   // port scanner
    TOOLS("Werkzeuge", Icons.Filled.Build),
}

/** Single activity: sets up language and app state and hosts the Compose UI. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        enableEdgeToEdge()
        Themes.load(this)
        I18n.init(this)
        val app = AppState.get(this)
        app.networks.start()
        setContent {
            val lang by I18n.language.collectAsState()
            Themes.systemDark = androidx.compose.foundation.isSystemInDarkTheme()
            val dark = Themes.isDark
            LaunchedEffect(dark) {
                val st = if (dark) androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    else androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = st, navigationBarStyle = st)
            }
            AppTheme {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().then(Modifier.background(C.bg))) {
                    androidx.compose.runtime.key(lang) { Main(app) }
                    UpdateCheck(auto = true)
                    CrashDialog()
                    PdfViewerHost()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        AppState.get(this).networks.refresh()
        AppState.get(this).refreshUsb()
    }
}

/** Main screen: header, the selected tab and the navigation (bottom bar in portrait, rail in landscape). */
@Composable
fun Main(app: AppState) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var more by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { app.wifi.start() }
    val req by app.tabRequest.collectAsState()
    LaunchedEffect(req) { req?.let { tab = it; more = false; app.tabRequest.value = null } }
    // landscape: tabs as a rail on the left, more room for map, console and lists
    val landscape = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
    // tapping the active tools tab again goes back to the tool list
    val select: (Int) -> Unit = { i -> if (tab == i && Tab.entries[i] == Tab.TOOLS) app.openTool.value = null; tab = i; more = false }
    val nav = Tab.entries.map { NavEntry(tr(it.label), it.icon) }
    val active = if (more) -1 else tab

    Row(Modifier.fillMaxSize().safeDrawingPadding()) {
        if (landscape) SideNav(nav, active, select)
        Column(Modifier.weight(1f).fillMaxSize()) {
            Row(Modifier.padding(start = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Pocket", color = C.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("NETScan", color = C.accent, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                val prof by app.profiles.collectAsState()
                if (prof.active.isNotEmpty()) { Spacer(Modifier.width(8.dp)); Tag(prof.active, C.warm) }
                Spacer(Modifier.weight(1f))
                IconButton({ more = !more }) { Icon(if (more) Icons.Filled.Close else Icons.Filled.Settings, tr("Mehr"), tint = C.dim) }
            }
            Box(Modifier.weight(1f)) {
                if (more) {
                    androidx.activity.compose.BackHandler { more = false }
                    MoreScreen(app)
                } else when (Tab.entries[tab]) {
                    Tab.WIFI -> WifiScreen(app)
                    Tab.MAP -> HeatmapScreen(app)
                    Tab.NET -> NetworkScreen(app, onPortScan = { ip -> app.portTarget.value = ip; tab = Tab.PORTS.ordinal })
                    Tab.LAN -> LanScreen(app)
                    Tab.PORTS -> PortScreen(app)
                    Tab.TOOLS -> ToolsScreen(app)
                }
            }
            if (!landscape) BottomNav(nav, active, select)
        }
    }
}
