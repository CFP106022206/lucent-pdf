package app.lumilipdf

import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import kotlin.math.ceil
import kotlin.math.hypot

/**
 * Markup tools, left to right as on the palette. Widths are in PDF points, except the eraser's,
 * which are screen diameters in dp (an eraser should feel the same size at any zoom).
 */
enum class InkTool(
    @androidx.annotation.StringRes val label: Int, val defaultColor: Int, val widths: FloatArray, val alpha: Int,
    /** Range of the stepless width slider. */
    val minW: Float, val maxW: Float,
) {
    Pen(R.string.tool_pen, 0xFF1C1C1E.toInt(), floatArrayOf(1.2f, 2.2f, 3.6f), 255, 0.5f, 10f),
    Fineliner(R.string.tool_fineliner, 0xFF0A84FF.toInt(), floatArrayOf(0.6f, 1.0f, 1.6f), 255, 0.3f, 3.5f),
    Highlighter(R.string.tool_highlighter, 0xFFFFD60A.toInt(), floatArrayOf(8f, 13f, 19f), 96, 4f, 40f),
    Eraser(R.string.tool_eraser, 0xFFFF8FA3.toInt(), floatArrayOf(16f, 28f, 46f), 255, 10f, 90f),
    Lasso(R.string.tool_lasso, 0xFF0A84FF.toInt(), floatArrayOf(1f, 1f, 1f), 255, 1f, 1f),
}

/**
 * Another app's stamp (or one of ours from before the sign) on page [page]: object [num] [gen] in
 * the file, its box [quad] (corners, page points) when it was taken up. It can only be moved,
 * resized or deleted as a whole: what it draws is never changed (see PdfOthers).
 */
class OtherStamp(val page: Int, val num: Int, val gen: Int, val quad: FloatArray) {
    /**
     * The stamp drawn again sharper, when it is shown bigger than the picture it was taken up with
     * (resized, zoomed in): drawn in its place ([InkPainter]). Shared by every copy of the mark.
     */
    var sharper by mutableStateOf<android.graphics.Bitmap?>(null)
}

/**
 * One mark on one page, in page coordinates (PDF points, origin top-left). Usually a stroke through
 * [pts] (smoothed for freehand, straight segments for shapes); or a ready-made [shape] path, filled
 * when [fill] (text turned into glyph outlines), which moves and scales as one piece; or a photo,
 * [image] drawn into the box whose corners are [pts] (top left, top right, bottom right, bottom
 * left: it may be turned), showing the part [crop] (left, top, right, bottom as fractions of the
 * photo; null: all of it) while the whole photo is kept. [sig]: part of a signature (scaled with
 * its proportions by default). [text]: inserted text, kept so it can be edited again ([shape] is
 * its outlines).
 */
class InkStroke(
    val page: Int,
    val tool: InkTool,
    val color: Int,
    val width: Float,
    val pts: FloatArray,
    val smooth: Boolean = true,
    val shape: Path? = null,
    val fill: Boolean = false,
    /** Rounded rectangle this stroke was made from: left, top, right, bottom, corner radius. */
    val round: FloatArray? = null,
    val image: android.graphics.Bitmap? = null,
    val sig: Boolean = false,
    val crop: FloatArray? = null,
    val text: InkText? = null,
    /** Another app's stamp, moved or deleted whole ([image] is how it looks; see [OtherStamp]). */
    val other: OtherStamp? = null,
    free: Boolean = false,
) {
    /** Set once the stroke has been written into the document (render generation that includes it). */
    var savedGen = 0

    /**
     * Scaled from a corner without keeping its proportions: unlocked once (InkSession.toggleLockAspect),
     * it stays so, whatever it becomes and however often it is picked again, until locked again.
     * Saved with it (PdfAppend: /LumiliFree).
     */
    var free = free

    val path: Path = shape ?: if (image != null) polyPath(pts + floatArrayOf(pts[0], pts[1]))
        else if (smooth) smoothPath(pts) else polyPath(pts)
    val bounds: RectF = RectF().also { r ->
        if (shape != null) {
            shape.computeBounds(r, true)
        } else {
            r.set(pts[0], pts[1], pts[0], pts[1])
            var i = 2
            while (i < pts.size) { r.union(pts[i], pts[i + 1]); i += 2 }
        }
        val pad = if (fill) 1f else width / 2 + 1f
        r.inset(-pad, -pad)
    }

    /** Points the lasso tests: the polyline, or for a ready-made shape its box corners and centre. */
    val probe: FloatArray
        get() = if (image != null) pts + floatArrayOf((pts[0] + pts[4]) / 2, (pts[1] + pts[5]) / 2)
        else if (shape == null) pts else floatArrayOf(
            bounds.left, bounds.top, bounds.right, bounds.top, bounds.left, bounds.bottom,
            bounds.right, bounds.bottom, bounds.centerX(), bounds.centerY(),
        )

    private fun copy(pts: FloatArray, width: Float, shape: Path?, round: FloatArray? = null, text: InkText? = this.text) =
        InkStroke(page, tool, color, width, pts, smooth, shape, fill, round, image, sig, crop, text, other, free)

    /** A photo's corners before cropping (top left, top right, bottom right, bottom left). */
    val fullQuad: FloatArray
        get() {
            val c = crop ?: return pts
            val ux = (pts[2] - pts[0]) / (c[2] - c[0]); val uy = (pts[3] - pts[1]) / (c[2] - c[0])
            val vx = (pts[6] - pts[0]) / (c[3] - c[1]); val vy = (pts[7] - pts[1]) / (c[3] - c[1])
            val ox = pts[0] - c[0] * ux - c[1] * vx; val oy = pts[1] - c[0] * uy - c[1] * vy
            return floatArrayOf(ox, oy, ox + ux, oy + uy, ox + ux + vx, oy + uy + vy, ox + vx, oy + vy)
        }

    /** The same photo showing [c] of it (null or all: the whole photo). */
    fun withCrop(c: FloatArray?): InkStroke {
        val all = c == null || (c[0] < 1e-4f && c[1] < 1e-4f && c[2] > 1 - 1e-4f && c[3] > 1 - 1e-4f)
        val cur = crop
        if (all && cur == null) return this
        if (!all && cur != null && (0 until 4).all { kotlin.math.abs(cur[it] - c!![it]) < 1e-4f }) return this
        val q = if (all) fullQuad else cropQuad(fullQuad, c!!)
        return InkStroke(page, tool, color, width, q, smooth, shape, fill, round, image, sig, if (all) null else c!!.copyOf(), free = free)
    }

    fun moved(dx: Float, dy: Float) = copy(
        FloatArray(pts.size) { if (it % 2 == 0) pts[it] + dx else pts[it] + dy },
        width,
        shape?.let { Path(it).apply { offset(dx, dy) } },
        round?.let { floatArrayOf(it[0] + dx, it[1] + dy, it[2] + dx, it[3] + dy, it[4]) },
        text?.let { t -> t.placed(android.graphics.Matrix().apply { setTranslate(dx, dy) }) },
    )

    /** Same mark in another colour. */
    fun withColor(c: Int) = if (image != null) this else InkStroke(page, tool, c, width, pts, smooth, shape, fill, round, null, sig, text = text, free = free)

    /** Same mark, as part of a signature. */
    fun signed() = InkStroke(page, tool, color, width, pts, smooth, shape, fill, round, image, true, crop, text, free = free)

    /** The same mark on page [p], [m] taking it there (from this page's points to [p]'s). */
    fun onPage(p: Int, m: android.graphics.Matrix, sig: Boolean = this.sig): InkStroke {
        val t = transformed(m)
        return InkStroke(p, t.tool, t.color, t.width, t.pts, t.smooth, t.shape, t.fill, t.round, t.image, sig, t.crop, t.text, t.other, t.free)
    }

    /** Same line, [w] wide. */
    fun withWidth(w: Float) = copy(pts, w, shape, round)

    /** Same text written anew ([t] placed where this one is), or with [t] attached (read back from the file). */
    fun withText(t: InkText, rebuild: Boolean = true) =
        InkStroke(page, tool, color, width, pts, smooth, if (rebuild) t.outlines() else shape, fill, round, image, sig, crop, t, free = free)

    /**
     * An outline that comes back to where it began (a drawn or inserted shape): it can be filled.
     * One read back from the file ends on its second corner instead (see PdfDoc.applyInk).
     */
    val closed: Boolean
        get() {
            if (shape != null || image != null || smooth || pts.size < 8) return false
            val n = pts.size
            if (hypot(pts[n - 2] - pts[0], pts[n - 1] - pts[1]) < 0.01f) return true
            return n >= 10 && hypot(pts[n - 2] - pts[2], pts[n - 1] - pts[3]) < 0.05f
        }

    /** Same shape filled with its colour, or back to an outline. */
    fun withFill(f: Boolean) = InkStroke(page, tool, color, width, pts, smooth, shape, f, round, null, sig, free = free)

    /** Same rounded rectangle with another corner radius. */
    fun withRadius(r: Float): InkStroke {
        val q = round ?: return this
        val rr = r.coerceIn(0f, minOf(q[2] - q[0], q[3] - q[1]) / 2)
        return InkStroke(page, tool, color, width, roundRectPts(q[0], q[1], q[2], q[3], rr), false, null, fill,
            floatArrayOf(q[0], q[1], q[2], q[3], rr), sig = sig, free = free)
    }

    /**
     * Lines keep their width when scaled (the pen's width stays the one it was written with); text
     * and photos scale whole.
     */
    val keepsWidth: Boolean get() = text == null && image == null

    /** This stroke under [m] (move/scale/turn); see [keepsWidth]. */
    fun transformed(m: android.graphics.Matrix): InkStroke {
        val out = pts.copyOf()
        m.mapPoints(out)
        val v = FloatArray(9).also { m.getValues(it) }
        val det = v[android.graphics.Matrix.MSCALE_X] * v[android.graphics.Matrix.MSCALE_Y] -
            v[android.graphics.Matrix.MSKEW_X] * v[android.graphics.Matrix.MSKEW_Y]
        val k = if (keepsWidth) 1f else kotlin.math.sqrt(kotlin.math.abs(det))
        val turned = kotlin.math.abs(v[android.graphics.Matrix.MSKEW_X]) > 1e-4f || kotlin.math.abs(v[android.graphics.Matrix.MSKEW_Y]) > 1e-4f
        // a turned rounded rectangle is just its outline from then on (its corners already round)
        if (turned) return copy(out, width * k, shape?.let { Path(it).apply { transform(m) } }, null, text?.placed(m))
        val r2 = round?.let { q ->
            val rect = RectF(q[0], q[1], q[2], q[3]).also { m.mapRect(it) }
            // a scaled rounded rectangle is rebuilt, so its corners stay round
            return InkStroke(page, tool, color, width * k, roundRectPts(rect.left, rect.top, rect.right, rect.bottom, q[4]), false, null, fill,
                floatArrayOf(rect.left, rect.top, rect.right, rect.bottom, q[4].coerceAtMost(minOf(rect.width(), rect.height()) / 2)), sig = sig, free = free)
        }
        return copy(out, width * k, shape?.let { Path(it).apply { transform(m) } }, r2, text?.placed(m))
    }

    /** Colour with the tool's transparency applied (as written into the PDF). */
    val argb: Int get() = (color and 0x00FFFFFF) or (tool.alpha shl 24)

    fun hit(x: Float, y: Float, r: Float): Boolean {
        if (x < bounds.left - r || x > bounds.right + r || y < bounds.top - r || y > bounds.bottom + r) return false
        if (shape != null) return true
        if (image != null) {
            if (inPolygon(pts, x, y)) return true
            for (k in 0 until 4) {
                val j = (k + 1) % 4
                if (segDist(x, y, pts[k * 2], pts[k * 2 + 1], pts[j * 2], pts[j * 2 + 1]) <= r) return true
            }
            return false
        }
        val rr = r + width / 2
        if (pts.size == 2) return hypot(x - pts[0], y - pts[1]) <= rr
        var i = 0
        while (i + 3 < pts.size) {
            if (segDist(x, y, pts[i], pts[i + 1], pts[i + 2], pts[i + 3]) <= rr) return true
            i += 2
        }
        return false
    }

    /**
     * Pixel eraser: the parts of this stroke outside the circle, as new strokes. The line is
     * resampled finely first so long straight segments are cut exactly where the circle crosses.
     */
    fun cut(x: Float, y: Float, r: Float): List<InkStroke> {
        if (shape != null || image != null) return emptyList() // a text block, shape or photo goes as a whole
        val rr = r + width * 0.3f
        val step = (r / 3f).coerceAtLeast(0.3f)
        val out = ArrayList<InkStroke>()
        val run = FloatList()
        fun flush() {
            if (run.size >= 4) out += InkStroke(page, tool, color, width, run.toArray(), smooth, sig = sig, free = free)
            run.clear()
        }
        fun visit(px: Float, py: Float) {
            if (hypot(px - x, py - y) <= rr) flush() else run.add(px, py)
        }
        visit(pts[0], pts[1])
        var i = 0
        while (i + 3 < pts.size) {
            val ax = pts[i]; val ay = pts[i + 1]; val bx = pts[i + 2]; val by = pts[i + 3]
            val n = ceil(hypot(bx - ax, by - ay) / step).toInt().coerceAtLeast(1)
            for (k in 1..n) {
                val t = k.toFloat() / n
                visit(ax + (bx - ax) * t, ay + (by - ay) * t)
            }
            i += 2
        }
        flush()
        return out
    }
}

