package app.pocketnetscan.data

import app.pocketnetscan.net.Json
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * WLAN signal map of a floor plan. Everything is in metres: walls are segments with a material
 * (its attenuation), measurements are points with the RSSI measured there, an optional background
 * picture (photo of an escape plan, a drawing) can be laid under the plan.
 * Plain Kotlin, tested on the PC.
 */
enum class Material(val label: String, val db: Float, val argb: Long, val widthPx: Float) {
    LIGHT("Leichtbau/Holz", 3f, 0xFFAEBBC9, 4f),
    BRICK("Mauer", 6f, 0xFFE8EDF2, 6f),
    CONCRETE("Beton", 12f, 0xFFFFFFFF, 9f),
    GLASS("Glas", 2f, 0xFF7FD3FF, 4f),
    METAL("Metall", 20f, 0xFFF4A261, 6f),
    DOOR("Tür", 3f, 0xFFC08A5A, 3f);

    companion object {
        fun of(s: String?) = entries.firstOrNull { it.name == s } ?: BRICK
        /** Materials offered for drawing (doors come from the door tool). */
        val drawable = listOf(LIGHT, BRICK, CONCRETE, GLASS, METAL)
    }
}

/** Wall segment of a floor plan in metres, with its material (attenuation). */
data class Wall(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val mat: Material = Material.BRICK) {
    val len get() = hypot(x2 - x1, y2 - y1)
}

/** Signal measurement at a point of the plan (metres), with min/max over its samples. */
data class Measurement(val x: Float, val y: Float, val rssi: Int, val bssid: String = "", val ssid: String = "", val time: Long = System.currentTimeMillis(),
                       val samples: Int = 1, val min: Int = rssi, val max: Int = rssi)

/** Background picture: file in the plan folder, top-left corner at ([x], [y]), [w] metres wide. */
data class BgImage(val file: String, val x: Float, val y: Float, val w: Float, val aspect: Float, val alpha: Float = 0.5f) {
    val h get() = w * aspect
}

/** Floor plan: walls, measurement points and an optional background image. */
data class FloorPlan(
    val name: String,
    val walls: List<Wall> = emptyList(),
    val points: List<Measurement> = emptyList(),
    val image: BgImage? = null,
) {
    fun toJson(): String = Json.write(mapOf(
        "v" to 2, "name" to name,
        "walls" to walls.map { listOf(it.x1.toDouble(), it.y1.toDouble(), it.x2.toDouble(), it.y2.toDouble(), it.mat.name) },
        "points" to points.map { mapOf("x" to it.x.toDouble(), "y" to it.y.toDouble(), "rssi" to it.rssi, "bssid" to it.bssid, "ssid" to it.ssid,
            "t" to it.time, "n" to it.samples, "min" to it.min, "max" to it.max) },
        "image" to image?.let { mapOf("file" to it.file, "x" to it.x.toDouble(), "y" to it.y.toDouble(), "w" to it.w.toDouble(),
            "aspect" to it.aspect.toDouble(), "alpha" to it.alpha.toDouble()) }))

    companion object {
        /** Version 1 plans (1.0.x) were in units of the plan width; they become 12 m wide. */
        private const val V1_WIDTH_M = 12f

        fun fromJson(s: String): FloorPlan {
            val m = Json.parse(s) as Map<*, *>
            fun f(v: Any?) = Json.num(v).toFloat()
            val k = if (Json.num(m["v"]).toInt() >= 2) 1f else V1_WIDTH_M
            val v1Loss = f(m["wallLoss"])
            val v1Mat = Material.drawable.minByOrNull { abs(it.db - v1Loss) } ?: Material.BRICK
            return FloorPlan(
                m["name"]?.toString() ?: "Plan",
                (m["walls"] as? List<*>)?.map { w -> (w as List<*>).let {
                    Wall(f(it[0]) * k, f(it[1]) * k, f(it[2]) * k, f(it[3]) * k, if (it.size > 4) Material.of(it[4]?.toString()) else v1Mat) } } ?: emptyList(),
                (m["points"] as? List<*>)?.map { p -> (p as Map<*, *>).let {
                    val r = Json.num(it["rssi"]).toInt()
                    Measurement(f(it["x"]) * k, f(it["y"]) * k, r, it["bssid"]?.toString() ?: "", it["ssid"]?.toString() ?: "", Json.num(it["t"]).toLong(),
                        Json.num(it["n"]).toInt().coerceAtLeast(1), it["min"]?.let { v -> Json.num(v).toInt() } ?: r, it["max"]?.let { v -> Json.num(v).toInt() } ?: r)
                } } ?: emptyList(),
                (m["image"] as? Map<*, *>)?.let { BgImage(it["file"].toString(), f(it["x"]), f(it["y"]), f(it["w"]).takeIf { w -> w > 0 } ?: 10f,
                    f(it["aspect"]).takeIf { a -> a > 0 } ?: 1f, f(it["alpha"]).takeIf { a -> a > 0 } ?: 0.5f) })
        }
    }
}

