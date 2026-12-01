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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketnetscan.ui.AppTheme
import app.pocketnetscan.ui.C
import app.pocketnetscan.ui.HeatmapScreen
import app.pocketnetscan.ui.LanScreen
import app.pocketnetscan.ui.MoreScreen
import app.pocketnetscan.ui.Tag
import app.pocketnetscan.ui.NetworkScreen
import app.pocketnetscan.ui.PortScreen
import app.pocketnetscan.ui.ToolsScreen
import app.pocketnetscan.ui.WifiScreen

enum class Tab(val label: String, val icon: ImageVector) {
    WIFI("WLAN", Icons.Filled.Wifi),
    MAP("Karte", Icons.Filled.Map),
    NET("Netzwerk", Icons.Filled.Lan),
    LAN("LAN", Icons.Filled.SettingsEthernet),
    PORTS("Ports", Icons.Filled.Hub),
    TOOLS("Werkzeuge", Icons.Filled.Build),
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        I18n.init(this)
        val app = AppState.get(this)
        app.networks.start()
        setContent {
            val lang by I18n.language.collectAsState()
            AppTheme { androidx.compose.runtime.key(lang) { Main(app) } }
        }
    }

    override fun onResume() {
        super.onResume()
        AppState.get(this).networks.refresh()
        AppState.get(this).refreshUsb()
    }
}

@Composable
fun Main(app: AppState) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var more by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { app.wifi.start() }
    val req by app.tabRequest.collectAsState()
    LaunchedEffect(req) { req?.let { tab = it; more = false; app.tabRequest.value = null } }
    // landscape: tabs as a rail on the left, more room for map, console and lists
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
    val select: (Int) -> Unit = { i -> if (tab == i && Tab.entries[i] == Tab.TOOLS) app.openTool.value = null; tab = i; more = false }

    Row(Modifier.fillMaxSize().safeDrawingPadding()) {
        if (landscape) {
            NavigationRail(containerColor = C.card) {
                Tab.entries.forEachIndexed { i, t ->
                    NavigationRailItem(selected = tab == i && !more, onClick = { select(i) }, icon = { Icon(t.icon, null) },
                        label = { Text(tr(t.label), fontSize = 11.sp, maxLines = 1) },
                        colors = NavigationRailItemDefaults.colors(selectedIconColor = C.accent, selectedTextColor = C.accent,
                            indicatorColor = C.accent.copy(alpha = 0.15f), unselectedIconColor = C.dim, unselectedTextColor = C.dim))
                }
            }
        }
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
            if (!landscape) NavigationBar(containerColor = C.card, tonalElevation = 0.dp) {
                Tab.entries.forEachIndexed { i, t ->
                    NavigationBarItem(
                        selected = tab == i && !more, onClick = { select(i) },
                        icon = { Icon(t.icon, null) }, label = { Text(tr(t.label), fontSize = 10.sp, maxLines = 1) }, alwaysShowLabel = true,
                        colors = NavigationBarItemDefaults.colors(selectedIconColor = C.accent, selectedTextColor = C.accent,
                            indicatorColor = C.accent.copy(alpha = 0.15f), unselectedIconColor = C.dim, unselectedTextColor = C.dim),
                    )
                }
            }
        }
    }
}
