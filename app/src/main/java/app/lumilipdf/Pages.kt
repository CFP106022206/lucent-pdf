package app.lumilipdf

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import com.kyant.shapes.RoundedRectangle

/**
 * What the page board (管理页面) keeps while the document is open: an id for each page, as the
 * pages are now (the grid's keys, so moves animate, and the thumbnails' keys), and the thumbnails.
 * A turned page gets a new id (its picture changes); a copy too, starting from the same picture.
 */
@Stable
internal class PageThumbs {
    val ids = mutableStateListOf<Long>()
    private var next = 0L
    /** Thumbnails by id, up to about 48 MB of pixels (some 70 pages at a phone's card size). */
    val cache = object : android.util.LruCache<Long, ImageBitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: ImageBitmap) = value.width * value.height * 4
    }
    /** The pictures in [cache] were made for dark pages (深色背景). */
    var dark = false

    fun fresh(): Long = next++

    /** New ids for [n] pages; the old thumbnails go (the pages may have changed since). */
    fun reset(n: Int) {
        ids.clear()
        repeat(n) { ids += next++ }
        cache.evictAll()
    }

    fun set(list: List<Long>) {
        ids.clear()
        ids.addAll(list)
        next = maxOf(next, (list.maxOrNull() ?: -1L) + 1)
    }
}


/**
 * 管理页面: every page as a card, three to a row, as the browser's tab overview shows tabs. Tap a
 * page to go to it; hold and drag to move it; hold still for its menu (select, copy, turn, delete);
 * [+] adds a blank page at the end; undo and redo come up once something was changed. Every change
 * is written into the PDF at once (see [PdfDoc.arrange]); the markup is in the document by then,
 * so it goes along with its page.
 */
