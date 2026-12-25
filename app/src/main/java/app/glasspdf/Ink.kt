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
import kotlin.math.hypot

/** Markup tools, left to right as on the palette. Widths are in PDF points. */
enum class InkTool(val label: String, val defaultColor: Int, val widths: FloatArray, val alpha: Int) {
    Pen("钢笔", 0xFF1C1C1E.toInt(), floatArrayOf(1.2f, 2.2f, 3.6f), 255),
    Fineliner("细笔", 0xFF0A84FF.toInt(), floatArrayOf(0.6f, 1.0f, 1.6f), 255),
    Highlighter("荧光笔", 0xFFFFD60A.toInt(), floatArrayOf(8f, 13f, 19f), 96),
    Eraser("橡皮擦", 0xFFFF8FA3.toInt(), floatArrayOf(6f, 12f, 20f), 255),
    Pencil("铅笔", 0xFF3A3A3C.toInt(), floatArrayOf(0.7f, 1.2f, 2.0f), 200),
}

/** One finished stroke on one page; points are page coordinates in PDF points, origin top-left. */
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
    var i = 2
    while (i + 3 < p.size) {
        quadTo(p[i], p[i + 1], (p[i] + p[i + 2]) / 2, (p[i + 1] + p[i + 3]) / 2)
        i += 2
    }
    lineTo(p[p.size - 2], p[p.size - 1])
}

private sealed interface InkOp {
    class Added(val stroke: InkStroke) : InkOp
    class Removed(val strokes: List<InkStroke>) : InkOp
}

/** Markup session: tools, unsaved strokes, the stroke being drawn, undo/redo. */
@Stable
class InkSession {
    var active by mutableStateOf(false)
    var tool by mutableStateOf(InkTool.Pen)
    val colors = mutableStateMapOf<InkTool, Int>().apply { InkTool.entries.forEach { put(it, it.defaultColor) } }
    val sizes = mutableStateMapOf<InkTool, Int>().apply { InkTool.entries.forEach { put(it, 1) } }

    /** Strokes drawn over the page renders (unsaved, or saved but not yet in the page bitmap). */
    val strokes = mutableStateListOf<InkStroke>()
    private val undoStack = ArrayList<InkOp>()
    private val redoStack = ArrayList<InkOp>()
    var canUndo by mutableStateOf(false); private set
    var canRedo by mutableStateOf(false); private set
    var dirty by mutableStateOf(false); private set

    // stroke in progress
    var livePage = -1; private set
    private var live = FloatArray(256)
    private var liveN = 0
    val livePath = Path()
    var liveVersion by mutableIntStateOf(0); private set
    private var erased: MutableList<InkStroke>? = null

    fun color(t: InkTool = tool) = colors[t] ?: t.defaultColor
    fun width(t: InkTool = tool) = t.widths[sizes[t] ?: 1]

    fun begin(page: Int, x: Float, y: Float) {
        livePage = page
        if (tool == InkTool.Eraser) {
            erased = ArrayList()
            erase(x, y)
            return
        }
        liveN = 0
        add(x, y)
        livePath.reset()
        livePath.moveTo(x, y)
        livePath.lineTo(x + 0.01f, y)
        liveVersion++
    }

    fun extend(x: Float, y: Float, minStep: Float) {
        if (livePage < 0) return
        if (tool == InkTool.Eraser) { erase(x, y); return }
        val lx = live[liveN - 2]
        val ly = live[liveN - 1]
        if (hypot(x - lx, y - ly) < minStep) return
        add(x, y)
        livePath.set(smoothPath(live.copyOf(liveN)))
        liveVersion++
    }

    fun end() {
        if (livePage < 0) return
        if (tool == InkTool.Eraser) {
            erased?.takeIf { it.isNotEmpty() }?.let { push(InkOp.Removed(it)) }
            erased = null
        } else {
            val s = InkStroke(livePage, tool, color(), width(), live.copyOf(liveN))
            strokes += s
            push(InkOp.Added(s))
        }
        cancel()
    }

    fun cancel() {
        livePage = -1
        liveN = 0
        erased = null
        livePath.reset()
        liveVersion++
    }

    /** Eraser radius in points comes from the tool size. */
    private fun erase(x: Float, y: Float) {
        val r = width(InkTool.Eraser) / 2
        val hit = strokes.filter { it.savedGen == 0 && it.page == livePage && it.hit(x, y, r) }
        if (hit.isEmpty()) return
        strokes.removeAll(hit)
        erased?.addAll(hit)
    }

    private fun add(x: Float, y: Float) {
        if (liveN + 2 > live.size) live = live.copyOf(live.size * 2)
        live[liveN++] = x
        live[liveN++] = y
    }

    private fun push(op: InkOp) {
        undoStack += op
        redoStack.clear()
        sync()
    }

    fun undo() {
        val op = undoStack.removeLastOrNull() ?: return
        when (op) {
            is InkOp.Added -> strokes.remove(op.stroke)
            is InkOp.Removed -> strokes.addAll(op.strokes)
        }
        redoStack += op
        sync()
    }

    fun redo() {
        val op = redoStack.removeLastOrNull() ?: return
        when (op) {
            is InkOp.Added -> strokes += op.stroke
            is InkOp.Removed -> strokes.removeAll(op.strokes)
        }
        undoStack += op
        sync()
    }

    private fun sync() {
        canUndo = undoStack.isNotEmpty()
        canRedo = redoStack.isNotEmpty()
        dirty = strokes.any { it.savedGen == 0 }
    }

    /** Strokes not yet written into the document. */
    fun pending(): List<InkStroke> = strokes.filter { it.savedGen == 0 }

    /** The strokes are now in the document as of render generation [gen]: history ends here. */
    fun markSaved(list: List<InkStroke>, gen: Int) {
        list.forEach { it.savedGen = gen }
        undoStack.clear()
        redoStack.clear()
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
        // Highlighter darkens like a real marker on paper (light pages) instead of greying the text.
        paint.blendMode = if (tool == InkTool.Highlighter) (if (dark) BlendMode.SCREEN else BlendMode.MULTIPLY) else null
        canvas.drawPath(path, paint)
    }
}
