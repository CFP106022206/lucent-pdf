package app.lumilipdf

import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.tween
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.nativeCanvas
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.roundToInt

@Immutable
data class SearchMatch(val page: Int, val rects: List<RectF>)

/** A sharper render of the visible part of one page, made after zooming settles. */
private class DetailTile(
    val page: Int,
    val docLeft: Float, val docTop: Float, val docRight: Float, val docBottom: Float,
    val image: ImageBitmap,
    /** The page's stamps apart, drawn unfiltered over it (see PdfDoc.darkLayers). */
    val overlay: ImageBitmap? = null,
)

private const val CACHE_BUDGET_BYTES = 160L * 1024 * 1024
private const val DETAIL_MIN_ZOOM = 1.15f

/** 深色背景's paper: dark grey, not black, which glares less with light text on it. */
val DarkPaper = Color(0xFF161618)
private val DarkPaperRgb = intArrayOf(0x16, 0x16, 0x18)

/**
 * Inverts lightness but keeps hues (invert, then rotate hue 180°), slightly softened, and laid on
 * dark grey paper ([DarkPaper]): out = paper + soften·(1 − paper)·inverted, as PdfDark writes it.
 */
val DarkMatrix: FloatArray = run {
    val invert = floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f,
    )
    val hue180 = floatArrayOf(
        -0.574f, 1.430f, 0.144f, 0f, 0f,
        0.426f, 0.430f, 0.144f, 0f, 0f,
        0.426f, 1.430f, -0.856f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f,
    )
    val soften = 0.9f
    val m = FloatArray(20)
    for (r in 0 until 4) {
        for (c in 0 until 5) {
            var v = 0f
            for (k in 0 until 4) v += hue180[r * 5 + k] * invert[k * 5 + c]
            if (c == 4) v += hue180[r * 5 + 4]
            m[r * 5 + c] = if (r < 3) {
                val paper = DarkPaperRgb[r]
                v * soften * (1f - paper / 255f) + (if (c == 4) paper.toFloat() else 0f)
            } else v
        }
    }
    m
}

val DarkPageFilter: ColorFilter = ColorFilter.colorMatrix(ColorMatrix(DarkMatrix))

/**
 * Round the pages: a light grey under white pages, and with 深色背景 a dark grey (iOS's dark
 * grouped grey), lighter than the dark grey pages, so they still stand out from it.
 */
val ReaderGapLight = Color(0xFFDCDCE0)
val ReaderGapDark = Color(0xFF2C2C2E)