/** The part [c] (left, top, right, bottom fractions) of the photo whose corners are [full]. */
fun cropQuad(full: FloatArray, c: FloatArray): FloatArray {
    val ux = full[2] - full[0]; val uy = full[3] - full[1]
    val vx = full[6] - full[0]; val vy = full[7] - full[1]
    fun px(s: Float, t: Float) = full[0] + s * ux + t * vx
    fun py(s: Float, t: Float) = full[1] + s * uy + t * vy
    return floatArrayOf(
        px(c[0], c[1]), py(c[0], c[1]), px(c[2], c[1]), py(c[2], c[1]),
        px(c[2], c[3]), py(c[2], c[3]), px(c[0], c[3]), py(c[0], c[3]),
    )
}

/** Where page point [x], [y] is on the photo with corners [full], as fractions (s across, t down). */
fun photoAt(full: FloatArray, x: Float, y: Float): Pair<Float, Float> {
    val ux = full[2] - full[0]; val uy = full[3] - full[1]
    val vx = full[6] - full[0]; val vy = full[7] - full[1]
    val det = ux * vy - uy * vx
    if (kotlin.math.abs(det) < 1e-6f) return 0f to 0f
    val dx = x - full[0]; val dy = y - full[1]
    return (dx * vy - dy * vx) / det to (ux * dy - uy * dx) / det
}

/** Tiny growable float list (x, y pairs). */
private class FloatList {
    private var a = FloatArray(64)
    var size = 0; private set
    fun add(x: Float, y: Float) {
        if (size + 2 > a.size) a = a.copyOf(a.size * 2)
        a[size++] = x; a[size++] = y
    }
    fun clear() { size = 0 }
    fun toArray() = a.copyOf(size)
}

/** Even-odd ray casting; [poly] is x, y pairs, implicitly closed. */
private fun inPolygon(poly: FloatArray, x: Float, y: Float): Boolean {
    var c = false
    val n = poly.size / 2
    var j = n - 1
    for (i in 0 until n) {
        val xi = poly[i * 2]; val yi = poly[i * 2 + 1]
        val xj = poly[j * 2]; val yj = poly[j * 2 + 1]
        if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) c = !c
        j = i
    }
    return c
}

private fun segDist(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val dx = bx - ax
    val dy = by - ay
    val l2 = dx * dx + dy * dy
    val t = if (l2 == 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0f, 1f)
    return hypot(px - (ax + t * dx), py - (ay + t * dy))
}

/** Closed outline of a rounded rectangle as a polyline (corners as short arcs). */
fun roundRectPts(l: Float, t: Float, r: Float, b: Float, rad: Float): FloatArray {
    val rr = rad.coerceIn(0f, minOf(r - l, b - t) / 2)
    if (rr < 0.05f) return floatArrayOf(l, t, r, t, r, b, l, b, l, t)
    val seg = 10
    val out = FloatArray((4 * (seg + 1) + 1) * 2)
    var n = 0
    // corner centres clockwise from top-right, each arc sweeping a quarter turn
    val cs = arrayOf(floatArrayOf(r - rr, t + rr, -90f), floatArrayOf(r - rr, b - rr, 0f), floatArrayOf(l + rr, b - rr, 90f), floatArrayOf(l + rr, t + rr, 180f))
    for (c in cs) {
        for (k in 0..seg) {
            val a = Math.toRadians((c[2] + 90.0 * k / seg))
            out[n++] = c[0] + rr * kotlin.math.cos(a).toFloat()
            out[n++] = c[1] + rr * kotlin.math.sin(a).toFloat()
        }
    }
    out[n++] = out[0]; out[n++] = out[1]
    return out
}

fun polyPath(p: FloatArray): Path = Path().apply {
    if (p.size < 2) return@apply
    moveTo(p[0], p[1])
    if (p.size == 2) { lineTo(p[0] + 0.01f, p[1]); return@apply }
    // an outline that ends where it began is closed, so its first corner is joined like the rest
    val closed = p.size >= 8 && hypot(p[p.size - 2] - p[0], p[p.size - 1] - p[1]) < 0.01f
    val end = if (closed) p.size - 2 else p.size
    var i = 2
    while (i + 1 < end) { lineTo(p[i], p[i + 1]); i += 2 }
    if (closed) close()
}

/** Quadratic smoothing through the midpoints, so finger jitter turns into a clean line. */
fun smoothPath(p: FloatArray): Path = Path().apply {
    if (p.size < 2) return@apply
    moveTo(p[0], p[1])
    if (p.size == 2) { lineTo(p[0] + 0.01f, p[1]); return@apply }
    if (p.size == 4) { lineTo(p[2], p[3]); return@apply }
    var i = 2
    while (i + 3 < p.size) {
        quadTo(p[i], p[i + 1], (p[i] + p[i + 2]) / 2, (p[i + 1] + p[i + 3]) / 2)
        i += 2
    }
    lineTo(p[p.size - 2], p[p.size - 1])
}

/** One undoable step: strokes taken away and strokes put in (a drawn line, an erase, a cut). */
private class InkChange(val removed: List<InkStroke>, val added: List<InkStroke>, val recolor: Boolean = false)

