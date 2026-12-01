package app.pocketnetscan.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), modifier.padding(top = 8.dp, bottom = 4.dp), color = C.dim, fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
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
