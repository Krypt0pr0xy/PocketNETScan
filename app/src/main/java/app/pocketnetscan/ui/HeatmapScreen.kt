package app.pocketnetscan.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.CropSquare
import androidx.compose.material.icons.outlined.DoorFront
import androidx.compose.material.icons.outlined.FitScreen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.OpenWith
import androidx.compose.material.icons.outlined.Straighten
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material.icons.outlined.WifiFind
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import app.pocketnetscan.AppState
import app.pocketnetscan.data.Bounds
import app.pocketnetscan.data.FloorPlan
import app.pocketnetscan.data.HeatGrid
import app.pocketnetscan.data.HeatmapMath
import app.pocketnetscan.data.Material
import app.pocketnetscan.data.SnapKind
import app.pocketnetscan.data.Wall
import app.pocketnetscan.tools.Share
import app.pocketnetscan.tr
import app.pocketnetscan.ui.HeatmapController.Sel
import app.pocketnetscan.ui.HeatmapController.Tool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Screen ↔ plan transform: pixel = metre · s + offset. */
private data class View(val s: Float, val ox: Float, val oy: Float) {
    fun px(x: Float) = x * s + ox
    fun py(y: Float) = y * s + oy
    fun at(x: Float, y: Float) = Offset(px(x), py(y))
    fun toM(p: Offset) = Offset((p.x - ox) / s, (p.y - oy) / s)
}

private const val MIN_S = 4f      // px per metre
private const val MAX_S = 900f

private fun fit(b: Bounds?, w: Float, h: Float): View {
    val bb = when {
        b == null -> Bounds(0f, 0f, 12f, 9f)
        b.w < 3f && b.h < 3f -> b.grow(4f)
        else -> b.grow(max(b.w, b.h) * 0.06f + 0.4f)
    }
    val s = min(w / bb.w, h / bb.h).coerceIn(MIN_S, MAX_S)
    return View(s, w / 2 - (bb.minX + bb.w / 2) * s, h / 2 - (bb.minY + bb.h / 2) * s)
}

/** Grid step for snapping, finer when zoomed in. */
private fun step(s: Float) = when { s > 200 -> 0.05f; s > 80 -> 0.1f; s > 30 -> 0.25f; else -> 0.5f }

/** Gesture in progress (one finger). */
private sealed interface G {
    data class Room(val a: Offset, val b: Offset) : G
    data class Line(val a: Offset, val b: Offset, val kind: SnapKind) : G
    data class Scale(val a: Offset, val b: Offset) : G
    data class Corner(val from: Offset, val to: Offset) : G
    data class MoveWall(val i: Int, val start: Offset) : G
    data class MovePoint(val i: Int) : G
    data class MoveImage(val start: Offset) : G
    data object MoveTarget : G
    data object Pan : G
}

private sealed interface Dlg {
    data object Rename : Dlg
    data class Length(val i: Int) : Dlg
    data class RoomSize(val x: Float, val y: Float) : Dlg
    data object WallBy : Dlg
    data class Scale(val drawn: Float, val a: Offset) : Dlg
    data object ClearPoints : Dlg
    data object ClearWalls : Dlg
}

/** Map tab: floor plans, drawing walls and measuring the Wi-Fi signal into a heatmap. */
@Composable
fun HeatmapScreen(app: AppState) {
    val hc = app.heatmap
    val st by hc.state.collectAsState()
    val ctx = LocalContext.current
    // launchers live here: they must survive the switch from the plan list to the editor
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> if (uri != null) hc.importImage(uri, 12f) }
    // the camera writes into a shared cache file; the URI is created only when a photo is taken
    val photoUri by lazy { FileProvider.getUriForFile(ctx, ctx.packageName + ".files", File(Share.dir(ctx), "plan_photo.jpg")) }
    val shoot = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) hc.importImage(photoUri, 12f) }
    val pickImage = { try { pick.launch("image/*") } catch (_: Exception) { hc.hint(tr("Keine App zum Auswählen von Bildern gefunden.")) } }
    val takePhoto = { try { shoot.launch(photoUri) } catch (_: Exception) { hc.hint(tr("Keine Kamera-App gefunden.")) } }

    val plan = st.plan
    if (plan == null) PlanList(hc, st, pickImage, takePhoto) else PlanEditor(hc, st, plan, pickImage, takePhoto)
}

// ---- plan list -------------------------------------------------------------------------------

@Composable
private fun PlanList(hc: HeatmapController, st: HeatmapController.State, pickImage: () -> Unit, takePhoto: () -> Unit) {
    var newDialog by remember { mutableStateOf(false) }
    var del by remember { mutableStateOf<String?>(null) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { SectionTitle(tr("WLAN-Karte")) }
        item {
            Card {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(tr("So geht's"), color = C.text, fontWeight = FontWeight.SemiBold)
                    for ((n, t) in listOf(
                        "1" to tr("Grundriss anlegen: Räume als Rechtecke aufziehen – oder ein Foto vom Fluchtplan als Vorlage nehmen."),
                        "2" to tr("Messen: an verschiedene Stellen gehen und dort auf den Plan tippen."),
                        "3" to tr("Die Farbkarte zeigt, wo das WLAN gut (grün) oder schwach (rot) ist."),
                    )) Row { Text("$n.", color = C.accent, fontWeight = FontWeight.Bold, modifier = Modifier.width(18.dp)); Text(t, color = C.dim, fontSize = 13.sp) }
                }
            }
        }
        item {
            Button({ newDialog = true }, Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Add, null); Spacer(Modifier.width(6.dp)); Text(tr("Neuer Plan"))
            }
        }
        if (st.msg.isNotEmpty()) item { Text(st.msg, color = C.warm, fontSize = 13.sp) }
        if (st.plans.isNotEmpty()) item { SectionTitle(tr("Gespeicherte Pläne")) }
        items(st.plans, key = { it.name }) { p ->
            Card(Modifier.clickable { hc.open(p.name) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PlanThumb(p, Modifier.size(92.dp, 68.dp).clip(RoundedCornerShape(6.dp)))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.name, color = C.text, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(tr("{0} Wände · {1} Messpunkte", p.walls.count { it.mat != Material.DOOR }, p.points.size), color = C.dim, fontSize = 12.sp)
                        HeatmapMath.bounds(p, withImage = false)?.let { b ->
                            Text("≈ ${HeatmapMath.meters(b.w)} × ${HeatmapMath.meters(b.h)}", color = C.dim, fontSize = 12.sp)
                        }
                    }
                    IconButton({ del = p.name }) { Icon(Icons.Filled.Delete, tr("Löschen"), tint = C.dim) }
                }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }

    if (newDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { newDialog = false },
            title = { Text(tr("Neuer Plan")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(tr("Name, z. B. Erdgeschoss")) })
                    Text(tr("Womit beginnen?"), color = C.dim, fontSize = 13.sp)
                    Button({ if (hc.newPlan(name)) newDialog = false }, Modifier.fillMaxWidth()) { Text(tr("Leer – selbst zeichnen")) }
                    OutlinedButton({ if (hc.newPlan(name)) { newDialog = false; pickImage() } }, Modifier.fillMaxWidth()) { Text(tr("Bild als Vorlage (Grundriss, Fluchtplan)")) }
                    OutlinedButton({ if (hc.newPlan(name)) { newDialog = false; takePhoto() } }, Modifier.fillMaxWidth()) { Text(tr("Foto aufnehmen (z. B. Fluchtplan an der Wand)")) }
                }
            },
            confirmButton = {}, dismissButton = { TextButton({ newDialog = false }) { Text(tr("Abbrechen")) } })
    }
    del?.let { n ->
        AlertDialog(onDismissRequest = { del = null }, title = { Text(tr("Plan löschen?")) }, text = { Text(n) },
            confirmButton = { TextButton({ hc.delete(n); del = null }) { Text(tr("Löschen"), color = C.bad) } },
            dismissButton = { TextButton({ del = null }) { Text(tr("Abbrechen")) } })
    }
}