/** Markup session: tools, strokes over the page renders, the stroke being drawn, undo/redo. */
@Stable
class InkSession {
    var active by mutableStateOf(false)
    var tool by mutableStateOf(InkTool.Pen)
    val colors = mutableStateMapOf<InkTool, Int>().apply { InkTool.entries.forEach { put(it, it.defaultColor) } }
    /** Current width per tool (see [InkTool.widths] for units); presets or anything the slider sets. */
    val widthOf = mutableStateMapOf<InkTool, Float>().apply { InkTool.entries.forEach { put(it, it.widths[1]) } }
    /**
     * The stepless slider's own width per tool. A quick size leaves it where it was: touching the
     * slider, or the preview dot beside it, takes it back ([useSlider]).
     */
    val sliderW = mutableStateMapOf<InkTool, Float>().apply { InkTool.entries.forEach { put(it, it.widths[1]) } }
    /** The width in use per tool: one of the quick sizes (0–4, see [quickWidths]) or the slider's (-1). */
    val widthPick = mutableStateMapOf<InkTool, Int>().apply { InkTool.entries.forEach { put(it, 2) } }

    /** The quick sizes: the slider's two ends and the three usual widths. */
    fun quickWidths(t: InkTool) = floatArrayOf(t.minW, t.widths[0], t.widths[1], t.widths[2], t.maxW)

    fun pickQuick(t: InkTool, i: Int) {
        widthPick[t] = i
        widthOf[t] = quickWidths(t)[i]
    }

    fun useSlider(t: InkTool, w: Float = sliderW[t] ?: t.widths[1]) {
        sliderW[t] = w
        widthPick[t] = -1
        widthOf[t] = w
    }
    /** Eraser mode: false = whole strokes, true = only what the circle covers. */
    var pixelEraser by mutableStateOf(false)
    /** Colour panel page: 0 swatches, 1 spectrum, 2 sliders. */
    var colorMode by mutableIntStateOf(0)
    /** Scaling a selection from a corner keeps its proportions (each new selection starts so, see [pick]). */
    var lockAspect by mutableStateOf(false)

    /** Tool settings as one line, for keeping them between sessions (reads state: snapshot-tracked). */
    fun dump(): String = buildString {
        append("v1|").append(tool.name).append('|').append(if (pixelEraser) 1 else 0).append('|').append(colorMode)
        InkTool.entries.forEach { t ->
            append('|').append(t.name).append(',').append(color(t)).append(',').append(width(t))
            append(',').append(sliderW[t] ?: width(t)).append(',').append(widthPick[t] ?: -1)
        }
    }

    fun restore(line: String?) {
        val parts = line?.split('|') ?: return
        if (parts.size < 4 || parts[0] != "v1") return
        runCatching {
            InkTool.entries.firstOrNull { it.name == parts[1] }?.let { tool = it }
            pixelEraser = parts[2] == "1"
            colorMode = parts[3].toInt().coerceIn(0, 2)
            for (p in parts.drop(4)) {
                val f = p.split(',')
                val t = InkTool.entries.firstOrNull { it.name == f[0] } ?: continue
                colors[t] = f[1].toInt()
                val w = f[2].toFloat().coerceIn(t.minW, t.maxW)
                widthOf[t] = w
                if (f.size >= 5) {
                    sliderW[t] = f[3].toFloat().coerceIn(t.minW, t.maxW)
                    widthPick[t] = f[4].toInt().coerceIn(-1, 4)
                } else {
                    // kept before the slider had a width of its own: a quick size if it is one
                    sliderW[t] = w
                    widthPick[t] = quickWidths(t).indexOfFirst { kotlin.math.abs(it - w) < 1e-3f }
                }
            }
        }
    }

    /**
     * Strokes drawn over the page renders: unsaved ones, ones loaded back out of the document for
     * editing, and saved ones whose page bitmap does not show them yet.
     */
    val strokes = mutableStateListOf<InkStroke>()
    private val undoStack = ArrayList<InkChange>()
    private val redoStack = ArrayList<InkChange>()
    var canUndo by mutableStateOf(false); private set
    var canRedo by mutableStateOf(false); private set
    /** Something changed since the last save. */
    var dirty by mutableStateOf(false); private set

    /** Pages whose saved markup has been loaded back into [strokes] this session. */
    val loadedPages = HashSet<Int>()

    // stroke in progress
    var livePage = -1; private set
    private var live = FloatArray(256)
    private var liveN = 0
    val livePath = Path()
    var liveVersion by mutableIntStateOf(0); private set
    /** Held still: the live stroke became a straight line whose end follows the finger. */
    var straight = false; private set
    /**
     * The straight line caught level (1) or upright (2), 0 free: dragged within a few degrees of
     * either it locks there (only its length follows the finger), and lets go once the finger's
     * angle is well away again. [axisTick] is told each time (a light tick).
     */
    private var axis = 0
    var axisTick: (() -> Unit)? = null
    /** Pixel eraser circle on screen while a finger is down (screen px), null otherwise. */
    var eraserAt by mutableStateOf<Offset?>(null)
    /** What the file's text marks say (the file holds only their outlines); set by the reader. */
    var texts: TextBook? = null

    /** The selection is one inserted text: it can be edited. */
    val textSelected: InkStroke? get() = selection.singleOrNull()?.takeIf { it.text != null }

    /** The text mark as it was when its dialog opened, and as it is shown now (see [previewText]). */
    private var textOrig: InkStroke? = null
    private var textNow: InkStroke? = null

    /** [s] shows [t] for now (same place, size, turn and colour), still selected; [endText] keeps or undoes it. */
    fun previewText(s: InkStroke, t: InkText) {
        if (textOrig !== s) { textOrig = s; textNow = s }
        val cur = textNow ?: return
        val i = strokes.indexOf(cur)
        if (i < 0) return
        val next = cur.withText(t)
        strokes[i] = next
        textNow = next
        showText(next)
    }

    /** The dialog closed: [keep] the text shown (one undo step) or put back what was there. */
    fun endText(keep: Boolean) {
        val orig = textOrig ?: return
        val cur = textNow ?: orig
        textOrig = null; textNow = null
        if (cur === orig) return
        val i = strokes.indexOf(cur)
        if (i < 0) return
        val same = cur.text?.text == orig.text?.text && cur.text?.weight == orig.text?.weight
        if (keep && !same) push(InkChange(listOf(orig), listOf(cur)))
        else { strokes[i] = orig; showText(orig) }
    }

    private fun showText(s: InkStroke) {
        val t = s.text ?: return
        selection = listOf(s)
        // a turned box keeps its turn, round the new text's middle
        frame = frame?.let { f ->
            val (cx, cy) = t.centre()
            val k = t.scale()
            val w = RectF().also { t.outlinesAt0().computeBounds(it, true) }
            SelFrame(cx, cy, w.width() / 2 * k + 1f, w.height() / 2 * k + 1f, f.angle)
        }
    }

    /** Lasso selection (strokes on one page) and the move/scale being applied to it by a drag. */
    var selection by mutableStateOf<List<InkStroke>>(emptyList()); private set
    val xform = android.graphics.Matrix()
    var xformVersion by mutableIntStateOf(0); private set
    var moving by mutableStateOf(false); private set
    private var moveX = 0f
    private var moveY = 0f
    /**
     * The selection's box, which keeps the turn it was given (so it can be turned on from there);
     * null: the strokes' upright bounds.
     */
    private var frame: SelFrame? = null
    /** Turning by the handle beside the box: round [anchorX], [anchorY] (the box centre). */
    var rotating = false; private set
    private var startAngle = 0f
    /** What the drag is doing to the box: its turn (degrees) and its scale along its own sides. */
    private var dragTurn = 0f
    private var dragKx = 1f
    private var dragKy = 1f
    /** The box's turn when the drag began. */
    private var frameAngle = 0f
    /** Caught at a quarter turn (0°, 90°, …), so a mark can be put straight again; ticks once. */
    private var rotSnapped = false
    /** Scaling from a corner: the opposite corner stays put. NaN when moving. */
    private var anchorX = Float.NaN
    private var anchorY = 0f
    private var cornerX = 0f
    private var cornerY = 0f
    /** The box's half sides when the drag began, and the smallest side it may be scaled down to (points). */
    private var startHw = 0f
    private var startHh = 0f
    private var minSide = 0f
    private var gestureRemoved = ArrayList<InkStroke>()
    private var gestureAdded = ArrayList<InkStroke>()

    /** Cropping the selected photo: its whole picture shows, the part kept is [liveCrop]. */
    var cropping by mutableStateOf(false); private set
    private var cropLive = floatArrayOf(0f, 0f, 1f, 1f)
    var cropVersion by mutableIntStateOf(0); private set
    /** What the finger moves: 0–3 a corner (top left on, clockwise), 4–7 a side (top on), 8 the whole part; −1 none. */
    private var cropDrag = -1
    private var cropStart = FloatArray(4)
    private var cropDownS = 0f
    private var cropDownT = 0f

    /** The one photo selected, which can be cropped. */
    val canCrop: Boolean get() = selection.singleOrNull()?.let { it.image != null && it.other == null } == true

    /** The selection can be turned: not with another app's stamp in it (its box stays upright, see [OtherStamp]). */
    val canTurn: Boolean get() = selection.none { it.other != null }