@Composable
internal fun PageBoard(
    doc: PdfDoc,
    thumbs: PageThumbs,
    style: GlassStyle,
    /** 深色背景: the pages shown as the reader shows them. */
    darkPages: Boolean,
    statusTop: Dp,
    navBottom: Dp,
    /** Pages as the reader knows them (w/h in points), for a card whose picture is not there yet. */
    ratioOf: (Int) -> Float,
    /** After a change: the reader lays the pages out again, [focus] at the top (null: as it was). */
    onEdited: suspend (focus: Int?) -> Unit,
    onOpen: (Int) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    remember(darkPages) {
        if (thumbs.dark != darkPages) {
            thumbs.cache.evictAll()
            thumbs.dark = darkPages
        }
    }
    val scope = rememberCoroutineScope()
    val backdrop = rememberLayerBackdrop()
    val grid = rememberLazyGridState()
    // a card's width in pixels: three columns between 14 dp margins, 6 dp apart
    val screenW = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width
    val thumbW = with(density) { ((screenW - (14 + 14 + 6 + 6).dp.toPx()) / 3f).roundToInt() }.coerceIn(120, 900)
    val drag = remember(grid) { GridDrag(grid, scope) }
    // the order shown: the pages as they are, or as a drag has them so far
    val order = remember { mutableStateListOf<Long>().apply { addAll(thumbs.ids) } }
    var busy by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    val chosen = remember { mutableStateListOf<Long>() }
    var menuFor by remember { mutableStateOf<Long?>(null) }
    var menuAnchor by remember { mutableStateOf(Rect.Zero) }
    val menuAnim = remember { Animatable(0f) }
    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    // in and out: a quick fade with a slight swell, as the reader's overlays
    val shown = remember { Animatable(0f) }
    var leaving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown.animateTo(1f, spring(dampingRatio = 0.9f, stiffness = 520f)) }
    fun close(then: () -> Unit = onClose) {
        if (leaving) return
        leaving = true
        scope.launch {
            shown.animateTo(0f, tween(160))
            then()
        }
    }

    LaunchedEffect(menuFor) {
        if (menuFor != null) menuAnim.animateTo(1f, spring(dampingRatio = 0.7f, stiffness = 400f))
        else menuAnim.snapTo(0f)
    }

    // the held page stays lifted (as big as under the finger) while its menu is up, as the
    // browser's tab cards do, and shrinks back into its place when the menu goes
    var heldId by remember { mutableStateOf<Long?>(null) }
    val heldGrow = remember { Animatable(0f) }
    LaunchedEffect(heldId, menuFor) {
        when {
            heldId == null -> heldGrow.snapTo(0f)
            menuFor != null -> heldGrow.snapTo(1f)
            else -> {
                heldGrow.animateTo(0f, tween(170))
                heldId = null
            }
        }
    }

    BackHandler {
        when {
            menuFor != null -> menuFor = null
            selecting -> { selecting = false; chosen.clear() }
            else -> close()
        }
    }

    /** The pages become [newIds]: entry k is page [src][k] as they are now, turned [turn][k], or blank (-1) like page [like][k]. */
    fun edit(newIds: List<Long>, src: IntArray, turn: IntArray, like: IntArray, focus: Int?) {
        if (busy) return
        if (newIds.isEmpty()) {
            toast(context.getString(R.string.keep_one_page))
            order.clear(); order.addAll(thumbs.ids)
            return
        }
        busy = true
        scope.launch {
            try {
                // recognised text goes with its page, unless the page turned (its places change)
                val old = doc.ocr
                val ocr = HashMap<Int, OcrPage>()
                src.forEachIndexed { k, s -> if (s >= 0 && turn[k] % 360 == 0) old[s]?.let { ocr[k] = it } }
                // and so do the words of inserted texts
                val texts = TextBook.remap(doc.texts, src, turn)
                if (!doc.arrange(context, src, turn, like, thumbs.ids.toList(), newIds, ocr, texts)) {
                    toast(context.getString(R.string.pages_no_undo_space))
                }
                thumbs.set(newIds)
                chosen.retainAll(newIds.toSet())
                onEdited(focus)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("LumiliPDF", "page edit", e)
                toast(failMessage(context, e))
            } finally {
                order.clear(); order.addAll(thumbs.ids)
                busy = false
            }
        }
    }

    fun indexOf(id: Long) = thumbs.ids.indexOf(id)

    fun turnPages(sel: Set<Long>, d: Int) {
        val ids = thumbs.ids.toList()
        val newIds = ids.map { id ->
            if (id !in sel) id else thumbs.fresh().also { n ->
                // the picture turned at once, the real one follows
                thumbs.cache.get(id)?.let { b ->
                    val m = android.graphics.Matrix().apply { postRotate(d.toFloat()) }
                    val a = b.asAndroidBitmap()
                    thumbs.cache.put(n, android.graphics.Bitmap.createBitmap(a, 0, 0, a.width, a.height, m, true).asImageBitmap())
                }
                if (id in chosen) { chosen.remove(id); chosen += n }
            }
        }
        edit(newIds, IntArray(ids.size) { it }, IntArray(ids.size) { if (ids[it] in sel) d else 0 }, IntArray(ids.size), null)
    }

    fun copyPages(sel: Set<Long>) {
        val ids = thumbs.ids.toList()
        val newIds = ArrayList<Long>()
        val src = ArrayList<Int>()
        ids.forEachIndexed { i, id ->
            newIds += id; src += i
            if (id in sel) {
                val n = thumbs.fresh()
                thumbs.cache.get(id)?.let { thumbs.cache.put(n, it) }
                newIds += n; src += i
            }
        }
        edit(newIds, src.toIntArray(), IntArray(src.size), IntArray(src.size), null)
    }

    fun deletePages(sel: Set<Long>) {
        val ids = thumbs.ids.toList()
        val keep = ids.indices.filter { ids[it] !in sel }
        edit(keep.map { ids[it] }, keep.toIntArray(), IntArray(keep.size), IntArray(keep.size), null)
        chosen.clear()
    }

    fun addPage() {
        val ids = thumbs.ids.toList()
        val n = ids.size
        edit(ids + thumbs.fresh(), IntArray(n + 1) { if (it < n) it else -1 }, IntArray(n + 1), IntArray(n + 1) { n - 1 }, n)
        scope.launch { grid.animateScrollToItem(n) }
    }

    fun moved(id: Long) {
        val src = order.map { indexOf(it) }.toIntArray()
        if (src.withIndex().all { (k, s) -> k == s }) return
        edit(order.toList(), src, IntArray(src.size), IntArray(src.size), null)
    }

    fun history(undo: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                if (undo) doc.undoPages() else doc.redoPages()
                doc.pageIds?.let { thumbs.set(it) }
                chosen.retainAll(thumbs.ids.toSet())
                onEdited(null)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(failMessage(context, e))
            } finally {
                order.clear(); order.addAll(thumbs.ids)
                busy = false
            }
        }
    }

    val holdCard by rememberUpdatedState { key: String, _: androidx.compose.ui.geometry.Offset ->
        val id = key.toLong()
        menuAnchor = drag.rectOf(key) ?: Rect.Zero
        menuFor = id
        heldId = id
    }
    val canHold by rememberUpdatedState(!selecting && !busy)

    val bg = if (style.dark) Color(0xFF0E0E10) else Color(0xFFE4E4E9)
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { rootSize = it }
            .graphicsLayer {
                val v = shown.value
                alpha = v.coerceIn(0f, 1f)
                scaleX = 0.96f + 0.04f * v
                scaleY = scaleX
            }
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        Box(Modifier.fillMaxSize().layerBackdrop(backdrop).background(bg)) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                state = grid,
                contentPadding = PaddingValues(
                    start = 14.dp, end = 14.dp,
                    top = statusTop + 8.dp + 50.dp + 18.dp,
                    bottom = navBottom + 50.dp + 34.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize().then(
                    drag.reorder(
                        Unit,
                        enabled = { !busy && menuFor == null },
                        haptic = haptic,
                        topEdge = { with(density) { (statusTop + 70.dp).toPx() } },
                        bottomEdge = { grid.layoutInfo.viewportSize.height - with(density) { (navBottom + 90.dp).toPx() } },
                        move = { key, to ->
                            val id = key.toLong()
                            val from = order.indexOf(id)
                            if (from >= 0 && to in order.indices) order.add(to, order.removeAt(from))
                        },
                        onHold = { key, at -> if (canHold) holdCard(key, at) },
                        onMoved = { menuFor = null; heldId = null }, // a drag after all: the drag lifts it
                        onDrop = { key -> moved(key.toLong()) },
                    ),
                ),
            ) {
                itemsIndexed(order, key = { _, id -> id.toString() }) { i, id ->
                    val key = id.toString()
                    androidx.compose.runtime.DisposableEffect(key) { onDispose { drag.forget(key) } }
                    PageCard(
                        doc, thumbs, id, i, ratioOf, style, darkPages, thumbW,
                        checked = if (selecting) id in chosen else null,
                        modifier = drag.track(key)
                            .then(
                                if (heldId == id) Modifier.zIndex(1f).graphicsLayer {
                                    // full size from the first frame its menu is up (heldGrow only gets
                                    // there a frame later: the card would drop back to its own size
                                    // for a frame, between the press's swell and the lift)
                                    val grow = if (menuFor == id) 1f else heldGrow.value
                                    val sc = 1f + (liftScale(size.width, size.height, this.density) - 1f) * grow
                                    scaleX = sc
                                    scaleY = sc
                                }
                                else if (drag.id == key) drag.dragged(key)
                                else Modifier.animateItem().zIndex(if (drag.pressing == key) 1f else 0f).then(drag.pressed(key)),
                            ),
                        onTap = {
                            when {
                                busy -> {}
                                selecting -> if (id in chosen) chosen.remove(id) else chosen += id
                                else -> {
                                    val at = indexOf(id)
                                    close { onOpen(at) }
                                }
                            }
                        },
                    )
                }
            }
        }

        StatusBarGlass(backdrop, bg, visible = true, modifier = Modifier.align(Alignment.TopCenter))

        // ---- top: back (or done), undo / redo (or select all) ----
        Row(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(top = statusTop + 8.dp, start = 14.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selecting) {
                GlassBox(backdrop, style, Modifier.height(50.dp), onClick = { selecting = false; chosen.clear() }) {
                    Txt(stringResource(R.string.pages_done), style.accent, Modifier.padding(horizontal = 18.dp), size = 16.sp, weight = FontWeight.SemiBold)
                }
                Spacer(Modifier.weight(1f))
                GlassBox(backdrop, style, Modifier.height(50.dp)) {
                    Txt(
                        if (chosen.isEmpty()) stringResource(R.string.select_pages) else pluralStringResource(R.plurals.pages_selected, chosen.size, chosen.size),
                        style.content, Modifier.padding(horizontal = 16.dp), size = 15.sp, weight = FontWeight.Medium, maxLines = 1,
                    )
                }
                Spacer(Modifier.weight(1f))
                val all = chosen.size == thumbs.ids.size && chosen.isNotEmpty()
                GlassBox(backdrop, style, Modifier.height(50.dp), onClick = {
                    if (all) chosen.clear() else { chosen.clear(); chosen.addAll(thumbs.ids) }
                }) {
                    Txt(stringResource(if (all) R.string.deselect_all else R.string.select_all), style.content, Modifier.padding(horizontal = 16.dp), size = 15.sp, maxLines = 1)
                }
            } else {
                GlassIconButton(backdrop, style, Glyphs.Back, { close() })
                Spacer(Modifier.weight(1f))
                if (doc.canUndoPages || doc.canRedoPages) {
                    GlassToolbar(backdrop, style) {
                        ToolbarItem(style, Glyphs.Undo, { history(undo = true) }, enabled = doc.canUndoPages && !busy)
                        ToolbarItem(style, Glyphs.Redo, { history(undo = false) }, enabled = doc.canRedoPages && !busy)
                    }
                }
            }
        }

        // ---- bottom: [+] a blank page; choosing (a held page's 选择): what to do with the chosen ones ----
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = navBottom + 14.dp, start = 14.dp, end = 14.dp),
        ) {
            if (selecting) {
                val some = chosen.isNotEmpty() && !busy
                GlassToolbar(backdrop, style, Modifier.align(Alignment.Center)) {
                    ToolbarItem(style, Glyphs.RotateLeft, { turnPages(chosen.toSet(), -90) }, enabled = some, width = 60.dp)
                    ToolbarItem(style, Glyphs.RotateRight, { turnPages(chosen.toSet(), 90) }, enabled = some, width = 60.dp)
                    ToolbarItem(style, Glyphs.Copy, { copyPages(chosen.toSet()) }, enabled = some, width = 60.dp)
                    ToolbarItem(style, Glyphs.Trash, { deletePages(chosen.toSet()) }, enabled = some, tint = DeleteRed, width = 60.dp)
                }
            } else {
                GlassIconButton(backdrop, style, Glyphs.Plus, { addPage() }, Modifier.align(Alignment.CenterEnd))
            }
        }

        // ---- a held page's menu: under it, or above it near the bottom ----
        val id = menuFor
        if (id != null) {
            var heldMenuW by remember { mutableIntStateOf(0) }
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { menuFor = null } })
            val menuW = heldMenuW.toFloat().takeIf { it > 0f } ?: with(density) { 180.dp.toPx() }
            val menuH = with(density) { (46.dp * 5 + 21.dp).toPx() }
            val gap = with(density) { 8.dp.toPx() }
            val a = menuAnchor
            val below = a.bottom + gap + menuH < rootSize.height - with(density) { navBottom.toPx() }
            // a little to one side (towards the middle of the screen): centred, its edges would
            // line up with the thumbnails' and the glass would show little of them
            val side = if (a.center.x > rootSize.width * 0.6f) -1f else 1f
            val shift = with(density) { 44.dp.toPx() } * side
            val x = (a.center.x - menuW / 2f + shift).coerceIn(gap * 2, rootSize.width - menuW - gap * 2)
            val y = if (below) a.bottom + gap else (a.top - gap - menuH).coerceAtLeast(with(density) { statusTop.toPx() })
            fun act(run: () -> Unit) { menuFor = null; run() }
            Column(
                Modifier
                    .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                    // as wide as its longest line
                    .width(androidx.compose.foundation.layout.IntrinsicSize.Max)
                    .widthIn(min = 150.dp)
                    .onSizeChanged { heldMenuW = it.width }
                    .graphicsLayer {
                        val v = menuAnim.value
                        alpha = (v * 3f).coerceIn(0f, 1f)
                        scaleX = 0.85f + 0.15f * v
                        scaleY = scaleX
                        transformOrigin = TransformOrigin(0.5f, if (below) 0f else 1f)
                    }
                    .glassPanel(backdrop, style, panelShape(22.dp))
                    .swallowTaps()
                    .padding(vertical = 6.dp),
            ) {
                MenuRow(style, Glyphs.Check, stringResource(R.string.select)) { act { selecting = true; chosen.clear(); chosen += id } }
                MenuRow(style, Glyphs.Copy, stringResource(R.string.page_duplicate)) { act { copyPages(setOf(id)) } }
                MenuRow(style, Glyphs.RotateLeft, stringResource(R.string.page_rotate_left)) { act { turnPages(setOf(id), -90) } }
                MenuRow(style, Glyphs.RotateRight, stringResource(R.string.page_rotate_right)) { act { turnPages(setOf(id), 90) } }
                MenuDivider(style)
                MenuRow(style, Glyphs.Trash, stringResource(R.string.delete), tint = DeleteRed) { act { deletePages(setOf(id)) } }
            }
        }
    }
}

