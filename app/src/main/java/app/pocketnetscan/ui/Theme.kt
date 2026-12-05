package app.pocketnetscan.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import app.pocketnetscan.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Theme styles: the same as in the other Pocket apps, plus the original look ("Standard", default). */
enum class ThemeStyle(val label: String) { STANDARD("Standard"), KONTRAST("Kontrast"), FEUILLETON("Feuilleton"), MAGAZIN("Magazin"), TERMINAL("Terminal") }
enum class ThemeMode(val label: String) { SYSTEM("System"), LIGHT("Hell"), DARK("Dunkel") }

/** All colours and corner sizes of one style in one brightness. */
class Palette(
    val dark: Boolean,
    val bg: Color, val card: Color, val cardHi: Color, val line: Color,
    val text: Color, val dim: Color,
    val accent: Color, val onAccent: Color,
    val warm: Color, val good: Color, val mid: Color, val bad: Color,
    val radius: Dp, val headlineFont: FontFamily = FontFamily.Default,
)

private val SigDark = arrayOf(Color(0xFFF4A261), Color(0xFF5BD17A), Color(0xFFE9C46A), Color(0xFFE76F51))   // warm, good, mid, bad
private val SigLight = arrayOf(Color(0xFFB35300), Color(0xFF1B7A36), Color(0xFF8A6100), Color(0xFFB3261E))
private fun pal(dark: Boolean, bg: Long, card: Long, cardHi: Long, line: Long, text: Long, dim: Long, accent: Long, onAccent: Long,
                radius: Dp, font: FontFamily = FontFamily.Default, sig: Array<Color> = if (dark) SigDark else SigLight) =
    Palette(dark, Color(bg), Color(card), Color(cardHi), Color(line), Color(text), Color(dim), Color(accent), Color(onAccent),
        sig[0], sig[1], sig[2], sig[3], radius, font)

object Themes {
    var style by mutableStateOf(ThemeStyle.STANDARD)
    var mode by mutableStateOf(ThemeMode.DARK)
    var systemDark by mutableStateOf(true)
    val isDark: Boolean get() = when (mode) { ThemeMode.SYSTEM -> systemDark; ThemeMode.LIGHT -> false; ThemeMode.DARK -> true }
    val palette: Palette get() = palette(style, isDark)

    fun load(ctx: Context) {
        val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        style = ThemeStyle.entries.firstOrNull { it.name == p.getString("themeStyle", null) } ?: ThemeStyle.STANDARD
        mode = ThemeMode.entries.firstOrNull { it.name == p.getString("themeMode", null) } ?: ThemeMode.DARK
    }

    fun set(ctx: Context, style: ThemeStyle = this.style, mode: ThemeMode = this.mode) {
        this.style = style; this.mode = mode
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("themeStyle", style.name).putString("themeMode", mode.name).apply()
    }

    fun palette(style: ThemeStyle, dark: Boolean): Palette = when (style) {
        ThemeStyle.STANDARD -> if (dark) pal(true, 0xFF0E1116, 0xFF171C24, 0xFF1F2631, 0xFF2A3340, 0xFFE8EDF2, 0xFF8A96A6, 0xFF2EC4B6, 0xFF00201D, 12.dp)
            else pal(false, 0xFFF2F5F7, 0xFFFFFFFF, 0xFFE3EEEE, 0xFFC4CED6, 0xFF111A22, 0xFF4F5D69, 0xFF00696B, 0xFFFFFFFF, 12.dp)
        ThemeStyle.KONTRAST -> if (dark) pal(true, 0xFF0B0D14, 0xFF151927, 0xFF1C2131, 0xFF353C52, 0xFFF1F3F9, 0xFFA0A7BA, 0xFF7D93FF, 0xFF00105C, 4.dp)
            else pal(false, 0xFFE9ECF2, 0xFFFFFFFF, 0xFFE1E5EE, 0xFFC3C9D6, 0xFF0B0F1A, 0xFF4A5162, 0xFF1739C9, 0xFFFFFFFF, 4.dp)
        ThemeStyle.FEUILLETON -> if (dark) pal(true, 0xFF121212, 0xFF1A1A1A, 0xFF242424, 0xFF4A4843, 0xFFECE9E2, 0xFF9C9890, 0xFFE8A598, 0xFF2A0804, 2.dp, FontFamily.Serif)
            else pal(false, 0xFFFCFBF8, 0xFFF6F4EF, 0xFFECE9E2, 0xFFD3D0C8, 0xFF141414, 0xFF5E5E5E, 0xFF8C1C13, 0xFFFFFFFF, 2.dp, FontFamily.Serif)
        ThemeStyle.MAGAZIN -> if (dark) pal(true, 0xFF1A1512, 0xFF241D19, 0xFF2E2621, 0xFF52463E, 0xFFF4EBE3, 0xFFB8A89B, 0xFFFF8A65, 0xFF3A0D00, 18.dp)
            else pal(false, 0xFFFBF6EF, 0xFFFFFFFF, 0xFFF3ECE2, 0xFFDDD0C0, 0xFF2B211B, 0xFF6B5D53, 0xFFB83A14, 0xFFFFFFFF, 18.dp)
        ThemeStyle.TERMINAL -> if (dark) pal(true, 0xFF050806, 0xFF08100B, 0xFF0F1A13, 0xFF1F5A35, 0xFFC8F5D6, 0xFF6FA583, 0xFF39FF88, 0xFF00210E, 0.dp, FontFamily.Monospace,
                arrayOf(Color(0xFFFFC23D), Color(0xFF39FF88), Color(0xFFE9E36A), Color(0xFFFF6B6B)))
            else pal(false, 0xFFEFF3EC, 0xFFF7FAF5, 0xFFE3EBDF, 0xFFB5CCBC, 0xFF0D2416, 0xFF46604F, 0xFF0B7A3B, 0xFFFFFFFF, 0.dp, FontFamily.Monospace)
    }
}

