package app.pocketnetscan.screens

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import app.pocketnetscan.AppState
import app.pocketnetscan.I18n
import app.pocketnetscan.Main
import app.pocketnetscan.Tab
import app.pocketnetscan.data.FloorPlan
import app.pocketnetscan.data.Material
import app.pocketnetscan.data.Measurement
import app.pocketnetscan.data.Wall
import app.pocketnetscan.net.DeviceType
import app.pocketnetscan.net.FoundBy
import app.pocketnetscan.net.Host
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.MdnsService
import app.pocketnetscan.net.NetLink
import app.pocketnetscan.net.PortResult
import app.pocketnetscan.net.PortState
import app.pocketnetscan.net.WifiAp
import app.pocketnetscan.ui.AppTheme
import app.pocketnetscan.ui.HeatmapController
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Screenshots of the main tabs with sample data for the README (docs/screens).
 * Run: ./gradlew :app:testDebugUnitTest --tests '*GalleryTest*' -Proborazzi.test.record=true
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h851dp-xxhdpi", application = android.app.Application::class)
class GalleryTest {
    @get:Rule val compose = createComposeRule()

    private fun setFlow(owner: Any, name: String, value: (Any?) -> Any?) {
        var c: Class<*>? = owner.javaClass
        while (c != null) {
            c.declaredFields.firstOrNull { it.name == name }?.let { f ->
                f.isAccessible = true
                @Suppress("UNCHECKED_CAST") val flow = f.get(owner) as MutableStateFlow<Any?>
                flow.value = value(flow.value)
                return
            }
            c = c.superclass
        }
        error("no field $name")
    }

    private val now = System.currentTimeMillis()

    private fun app(): AppState {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        org.robolectric.Shadows.shadowOf(ctx as android.app.Application).grantPermissions(
            android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION, "android.permission.NEARBY_WIFI_DEVICES")
        I18n.init(ctx); I18n.set("de", null)
        return AppState.get(ctx)
    }

    private fun shot(name: String, tab: Tab, prepare: (AppState) -> Unit) {
        val a = app()
        compose.setContent { AppTheme { Main(a) } }
        compose.waitForIdle()
        prepare(a)
        a.tabRequest.value = tab.ordinal
        compose.waitForIdle()
        prepare(a)   // again: starting the tab may have reset some state
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("../docs/screens/$name.png")
    }

    private val wlan = NetLink(null, NetLink.Kind.WIFI, "wlan0", Ipv4.parse("192.168.1.42"), 24, listOf("2001:db8:1:0:a1b2:c3ff:fed4:e5f6"),
        Ipv4.parse("192.168.1.1"), listOf("192.168.1.1"), "fritz.box", Ipv4.parse("192.168.1.1"), "Buero-5G", 866, -54, 5500, 1500)

    @Test fun wifi() = shot("01_wlan", Tab.WIFI) { a ->
        val aps = listOf(
            WifiAp("Buero-5G", "3c:a6:2f:11:22:33", -54, 5500, 5530, 80, "[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]", 6, connected = true),
            WifiAp("Buero", "3c:a6:2f:11:22:32", -48, 2437, 2437, 20, "[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]", 6),
            WifiAp("Lager-AP", "00:1d:aa:44:55:66", -67, 5180, 5210, 80, "[RSN-SAE-CCMP][ESS]", 6),
            WifiAp("Gast", "00:1d:aa:44:55:67", -69, 2412, 2412, 20, "[ESS]", 5),
            WifiAp("Drucker-DIRECT", "f4:81:39:aa:bb:cc", -73, 2462, 2462, 20, "[WPA2-PSK-CCMP][ESS][WPS]", 4),
            WifiAp("Nachbar", "b0:f2:08:12:34:56", -82, 2437, 2447, 40, "[WPA2-PSK-CCMP][ESS]", 5),
            WifiAp("", "b0:f2:08:12:34:57", -86, 5260, 5290, 80, "[RSN-PSK-CCMP][ESS]", 6),
        )
        setFlow(a.wifi, "_state") { a.wifi.state.value.copy(aps = aps, lastScan = now, scanning = false) }
    }