private val DeleteRed = Color(0xFFFF453A)

@Composable
private fun PageCard(
    doc: PdfDoc,
    thumbs: PageThumbs,
    id: Long,
    index: Int,
    ratioOf: (Int) -> Float,
    style: GlassStyle,
    darkPages: Boolean,
    /** Pixels across a card: the thumbnail is rendered that wide, so it is sharp. */
    thumbW: Int,
    checked: Boolean?,
    modifier: Modifier,
    onTap: () -> Unit,
) {
    val bmp by produceState(thumbs.cache.get(id), id) {
        if (value != null) return@produceState
        val i = thumbs.ids.indexOf(id)
        if (i < 0) return@produceState
        value = runCatching {
            val sz = doc.pageSizes(i, i + 1)
            val w = thumbW
            val h = (w * sz[1] / sz[0].coerceAtLeast(1f)).roundToInt().coerceIn(40, w * 3)
            doc.renderFull(i, w, h, withInk = true, dark = darkPages).asImageBitmap()
        }.getOrNull()?.also { thumbs.cache.put(id, it) }
    }
    val b = bmp
    val ratio = if (b != null) b.width.toFloat() / b.height else ratioOf(index)
    val shape = RoundedRectangle(6.dp)
    val accent = accentColor(style.dark)
    Column(
        modifier
            .pointerInput(id) { detectTapGestures(onTap = { onTap() }) }
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(0.74f), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .aspectRatio(ratio, matchHeightConstraintsFirst = ratio < 0.74f)
                    .shadow(5.dp, shape, ambientColor = Color.Black.copy(alpha = 0.25f), spotColor = Color.Black.copy(alpha = 0.25f))
                    .clip(shape)
                    .background(if (darkPages) DarkPaper else Color.White)
                    .then(if (checked == true) Modifier.border(2.5.dp, accent, shape) else Modifier.border(0.6.dp, if (darkPages) Color(0x33FFFFFF) else Color(0x22000000), shape)),
            ) {
                if (b != null) Image(b, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
            }
            if (checked != null) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .size(24.dp)
                        .background(if (checked) accent else Color.Black.copy(alpha = 0.25f), CapsuleShape)
                        .border(1.5.dp, Color.White, CapsuleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (checked) Glyph(Glyphs.Check, Color.White, size = 15.dp)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Txt("${index + 1}", style.secondary, size = 13.sp, weight = FontWeight.Medium)
    }
}

/** What to tell the reader when a page edit, undo or redo did not go through. */
private fun failMessage(context: android.content.Context, e: Exception): String = when {
    e is PagesNoSpace -> context.getString(R.string.pages_no_space)
    e is PagesNoMemory -> context.getString(R.string.pages_no_memory)
    e.message == "encrypted" -> context.getString(R.string.cant_copy_encrypted)
    else -> context.getString(R.string.pages_failed, e.message ?: e.javaClass.simpleName)
}