    /** The selection can be copied: not another app's stamp (it would be ours then, or two of one). */
    val canCopy: Boolean get() = selection.any { it.other == null }
    val cropTarget: InkStroke? get() = if (cropping) selection.singleOrNull()?.takeIf { it.image != null } else null
    fun liveCrop(): FloatArray = cropLive

    /** Into cropping the selected photo, or out of it (keeping what was set). */
    fun toggleCrop() {
        if (cropping) { commitCrop(); return }
        val s = selection.singleOrNull()?.takeIf { it.image != null } ?: return
        cropLive = s.crop?.copyOf() ?: floatArrayOf(0f, 0f, 1f, 1f)
        cropping = true
        frame = null
        cropVersion++
    }

    private fun commitCrop() {
        val s = cropTarget
        cropping = false
        cropDrag = -1
        cropVersion++
        if (s == null) return
        val next = s.withCrop(cropLive)
        if (next === s) return
        val i = strokes.indexOf(s)
        if (i >= 0) strokes[i] = next
        push(InkChange(listOf(s), listOf(next)))
        selection = listOf(next)
        frame = null
    }

    fun color(t: InkTool = tool) = colors[t] ?: t.defaultColor
    fun width(t: InkTool = tool) = widthOf[t] ?: t.widths[1]

    fun selectionBounds(): RectF? {
        val sel = selection
        if (sel.isEmpty()) return null
        cropTarget?.let { s ->
            val q = s.fullQuad
            return RectF(q[0], q[1], q[0], q[1]).also { r -> for (k in 1 until 4) r.union(q[k * 2], q[k * 2 + 1]) }
        }
        val sp = sel[0].page
        val s = laidOut()
        return RectF(sel[0].bounds).also { r ->
            sel.forEach { st ->
                if (st.page == sp || s == null) r.union(st.bounds)
                else r.union(RectF(st.bounds).also { b -> s.map(st.page, sp).mapRect(b) })
            }
        }
    }

    /** The selection's box: turned as far as it has been turned, else upright round the strokes. */
    fun selectionFrame(): SelFrame? {
        if (cropping) return null
        frame?.let { if (selection.isNotEmpty()) return it }
        // a photo: its own (maybe turned) box
        selection.singleOrNull()?.takeIf { it.image != null }?.let { s -> photoFrame(s.pts)?.let { return it } }
        val b = selectionBounds() ?: return null
        return SelFrame(b.centerX(), b.centerY(), b.width() / 2, b.height() / 2, 0f)
    }

    fun clearSelection() {
        cropping = false
        cropDrag = -1
        selection = emptyList()
        frame = null
        moving = false
        rotating = false
        xform.reset()
        xformVersion++
    }

    /**
     * A new selection: whatever it is (a photo, a shape, lines taken with the lasso), it scales
     * with its proportions, unless all of it was unlocked before ([InkStroke.free]).
     */
    private fun pick(list: List<InkStroke>) {
        selection = list
        frame = null
        lockAspect = list.isEmpty() || !list.all { it.free }
    }

    /** The lock on the selection's proportions switched: it stays with what is selected. */
    fun toggleLockAspect() {
        lockAspect = !lockAspect
        val f = !lockAspect
        for (s in selection) if (s.free != f) { s.free = f; dirty = true }
    }

    /** The selection has something with a colour (not only photos). */
    val selectionColored: Boolean get() = selection.any { it.image == null }

    /** Duplicate of the selection, nudged down-right, becomes the selection. */
    fun copySelection() {
        val sel = selection.filter { it.other == null }
        if (sel.isEmpty()) return
        val dup = sel.map { it.moved(12f, 12f) }
        val f = frame?.let { SelFrame(it.cx + 12f, it.cy + 12f, it.hw, it.hh, it.angle) }
        strokes.addAll(dup)
        push(InkChange(emptyList(), dup))
        selection = dup
        frame = f
    }

    /** Puts new marks on the page (shape, text, signature) and selects them for placing. */
    fun insert(list: List<InkStroke>) {
        if (list.isEmpty()) return
        strokes.addAll(list)
        push(InkChange(emptyList(), list))
        tool = InkTool.Lasso
        pick(list)
    }

    /** The selection is one rounded rectangle: its corner radius can be changed. */
    val roundSelected: InkStroke? get() = selection.singleOrNull()?.takeIf { it.round != null }
    private var radiusOrig: InkStroke? = null

    /** Live corner-radius change; the whole drag becomes one undo step in [endRadius]. */
    fun previewRadius(r: Float) {
        val cur = roundSelected ?: return
        if (radiusOrig == null) radiusOrig = cur
        val next = cur.withRadius(r)
        val i = strokes.indexOf(cur)
        if (i >= 0) strokes[i] = next
        selection = listOf(next)
        frame = null
    }

    fun endRadius() {
        val orig = radiusOrig ?: return
        radiusOrig = null
        val cur = roundSelected ?: return
        if (cur !== orig) push(InkChange(listOf(orig), listOf(cur)))
    }

    /** The selection is (one or more) signatures: their line weight can be changed. */
    val sigSelected: Boolean get() = selection.isNotEmpty() && selection.all { it.sig && it.image == null && it.shape == null }
    private var weightOrig: List<InkStroke>? = null

    /** The selected signatures' line weight now (their first stroke's). */
    val sigWeight: Float get() = selection.firstOrNull()?.width ?: 1f

    /** Live line-weight change, every stroke in step with the first; one undo step in [endSigWeight]. */
    fun previewSigWeight(w: Float) {
        if (!sigSelected) return
        val cur = selection
        if (weightOrig == null) weightOrig = cur
        val k = w / cur[0].width.coerceAtLeast(0.01f)
        val next = cur.map { it.withWidth(it.width * k) }
        cur.forEachIndexed { j, st -> val i = strokes.indexOf(st); if (i >= 0) strokes[i] = next[j] }
        selection = next
    }

    fun endSigWeight() {
        val orig = weightOrig ?: return
        weightOrig = null
        val cur = selection
        if (cur.size == orig.size && cur.indices.any { cur[it] !== orig[it] }) push(InkChange(orig, cur))
    }

    /** Some of the selection is a closed shape, which can be filled or left as an outline. */
    val canFill: Boolean get() = selection.any { it.closed }

    /** Every closed shape in the selection is filled. */
    val selectionFilled: Boolean get() = selection.filter { it.closed }.let { it.isNotEmpty() && it.all { s -> s.fill } }

    /** Fills the selection's closed shapes, or (all filled already) makes them outlines again. */
    fun toggleFill() {
        val sel = selection
        val to = !selectionFilled
        val next = sel.map { if (it.closed && it.fill != to) it.withFill(to) else it }
        if (next.indices.none { next[it] !== sel[it] }) return
        sel.forEachIndexed { k, st ->
            val i = strokes.indexOf(st)
            if (i >= 0) strokes[i] = next[k]
        }
        push(InkChange(sel, next))
        selection = next
    }

    /** Gives the selection another colour; picks in a row (dragging on the spectrum) are one undo step. */
    fun recolorSelection(c: Int) {
        val sel = selection
        if (sel.isEmpty() || sel.all { it.color == c }) return
        val next = sel.map { it.withColor(c) }
        sel.forEachIndexed { k, st ->
            val i = strokes.indexOf(st)
            if (i >= 0) strokes[i] = next[k]
        }
        val last = undoStack.lastOrNull()
        if (last != null && last.recolor && last.added == sel) {
            undoStack[undoStack.size - 1] = InkChange(last.removed, next, recolor = true)
            redoStack.clear()
            dirty = true
        } else {
            push(InkChange(sel, next, recolor = true))
        }
        selection = next
    }

    fun deleteSelection() {
        val sel = selection
        android.util.Log.i("LumiliPDF", "delete selection: ${sel.size} marks")
        if (sel.isEmpty()) return
        strokes.removeAll(sel)
        clearSelection()
        push(InkChange(sel, emptyList()))
    }

    /**
     * What a touch at [x], [y] (the selection's own page's points) takes hold of: a corner (0–3,
     * clockwise from the box's own top left), the whole box ([GrabMove]), the turning handle
     * ([GrabTurn]), or nothing (-1). On a small box the corners' reach overlaps: the nearest one is
     * taken, and the middle (moving) wins where the finger is nearer to it than to any corner.
     */
    private fun grabAt(f: SelFrame, x: Float, y: Float, touchR: Float, pageW: Float): Int {
        val h = f.handle(touchR / 22f, pageW)
        if (canTurn && hypot(x - h[2], y - h[3]) <= touchR) return GrabTurn
        val c = f.corners(0f)
        var grab = -1
        var near = touchR
        for (k in 0 until 4) {
            val dk = hypot(x - c[k * 2], y - c[k * 2 + 1])
            if (dk <= near) { near = dk; grab = k }
        }
        if (grab >= 0 && hypot(x - f.cx, y - f.cy) < near) grab = -1
        if (grab >= 0) return grab
        val (lx, ly) = f.toLocal(x, y)
        val inside = kotlin.math.abs(lx) <= f.hw + touchR / 2 && kotlin.math.abs(ly) <= f.hh + touchR / 2
        return if (inside) GrabMove else -1
    }

    /** A touch at [x], [y] of [page] would take hold of the selection (see [grabAt]). */
    fun grabs(page: Int, x: Float, y: Float, touchR: Float, pageW: Float): Boolean {
        if (selection.isEmpty() || cropping) return false
        val f = selectionFrame() ?: return false
        val sp = selPage
        if (sp != page && laidOut() == null) return false
        val q = mapPt(page, sp, x, y)
        return grabAt(f, q[0], q[1], touchR, pageW) >= 0
    }

