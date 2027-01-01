package app.lumilipdf

import android.graphics.Point
import android.graphics.RectF
import android.graphics.pdf.models.selection.PageSelection
import android.graphics.pdf.models.selection.SelectionBoundary
import android.icu.text.BreakIterator
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.LayerBackdrop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import java.util.Locale
import kotlin.math.roundToInt

/**
 * A text selection on one page: highlight [rects] (page points, one per line) and its [text].
 * From the page's own text layer ([native]) or from recognised text (characters [ocrA]..[ocrB]).
 */
class TextSel(
    val page: Int,
    val rects: List<RectF>,
    val text: String,
    val native: PageSelection? = null,
    val ocrA: Int = -1,
    val ocrB: Int = -1,
)

/** Recognised text of a page flattened to characters, each with its own box ([OcrWord.charBox]). */
private class OcrChars(page: OcrPage) {
    val chars = StringBuilder()
    val rects = ArrayList<RectF>()
    val line = ArrayList<Int>()
    val word = ArrayList<Int>()
    val lineStart = ArrayList<Int>()

    init {
        var wordNo = 0
        page.lines.forEachIndexed { li, l ->
            lineStart.add(chars.length)
            for (w in l.words) {
                w.text.forEachIndexed { ci, ch ->
                    if (!ch.isWhitespace()) {
                        chars.append(ch)
                        rects.add(w.charBox(ci))
                        line.add(li)
                        word.add(wordNo)
                    }
                }
                wordNo++
            }
        }
        lineStart.add(chars.length)
    }

    val size get() = chars.length

    /** Nearest character (distance to its box), or -1 when none is within [maxDist] points. */
    fun nearest(x: Float, y: Float, maxDist: Float = Float.MAX_VALUE): Int {
        var best = -1
        var bestD = Float.MAX_VALUE
        for (k in 0 until size) {
            val r = rects[k]
            val dx = if (x < r.left) r.left - x else if (x > r.right) x - r.right else 0f
            val dy = if (y < r.top) r.top - y else if (y > r.bottom) y - r.bottom else 0f
            // a line's own characters win over a neighbouring line at the same distance
            val d = dx * dx + 4f * dy * dy
            if (d < bestD) { bestD = d; best = k }
        }
        return if (best < 0 || bestD > maxDist * maxDist * 4f) -1 else best
    }

    fun text(a: Int, b: Int): String {
        val sb = StringBuilder()
        for (k in a..b) {
            if (k > a) {
                if (line[k] != line[k - 1]) sb.append('\n')
                else if (word[k] != word[k - 1] && isLatin(chars[k - 1]) && isLatin(chars[k])) sb.append(' ')
            }
            sb.append(chars[k])
        }
        return sb.toString()
    }

    fun lineRects(a: Int, b: Int): List<RectF> {
        val out = ArrayList<RectF>()
        var cur: RectF? = null
        for (k in a..b) {
            if (cur == null || line[k] != line[k - 1]) { cur = RectF(rects[k]); out.add(cur) } else cur.union(rects[k])
        }
        return out
    }

    private fun isLatin(c: Char) = c.code < 0x2E80
}

/**
 * Long-press text selection, iOS style: a word is picked, handles stretch it, the menu copies it.
 * All page access runs on the document thread; handle drags are conflated to the latest point.
 */
@Stable
class TextSelector(private val doc: PdfDoc, private val scope: CoroutineScope) {
    var sel by mutableStateOf<TextSel?>(null); private set
    /** 0 none, 1 start handle, 2 end handle. */
    var dragging by mutableStateOf(0); private set
    /** Counts fresh selections (a long press), so the edit menu can fade in again for each. */
    var picks by mutableStateOf(0); private set
    private val ocrCache = HashMap<Int, Pair<OcrPage, OcrChars>>()
    private val dragTarget = MutableStateFlow<Offset?>(null)
    private var fixed: SelectionBoundary? = null
    private var fixedOcr = -1