@Composable
private fun PlanThumb(p: FloorPlan, modifier: Modifier) {
    Canvas(modifier.background(Color(0xFF12171E))) {
        val b = HeatmapMath.bounds(p, withImage = false) ?: return@Canvas
        val v = fit(b, size.width, size.height)
        for (w in p.walls) drawLine(Color(w.mat.argb), v.at(w.x1, w.y1), v.at(w.x2, w.y2), 2.5f, cap = StrokeCap.Round)
        for (m in p.points) drawCircle(Color(HeatmapMath.color(m.rssi.toFloat(), 0xFF)), 3.5f, v.at(m.x, m.y))
    }
}

// ---- editor ----------------------------------------------------------------------------------

@Composable
private fun PlanEditor(hc: HeatmapController, st: HeatmapController.State, plan: FloorPlan, pickImage: () -> Unit, takePhoto: () -> Unit) {
    val ctx = LocalContext.current
    val viewS = remember(plan.name) { mutableStateOf<View?>(null) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<Dlg?>(null) }

    BackHandler {
        when {
            st.target != null && !st.measuring -> hc.setTarget(null)
            st.chain != null -> hc.setChain(null)
            st.sel != Sel() -> hc.select(Sel())
            else -> hc.close()
        }
    }

    Column(Modifier.fillMaxSize()) {
        // top bar
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ hc.close() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Pläne"), tint = C.text) }
            Text(plan.name, Modifier.weight(1f).clickable { dialog = Dlg.Rename }, color = C.text, fontWeight = FontWeight.SemiBold, maxLines = 1)
            IconButton({ hc.undo() }, enabled = st.undo.isNotEmpty()) { Icon(Icons.AutoMirrored.Filled.Undo, tr("Rückgängig"), tint = if (st.undo.isNotEmpty()) C.text else C.line) }
            IconButton({ hc.redo() }, enabled = st.redo.isNotEmpty()) { Icon(Icons.AutoMirrored.Filled.Redo, tr("Wiederholen"), tint = if (st.redo.isNotEmpty()) C.text else C.line) }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, tr("Mehr"), tint = C.text) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(tr("Bild als Vorlage laden …")) }, { menu = false; pickImage() })
                    DropdownMenuItem({ Text(tr("Foto als Vorlage aufnehmen …")) }, { menu = false; takePhoto() })
                    if (plan.image != null) DropdownMenuItem({ Text(tr("Vorlage-Bild entfernen")) }, { menu = false; hc.removeImage() })
                    DropdownMenuItem({ Text(tr("Maße anzeigen")) }, { hc.toggleDims() }, trailingIcon = { if (st.showDims) Icon(Icons.Filled.Check, null) })
                    DropdownMenuItem({ Text(tr("Farbkarte anzeigen")) }, { hc.toggleHeat() }, trailingIcon = { if (st.showHeat) Icon(Icons.Filled.Check, null) })
                    DropdownMenuItem({ Text(tr("Als Bild teilen")) }, { menu = false; hc.exportPng(ctx)?.let { Share.file(ctx, it, "image/png", tr("WLAN-Karte")) } })
                    DropdownMenuItem({ Text(tr("Umbenennen")) }, { menu = false; dialog = Dlg.Rename })
                    DropdownMenuItem({ Text(tr("Alle Messpunkte löschen"), color = C.bad) }, { menu = false; dialog = Dlg.ClearPoints })
                    DropdownMenuItem({ Text(tr("Alle Wände löschen"), color = C.bad) }, { menu = false; dialog = Dlg.ClearWalls })
                }
            }
        }

        // tools
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val tools = listOf(Tool.ROOM to Icons.Outlined.CropSquare, Tool.WALL to Icons.Outlined.Timeline, Tool.DOOR to Icons.Outlined.DoorFront,
                Tool.EDIT to Icons.Outlined.OpenWith, Tool.MEASURE to Icons.Outlined.WifiFind, Tool.SCALE to Icons.Outlined.Straighten, Tool.IMAGE to Icons.Outlined.Image)
            for ((t, icon) in tools) ToolButton(icon, tr(t.label), st.tool == t) { hc.setTool(t) }
        }

        // options of the tool
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            when (st.tool) {
                Tool.ROOM, Tool.WALL -> {
                    if (st.tool == Tool.ROOM) OutlinedButton({
                        // typed room: placed right of the existing plan so it shares a wall
                        val b = HeatmapMath.bounds(plan, withImage = false)
                        dialog = if (b == null) Dlg.RoomSize(0f, 0f) else Dlg.RoomSize(b.maxX, b.minY)
                    }) { Text(tr("Maße eingeben")) }
                    if (st.tool == Tool.WALL && st.chain != null) {
                        Button({ dialog = Dlg.WallBy }) { Text(tr("Länge eingeben")) }
                        OutlinedButton({ hc.setChain(null) }) { Text(tr("Fertig")) }
                    }
                    for (m in Material.drawable) Chip("${tr(m.label)} ${m.db.toInt()} dB", st.mat == m) { hc.setMaterial(m) }
                }
                Tool.MEASURE -> {
                    Chip(tr("Farbkarte"), st.showHeat) { hc.toggleHeat() }
                    Text(st.live?.let { tr("Jetzt: {0} dBm · {1}", it, st.liveSsid) } ?: tr("Nicht mit WLAN verbunden"),
                        color = st.live?.let { C.signal(it) } ?: C.bad, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Tool.IMAGE -> if (plan.image == null) {
                    OutlinedButton(pickImage) { Text(tr("Bild wählen")) }
                    OutlinedButton(takePhoto) { Text(tr("Foto aufnehmen")) }
                } else {
                    TextButton(pickImage) { Text(tr("Anderes Bild")) }
                    Text(tr("Deckkraft"), color = C.dim, fontSize = 12.sp)
                    for (a in listOf(0.25f, 0.5f, 0.75f, 1f)) Chip("${(a * 100).toInt()} %", abs((plan.image?.alpha ?: 0f) - a) < 0.01f) { hc.setImageAlpha(a) }
                    TextButton({ hc.removeImage() }) { Text(tr("Entfernen"), color = C.bad) }
                }
                else -> {}
            }
        }
        Text(toolHint(st), color = C.dim, fontSize = 12.sp, lineHeight = 15.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
        if (st.measuring) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.accent, trackColor = C.line)

        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().onSizeChanged { canvasSize = it }) {
            PlanCanvas(hc, st, plan, viewS, onLength = { dialog = Dlg.Length(it) }, onRoomAt = { dialog = Dlg.RoomSize(it.x, it.y) }) { len, a -> dialog = Dlg.Scale(len, a) }
            SmallFloatingActionButton({ viewS.value = fit(HeatmapMath.bounds(plan), canvasSize.width.toFloat(), canvasSize.height.toFloat()) },
                Modifier.align(Alignment.BottomEnd).padding(10.dp), containerColor = C.card, contentColor = C.text) {
                Icon(Icons.Outlined.FitScreen, tr("Ganzen Plan zeigen"))
            }
        }
        BottomPanel(hc, st, plan) { dialog = Dlg.Length(st.sel.wall) }
    }

    when (val d = dialog) {
        Dlg.Rename -> TextDialog(tr("Plan umbenennen"), plan.name, { dialog = null }) { if (hc.rename(it)) dialog = null }
        is Dlg.Length -> {
            val w = plan.walls.getOrNull(d.i)
            if (w != null) {
                LaunchedEffect(d.i) { hc.select(Sel(wall = d.i)) }   // highlight the wall while typing
                val endFirst = HeatmapMath.endIsRightOrDown(w)
                val horiz = abs(w.x2 - w.x1) >= abs(w.y2 - w.y1)
                val near = if (horiz) tr("links") else tr("oben"); val far = if (horiz) tr("rechts") else tr("unten")
                NumberDialog(if (w.mat == Material.DOOR) tr("Breite der Tür") else tr("Länge der Wand"),
                    tr("Die Wand wird nach {0} verlängert oder gekürzt, angeschlossene Wände ziehen mit, rechte Winkel bleiben.", far), w.len, { dialog = null },
                    option = tr("Stattdessen nach {0} ändern", near)) { len, other ->
                    hc.setWallLength(d.i, len, moveStart = endFirst == other); dialog = null
                }
            }
        }
        is Dlg.RoomSize -> RoomDialog({ dialog = null }) { w, h -> hc.addRoomSized(d.x, d.y, w, h); dialog = null
            viewS.value = fit(HeatmapMath.bounds(hc.state.value.plan ?: plan), canvasSize.width.toFloat(), canvasSize.height.toFloat()) }
        Dlg.WallBy -> WallDialog({ dialog = null }) { len, deg -> hc.addWallBy(len, deg); dialog = null }
        is Dlg.Scale -> NumberDialog(tr("Wie lang ist diese Strecke wirklich?"),
            tr("Gezeichnet: {0}. Der ganze Plan (Wände, Messpunkte, Bild) wird auf die echte Länge umgerechnet.", HeatmapMath.meters(d.drawn)), null, { dialog = null },
            option = if (plan.image != null && plan.walls.isNotEmpty()) tr("Nur das Bild anpassen (Wände stimmen schon)") else null) { len, imageOnly ->
            hc.calibrate(d.drawn, len, imageOnly, d.a.x, d.a.y); dialog = null
            // show the whole rescaled plan
            viewS.value = fit(HeatmapMath.bounds(hc.state.value.plan ?: plan), canvasSize.width.toFloat(), canvasSize.height.toFloat())
        }
        Dlg.ClearPoints -> Confirm(tr("Alle Messpunkte löschen?"), { dialog = null }) { hc.clearPoints(); dialog = null }
        Dlg.ClearWalls -> Confirm(tr("Alle Wände löschen?"), { dialog = null }) { hc.clearWalls(); dialog = null }
        null -> {}
    }
}