    // ---- marks past their own page

    /** The pages as laid out, for marks reaching past their own page; null: each page on its own. */
    var space: PageSpace? = null
    private fun laidOut() = space?.takeIf { it.ready() }

    /** The page the drag's points come in (see [begin]); the selection's box is on [selPage]. */
    private var movePage = 0

    /** Page [from]'s point [x], [y] in page [to]'s points. */
    private fun mapPt(from: Int, to: Int, x: Float, y: Float): FloatArray {
        val p = floatArrayOf(x, y)
        if (from != to) laidOut()?.map(from, to)?.mapPoints(p)
        return p
    }

    /** The page the selection's box is measured on: its first mark's (-1: nothing selected). */
    val selPage: Int get() = selection.firstOrNull()?.page ?: -1

    /** What the drag does to [st], in its own page's points: [xform] carried over from [selPage]. */
    fun moveMatrix(st: InkStroke): android.graphics.Matrix {
        val sel = selPage
        val s = laidOut()
        if (st.page == sel || s == null) return xform
        return android.graphics.Matrix(s.map(st.page, sel)).apply { postConcat(xform); postConcat(s.map(sel, st.page)) }
    }

    /** Pages [st] (with bounds [b]) reaches past its own, in page order; empty when it stays on its page. */
    fun reach(st: InkStroke, b: RectF = st.bounds): IntRange {
        val s = laidOut() ?: return IntRange.EMPTY
        if (b.top >= 0f && b.bottom <= s.height(st.page)) return IntRange.EMPTY
        return s.pagesAt(st.page, b.top, b.bottom)
    }

    /** Marks shown on pages besides their own just now (where they are being dragged to, while dragged), with the pages they reach. */
    fun crossing(): List<Pair<InkStroke, IntRange>> {
        if (laidOut() == null) return emptyList()
        val sel = if (moving) selection.toHashSet() else emptySet()
        val out = ArrayList<Pair<InkStroke, IntRange>>()
        val crop = cropTarget
        for (st in strokes) {
            val b = if (st in sel && st !== crop) RectF(st.bounds).also { moveMatrix(st).mapRect(it) }
            // cropping: the whole photo is shown (faint), so as far as it goes
            else if (st === crop) quadBounds(st.fullQuad).also { it.union(st.bounds) }
            else st.bounds
            val r = reach(st, b)
            if (!r.isEmpty()) out += st to r
        }
        return out
    }

    private fun quadBounds(q: FloatArray) = RectF(q[0], q[1], q[0], q[1]).also { r ->
        var k = 2
        while (k + 1 < q.size) { r.union(q[k], q[k + 1]); k += 2 }
    }

    /** Pages the live stroke (the lasso's line) reaches, its own included. */
    fun liveReach(): IntRange {
        val s = laidOut() ?: return IntRange.EMPTY
        if (livePage < 0) return IntRange.EMPTY
        val b = RectF().also { livePath.computeBounds(it, true) }
        return s.pagesAt(livePage, b.top, b.bottom)
    }

    /**
     * [st] as written into the other pages it reaches: each page gets a copy, which shows the part
     * on it (the page cuts off the rest), so any reader sees the mark go over. Read back, a copy
     * is told by its middle lying on another page ([isCopy]) and left out: the mark itself is on
     * that page. Never part of a signature (a signature's strokes share one stamp).
     */
    fun ghostsOf(st: InkStroke): List<InkStroke> {
        // another app's stamp is one annotation on one page: what reaches past it is cut off there
        if (st.other != null) return emptyList()
        val s = laidOut() ?: return emptyList()
        return reach(st).filter { it != st.page }.map { q -> st.onPage(q, s.map(st.page, q), sig = false) }
    }

    /** A mark read back from page [st].page is a copy of one on another page (see [ghostsOf]). */
    fun isCopy(st: InkStroke): Boolean = homeOf(st) != st.page

    /** The page holding [st]'s middle: where it belongs. */
    fun homeOf(st: InkStroke): Int {
        val s = laidOut() ?: return st.page
        return s.pageAt(st.page, st.bounds.centerY()).coerceIn(0, s.count() - 1)
    }

    /** [st] on the page holding its middle (the same place on the screen). */
    private fun rehome(st: InkStroke): InkStroke {
        val s = laidOut() ?: return st
        val h = homeOf(st)
        return if (h == st.page) st else st.onPage(h, s.map(st.page, h))
    }

    /**
     * [touchR]: how close (points) a touch must be to a selection corner to grab it (22 dp: a dp
     * in points is touchR / 22, for where the turning handle sits); [pageW]: the page's width in points.
     */
    fun begin(page: Int, x: Float, y: Float, eraseR: Float, touchR: Float = 8f, pageW: Float = Float.MAX_VALUE) {
        livePage = page
        straight = false
        snappedShape = false
        liveSmooth = true
        dismissTouch = false
        if (cropping) {
            val s = cropTarget
            // on the part of the photo on another page too: measured on the photo's own page
            if (s != null && (s.page == page || laidOut() != null)) {
                val at = mapPt(page, s.page, x, y)
                val x = at[0]
                val y = at[1]
                val full = s.fullQuad
                val q = cropQuad(full, cropLive)
                var which = (0 until 4).indexOfFirst { k -> hypot(x - q[k * 2], y - q[k * 2 + 1]) <= touchR }
                if (which < 0) {
                    for (k in 0 until 4) {
                        val j = (k + 1) % 4
                        if (segDist(x, y, q[k * 2], q[k * 2 + 1], q[j * 2], q[j * 2 + 1]) <= touchR * 0.6f) { which = 4 + k; break }
                    }
                }
                if (which < 0 && inPolygon(q, x, y)) which = 8
                // on the faint rest of the photo: nothing (cropping stays)
                if (which < 0 && inPolygon(full, x, y)) which = 9
                if (which >= 0) {
                    cropDrag = which
                    cropStart = cropLive.copyOf()
                    val (s0, t0) = photoAt(full, x, y)
                    cropDownS = s0; cropDownT = t0
                    return
                }
            }
            // a touch away from the photo: done cropping (and on as any touch beside the selection)
            commitCrop()
        }
        // A selection (lasso, inserted, or a shape just drawn) can be moved or scaled with any tool,
        // from wherever its box is (on another page too: measured on the selection's own page).
        if (selection.isNotEmpty()) {
            val f = selectionFrame()
            val sp = selPage
            val q = if (f != null && (sp == page || laidOut() != null)) mapPt(page, sp, x, y) else null
            val hit = if (f != null && q != null) grabAt(f, q[0], q[1], touchR, pageW) else -1
            if (f != null && q != null && hit >= 0) {
                val gx = q[0]; val gy = q[1]
                movePage = page
                dragTurn = 0f; dragKx = 1f; dragKy = 1f
                frameAngle = f.angle
                moving = true
                if (hit == GrabTurn) {
                    rotating = true
                    rotSnapped = false
                    anchorX = f.cx; anchorY = f.cy
                    startAngle = Math.toDegrees(kotlin.math.atan2(gy - anchorY, gx - anchorX).toDouble()).toFloat()
                } else {
                    startHw = f.hw; startHh = f.hh
                    minSide = MinSelSide * touchR / 22f
                    moveX = gx; moveY = gy
                    if (hit < 4) {
                        val c = f.corners(0f)
                        val o = (hit + 2) % 4
                        cornerX = c[hit * 2]; cornerY = c[hit * 2 + 1]; anchorX = c[o * 2]; anchorY = c[o * 2 + 1]
                    } else {
                        anchorX = Float.NaN
                    }
                }
                xform.reset()
                xformVersion++
                return
            }
            clearSelection()
            dismissTouch = tool != InkTool.Lasso
        }
        if (tool == InkTool.Eraser) {
            gestureRemoved = ArrayList()
            gestureAdded = ArrayList()
            erase(x, y, eraseR)
            return
        }
        liveN = 0
        add(x, y)
        livePath.reset()
        livePath.moveTo(x, y)
        livePath.lineTo(x + 0.01f, y)
        liveVersion++
    }