/** App colours; they read the current theme, so every screen follows a theme change. */
object C {
    private val p get() = Themes.palette
    val bg get() = p.bg
    val card get() = p.card
    val cardHi get() = p.cardHi
    val line get() = p.line
    val text get() = p.text
    val dim get() = p.dim
    val accent get() = p.accent
    val warm get() = p.warm
    val good get() = p.good
    val mid get() = p.mid
    val bad get() = p.bad
    val dark get() = p.dark
    /** Corner radius of cards (square in Terminal, round in Magazin). */
    val radius get() = p.radius

    /** Colour of a signal level in dBm. */
    fun signal(rssi: Int): Color = when {
        rssi >= -60 -> good
        rssi >= -70 -> mid
        rssi >= -80 -> warm
        else -> bad
    }
}

val Mono = FontFamily.Monospace

/**
 * Single-line text that shrinks its font (down to [minScale] of [fontSize]) until it fits the
 * available width, for short labels on narrow screens or with a large system font. Only if it
 * still does not fit at the smallest size is it shortened with "…".
 */
@Composable
fun FitText(text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified, fontSize: TextUnit = 12.sp,
            fontWeight: FontWeight? = null, minScale: Float = 0.7f) {
    var scale by remember(text, fontSize) { mutableFloatStateOf(1f) }
    var ready by remember(text, fontSize) { mutableStateOf(false) }
    Text(text, modifier.drawWithContent { if (ready) drawContent() }, color = color, fontSize = fontSize * scale, fontWeight = fontWeight,
        maxLines = 1, softWrap = false, textAlign = TextAlign.Center, overflow = if (scale <= minScale) TextOverflow.Ellipsis else TextOverflow.Clip,
        onTextLayout = { r ->
            val tooWide = r.didOverflowWidth || r.lineCount > 0 && r.getLineRight(0) > r.size.width + 0.5f
            if (tooWide && scale > minScale) scale = maxOf(minScale, scale - 0.05f) else ready = true
        })
}

/** Material theme with the colours, corners and heading font of the current [Themes] style. */
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val p = Themes.palette
    val base = if (p.dark) darkColorScheme() else lightColorScheme()
    val t = androidx.compose.material3.Typography()
    val h = p.headlineFont
    MaterialTheme(
        colorScheme = base.copy(
            primary = p.accent, onPrimary = p.onAccent, primaryContainer = p.cardHi, onPrimaryContainer = p.text,
            secondary = p.warm, secondaryContainer = p.cardHi, onSecondaryContainer = p.text, tertiary = p.warm,
            background = p.bg, surface = p.card, surfaceVariant = p.cardHi,
            onBackground = p.text, onSurface = p.text, onSurfaceVariant = p.dim, outline = p.line, outlineVariant = p.line,
            surfaceContainerLowest = p.card, surfaceContainerLow = p.card, surfaceContainer = p.card,
            surfaceContainerHigh = p.cardHi, surfaceContainerHighest = p.cardHi, surfaceTint = p.accent,
            inverseSurface = p.text, inverseOnSurface = p.bg,
            error = p.bad,
        ),
        typography = t.copy(
            titleLarge = t.titleLarge.copy(fontFamily = h), titleMedium = t.titleMedium.copy(fontFamily = h),
            headlineSmall = t.headlineSmall.copy(fontFamily = h), headlineMedium = t.headlineMedium.copy(fontFamily = h),
        ),
        shapes = androidx.compose.material3.Shapes(
            extraSmall = RoundedCornerShape(minOf(p.radius, 4.dp)), small = RoundedCornerShape(minOf(p.radius, 8.dp)),
            medium = RoundedCornerShape(p.radius), large = RoundedCornerShape(p.radius + 4.dp), extraLarge = RoundedCornerShape(p.radius + 12.dp),
        ),
    ) {
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides p.text, content = content)
    }
}

