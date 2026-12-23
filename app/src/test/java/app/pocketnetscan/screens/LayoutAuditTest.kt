package app.pocketnetscan.screens

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import app.pocketnetscan.AppState
import app.pocketnetscan.Main
import app.pocketnetscan.Tab
import app.pocketnetscan.tr
import app.pocketnetscan.ui.AppTheme
import app.pocketnetscan.ui.Tool
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Release check for the UI layout: visits every tab, every tool and the settings page on several
 * screen sizes, font scales and both languages, and fails when a UI text is cut off (ellipsis,
 * clipped, or a word broken across lines) or an element sticks out of the screen.
 *
 * Part of testDebugUnitTest, so it runs before every release build (see docs/RELEASE.md).
 * Screenshots of every page land in app/build/layout-audit/<screen>/ for a quick visual check.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class LayoutAuditTest(private val screen: Screen) {

    /** One device configuration: Robolectric qualifiers, system font scale and UI language. */
    data class Screen(val name: String, val qualifiers: String, val fontScale: Float, val lang: String) {
        override fun toString() = name
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun screens() = listOf(
            Screen("small-de", "w320dp-h640dp-mdpi", 1f, "de"),             // small, older phones
            Screen("small-largefont-de", "w320dp-h640dp-mdpi", 1.3f, "de"),
            Screen("phone-de", "w393dp-h851dp-xxhdpi", 1f, "de"),           // typical phone (Pixel 7)
            Screen("phone-largefont-en", "w393dp-h851dp-xxhdpi", 1.3f, "en"),
            Screen("phone-en", "w411dp-h891dp-xxhdpi", 1f, "en"),
            Screen("landscape-de", "w851dp-h393dp-land-xxhdpi", 1f, "de"),  // navigation rail
            Screen("tablet-de", "w800dp-h1280dp-mdpi", 1f, "de"),
        )

        /**
         * Sample data that may be shortened or wrapped: long service banners, and SSIDs, which can be up
         * to 32 characters, and device names; both have to wrap anywhere on a small screen with a large font.
         */
        private val DATA_ALLOWED = listOf("SSH-2.0-OpenSSH", "Drucker-DIRECT", "switch-og.fritz.box", "Sitzungszimmer")
    }

    /** Applies the screen configuration before the compose rule starts its activity. */
    private val configure = object : TestWatcher() {
        override fun starting(description: Description) {
            RuntimeEnvironment.setQualifiers(screen.qualifiers)
            RuntimeEnvironment.setFontScale(screen.fontScale)
        }
    }
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(configure).around(compose)

    /** Problem ("text" kind) -> pages where it occurs, so a cut-off tab label is reported once, not on every page. */
    private val problems = LinkedHashMap<String, MutableList<String>>()
    private fun report(page: String, text: String, kind: String) { problems.getOrPut("\"${text.take(60)}\" $kind") { ArrayList() } += page }

    @Test fun noTruncatedTextsOrOverflow() {
        val a = Samples.app(screen.lang)
        compose.setContent { AppTheme { Main(a) } }
        compose.waitForIdle()

        for (t in Tab.entries) {
            a.openTool.value = null
            visit(a, t.name.lowercase()) { a.tabRequest.value = t.ordinal }
        }
        // device details: open the first device of the list
        visit(a, "net-details") { a.tabRequest.value = Tab.NET.ordinal; compose.waitForIdle()
            compose.onAllNodes(androidx.compose.ui.test.hasScrollToIndexAction()).onFirst().performScrollToNode(androidx.compose.ui.test.hasText("FRITZ!Box 7590"))
            compose.onNodeWithText("FRITZ!Box 7590").performClick() }
        // network map: switch the device list to the map
        visit(a, "net-map") { a.tabRequest.value = Tab.NET.ordinal; compose.waitForIdle()
            compose.onAllNodes(androidx.compose.ui.test.hasScrollToIndexAction()).onFirst().performScrollToNode(androidx.compose.ui.test.hasText(tr("Netzkarte")))
            compose.onNodeWithText(tr("Netzkarte")).performClick()
            compose.waitUntil(5000) { compose.onAllNodes(androidx.compose.ui.test.hasText(tr("Karte wird berechnet …"))).fetchSemanticsNodes().isEmpty() }
            compose.onAllNodes(androidx.compose.ui.test.hasScrollToIndexAction()).onFirst().performScrollToNode(androidx.compose.ui.test.hasContentDescription(tr("Alles zeigen")))
        }
        for (tool in Tool.entries) visit(a, "tool-" + tool.name.lowercase()) {
            a.openTool.value = tool; a.tabRequest.value = Tab.TOOLS.ordinal
        }
        a.openTool.value = null
        visit(a, "settings") { compose.onNodeWithContentDescription(tr("Mehr")).performClick() }

        assertTrue("${screen.name}: ${problems.size} layout problem(s):\n" +
            problems.entries.joinToString("\n") { (p, pages) -> "  $p  [${if (pages.size > 3) "${pages.size} pages" else pages.joinToString()}]" }, problems.isEmpty())
    }

    /** Opens a page, fills it with sample data, takes a screenshot and audits all visible texts. */
    private fun visit(a: AppState, page: String, open: () -> Unit) {
        Samples.all(a)
        open()
        compose.waitForIdle()
        Samples.all(a)   // again: opening a tab may reset some state
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/layout-audit/${screen.name}/$page.png", RoborazziOptions(taskType = RoborazziTaskType.Record))
        // audit the whole page: scroll the largest vertical list down step by step
        repeat(12) {
            audit(page)
            auditLabels(page)
            val lists = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and
                SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy))
            val nodes = lists.fetchSemanticsNodes()
            val i = nodes.indices.maxByOrNull { nodes[it].boundsInRoot.height } ?: return
            val range = nodes[i].config[SemanticsProperties.VerticalScrollAxisRange]
            if (range.value() >= range.maxValue() - 1f) return
            lists[i].performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, nodes[i].boundsInRoot.height * 0.8f) }
            compose.waitForIdle()
        }
    }

    private fun audit(page: String) {
        val root = compose.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val screenRect = root.boundsInRoot
        val nodes = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
        for (n in nodes) {
            val text = n.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text } ?: continue
            if (text.isBlank() || DATA_ALLOWED.any { it in text }) continue
            if (!visible(n, screenRect)) continue
            val layout = layoutOf(n)
            if (layout != null) {
                when {
                    (0 until layout.lineCount).any { layout.isLineEllipsized(it) } -> report(page, text, "shortened with …")
                    layout.multiParagraph.didExceedMaxLines -> report(page, text, "lines cut off")
                    layout.didOverflowHeight -> report(page, text, "clipped at the bottom")
                    // didOverflowWidth is not reliable here (it compares with the constraint width), so measure the lines
                    (0 until layout.lineCount).any { layout.getLineRight(it) > layout.size.width + 1f } -> report(page, text, "clipped at the side")
                    brokenWord(text, layout) -> report(page, text, "word broken across lines")
                }
            }
            if (!insideHorizontalScroll(n) && (n.boundsInRoot.right > screenRect.right + 1f || n.boundsInRoot.left < screenRect.left - 1f))
                report(page, text, "sticks out of the screen")
        }
    }

    /** Tappable elements need a text or a content description (icon buttons), otherwise TalkBack reads nothing. */
    private fun auditLabels(page: String) {
        val screenRect = compose.onRoot().fetchSemanticsNode().boundsInRoot
        for (n in compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNodes()) {
            if (!visible(n, screenRect)) continue
            val c = n.config
            val labelled = c.getOrNull(SemanticsProperties.Text)?.isNotEmpty() == true || c.getOrNull(SemanticsProperties.ContentDescription)?.isNotEmpty() == true ||
                c.getOrNull(SemanticsProperties.EditableText) != null
            if (!labelled) report(page, "button at ${n.boundsInRoot.topLeft}", "has no text or content description")
        }
    }

    /** Only nodes at least partly on screen count; list items scrolled out of view are not laid out for the user. */
    private fun visible(n: SemanticsNode, screen: Rect): Boolean {
        val b = n.boundsInRoot
        return b.width > 0f && b.height > 0f && b.top < screen.bottom && b.bottom > screen.top
    }

    private fun layoutOf(n: SemanticsNode): TextLayoutResult? {
        val out = ArrayList<TextLayoutResult>()
        n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(out)
        return out.firstOrNull()
    }

    /** True when a line ends in the middle of a word (letter directly followed by a letter on the next line). */
    private fun brokenWord(text: String, l: TextLayoutResult): Boolean {
        for (i in 0 until l.lineCount - 1) {
            val end = l.getLineEnd(i)
            if (end in 1 until text.length && text[end - 1].isLetter() && text[end].isLetter()) return true
        }
        return false
    }

    /** Content in horizontally scrolling rows may extend beyond the screen edge. */
    private fun insideHorizontalScroll(n: SemanticsNode): Boolean {
        var p = n.parent
        while (p != null) {
            if (p.config.contains(SemanticsProperties.HorizontalScrollAxisRange)) return true
            p = p.parent
        }
        return false
    }
}
