package app.pocketnetscan.screens

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.pocketnetscan.AppState
import app.pocketnetscan.Main
import app.pocketnetscan.Tab
import app.pocketnetscan.ui.AppTheme
import com.github.takahirom.roborazzi.captureRoboImage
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

    private fun shot(name: String, tab: Tab, prepare: (AppState) -> Unit) {
        val a = Samples.app()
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

    @Test fun wifi() = shot("01_wlan", Tab.WIFI, Samples::wifi)
    @Test fun network() = shot("02_netzwerk", Tab.NET, Samples::network)
    @Test fun ports() = shot("03_ports", Tab.PORTS, Samples::ports)
    @Test fun map() = shot("04_karte", Tab.MAP, Samples::map)
    @Test fun tools() = shot("05_werkzeuge", Tab.TOOLS) { a -> Samples.setFlow(a.networks, "_links") { listOf(Samples.wlan) } }
}
