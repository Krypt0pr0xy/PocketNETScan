package app.pocketnetscan.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketnetscan.net.DeviceType
import app.pocketnetscan.net.NetMap
import app.pocketnetscan.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Colours of the networks (like groupColor in PocketAP). */
private val groupColors = listOf(Color(0xFF2EC4B6), Color(0xFF5DA9E9), Color(0xFFF4A259), Color(0xFFB388EB), Color(0xFFEF6F6C), Color(0xFF9BC53D))
private fun groupColor(i: Int) = if (i < 0) Color(0xFF8E9AA8) else groupColors[i % groupColors.size]

/**
 * Network map: drag to move, pinch to zoom, tap a node to highlight its connections.
 * [build] runs off the main thread (force layout); [onOpen] shows a device in the list.
 */
@Composable
fun NetMapCard(key: Any, build: () -> NetMap.Model, onOpen: (Long) -> Unit) {
    var model by remember { mutableStateOf<NetMap.Model?>(null) }
    LaunchedEffect(key) { model = withContext(Dispatchers.Default) { build() } }
    var scale by remember { mutableStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var sel by remember { mutableStateOf<String?>(null) }
    var userView by remember { mutableStateOf(false) }
    val density = LocalDensity.current.density
    val measurer = rememberTextMeasurer()
    val m = model

    // fit the whole map into the view
    fun fit() {
        val mm = model ?: return
        if (size.width == 0) return
        val b = NetMap.bounds(mm)
        val w = (b[2] - b[0]) * density; val h = (b[3] - b[1]) * density
        scale = minOf(size.width / w, size.height / h, 1.6f) * 0.95f
        pan = Offset(-(b[0] + b[2]) / 2 * density * scale, -(b[1] + b[3]) / 2 * density * scale)
        userView = false
    }
    LaunchedEffect(m, size) { if (!userView) fit() }

    val painters = DeviceType.entries.associateWith { rememberVectorPainter(typeIcon(it)) }
    val selfP = rememberVectorPainter(Icons.Filled.PhoneAndroid)
    val netP = rememberVectorPainter(Icons.Filled.Lan)
    val inetP = rememberVectorPainter(Icons.Filled.Language)
    val text = C.text; val dimC = C.dim; val bgMap = C.bg; val accent = C.accent; val bg = C.card; val lineC = C.line

    Card {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Hub, null, tint = accent, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text(tr("Netzkarte"), color = C.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Spacer(Modifier.width(8.dp))
                val devs = m?.nodes?.count { it.kind == NetMap.Kind.DEVICE || it.kind == NetMap.Kind.ROUTER } ?: 0
                val nets = m?.nodes?.count { it.kind == NetMap.Kind.NET } ?: 0
                Text(if (nets == 1) tr("{0} Geräte · 1 Netz", devs) else tr("{0} Geräte · {1} Netze", devs, nets), color = C.dim, fontSize = 12.sp, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(420.dp).clip(RoundedCornerShape(10.dp)).background(C.bg).onSizeChanged { size = it }) {
                if (m == null) Text(tr("Karte wird berechnet …"), color = C.dim, modifier = Modifier.align(Alignment.Center))
                else Canvas(Modifier.matchParentSizeCompat()
                    .pointerInput(m) {
                        detectTransformGestures { centroid, p, zoom, _ ->
                            val c = centroid - Offset(size.width / 2f, size.height / 2f)
                            val ns = (scale * zoom).coerceIn(0.2f, 5f)
                            val f = ns / scale
                            pan = c - (c - pan) * f + p
                            scale = ns; userView = true
                        }
                    }
                    .pointerInput(m) {
                        detectTapGestures { pos ->
                            val c = Offset(size.width / 2f, size.height / 2f) + pan
                            val hit = m.nodes.minByOrNull { n ->
                                val d = Offset(n.x * density * scale, n.y * density * scale) + c - pos
                                d.getDistance() - n.radius * density * scale
                            }?.takeIf { n ->
                                val d = Offset(n.x * density * scale, n.y * density * scale) + c - pos
                                d.getDistance() < (n.radius + 14f) * density * scale
                            }
                            sel = if (hit?.id == sel) null else hit?.id
                        }
                    }) {
                    val c = Offset(this.size.width / 2f, this.size.height / 2f) + pan
                    val k = density * scale
                    fun at(n: NetMap.Node) = Offset(c.x + n.x * k, c.y + n.y * k)
                    val hi = sel?.let { m.neighbours(it) } ?: emptySet()
                    // links first, then nodes on top
                    for (l in m.links) {
                        val on = sel == null || (l.s.id in hi && l.t.id in hi && (l.s.id == sel || l.t.id == sel))
                        val col = (if (l.group >= 0) groupColor(l.group) else dimC).copy(alpha = if (on) 0.75f else 0.15f)
                        drawLine(col, at(l.s), at(l.t), strokeWidth = l.width * k * 0.9f,
                            pathEffect = if (l.dashed) PathEffect.dashPathEffect(floatArrayOf(10f * k, 8f * k)) else null)
                    }
                    for (n in m.nodes) {
                        val p = at(n)
                        val r = n.radius * k
                        val col = when (n.kind) {
                            NetMap.Kind.SELF -> accent
                            NetMap.Kind.INTERNET -> Color(0xFF8E9AA8)
                            else -> groupColor(n.group)
                        }
                        val faded = sel != null && n.id !in hi
                        val a = if (faded) 0.3f else if (n.dim) 0.5f else 1f
                        if (n.id == sel) drawCircle(col.copy(alpha = 0.3f), r + 6f * k, p)
                        if (n.kind == NetMap.Kind.SELF) drawCircle(col.copy(alpha = 0.25f), r + 5f * k, p)
                        drawCircle(col.copy(alpha = a), r, p)
                        drawCircle(bg.copy(alpha = 0.5f * a), r, p, style = Stroke(1.5f * k))
                        val painter = when (n.kind) {
                            NetMap.Kind.SELF -> selfP; NetMap.Kind.NET -> netP; NetMap.Kind.INTERNET -> inetP
                            else -> painters.getValue(n.type)
                        }
                        val ic = r * 1.15f
                        translate(p.x - ic / 2, p.y - ic / 2) {
                            with(painter) { draw(Size(ic, ic), alpha = a, colorFilter = ColorFilter.tint(Color.White)) }
                        }
                        // labels: always for the big nodes, for devices only when zoomed in enough or selected
                        val big = n.kind != NetMap.Kind.DEVICE
                        if (big || m.nodes.size <= 25 || scale > 1.3f || n.id == sel || (sel != null && n.id in hi)) {
                            val style = TextStyle(color = text.copy(alpha = a), fontSize = (if (big) 12f else 10f).sp,
                                fontWeight = if (big) FontWeight.SemiBold else FontWeight.Normal,
                                shadow = androidx.compose.ui.graphics.Shadow(bgMap, Offset.Zero, 6f * density))
                            val maxW = (if (big) 160f else 110f) * density
                            val t = measurer.measure(n.label, style, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                constraints = androidx.compose.ui.unit.Constraints(maxWidth = maxW.toInt()))
                            drawText(t, topLeft = Offset(p.x - t.size.width / 2f, p.y + r + 2f * density))
                        }
                    }
                }
                // zoom buttons like PocketAP
                Column(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                    MapButton(Icons.Filled.Add, tr("Vergrößern")) { scale = (scale * 1.3f).coerceAtMost(5f); pan *= 1.3f; userView = true }
                    MapButton(Icons.Filled.Remove, tr("Verkleinern")) { scale = (scale / 1.3f).coerceAtLeast(0.2f); pan /= 1.3f; userView = true }
                    MapButton(Icons.Filled.CenterFocusStrong, tr("Alles zeigen")) { fit() }
                }
            }
            Spacer(Modifier.height(6.dp))
            val s = sel?.let { m?.node(it) }
            if (s != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.label, color = C.text, fontWeight = FontWeight.SemiBold)
                        val sub = listOf(s.sub, if (s.kind == NetMap.Kind.DEVICE || s.kind == NetMap.Kind.ROUTER) tr(s.type.label) else "")
                            .filter { it.isNotEmpty() && it != s.label }.joinToString(" · ")
                        if (sub.isNotEmpty()) Text(sub, color = C.dim, fontSize = 12.sp)
                    }
                    s.ip?.let { ip -> TextButton({ onOpen(ip) }) { Text(tr("Details")) } }
                }
            } else Text(tr("Ziehen, Zoomen · Antippen hebt Verbindungen hervor · Linienstärke = offene Dienste"), color = C.dim, fontSize = 11.sp)
        }
    }
}

@Composable
private fun MapButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(Modifier.padding(bottom = 6.dp).size(40.dp).clip(RoundedCornerShape(10.dp)).background(C.card)) {
        IconButton(onClick, Modifier.size(40.dp)) { Icon(icon, label, tint = C.text) }
    }
}

private fun Modifier.matchParentSizeCompat() = this.then(Modifier.fillMaxWidth().height(420.dp))