    fun extend(xIn: Float, yIn: Float, minStep: Float, eraseR: Float) {
        var x = xIn
        var y = yIn
        if (livePage < 0) return
        if (cropDrag >= 0) {
            // the finger's page to the photo's own
            val p = cropTarget?.let { mapPt(livePage, it.page, x, y) } ?: floatArrayOf(x, y)
            dragCrop(p[0], p[1])
            return
        }
        if (moving) {
            // the finger's page to the selection's own
            if (movePage != selPage) mapPt(movePage, selPage, x, y).let { x = it[0]; y = it[1] }
            if (rotating) {
                val a = Math.toDegrees(kotlin.math.atan2(y - anchorY, x - anchorX).toDouble()).toFloat()
                var turn = a - startAngle
                // caught within a few degrees of a quarter turn (of the box itself: upright again)
                val total = frameAngle + turn
                val quarter = Math.round(total / 90f) * 90f
                val snap = kotlin.math.abs(total - quarter) < RotateCatch
                if (snap) turn = quarter - frameAngle
                dragTurn = turn
                if (snap != rotSnapped) {
                    rotSnapped = snap
                    if (snap) axisTick?.invoke()
                }
                xform.setRotate(turn, anchorX, anchorY)
            } else if (anchorX.isNaN()) {
                xform.setTranslate(x - moveX, y - moveY)
            } else if (lockAspect) {
                // one factor: how far along the corner's diagonal the finger is
                val ex = cornerX - anchorX
                val ey = cornerY - anchorY
                val l2 = ex * ex + ey * ey
                val k = if (l2 < 0.25f) 1f else (((x - anchorX) * ex + (y - anchorY) * ey) / l2)
                    .coerceAtLeast(floorOf(kotlin.math.max(startHw, startHh)))
                dragKx = k; dragKy = k
                xform.setScale(k, k, anchorX, anchorY)
            } else {
                // along the box's own sides (it may be turned)
                val r = Math.toRadians(-frameAngle.toDouble())
                val cs = kotlin.math.cos(r).toFloat(); val sn = kotlin.math.sin(r).toFloat()
                fun lx(px: Float, py: Float) = (px - anchorX) * cs - (py - anchorY) * sn
                fun ly(px: Float, py: Float) = (px - anchorX) * sn + (py - anchorY) * cs
                fun k(cur: Float, c: Float, half: Float) = if (kotlin.math.abs(c) < 0.5f) 1f else (cur / c).coerceAtLeast(floorOf(half))
                dragKx = k(lx(x, y), lx(cornerX, cornerY), startHw)
                dragKy = k(ly(x, y), ly(cornerX, cornerY), startHh)
                xform.setRotate(-frameAngle, anchorX, anchorY)
                xform.postScale(dragKx, dragKy, anchorX, anchorY)
                xform.postRotate(frameAngle, anchorX, anchorY)
            }
            xformVersion++
            return
        }
        if (tool == InkTool.Eraser) { erase(x, y, eraseR); return }
        if (snappedShape) return
        if (straight) {
            lineTo(x, y)
            return
        }
        if (hypot(x - live[liveN - 2], y - live[liveN - 1]) < minStep) return
        add(x, y)
        livePath.set(smoothPath(live.copyOf(liveN)))
        liveVersion++
    }

    /** The kept part follows the finger: a corner, a side, or all of it; never off the photo or tiny. */
    private fun dragCrop(x: Float, y: Float) {
        val s = cropTarget ?: return
        val full = s.fullQuad
        val (fs, ft) = photoAt(full, x, y)
        val ds = fs - cropDownS
        val dt = ft - cropDownT
        // at least 12 points each way
        val ms = (12f / hypot(full[2] - full[0], full[3] - full[1]).coerceAtLeast(1f)).coerceAtMost(0.5f)
        val mt = (12f / hypot(full[6] - full[0], full[7] - full[1]).coerceAtLeast(1f)).coerceAtMost(0.5f)
        val a = cropStart
        val c = a.copyOf()
        fun left() { c[0] = (a[0] + ds).coerceIn(0f, a[2] - ms) }
        fun right() { c[2] = (a[2] + ds).coerceIn(a[0] + ms, 1f) }
        fun top() { c[1] = (a[1] + dt).coerceIn(0f, a[3] - mt) }
        fun bottom() { c[3] = (a[3] + dt).coerceIn(a[1] + mt, 1f) }
        when (cropDrag) {
            0 -> { left(); top() }
            1 -> { right(); top() }
            2 -> { right(); bottom() }
            3 -> { left(); bottom() }
            4 -> top()
            5 -> right()
            6 -> bottom()
            7 -> left()
            9 -> return
            else -> {
                val sx = ds.coerceIn(-a[0], 1f - a[2])
                val sy = dt.coerceIn(-a[1], 1f - a[3])
                c[0] = a[0] + sx; c[2] = a[2] + sx; c[1] = a[1] + sy; c[3] = a[3] + sy
            }
        }
        cropLive = c
        cropVersion++
    }

    /**
     * The least scale for a side [half] long (half its length): down to [minSide], no further; a
     * side already shorter (a thin line's height) is not made shorter still.
     */
    private fun floorOf(half: Float): Float = if (2 * half <= minSide) 1f else minSide / (2 * half)

    /** Length of the live stroke so far, in points. */
    fun liveLength(): Float {
        var d = 0f
        var i = 0
        while (i + 3 < liveN) { d += hypot(live[i + 2] - live[i], live[i + 3] - live[i + 1]); i += 2 }
        return d
    }

    /** The live stroke was recognised as a shape: it stays put until the finger lifts. */
    private var snappedShape = false
    private var liveSmooth = true
    /** This touch began by dismissing a selection (a mere tap then draws nothing). */
    private var dismissTouch = false

    /**
     * Finger rested: a closed stroke becomes a clean circle/ellipse, triangle or rectangle; an
     * open one a straight line from its start to [x], [y] (whose end then follows the finger).
     * False when a closed stroke matches no shape (left as drawn).
     */
    fun snap(x: Float, y: Float): Boolean {
        if (livePage < 0 || moving || cropDrag >= 0 || tool == InkTool.Eraser || tool == InkTool.Lasso || straight) return false
        val raw = live.copyOf(liveN)
        if (ShapeFit.isClosed(raw)) {
            val shape = ShapeFit.fit(raw) ?: return false
            if (shape.size > live.size) live = FloatArray(shape.size)
            shape.copyInto(live)
            liveN = shape.size
            straight = true
            snappedShape = true
            liveSmooth = false
            livePath.set(polyPath(shape))
            liveVersion++
            return true
        }
        straighten(x, y)
        return true
    }

    /** Turn the live stroke into a straight line from its start to [x], [y]. */
    private fun straighten(x: Float, y: Float) {
        straight = true
        liveN = 4
        axis = 0
        // caught level / upright right away: no tick on top of the snap's own
        lineTo(x, y, tick = false)
    }

    /** The straight line's end to where the finger is: held level or upright near either. */
    private fun lineTo(x: Float, y: Float, tick: Boolean = true) {
        val dx = x - live[0]
        val dy = y - live[1]
        // too short to tell an angle: leave the lock as it is
        if (hypot(dx, dy) > 6f) {
            // how far off level / upright the finger is, in degrees
            val a = Math.toDegrees(kotlin.math.atan2(kotlin.math.abs(dy), kotlin.math.abs(dx)).toDouble()).toFloat()
            val offLevel = a
            val offUpright = 90f - a
            val next = when (axis) {
                1 -> if (offLevel > AxisRelease) 0 else 1
                2 -> if (offUpright > AxisRelease) 0 else 2
                else -> when {
                    offLevel < AxisCatch -> 1
                    offUpright < AxisCatch -> 2
                    else -> 0
                }
            }
            if (next != axis) {
                // straight from one lock to the other (a big swing) still ticks once
                axis = next
                if (tick) axisTick?.invoke()
            }
        }
        val ex = if (axis == 2) live[0] else x
        val ey = if (axis == 1) live[1] else y
        live[2] = ex; live[3] = ey
        livePath.reset(); livePath.moveTo(live[0], live[1]); livePath.lineTo(ex, ey)
        liveVersion++
    }

    fun end() {
        if (livePage < 0) return
        if (cropDrag >= 0) {
            cropDrag = -1
        } else if (moving) {
            val sel = selection
            if (!xform.isIdentity) {
                val f = selectionFrame()
                val from = selPage
                val moved = sel.map { rehome(it.transformed(moveMatrix(it))) }
                sel.forEachIndexed { k, st ->
                    val i = strokes.indexOf(st)
                    if (i >= 0) strokes[i] = moved[k]
                }
                push(InkChange(sel, moved))
                selection = moved
                // the box goes along: moved, scaled along its sides, turned
                frame = f?.let {
                    val c = floatArrayOf(it.cx, it.cy).also { p -> xform.mapPoints(p) }
                    // measured on the first mark's page, which may have changed with it
                    val to = moved.first().page
                    val k = if (to == from) 1f else laidOut()?.map(from, to)?.mapRadius(1f) ?: 1f
                    val c2 = mapPt(from, to, c[0], c[1])
                    SelFrame(c2[0], c2[1], it.hw * dragKx * k, it.hh * dragKy * k, it.angle + dragTurn)
                }
            }
            moving = false
            rotating = false
            xform.reset()
            xformVersion++
        } else if (tool == InkTool.Eraser) {
            if (gestureRemoved.isNotEmpty() || gestureAdded.isNotEmpty()) push(InkChange(gestureRemoved, gestureAdded))
        } else if (tool == InkTool.Lasso) {
            val poly = live.copyOf(liveN)
            pick(select(livePage, poly))
            android.util.Log.i("LumiliPDF", "lasso p$livePage: ${selection.size} of ${strokes.count { it.page == livePage }} marks")
            // other apps' stamps it takes are looked for next (see [adopt])
            lastLasso = livePage to poly
            lassoSeq++
        } else if (dismissTouch && liveLength() < 3f) {
            // a tap that only dismissed the selection: no dot
        } else {
            // a line written on past its page belongs to the page holding its middle (as a moved mark)
            val s = rehome(InkStroke(livePage, tool, color(), width(), live.copyOf(liveN), smooth = liveSmooth))
            strokes += s
            push(InkChange(emptyList(), listOf(s)))
            // a closed shape the finger rested on comes out selected, ready to move or resize
            if (snappedShape) pick(listOf(s))
        }
        cancel()
    }

