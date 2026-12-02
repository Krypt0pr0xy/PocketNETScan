package app.pocketnetscan.ui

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

/** App colours (dark theme only). */
object C {
    val bg = Color(0xFF0E1116)
    val card = Color(0xFF171C24)
    val cardHi = Color(0xFF1F2631)
    val line = Color(0xFF2A3340)
    val text = Color(0xFFE8EDF2)
    val dim = Color(0xFF8A96A6)
    val accent = Color(0xFF2EC4B6)   // teal
    val warm = Color(0xFFF4A261)     // orange
    val good = Color(0xFF5BD17A)
    val mid = Color(0xFFE9C46A)
    val bad = Color(0xFFE76F51)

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

/** Material theme with the app colours. */
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = C.accent, onPrimary = Color(0xFF00201D),
            secondary = C.warm, background = C.bg, surface = C.card, surfaceVariant = C.cardHi,
            onBackground = C.text, onSurface = C.text, onSurfaceVariant = C.dim, outline = C.line,
            error = C.bad,
        ),
        content = content,
    )
}

/** Rounded content card; [highlight] marks the active/connected entry. */
@Composable
fun Card(modifier: Modifier = Modifier, highlight: Boolean = false, content: @Composable () -> Unit) {
    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (highlight) C.cardHi else C.card)
            .then(if (highlight) Modifier.border(1.dp, C.accent, RoundedCornerShape(12.dp)) else Modifier)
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
fun Tag(text: String, color: Color = C.dim) {
    Text(text, Modifier
        .clip(RoundedCornerShape(4.dp))
        .background(color.copy(alpha = 0.16f))
        .padding(horizontal = 6.dp, vertical = 1.dp), color = color, fontSize = 11.sp, fontWeight = FontWeight.Medium)
}

/** Label/value row for detail lists. */
@Composable
fun KV(k: String, v: String, mono: Boolean = true) {
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(k, Modifier.width(120.dp), color = C.dim, fontSize = 13.sp)
        Text(v, color = C.text, fontSize = 13.sp, fontFamily = if (mono) Mono else null)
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