/** Rounded content card; [highlight] marks the active/connected entry. */
@Composable
fun Card(modifier: Modifier = Modifier, highlight: Boolean = false, content: @Composable () -> Unit) {
    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(C.radius))
            .background(if (highlight) C.cardHi else C.card)
            .then(if (highlight) Modifier.border(1.dp, C.accent, RoundedCornerShape(C.radius)) else Modifier)
            .padding(12.dp)
    ) { content() }
}

/** Small upper-case heading above a group of cards. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), modifier.padding(top = 8.dp, bottom = 4.dp), color = C.dim, fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
}

/**
 * Row of chips, tags or buttons that wraps onto the next line when the screen is too narrow
 * (small phones, large system font, longer English texts) instead of cutting items off.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipRow(modifier: Modifier = Modifier, spacing: Dp = 6.dp, content: @Composable RowScope.() -> Unit) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(spacing), verticalArrangement = Arrangement.spacedBy(4.dp)) { content(this) }
}

/**
 * Switch or checkbox together with its label as one tappable element: the whole row toggles,
 * and TalkBack reads the label with the state.
 */
@Composable
fun LabeledToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier,
                  checkbox: Boolean = false, labelFirst: Boolean = false, color: Color = C.dim) {
    Row(modifier.toggleable(checked, role = if (checkbox) Role.Checkbox else Role.Switch, onValueChange = onChange).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val text = @Composable { Text(label, Modifier.weight(1f, fill = false), color = color, fontSize = 13.sp) }
        if (labelFirst) text()
        if (checkbox) Checkbox(checked, null)
        else Switch(checked, null, colors = SwitchDefaults.colors(checkedTrackColor = C.accent))
        if (!labelFirst) text()
    }
}

/** Small coloured label ("Gateway", "WPA3", "verbunden"). */
@Composable
fun Tag(text: String, color: Color = C.dim, fontSize: TextUnit = 11.sp) {
    Text(text, Modifier
        .clip(RoundedCornerShape(4.dp))
        .background(color.copy(alpha = 0.16f))
        .padding(horizontal = 6.dp, vertical = 1.dp), color = color, fontSize = fontSize, fontWeight = FontWeight.Medium)
}

/** Label/value row for detail lists. With [copy], a small button copies that text (e.g. the address without remarks). */
@Composable
fun KV(k: String, v: String, mono: Boolean = true, copy: String? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(k, Modifier.width(120.dp), color = C.dim, fontSize = 13.sp)
        Text(v, Modifier.weight(1f), color = C.text, fontSize = 13.sp, fontFamily = if (mono) Mono else null)
        if (copy != null) CopyButton(copy)
    }
}

/** Copies [text] to the clipboard; older Android versions get a short "Kopiert" note (13+ shows its own). */
@Composable
fun rememberCopy(): (String) -> Unit {
    val clip = LocalClipboardManager.current
    val ctx = LocalContext.current
    return remember(clip, ctx) {
        { text ->
            clip.setText(AnnotatedString(text))
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(ctx, tr("Kopiert"), Toast.LENGTH_SHORT).show()
        }
    }
}

/** Small copy icon (32 dp, fits into a text row). */
@Composable
fun CopyButton(text: String) {
    val copy = rememberCopy()
    Box(Modifier.size(32.dp).clip(CircleShape).clickable { copy(text) }, contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.ContentCopy, tr("Kopieren"), tint = C.dim, modifier = Modifier.size(16.dp))
    }
}

/** Opens [url] in the app that handles it (browser, file manager, VNC client …), with a note if there is none. */
fun openUrl(ctx: Context, url: String) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(ctx, tr("Keine App für {0} installiert", url.substringBefore(':')), Toast.LENGTH_LONG).show()
    }
}

/** Four signal bars like in the status bar. */
@Composable
fun SignalBars(bars: Int, color: Color, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
        for (i in 0 until 4) {
            Box(Modifier
                .width(4.dp)
                .height((6 + i * 4).dp)
                .clip(RoundedCornerShape(1.dp))
                .background(if (i < bars) color else C.line))
        }
    }
}

/** Coloured note box for warnings and tips. */
@Composable
fun Hint(text: String, color: Color = C.warm) {
    Column(Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(8.dp))
        .background(color.copy(alpha = 0.12f))
        .padding(10.dp)) {
        Text(text, color = color, fontSize = 13.sp)
    }
}
