package app.glasspdf

import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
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
enum class InkTool(val label: String, val defaultColor: Int, val widths: FloatArray, val alpha: Int) {
    Pen("钢笔", 0xFF1C1C1E.toInt(), floatArrayOf(1.2f, 2.2f, 3.6f), 255),
    Fineliner("细笔", 0xFF0A84FF.toInt(), floatArrayOf(0.6f, 1.0f, 1.6f), 255),
    Highlighter("荧光笔", 0xFFFFD60A.toInt(), floatArrayOf(8f, 13f, 19f), 96),
    Eraser("橡皮擦", 0xFFFF8FA3.toInt(), floatArrayOf(16f, 28f, 46f), 255),
}

/** One stroke on one page; points are page coordinates in PDF points, origin top-left. */
class InkStroke(val page: Int, val tool: InkTool, val color: Int, val width: Float, val pts: FloatArray) {
    /** Set once the stroke has been written into the document (render generation that includes it). */
    var savedGen = 0

    val path: Path = smoothPath(pts)
    val bounds: RectF = RectF().also { r ->
        r.set(pts[0], pts[1], pts[0], pts[1])
        var i = 2
        while (i < pts.size) { r.union(pts[i], pts[i + 1]); i += 2 }
        r.inset(-width / 2 - 1f, -width / 2 - 1f)
    }

    /** Colour with the tool's transparency applied (as written into the PDF). */
    val argb: Int get() = (color and 0x00FFFFFF) or (tool.alpha shl 24)