/** Bounding box of a plan in metres. */
data class Bounds(val minX: Float, val minY: Float, val maxX: Float, val maxY: Float) {
    val w get() = maxX - minX
    val h get() = maxY - minY
    fun grow(d: Float) = Bounds(minX - d, minY - d, maxX + d, maxY + d)
    fun union(o: Bounds) = Bounds(min(minX, o.minX), min(minY, o.minY), max(maxX, o.maxX), max(maxY, o.maxY))
}

/** Interpolated signal on a regular grid; [v] is row-major, null = too far from any measurement. */
class HeatGrid(val x0: Float, val y0: Float, val cell: Float, val cols: Int, val rows: Int, val v: Array<Float?>) {
    operator fun get(r: Int, c: Int) = v[r * cols + c]
}

/** What a touch point snapped to while drawing. */
enum class SnapKind { FREE, GRID, CORNER, WALL, AXIS }
/** Snapped drawing position. */
data class Snap(val x: Float, val y: Float, val kind: SnapKind)

/** Geometry and interpolation for the Wi-Fi heatmap (pure functions, unit-tested). */
object HeatmapMath {
    /** Two corners closer than this are the same corner (metres). */
    const val EPS = 0.02f

    /** Do segment a-b and the wall cross (touching ends do not count)? */
    fun crosses(ax: Float, ay: Float, bx: Float, by: Float, w: Wall): Boolean {
        fun cross(ox: Float, oy: Float, px: Float, py: Float, qx: Float, qy: Float) = (px - ox) * (qy - oy) - (py - oy) * (qx - ox)
        val d1 = cross(w.x1, w.y1, w.x2, w.y2, ax, ay)
        val d2 = cross(w.x1, w.y1, w.x2, w.y2, bx, by)
        val d3 = cross(ax, ay, bx, by, w.x1, w.y1)
        val d4 = cross(ax, ay, bx, by, w.x2, w.y2)
        return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))
    }

    fun wallsBetween(ax: Float, ay: Float, bx: Float, by: Float, walls: List<Wall>) = walls.count { crosses(ax, ay, bx, by, it) }

    /** Sum of the attenuation of all walls between a and b (dB). */
    fun lossBetween(ax: Float, ay: Float, bx: Float, by: Float, walls: List<Wall>): Float {
        var s = 0f
        for (w in walls) if (crosses(ax, ay, bx, by, w)) s += w.mat.db
        return s
    }

    /**
     * Estimated RSSI at (x, y): inverse distance weighting (power 2) of all measurements, each reduced
     * by the attenuation of the walls in between. Exactly the measured value on a measurement point.
     */
    fun estimate(plan: FloorPlan, x: Float, y: Float): Float? {
        if (plan.points.isEmpty()) return null
        var num = 0.0; var den = 0.0
        for (p in plan.points) {
            val d = hypot((p.x - x).toDouble(), (p.y - y).toDouble())
            if (d < 1e-3) return p.rssi.toFloat()
            val v = p.rssi - lossBetween(p.x, p.y, x, y, plan.walls)
            val w = 1.0 / (d * d)
            num += w * v; den += w
        }
        return (num / den).toFloat()
    }

    fun bounds(plan: FloorPlan, withImage: Boolean = true): Bounds? {
        var b: Bounds? = null
        fun add(x: Float, y: Float) { b = b?.union(Bounds(x, y, x, y)) ?: Bounds(x, y, x, y) }
        plan.walls.forEach { add(it.x1, it.y1); add(it.x2, it.y2) }
        plan.points.forEach { add(it.x, it.y) }
        if (withImage) plan.image?.let { add(it.x, it.y); add(it.x + it.w, it.y + it.h) }
        return b
    }

    /** Grid of estimates over the plan; cells further than [reach] metres from every measurement stay empty. */
    fun grid(plan: FloorPlan, maxCells: Int = 90, reach: Float = 6f): HeatGrid? {
        if (plan.points.isEmpty()) return null
        val b = bounds(plan, withImage = false)!!.grow(1f)
        val cell = max(0.1f, max(b.w, b.h) / maxCells)
        val cols = max(1, (b.w / cell).roundToInt()); val rows = max(1, (b.h / cell).roundToInt())
        val v = arrayOfNulls<Float>(rows * cols)
        for (r in 0 until rows) for (c in 0 until cols) {
            val x = b.minX + (c + 0.5f) * cell; val y = b.minY + (r + 0.5f) * cell
            val near = plan.points.minOf { hypot(it.x - x, it.y - y) }
            if (near <= reach) v[r * cols + c] = estimate(plan, x, y)
        }
        return HeatGrid(b.minX, b.minY, cell, cols, rows, v)
    }

    /** Colour of a signal (ARGB): red -90, orange -75, yellow -67, green -55, teal -40 and better. */
    fun color(rssi: Float, alpha: Int = 0xA0): Int {
        val stops = listOf(-90f to 0xE76F51, -75f to 0xF4A261, -67f to 0xE9C46A, -55f to 0x5BD17A, -40f to 0x2EC4B6)
        val v = rssi.coerceIn(stops.first().first, stops.last().first)
        for (i in 0 until stops.size - 1) {
            val (a, ca) = stops[i]; val (b, cb) = stops[i + 1]
            if (v <= b) {
                val t = (v - a) / (b - a)
                fun ch(sh: Int) = (((ca shr sh) and 255) + t * (((cb shr sh) and 255) - ((ca shr sh) and 255))).toInt()
                return (alpha shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
            }
        }
        return (alpha shl 24) or stops.last().second
    }

    /** Quality words for the legend and point labels. */
    fun quality(rssi: Int): String = when {
        rssi >= -55 -> "sehr gut"
        rssi >= -67 -> "gut (auch für Telefonie/Video)"
        rssi >= -75 -> "mäßig"
        rssi >= -85 -> "schwach"
        else -> "kaum nutzbar"
    }

    // ---- geometry helpers -------------------------------------------------------------------

    /** Distance of a point to a wall segment. */
    fun distance(px: Float, py: Float, w: Wall): Float {
        val (x, y) = closestOnWall(px, py, w)
        return hypot(px - x, py - y)
    }

    fun closestOnWall(px: Float, py: Float, w: Wall): Pair<Float, Float> {
        val dx = w.x2 - w.x1; val dy = w.y2 - w.y1
        val l2 = dx * dx + dy * dy
        val t = if (l2 == 0f) 0f else (((px - w.x1) * dx + (py - w.y1) * dy) / l2).coerceIn(0f, 1f)
        return (w.x1 + t * dx) to (w.y1 + t * dy)
    }

    fun nearestWall(walls: List<Wall>, x: Float, y: Float, tol: Float): Int {
        var best = -1; var bd = tol
        walls.forEachIndexed { i, w -> val d = distance(x, y, w); if (d <= bd) { bd = d; best = i } }
        return best
    }

    fun nearestCorner(walls: List<Wall>, x: Float, y: Float, tol: Float): Pair<Float, Float>? {
        var best: Pair<Float, Float>? = null; var bd = tol
        for (w in walls) for (c in listOf(w.x1 to w.y1, w.x2 to w.y2)) {
            val d = hypot(c.first - x, c.second - y)
            if (d <= bd) { bd = d; best = c }
        }
        return best
    }

    fun nearestPoint(points: List<Measurement>, x: Float, y: Float, tol: Float): Int {
        var best = -1; var bd = tol
        points.forEachIndexed { i, p -> val d = hypot(p.x - x, p.y - y); if (d <= bd) { bd = d; best = i } }
        return best
    }

    private fun q(v: Float, step: Float) = (v / step).roundToInt() * step

    /**
     * Where a drawn point lands. Order: an existing corner (rooms close), then (when drawing from
     * [from]) a straight 0/45/90° direction with the length on the grid, ending on a wall it meets;
     * then a point on a wall (T junction); else the grid.
     */
    fun snapPoint(x: Float, y: Float, walls: List<Wall>, tol: Float, step: Float, from: Pair<Float, Float>? = null): Snap {
        nearestCorner(walls, x, y, tol)?.let { return Snap(it.first, it.second, SnapKind.CORNER) }
        if (from != null) {
            val (x0, y0) = from
            val dx = x - x0; val dy = y - y0
            val len = hypot(dx, dy)
            if (len > 1e-4) {
                val ang = atan2(dy, dx)
                val snapAng = (ang / (Math.PI / 4)).roundToInt() * (Math.PI / 4)
                if (abs(ang - snapAng) < Math.toRadians(7.0)) {
                    val ux = cos(snapAng).toFloat(); val uy = sin(snapAng).toFloat()
                    // a wall crossed by this direction near the finger: end exactly on it
                    for (w in walls) {
                        val hit = rayHit(x0, y0, ux, uy, w) ?: continue
                        if (abs(hit - len) < tol && hit > 0.05f) return Snap(x0 + ux * hit, y0 + uy * hit, SnapKind.WALL)
                    }
                    val l = max(step, q(len, step))
                    return Snap(x0 + ux * l, y0 + uy * l, SnapKind.AXIS)
                }
            }
        }
        val i = nearestWall(walls, x, y, tol)
        if (i >= 0) {
            // on the wall, at a grid step from its start
            val w = walls[i]; val len = w.len
            if (len < 1e-4) return Snap(w.x1, w.y1, SnapKind.CORNER)
            val ux = (w.x2 - w.x1) / len; val uy = (w.y2 - w.y1) / len
            val t = q((x - w.x1) * ux + (y - w.y1) * uy, step).coerceIn(0f, len)
            return Snap(w.x1 + ux * t, w.y1 + uy * t, SnapKind.WALL)
        }
        return Snap(q(x, step), q(y, step), SnapKind.GRID)
    }

    /** Distance along the ray (x0,y0)+t·(ux,uy) to where it meets the wall, or null. */
    fun rayHit(x0: Float, y0: Float, ux: Float, uy: Float, w: Wall): Float? {
        val ex = w.x2 - w.x1; val ey = w.y2 - w.y1
        val den = ux * ey - uy * ex
        if (abs(den) < 1e-6f) return null
        val t = ((w.x1 - x0) * ey - (w.y1 - y0) * ex) / den
        val s = ((w.x1 - x0) * uy - (w.y1 - y0) * ux) / den
        return if (s in -0.001f..1.001f && t > 0) t else null
    }

    // ---- editing ----------------------------------------------------------------------------

    fun room(x1: Float, y1: Float, x2: Float, y2: Float, mat: Material) = listOf(
        Wall(x1, y1, x2, y1, mat), Wall(x2, y1, x2, y2, mat), Wall(x2, y2, x1, y2, mat), Wall(x1, y2, x1, y1, mat))

    /** Parts of [n] not already covered by a collinear wall (so a shared wall of two rooms counts once). */
    fun subtract(n: Wall, walls: List<Wall>, tol: Float = EPS): List<Wall> {
        val len = n.len
        if (len < tol) return emptyList()
        val ux = (n.x2 - n.x1) / len; val uy = (n.y2 - n.y1) / len
        fun perp(x: Float, y: Float) = abs((x - n.x1) * uy - (y - n.y1) * ux)
        fun along(x: Float, y: Float) = (x - n.x1) * ux + (y - n.y1) * uy
        val cover = walls.filter { perp(it.x1, it.y1) < tol && perp(it.x2, it.y2) < tol }
            .map { val a = along(it.x1, it.y1); val b = along(it.x2, it.y2); min(a, b).coerceIn(0f, len) to max(a, b).coerceIn(0f, len) }
            .filter { it.second - it.first > tol }.sortedBy { it.first }
        val out = mutableListOf<Wall>()
        var pos = 0f
        fun emit(a: Float, b: Float) { if (b - a > 0.05f) out += Wall(n.x1 + ux * a, n.y1 + uy * a, n.x1 + ux * b, n.y1 + uy * b, n.mat) }
        for ((a, b) in cover) { if (a > pos) emit(pos, a); pos = max(pos, b) }
        emit(pos, len)
        return out
    }

    fun addWalls(existing: List<Wall>, new: List<Wall>): List<Wall> {
        val out = existing.toMutableList()
        for (n in new) out += subtract(n, out)
        return out
    }

    /** Puts a door ([width] m) into wall [i] around (x, y). */
    fun insertDoor(walls: List<Wall>, i: Int, x: Float, y: Float, width: Float = 0.9f): List<Wall> {
        val w = walls[i]
        if (w.mat == Material.DOOR) return walls
        val len = w.len
        val parts = if (len <= width + 0.1f) listOf(w.copy(mat = Material.DOOR)) else {
            val ux = (w.x2 - w.x1) / len; val uy = (w.y2 - w.y1) / len
            val t = (x - w.x1) * ux + (y - w.y1) * uy
            val t0 = (t - width / 2).coerceIn(0f, len - width); val t1 = t0 + width
            fun seg(a: Float, b: Float, m: Material) = Wall(w.x1 + ux * a, w.y1 + uy * a, w.x1 + ux * b, w.y1 + uy * b, m)
            listOfNotNull(seg(0f, t0, w.mat).takeIf { t0 > 0.03f }, seg(t0, t1, Material.DOOR), seg(t1, len, w.mat).takeIf { len - t1 > 0.03f })
        }
        return walls.subList(0, i) + parts + walls.subList(i + 1, walls.size)
    }

    private fun same(ax: Float, ay: Float, bx: Float, by: Float) = hypot(ax - bx, ay - by) < EPS

    /** Moves a corner: every wall end at ([fx], [fy]) goes to ([tx], [ty]). */
    fun moveCorner(walls: List<Wall>, fx: Float, fy: Float, tx: Float, ty: Float) = walls.map { w ->
        var n = w
        if (same(w.x1, w.y1, fx, fy)) n = n.copy(x1 = tx, y1 = ty)
        if (same(w.x2, w.y2, fx, fy)) n = n.copy(x2 = tx, y2 = ty)
        n
    }

    /** Moves wall [i]; the walls joined to it stretch along. */
    fun moveWall(walls: List<Wall>, i: Int, dx: Float, dy: Float): List<Wall> {
        val w = walls[i]
        val c = listOf(w.x1 to w.y1, w.x2 to w.y2)
        return walls.map { o ->
            var n = o
            if (c.any { same(o.x1, o.y1, it.first, it.second) }) n = n.copy(x1 = o.x1 + dx, y1 = o.y1 + dy)
            if (c.any { same(o.x2, o.y2, it.first, it.second) }) n = n.copy(x2 = o.x2 + dx, y2 = o.y2 + dy)
            n
        }
    }

    /** Indices of all walls joined to wall [i] through shared corners. */
    fun connected(walls: List<Wall>, i: Int): Set<Int> {
        val seen = mutableSetOf(i); val todo = ArrayDeque(listOf(i))
        while (todo.isNotEmpty()) {
            val w = walls[todo.removeFirst()]
            walls.forEachIndexed { j, o ->
                if (j !in seen && listOf(w.x1 to w.y1, w.x2 to w.y2).any { (x, y) -> same(o.x1, o.y1, x, y) || same(o.x2, o.y2, x, y) }) { seen += j; todo += j }
            }
        }
        return seen
    }

    /**
     * Gives wall [i] the length [newLen] like a CAD "stretch": every corner of the joined walls lying at
     * or beyond the wall's end (seen along the wall) moves with it, so a room keeps its right angles.
     */
    fun setLength(walls: List<Wall>, i: Int, newLen: Float, moveStart: Boolean = false): List<Wall> {
        val w = walls[i].let { if (moveStart) Wall(it.x2, it.y2, it.x1, it.y1, it.mat) else it }; val len = w.len
        if (len < 1e-4 || newLen <= 0.01f) return walls
        val ux = (w.x2 - w.x1) / len; val uy = (w.y2 - w.y1) / len
        val dx = ux * (newLen - len); val dy = uy * (newLen - len)
        val comp = connected(walls, i)
        fun beyond(x: Float, y: Float) = (x - w.x1) * ux + (y - w.y1) * uy >= len - EPS
        return walls.mapIndexed { j, o ->
            if (j !in comp) o else {
                var n = o
                if (beyond(o.x1, o.y1)) n = n.copy(x1 = o.x1 + dx, y1 = o.y1 + dy)
                if (beyond(o.x2, o.y2)) n = n.copy(x2 = o.x2 + dx, y2 = o.y2 + dy)
                n
            }
        }
    }

    /** Scales the whole plan (after "set scale": a drawn distance is really [factor] times as long). */
    /** True when the end (x2, y2) lies right of / below the start: that end moves by default when the length changes. */
    fun endIsRightOrDown(w: Wall) = if (abs(w.x2 - w.x1) >= abs(w.y2 - w.y1)) w.x2 >= w.x1 else w.y2 >= w.y1

    /** Parses a length typed by the user: "4,5", "4.5", "4,5 m", "450 cm". */
    fun parseLength(s: String): Float? {
        val t = s.trim().lowercase().replace(',', '.').replace(" ", "")
        val v = when {
            t.endsWith("cm") -> t.dropLast(2).toFloatOrNull()?.div(100f)
            t.endsWith("mm") -> t.dropLast(2).toFloatOrNull()?.div(1000f)
            t.endsWith("m") -> t.dropLast(1).toFloatOrNull()
            else -> t.toFloatOrNull()
        }
        return v?.takeIf { it > 0.01f && it < 10000f }
    }

    fun scaled(p: FloorPlan, factor: Float) = p.copy(
        walls = p.walls.map { Wall(it.x1 * factor, it.y1 * factor, it.x2 * factor, it.y2 * factor, it.mat) },
        points = p.points.map { it.copy(x = it.x * factor, y = it.y * factor) },
        image = p.image?.let { it.copy(x = it.x * factor, y = it.y * factor, w = it.w * factor) })

    fun meters(v: Float): String = String.format(Locale.GERMANY, if (v < 10) "%.2f m" else "%.1f m", v)

    fun summary(plan: FloorPlan): String {
        if (plan.points.isEmpty()) return ""
        val r = plan.points.map { it.rssi }
        return "${plan.points.size} Punkte · %d bis %d dBm · Mittel %d dBm".format(r.min(), r.max(), r.average().toInt())
    }
}