@Composable
fun PdfViewer(
    doc: PdfDoc,
    state: ViewerState,
    dark: Boolean,
    matches: () -> List<SearchMatch>,
    currentMatch: () -> Int,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    onLongPress: (Offset) -> Unit = {},
    sampler: ContentSampler? = null,
    ink: InkSession? = null,
    onInkNavigate: () -> Unit = {},
    /** Once, when the pages first on the screen are all drawn. */
    onPainted: () -> Unit = {},
) {
    val inkOn = ink?.active == true
    val view = androidx.compose.ui.platform.LocalView.current
    val painter = remember { InkPainter() }
    /** [st] being dragged by [m]: a line drawn at its own width however it is scaled (see InkStroke.keepsWidth). */
    // A line moved or scaled: its points are moved (the canvas is not scaled), so it keeps its
    // width exactly while dragged, however unevenly the box is stretched, as it does once let go.
    val movedPath = remember { android.graphics.Path() }
    fun drawMoving(nc: android.graphics.Canvas, st: InkStroke, m: android.graphics.Matrix) {
        if (st.keepsWidth) {
            st.path.transform(m, movedPath)
            painter.draw(nc, movedPath, st.tool, st.color, st.width, dark, st.fill)
            return
        }
        nc.save()
        nc.concat(m)
        painter.draw(nc, st, dark)
        nc.restore()
    }
    // Render generation of each cached page bitmap (see PdfDoc.editGen).
    val cacheGen = remember(doc) { HashMap<Int, Int>() }
    /** The marks' generation of each cached page bitmap (PdfDoc.marksGen): our markup drawn on it while PdfDoc.drawnByUs is of it. */
    val cacheMarks = remember(doc) { HashMap<Int, Int>() }
    val painted = remember(doc) { booleanArrayOf(false) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val cache = remember(doc) { mutableStateMapOf<Int, ImageBitmap>() }
    /** Stamps kept out of 深色背景's filter, per cached page (see PdfDoc.darkLayers). */
    val stampLayers = remember(doc) { mutableStateMapOf<Int, ImageBitmap>() }
    /**
     * Pages whose cached render leaves their stamps out (they are on [stampLayers]): drawn with
     * it in either mode. A render with them in (浅色) comes with a layer where that is cheap, or
     * keeps the last dark one's, of the same stamps ([layerOf]: PdfDoc.stampsVersion): drawn only
     * in 深色背景, where, just turned on, it covers the stamps the filter turns until the page is
     * drawn anew (a photo, inverted).
     */
    val apartPages = remember(doc) { mutableStateMapOf<Int, Boolean>() }
    val layerOf = remember(doc) { HashMap<Int, Int>() }
    var tiles by remember(doc) { mutableStateOf<List<DetailTile>>(emptyList()) }
    var tilesGen by remember(doc) { mutableStateOf(0) }
    val fling = remember { FlingController(scope) }
    androidx.compose.runtime.DisposableEffect(state, fling) {
        state.fling = fling
        onDispose { if (state.fling === fling) state.fling = null }
    }
    if (sampler != null) {
        sampler.state = state
        sampler.cache = cache
        sampler.dark = dark
        sampler.darkPages = doc.darkPages
    }

    // 深色背景 keeps other apps' stamps out of the page's filter (PdfDoc.darkLayers): the pages are
    // drawn anew when it changes
    LaunchedEffect(doc, dark) {
        val was = doc.darkLayers
        doc.darkLayers = dark
        // (the marks stay: ours go on being drawn over the pages shown until they are drawn anew)
        if (was != dark && cache.isNotEmpty()) doc.redrawLook()
    }

    // Base renders: one screen-width bitmap per page, visible pages first, then 2 either side.
    LaunchedEffect(doc, state) {
        snapshotFlow { if (state.isReady) Triple(state.visibleRange(), state.layoutVersion, doc.editGen) else null }
            .distinctUntilChanged()
            .collectLatest { key ->
                val range = key?.first ?: return@collectLatest
                val gen = key.third
                if (range.isEmpty()) return@collectLatest
                val w = state.pageW.roundToInt().coerceIn(1, 2400)
                // Drop renders whose aspect no longer matches (real page size arrived, rotation).
                cache.keys.toList().forEach { i ->
                    // pages taken out in 管理页面: their renders go
                    if (i >= state.pageCount) { cache.remove(i); cacheGen.remove(i); cacheMarks.remove(i); return@forEach }
                    val b = cache[i] ?: return@forEach
                    val h = (state.heights[i] * w / state.pageW).roundToInt()
                    if (b.width != w || abs(b.height - h) > 2) { cache.remove(i); cacheGen.remove(i); cacheMarks.remove(i) }
                }
                val order = buildList {
                    addAll(range)
                    for (d in 1..2) {
                        if (range.last + d < state.pageCount) add(range.last + d)
                        if (range.first - d >= 0) add(range.first - d)
                    }
                }
                for (i in order) {
                    if (i >= state.pageCount) continue // the page count changed meanwhile
                    if (cache[i] != null && (cacheGen[i] ?: 0) >= gen) continue
                    val h = (state.heights[i] * w / state.pageW).roundToInt().coerceIn(1, 8000)
                    val (bmp, over, apart, forDark, marks) = withContext(NonCancellable) { doc.renderLayered(i, w, h) }
                    // Old bitmap stays up until the new one is ready: no flash after a save.
                    cacheMarks[i] = marks
                    cache[i] = bmp.asImageBitmap()
                    if (over != null) {
                        stampLayers[i] = over.asImageBitmap()
                        layerOf[i] = doc.stampsVersion
                        if (apart) apartPages[i] = true else apartPages.remove(i)
                    } else {
                        apartPages.remove(i)
                        // by what it was drawn for, not what is on now: switched back meanwhile, the
                        // picture of the stamps in still wants the layer over it
                        if (forDark || layerOf[i] != doc.stampsVersion) { stampLayers.remove(i); layerOf.remove(i) }
                    }
                    cacheGen[i] = gen
                    if (!painted[0] && range.all { it >= state.pageCount || cache[it] != null }) { painted[0] = true; onPainted() }
                    // (a page not shown shows nothing to wait for)
                    ink?.pruneSaved { p -> if (cache[p] == null) Int.MAX_VALUE else cacheGen[p] ?: 0 }
                    evict(cache, range)
                    stampLayers.keys.filter { it !in cache }.forEach { stampLayers.remove(it); layerOf.remove(it); apartPages.remove(it) }
                    currentCoroutineContext().ensureActive()
                }
            }
    }

    // Detail tiles: after the transform has been still for a moment, re-render what is on screen
    // at screen resolution, so text stays sharp at any zoom without huge bitmaps.
    LaunchedEffect(doc, state) {
        snapshotFlow {
            if (!state.isReady) null
            else listOf(state.zoom, state.offX, state.offY, state.layoutVersion.toFloat(), doc.editGen.toFloat())
        }.collectLatest { key ->
            if (key == null) return@collectLatest
            if (tilesGen != doc.editGen) { tiles = emptyList(); tilesGen = doc.editGen }
            val z = state.zoom
            if (z < DETAIL_MIN_ZOOM) {
                if (tiles.isNotEmpty()) tiles = emptyList()
                return@collectLatest
            }
            delay(130)
            val ox = state.offX
            val oy = state.offY
            val out = ArrayList<DetailTile>(2)
            for (i in state.visibleRange()) {
                if (i >= state.pageCount) continue
                val left = state.margin * z - ox
                val top = state.tops[i] * z - oy
                val w = state.pageW * z
                val h = state.heights[i] * z
                val cl = max(0f, left).toInt()
                val ct = max(0f, top).toInt()
                val cr = min(state.viewportW, left + w).roundToInt()
                val cb = min(state.viewportH, top + h).roundToInt()
                if (cr - cl < 2 || cb - ct < 2) continue
                val s = w / state.ptsW(i)
                val m = Matrix().apply {
                    setScale(s, h / state.ptsH(i))
                    postTranslate(left - cl, top - ct)
                }
                val (bmp, over) = doc.renderRegionLayered(i, cr - cl, cb - ct, m)
                currentCoroutineContext().ensureActive()
                out += DetailTile(
                    i,
                    (cl + ox) / z, (ct + oy) / z, (cr + ox) / z, (cb + oy) / z,
                    bmp.asImageBitmap(),
                    over?.asImageBitmap(),
                )
            }
            tiles = out
        }
    }

    val bg = if (dark) ReaderGapDark else ReaderGapLight
    val blankPage = if (dark) DarkPaper else Color.White
    val hl = if (dark) Color(0x66FFD60A) else Color(0x66FFCC00)
    val hlCurrent = if (dark) Color(0xAAFF9F0A) else Color(0x99FF9500)
    // pages dark of themselves stay as they are (see PdfDoc.darkPages)
    fun filterFor(i: Int) = if (dark && doc.darkPages[i] != true) DarkPageFilter else null

    Spacer(
        modifier
            .pointerInput(state, inkOn) {
                if (inkOn) return@pointerInput
                detectTapGestures(
                    onTap = { onTap() },
                    onLongPress = { p -> onLongPress(p) },
                    onDoubleTap = { p ->
                        fling.stop()
                        scope.launch {
                            val target = if (state.zoom > 1.05f) 1f else 2.5f
                            animate(state.zoom, target, animationSpec = tween(260)) { v, _ ->
                                state.zoomTo(v, p)
                            }
                        }
                    },
                )
            }
            .pointerInput(Unit) {
                // a stylus touching or hovering over the pages: the first time ever, 仅用触控笔绘图 turns on
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        if (e.changes.any { it.isPen() }) Stylus.noticed(view.context)
                    }
                }
            }
            .pointerInput(state, inkOn) {
                // a straight line catching level / upright, and letting go: a light tick
                ink?.axisTick = { view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK) }
                if (inkOn && ink != null) inkGestures(state, fling, ink, density.density, onInkNavigate) {
                    view.performHapticFeedback(android.view.HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE)
                }
                else transformGestures(state, fling, density.density)
            }
            // what a pull past either end opens up: the background, the pages moved by the bounce
            .drawBehind { drawRect(bg) }
            .graphicsLayer {
                translationX = state.bounceX
                translationY = state.bounce
            }
            .drawBehind {
                drawRect(bg)
                if (!state.isReady) return@drawBehind
                state.layoutVersion
                val z = state.zoom
                val ox = state.offX
                val oy = state.offY
                val range = state.visibleRange()
                val tileList = tiles
                // marks reaching past their own page (or dragged past it) and the lasso's line: drawn
                // on the pages they reach too, each page cutting off what is not on it
                if (ink != null) { ink.liveVersion; ink.xformVersion }
                painter.accent = mendAccent(rawAccent(dark), if (dark) Color(0xFF161618) else Color.White).toArgb()
                val cross = ink?.crossing().orEmpty()
                val liveReach = ink?.liveReach() ?: IntRange.EMPTY
                val movingSel = if (ink != null && ink.moving) ink.selection.toHashSet() else emptySet()
                for (i in range) {
                    val left = state.margin * z - ox
                    val top = state.tops[i] * z - oy
                    val w = state.pageW * z
                    val h = state.heights[i] * z
                    val dstOff = IntOffset(left.roundToInt(), top.roundToInt())
                    val dstSize = IntSize(w.roundToInt(), h.roundToInt())
                    val img = cache[i]
                    if (img != null) {
                        drawImage(
                            img,
                            dstOffset = dstOff,
                            dstSize = dstSize,
                            filterQuality = FilterQuality.Low,
                            colorFilter = filterFor(i),
                        )
                        if (dark || apartPages[i] == true) stampLayers[i]?.let { drawImage(it, dstOffset = dstOff, dstSize = dstSize, filterQuality = FilterQuality.Low) }
                    } else {
                        drawRect(blankPage, Offset(left, top), Size(w, h))
                    }
                    for (t in tileList) {
                        if (t.page != i) continue
                        val l = t.docLeft * z - ox
                        val tp = t.docTop * z - oy
                        val tOff = IntOffset(l.roundToInt(), tp.roundToInt())
                        val tSize = IntSize(
                            ((t.docRight - t.docLeft) * z).roundToInt(),
                            ((t.docBottom - t.docTop) * z).roundToInt(),
                        )
                        drawImage(
                            t.image,
                            dstOffset = tOff,
                            dstSize = tSize,
                            filterQuality = FilterQuality.Low,
                            colorFilter = filterFor(i),
                        )
                        t.overlay?.let { drawImage(it, dstOffset = tOff, dstSize = tSize, filterQuality = FilterQuality.Low) }
                    }
                    // 紧凑页距: the pages touch; a one-pixel line at the top of each (over the page,
                    // under its markup) shows where the one before ended
                    if (PageGap.compact && i > 0) {
                        drawRect(
                            if (dark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.13f),
                            Offset(dstOff.x.toFloat(), dstOff.y.toFloat()), Size(dstSize.width.toFloat(), 1f),
                        )
                    }
                    // our saved markup the page was rendered without: drawn here, unfiltered, so the
                    // highlighter blends under the text and ink keeps its colour (see PdfDoc.drawnByUs)
                    doc.drawnByUs[i]?.takeIf { it.second.isNotEmpty() && it.first == (cacheMarks[i] ?: -1) }?.let { (_, list) ->
                        val nc = drawContext.canvas.nativeCanvas
                        nc.save()
                        nc.clipRect(left, top, left + w, top + h)
                        nc.translate(left, top)
                        nc.scale(w / state.ptsW(i), h / state.ptsH(i))
                        for (st in list) painter.draw(nc, st, dark)
                        nc.restore()
                    }
                    if (ink != null) {
                        ink.liveVersion
                        ink.xformVersion
                        ink.cropVersion
                        val strokes = ink.strokes
                        val live = ink.livePage == i
                        val g0 = cacheGen[i] ?: 0
                        // (once this page is rendered with the copy written onto it, the copy shows)
                        val over = cross.filter { (st, r) -> st.page != i && i in r && !(st.savedGen != 0 && g0 >= st.savedGen) }
                        val liveOver = !live && ink.livePage >= 0 && i in liveReach
                        if (live || liveOver || over.isNotEmpty() || strokes.any { it.page == i }) {
                            val nc = drawContext.canvas.nativeCanvas
                            val unit = density.density / (w / state.ptsW(i)) // one dp in points
                            nc.save()
                            nc.clipRect(left, top, left + w, top + h)
                            nc.translate(left, top)
                            nc.scale(w / state.ptsW(i), h / state.ptsH(i))
                            val g = cacheGen[i] ?: 0
                            val space = ink.space
                            val from = if (space != null) over.mapTo(HashSet()) { it.first } else emptySet()
                            fun mark(st: InkStroke) {
                                if (ink.cropping && st === ink.cropTarget) {
                                    painter.drawCropping(nc, st, ink.liveCrop(), unit)
                                } else if (ink.moving && st in movingSel) {
                                    drawMoving(nc, st, ink.moveMatrix(st))
                                } else {
                                    painter.draw(nc, st, dark)
                                }
                            }
                            // in the marks' own order, those reaching here from another page among
                            // them: one mark over another is over it on every page (as written, see
                            // PdfDoc.applyInk)
                            for (st in strokes) {
                                if (st.page == i) {
                                    if (st.savedGen != 0 && g >= st.savedGen) continue
                                    mark(st)
                                } else if (space != null && st in from) {
                                    nc.save()
                                    nc.concat(space.map(st.page, i))
                                    mark(st)
                                    nc.restore()
                                }
                            }
                            // the line being drawn, where it has gone on past its page (pen and highlighter as well)
                            if (liveOver && space != null && !ink.moving && ink.tool != InkTool.Eraser) {
                                nc.save(); nc.concat(space.map(ink.livePage, i))
                                if (ink.tool == InkTool.Lasso) painter.drawDashed(nc, ink.livePath, 0xFF8E8E93.toInt(), unit)
                                else painter.draw(nc, ink.livePath, ink.tool, ink.color(), ink.width(), dark)
                                nc.restore()
                            }
                            if (live && ink.tool == InkTool.Lasso && !ink.moving) {
                                painter.drawDashed(nc, ink.livePath, 0xFF8E8E93.toInt(), unit)
                            } else if (live && !ink.moving && ink.tool != InkTool.Eraser && ink.tool != InkTool.Lasso) {
                                painter.draw(nc, ink.livePath, ink.tool, ink.color(), ink.width(), dark)
                            }
                            nc.restore()
                        }
                    }
                }
                // selection: dashed box with corner handles (scale from a corner) and a handle beside
                // it (right) to turn it; the box turns along while turning. Drawn over all the
                // pages: it may reach past its own.
                if (ink != null) {
                    ink.xformVersion
                    val sp = ink.selPage
                    if (sp in 0 until state.pageCount) ink.selectionFrame()?.let { f ->
                        val nc = drawContext.canvas.nativeCanvas
                        val left = state.margin * z - ox
                        val top = state.tops[sp] * z - oy
                        val w = state.pageW * z
                        val h = state.heights[sp] * z
                        val unit = density.density / (w / state.ptsW(sp))
                        nc.save()
                        nc.translate(left, top)
                        nc.scale(w / state.ptsW(sp), h / state.ptsH(sp))
                        val pts = f.corners(3f * unit) + f.handle(unit, state.ptsW(sp))
                        if (ink.moving) ink.xform.mapPoints(pts)
                        val box = android.graphics.Path().apply {
                            moveTo(pts[0], pts[1]); lineTo(pts[2], pts[3]); lineTo(pts[4], pts[5]); lineTo(pts[6], pts[7]); close()
                        }
                        painter.drawDashed(nc, box, painter.accent, unit)
                        if (ink.canTurn) painter.drawRotateHandle(nc, pts[8], pts[9], pts[10], pts[11], unit)
                        for (k in 0 until 4) painter.drawHandle(nc, pts[k * 2], pts[k * 2 + 1], unit)
                        nc.restore()
                    }
                }
                // Eraser (either mode): show its reach under the finger.
                ink?.eraserAt?.let { c ->
                    val r = ink.width(InkTool.Eraser) * density.density / 2f
                    drawCircle(Color(0x33FFFFFF), r, c)
                    drawCircle(Color(0x99808080), r, c, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5f * density.density))
                }
                val ms = matches()
                if (ms.isNotEmpty() && !range.isEmpty()) {
                    val cur = currentMatch()
                    ms.forEachIndexed { idx, m ->
                        if (m.page !in range) return@forEachIndexed
                        val sx = state.pageW / state.ptsW(m.page) * z
                        val sy = state.heights[m.page] / state.ptsH(m.page) * z
                        val left = state.margin * z - ox
                        val top = state.tops[m.page] * z - oy
                        for (r in m.rects) {
                            drawRect(
                                if (idx == cur) hlCurrent else hl,
                                Offset(left + r.left * sx, top + r.top * sy),
                                Size(r.width() * sx, r.height() * sy),
                            )
                        }
                    }
                }
            },
    )
}