    fun hit(x: Float, y: Float, r: Float): Boolean {
        if (x < bounds.left - r || x > bounds.right + r || y < bounds.top - r || y > bounds.bottom + r) return false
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
        val rr = r + width * 0.3f
        val step = (r / 3f).coerceAtLeast(0.3f)
        val out = ArrayList<InkStroke>()
        val run = FloatList()
        fun flush() {
            if (run.size >= 4) out += InkStroke(page, tool, color, width, run.toArray())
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

private fun segDist(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val dx = bx - ax
    val dy = by - ay
    val l2 = dx * dx + dy * dy
    val t = if (l2 == 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0f, 1f)
    return hypot(px - (ax + t * dx), py - (ay + t * dy))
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
private class InkChange(val removed: List<InkStroke>, val added: List<InkStroke>)

/** Markup session: tools, strokes over the page renders, the stroke being drawn, undo/redo. */
@Stable
class InkSession {
    var active by mutableStateOf(false)
    var tool by mutableStateOf(InkTool.Pen)
    val colors = mutableStateMapOf<InkTool, Int>().apply { InkTool.entries.forEach { put(it, it.defaultColor) } }
    val sizes = mutableStateMapOf<InkTool, Int>().apply { InkTool.entries.forEach { put(it, 1) } }
    /** Eraser mode: false = whole strokes, true = only what the circle covers. */
    var pixelEraser by mutableStateOf(false)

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
    /** Pixel eraser circle on screen while a finger is down (screen px), null otherwise. */
    var eraserAt by mutableStateOf<Offset?>(null)
    private var gestureRemoved = ArrayList<InkStroke>()
    private var gestureAdded = ArrayList<InkStroke>()

    fun color(t: InkTool = tool) = colors[t] ?: t.defaultColor
    fun width(t: InkTool = tool) = t.widths[sizes[t] ?: 1]

    fun begin(page: Int, x: Float, y: Float, eraseR: Float) {
        livePage = page
        straight = false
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

    fun extend(x: Float, y: Float, minStep: Float, eraseR: Float) {
        if (livePage < 0) return
        if (tool == InkTool.Eraser) { erase(x, y, eraseR); return }
        if (straight) {
            live[2] = x; live[3] = y
            livePath.reset(); livePath.moveTo(live[0], live[1]); livePath.lineTo(x, y)
            liveVersion++
            return
        }
        if (hypot(x - live[liveN - 2], y - live[liveN - 1]) < minStep) return
        add(x, y)
        livePath.set(smoothPath(live.copyOf(liveN)))
        liveVersion++
    }

    /** Length of the live stroke so far, in points. */
    fun liveLength(): Float {
        var d = 0f
        var i = 0
        while (i + 3 < liveN) { d += hypot(live[i + 2] - live[i], live[i + 3] - live[i + 1]); i += 2 }
        return d
    }

    /** Turn the live stroke into a straight line from its start to [x], [y]. */
    fun straighten(x: Float, y: Float) {
        if (livePage < 0 || tool == InkTool.Eraser || straight) return
        straight = true
        liveN = 4
        live[2] = x; live[3] = y
        livePath.reset(); livePath.moveTo(live[0], live[1]); livePath.lineTo(x, y)
        liveVersion++
    }

    fun end() {
        if (livePage < 0) return
        if (tool == InkTool.Eraser) {
            if (gestureRemoved.isNotEmpty() || gestureAdded.isNotEmpty()) push(InkChange(gestureRemoved, gestureAdded))
        } else {
            val s = InkStroke(livePage, tool, color(), width(), live.copyOf(liveN))
            strokes += s
            push(InkChange(emptyList(), listOf(s)))
        }
        cancel()
    }

    fun cancel() {
        livePage = -1
        liveN = 0
        straight = false
        eraserAt = null
        gestureRemoved = ArrayList()
        gestureAdded = ArrayList()
        livePath.reset()
        liveVersion++
    }

    private fun erase(x: Float, y: Float, r: Float) {
        val hit = strokes.filter { it.savedGen == 0 && it.page == livePage && it.hit(x, y, r) }
        if (hit.isEmpty()) return
        for (s in hit) {
            val pieces = if (pixelEraser) s.cut(x, y, r) else emptyList()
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
        strokes.removeAll(op.added)
        strokes.addAll(op.removed)
        redoStack += op
        dirty = true
        sync()
    }

    fun redo() {
        val op = redoStack.removeLastOrNull() ?: return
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
    fun loaded(page: Int, list: List<InkStroke>) {
        loadedPages += page
        strokes.addAll(list)
    }

    /** Strokes that belong in the document but are not in it now. */
    fun pending(): List<InkStroke> = strokes.filter { it.savedGen == 0 }

    /** The strokes are in the document again as of render generation [gen]: history ends here. */
    fun markSaved(list: List<InkStroke>, gen: Int) {
        list.forEach { it.savedGen = gen }
        undoStack.clear()
        redoStack.clear()
        loadedPages.clear()
        dirty = false
        sync()
    }

    /** Drop saved strokes once the page bitmap shows them (generation [gen] rendered for [page]). */
    fun pruneSaved(page: Int, gen: Int) {
        if (strokes.none { it.page == page && it.savedGen in 1..gen }) return
        strokes.removeAll { it.page == page && it.savedGen in 1..gen }
    }
}

/** Draws ink in page coordinates onto a canvas already translated/scaled to the page. */
class InkPainter {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var darkFilter: ColorMatrixColorFilter? = null

    fun setDark(matrix: FloatArray?) {
        darkFilter = matrix?.let { ColorMatrixColorFilter(it) }
    }

    fun draw(canvas: Canvas, path: Path, tool: InkTool, color: Int, width: Float, dark: Boolean) {
        // On screen the highlighter blends (multiply/screen) so it can be strong without hiding text.
        val a = if (tool == InkTool.Highlighter) 220 else tool.alpha
        paint.color = (color and 0x00FFFFFF) or (a shl 24)
        paint.strokeWidth = width
        paint.strokeCap = if (tool == InkTool.Highlighter) Paint.Cap.SQUARE else Paint.Cap.ROUND
        paint.colorFilter = if (dark) darkFilter else null
        paint.blendMode = if (tool == InkTool.Highlighter) (if (dark) BlendMode.SCREEN else BlendMode.MULTIPLY) else null
        canvas.drawPath(path, paint)
    }
}