private fun toolHint(st: HeatmapController.State): String = when (st.tool) {
    Tool.ROOM -> tr("Diagonal ziehen = Raum. Oder antippen und Maße eintippen. Maßzahl antippen = Länge ändern.")
    Tool.WALL -> if (st.chain != null) tr("Nächste Ecke antippen oder „Länge eingeben“. „Fertig“ beendet den Zug.")
        else tr("Ziehen = eine Wand. Oder Startpunkt antippen, dann Ecke für Ecke oder mit Längen weiter. Maßzahl antippen = Länge ändern.")
    Tool.DOOR -> tr("Auf eine Wand tippen, um dort eine Tür (0,90 m) einzusetzen.")
    Tool.EDIT -> tr("Maßzahl antippen = Länge eingeben. Wand antippen = Material, Löschen. Ecken ziehen = verschieben. Ausgewählte Wand ziehen = verschieben.")
    Tool.MEASURE -> tr("1. Auf den Plan tippen, wo du stehst. 2. „Hier messen“ drücken. Messpunkt antippen = Details, neu messen.")
    Tool.SCALE -> tr("Linie über eine Strecke ziehen, deren Länge du kennst, dann die echte Länge eingeben.")
    Tool.IMAGE -> if (st.plan?.image == null) tr("Optional: ein Bild als Hintergrund (Grundriss, Foto vom Fluchtplan). Danach mit „Maßstab“ die Länge festlegen.")
        else tr("Ein Finger verschiebt das Bild, zwei Finger vergrößern oder verkleinern es.")
}

@Composable
private fun ToolButton(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(10.dp)).background(if (selected) C.accent.copy(alpha = 0.18f) else Color.Transparent)
        .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, tint = if (selected) C.accent else C.dim, modifier = Modifier.size(24.dp))
        Text(label, color = if (selected) C.accent else C.dim, fontSize = 11.sp, maxLines = 1)
    }
}

// ---- canvas ----------------------------------------------------------------------------------

private class Paints(d: Float) {
    val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; textSize = 13 * d; isFakeBoldText = true; setShadowLayer(3f, 0f, 0f, android.graphics.Color.BLACK) }
    val dim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD5DEE8.toInt(); textSize = 11 * d; textAlign = Paint.Align.CENTER; setShadowLayer(3f, 0f, 0f, android.graphics.Color.BLACK) }
    val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; textSize = 12 * d; isFakeBoldText = true; textAlign = Paint.Align.CENTER }
    val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2EC4B6.toInt(); textSize = 15 * d; isFakeBoldText = true; textAlign = Paint.Align.CENTER; setShadowLayer(4f, 0f, 0f, android.graphics.Color.BLACK) }
}