private fun evict(cache: MutableMap<Int, ImageBitmap>, keep: IntRange) {
    var total = cache.values.sumOf { it.width.toLong() * it.height * 4 }
    if (total <= CACHE_BUDGET_BYTES) return
    val center = (keep.first + keep.last) / 2
    val victims = cache.keys.filter { it !in keep }.sortedByDescending { abs(it - center) }
    for (v in victims) {
        val b = cache.remove(v) ?: continue
        total -= b.width.toLong() * b.height * 4
        if (total <= CACHE_BUDGET_BYTES) break
    }
}

class FlingController(private val scope: CoroutineScope) {
    private var job: Job? = null
    private var bounceJob: Job? = null
    private var bounceXJob: Job? = null

    /** How far the finger went past the end in this pull, px (signed as ViewerState.bounce / bounceX). */
    private var raw = 0f
    private var rawX = 0f

    fun stop() {
        job?.cancel()
        job = null
    }

    /**
     * A finger is down: a bounce still going is held where it is (and can be pulled on). Only at
     * the end it is past, though: a bounce left over while the pages moved off that end (a pinch
     * caught it, or the last pixel of a spring) would take the whole next drag into the band, the
     * pages not scrolling at all. Such a bounce goes into the offset instead, nothing moving on
     * screen.
     */
    fun catch(state: ViewerState) {
        bounceJob?.cancel()
        bounceJob = null
        bounceXJob?.cancel()
        bounceXJob = null
        val b = state.bounce
        val atEnd = if (b > 0f) state.offY <= state.minOffY + 0.5f else state.offY >= state.maxOffY - 0.5f
        if (b != 0f && !atEnd) {
            // where it shows stays put: what the offset can't take (past an end) stays a bounce
            val shown = state.offY - b
            state.setOffsetY(shown)
            state.bounce = state.offY - shown
        }
        val bx = state.bounceX
        val atSide = if (bx > 0f) state.offX <= 0.5f else state.offX >= state.maxOffX - 0.5f
        if (bx != 0f && !atSide) {
            val shown = state.offX - bx
            state.scrollX(shown - state.offX)
            state.bounceX = state.offX - shown
        }
        raw = if (state.bounce != 0f) unband(state.bounce, state.viewportH) else 0f
        rawX = if (state.bounceX != 0f) unband(state.bounceX, state.viewportW) else 0f
    }

