package app.pocketnetscan.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.DeviceHub
import androidx.compose.material.icons.filled.DeviceUnknown
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.LaptopMac
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketnetscan.net.DeviceType
import app.pocketnetscan.tr

/** Colours of the PC version: the "Standard" theme of the Android app, dark or light. */
class Palette(val dark: Boolean, val bg: Color, val card: Color, val cardHi: Color, val line: Color, val text: Color, val dim: Color,
              val accent: Color, val onAccent: Color, val warm: Color, val good: Color, val mid: Color, val bad: Color)

object Themes {
    val DARK = Palette(true, Color(0xFF0E1116), Color(0xFF171C24), Color(0xFF1F2631), Color(0xFF2A3340), Color(0xFFE8EDF2), Color(0xFF8A96A6),
        Color(0xFF2EC4B6), Color(0xFF00201D), Color(0xFFF4A261), Color(0xFF5BD17A), Color(0xFFE9C46A), Color(0xFFE76F51))
    val LIGHT = Palette(false, Color(0xFFF2F5F7), Color(0xFFFFFFFF), Color(0xFFE3EEEE), Color(0xFFC4CED6), Color(0xFF111A22), Color(0xFF4F5D69),
        Color(0xFF00696B), Color(0xFFFFFFFF), Color(0xFFB35300), Color(0xFF1B7A36), Color(0xFF8A6100), Color(0xFFB3261E))
    var palette by mutableStateOf(DARK)
}

object C {
    private val p get() = Themes.palette
    val bg get() = p.bg; val card get() = p.card; val cardHi get() = p.cardHi; val line get() = p.line
    val text get() = p.text; val dim get() = p.dim; val accent get() = p.accent; val warm get() = p.warm
    val good get() = p.good; val mid get() = p.mid; val bad get() = p.bad
    fun signal(rssi: Int): Color = when { rssi >= -60 -> good; rssi >= -70 -> mid; rssi >= -80 -> warm; else -> bad }
}

val Mono = FontFamily.Monospace

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val p = Themes.palette
    val scheme = if (p.dark) darkColorScheme(primary = p.accent, onPrimary = p.onAccent, background = p.bg, surface = p.card, onSurface = p.text, onBackground = p.text,
        surfaceVariant = p.cardHi, onSurfaceVariant = p.dim, outline = p.line, secondary = p.accent, error = p.bad)
    else lightColorScheme(primary = p.accent, onPrimary = p.onAccent, background = p.bg, surface = p.card, onSurface = p.text, onBackground = p.text,
        surfaceVariant = p.cardHi, onSurfaceVariant = p.dim, outline = p.line, secondary = p.accent, error = p.bad)
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
fun Card(modifier: Modifier = Modifier, highlight: Boolean = false, content: @Composable () -> Unit) {
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (highlight) C.cardHi else C.card)
        .then(if (highlight) Modifier.border(1.dp, C.accent.copy(alpha = 0.5f), RoundedCornerShape(12.dp)) else Modifier).padding(14.dp)) { content() }
}

@Composable
fun SectionTitle(t: String, modifier: Modifier = Modifier) =
    Text(t, modifier.padding(top = 4.dp), color = C.text, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)

@Composable
fun Hint(t: String, color: Color = C.dim) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(color.copy(alpha = 0.12f)).padding(10.dp)) { Text(t, color = color, fontSize = 13.sp) }
}

@Composable
fun KV(k: String, v: String) {
    Row(Modifier.padding(vertical = 2.dp)) {
        Text(k, Modifier.width(150.dp), color = C.dim, fontSize = 13.sp)
        SelectionContainer { Text(v, color = C.text, fontSize = 13.sp, fontFamily = Mono) }
    }
}

@Composable
fun Tag(text: String, color: Color = C.dim, fontSize: TextUnit = 11.sp) {
    Text(text, Modifier.clip(RoundedCornerShape(4.dp)).background(color.copy(alpha = 0.16f)).padding(horizontal = 6.dp, vertical = 1.dp),
        color = color, fontSize = fontSize, fontWeight = FontWeight.Medium)
}

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(text, Modifier.clip(RoundedCornerShape(8.dp)).background(if (selected) C.accent.copy(alpha = 0.2f) else Color.Transparent)
        .border(1.dp, if (selected) C.accent else C.line, RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
        color = if (selected) C.accent else C.text, fontSize = 13.sp)
}

@Composable
fun ChipRow(content: @Composable () -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { content() }

@Composable
fun StartStop(running: Boolean, onStart: () -> Unit, onStop: (() -> Unit)?, startLabel: String = tr("Start")) {
    if (running && onStop != null) Button(onStop, colors = ButtonDefaults.buttonColors(containerColor = C.bad)) { Text(tr("Stopp")) }
    else Button(onStart, enabled = !running) { Text(if (running) tr("Läuft …") else startLabel) }
}

@Composable
fun LabeledToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, color: Color = C.text) {
    Row(modifier.toggleable(checked, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, null, colors = CheckboxDefaults.colors(checkedColor = C.accent))
        Text(label, Modifier.padding(start = 8.dp), color = color, fontSize = 13.sp)
    }
}

@Composable
fun Labeled(label: String, content: @Composable () -> Unit) = Column { Text(label, color = C.dim, fontSize = 12.sp); content() }

internal fun typeIcon(t: DeviceType): ImageVector = when (t) {
    DeviceType.ROUTER -> Icons.Filled.Router
    DeviceType.NETWORK -> Icons.Filled.DeviceHub
    DeviceType.PRINTER -> Icons.Filled.Print
    DeviceType.NAS -> Icons.Filled.Storage
    DeviceType.CAMERA -> Icons.Filled.Videocam
    DeviceType.MEDIA -> Icons.Filled.Tv
    DeviceType.CHROMECAST -> Icons.Filled.Cast
    DeviceType.WINDOWS -> Icons.Filled.DesktopWindows
    DeviceType.APPLE_COMPUTER -> Icons.Filled.LaptopMac
    DeviceType.PHONE -> Icons.Filled.PhoneAndroid
    DeviceType.IOT -> Icons.Filled.Lightbulb
    DeviceType.SERVER -> Icons.Filled.Dns
    DeviceType.VIRTUAL -> Icons.Filled.Cloud
    DeviceType.UNKNOWN -> Icons.Filled.DeviceUnknown
}