@Composable
private fun PlanCanvas(hc: HeatmapController, st: HeatmapController.State, plan: FloorPlan, viewS: MutableState<View?>,
                       onLength: (Int) -> Unit, onRoomAt: (Offset) -> Unit, onScaleLine: (Float, Offset) -> Unit) {
    val d = LocalDensity.current.density
    val tolPx = 26 * d
    val paints = remember(d) { Paints(d) }
    var g by remember { mutableStateOf<G?>(null) }
    var finger by remember { mutableStateOf<Offset?>(null) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    // colour map, computed in the background (debounced while dragging)
    var heat by remember { mutableStateOf<Pair<HeatGrid, ImageBitmap>?>(null) }
    LaunchedEffect(plan.points, plan.walls, st.showHeat) {
        if (!st.showHeat || plan.points.isEmpty()) { heat = null; return@LaunchedEffect }
        delay(120)
        heat = withContext(Dispatchers.Default) {
            HeatmapMath.grid(plan)?.let { gr ->
                val b = Bitmap.createBitmap(gr.cols, gr.rows, Bitmap.Config.ARGB_8888)
                b.setPixels(IntArray(gr.cols * gr.rows) { gr.v[it]?.let { v -> HeatmapMath.color(v, 0xB0) } ?: 0 }, 0, gr.cols, 0, 0, gr.cols, gr.rows)
                gr to b.asImageBitmap()
            }
        }
    }
    var bg by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(plan.image?.file) {
        bg = plan.image?.let { img -> withContext(Dispatchers.IO) { BitmapFactory.decodeFile(hc.imageFile(img).path)?.asImageBitmap() } }
    }

    // ---- gesture handling (reads the controller's live state, not the composed snapshot) ----
    fun cur() = hc.state.value
    fun snapAt(p: Offset, from: Offset?, walls: List<Wall>) = viewS.value!!.let { v ->
        val m = v.toM(p)
        HeatmapMath.snapPoint(m.x, m.y, walls, tolPx / v.s, step(v.s), from?.let { it.x to it.y })
    }
    fun touches(w: Wall, c: Offset) = hypot(w.x1 - c.x, w.y1 - c.y) < HeatmapMath.EPS || hypot(w.x2 - c.x, w.y2 - c.y) < HeatmapMath.EPS

    fun dragStart(p: Offset) {
        val s = cur(); val pl = s.plan ?: return; val v = viewS.value ?: return
        val m = v.toM(p); val tol = tolPx / v.s
        g = when (s.tool) {
            Tool.ROOM -> snapAt(p, null, pl.walls).let { G.Room(Offset(it.x, it.y), Offset(it.x, it.y)) }
            Tool.WALL -> {
                val c = s.chain?.let { Offset(it.first, it.second) }?.takeIf { (v.at(it.x, it.y) - p).getDistance() < tolPx }
                val a = c ?: snapAt(p, null, pl.walls).let { Offset(it.x, it.y) }
                G.Line(a, a, SnapKind.FREE)
            }
            Tool.SCALE -> { val a = HeatmapMath.nearestCorner(pl.walls, m.x, m.y, tol)?.let { Offset(it.first, it.second) } ?: m; G.Scale(a, a) }
            Tool.EDIT -> {
                val corner = HeatmapMath.nearestCorner(pl.walls, m.x, m.y, tol)
                val sp = s.sel.point; val sw = s.sel.wall
                when {
                    sp in pl.points.indices && hypot(pl.points[sp].x - m.x, pl.points[sp].y - m.y) < tol * 1.3f -> { hc.beginEdit(); G.MovePoint(sp) }
                    corner != null -> { hc.beginEdit(); G.Corner(Offset(corner.first, corner.second), Offset(corner.first, corner.second)) }
                    sw in pl.walls.indices && HeatmapMath.distance(m.x, m.y, pl.walls[sw]) < tol -> { hc.beginEdit(); G.MoveWall(sw, m) }
                    else -> G.Pan
                }
            }
            Tool.IMAGE -> if (pl.image != null) { hc.beginEdit(); G.MoveImage(m) } else G.Pan
            Tool.MEASURE -> s.target?.takeIf { !s.measuring && (v.at(it.first, it.second) - p).getDistance() < tolPx * 1.5f }?.let { G.MoveTarget } ?: G.Pan
            else -> G.Pan
        }
        finger = p
    }

    fun drag(p: Offset, delta: Offset) {
        val pl = cur().plan ?: return; val v = viewS.value ?: return
        val base = hc.editBase
        finger = p
        when (val c = g) {
            G.Pan -> viewS.value = v.copy(ox = v.ox + delta.x, oy = v.oy + delta.y)
            G.MoveTarget -> { val m = v.toM(p); hc.setTarget(m.x to m.y) }
            is G.Room -> { val e = snapAt(p, null, pl.walls); g = c.copy(b = Offset(e.x, e.y)) }
            is G.Line -> { val e = snapAt(p, c.a, pl.walls); g = c.copy(b = Offset(e.x, e.y), kind = e.kind) }
            is G.Scale -> { val m = v.toM(p); g = c.copy(b = HeatmapMath.nearestCorner(pl.walls, m.x, m.y, tolPx / v.s)?.let { Offset(it.first, it.second) } ?: m) }
            is G.Corner -> if (base != null) {
                val e = snapAt(p, null, base.walls.filterNot { touches(it, c.from) })
                g = c.copy(to = Offset(e.x, e.y))
                hc.preview(base.copy(walls = HeatmapMath.moveCorner(base.walls, c.from.x, c.from.y, e.x, e.y)))
            }
            is G.MoveWall -> if (base != null) {
                val m = v.toM(p); val q = step(v.s)
                val dx = ((m.x - c.start.x) / q).roundToInt() * q; val dy = ((m.y - c.start.y) / q).roundToInt() * q
                hc.preview(base.copy(walls = HeatmapMath.moveWall(base.walls, c.i, dx, dy)))
            }
            is G.MovePoint -> if (base != null) {
                val m = v.toM(p)
                hc.preview(base.copy(points = base.points.mapIndexed { j, o -> if (j == c.i) o.copy(x = m.x, y = m.y) else o }))
            }
            is G.MoveImage -> if (base != null) {
                val img = base.image; val m = v.toM(p)
                if (img != null) hc.preview(base.copy(image = img.copy(x = img.x + m.x - c.start.x, y = img.y + m.y - c.start.y)))
            }
            null -> {}
        }
    }

    fun dragEnd() {
        when (val c = g) {
            is G.Room -> if (abs(c.b.x - c.a.x) >= 0.3f && abs(c.b.y - c.a.y) >= 0.3f) hc.addRoom(c.a.x, c.a.y, c.b.x, c.b.y)
                else hc.hint(tr("Zu klein – diagonal über die ganze Raumfläche ziehen."))
            is G.Line -> if (hc.addWall(c.a.x, c.a.y, c.b.x, c.b.y)) hc.setChain(if (c.kind == SnapKind.CORNER) null else c.b.x to c.b.y)
            is G.Scale -> { val len = hypot(c.b.x - c.a.x, c.b.y - c.a.y); if (len > 0.05f) onScaleLine(len, c.a) }
            is G.Corner, is G.MoveWall, is G.MovePoint, is G.MoveImage -> hc.endEdit()
            else -> {}
        }
        g = null; finger = null
    }

    fun cancelSingle() { if (hc.editBase != null) hc.cancelEdit(); g = null; finger = null }

    fun tap(p: Offset) {
        val s = cur(); val pl = s.plan ?: return; val v = viewS.value ?: return
        val m = v.toM(p); val tol = tolPx / v.s
        // a tap on a dimension label edits that length directly (in every drawing tool)
        if (s.tool != Tool.MEASURE && s.tool != Tool.IMAGE && s.chain == null) {
            val hit = dimLabels(v, pl, s, paints, d).filter { it.rect.inflate(8 * d).contains(p) }
                .minByOrNull { (it.rect.center - p).getDistance() }
            if (hit != null) { onLength(hit.i); return }
        }
        when (s.tool) {
            Tool.ROOM -> snapAt(p, null, pl.walls).let { onRoomAt(Offset(it.x, it.y)) }
            Tool.WALL -> {
                val from = s.chain
                val e = snapAt(p, from?.let { Offset(it.first, it.second) }, pl.walls)
                if (from == null) { hc.setChain(e.x to e.y); hc.hint(tr("Startpunkt gesetzt – jetzt die nächste Ecke antippen.")) }
                else if (hc.addWall(from.first, from.second, e.x, e.y)) hc.setChain(if (e.kind == SnapKind.CORNER) null else e.x to e.y)
            }
            Tool.DOOR -> {
                val i = HeatmapMath.nearestWall(pl.walls, m.x, m.y, tol)
                if (i >= 0) hc.addDoor(i, m.x, m.y) else hc.hint(tr("Genauer auf eine Wand tippen."))
            }
            Tool.EDIT -> {
                val j = HeatmapMath.nearestPoint(pl.points, m.x, m.y, tol)
                val i = if (j < 0) HeatmapMath.nearestWall(pl.walls, m.x, m.y, tol) else -1
                hc.select(Sel(wall = i, point = j))
            }
            Tool.MEASURE -> if (!s.measuring) {
                // tap = choose the spot (or an existing point); measuring starts only with the button
                val j = HeatmapMath.nearestPoint(pl.points, m.x, m.y, tol * 0.8f)
                if (j >= 0) { hc.setTarget(null); hc.select(Sel(point = j)) } else hc.setTarget(m.x to m.y)
            }
            else -> {}
        }
    }

    fun transform(centroid: Offset, pan: Offset, zoom: Float) {
        val s = cur(); val v = viewS.value ?: return
        val pl = s.plan
        val img = pl?.image
        if (s.tool == Tool.IMAGE && img != null) {
            if (hc.editBase == null) hc.beginEdit()
            val cm = v.toM(centroid)
            val w = (img.w * zoom).coerceIn(1f, 1000f); val k = w / img.w
            hc.preview(pl.copy(image = img.copy(x = cm.x + (img.x - cm.x) * k + pan.x / v.s, y = cm.y + (img.y - cm.y) * k + pan.y / v.s, w = w)))
        } else {
            val ns = (v.s * zoom).coerceIn(MIN_S, MAX_S); val k = ns / v.s
            viewS.value = View(ns, centroid.x - (centroid.x - v.ox) * k + pan.x, centroid.y - (centroid.y - v.oy) * k + pan.y)
        }
    }

    Canvas(Modifier.fillMaxSize().onSizeChanged {
            size = it
            if (viewS.value == null && it.width > 0) viewS.value = fit(HeatmapMath.bounds(plan), it.width.toFloat(), it.height.toFloat())
        }
        .pointerInput(viewS) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val start = down.position
                var mode = 0          // 0 = undecided (tap), 1 = one-finger drag, 2 = two fingers
                var last = start
                while (true) {
                    val ev = awaitPointerEvent()
                    val pressed = ev.changes.filter { it.pressed }
                    if (pressed.size >= 2) {
                        if (mode == 1) cancelSingle()
                        mode = 2
                        transform(ev.calculateCentroid(useCurrent = true), ev.calculatePan(), ev.calculateZoom())
                        ev.changes.forEach { it.consume() }
                    } else if (pressed.size == 1 && mode != 2) {
                        val pos = pressed[0].position
                        if (mode == 0 && (pos - start).getDistance() > viewConfiguration.touchSlop) { mode = 1; dragStart(start); last = start }
                        if (mode == 1) { drag(pos, pos - last); last = pos }
                        pressed[0].consume()
                    }
                    if (pressed.isEmpty()) {
                        when (mode) { 0 -> tap(start); 1 -> dragEnd(); 2 -> if (hc.editBase != null) hc.endEdit() }
                        break
                    }
                }
            }
        }) {
        val v = viewS.value ?: return@Canvas
        scene(v, plan, st, bg, heat, paints, d)
        g?.let { preview(v, it, paints, d) }
        scaleBar(v, paints, d)

        // magnifier while placing a point: the finger hides what is under it
        val gg = g; val f = finger
        val focus = when (gg) { is G.Room -> gg.b; is G.Line -> gg.b; is G.Scale -> gg.b; is G.Corner -> gg.to; G.MoveTarget -> st.target?.let { Offset(it.first, it.second) }; else -> null }
        if (gg != null && f != null && focus != null) {
            val r = 58 * d; val margin = 10 * d
            val left = !(f.x < this.size.width / 2 && f.y < 2 * r + 4 * margin)
            val c = Offset(if (left) margin + r else this.size.width - margin - r, margin + r)
            val zs = v.s * 2.5f
            val zv = View(zs, c.x - focus.x * zs, c.y - focus.y * zs)
            clipPath(Path().apply { addOval(Rect(c, r)) }) {
                scene(zv, plan, st, bg, heat, paints, d)
                preview(zv, gg, paints, d)
            }
            drawCircle(C.accent, r, c, style = Stroke(2 * d))
            drawLine(C.accent.copy(alpha = 0.7f), c - Offset(10 * d, 0f), c + Offset(10 * d, 0f), 1.2f * d)
            drawLine(C.accent.copy(alpha = 0.7f), c - Offset(0f, 10 * d), c + Offset(0f, 10 * d), 1.2f * d)
        }
    }
}