    @Test fun network() = shot("02_netzwerk", Tab.NET) { a ->
        setFlow(a.networks, "_links") { listOf(wlan) }
        fun h(ip: String, ms: Long, by: FoundBy, type: DeviceType, mac: String, vendor: String, name: String = "", mdns: String = "",
              netbios: String = "", upnp: String = "", services: List<MdnsService> = emptyList()) =
            Host(Ipv4.parse(ip)!!, ms, by, mac = mac, vendor = vendor, name = name, mdns = mdns, netbios = netbios, upnpName = upnp, services = services, type = type)
        val hosts = listOf(
            h("192.168.1.1", 2, FoundBy.PING, DeviceType.ROUTER, "3c:a6:2f:11:22:30", "AVM", name = "fritz.box", upnp = "FRITZ!Box 7590"),
            h("192.168.1.10", 3, FoundBy.PING, DeviceType.NETWORK, "00:1d:aa:44:55:60", "Ubiquiti", name = "switch-og.fritz.box"),
            h("192.168.1.20", 5, FoundBy.MDNS, DeviceType.PRINTER, "f4:81:39:aa:bb:cd", "Canon", mdns = "Canon-MF.local",
                services = listOf(MdnsService("_ipp._tcp", "Canon MF743C", 631))),
            h("192.168.1.30", 4, FoundBy.PING, DeviceType.NAS, "00:11:32:ab:cd:ef", "Synology", mdns = "nas.local"),
            h("192.168.1.42", 0, FoundBy.PING, DeviceType.PHONE, "02:00:00:00:00:00", "", name = "dieses Handy"),
            h("192.168.1.51", 8, FoundBy.NETBIOS, DeviceType.WINDOWS, "a4:bb:6d:12:34:56", "Dell", netbios = "BUERO-PC01"),
            h("192.168.1.60", 12, FoundBy.SSDP, DeviceType.MEDIA, "c8:d7:78:65:43:21", "Samsung", upnp = "[TV] Sitzungszimmer"),
            h("192.168.1.71", 6, FoundBy.PING, DeviceType.CAMERA, "bc:ad:28:00:11:22", "Hikvision", name = "cam-eingang"),
        )
        setFlow(a, "_hostScan") { AppState.HostScan(range = "192.168.1.0/24", total = 254, done = 254, hosts = hosts, finishedAt = now) }
    }

    @Test fun ports() = shot("03_ports", Tab.PORTS) { a ->
        val res = listOf(PortResult(22, PortState.OPEN, 3, "SSH-2.0-OpenSSH_9.2p1 Debian-2+deb12u3"), PortResult(80, PortState.OPEN, 2, "nginx/1.24.0"),
            PortResult(443, PortState.OPEN, 2), PortResult(445, PortState.OPEN, 4), PortResult(5000, PortState.OPEN, 3, "Synology DSM"),
            PortResult(8080, PortState.OPEN, 5, "HTTP/1.1 200 OK"))
        a.portTarget.value = "192.168.1.30"
        setFlow(a, "_portScan") { AppState.PortScan(target = "192.168.1.30", resolved = "192.168.1.30", total = 1024, done = 1024, results = res, closed = 1015, filtered = 3) }
    }

    @Test fun map() = shot("04_karte", Tab.MAP) { a ->
        val walls = listOf(
            Wall(0f, 0f, 9f, 0f, Material.CONCRETE), Wall(9f, 0f, 9f, 7f, Material.CONCRETE), Wall(9f, 7f, 0f, 7f, Material.CONCRETE), Wall(0f, 7f, 0f, 0f, Material.CONCRETE),
            Wall(5f, 0f, 5f, 3f), Wall(5f, 4f, 5f, 7f), Wall(5f, 3f, 5f, 4f, Material.DOOR),
            Wall(0f, 4f, 2f, 4f, Material.LIGHT), Wall(3f, 4f, 5f, 4f, Material.LIGHT), Wall(2f, 4f, 3f, 4f, Material.DOOR),
            Wall(9f, 2f, 9f, 5f, Material.GLASS),
        )
        val pts = listOf(Measurement(2f, 2f, -42), Measurement(7f, 1.5f, -58), Measurement(7f, 5.5f, -63), Measurement(1.5f, 5.5f, -66),
            Measurement(4f, 2f, -49), Measurement(3.5f, 6f, -60), Measurement(7.8f, 3f, -61))
        val plan = FloorPlan("Büro 1. OG", walls, pts.map { it.copy(ssid = "Buero-5G") })
        setFlow(a.heatmap, "_state") { s -> (s as HeatmapController.State).copy(plan = plan, tool = HeatmapController.Tool.MEASURE, target = 6.5f to 4.5f, live = -61, liveSsid = "Buero-5G", showDims = false) }
    }

    @Test fun tools() = shot("05_werkzeuge", Tab.TOOLS) { a ->
        setFlow(a.networks, "_links") { listOf(wlan) }
    }
}
