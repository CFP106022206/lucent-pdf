package app.lumilipdf

import android.graphics.RectF
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import kotlin.math.max
import kotlin.math.min

/**
 * Continuous vertical document. Layout is in "doc" pixels at zoom 1 (every page fits the
 * viewport width). Screen = doc * zoom - offset.
 */
@Stable
class ViewerState(initialPageCount: Int, firstPageW: Float, firstPageH: Float) {

    /** Changes when the pages are edited (see [setPages]). */
    var pageCount by mutableIntStateOf(initialPageCount); private set

    // Page sizes in PDF points (w,h pairs). Unknown pages borrow the first page's size until loaded.
    private var sizes = FloatArray(initialPageCount * 2).also {
        for (i in 0 until initialPageCount) {
            it[i * 2] = firstPageW; it[i * 2 + 1] = firstPageH
        }
    }

    var viewportW by mutableFloatStateOf(0f); private set
    var viewportH by mutableFloatStateOf(0f); private set
    var padTop by mutableFloatStateOf(0f); private set
    var padBottom by mutableFloatStateOf(0f); private set
    var margin = 0f; private set
    var gap = 0f; private set

    var zoom by mutableFloatStateOf(1f); private set
    var offX by mutableFloatStateOf(0f); private set
    var offY by mutableFloatStateOf(0f); private set

    /**
     * Rubber band past the top (> 0: the pages pulled down) or the end (< 0), screen px, as iOS's:
     * the pages are drawn moved by it, the offsets stay in range.
     */
    var bounce by mutableFloatStateOf(0f)

    /** The pages' fling, set by the PdfViewer showing them: the scrubber stops it and glides with it. */
    var fling: FlingController? = null

    /** The same sideways, past the left (> 0) or the right edge (< 0): only when zoomed in past the screen's width. */
    var bounceX by mutableFloatStateOf(0f)

    /** offY / offX as the pages are drawn (with the bounce): for anything placed on them or touching them. */
    val shownOffY: Float get() = offY - bounce
    val shownOffX: Float get() = offX - bounceX

    /** Bumped whenever the arrays below change, so draw code re-reads them. */
    var layoutVersion by mutableIntStateOf(0); private set
    var pageW = 0f; private set
    var tops = FloatArray(initialPageCount); private set
    var heights = FloatArray(initialPageCount); private set
    var docH = 0f; private set

    val minZoom = 1f
    val maxZoom = 8f

    fun ptsW(i: Int) = sizes[i * 2]
    fun ptsH(i: Int) = sizes[i * 2 + 1]

    val isReady get() = viewportW > 0f

    fun setViewport(w: Float, h: Float, top: Float, bottom: Float, marginPx: Float, gapPx: Float) {
        if (w == viewportW && h == viewportH && top == padTop && bottom == padBottom && gapPx == gap) return
        val first = !isReady
        val anchor = if (first) null else anchor()
        viewportW = w; viewportH = h; padTop = top; padBottom = bottom
        margin = marginPx; gap = gapPx
        relayout()
        if (first) {
            offY = minOffY
        } else if (anchor != null) {
            restoreAnchor(anchor)
        }
    }

    /** Fills in real page sizes for [from, from + n). Keeps the visible page where it is. */
    fun updateSizes(from: Int, data: FloatArray) {
        val anchor = if (isReady) anchor() else null
        data.copyInto(sizes, from * 2)
        if (isReady) {
            relayout()
            anchor?.let { restoreAnchor(it) }
        }
    }

    /**
     * The pages changed (管理页面): [data] holds every page's size (w,h pairs), [page] is shown at
     * the top afterwards.
     */
    fun setPages(data: FloatArray, page: Int) {
        resize(data.size / 2) { data.copyInto(it) }
        if (isReady) restoreAnchor(Anchor(page.coerceIn(0, pageCount - 1), 0f))
    }

    private fun resize(n: Int, fill: (FloatArray) -> Unit) {
        val anchor = if (isReady) anchor() else null
        val s = sizes.copyOf(n * 2)
        fill(s)
        sizes = s
        tops = FloatArray(n)
        heights = FloatArray(n)
        pageCount = n
        if (isReady) {
            relayout()
            anchor?.let { restoreAnchor(it) }
        } else layoutVersion++
    }

    private fun relayout() {
        pageW = viewportW - 2 * margin
        var y = 0f
        for (i in 0 until pageCount) {
            tops[i] = y
            heights[i] = pageW * sizes[i * 2 + 1] / sizes[i * 2]
            y += heights[i] + gap
        }
        docH = max(0f, y - gap)
        layoutVersion++
        clamp()
    }

    // ---- bounds ----
    val minOffY get() = -padTop
    val maxOffY get() = max(minOffY, docH * zoom - viewportH + padBottom)
    val maxOffX get() = max(0f, viewportW * zoom - viewportW)

    private fun clamp() {
        offX = offX.coerceIn(0f, maxOffX)
        offY = offY.coerceIn(minOffY, maxOffY)
    }

    // ---- gestures ----
    fun transform(centroid: Offset, pan: Offset, zoomChange: Float) {
        val newZoom = (zoom * zoomChange).coerceIn(minZoom * 0.85f, maxZoom)
        val docX = (centroid.x + offX) / zoom
        val docY = (centroid.y + offY) / zoom
        zoom = newZoom
        offX = docX * newZoom - centroid.x - pan.x
        offY = docY * newZoom - centroid.y - pan.y
        clampSoft()
    }