private fun DrawScope.scene(v: View, plan: FloorPlan, st: HeatmapController.State, bg: ImageBitmap?, heat: Pair<HeatGrid, ImageBitmap>?, pt: Paints, d: Float) {
    drawRect(Color(0xFF12171E))
    // grid: fine lines and every metre (or 5/10 m when zoomed out) a stronger one
    val minor = listOf(0.1f, 0.25f, 0.5f, 1f, 2f, 5f, 10f, 25f, 50f).firstOrNull { it * v.s >= 14 * d } ?: 100f
    val major = listOf(1f, 5f, 10f, 50f, 100f, 500f).first { it >= minor * 2 - 0.001f && it * v.s >= 50 * d }
    fun lines(from: Float, to: Float, vertical: Boolean) {
        var k = floor(from / minor).toInt()
        val end = ceil(to / minor).toInt()
        while (k <= end) {
            val m = k * minor
            val isMajor = abs(m / major - (m / major).roundToInt()) < 1e-3
            val col = if (isMajor) C.line.copy(alpha = 0.7f) else C.line.copy(alpha = 0.28f)
            if (vertical) drawLine(col, Offset(v.px(m), 0f), Offset(v.px(m), size.height), if (isMajor) 1.2f * d else 1f)
            else drawLine(col, Offset(0f, v.py(m)), Offset(size.width, v.py(m)), if (isMajor) 1.2f * d else 1f)
            k++
        }
    }
    lines(-v.ox / v.s, (size.width - v.ox) / v.s, true)
    lines(-v.oy / v.s, (size.height - v.oy) / v.s, false)

    plan.image?.let { img ->
        if (bg != null) drawImage(bg, IntOffset.Zero, IntSize(bg.width, bg.height),
            IntOffset(v.px(img.x).roundToInt(), v.py(img.y).roundToInt()), IntSize((img.w * v.s).roundToInt().coerceAtLeast(1), (img.h * v.s).roundToInt().coerceAtLeast(1)),
            alpha = img.alpha, filterQuality = FilterQuality.Low)
    }
    if (st.showHeat) heat?.let { (gr, bmp) ->
        drawImage(bmp, IntOffset.Zero, IntSize(gr.cols, gr.rows), IntOffset(v.px(gr.x0).roundToInt(), v.py(gr.y0).roundToInt()),
            IntSize((gr.cols * gr.cell * v.s).roundToInt().coerceAtLeast(1), (gr.rows * gr.cell * v.s).roundToInt().coerceAtLeast(1)), filterQuality = FilterQuality.Low)
    }

    val nc = drawContext.canvas.nativeCanvas
    plan.walls.forEachIndexed { i, w ->
        val a = v.at(w.x1, w.y1); val b = v.at(w.x2, w.y2)
        val width = w.mat.widthPx * 0.65f * d
        if (st.sel.wall == i) drawLine(C.accent.copy(alpha = 0.45f), a, b, width + 10 * d, cap = StrokeCap.Round)
        if (w.mat == Material.DOOR) {
            drawLine(Color(w.mat.argb), a, b, 2.5f * d, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6 * d, 4 * d)))
            // door leaf: a quarter circle from the hinge
            val r = (b - a).getDistance()
            if (r > 12 * d) {
                val ang = Math.toDegrees(kotlin.math.atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())).toFloat()
                drawArc(Color(w.mat.argb).copy(alpha = 0.6f), ang, 90f, true, a - Offset(r, r), Size(2 * r, 2 * r), style = Stroke(1.2f * d))
            }
        } else drawLine(Color(w.mat.argb), a, b, width, cap = StrokeCap.Round)
    }
    // dimension labels as tappable pills
    for (l in dimLabels(v, plan, st, pt, d)) {
        val sel = st.sel.wall == l.i
        val r = l.rect; val rad = androidx.compose.ui.geometry.CornerRadius(r.height / 2)
        drawRoundRect(if (sel) C.accent else Color(0xE6202A36), r.topLeft, r.size, rad)
        drawRoundRect(if (sel) C.accent else C.accent.copy(alpha = 0.55f), r.topLeft, r.size, rad, style = Stroke(1.2f * d))
        pt.pill.color = if (sel) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        nc.drawText(l.text, r.center.x, r.center.y + pt.pill.textSize * 0.36f, pt.pill)
    }
    if (st.tool == Tool.EDIT) for (w in plan.walls) for (c in listOf(v.at(w.x1, w.y1), v.at(w.x2, w.y2))) {
        drawCircle(Color.Black, 5 * d, c); drawCircle(Color.White, 3.5f * d, c)
    }
    plan.points.forEachIndexed { i, m ->
        val o = v.at(m.x, m.y)
        if (st.sel.point == i) drawCircle(C.accent, 15 * d, o, style = Stroke(3 * d))
        drawCircle(Color.Black, 8 * d, o)
        drawCircle(Color(HeatmapMath.color(m.rssi.toFloat(), 0xFF)), 6.5f * d, o)
        nc.drawText("${m.rssi}", o.x + 10 * d, o.y - 7 * d, pt.label)
    }
    if (st.measureAt == null) st.target?.let { (x, y) ->
        val o = v.at(x, y)
        drawCircle(C.accent.copy(alpha = 0.18f), 22 * d, o)
        drawCircle(C.accent, 22 * d, o, style = Stroke(2.5f * d))
        drawLine(C.accent, o - Offset(30 * d, 0f), o - Offset(10 * d, 0f), 2 * d); drawLine(C.accent, o + Offset(10 * d, 0f), o + Offset(30 * d, 0f), 2 * d)
        drawLine(C.accent, o - Offset(0f, 30 * d), o - Offset(0f, 10 * d), 2 * d); drawLine(C.accent, o + Offset(0f, 10 * d), o + Offset(0f, 30 * d), 2 * d)
        drawCircle(C.accent, 4 * d, o)
    }
    st.measureAt?.let { (x, y) ->
        val o = v.at(x, y)
        drawCircle(C.accent, 16 * d, o, style = Stroke(3 * d, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5 * d, 4 * d))))
        drawCircle(C.accent, 4 * d, o)
    }
    st.chain?.let { (x, y) ->
        val o = v.at(x, y)
        drawCircle(C.accent.copy(alpha = 0.3f), 14 * d, o); drawCircle(C.accent, 5 * d, o)
    }
}