/** Floor plans stored as JSON files; background pictures lie next to them. */
class PlanStore(val dir: File) {
    init { dir.mkdirs() }
    private fun file(name: String) = File(dir, name.replace(Regex("[^A-Za-z0-9äöüÄÖÜß _.-]"), "_") + ".json")
    fun all(): List<FloorPlan> = dir.listFiles { f -> f.name.endsWith(".json") }
        ?.mapNotNull { f -> try { FloorPlan.fromJson(f.readText()) } catch (_: Exception) { null } }?.sortedBy { it.name.lowercase() } ?: emptyList()
    fun list(): List<String> = all().map { it.name }
    fun exists(name: String) = file(name).exists()
    fun load(name: String): FloorPlan? = try { FloorPlan.fromJson(file(name).readText()) } catch (_: Exception) { null }
    fun save(p: FloorPlan) {
        val f = file(p.name); val tmp = File(f.path + ".tmp")
        tmp.writeText(p.toJson()); tmp.renameTo(f)
    }
    fun delete(name: String) {
        load(name)?.image?.let { File(dir, it.file).delete() }
        file(name).delete()
    }
    fun rename(old: String, new: String): Boolean {
        val p = load(old) ?: return false
        if (exists(new)) return false
        save(p.copy(name = new)); file(old).delete()
        return true
    }
}