    /** Sideways as [pull]; only zoomed in past the screen's width (else there is nothing to scroll). */
    fun pullX(state: ViewerState, dx: Float): Float {
        if (rawX == 0f) return dx
        val next = rawX + dx
        if (next == 0f || kotlin.math.sign(next) != kotlin.math.sign(rawX)) {
            rawX = 0f
            state.bounceX = 0f
            return next
        }
        rawX = next
        state.bounceX = band(rawX, state.viewportW)
        return 0f
    }

    fun overshootX(state: ViewerState, left: Float) {
        if (abs(left) < 0.5f || state.maxOffX < 1f) return
        rawX += left
        state.bounceX = band(rawX, state.viewportW)
    }

    /**
     * The finger lifts while the pages are past an end (or a side) moving at [v] px/s (the
     * finger's): they go on at the speed they were moving then (the finger's through the band's
     * slope there) against the spring, and come back, as iOS's do; not a dead stop.
     */
    fun letGo(state: ViewerState, v: androidx.compose.ui.unit.Velocity) {
        // moving back in: no faster than lets the spring just reach the end (a critically damped
        // one starting faster than ω × how far out it is goes on past the end, onto the other side)
        fun speed(b: Float, raw: Float, h: Float, vf: Float): Float {
            if (b == 0f) return 0f
            val sv = vf * bandSlope(raw, h)
            return if (sign(sv) == sign(b)) sv else sign(sv) * abs(sv).coerceAtMost(BounceOmega * abs(b))
        }
        val vy = speed(state.bounce, raw, state.viewportH, v.y)
        val vx = speed(state.bounceX, rawX, state.viewportW, v.x)
        release(state, vy)
        releaseX(state, vx)
    }