private class DimLabel(val i: Int, val rect: Rect, val text: String)

/** Where the length labels of the walls go (inside a room drawn clockwise); the same list is used for drawing and tapping. */
private fun dimLabels(v: View, plan: FloorPlan, st: HeatmapController.State, pt: Paints, d: Float): List<DimLabel> {
    val out = ArrayList<DimLabel>()
    plan.walls.forEachIndexed { i, w ->
        val a = v.at(w.x1, w.y1); val b = v.at(w.x2, w.y2)
        val px = (b - a).getDistance()
        if (px < 1f) return@forEachIndexed
        if (!((st.showDims && w.mat != Material.DOOR && px > 46 * d) || st.sel.wall == i)) return@forEachIndexed
        val text = HeatmapMath.meters(w.len)
        val tw = pt.pill.measureText(text) + 12 * d; val th = 20 * d
        val mid = (a + b) / 2f
        val nx = -(b.y - a.y) / px; val ny = (b.x - a.x) / px
        // distance from the wall so the pill does not cover it, whatever the angle
        val off = abs(nx) * (tw / 2 + 5 * d) + abs(ny) * (th / 2 + 5 * d)
        val c = Offset(mid.x + nx * off, mid.y + ny * off)
        out += DimLabel(i, Rect(c.x - tw / 2, c.y - th / 2, c.x + tw / 2, c.y + th / 2), text)
    }
    return out
}

