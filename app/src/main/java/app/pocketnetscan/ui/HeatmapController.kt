package app.pocketnetscan.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.net.wifi.WifiManager
import app.pocketnetscan.data.BgImage
import app.pocketnetscan.data.FloorPlan
import app.pocketnetscan.data.HeatmapMath
import app.pocketnetscan.data.Material
import app.pocketnetscan.data.Measurement
import app.pocketnetscan.data.PlanStore
import app.pocketnetscan.data.Wall
import app.pocketnetscan.tools.Share
import app.pocketnetscan.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/** State of the WLAN map: plans, the open plan with undo/redo, the tool, selection and measuring. */
class HeatmapController(ctx: Context) {
    private val app = ctx.applicationContext
    private val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
    val store = PlanStore(File(app.filesDir, "plans"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    enum class Tool(val label: String) { ROOM("Raum"), WALL("Wand"), DOOR("Tür"), EDIT("Bearbeiten"), MEASURE("Messen"), SCALE("Maßstab"), IMAGE("Bild") }

    /** Selected wall or measurement point (index), -1 = none. */
    data class Sel(val wall: Int = -1, val point: Int = -1)

    data class State(
        val plan: FloorPlan? = null, val tool: Tool = Tool.ROOM, val mat: Material = Material.BRICK, val sel: Sel = Sel(),
        val measuring: Boolean = false, val measureAt: Pair<Float, Float>? = null, val msg: String = "",
        val live: Int? = null, val liveSsid: String = "", val plans: List<FloorPlan> = emptyList(),
        val undo: List<FloorPlan> = emptyList(), val redo: List<FloorPlan> = emptyList(),
        val showHeat: Boolean = true, val showDims: Boolean = true, val chain: Pair<Float, Float>? = null,
        /** Spot chosen for the next measurement (Messen: tap first, then "Hier messen"). */
        val target: Pair<Float, Float>? = null,
    )

    private val _state = MutableStateFlow(State(plans = store.all()))
    val state: StateFlow<State> = _state

    /** Plan before a drag edit started (live preview while dragging, one undo step at the end). */
    var editBase: FloorPlan? = null
        private set

    init {
        // live value of the connected network (no scan throttling for the own connection)
        scope.launch {
            while (isActive) {
                @Suppress("DEPRECATION") val i = try { wifi.connectionInfo } catch (_: SecurityException) { null }
                val ok = i != null && i.rssi > -127 && i.networkId != -1
                _state.update { it.copy(live = if (ok) i!!.rssi else null, liveSsid = if (ok) i!!.ssid.removeSurrounding("\"").takeIf { s -> s != "<unknown ssid>" } ?: "" else "") }
                delay(700)
            }
        }
    }

    private fun commit(n: FloorPlan, sel: Sel = Sel(), msg: String? = null) {
        val p = _state.value.plan ?: return
        if (n == p) return
        _state.update { it.copy(plan = n, undo = (it.undo + p).takeLast(80), redo = emptyList(), sel = sel, msg = msg ?: it.msg) }
        store.save(n)
    }

    private fun msg(m: String) = _state.update { it.copy(msg = m) }

    // ---- plans ------------------------------------------------------------------------------

    fun newPlan(name: String): Boolean {
        val n = name.trim().ifEmpty { tr("Plan {0}", _state.value.plans.size + 1) }
        if (store.exists(n)) { msg(tr("Ein Plan mit diesem Namen existiert schon.")); return false }
        val p = FloorPlan(n)
        store.save(p)
        _state.update { it.copy(plan = p, undo = emptyList(), redo = emptyList(), plans = store.all(), tool = Tool.ROOM, sel = Sel(), chain = null,
            msg = tr("Ziehe mit dem Finger diagonal, um einen Raum zu zeichnen.")) }
        return true
    }

    fun open(name: String) {
        store.load(name)?.let { p ->
            _state.update { it.copy(plan = p, undo = emptyList(), redo = emptyList(), sel = Sel(), chain = null, target = null, msg = "",
                tool = if (p.walls.isEmpty() && p.image == null) Tool.ROOM else if (p.points.isEmpty()) it.tool else Tool.MEASURE) }
        }
    }

    fun delete(name: String) { store.delete(name); _state.update { it.copy(plans = store.all(), plan = if (it.plan?.name == name) null else it.plan) } }
    fun close() { _state.update { it.copy(plan = null, plans = store.all(), sel = Sel(), chain = null, target = null, msg = "") } }

    fun rename(new: String): Boolean {
        val p = _state.value.plan ?: return false
        val n = new.trim()
        if (n.isEmpty() || n == p.name) return false
        if (!store.rename(p.name, n)) { msg(tr("Ein Plan mit diesem Namen existiert schon.")); return false }
        _state.update { it.copy(plan = p.copy(name = n), undo = it.undo.map { u -> u.copy(name = n) }, redo = it.redo.map { r -> r.copy(name = n) }) }
        return true
    }

    // ---- tools and view options -------------------------------------------------------------

    fun setTool(t: Tool) = _state.update {
        it.copy(tool = t, sel = Sel(), chain = null, target = null, msg = when (t) {
            Tool.SCALE -> tr("Ziehe eine Linie über eine Strecke, deren Länge du kennst (z. B. eine Wand oder Tür).")
            else -> ""
        })
    }

    fun setMaterial(m: Material) = _state.update { it.copy(mat = m) }
    fun toggleHeat() = _state.update { it.copy(showHeat = !it.showHeat) }
    fun toggleDims() = _state.update { it.copy(showDims = !it.showDims) }
    fun select(s: Sel) = _state.update { it.copy(sel = s) }
    fun setChain(c: Pair<Float, Float>?) = _state.update { it.copy(chain = c) }
    fun setTarget(t: Pair<Float, Float>?) = _state.update { it.copy(target = t, sel = if (t != null) Sel() else it.sel, msg = "") }
    /** Measures at the chosen spot. */
    fun measureTarget() { _state.value.target?.let { (x, y) -> measure(x, y) } }
    fun hint(m: String) = msg(m)

    fun undo() {
        val s = _state.value; val p = s.plan ?: return
        val u = s.undo.lastOrNull() ?: return
        store.save(u)
        _state.update { it.copy(plan = u, undo = it.undo.dropLast(1), redo = it.redo + p, sel = Sel(), chain = null) }
    }

    fun redo() {
        val s = _state.value; val p = s.plan ?: return
        val r = s.redo.lastOrNull() ?: return
        store.save(r)
        _state.update { it.copy(plan = r, redo = it.redo.dropLast(1), undo = it.undo + p, sel = Sel(), chain = null) }
    }

    // ---- live drag edits --------------------------------------------------------------------

    fun beginEdit() { editBase = _state.value.plan }
    fun preview(n: FloorPlan) { if (editBase != null) _state.update { it.copy(plan = n) } }
    fun endEdit() {
        val b = editBase ?: return
        editBase = null
        val n = _state.value.plan ?: return
        if (n != b) {
            _state.update { it.copy(undo = (it.undo + b).takeLast(80), redo = emptyList()) }
            store.save(n)
        }
    }
    fun cancelEdit() { editBase?.let { b -> _state.update { it.copy(plan = b) } }; editBase = null }

    // ---- drawing ----------------------------------------------------------------------------

    fun addRoom(x1: Float, y1: Float, x2: Float, y2: Float) {
        val p = _state.value.plan ?: return
        val w = HeatmapMath.room(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2), _state.value.mat)
        commit(p.copy(walls = HeatmapMath.addWalls(p.walls, w)),
            msg = tr("Raum {0} × {1} hinzugefügt", HeatmapMath.meters(kotlin.math.abs(x2 - x1)), HeatmapMath.meters(kotlin.math.abs(y2 - y1))))
    }

    fun addWall(x1: Float, y1: Float, x2: Float, y2: Float): Boolean {
        val p = _state.value.plan ?: return false
        val w = Wall(x1, y1, x2, y2, _state.value.mat)
        if (w.len < 0.1f) return false
        commit(p.copy(walls = HeatmapMath.addWalls(p.walls, listOf(w))), msg = tr("Wand {0}", HeatmapMath.meters(w.len)))
        return true
    }

    fun addDoor(i: Int, x: Float, y: Float) {
        val p = _state.value.plan ?: return
        if (p.walls[i].mat == Material.DOOR) { msg(tr("Hier ist schon eine Tür. Zum Entfernen: Bearbeiten → Tür antippen → Löschen.")); return }
        commit(p.copy(walls = HeatmapMath.insertDoor(p.walls, i, x, y)), msg = tr("Tür eingesetzt (0,90 m)"))
    }

    fun setWallMaterial(m: Material) {
        val s = _state.value; val p = s.plan ?: return
        val i = s.sel.wall.takeIf { it in p.walls.indices } ?: return
        commit(p.copy(walls = p.walls.mapIndexed { j, w -> if (j == i) w.copy(mat = m) else w }), sel = s.sel)
        _state.update { it.copy(mat = if (m != Material.DOOR) m else it.mat) }
    }

    fun setWallLength(i: Int, len: Float, moveStart: Boolean = false) {
        val p = _state.value.plan ?: return
        if (i !in p.walls.indices) return
        commit(p.copy(walls = HeatmapMath.setLength(p.walls, i, len, moveStart)), sel = Sel(wall = i), msg = tr("Länge auf {0} gesetzt", HeatmapMath.meters(len)))
    }

    /** Room with typed dimensions; (x, y) is its top-left corner. */
    fun addRoomSized(x: Float, y: Float, w: Float, h: Float) = addRoom(x, y, x + w, y + h)

    /** Next wall of the chain with typed length and direction (degrees, 0 = right, 90 = down). */
    fun addWallBy(len: Float, deg: Float) {
        val (x, y) = _state.value.chain ?: return
        val r = Math.toRadians(deg.toDouble())
        val ex = x + len * kotlin.math.cos(r).toFloat(); val ey = y + len * kotlin.math.sin(r).toFloat()
        val q = { v: Float -> (v * 1000f).roundToInt() / 1000f }   // keep exact values, no float noise
        if (addWall(x, y, q(ex), q(ey))) setChain(q(ex) to q(ey))
    }

    fun deleteSelection() {
        val s = _state.value; val p = s.plan ?: return
        when {
            s.sel.wall in p.walls.indices -> commit(p.copy(walls = p.walls.filterIndexed { j, _ -> j != s.sel.wall }), msg = tr("Wand gelöscht"))
            s.sel.point in p.points.indices -> commit(p.copy(points = p.points.filterIndexed { j, _ -> j != s.sel.point }), msg = tr("Messpunkt gelöscht"))
        }
    }

    fun clearPoints() { val p = _state.value.plan ?: return; commit(p.copy(points = emptyList()), msg = tr("Alle Messpunkte gelöscht")) }
    fun clearWalls() { val p = _state.value.plan ?: return; commit(p.copy(walls = emptyList()), msg = tr("Alle Wände gelöscht")) }

    /**
     * "Set scale": the drawn distance [drawn] is really [real] metres. With [imageOnly] only the
     * background picture is scaled (around the line start [ax], [ay]) to fit walls drawn before.
     */
    fun calibrate(drawn: Float, real: Float, imageOnly: Boolean = false, ax: Float = 0f, ay: Float = 0f) {
        val p = _state.value.plan ?: return
        if (drawn <= 0.01f || real <= 0.01f) return
        if (imageOnly) {
            val img = p.image ?: return
            val k = real / drawn
            commit(p.copy(image = img.copy(x = ax + (img.x - ax) * k, y = ay + (img.y - ay) * k, w = img.w * k)),
                msg = tr("Bild angepasst: Faktor {0}", "%.2f".format(k)))
            return
        }
        commit(HeatmapMath.scaled(p, real / drawn), msg = tr("Maßstab gesetzt: alles um Faktor {0} skaliert", "%.2f".format(real / drawn)))
        _state.update { it.copy(tool = if (p.walls.isEmpty()) Tool.WALL else Tool.MEASURE) }
    }

    // ---- background picture ------------------------------------------------------------------

    fun importImage(uri: Uri, widthM: Float) {
        if (_state.value.plan == null) return
        msg(tr("Bild wird geladen …"))
        scope.launch {
            val name = withContext(Dispatchers.IO) { try { loadImage(uri) } catch (_: Exception) { null } }
            if (name == null) { msg(tr("Bild konnte nicht geladen werden.")); return@launch }
            val (file, aspect) = name
            val p = _state.value.plan ?: return@launch
            val old = p.image
            val b = HeatmapMath.bounds(p, withImage = false)
            // a replaced picture keeps place and width, a new one covers the drawing (or [widthM])
            val img = if (old != null) BgImage(file, old.x, old.y, old.w, aspect, old.alpha)
                else BgImage(file, b?.minX ?: 0f, b?.minY ?: 0f, b?.w?.takeIf { it > 2f } ?: widthM, aspect)
            commit(p.copy(image = img),
                msg = tr("Bild geladen. Jetzt mit „Maßstab“ eine bekannte Strecke nachziehen (z. B. eine Tür = 0,90 m)."))
            _state.update { it.copy(tool = Tool.SCALE) }
        }
    }

    /** Decodes (max 2048 px, EXIF rotation applied) and stores the picture in the plan folder. */
    @android.annotation.SuppressLint("ExifInterface")   // the platform class is fine from API 24 (minSdk 28)
    private fun loadImage(uri: Uri): Pair<String, Float>? {
        val cr = app.contentResolver
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        if (o.outWidth <= 0) return null
        var sample = 1
        while (max(o.outWidth, o.outHeight) / sample > 2048) sample *= 2
        var bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
        val rot = try {
            cr.openInputStream(uri)?.use { s ->
                when (android.media.ExifInterface(s).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                    6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f   // EXIF orientation values
                }
            } ?: 0f
        } catch (_: Exception) { 0f }
        if (rot != 0f) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot) }, true)
        val name = "bg_" + UUID.randomUUID().toString().take(8) + ".jpg"
        File(store.dir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        return name to bmp.height.toFloat() / bmp.width
    }

    fun imageFile(img: BgImage) = File(store.dir, img.file)
    fun setImageAlpha(a: Float) { val p = _state.value.plan ?: return; p.image?.let { commit(p.copy(image = it.copy(alpha = a))) } }
    fun removeImage() { val p = _state.value.plan ?: return; if (p.image != null) commit(p.copy(image = null), msg = tr("Bild entfernt")) }

    // ---- measuring --------------------------------------------------------------------------

    /** Averages the connected network's RSSI over ~2 s at the tapped spot; [replace] = index of a point to measure again. */
    fun measure(x: Float, y: Float, replace: Int = -1) {
        if (_state.value.measuring) return
        _state.update { it.copy(measuring = true, measureAt = x to y, msg = tr("Messe … Handy ruhig halten")) }
        scope.launch {
            val samples = mutableListOf<Int>()
            var bssid = ""; var ssid = ""
            repeat(6) {
                @Suppress("DEPRECATION") val i = withContext(Dispatchers.IO) { try { wifi.connectionInfo } catch (_: SecurityException) { null } }
                if (i != null && i.rssi > -127 && i.networkId != -1) { samples += i.rssi; bssid = i.bssid ?: ""; ssid = i.ssid.removeSurrounding("\"") }
                delay(350)
            }
            if (samples.isEmpty()) {
                _state.update { it.copy(measuring = false, measureAt = null, msg = tr("Nicht mit einem WLAN verbunden – die Karte misst das verbundene Netz.")) }
                return@launch
            }
            val avg = samples.average().toInt()
            val p = _state.value.plan
            if (p != null) {
                val m = Measurement(x, y, avg, bssid.lowercase(), ssid, samples = samples.size, min = samples.min(), max = samples.max())
                val pts = if (replace in p.points.indices) p.points.mapIndexed { j, o -> if (j == replace) m else o } else p.points + m
                commit(p.copy(points = pts))
            }
            _state.update { it.copy(measuring = false, measureAt = null, target = null, msg = tr("{0} dBm ({1}) · {2}", avg, tr(HeatmapMath.quality(avg)), ssid)) }
        }
    }

    // ---- export -----------------------------------------------------------------------------

    /** Picture of the map for sharing (PNG). */
    fun exportPng(ctx: Context): File? {
        val p = _state.value.plan ?: return null
        val b = (HeatmapMath.bounds(p) ?: return null).grow(0.5f)
        val w = 1600
        val s = w / b.w
        val h = (b.h * s).toInt()
        val foot = 130
        val bmp = Bitmap.createBitmap(w, h + foot, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        c.drawColor(0xFF0E1116.toInt())
        fun X(x: Float) = (x - b.minX) * s
        fun Y(y: Float) = (y - b.minY) * s
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        p.image?.let { img ->
            BitmapFactory.decodeFile(imageFile(img).path)?.let { bg ->
                paint.alpha = (img.alpha * 255).toInt()
                c.drawBitmap(bg, null, android.graphics.RectF(X(img.x), Y(img.y), X(img.x + img.w), Y(img.y + img.h)), paint)
                paint.alpha = 255
            }
        }
        HeatmapMath.grid(p, maxCells = 160)?.let { g ->
            val hb = Bitmap.createBitmap(g.cols, g.rows, Bitmap.Config.ARGB_8888)
            hb.setPixels(IntArray(g.cols * g.rows) { g.v[it]?.let { v -> HeatmapMath.color(v, 0xB8) } ?: 0 }, 0, g.cols, 0, 0, g.cols, g.rows)
            c.drawBitmap(hb, null, android.graphics.RectF(X(g.x0), Y(g.y0), X(g.x0 + g.cols * g.cell), Y(g.y0 + g.rows * g.cell)), paint)
        }
        paint.strokeCap = Paint.Cap.ROUND
        for (wl in p.walls) {
            paint.color = wl.mat.argb.toInt(); paint.strokeWidth = wl.mat.widthPx * 1.6f
            c.drawLine(X(wl.x1), Y(wl.y1), X(wl.x2), Y(wl.y2), paint)
        }
        val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = 28f; typeface = Typeface.DEFAULT_BOLD; setShadowLayer(4f, 0f, 0f, 0xFF000000.toInt()) }
        for (m in p.points) {
            paint.color = 0xFF000000.toInt(); c.drawCircle(X(m.x), Y(m.y), 13f, paint)
            paint.color = HeatmapMath.color(m.rssi.toFloat(), 0xFF); c.drawCircle(X(m.x), Y(m.y), 10f, paint)
            c.drawText("${m.rssi}", X(m.x) + 15, Y(m.y) - 10, txt)
        }
        // legend and scale bar
        val ly = h + 30f
        for (i in 0 until 50) { paint.color = HeatmapMath.color(-90f + i, 0xFF); c.drawRect(20f + i * 8, ly, 28f + i * 8, ly + 20, paint) }
        txt.textSize = 22f; txt.typeface = Typeface.DEFAULT
        c.drawText("-90", 20f, ly + 46, txt); c.drawText("-40 dBm", 360f, ly + 46, txt)
        val bar = listOf(1f, 2f, 5f, 10f, 20f).firstOrNull { it * s > 120 } ?: 20f
        paint.color = 0xFFFFFFFF.toInt(); paint.strokeWidth = 4f
        c.drawLine(w - 40 - bar * s, ly + 10, w - 40f, ly + 10, paint)
        c.drawText(HeatmapMath.meters(bar), w - 40 - bar * s, ly + 40, txt)
        txt.textSize = 26f; txt.typeface = Typeface.DEFAULT_BOLD
        c.drawText("PocketNETScan · ${p.name} · ${HeatmapMath.summary(p)}", 20f, h + foot - 18f, txt)
        val f = File(Share.dir(ctx), "wlan-karte_${p.name}_${Share.stamp()}.png".replace(' ', '_'))
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return f
    }
}