    init {
        scope.launch {
            dragTarget.collect { p ->
                val s = sel ?: return@collect
                if (p == null || dragging == 0) return@collect
                update(s, p)
            }
        }
    }

    fun clear() {
        sel = null
        dragging = 0
    }

    private fun ocrOf(page: Int): OcrChars? {
        val o = doc.ocr[page] ?: return null
        val c = ocrCache[page]
        if (c != null && c.first === o) return c.second
        return OcrChars(o).also { ocrCache[page] = o to it }
    }

    /** Selects the word at ([x], [y]) in page points; false when there is no text there. */
    suspend fun selectWord(page: Int, x: Float, y: Float): Boolean {
        val oc = ocrOf(page)
        // Recognised text first (a scan, or the pictures on a text page); else the text layer.
        val k = oc?.nearest(x, y, maxDist = 12f) ?: -1
        if (oc != null && k >= 0) {
            val (a, b) = wordAround(oc.chars.substring(oc.lineStart[oc.line[k]], oc.lineStart[oc.line[k] + 1]), k - oc.lineStart[oc.line[k]])
                .let { (s, e) -> oc.lineStart[oc.line[k]] + s to oc.lineStart[oc.line[k]] + e - 1 }
            sel = ocrSel(page, oc, a, b)
            picks++
            return true
        }
        // the word under the finger; on blank space, the nearest one (rings of growing radius)
        var raw: PageSelection? = null
        loop@ for (d in floatArrayOf(0f, 2f, 4f, 7f, 11f, 16f)) {
            val probes = if (d == 0f) listOf(x to y) else listOf(x - d to y, x + d to y, x to y - d, x to y + d)
            for ((px, py) in probes) {
                val pt = Point(px.roundToInt(), py.roundToInt())
                raw = runCatching { doc.selectText(page, SelectionBoundary(pt), SelectionBoundary(pt)) }.getOrNull()
                if (raw != null && nativeSel(page, raw) != null) break@loop
                raw = null
            }
        }
        val r = raw ?: return false
        val t = nativeSel(page, r) ?: return false
        sel = refine(page, r, x) ?: t
        picks++
        return true
    }

    /** Whole page. */
    fun selectAll() {
        val s = sel ?: return
        scope.launch {
            // A page with its own text selects that; recognised text only on a scanned page.
            val oc = ocrOf(s.page)
            if (oc != null && (s.ocrA >= 0 || doc.pageText(s.page).isBlank())) {
                if (oc.size > 0) sel = ocrSel(s.page, oc, 0, oc.size - 1)
                return@launch
            }
            val sz = doc.pageSizes(s.page, s.page + 1)
            runCatching {
                doc.selectText(s.page, SelectionBoundary(Point(0, 0)), SelectionBoundary(Point(sz[0].toInt(), sz[1].toInt())))
            }.getOrNull()?.let { r -> nativeSel(s.page, r)?.let { sel = it } }
        }
    }

    fun startDrag(handle: Int) {
        val s = sel ?: return
        dragging = handle
        fixed = s.native?.let { if (handle == 1) it.stop else it.start }
        fixedOcr = if (handle == 1) s.ocrB else s.ocrA
    }

    /** Drag target in page points. */
    fun dragTo(p: Offset) { dragTarget.value = p }

    fun endDrag() {
        dragging = 0
        dragTarget.value = null
    }

    private suspend fun update(s: TextSel, p: Offset) {
        val oc = ocrOf(s.page)
        if (oc != null && s.ocrA >= 0) {
            val k = oc.nearest(p.x, p.y)
            if (k < 0) return
            val a = minOf(k, fixedOcr)
            val b = maxOf(k, fixedOcr)
            sel = ocrSel(s.page, oc, a, b)
            return
        }
        val f = fixed ?: return
        val pt = SelectionBoundary(Point(p.x.roundToInt(), p.y.roundToInt()))
        val r = runCatching {
            if (dragging == 1) doc.selectText(s.page, pt, f) ?: doc.selectText(s.page, f, pt)
            else doc.selectText(s.page, f, pt) ?: doc.selectText(s.page, pt, f)
        }.getOrNull() ?: return
        if (dragging != 0) nativeSel(s.page, r)?.let { sel = it }
    }