private fun DrawScope.preview(v: View, g: G, pt: Paints, d: Float) {
    val nc = drawContext.canvas.nativeCanvas
    fun marker(o: Offset, kind: SnapKind) {
        val col = when (kind) { SnapKind.CORNER -> C.good; SnapKind.WALL -> C.warm; SnapKind.AXIS -> C.accent; else -> C.text }
        drawCircle(col, 7 * d, o, style = Stroke(2.5f * d)); drawCircle(col, 2.5f * d, o)
    }
    when (g) {
        is G.Room -> {
            val a = v.at(min(g.a.x, g.b.x), min(g.a.y, g.b.y)); val b = v.at(max(g.a.x, g.b.x), max(g.a.y, g.b.y))
            drawRect(C.accent.copy(alpha = 0.12f), a, Size(b.x - a.x, b.y - a.y))
            drawRect(C.accent, a, Size(b.x - a.x, b.y - a.y), style = Stroke(3 * d))
            val w = abs(g.b.x - g.a.x); val h = abs(g.b.y - g.a.y)
            val c = (a + b) / 2f
            nc.drawText("${HeatmapMath.meters(w)} × ${HeatmapMath.meters(h)}", c.x, c.y, pt.big)
            nc.drawText(String.format(Locale.GERMANY, "%.1f m²", w * h), c.x, c.y + 16 * d, pt.dim)
            marker(v.at(g.b.x, g.b.y), SnapKind.FREE)
        }
        is G.Line -> {
            val a = v.at(g.a.x, g.a.y); val b = v.at(g.b.x, g.b.y)
            drawLine(C.accent, a, b, 4 * d, cap = StrokeCap.Round)
            val mid = (a + b) / 2f
            nc.drawText(HeatmapMath.meters(hypot(g.b.x - g.a.x, g.b.y - g.a.y)), mid.x, mid.y - 10 * d, pt.big)
            marker(b, g.kind)
        }
        is G.Scale -> {
            val a = v.at(g.a.x, g.a.y); val b = v.at(g.b.x, g.b.y)
            drawLine(C.warm, a, b, 3 * d, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8 * d, 5 * d)))
            drawCircle(C.warm, 5 * d, a); drawCircle(C.warm, 5 * d, b)
            val mid = (a + b) / 2f
            nc.drawText(HeatmapMath.meters(hypot(g.b.x - g.a.x, g.b.y - g.a.y)), mid.x, mid.y - 10 * d, pt.big)
        }
        is G.Corner -> marker(v.at(g.to.x, g.to.y), SnapKind.CORNER)
        else -> {}
    }
}

private fun DrawScope.scaleBar(v: View, pt: Paints, d: Float) {
    val len = listOf(0.5f, 1f, 2f, 5f, 10f, 20f, 50f, 100f, 200f).firstOrNull { it * v.s >= 50 * d } ?: return
    val x0 = 12 * d; val y = size.height - 16 * d; val x1 = x0 + len * v.s
    drawLine(Color.White, Offset(x0, y), Offset(x1, y), 2 * d)
    drawLine(Color.White, Offset(x0, y - 5 * d), Offset(x0, y + 1), 2 * d)
    drawLine(Color.White, Offset(x1, y - 5 * d), Offset(x1, y + 1), 2 * d)
    drawContext.canvas.nativeCanvas.drawText(if (len < 1) "50 cm" else "${len.toInt()} m", (x0 + x1) / 2, y - 6 * d, pt.dim)
}

// ---- bottom panel and dialogs ---------------------------------------------------------------

@Composable
private fun BottomPanel(hc: HeatmapController, st: HeatmapController.State, plan: FloorPlan, onLength: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(C.card).padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val w = plan.walls.getOrNull(st.sel.wall)
        val p = plan.points.getOrNull(st.sel.point)
        when {
            w != null -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text((if (w.mat == Material.DOOR) tr("Tür") else tr("Wand")) + " · " + HeatmapMath.meters(w.len) + " · " + tr("{0} dB Dämpfung", w.mat.db.toInt()),
                        Modifier.weight(1f), color = C.text, fontWeight = FontWeight.SemiBold)
                    IconButton({ hc.select(Sel()) }, Modifier.size(32.dp)) { Icon(Icons.Filled.Close, tr("Schließen"), tint = C.dim) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (m in Material.entries) Chip(tr(m.label), w.mat == m) { hc.setWallMaterial(m) }
                }
                ChipRow(spacing = 8.dp) {
                    OutlinedButton(onLength) { Text(tr("Länge eingeben")) }
                    OutlinedButton({ hc.deleteSelection() }) { Icon(Icons.Filled.Delete, null, tint = C.bad); Spacer(Modifier.width(4.dp)); Text(tr("Löschen"), color = C.bad) }
                }
            }
            p != null -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${p.rssi} dBm · ${tr(HeatmapMath.quality(p.rssi))}", Modifier.weight(1f), color = C.signal(p.rssi), fontWeight = FontWeight.SemiBold)
                    IconButton({ hc.select(Sel()) }, Modifier.size(32.dp)) { Icon(Icons.Filled.Close, tr("Schließen"), tint = C.dim) }
                }
                Text(tr("Min {0} / Max {1} dBm · {2} Messungen · {3}", p.min, p.max, p.samples, SimpleDateFormat("dd.MM. HH:mm", Locale.GERMANY).format(Date(p.time))),
                    color = C.dim, fontSize = 12.sp)
                if (p.ssid.isNotEmpty() || p.bssid.isNotEmpty()) Text(listOf(p.ssid, p.bssid).filter { it.isNotEmpty() }.joinToString(" · "), color = C.dim, fontSize = 12.sp, fontFamily = Mono)
                ChipRow(spacing = 8.dp) {
                    OutlinedButton({ hc.measure(p.x, p.y, st.sel.point) }, enabled = !st.measuring) { Text(tr("Neu messen")) }
                    OutlinedButton({ hc.deleteSelection() }) { Icon(Icons.Filled.Delete, null, tint = C.bad); Spacer(Modifier.width(4.dp)); Text(tr("Löschen"), color = C.bad) }
                }
            }
            st.tool == Tool.MEASURE && (st.target != null || st.measuring) -> {
                Text(st.live?.let { tr("Jetzt: {0} dBm · {1}", it, st.liveSsid) } ?: tr("Nicht mit WLAN verbunden"),
                    color = st.live?.let { C.signal(it) } ?: C.bad, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    // big measure button; the label shrinks instead of wrapping on narrow screens
                    Button({ hc.measureTarget() }, Modifier.weight(1f).heightIn(min = 52.dp), enabled = !st.measuring) {
                        Icon(Icons.Outlined.WifiFind, null); Spacer(Modifier.width(8.dp))
                        FitText(if (st.measuring) tr("Messe …") else tr("Hier messen"), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    }
                    // cancel as a compact icon button, so "Hier messen" keeps its room on small screens
                    if (!st.measuring) OutlinedIconButton({ hc.setTarget(null) }, Modifier.size(52.dp)) { Icon(Icons.Filled.Close, tr("Abbrechen"), tint = C.dim) }
                }
                Text(if (st.measuring) tr("Handy ruhig halten, etwa 2 Sekunden.") else tr("Stimmt der Punkt? Sonst nochmals antippen oder den Punkt ziehen."), color = C.dim, fontSize = 12.sp)
            }
            else -> {
                if (st.tool == Tool.MEASURE && st.msg.isEmpty()) Text(tr("Tippe auf die Stelle im Plan, an der du gerade stehst."), color = C.text, fontSize = 13.sp)
                if (plan.points.isNotEmpty() && st.showHeat) {
                    Canvas(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(3.dp))) {
                        drawRect(Brush.horizontalGradient((0..10).map { Color(HeatmapMath.color(-90f + it * 5f, 0xFF)) }), size = size)
                    }
                    Row {
                        Text("-90 " + tr("schwach"), color = C.dim, fontSize = 11.sp); Spacer(Modifier.weight(1f))
                        Text("-67", color = C.dim, fontSize = 11.sp); Spacer(Modifier.weight(1f))
                        Text(tr("sehr gut") + " -40 dBm", color = C.dim, fontSize = 11.sp)
                    }
                    Text(HeatmapMath.summary(plan), color = C.dim, fontSize = 11.sp)
                }
                if (st.msg.isNotEmpty()) Text(st.msg, color = C.accent, fontSize = 12.sp)
                else if (plan.walls.isEmpty() && plan.image == null) Text(tr("Tipp: Ohne Grundriss geht es auch – einfach messen. Wände machen die Farbkarte aber genauer."), color = C.dim, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun NumberDialog(title: String, text: String, initial: Float?, onDismiss: () -> Unit, option: String? = null, onOk: (Float, Boolean) -> Unit) {
    var opt by remember { mutableStateOf(false) }
    var f by remember { mutableStateOf(TextFieldValue("")) }
    val v = HeatmapMath.parseLength(f.text)
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text, color = C.dim, fontSize = 13.sp)
                LengthField(f, { f = it }, tr("Länge"), initial, isError = f.text.isNotEmpty() && v == null, focus = true) { v?.let { onOk(it, opt) } }
                if (option != null) LabeledToggle(option, opt, { opt = it }, checkbox = true, color = C.text)
            }
        },
        confirmButton = { TextButton({ v?.let { onOk(it, opt) } }, enabled = v != null) { Text("OK") } },
        dismissButton = { TextButton(onDismiss) { Text(tr("Abbrechen")) } })
}