    /** Sideways as [release]. */
    fun releaseX(state: ViewerState, velocity: Float = 0f) {
        rawX = 0f
        if (state.bounceX == 0f && velocity == 0f) return
        bounceXJob?.cancel()
        bounceXJob = scope.launch {
            animate(state.bounceX, 0f, velocity, BounceSpring) { x, _ -> state.bounceX = x }
        }
    }

    /**
     * Moves the document by the finger's [dy] (px, > 0 down). Past either end the rest goes into
     * the rubber band (iOS's: (1 − 1 / (x · 0.55 / h + 1)) · h); coming back, the band gives way
     * first. Returns the part of [dy] the pages should scroll by as usual.
     */
    fun pull(state: ViewerState, dy: Float): Float {
        if (raw == 0f) return dy
        val next = raw + dy
        if (next == 0f || kotlin.math.sign(next) != kotlin.math.sign(raw)) {
            raw = 0f
            state.bounce = 0f
            return next
        }
        raw = next
        state.bounce = band(raw, state.viewportH)
        return 0f
    }

    /** The scroll could not take [left] px of the finger's move (it is at an end): into the band. */
    fun overshoot(state: ViewerState, left: Float) {
        if (abs(left) < 0.5f) return
        raw += left
        state.bounce = band(raw, state.viewportH)
    }

    /** Let go: back to the end (at [velocity] px/s, signed as bounce), as iOS's spring. */
    fun release(state: ViewerState, velocity: Float = 0f) {
        raw = 0f
        if (state.bounce == 0f && velocity == 0f) return
        bounceJob?.cancel()
        bounceJob = scope.launch {
            animate(state.bounce, 0f, velocity, BounceSpring) { x, _ -> state.bounce = x }
        }
    }

    fun fling(state: ViewerState, vx: Float, vy: Float, density: Float) {
        stop()
        job = scope.launch {
            val decay = splineBasedDecay<Float>(androidx.compose.ui.unit.Density(density))
            coroutineScope {
                if (abs(vx) > 50f) launch {
                    var prev = 0f
                    AnimationState(0f, vx).animateDecay(decay) {
                        val d = value - prev
                        prev = value
                        if (abs(state.scrollX(d) - d) > 0.5f) {
                            val v = velocity
                            cancelAnimation()
                            // zoomed in: off the side edge as off the ends
                            if (state.maxOffX >= 1f) releaseX(state, hitSpeed(v))
                        }
                    }
                }
                if (abs(vy) > 50f) launch {
                    var prev = 0f
                    AnimationState(0f, vy).animateDecay(decay) {
                        val d = value - prev
                        prev = value
                        if (abs(state.scrollY(d) - d) > 0.5f) {
                            // ran into an end: it goes on past it at the speed it hit with, and
                            // springs back (the spring takes over where the scroll stopped)
                            val v = velocity
                            cancelAnimation()
                            release(state, hitSpeed(v))
                        }
                    }
                }
            }
        }
    }