    private fun ocrSel(page: Int, oc: OcrChars, a: Int, b: Int) =
        TextSel(page, oc.lineRects(a, b), oc.text(a, b), ocrA = a, ocrB = b)

    private fun nativeSel(page: Int, s: PageSelection): TextSel? {
        val contents = s.selectedTextContents
        val text = contents.joinToString("\n") { it.text }.trim()
        val rects = contents.flatMap { it.bounds }.filter { it.width() > 0f && it.height() > 0f }
        if (text.isEmpty() || rects.isEmpty()) return null
        return TextSel(page, rects, text, native = s)
    }

    private fun rawText(s: PageSelection) = s.selectedTextContents.joinToString("") { it.text }

    /**
     * pdfium's "word" runs to the next space or punctuation mark, which in Chinese is a phrase or a
     * whole line. Cut it to the dictionary word under the finger (ICU, the segmentation the system
     * text views use). pdfium reports the phrase by its edge points only, so the characters are
     * placed by width (CJK full width, the rest half) and the word is reselected by points, checked
     * against the expected text.
     */
    private suspend fun refine(page: Int, s: PageSelection, x: Float): TextSel? {
        val raw = rawText(s)
        val sp = s.start.point ?: return null
        val ep = s.stop.point ?: return null
        val n = raw.length
        if (n <= 1 || sp.y != ep.y || ep.x <= sp.x) return null
        if (s.selectedTextContents.sumOf { it.bounds.size } != 1) return null
        val units = FloatArray(n) { if (raw[it].code >= 0x2E80) 2f else 1f }
        val total = units.sum()
        val edges = FloatArray(n + 1)
        edges[0] = sp.x.toFloat()
        for (i in 0 until n) edges[i + 1] = edges[i] + (ep.x - sp.x) * units[i] / total
        val at = (0 until n).firstOrNull { x < edges[it + 1] } ?: (n - 1)
        var (ws, we) = wordAround(raw, at)
        if (raw.substring(ws, we).isBlank()) { ws = at; we = at + 1 }
        if (ws == 0 && we == n) return null
        val want = raw.substring(ws, we)
        val nudges = intArrayOf(0, 2, -2, 4)
        for (ds in nudges) for (de in nudges) {
            val a = Point((edges[ws] + 1 + ds).roundToInt(), sp.y)
            val b = Point((edges[we] - 1 + de).roundToInt(), sp.y)
            if (b.x <= a.x) continue
            val got = runCatching { doc.selectText(page, SelectionBoundary(a), SelectionBoundary(b)) }.getOrNull() ?: continue
            if (rawText(got) == want) return nativeSel(page, got)
        }
        return null
    }

    /** [start, end) of the word around character [i] of [line]. */
    private fun wordAround(line: String, i: Int): Pair<Int, Int> {
        if (line.isEmpty()) return 0 to 0
        val k = i.coerceIn(0, line.length - 1)
        val bi = BreakIterator.getWordInstance(Locale.CHINESE)
        bi.setText(line)
        var end = bi.following(k)
        if (end == BreakIterator.DONE) end = line.length
        var start = bi.previous()
        if (start == BreakIterator.DONE) start = 0
        if (start > k) start = k
        if (end <= k) end = k + 1
        return start to end
    }
}

/** The selection handles' drops (Android's teardrop: 22 dp across). */
private val HandleR = 11.dp
private val LoupeW = 124.dp
private val LoupeH = 82.dp
/** From the point being looked at up to the loupe's centre. */
private val LoupeLift = 74.dp
private const val LoupeZoom = 1.4f