/** Number field for metres: opens the keyboard right away with the old value selected, so typing replaces it. */
@Composable
private fun LengthField(f: TextFieldValue, onChange: (TextFieldValue) -> Unit, label: String, initial: Float?, isError: Boolean, focus: Boolean,
                        modifier: Modifier = Modifier, onDone: () -> Unit) {
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (f.text.isEmpty() && initial != null) {
            val t = String.format(Locale.GERMANY, "%.2f", initial)
            onChange(TextFieldValue(t, TextRange(0, t.length)))
        }
        if (focus) { delay(80); try { fr.requestFocus() } catch (_: Exception) {} }
    }
    OutlinedTextField(f, onChange, modifier.focusRequester(fr), singleLine = true, label = { Text(label) }, suffix = { Text("m") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }), isError = isError,
        supportingText = if (isError) ({ Text(tr("z. B. 4,5 oder 450 cm")) }) else null)
}

private var lastRoom = 4f to 3f

@Composable
private fun RoomDialog(onDismiss: () -> Unit, onOk: (Float, Float) -> Unit) {
    var fw by remember { mutableStateOf(TextFieldValue("")) }
    var fh by remember { mutableStateOf(TextFieldValue("")) }
    val w = HeatmapMath.parseLength(fw.text); val h = HeatmapMath.parseLength(fh.text)
    val ok = { if (w != null && h != null) { lastRoom = w to h; onOk(w, h) } }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(tr("Raum mit Maßen")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(tr("Breite (waagrecht) und Tiefe (senkrecht) eingeben. Die linke obere Ecke liegt dort, wo du getippt hast."), color = C.dim, fontSize = 13.sp)
                LengthField(fw, { fw = it }, tr("Breite"), lastRoom.first, fw.text.isNotEmpty() && w == null, focus = true) {}
                LengthField(fh, { fh = it }, tr("Tiefe"), lastRoom.second, fh.text.isNotEmpty() && h == null, focus = false) { ok() }
                if (w != null && h != null) Text(String.format(Locale.GERMANY, "%.1f m²", w * h), color = C.accent, fontWeight = FontWeight.SemiBold)
            }
        },
        confirmButton = { TextButton(ok, enabled = w != null && h != null) { Text(tr("Raum anlegen")) } },
        dismissButton = { TextButton(onDismiss) { Text(tr("Abbrechen")) } })
}

private var lastDir = 0f

@Composable
private fun WallDialog(onDismiss: () -> Unit, onOk: (Float, Float) -> Unit) {
    var f by remember { mutableStateOf(TextFieldValue("")) }
    var dir by remember { mutableFloatStateOf(lastDir) }
    val v = HeatmapMath.parseLength(f.text)
    val ok = { v?.let { lastDir = dir; onOk(it, dir) } }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(tr("Nächste Wand")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("Richtung wählen und Länge eingeben."), color = C.dim, fontSize = 13.sp)
                // compass of 8 directions (0° = right, 90° = down on the screen)
                val grid = listOf(listOf(225f, 270f, 315f), listOf(180f, null, 0f), listOf(135f, 90f, 45f))
                val arrow = mapOf(0f to "→", 45f to "↘", 90f to "↓", 135f to "↙", 180f to "←", 225f to "↖", 270f to "↑", 315f to "↗")
                Column(Modifier.align(Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (row in grid) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (a in row) Box(Modifier.size(46.dp).clip(RoundedCornerShape(8.dp))
                            .background(if (a != null && a == dir) C.accent else if (a != null) C.line.copy(alpha = 0.5f) else Color.Transparent)
                            .let { if (a != null) it.clickable { dir = a } else it }, contentAlignment = Alignment.Center) {
                            if (a != null) Text(arrow.getValue(a), fontSize = 22.sp, color = if (a == dir) Color.Black else C.text)
                            else Box(Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(C.accent))
                        }
                    }
                }
                LengthField(f, { f = it }, tr("Länge"), null, f.text.isNotEmpty() && v == null, focus = true) { ok() }
            }
        },
        confirmButton = { TextButton({ ok() }, enabled = v != null) { Text(tr("Wand zeichnen")) } },
        dismissButton = { TextButton(onDismiss) { Text(tr("Schließen")) } })
}

@Composable
private fun TextDialog(title: String, initial: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var s by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(s, { s = it }, singleLine = true) },
        confirmButton = { TextButton({ onOk(s) }, enabled = s.isNotBlank()) { Text("OK") } },
        dismissButton = { TextButton(onDismiss) { Text(tr("Abbrechen")) } })
}

@Composable
private fun Confirm(title: String, onDismiss: () -> Unit, onOk: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        confirmButton = { TextButton(onOk) { Text(tr("Löschen"), color = C.bad) } },
        dismissButton = { TextButton(onDismiss) { Text(tr("Abbrechen")) } })
}
