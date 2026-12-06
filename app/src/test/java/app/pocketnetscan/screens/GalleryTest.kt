package app.pocketnetscan.screens

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.pocketnetscan.AppState
import app.pocketnetscan.Main
import app.pocketnetscan.Tab
import app.pocketnetscan.ui.AppTheme
import app.pocketnetscan.ui.C
import app.pocketnetscan.ui.ThemeMode
import app.pocketnetscan.ui.ThemeStyle
import app.pocketnetscan.ui.Themes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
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
 * then tools/readme_images.py builds docs/screens.png, docs/themes.png and docs/icon.png for the README.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h851dp-xxhdpi", application = android.app.Application::class)
class GalleryTest {
    @get:Rule val compose = createComposeRule()

    private fun shot(name: String, tab: Tab, prepare: (AppState) -> Unit) {
        val a = Samples.app()
        compose.setContent { AppTheme { Box(Modifier.fillMaxSize().background(C.bg)) { Main(a) } } }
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


    /** Network tab in every theme, light and dark (build/readme/theme_<STYLE>_<light|dark>.png). */
    @Test fun themes() {
        val a = Samples.app()
        compose.setContent { AppTheme { Box(Modifier.fillMaxSize().background(C.bg)) { Main(a) } } }
        compose.waitForIdle()
        Samples.network(a); a.tabRequest.value = Tab.NET.ordinal
        compose.waitForIdle(); Samples.network(a)
        try {
            for (st in ThemeStyle.entries) for (dark in listOf(false, true)) {
                Themes.style = st; Themes.mode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT
                compose.mainClock.advanceTimeBy(500); compose.waitForIdle()
                compose.onRoot().captureRoboImage("build/readme/theme_${st.name}_${if (dark) "dark" else "light"}.png")
            }
        } finally { Themes.style = ThemeStyle.STANDARD; Themes.mode = ThemeMode.DARK }
    }

    /** Launcher icon (adaptive: background + foreground) as build/readme/icon_raw.png. */
    @Test fun icon() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val bmp = android.graphics.Bitmap.createBitmap(432, 432, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        for (id in listOf(app.pocketnetscan.R.drawable.ic_launcher_bg, app.pocketnetscan.R.drawable.ic_launcher_fg)) {
            ctx.getDrawable(id)!!.apply { setBounds(0, 0, 432, 432); draw(c) }
        }
        java.io.File("build/readme").mkdirs()
        java.io.FileOutputStream("build/readme/icon_raw.png").use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
}