    /**
     * The scrubber let go while moving at [v] px/s: its thumb glides on along the track ([track]
     * px for the whole document) and slows as a fling would; at either end the pages bounce. [onEnd]: when
     * it is still (or stopped by a touch).
     */
    fun glide(state: ViewerState, v: Float, track: Float, density: Float, onEnd: () -> Unit) {
        stop()
        job = scope.launch {
            try {
                // Exponential as iOS's, a little firmer than its decelerationRate .normal (0.998 a ms,
                // e^-2 a second): e^-2.6 a second, so a throw goes ~1/4 less far. Compose's
                // exponential decay is e^(-4.2 × multiplier) a second.
                val decay = androidx.compose.animation.core.exponentialDecay<Float>(frictionMultiplier = 2.6f / 4.2f)
                var prev = 0f
                AnimationState(0f, v).animateDecay(decay) {
                    val f = state.scrollFraction + (value - prev) / track
                    prev = value
                    state.scrollToFraction(f)
                    if (f <= 0f || f >= 1f) {
                        // ran into an end: the pages bounce off it as a fling does, at the speed
                        // the pages were moving (the thumb's speed × pages per thumb px)
                        val vp = velocity * (state.maxOffY - state.minOffY) / track
                        cancelAnimation()
                        if (abs(vp) > 1f) release(state, hitSpeed(vp))
                    }
                }
            } finally {
                onEnd()
            }
        }
    }

    fun settleZoom(state: ViewerState, focus: Offset) {
        if (state.zoom >= state.minZoom) return
        stop()
        job = scope.launch {
            animate(state.zoom, state.minZoom, animationSpec = tween(200)) { v, _ ->
                state.zoomTo(v, focus)
            }
        }
    }
}

/** Pan + pinch + fling for the document. Moves are consumed only past touch slop, so taps still work. */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.transformGestures(
    state: ViewerState,
    fling: FlingController,
    density: Float,
) {
    val tracker = VelocityTracker()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        fling.stop()
        fling.catch(state)
        tracker.resetTracking()
        var virtual = Offset.Zero
        tracker.addPosition(down.uptimeMillis, virtual)
        var pastSlop = false
        var accPan = Offset.Zero
        var accZoom = 1f
        var lastCentroid = down.position
        val slop = viewConfiguration.touchSlop
        while (true) {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed }) break
            val zoomChange = event.calculateZoom()
            val pan = event.calculatePan()
            val centroid = event.calculateCentroid(useCurrent = false)
            if (centroid != Offset.Unspecified) lastCentroid = centroid
            if (!pastSlop) {
                accPan += pan
                accZoom *= zoomChange
                val zoomMotion = abs(1 - accZoom) * lastCentroid.getDistance().coerceAtLeast(1f)
                if (accPan.getDistance() > slop || (event.changes.size > 1 && abs(1 - accZoom) > 0.02f) || zoomMotion > slop * 4) {
                    pastSlop = true
                }
            }
            if (pastSlop) {
                if (zoomChange != 1f) {
                    state.transform(lastCentroid, pan, zoomChange)
                } else if (pan != Offset.Zero) {
                    // one finger (or a plain two-finger pan): the rubber band at either end, and
                    // zoomed in, at either side
                    val dy = fling.pull(state, pan.y)
                    val dx = fling.pullX(state, pan.x)
                    val before = state.offY
                    val beforeX = state.offX
                    state.transform(lastCentroid, Offset(dx, dy), 1f)
                    // offY should have gone down by dy (offX by dx): what it could not take goes into the band
                    fling.overshoot(state, dy - (before - state.offY))
                    fling.overshootX(state, dx - (beforeX - state.offX))
                }
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
            virtual += pan
            val t = event.changes.firstOrNull()?.uptimeMillis ?: 0L
            tracker.addPosition(t, virtual)
            if (event.changes.none { it.pressed }) break
        }
        if (pastSlop) {
            if (state.zoom < state.minZoom) {
                fling.settleZoom(state, lastCentroid)
                fling.release(state)
            } else if (state.bounce != 0f || state.bounceX != 0f) {
                // let go past an end: on at the speed it moved, then back (as iOS)
                fling.letGo(state, tracker.calculateVelocity())
            } else {
                val v = tracker.calculateVelocity()
                fling.fling(state, -v.x, -v.y, density)
            }
        } else {
            fling.release(state)
            fling.releaseX(state)
        }
    }
}

/**
 * A fling or glide [v] px/s running into an end: the speed it goes on past it at, against the
 * spring (signed as the bounce). Boosted (×2, to 18000: ~185 dp past at most, as iOS measured) so a throw carries well past the end, as
 * iOS's does, the spring itself unchanged (it comes back as quickly).
 */
private fun hitSpeed(v: Float): Float = -sign(v) * (abs(v) * 2f).coerceIn(450f, 18000f)

/** The spring back, as iOS's (as worked out by others): critically damped, 0.575 s response. */
private val BounceSpring = androidx.compose.animation.core.spring<Float>(dampingRatio = 1f, stiffness = 119.4f)

/** [BounceSpring]'s ω, 1/s (√stiffness). */
private const val BounceOmega = 10.93f

private fun band(d: Float, h: Float): Float {
    val hh = h.coerceAtLeast(1f)
    return kotlin.math.sign(d) * (1f - 1f / (abs(d) * 0.55f / hh + 1f)) * hh
}