    fun cancel() {
        livePage = -1
        dismissTouch = false
        liveN = 0
        straight = false
        axis = 0
        snappedShape = false
        liveSmooth = true
        eraserAt = null
        gestureRemoved = ArrayList()
        gestureAdded = ArrayList()
        livePath.reset()
        liveVersion++
    }

    /** Strokes on [page] the lasso touches at all: any of their points inside it, or its line running over them. */
    private fun select(page: Int, poly: FloatArray): List<InkStroke> {
        if (poly.size < 2) return emptyList()
        // the lasso's line, sampled finely enough not to step over a thin stroke
        val line = FloatList()
        line.add(poly[0], poly[1])
        var j = 0
        while (j + 3 < poly.size) {
            val ax = poly[j]; val ay = poly[j + 1]; val bx = poly[j + 2]; val by = poly[j + 3]
            val n = ceil(hypot(bx - ax, by - ay) / 1.5f).toInt().coerceAtLeast(1)
            for (k in 1..n) {
                val t = k.toFloat() / n
                line.add(ax + (bx - ax) * t, ay + (by - ay) * t)
            }
            j += 2
        }
        val samples = line.toArray()
        // pages the lasso reaches: marks there are measured on the lasso's page (and those of the
        // lasso's page reaching over to them too), so one mark over two pages is taken whole
        val s = laidOut()
        val lassoB = RectF(poly[0], poly[1], poly[0], poly[1]).also { r -> var i = 2; while (i + 1 < poly.size) { r.union(poly[i], poly[i + 1]); i += 2 } }
        val reached = s?.pagesAt(page, lassoB.top, lassoB.bottom) ?: page..page
        fun taken(st: InkStroke, toLasso: android.graphics.Matrix?, toStroke: android.graphics.Matrix?): Boolean {
            if (poly.size >= 6) {
                val pp = st.probe.copyOf()
                toLasso?.mapPoints(pp)
                var i = 0
                while (i < pp.size) { if (inPolygon(poly, pp[i], pp[i + 1])) return true; i += 2 }
            }
            val sm = if (toStroke == null) samples else samples.copyOf().also { toStroke.mapPoints(it) }
            var i = 0
            while (i < sm.size) { if (st.hit(sm[i], sm[i + 1], 1f)) return true; i += 2 }
            return false
        }
        return strokes.filter { st ->
            if (st.savedGen != 0) return@filter false
            if (st.page == page) return@filter taken(st, null, null)
            if (s == null || (st.page !in reached && page !in reach(st))) return@filter false
            taken(st, s.map(st.page, page), s.map(page, st.page))
        }.sortedBy { if (it.page == page) 0 else 1 } // the box is measured on the lasso's page
    }

    private fun erase(x: Float, y: Float, r: Float) {
        // a photo stays: erasing what was written over it must not take it away (delete it from its menu)
        // marks reaching over from other pages are erased where they show here, in their own points
        val sp = laidOut()
        val hit = ArrayList<Pair<InkStroke, FloatArray>>()
        for (st in strokes) {
            if (st.savedGen != 0 || st.image != null) continue
            val at = if (st.page == livePage) floatArrayOf(x, y, r)
            else if (sp != null && livePage in reach(st)) {
                val m = sp.map(livePage, st.page)
                floatArrayOf(x, y).also { m.mapPoints(it) }.let { floatArrayOf(it[0], it[1], m.mapRadius(r)) }
            } else continue
            if (st.hit(at[0], at[1], at[2])) hit += st to at
        }
        if (hit.isEmpty()) return
        for ((s, at) in hit) {
            val pieces = if (pixelEraser) s.cut(at[0], at[1], at[2]) else emptyList()
            val i = strokes.indexOf(s)
            strokes.removeAt(i)
            strokes.addAll(i, pieces)
            // A piece cut earlier in this same gesture was never in the document: just forget it.
            if (!gestureAdded.remove(s)) gestureRemoved += s
            gestureAdded += pieces
        }
    }

    private fun add(x: Float, y: Float) {
        if (liveN + 2 > live.size) live = live.copyOf(live.size * 2)
        live[liveN++] = x
        live[liveN++] = y
    }

    private fun push(op: InkChange) {
        undoStack += op
        redoStack.clear()
        dirty = true
        sync()
    }

    fun undo() {
        val op = undoStack.removeLastOrNull() ?: return
        clearSelection()
        strokes.removeAll(op.added)
        strokes.addAll(op.removed)
        redoStack += op
        dirty = true
        sync()
    }

    fun redo() {
        val op = redoStack.removeLastOrNull() ?: return
        clearSelection()
        strokes.removeAll(op.removed)
        strokes.addAll(op.added)
        undoStack += op
        dirty = true
        sync()
    }

    private fun sync() {
        canUndo = undoStack.isNotEmpty()
        canRedo = redoStack.isNotEmpty()
    }

    /** Saved markup taken out of the document for editing: drawn by us until written back. */
    fun loaded(page: Int, list0: List<InkStroke>) {
        loadedPages += page
        // text read back as outlines: what it says, from [texts]
        val book = texts
        val list = if (book == null) list0 else list0.map { st -> book.find(st)?.let { st.withText(it, rebuild = false) } ?: st }
        // the saved copies still drawn over the page until it is rendered again: these are them
        if (list.isNotEmpty()) strokes.removeAll { it.page == page && it.savedGen != 0 }
        // in page order, before the marks of later pages: which of two marks from different pages
        // is on top (where one reaches the other's page) does not depend on which page was taken
        // out first
        val at = strokes.indexOfFirst { it.page > page }
        if (at < 0) strokes.addAll(list) else strokes.addAll(at, list)
    }

    /** The last lasso (its page and line) and a count of lassos drawn, for other apps' stamps it takes ([adopt]). */
    var lastLasso: Pair<Int, FloatArray>? = null; private set
    var lassoSeq by mutableIntStateOf(0); private set

    /** Pages the last lasso reaches. */
    fun lassoPages(): IntRange {
        val (page, poly) = lastLasso ?: return IntRange.EMPTY
        if (poly.size < 2) return IntRange.EMPTY
        val b = RectF(poly[0], poly[1], poly[0], poly[1]).also { r -> var i = 2; while (i + 1 < poly.size) { r.union(poly[i], poly[i + 1]); i += 2 } }
        return laidOut()?.pagesAt(page, b.top, b.bottom) ?: page..page
    }

    /** The last lasso takes [o] (as it takes a photo: a corner or the middle inside it, or its line over the box). */
    fun lassoTakes(o: OtherStamp): Boolean {
        val (page, poly) = lastLasso ?: return false
        if (poly.size < 2) return false
        val s = laidOut()
        if (o.page != page && s == null) return false
        val q = o.quad.copyOf()
        val probe = q + floatArrayOf((q[0] + q[4]) / 2, (q[1] + q[5]) / 2)
        if (o.page != page) s!!.map(o.page, page).mapPoints(probe)
        val box = probe.copyOf(8)
        if (poly.size >= 6) {
            var i = 0
            while (i + 1 < probe.size) { if (inPolygon(poly, probe[i], probe[i + 1])) return true; i += 2 }
        }
        var j = 0
        while (j + 3 < poly.size) {
            val ax = poly[j]; val ay = poly[j + 1]; val bx = poly[j + 2]; val by = poly[j + 3]
            val n = ceil(hypot(bx - ax, by - ay) / 1.5f).toInt().coerceAtLeast(1)
            for (k in 0..n) {
                val t = k.toFloat() / n
                if (inPolygon(box, ax + (bx - ax) * t, ay + (by - ay) * t)) return true
            }
            j += 2
        }
        return poly.size == 2 && inPolygon(box, poly[0], poly[1])
    }

    /**
     * Other apps' stamps the lasso [seq] took, taken up (see PdfDoc.liftOthers): marks now, not a
     * change (nothing to undo, nothing to save yet). Selected with what the lasso took of ours,
     * unless a newer lasso or a drag came first.
     */
    fun adopt(list: List<InkStroke>, seq: Int) {
        if (list.isEmpty()) return
        for (st in list) {
            val at = strokes.indexOfFirst { it.page > st.page }
            if (at < 0) strokes += st else strokes.add(at, st)
        }
        if (seq == lassoSeq && !moving && livePage < 0 && !cropping) {
            pick(selection + list)
        }
    }

    /** Strokes that belong in the document but are not in it now. */
    fun pending(): List<InkStroke> = strokes.filter { it.savedGen == 0 }

    /** The strokes are in the document again as of render generation [gen]: history ends here. */
    fun markSaved(list: List<InkStroke>, gen: Int) {
        clearSelection()
        texts?.written(loadedPages + list.map { it.page }, list)
        list.forEach { it.savedGen = gen }
        undoStack.clear()
        redoStack.clear()
        loadedPages.clear()
        dirty = false
        sync()
    }

    /**
     * Drop saved strokes once the page bitmaps show them ([shown]: the generation a page is shown
     * rendered at). A mark reaching onto another page goes only when that page shows its copy too:
     * its own page may be drawn first, and the part over there would go missing for a moment.
     */
    fun pruneSaved(shown: (Int) -> Int) {
        val gone = strokes.filter { st ->
            st.savedGen != 0 && shown(st.page) >= st.savedGen && reach(st).all { shown(it) >= st.savedGen }
        }
        if (gone.isEmpty()) return
        val set = gone.toHashSet()
        strokes.removeAll { it in set }
    }
}