    /** During a pinch the zoom may dip below 1 for feedback; offsets still stay in range. */
    private fun clampSoft() {
        if (zoom >= 1f) {
            clamp()
        } else {
            offX = (viewportW * zoom - viewportW) / 2f
            offY = offY.coerceIn(minOffY, max(minOffY, docH * zoom - viewportH + padBottom))
        }
    }

    fun zoomTo(newZoom: Float, focus: Offset) {
        val docX = (focus.x + offX) / zoom
        val docY = (focus.y + offY) / zoom
        zoom = newZoom
        offX = docX * newZoom - focus.x
        offY = docY * newZoom - focus.y
        clampSoft()
    }

    /** Scrolls by a delta; returns how much was actually applied. */
    fun scrollX(d: Float): Float {
        val old = offX
        offX = (offX + d).coerceIn(0f, maxOffX)
        return offX - old
    }

    fun scrollY(d: Float): Float {
        val old = offY
        offY = (offY + d).coerceIn(minOffY, maxOffY)
        return offY - old
    }

    fun setOffsetY(y: Float) {
        offY = y.coerceIn(minOffY, maxOffY)
    }

    // ---- queries ----
    /** First page whose bottom is below doc y. */
    fun pageAtDocY(docY: Float): Int {
        var lo = 0
        var hi = pageCount - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (tops[mid] + heights[mid] < docY) lo = mid + 1 else hi = mid
        }
        return lo
    }

    fun visibleRange(): IntRange {
        if (!isReady || pageCount == 0) return IntRange.EMPTY
        val top = offY / zoom
        val bottom = (offY + viewportH) / zoom
        val first = pageAtDocY(top)
        var last = first
        while (last + 1 < pageCount && tops[last + 1] < bottom) last++
        return first..last
    }

    /** Page under the middle of the visible area. */
    val currentPage by derivedStateOf {
        if (!isReady || pageCount == 0) 0
        else {
            layoutVersion
            val mid = (offY + (padTop + viewportH - padBottom) / 2f) / zoom
            min(pageAtDocY(mid), pageCount - 1)
        }
    }

    data class Anchor(val page: Int, val fraction: Float)

    /** Page at the top of the visible area and how far down it we are. */
    fun anchor(): Anchor {
        val y = (offY + padTop) / zoom
        val p = pageAtDocY(y)
        val f = ((y - tops[p]) / max(1f, heights[p] + gap)).coerceIn(-1f, 1f)
        return Anchor(p, f)
    }

    fun restoreAnchor(a: Anchor) {
        val p = a.page.coerceIn(0, pageCount - 1)
        offY = (tops[p] + a.fraction * (heights[p] + gap)) * zoom - padTop
        clamp()
    }

    fun offsetForPage(page: Int): Float {
        val p = page.coerceIn(0, pageCount - 1)
        return (tops[p] * zoom - padTop).coerceIn(minOffY, maxOffY)
    }

    /** Offset that puts a rect (page points) in the middle of the visible area. */
    fun offsetForRect(page: Int, r: RectF): Offset {
        val sx = pageW / ptsW(page)
        val sy = heights[page] / ptsH(page)
        val cx = (margin + r.centerX() * sx) * zoom
        val cy = (tops[page] + r.centerY() * sy) * zoom
        val visibleMid = (padTop + viewportH - padBottom) / 2f
        return Offset(
            (cx - viewportW / 2f).coerceIn(0f, maxOffX),
            (cy - visibleMid).coerceIn(minOffY, maxOffY),
        )
    }

    fun setOffsets(x: Float, y: Float) {
        offX = x.coerceIn(0f, maxOffX)
        offY = y.coerceIn(minOffY, maxOffY)
    }

    /** Scroll fraction 0..1 for the page scrubber. */
    val scrollFraction: Float
        get() {
            val range = maxOffY - minOffY
            return if (range <= 0f) 0f else ((offY - minOffY) / range).coerceIn(0f, 1f)
        }

    fun scrollToFraction(f: Float) {
        offY = minOffY + f.coerceIn(0f, 1f) * (maxOffY - minOffY)
    }
}

/** The laid-out pages as [PageSpace]: one under another, all as wide as [ViewerState.pageW]. */
class ViewerSpace(private val st: ViewerState) : PageSpace {
    /** Document units per page point on page [i]. */
    private fun s(i: Int) = st.pageW / st.ptsW(i)

    override fun ready() = st.isReady && st.pageW > 0f && st.pageCount > 0

    override fun count() = st.pageCount

    override fun height(p: Int) = st.ptsH(p)

    override fun map(from: Int, to: Int): android.graphics.Matrix {
        val k = s(from) / s(to)
        return android.graphics.Matrix().apply {
            setScale(k, k)
            postTranslate(0f, (st.tops[from] - st.tops[to]) / s(to))
        }
    }

    override fun pagesAt(from: Int, y0: Float, y1: Float): IntRange {
        val d0 = st.tops[from] + y0 * s(from)
        val d1 = st.tops[from] + y1 * s(from)
        val first = st.pageAtDocY(d0)
        var last = st.pageAtDocY(d1)
        if (last > 0 && st.tops[last] > d1) last--
        return if (first > last) IntRange.EMPTY else first..last
    }

    override fun pageAt(from: Int, y: Float): Int {
        val d = st.tops[from] + y * s(from)
        val i = st.pageAtDocY(d)
        // in the gap above page i: the nearer page
        return if (i > 0 && d < st.tops[i] - st.gap / 2) i - 1 else i
    }
}