/** How far the band moves for a px more of pull at [d] px pulled ([band]'s slope): 0.55 at first, less as it stretches. */
private fun bandSlope(d: Float, h: Float): Float {
    val hh = h.coerceAtLeast(1f)
    val q = abs(d) * 0.55f / hh + 1f
    return 0.55f / (q * q)
}

private fun unband(s: Float, h: Float): Float {
    val hh = h.coerceAtLeast(1f)
    val f = (abs(s) / hh).coerceAtMost(0.95f)
    return kotlin.math.sign(s) * (1f / (1f - f) - 1f) * hh / 0.55f
}

/**
 * Markup mode: one finger draws (or erases) on the page under it; two fingers pan and zoom.
 * A second finger soon after the first turns the gesture into navigation and drops the stroke.
 * Holding still mid-stroke snaps it into a straight line whose end then follows the finger.
 */
/** The stylus's tip or its eraser end (not a finger, not a mouse). */
private fun androidx.compose.ui.input.pointer.PointerInputChange.isPen() =
    type == androidx.compose.ui.input.pointer.PointerType.Stylus || type == androidx.compose.ui.input.pointer.PointerType.Eraser

/** The stylus erases this stroke: its eraser end, or its side button held. */
private fun androidx.compose.ui.input.pointer.PointerInputChange.rubber(event: androidx.compose.ui.input.pointer.PointerEvent): Boolean {
    if (type == androidx.compose.ui.input.pointer.PointerType.Eraser) return true
    if (type != androidx.compose.ui.input.pointer.PointerType.Stylus) return false
    val b = event.motionEvent?.buttonState ?: 0
    return b and (android.view.MotionEvent.BUTTON_STYLUS_PRIMARY or android.view.MotionEvent.BUTTON_STYLUS_SECONDARY) != 0
}