/**
 * Where the pages lie relative to each other (one under another), for marks that reach past their
 * own page: drawn on the next page too, moved over, written into both.
 */
interface PageSpace {
    fun ready(): Boolean
    fun count(): Int
    /** Page [p]'s height in points. */
    fun height(p: Int): Float
    /** From page [from]'s points to page [to]'s. */
    fun map(from: Int, to: Int): android.graphics.Matrix
    /** Pages that page [from]'s heights [y0] to [y1] (its points, maybe past it) lie on. */
    fun pagesAt(from: Int, y0: Float, y1: Float): IntRange
    /** The page page [from]'s height [y] lies on (a gap between pages split halfway). */
    fun pageAt(from: Int, y: Float): Int
}

/** Draws ink in page coordinates onto a canvas already translated/scaled to the page. */
class InkPainter {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** Dashed outline (lasso path or selection box); [unit] is one screen dp in page points. */
    fun drawDashed(canvas: Canvas, path: Path, color: Int, unit: Float) {
        dash.color = color
        dash.strokeWidth = 1.6f * unit
        dash.pathEffect = android.graphics.DashPathEffect(floatArrayOf(5f * unit, 4f * unit), 0f)
        canvas.drawPath(path, dash)
    }

    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val handleRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF0A84FF.toInt() }

    private val stalk = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF0A84FF.toInt() }

    /** The selection's colour (box, handles, a photo's crop frame): the theme colour. */
    var accent: Int
        get() = stalk.color
        set(c) { stalk.color = c; handleRing.color = c }

    /** The turning handle: a short line up from the box's top edge to a knob with a dot. */
    fun drawRotateHandle(canvas: Canvas, fromX: Float, fromY: Float, x: Float, y: Float, unit: Float) {
        stalk.strokeWidth = 1.4f * unit
        canvas.drawLine(fromX, fromY, x, y, stalk)
        drawHandle(canvas, x, y, unit)
        handleDot.color = handleRing.color
        canvas.drawCircle(x, y, 2.2f * unit, handleDot)
    }
    private val handleDot = Paint(Paint.ANTI_ALIAS_FLAG)

    fun drawHandle(canvas: Canvas, x: Float, y: Float, unit: Float) {
        canvas.drawCircle(x, y, 6f * unit, handleFill)
        handleRing.strokeWidth = 1.8f * unit
        canvas.drawCircle(x, y, 6f * unit, handleRing)
    }

    private val photoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val photoMatrix = android.graphics.Matrix()

    fun draw(canvas: Canvas, s: InkStroke, dark: Boolean) {
        val img = s.image
        if (img != null) {
            // as it is in any page colour: a photo is not ink
            drawPhoto(canvas, s, s.crop, 255)
            return
        }
        draw(canvas, s.path, s.tool, s.color, s.width, dark, s.fill)
    }

    /** [s]'s photo placed by its whole-picture corners, only the part [c] of it, at [alpha]. */
    private fun drawPhoto(canvas: Canvas, s: InkStroke, c: FloatArray?, alpha: Int) {
        val img = s.other?.sharper ?: s.image ?: return
        val w = img.width.toFloat(); val h = img.height.toFloat()
        val q = s.fullQuad
        photoMatrix.setPolyToPoly(floatArrayOf(0f, 0f, w, 0f, 0f, h), 0, floatArrayOf(q[0], q[1], q[2], q[3], q[6], q[7]), 0, 3)
        photoPaint.alpha = alpha
        canvas.save()
        canvas.concat(photoMatrix)
        if (c != null) canvas.clipRect(c[0] * w, c[1] * h, c[2] * w, c[3] * h)
        canvas.drawBitmap(img, 0f, 0f, photoPaint)
        canvas.restore()
        photoPaint.alpha = 255
    }

    /** Cropping [s]: the whole photo faint, the part [c] kept clear, framed, with handles ([unit]: a dp). */
    fun drawCropping(canvas: Canvas, s: InkStroke, c: FloatArray, unit: Float) {
        drawPhoto(canvas, s, null, 80)
        drawPhoto(canvas, s, c, 255)
        val q = cropQuad(s.fullQuad, c)
        val box = Path().apply { moveTo(q[0], q[1]); lineTo(q[2], q[3]); lineTo(q[4], q[5]); lineTo(q[6], q[7]); close() }
        stalk.strokeWidth = 1.6f * unit
        canvas.drawPath(box, stalk)
        for (k in 0 until 4) drawHandle(canvas, q[k * 2], q[k * 2 + 1], unit)
        // the sides' middles: a short bar along each side
        stalk.strokeWidth = 4f * unit
        stalk.strokeCap = Paint.Cap.ROUND
        for (k in 0 until 4) {
            val j = (k + 1) % 4
            val mx = (q[k * 2] + q[j * 2]) / 2; val my = (q[k * 2 + 1] + q[j * 2 + 1]) / 2
            val dx = q[j * 2] - q[k * 2]; val dy = q[j * 2 + 1] - q[k * 2 + 1]
            val l = hypot(dx, dy).coerceAtLeast(0.01f)
            val e = 7f * unit
            canvas.drawLine(mx - dx / l * e, my - dy / l * e, mx + dx / l * e, my + dy / l * e, stalk)
        }
        stalk.strokeCap = Paint.Cap.BUTT
    }

    fun draw(canvas: Canvas, path: Path, tool: InkTool, color: Int, width: Float, dark: Boolean, fill: Boolean = false) {
        // The highlighter blends (multiply/screen) so it stays under the text, at the opacity it is
        // saved with: the same as in the file (PdfStampFix gives it the blend there too).
        paint.color = (color and 0x00FFFFFF) or (tool.alpha shl 24)
        paint.strokeWidth = width
        paint.strokeCap = if (tool == InkTool.Highlighter) Paint.Cap.SQUARE else Paint.Cap.ROUND
        paint.blendMode = if (tool == InkTool.Highlighter) (if (dark) BlendMode.SCREEN else BlendMode.MULTIPLY) else null
        // a filled shape keeps its outline's width, so it is as big filled as it was empty
        paint.style = if (!fill) Paint.Style.STROKE else if (width > 0f) Paint.Style.FILL_AND_STROKE else Paint.Style.FILL
        canvas.drawPath(path, paint)
    }
}

/** A selection box: centre, half width and height along its own sides, and its turn in degrees. */
class SelFrame(val cx: Float, val cy: Float, val hw: Float, val hh: Float, val angle: Float) {
    private val cs = kotlin.math.cos(Math.toRadians(angle.toDouble())).toFloat()
    private val sn = kotlin.math.sin(Math.toRadians(angle.toDouble())).toFloat()

    fun toWorld(lx: Float, ly: Float) = floatArrayOf(cx + lx * cs - ly * sn, cy + lx * sn + ly * cs)

    fun toLocal(x: Float, y: Float): Pair<Float, Float> {
        val dx = x - cx; val dy = y - cy
        return (dx * cs + dy * sn) to (-dx * sn + dy * cs)
    }

    /** Its corners, [pad] outside the box: top left, top right, bottom right, bottom left (its own). */
    fun corners(pad: Float): FloatArray {
        val w = hw + pad; val h = hh + pad
        return toWorld(-w, -h) + toWorld(w, -h) + toWorld(w, h) + toWorld(-w, h)
    }

    /**
     * The turning handle: where its line leaves the box, then the knob. Right of the box halfway
     * along (above it, the selection's menu would cover it); left when that is off the page's
     * right edge ([dp]: one dp in points; [pageW]: the page's width in points).
     */
    fun handle(dp: Float, pageW: Float): FloatArray {
        val edge = hw + 3f * dp
        val knob = toWorld(edge + RotateGap * dp, 0f)
        val side = if (knob[0] <= pageW - 4f * dp) 1f else -1f
        return toWorld(side * edge, 0f) + toWorld(side * (edge + RotateGap * dp), 0f)
    }
}

/** The box of a photo with corners [q] (null if it was skewed out of a rectangle), 1 point outside it. */
fun photoFrame(q: FloatArray): SelFrame? {
    val ux = q[2] - q[0]; val uy = q[3] - q[1]
    val vx = q[6] - q[0]; val vy = q[7] - q[1]
    val lu = hypot(ux, uy); val lv = hypot(vx, vy)
    if (lu < 0.01f || lv < 0.01f || kotlin.math.abs(ux * vx + uy * vy) > 0.02f * lu * lv) return null
    val angle = Math.toDegrees(kotlin.math.atan2(uy, ux).toDouble()).toFloat()
    return SelFrame((q[0] + q[4]) / 2, (q[1] + q[5]) / 2, lu / 2 + 1f, lv / 2 + 1f, angle)
}

/**
 * A selection is scaled down to no less than this many dp a side (at the zoom it is dragged at):
 * its corner handles stay apart enough to grab each one. Zoomed in it can be made smaller.
 */
private const val MinSelSide = 28f

/** [InkSession.grabAt]: the whole box, the turning handle (corners are 0–3). */
private const val GrabMove = 4
private const val GrabTurn = 5

/** The turning handle's distance from the selection box, in dp. */
const val RotateGap = 26f
/** A turn catches at a quarter turn within this many degrees. */
private const val RotateCatch = 4f

/** A straight line locks level / upright within this many degrees of it… */
private const val AxisCatch = 1f
/** …and lets go once the finger is this far off. */
private const val AxisRelease = 10f