/**
 * Highlight, the two handles (drag to stretch, with a glass loupe) and the edit menu, drawn above the
 * pages. Only the handles and the menu take touches.
 */
@Composable
fun TextSelectionLayer(
    selector: TextSelector,
    state: ViewerState,
    backdrop: LayerBackdrop,
    style: GlassStyle,
    topLimit: Float,
    bottomLimit: Float,
    onCopy: (String) -> Unit,
    onSearch: (String) -> Unit,
) {
    val s = selector.sel ?: return
    val density = LocalDensity.current
    fun sx(p: Int) = state.pageW * state.zoom / state.ptsW(p)
    fun sy(p: Int) = state.heights[p] * state.zoom / state.ptsH(p)
    fun left() = state.margin * state.zoom - state.shownOffX
    fun top(p: Int) = state.tops[p] * state.zoom - state.shownOffY
    fun toScreen(p: Int, x: Float, y: Float) = Offset(left() + x * sx(p), top(p) + y * sy(p))
    fun toPage(p: Int, o: Offset) = Offset((o.x - left()) / sx(p), (o.y - top(p)) / sy(p))

    // the middle of handle [h]'s drop, whose corner is on [corner]
    fun dropCentre(h: Int, corner: Offset): Offset {
        val r = HandleR.value * density.density
        return Offset(corner.x + if (h == 1) -r else r, corner.y + r)
    }

    fun DrawScope.paintSelection() {
        val cur = selector.sel ?: return
        val p = cur.page
        val selTint = style.pageAccent // the theme colour, as it shows on the page
        val selFill = selTint.copy(alpha = 0.25f)
        for (r in cur.rects) {
            val a = toScreen(p, r.left, r.top)
            val b = toScreen(p, r.right, r.bottom)
            drawRect(selFill, a, Size(b.x - a.x, b.y - a.y))
        }
        val first = cur.rects.first()
        val last = cur.rects.last()
        // Android's teardrops hanging under the line, their square corner on the selection's end
        val r = HandleR.toPx()
        val s = toScreen(p, first.left, first.bottom)
        drawCircle(selTint, r, Offset(s.x - r, s.y + r))
        drawRect(selTint, Offset(s.x - r, s.y), Size(r, r))
        val e = toScreen(p, last.right, last.bottom)
        drawCircle(selTint, r, Offset(e.x + r, e.y + r))
        drawRect(selTint, Offset(e.x, e.y), Size(r, r))
    }

    // glass loupe shown while a handle is dragged: page under [loupeAt], magnified, above the finger
    var loupeAt by remember { mutableStateOf<Offset?>(null) }
    var loupeLast by remember { mutableStateOf(Offset.Zero) }
    val loupeShown by animateFloatAsState(
        if (loupeAt != null) 1f else 0f,
        tween(if (loupeAt != null) 120 else 180),
        label = "loupe",
    )
    fun loupeTopLeft(at: Offset): Offset {
        val w = LoupeW.value * density.density
        val h = LoupeH.value * density.density
        val m = 8 * density.density
        val x = (at.x - w / 2).coerceIn(m, maxOf(m, state.viewportW - m - w))
        val y = (at.y - LoupeLift.value * density.density - h / 2).coerceAtLeast(m)
        return Offset(x, y)
    }

    // Jelly: drags behind one-sidedly along the way it moves, squashes against screen edges.
    val jelly = remember { DragJelly(LoupeW.value, LoupeH.value) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        val d = density.density
        jelly.run(
            d,
            head = { loupeTopLeft(loupeLast) },
            walls = {
                val tl = loupeTopLeft(loupeLast)
                val raw = Offset(loupeLast.x - LoupeW.value * d / 2, loupeLast.y - LoupeLift.value * d - LoupeH.value * d / 2)
                (loupeAt != null && kotlin.math.abs(raw.x - tl.x) > 0.5f) to (loupeAt != null && kotlin.math.abs(raw.y - tl.y) > 0.5f)
            },
        )
    }
    fun loupeSx() = (0.86f + 0.14f * loupeShown) * jelly.scaleX()
    fun loupeSy() = (0.86f + 0.14f * loupeShown) * jelly.scaleY()
    fun loupeShift() = jelly.shift(density.density)

    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) { paintSelection() }

        // touch targets for the handles (frozen in place while dragged, so finger coordinates stay put)
        for (handle in 1..2) {
            var frozen by remember { mutableStateOf<Offset?>(null) }
            val hit = 44.dp
            Box(
                Modifier
                    .offset {
                        val o = frozen ?: run {
                            val cur = selector.sel ?: return@offset IntOffset(-10000, 0)
                            val r = if (handle == 1) cur.rects.first() else cur.rects.last()
                            dropCentre(handle, if (handle == 1) toScreen(cur.page, r.left, r.bottom) else toScreen(cur.page, r.right, r.bottom))
                        }
                        val h = hit.toPx()
                        IntOffset((o.x - h / 2).roundToInt(), (o.y - h / 2).roundToInt())
                    }
                    .size(hit)
                    .pointerInput(handle) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            down.consume()
                            val cur = selector.sel ?: return@awaitEachGesture
                            val r = if (handle == 1) cur.rects.first() else cur.rects.last()
                            val anchor = if (handle == 1) toScreen(cur.page, r.left, r.bottom) else toScreen(cur.page, r.right, r.bottom)
                            val drop = dropCentre(handle, anchor)
                            frozen = drop
                            val h = hit.toPx()
                            val origin = Offset(drop.x - h / 2, drop.y - h / 2)
                            // aim at the middle of the line, not at the drop
                            val lineH = (r.bottom - r.top) * sy(cur.page)
                            val aim = Offset(0f, -lineH / 2)
                            val grab = origin + down.position - anchor
                            selector.startDrag(handle)
                            while (true) {
                                val e = awaitPointerEvent()
                                val ch = e.changes.firstOrNull { it.id == down.id } ?: break
                                if (!ch.pressed) break
                                ch.consume()
                                val finger = origin + ch.position
                                val target = finger - grab + aim
                                selector.dragTo(toPage(cur.page, target))
                                loupeAt = target
                                loupeLast = target
                            }
                            loupeAt = null
                            selector.endDrag()
                            frozen = null
                        }
                    },
            )
        }

        if (loupeShown > 0.001f) {
            Box(
                Modifier
                    .offset {
                        val tl = loupeTopLeft(loupeLast) + loupeShift()
                        IntOffset(tl.x.roundToInt(), tl.y.roundToInt())
                    }
                    .size(LoupeW, LoupeH)
                    .glassLoupe(backdrop, style, alpha = { loupeShown }, scaleX = { loupeSx() }, scaleY = { loupeSy() }) { drawPage ->
                        val at = loupeLast
                        val shift = loupeShift()
                        // drawn at the shifted place; the magnified view stays centred on the unshifted one
                        val tl = loupeTopLeft(at) + shift
                        val sx = loupeSx()
                        val sy = loupeSy()
                        // page point p is drawn at p - tl; on screen it must land at centre + zoom·(p - at)
                        // whatever shape the glass is in, so undo the layer's scale around the mapping
                        withTransform({
                            scale(1f / sx, 1f / sy, center)
                            translate(size.width / 2 - shift.x, size.height / 2 - shift.y)
                            scale(LoupeZoom, LoupeZoom, Offset.Zero)
                            translate(tl.x - at.x, tl.y - at.y)
                            scale(sx, sy, center) // drawPage comes already un-scaled by the backdrop; redo that first
                        }) {
                            drawPage()
                        }
                        withTransform({
                            scale(1f / sx, 1f / sy, center)
                            translate(size.width / 2 - shift.x, size.height / 2 - shift.y)
                            scale(LoupeZoom, LoupeZoom, Offset.Zero)
                            translate(tl.x - at.x, tl.y - at.y)
                        }) {
                            translate(-tl.x, -tl.y) { paintSelection() }
                        }
                    },
            )
        }

        // a fresh selection (long press elsewhere) starts the menu over, so it fades in again
        androidx.compose.runtime.key(selector.picks) {
            // edit menu above the selection, never below it (jumping under it got in the way)
            var menuSize by remember { mutableStateOf(IntSize.Zero) }
            // the selection's bounds on screen (null: none)
            fun bounds(): androidx.compose.ui.geometry.Rect? {
                val cur = selector.sel ?: return null
                val p = cur.page
                var t = Float.MAX_VALUE
                var b = -Float.MAX_VALUE
                var l = Float.MAX_VALUE
                var rr = -Float.MAX_VALUE
                for (r in cur.rects) {
                    val a = toScreen(p, r.left, r.top)
                    val z = toScreen(p, r.right, r.bottom)
                    t = minOf(t, a.y); b = maxOf(b, z.y); l = minOf(l, a.x); rr = maxOf(rr, z.x)
                }
                return androidx.compose.ui.geometry.Rect(l, t, rr, b)
            }
            val gap = 18 * density.density
            val handles = 2 * HandleR.value * density.density
            // where the menu's top goes: above the selection (0), or, for one reaching past the top
            // of the screen (全选 on a long page), inside it near the top, while it still covers
            // that place (2). Under it (1) is not used any more: no room above, no menu
            fun menuY(r: androidx.compose.ui.geometry.Rect, side: Int) = when (side) {
                0 -> r.top - gap - menuSize.height
                1 -> r.bottom + gap + handles
                else -> (maxOf(r.top, topLimit) + gap).coerceAtMost(r.bottom - gap - menuSize.height)
            }
            fun fits(r: androidx.compose.ui.geometry.Rect, side: Int): Boolean {
                val y = menuY(r, side)
                return y >= topLimit && y + menuSize.height <= bottomLimit &&
                    (side != 2 || y >= r.top) // inside: only while the selection is still under it
            }
            // the first side with room; kept while it shows (it follows the text as the page
            // scrolls, without jumping sides), chosen again once it is gone
            val wantSide by remember(topLimit, bottomLimit) {
                androidx.compose.runtime.derivedStateOf {
                    val r = bounds() ?: return@derivedStateOf 0
                    listOf(0, 2).firstOrNull { fits(r, it) } ?: 0
                }
            }
            var side by remember { mutableIntStateOf(wantSide) }
            val shown = remember { MutableTransitionState(false) }
            if (!shown.currentState && !shown.targetState) side = wantSide
            // scrolled so far it would leave the screen: it fades out instead, and back when the text is back
            val onScreen by remember(topLimit, bottomLimit) {
                androidx.compose.runtime.derivedStateOf {
                    val r = bounds() ?: return@derivedStateOf false
                    fits(r, side)
                }
            }
            shown.targetState = selector.dragging == 0 && onScreen
            EditMenu(
                shown, side == 1, backdrop, style,
                listOf(
                    stringResource(R.string.copy) to { onCopy(s.text) },
                    stringResource(R.string.select_all) to { selector.selectAll() },
                    stringResource(R.string.search) to { onSearch(s.text) },
                ),
                Modifier
                    .onSizeChanged { menuSize = it }
                    .offset {
                        val r = bounds() ?: return@offset IntOffset.Zero
                        val y = menuY(r, side)
                        val m = 10.dp.toPx()
                        val x = (r.center.x - menuSize.width / 2).coerceIn(m, maxOf(m, state.viewportW - m - menuSize.width))
                        IntOffset(x.roundToInt(), y.roundToInt())
                    },
            )
        }
    }
}