private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.inkGestures(
    state: ViewerState,
    fling: FlingController,
    ink: InkSession,
    density: Float,
    onNavigate: () -> Unit,
    onSnap: () -> Unit,
) {
    val tracker = VelocityTracker()
    val holdMs = 450L
    val holdSlop = 5f * density
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        fling.stop()
        tracker.resetTracking()
        var virtual = Offset.Zero
        tracker.addPosition(down.uptimeMillis, virtual)
        // 仅用触控笔绘图: fingers move the pages as outside markup, and only the stylus draws (a
        // palm on the screen is a finger too)
        val penOnly = Stylus.only
        var navigating = false
        var drawing = false
        var steps = 0
        var page = -1
        var lastCentroid = down.position
        var anchor = down.position
        var anchorTime = down.uptimeMillis
        var lastPos = down.position
        var penId = down.id
        var strokeTime = down.uptimeMillis
        var erasing = ink.tool == InkTool.Eraser
        /** The tool to go back to once the stylus's eraser end or side button has erased. */
        var putBack: InkTool? = null
        /** When the pages last scrolled for the finger being near the edge (0: not near it). */
        var edgeAt = 0L

        fun scaleOf(p: Int) = state.pageW * state.zoom / state.ptsW(p)
        fun eraseR(p: Int) = ink.width(InkTool.Eraser) * density / 2f / scaleOf(p)
        fun toPage(pos: Offset, p: Int): Offset {
            val z = state.zoom
            val left = state.margin * z - state.shownOffX
            val top = state.tops[p] * z - state.shownOffY
            val x = (pos.x - left) / (state.pageW * z / state.ptsW(p))
            val y = (pos.y - top) / (state.heights[p] * z / state.ptsH(p))
            return Offset(x.coerceIn(0f, state.ptsW(p)), y.coerceIn(0f, state.ptsH(p)))
        }

        /** As [toPage], not held to the page: a selection dragged over, or the lasso, go past it. */
        fun toPageFree(pos: Offset, p: Int): Offset {
            val z = state.zoom
            val left = state.margin * z - state.shownOffX
            val top = state.tops[p] * z - state.shownOffY
            return Offset((pos.x - left) / (state.pageW * z / state.ptsW(p)), (pos.y - top) / (state.heights[p] * z / state.ptsH(p)))
        }

        /**
         * Points of [page] for the finger at [pos]: free of the page (a line written on over its edge
         * goes on into the next page, not along the edge), except the eraser's, held to the page.
         */
        fun pointOf(pos: Offset) = if (erasing && !ink.moving) toPage(pos, page) else toPageFree(pos, page)

        /**
         * Dragging a selection or drawing the lasso near the top or bottom of the screen scrolls
         * the pages (px per frame, > 0 shows what is above), so a mark can be taken to a page out
         * of sight. 0 elsewhere.
         */
        fun edgeSpeed(y: Float): Float {
            if (!(ink.moving || (ink.tool == InkTool.Lasso && ink.livePage >= 0))) return 0f
            val topZone = 130f * density
            val bottomZone = 170f * density // above the palette
            val max = 14f * density
            return when {
                y < topZone -> max * ((topZone - y) / topZone).coerceIn(0f, 1f)
                y > size.height - bottomZone -> -max * ((y - (size.height - bottomZone)) / bottomZone).coerceIn(0f, 1f)
                else -> 0f
            }
        }

        /** A stroke from where [c] came down, if that is on a page; [rubber]: as the eraser, for this stroke. */
        fun start(c: androidx.compose.ui.input.pointer.PointerInputChange, rubber: Boolean): Boolean {
            val z = state.zoom
            // a selection is taken hold of wherever its box is: on its page, past it, or between pages
            val sp = ink.selPage
            val grab = sp in 0 until state.pageCount && !rubber &&
                toPageFree(c.position, sp).let { q -> ink.grabs(sp, q.x, q.y, 22f * density / scaleOf(sp), state.ptsW(sp)) }
            val p = if (grab) sp else state.pageAtDocY((c.position.y + state.shownOffY) / z)
            val left = state.margin * z - state.shownOffX
            val top = state.tops[p] * z - state.shownOffY
            val inside = c.position.x in left..(left + state.pageW * z) &&
                c.position.y in top..(top + state.heights[p] * z)
            if (!inside && !grab) return false
            if (rubber && ink.tool != InkTool.Eraser) {
                putBack = ink.tool
                ink.clearSelection()
                ink.tool = InkTool.Eraser
            }
            erasing = ink.tool == InkTool.Eraser
            page = p
            penId = c.id
            steps = 0
            strokeTime = c.uptimeMillis
            lastPos = c.position
            anchor = c.position
            anchorTime = c.uptimeMillis
            val pt = if (grab) toPageFree(c.position, p) else toPage(c.position, p)
            if (erasing) ink.eraserAt = c.position
            ink.begin(p, pt.x, pt.y, eraseR(p), touchR = 22f * density / scaleOf(p), pageW = state.ptsW(p))
            drawing = true
            c.consume()
            return true
        }

        fun finish() {
            ink.end()
            drawing = false
            ink.eraserAt = null
            putBack?.let { ink.tool = it }
            putBack = null
            erasing = ink.tool == InkTool.Eraser
        }

        if (penOnly && !down.isPen()) navigating = true else start(down, down.rubber(currentEvent))

        while (true) {
            // While drawing, wake up when the finger has rested long enough to snap the line.
            val canSnap = drawing && !navigating && !ink.moving && !ink.straight && ink.tool != InkTool.Eraser && ink.tool != InkTool.Lasso
            val wait = holdMs - (android.os.SystemClock.uptimeMillis() - anchorTime)
            val edge = if (drawing && !navigating) edgeSpeed(lastPos.y) else 0f
            val event = if (canSnap) withTimeoutOrNull(wait.coerceAtLeast(1L)) { awaitPointerEvent() }
                else if (edge != 0f) withTimeoutOrNull(16L) { awaitPointerEvent() }
                else awaitPointerEvent()
            val now = android.os.SystemClock.uptimeMillis()
            if (edge == 0f) edgeAt = 0L
            else if (event == null || now - edgeAt >= 16L) {
                // the finger near the edge, resting or moving: the pages scroll under it (by the
                // time gone, so evenly however often touches come), the mark stays with it
                val dt = if (edgeAt == 0L) 16f else (now - edgeAt).coerceIn(1L, 40L).toFloat()
                edgeAt = now
                state.transform(lastPos, Offset(0f, edge * dt / 16f), 1f)
                val pt = pointOf(lastPos)
                ink.extend(pt.x, pt.y, 1.2f * density / scaleOf(page), eraseR(page))
                if (event == null) continue
            }
            if (event == null) {
                val pt = pointOf(lastPos)
                if (ink.liveLength() * scaleOf(page) > 18f * density && ink.snap(pt.x, pt.y)) {
                    onSnap()
                } else {
                    anchorTime = android.os.SystemClock.uptimeMillis()
                }
                continue
            }
            // stylus only: the stylus coming down draws, whatever fingers or a palm are doing
            if (penOnly && !drawing) {
                val pen = event.changes.firstOrNull { it.isPen() && it.pressed && !it.previousPressed }
                if (pen != null && start(pen, pen.rubber(event))) {
                    navigating = false
                    continue
                }
            }
            // (stylus only: fingers and palms never count, so they cannot cut a stroke short)
            val pressed = event.changes.count { it.pressed && (!penOnly || it.isPen()) }
            if (!navigating && pressed >= 2 && (!drawing || steps < 10 || event.changes[0].uptimeMillis - strokeTime < 250)) {
                if (drawing) ink.cancel()
                drawing = false
                navigating = true
                onNavigate()
            }
            if (navigating) {
                val zoomChange = event.calculateZoom()
                val pan = event.calculatePan()
                val centroid = event.calculateCentroid(useCurrent = false)
                if (centroid != Offset.Unspecified) lastCentroid = centroid
                if (zoomChange != 1f || pan != Offset.Zero) state.transform(lastCentroid, pan, zoomChange)
                event.changes.forEach { if (it.positionChanged()) it.consume() }
                virtual += pan
                tracker.addPosition(event.changes.firstOrNull()?.uptimeMillis ?: 0L, virtual)
            } else if (drawing) {
                val ch = event.changes.firstOrNull { it.id == penId }
                if (ch != null && ch.pressed) {
                    val minStep = 1.2f * density / scaleOf(page)
                    val r = eraseR(page)
                    if (!ink.straight) {
                        for (h in ch.historical) {
                            val pt = pointOf(h.position)
                            ink.extend(pt.x, pt.y, minStep, r)
                        }
                    }
                    val pt = pointOf(ch.position)
                    ink.extend(pt.x, pt.y, minStep, r)
                    if (erasing) ink.eraserAt = ch.position
                    lastPos = ch.position
                    if ((ch.position - anchor).getDistance() > holdSlop) {
                        anchor = ch.position
                        anchorTime = ch.uptimeMillis
                    }
                    steps++
                    ch.consume()
                } else {
                    finish()
                }
            }
            if (event.changes.none { it.pressed }) break
        }
        if (drawing) finish()
        ink.eraserAt = null
        if (putBack != null) { ink.tool = putBack!!; putBack = null }
        if (navigating) {
            if (state.zoom < state.minZoom) fling.settleZoom(state, lastCentroid)
            else {
                val v = tracker.calculateVelocity()
                fling.fling(state, -v.x, -v.y, density)
            }
        }
    }
}
