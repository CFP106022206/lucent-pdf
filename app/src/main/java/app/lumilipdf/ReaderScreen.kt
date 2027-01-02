@file:OptIn(ExperimentalLayoutApi::class)

package app.lumilipdf

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.provider.MediaStore
import androidx.activity.result.IntentSenderRequest
import android.net.Uri
import android.view.WindowInsetsController
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.flow.first
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.lerp
import com.kyant.shapes.RoundedRectangle
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val BarHeight = 50.dp
private val BarGap = 10.dp
private val MenuGap = 8.dp

private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

@Composable
fun Txt(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    size: TextUnit = 16.sp,
    weight: FontWeight = FontWeight.Normal,
    maxLines: Int = Int.MAX_VALUE,
    center: Boolean = false,
) = BasicText(
    text, modifier,
    style = TextStyle(
        color = color, fontSize = size, fontWeight = weight,
        textAlign = if (center) androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Unspecified,
    ),
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis,
)

private sealed interface Load {
    data object Loading : Load
    data class NeedPassword(val wrong: Boolean) : Load
    data class Failed(val message: String) : Load
    /** [size]: the file's own (-1 if it cannot be told), see [FileInfo.realSize]. */
    class Ready(val doc: PdfDoc, val w0: Float, val h0: Float, val size: Long = -1) : Load
}

@Composable
fun ReaderScreen(
    uri: Uri,
    prefs: Prefs,
    onBack: () -> Unit,
    onOpenOther: () -> Unit,
    onRenamed: (Uri) -> Unit = {},
    /** The pages on the screen are drawn (once): the home screen's picture of the file may go. */
    onPainted: () -> Unit = {},
) {
    val context = LocalContext.current
    var password by remember(uri) { mutableStateOf<String?>(null) }
    var load by remember(uri) { mutableStateOf<Load>(Load.Loading) }
    /** Opened anew (恢复原版 put another file there). */
    var reloads by remember(uri) { mutableIntStateOf(0) }
    val basics = remember(uri, reloads) { FileInfo.basics(context, uri) }

    LaunchedEffect(uri, password, reloads) {
        load = Load.Loading
        load = try {
            // the same file opened before through another link: what is kept by link comes along
            withContext(Dispatchers.IO) {
                runCatching {
                    val path = FileInfo.devicePath(context, uri) ?: return@runCatching
                    // (a copy waiting to be written back: PdfDoc.open)
                    val sig = lazy { FileInfo.signature(context, uri) }
                    val kept = uri.scheme == "file" || context.contentResolver.persistedUriPermissions.any { it.uri == uri }
                    prefs.findTwins(uri, kept) { FileInfo.sameFile(context, it, path, sig) }
                }
            }
            val doc = PdfDoc.open(context, uri, password)
            if (doc.pageCount == 0) {
                doc.close()
                Load.Failed(context.getString(R.string.no_pages))
            } else {
                val s = doc.pageSizes(0, 1)
                Load.Ready(doc, s[0], s[1], withContext(Dispatchers.IO) { FileInfo.realSize(context, uri) })
            }
        } catch (e: PasswordRequiredException) {
            Load.NeedPassword(wrong = password != null)
        } catch (e: Exception) {
            Load.Failed(if (FileInfo.isNoAccess(e)) context.getString(R.string.file_no_access) else e.message ?: e.javaClass.simpleName)
        }
    }

    // nothing to draw but a screen of its own: the home screen's picture may go at once
    LaunchedEffect(load) { if (load is Load.NeedPassword || load is Load.Failed) onPainted() }
    when (val l = load) {
        is Load.Ready -> {
            DisposableEffect(l.doc) { onDispose { l.doc.close() } }
            // the size the file has, not what the system says (it may lag after a write)
            val b = remember(l, basics) { if (l.size > 0 && l.size != basics.size) basics.copy(size = l.size) else basics }
            LaunchedEffect(l.doc) {
                val persisted = uri.scheme == "file" ||
                    context.contentResolver.persistedUriPermissions.any { it.uri == uri }
                if (persisted) prefs.addRecent(uri, b.name, b.size)
                prefs.opened(uri, b.name, b.size)
            }
            key(l.doc) {
                Reader(l.doc, l.w0, l.h0, uri, b, prefs, onBack, onOpenOther, onRenamed, onPainted) { pw -> if (pw != null) password = pw; reloads++ }
            }
        }
        is Load.NeedPassword -> PasswordScreen(basics.name, l.wrong, onBack) { password = it }
        is Load.Failed -> MessageScreen(stringResource(R.string.cant_open_file), l.message, onBack)
        Load.Loading -> Box(Modifier.fillMaxSize().background(if (prefs.dark(uri)) ReaderGapDark else ReaderGapLight))
    }
}

/** Documents up to this many pages are recognised in full automatically; longer ones page by page. */
private const val OcrAutoAllPages = 20

@Stable
private class SearchController(private val doc: PdfDoc, private val scope: CoroutineScope) {
    var query by mutableStateOf("")
    val matches = mutableStateListOf<SearchMatch>()
    var current by mutableIntStateOf(-1)
    var running by mutableStateOf(false)
    private var job: Job? = null

    fun run(q: String, fromPage: Int, onSelect: (SearchMatch) -> Unit) {
        job?.cancel()
        matches.clear()
        current = -1
        if (q.isBlank()) {
            running = false
            return
        }
        running = true
        job = scope.launch {
            for (i in 0 until doc.pageCount) {
                val found = doc.search(i, q)
                if (found.isEmpty()) continue
                val start = matches.size
                matches.addAll(found.map { SearchMatch(i, it) })
                if (current < 0 && i >= fromPage) {
                    current = start
                    onSelect(matches[start])
                }
            }
            if (current < 0 && matches.isNotEmpty()) {
                current = 0
                onSelect(matches[0])
            }
            running = false
        }
    }

    fun step(d: Int): SearchMatch? {
        if (matches.isEmpty()) return null
        current = ((current + d) % matches.size + matches.size) % matches.size
        return matches[current]
    }

    fun clear() {
        job?.cancel()
        query = ""
        matches.clear()
        current = -1
        running = false
    }
}

@Composable
private fun Reader(
    doc: PdfDoc,
    w0: Float,
    h0: Float,
    uri: Uri,
    basics: FileBasics,
    prefs: Prefs,
    onBack: () -> Unit,
    onOpenOther: () -> Unit,
    onRenamed: (Uri) -> Unit,
    onPainted: () -> Unit,
    /** Open the file anew ([String]: with this password from now on; null: as before). */
    onReload: (String?) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val state = remember(doc) { ViewerState(doc.pageCount, w0, h0) }
    val search = remember(doc) { SearchController(doc, scope) }
    val selector = remember(doc) { TextSelector(doc, scope) }
    val backdrop = rememberLayerBackdrop()

    /**
     * The file's size as the reading place and recognised text are kept under it (by name and size,
     * see Prefs.position): it changes when markup or page edits are saved into the file.
     */
    var fileSize by remember(doc) { mutableLongStateOf(basics.size) }
    /** The file was changed elsewhere: 覆盖 / 另存 is being asked. */
    var changedOpen by remember { mutableStateOf(false) }
    /** Saves in a row that failed (0: the last one worked): 未保存 · 点击重试 shows, and 另存 after two retries. */
    var saveFails by remember { mutableIntStateOf(0) }
    /**
     * An encrypted file only reads: 标注 and 管理页面 say so instead ([LockedPills], with 解密
     * beside it). Nothing of such a file changes in here, so the open document is always the file.
     */
    var lockedAsked by remember { mutableIntStateOf(0) }
    var lockedShown by remember { mutableStateOf(false) }
    LaunchedEffect(lockedAsked) {
        if (lockedAsked == 0) return@LaunchedEffect
        lockedShown = true
        kotlinx.coroutines.delay(4000)
        lockedShown = false
    }
    /** Counts the failures, for the pill's red flash. */
    var saveFlash by remember { mutableIntStateOf(0) }
    /** 覆盖 was chosen: the next save writes over the changes made elsewhere. */
    var overwriteOk by remember { mutableStateOf(false) }
    /**
     * The same file through a link that may write it, when the one it was opened with may only
     * read (a file manager hands files over so): found among the links kept, or chosen once.
     */
    var writeUri by remember { mutableStateOf<Uri?>(null) }
    /** The file may only be read through its link, and no other is known: 选择文件 / 另存 is being asked. */
    var accessOpen by remember { mutableStateOf(false) }

    // each file keeps its own 深色背景 (a new one opens light)
    var dark by remember { mutableStateOf(prefs.darkFor(uri, basics.name, basics.size)) }
    // Dark pages always get dark glass; with 设置 → 液态玻璃颜色跟随系统 on, so does the system's dark mode.
    // Pages stay as chosen either way.
    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val style = (if (dark || (glassFollowsSystem && systemDark)) GlassStyle.Dark else GlassStyle.Light)
        // dark glass over light pages looks mid grey: the theme colour is mended for that
        .let { if (it.dark && !dark) it.copy(behind = Color.White) else it }
    var chrome by remember { mutableStateOf(true) }
    var menuOpen by remember { mutableStateOf(false) }
    var infoOpen by remember { mutableStateOf(false) }
    var gotoOpen by remember { mutableStateOf(false) }
    var protectOpen by remember { mutableStateOf(false) }
    /** The copy being saved gets 深色背景 written in. */
    var copyDark by remember { mutableStateOf(false) }
    /** 把标注固定到页面 for the copy being saved (asked each time, off unless turned on). */
    var copyFlat by remember { mutableStateOf(false) }
    /** The 「保留深色背景」 question is open, for this kind of copy. */
    var copyAsk by remember { mutableStateOf<CopyKind?>(null) }
    var copyAsked by remember { mutableStateOf(CopyKind.Plain) }
    var searchOpen by remember { mutableStateOf(false) }
    /** The scrollbar thumb is held: it shows the page number itself. */
    var scrubbing by remember { mutableStateOf(false) }
    var titleMenuOpen by remember { mutableStateOf(false) }
    var renameOpen by remember { mutableStateOf(false) }
    var renameCaps by remember { mutableStateOf(RecentOps.Caps(false, false)) }
    /** When the file's backup for 恢复原版 was made (see WorkCopy), or null: none. */
    var backupAt by remember { mutableStateOf<Long?>(null) }
    var restoreOpen by remember { mutableStateOf(false) }
    var renameAsk by remember { mutableStateOf<String?>(null) }
    var renameNow: (String) -> Unit = {}
    var exportJob by remember { mutableStateOf<Job?>(null) }
    var exportDone by remember { mutableIntStateOf(0) }
    var exportTotal by remember { mutableIntStateOf(0) }

    // ---- text recognition (OCR) for scanned pages ----
    var ocrJob by remember { mutableStateOf<Job?>(null) }
    var ocrDone by remember { mutableIntStateOf(0) }
    var ocrTotal by remember { mutableIntStateOf(0) }
    var ocrWaiting by remember { mutableStateOf(false) }
    // One engine per document, shared by automatic and menu recognition; the lock keeps them from
    // doing the same page twice (and from rendering two big pages at once).
    val ocrEngine = remember(doc) { lazy { Ocr.engine() } }
    val ocrLock = remember(doc) { kotlinx.coroutines.sync.Mutex() }
    /**
     * Saving (or putting the markup back) and taking other apps' stamps up never overlap: a stamp
     * taken up but not yet among the marks would count as deleted (see PdfDoc.liftOthers).
     */
    val inkLock = remember(doc) { kotlinx.coroutines.sync.Mutex() }
    val ocrKinds = remember(doc) { HashMap<Int, OcrKind>() }
    /** Recognised pages since the last save. */
    var ocrUnsaved by remember(doc) { mutableIntStateOf(0) }
    /** Pages that may still hold unrecognised text (scans, pictures), counted after a search. */
    var ocrPending by remember(doc) { mutableIntStateOf(0) }
    DisposableEffect(doc) {
        onDispose { if (ocrEngine.isInitialized()) runCatching { ocrEngine.value.close() } }
    }

    // ---- markup ----
    /** Where markup is saved: the file itself, or the copy picked when it could not be written. */
    var saveTarget by remember(doc) { mutableStateOf(uri) }
    val ink = remember(doc) {
        InkSession().apply {
            restore(prefs.inkTools)
            doc.texts = prefs.texts(uri)
            // kept with the file the marks go into; the document carries them through page edits
            texts = TextBook(doc.texts) { t ->
                doc.texts = t
                prefs.saveTexts(saveTarget, t)
                // and under the same file's other links (Prefs.findTwins)
                if (saveTarget == uri) prefs.twins(uri).forEach { prefs.saveTexts(it, t) }
            }
        }
    }
    // marks reaching past their page: drawn on the next page too, moved over, written into both
    remember(ink, state) {
        ink.space = ViewerSpace(state)
        doc.ghostsOf = ink::ghostsOf
    }
    // last used tool, colours and widths come back next time
    LaunchedEffect(ink) {
        snapshotFlow { ink.dump() }.collectLatest { delay(400); prefs.inkTools = it }
    }
    var paletteCollapsed by remember { mutableStateOf(false) }
    var colorOpen by remember { mutableStateOf(false) }
    var widthOpen by remember { mutableStateOf(false) }
    /** Colour picker for the selected marks (from the selection bar). */
    var selColorOpen by remember { mutableStateOf(false) }
    /** The line-weight strip over the selection bar, for a selected signature. */
    var sigWeightOpen by remember { mutableStateOf(false) }
    // the weight strip grows out of its pencil, as the "…" menu out of its button
    val sigAnim = remember { Animatable(0f) }
    LaunchedEffect(sigWeightOpen) {
        if (sigWeightOpen) sigAnim.animateTo(1f, spring(dampingRatio = 0.7f, stiffness = 400f))
        else sigAnim.animateTo(0f, spring(dampingRatio = 1f, stiffness = 650f))
    }
    /** The pencil's middle (window px), for the strip to grow out of. */
    var sigPenX by remember { mutableFloatStateOf(0f) }
    var sigPenY by remember { mutableFloatStateOf(0f) }
    var selBarRect by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
    LaunchedEffect(ink.selection.isEmpty()) { if (ink.selection.isEmpty()) { selColorOpen = false; sigWeightOpen = false } }
    var plusOpen by remember { mutableStateOf(false) }
    /** How far in the open markup palette's edges are (see InkPalette): its menus line up with them. */
    var paletteSide by remember { mutableStateOf(0.dp) }
    var afterSave by remember { mutableStateOf<(() -> Unit)?>(null) }
    /** [afterSave] waits for the file itself to be written too (see commit). */
    var afterBack by remember { mutableStateOf(true) }
    var textOpen by remember { mutableStateOf(false) }
    /** The text mark being edited (from the selection bar's pencil); null: adding new text. */
    var textTarget by remember { mutableStateOf<InkStroke?>(null) }
    var shapeOpen by remember { mutableStateOf(false) }
    var sigPopOpen by remember { mutableStateOf(false) }
    var sigManageOpen by remember { mutableStateOf(false) }
    var sigPadOpen by remember { mutableStateOf(false) }
    /** A signature drawn straight from "add signature" (none saved yet) goes onto the page too. */
    var sigPadInserts by remember { mutableStateOf(false) }
    var signatures by remember { mutableStateOf(prefs.signatures()) }

    // Menu morph: springy on the way out of the button, quick and calm on the way back.
    val menuAnim = remember { Animatable(0f) }
    var menuSize by remember { mutableStateOf(IntSize(1, 1)) }
    LaunchedEffect(menuOpen) {
        if (menuOpen) {
            // one underdamped spring: overshoots ~5% and settles in a single motion (a tween to
            // 1.06 followed by a separate spring back stalled at the peak)
            menuAnim.animateTo(1f, spring(dampingRatio = 0.7f, stiffness = 400f))
        } else {
            menuAnim.animateTo(0f, spring(dampingRatio = 1f, stiffness = 650f))
        }
    }
    val menuVisible by remember { derivedStateOf { menuOpen || menuAnim.value > 0.001f } }
    // Same morph for the title menu, out of the title capsule.
    val titleAnim = remember { Animatable(0f) }
    var titleMenuSize by remember { mutableStateOf(IntSize(1, 1)) }
    var titleSize by remember { mutableStateOf(IntSize(1, 1)) }
    LaunchedEffect(titleMenuOpen) {
        if (titleMenuOpen) {
            // one underdamped spring: overshoots ~5% and settles in a single motion (a tween to
            // 1.06 followed by a separate spring back stalled at the peak)
            titleAnim.animateTo(1f, spring(dampingRatio = 0.7f, stiffness = 400f))
        } else {
            titleAnim.animateTo(0f, spring(dampingRatio = 1f, stiffness = 650f))
        }
    }
    val titleMenuVisible by remember { derivedStateOf { titleMenuOpen || titleAnim.value > 0.001f } }

    // Real page sizes, in chunks, without blocking the first frame.
    LaunchedEffect(doc) {
        var i = 1
        while (i < doc.pageCount) {
            val to = minOf(doc.pageCount, i + 64)
            state.updateSizes(i, doc.pageSizes(i, to))
            i = to
        }
    }

    // Viewport + paddings that keep the first/last page clear of the floating bars.
    val bars = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    val topInset = bars.getTop(density)
    val bottomInset = bars.getBottom(density)
    var size by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(size, topInset, bottomInset, PageGap.compact) {
        if (size.width == 0) return@LaunchedEffect
        with(density) {
            val wasReady = state.isReady
            state.setViewport(
                size.width.toFloat(), size.height.toFloat(),
                topInset + (8.dp + BarHeight + BarGap).toPx(),
                bottomInset + (BarGap + BarHeight + BarGap).toPx(),
                4.dp.toPx(), PageGap.gap.toPx(),
            )
            if (!wasReady) prefs.position(basics.name, fileSize, uri)?.let { state.restoreAnchor(it) }
        }
    }

    // Remember where we were.
    LaunchedEffect(state) {
        snapshotFlow { state.currentPage }.collectLatest {
            delay(800)
            if (state.isReady) prefs.savePosition(basics.name, fileSize, state.anchor(), uri)
        }
    }
    DisposableEffect(state) {
        onDispose { if (state.isReady) prefs.savePosition(basics.name, fileSize, state.anchor(), uri) }
    }

    // Hide the system bars together with our own for a full-screen page.
    LaunchedEffect(chrome, searchOpen) {
        val ctl = (view.context as? Activity)?.window?.insetsController ?: return@LaunchedEffect
        ctl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (chrome || searchOpen) ctl.show(android.view.WindowInsets.Type.systemBars())
        else ctl.hide(android.view.WindowInsets.Type.systemBars())
    }
    LaunchedEffect(dark) {
        val ctl = (view.context as? Activity)?.window?.insetsController ?: return@LaunchedEffect
        val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        ctl.setSystemBarsAppearance(if (dark) 0 else mask, mask)
    }

    fun jumpTo(m: SearchMatch) {
        val r = m.rects.firstOrNull() ?: return
        val target = state.offsetForRect(m.page, r)
        val sx = state.offX
        val sy = state.offY
        scope.launch {
            animate(0f, 1f, animationSpec = tween(280)) { v, _ ->
                state.setOffsets(sx + (target.x - sx) * v, sy + (target.y - sy) * v)
            }
        }
    }

    fun scrollToPage(page: Int) {
        val sy = state.offY
        val ty = state.offsetForPage(page)
        scope.launch {
            animate(0f, 1f, animationSpec = tween(320)) { v, _ -> state.setOffsetY(sy + (ty - sy) * v) }
        }
    }

    /** Sends [file] (see share: the file is saved first). */
    fun shareNow(file: Uri) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, file)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { context.startActivity(Intent.createChooser(send, basics.name)) }
            .onFailure { Toast.makeText(context, context.getString(R.string.cant_share), Toast.LENGTH_SHORT).show() }
    }

    // Save a plain copy (as it is, or with 深色背景 written in) wherever the user picks.
    val copySaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { dest ->
        if (dest == null) return@rememberLauncherForActivityResult
        Toast.makeText(context, context.getString(R.string.saving), Toast.LENGTH_SHORT).show()
        // finished even when the reader is left meanwhile (a big file takes a while): the
        // document closes after it ([PdfDoc.hold])
        doc.hold()
        scope.launch(kotlinx.coroutines.NonCancellable) {
            val ok = try {
                runCatching {
                    val out = withContext(Dispatchers.IO) { context.contentResolver.openFileDescriptor(dest, "wt") }
                        ?: error("can't write the file")
                    out.use { doc.writeCopy(context, it, dark = copyDark, flat = copyFlat) }
                }.onFailure { android.util.Log.w("LumiliPDF", "save copy", it) }.isSuccess
            } finally {
                doc.release()
            }
            if (!ok) runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, dest) }
            Toast.makeText(context, context.getString(if (ok) R.string.saved_copy else R.string.save_failed), Toast.LENGTH_SHORT).show()
        }
    }

    suspend fun ocrKind(i: Int): OcrKind = ocrKinds[i] ?: doc.ocrKind(i).also { ocrKinds[i] = it }

    suspend fun needsOcr(i: Int) = doc.ocr[i] == null && ocrKind(i) != OcrKind.None

    suspend fun saveOcr() {
        if (ocrUnsaved == 0) return
        ocrUnsaved = 0
        runCatching { Ocr.save(context, basics.name, fileSize, doc.ocr) }
    }

    /**
     * Recognises page [i] unless it is done already. A scanned page keeps everything; a page with
     * its own text keeps only what its text layer lacks (the text inside its pictures). Pages that
     * turn out to hold nothing are stored too, so they are not tried again.
     */
    suspend fun recognizePage(i: Int, onWaiting: (Boolean) -> Unit): Boolean = ocrLock.withLock {
        if (doc.ocr[i] != null) return@withLock false
        val kind = ocrKind(i)
        if (kind == OcrKind.None) return@withLock false
        val engine = ocrEngine.value
        val sz = doc.pageSizes(i, i + 1)
        val k = engine.scaleFor(sz[0], sz[1])
        val bmp = doc.renderFull(i, (sz[0] * k).roundToInt().coerceAtLeast(1), (sz[1] * k).roundToInt().coerceAtLeast(1))
        var page = try { engine.recognize(bmp, k, onWaiting) } finally { bmp.recycle() }
        if (kind == OcrKind.Mixed) page = Ocr.withoutText(page, doc.pageText(i))
        doc.ocr = doc.ocr + (i to page)
        ocrUnsaved++
        true
    }

    /**
     * Recognises every page that may hold unrecognised text (scans, pictures), starting at the
     * current one, with a progress pill. The automatic pass only does the pages being read.
     */
    fun runOcr() {
        if (ocrJob?.isActive == true) return
        ocrJob = scope.launch {
            try {
                val start = state.currentPage
                val order = (0 until doc.pageCount).map { (start + it) % doc.pageCount }
                val todo = order.filter { needsOcr(it) }
                if (todo.isEmpty()) {
                    val any = (0 until doc.pageCount).any { ocrKind(it) != OcrKind.None }
                    Toast.makeText(context, context.getString(if (any) R.string.ocr_all_done else R.string.ocr_not_needed), Toast.LENGTH_SHORT).show()
                    ocrPending = 0
                    return@launch
                }
                ocrTotal = todo.size
                ocrDone = 0
                for (i in todo) {
                    recognizePage(i) { ocrWaiting = it }
                    ocrDone++
                    if (ocrUnsaved >= 5) saveOcr()
                }
                ocrPending = 0
                Toast.makeText(context, context.resources.getQuantityString(R.plurals.ocr_done, todo.size, todo.size), Toast.LENGTH_SHORT).show()
                if (search.query.isNotBlank()) search.run(search.query, state.currentPage) { jumpTo(it) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                android.util.Log.e("LumiliPDF", "OCR failed", e)
                Toast.makeText(context, context.getString(R.string.ocr_failed, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
            } finally {
                ocrWaiting = false
                withContext(kotlinx.coroutines.NonCancellable) { saveOcr() }
            }
        }
    }

    // Automatic recognition, quietly in the background: once reading settles on a page, that page
    // and its neighbours (a short document: all of it, from here on). Saved results load first.
    LaunchedEffect(doc) {
        val saved = Ocr.load(context, basics.name, fileSize)
        if (saved.isNotEmpty()) doc.ocr = saved + doc.ocr
        var failed = false
        snapshotFlow { state.currentPage }.collectLatest { p ->
            if (failed) return@collectLatest
            delay(900)
            val n = doc.pageCount
            val order = if (n <= OcrAutoAllPages) (0 until n).map { (p + it) % n }
                else listOf(p, p + 1, p - 1).filter { it in 0 until n }
            try {
                for (i in order) {
                    if (!needsOcr(i)) continue
                    recognizePage(i) { }
                    if (ocrUnsaved >= 5) saveOcr()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                // e.g. no model available: stay quiet, the menu still offers it (and reports why)
                android.util.Log.w("LumiliPDF", "auto OCR stopped", e)
                failed = true
            } finally {
                withContext(kotlinx.coroutines.NonCancellable) { saveOcr() }
            }
        }
    }

    // After a search: how many pages might still hold text it could not look at yet.
    LaunchedEffect(search.running, search.query) {
        if (search.running || search.query.isBlank()) return@LaunchedEffect
        ocrPending = (0 until doc.pageCount).count { needsOcr(it) }
    }

    val baseName = basics.name.removeSuffix(".pdf").removeSuffix(".PDF")
    fun darkSuffix() = if (copyDark) context.getString(R.string.dark_file_suffix) else ""

    /** Saves a copy of [kind]; while 深色背景 is on, asks first whether to keep it in the copy. */
    fun saveCopy(kind: CopyKind, ask: Boolean = true) {
        if (ask) {
            copyAsk = kind
            copyAsked = kind
            return
        }
        when (kind) {
            CopyKind.Plain -> copySaver.launch(baseName + darkSuffix() + ".pdf")
        }
    }


    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    lateinit var requestWrite: () -> Unit

    /**
     * The file was written again and its size changed: what is kept by name and size (the reading
     * place, recognised text, the recent files entry) moves along, or it would be lost next time.
     */
    suspend fun followSize() {
        // ours now: what a later write compares with
        doc.baseSig = withContext(Dispatchers.IO) { FileInfo.signature(context, uri) }
        overwriteOk = false
        // the file's own size (what the system says may still be the one before)
        val now = withContext(Dispatchers.IO) { FileInfo.realSize(context, uri).takeIf { it > 0 } ?: FileInfo.basics(context, uri).size }
        val was = fileSize
        android.util.Log.i("LumiliPDF", "size after writing: $was -> $now (the system says ${withContext(Dispatchers.IO) { FileInfo.basics(context, uri).size }})")
        if (now < 0 || was < 0 || now == was) return
        if (state.isReady) prefs.savePosition(basics.name, was, state.anchor(), uri)
        prefs.movePosition(basics.name, basics.name, was, now)
        runCatching { Ocr.move(context, basics.name, was, basics.name, now) }
        prefs.resizeRecent(uri, now)
        prefs.opened(uri, basics.name, now)
        fileSize = now
    }

    /**
     * Saves pending strokes and page edits: into the app's copy of the file (see WorkCopy; the file
     * itself only gets it when it is left, [writeBack]), or into the file 另存 chose. False when it
     * could not (write access is then requested if [interactive]).
     */
    suspend fun saveInk(interactive: Boolean): Boolean {
        inkLock.withLock {
        val list = ink.pending()
        // saved elsewhere instead of into this file: what the copy has goes there too
        val toOther = saveTarget != uri && doc.pendingBack
        // nothing left to write is not nothing changed: erasing every mark must still save the
        // file (the marks were taken out of the document; the file still has them)
        if (!toOther && list.isEmpty() && !ink.dirty && !doc.pagesDirty) return true
        if (!toOther && !ink.dirty && !doc.pagesDirty) {
            // Only loaded for editing, nothing changed: put it back in memory, leave the file alone.
            doc.putBackInk(list, unchanged = true)
            val g = doc.editGen + 1
            ink.markSaved(list, g)
            doc.editGen = g
            return true
        }
        return try {
            doc.saveInk(context, list, uri, saveTarget)
            if (toOther) doc.forgetCopy(context)
            val g = doc.editGen + 1
            ink.markSaved(list, g)
            doc.editGen = g
            saveFails = 0
            true
        } catch (e: SecurityException) {
            android.util.Log.w("LumiliPDF", "save markup: no access", e)
            if (interactive) requestWrite()
            false
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // in the background too: the pill stays until a save works (what is drawn is in memory)
            android.util.Log.w("LumiliPDF", "save markup", e)
            saveFails++
            saveFlash++
            false
        }
        }
    }

    /**
     * Puts the app's copy into the file itself (the file is being left, shared, renamed). False when
     * it could not: the file was changed elsewhere (覆盖 / 另存 is asked if [interactive]), it may
     * not be written (access is asked for), or writing failed (the pill; the copy stays).
     */
    suspend fun writeBack(interactive: Boolean): Boolean {
        if (!doc.pendingBack || saveTarget != uri) return true
        // changed elsewhere since the edits started from it: never written over unasked
        if (!overwriteOk) {
            val was = doc.baseSig
            // (a provider that gives no size or no seeking: not known, not asked about)
            val now = if (was == null) null else withContext(Dispatchers.IO) { FileInfo.signature(context, uri) }
            if (was != null && now != null && now != was) {
                if (interactive) changedOpen = true
                return false
            }
        }
        return try {
            val to = writeUri
            if (to != null) doc.writeBack(context, to) else doc.writeBack(context)
            followSize()
            if (to != null) {
                // in 最近打开 from now on through the link that may write it (the one it was opened
                // with could not go there: it is not kept), its texts' words along
                prefs.texts(uri)?.let { prefs.saveTexts(to, it) }
                prefs.addRecent(to, basics.name, fileSize)
            }
            saveFails = 0
            true
        } catch (e: SecurityException) {
            android.util.Log.w("LumiliPDF", "write back: no access", e)
            // the same file through a link kept from 打开 PDF: written there, nothing asked
            if (writeUri == null) {
                val twin = withContext(Dispatchers.IO) { FileInfo.writableTwin(context, uri) }
                if (twin != null) {
                    writeUri = twin
                    return writeBack(interactive)
                }
            }
            if (interactive) requestWrite()
            false
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // a write that broke off halfway changed the file too: by us, not elsewhere
            doc.baseSig = withContext(Dispatchers.IO) { FileInfo.signature(context, uri) }
            android.util.Log.w("LumiliPDF", "write back", e)
            saveFails++
            saveFlash++
            false
        }
    }

    /**
     * Save, then run [after]; with [back], the file itself gets what was saved first (it is being
     * left). If that has to wait (write access asked for, 覆盖 / 另存, a retry), so does [after].
     */
    fun commit(back: Boolean = true, after: () -> Unit) {
        scope.launch {
            if (saveInk(interactive = true) && (!back || writeBack(interactive = true))) {
                afterSave = null
                after()
            } else {
                afterSave = after
                afterBack = back
            }
        }
    }

    /** What waited for a save, once more (the pill, write access given, 覆盖, 另存). */
    fun retry() = commit(afterBack, afterSave ?: {})

    /**
     * Shares the file as it is now: unsaved markup and page edits are written first (the file was
     * sent without them); saved elsewhere, because this one could not be written, that file goes.
     */
    fun share() = commit {
        // without its old versions (what markup was before it was changed or deleted): a copy
        // that has none; the file itself when it has none, or is encrypted
        if (doc.encrypted) return@commit shareNow(saveTarget)
        doc.hold()
        scope.launch {
            val clean = try {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val f = ShareProvider.newFile(context, basics.name)
                        val did = f.outputStream().buffered().use { doc.writeClean(it) }
                        if (did) ShareProvider.uriFor(context, f) else { f.delete(); null }
                    }.onFailure { android.util.Log.w("LumiliPDF", "clean for share", it) }.getOrNull()
                }
            } finally {
                doc.release()
            }
            shareNow(clean ?: saveTarget)
        }
    }

    /** 清除旧版本: the file itself without them (backed up first, 恢复原版 brings it back). */
    fun cleanNow() = commit {
        scope.launch {
            toast(context.getString(R.string.cleaning))
            val r = try {
                val to = writeUri ?: run {
                    val ok = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openFileDescriptor(uri, "rw")?.close() }.isSuccess }
                    if (ok) null else withContext(Dispatchers.IO) { FileInfo.writableTwin(context, uri) }?.also { writeUri = it }
                }
                if (to != null) doc.cleanFile(context, to) else doc.cleanFile(context)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: PdfCompact.Signed) {
                toast(context.getString(R.string.clean_signed))
                return@launch
            } catch (e: SecurityException) {
                toast(context.getString(R.string.markup_no_permission))
                return@launch
            } catch (e: Exception) {
                android.util.Log.w("LumiliPDF", "clean", e)
                toast(context.getString(R.string.clean_failed, e.message ?: e.javaClass.simpleName))
                return@launch
            }
            if (r == null) {
                toast(context.getString(R.string.clean_nothing))
                return@launch
            }
            toast(context.getString(R.string.cleaned,
                android.text.format.Formatter.formatShortFileSize(context, r.first),
                android.text.format.Formatter.formatShortFileSize(context, r.second)))
            // its size changed: the reading place and recognised text go with it
            followSize()
            onReload(null)
        }
    }

    /** Renames the open file (markup is saved first); the reader reopens it under the new name. */
    fun renameDoc(name: String) {
        commit { renameNow(name) }
    }

    /** Pages as JPEG pictures into Pictures/<app name> (with saved markup; no permission needed). */
    fun exportImages(all: Boolean) {
        if (exportJob?.isActive == true) return
        commit(back = false) {
            exportJob = scope.launch {
                val pages = if (all) (0 until doc.pageCount).toList() else listOf(state.currentPage)
                exportTotal = pages.size
                exportDone = 0
                val base = basics.name.removeSuffix(".pdf").removeSuffix(".PDF")
                val digits = doc.pageCount.toString().length
                val cr = context.contentResolver
                val folder = context.getString(R.string.export_folder)
                try {
                    for (i in pages) {
                        val sz = doc.pageSizes(i, i + 1)
                        // about 200 dpi, at most 4096 px on the long side
                        val k = minOf(200f / 72f, 4096f / maxOf(sz[0], sz[1]))
                        val bmp = doc.renderFull(i, (sz[0] * k).roundToInt().coerceAtLeast(1), (sz[1] * k).roundToInt().coerceAtLeast(1), withInk = true)
                        try {
                            withContext(Dispatchers.IO) {
                                val values = android.content.ContentValues().apply {
                                    put(MediaStore.Images.Media.DISPLAY_NAME, context.getString(R.string.export_file_name, base, (i + 1).toString().padStart(digits, '0')))
                                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                                    put(MediaStore.Images.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES + "/" + folder)
                                    put(MediaStore.Images.Media.IS_PENDING, 1)
                                }
                                val item = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("can't create the picture")
                                try {
                                    (cr.openOutputStream(item) ?: error("can't write the file")).use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it) }
                                    cr.update(item, android.content.ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                                } catch (e: Exception) {
                                    cr.delete(item, null, null)
                                    throw e
                                }
                            }
                        } finally {
                            bmp.recycle()
                        }
                        exportDone++
                    }
                    toast(if (pages.size == 1) context.getString(R.string.exported_one, folder) else context.resources.getQuantityString(R.plurals.exported_many, pages.size, pages.size, folder))
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    toast(context.getString(R.string.export_failed, e.message ?: e.javaClass.simpleName))
                }
            }
        }
    }


    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { dest ->
        if (dest == null) {
            toast(context.getString(R.string.markup_not_saved))
            afterSave = null
            return@rememberLauncherForActivityResult
        }
        saveTarget = dest
        retry()
    }
    // Renaming a file the app didn't make may need the system's OK; then it is tried again.
    val renameConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val name = renameAsk ?: return@rememberLauncherForActivityResult
        renameAsk = null
        if (r.resultCode == Activity.RESULT_OK) renameNow(name)
    }
    renameNow = { name ->
        scope.launch {
            runCatching { RecentOps.rename(context, uri, name) }
                .onSuccess { next ->
                    if (state.isReady) prefs.savePosition(basics.name, fileSize, state.anchor(), uri)
                    prefs.movePosition(basics.name, name, fileSize)
                    Ocr.move(context, basics.name, fileSize, name, fileSize)
                    WorkCopy.move(context, uri, next)
                    prefs.replaceRecent(uri, next, name)
                    onRenamed(next)
                }
                .onFailure {
                    if (it is RecentOps.NeedsConsent) {
                        renameAsk = name
                        renameConsent.launch(IntentSenderRequest.Builder(it.request).build())
                    } else {
                        toast(context.getString(R.string.rename_failed, it.message ?: context.getString(R.string.not_supported_here)))
                    }
                }
        }
    }
    val writeRequest = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) retry()
        else {
            toast(context.getString(R.string.markup_no_permission))
            afterSave = null
        }
    }
    // The file chosen for 选择文件: kept (read and write), and written back through from now on if
    // it is the same file (the same bytes).
    val grantPick = rememberLauncherForActivityResult(object : ActivityResultContracts.OpenDocument() {
        override fun createIntent(context: android.content.Context, input: Array<String>): Intent =
            super.createIntent(context, input).apply {
                FileInfo.pickerFolder(context, uri)?.let { putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, it) }
            }
    }) { picked ->
        if (picked == null) {
            toast(context.getString(R.string.markup_not_saved))
            afterSave = null
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val same = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        picked, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }
                val a = FileInfo.signature(context, picked)
                a != null && a == FileInfo.signature(context, uri)
            }
            if (!same) {
                toast(context.getString(R.string.access_not_same))
                afterSave = null
                return@launch
            }
            writeUri = picked
            retry()
        }
    }
    requestWrite = {
        val media = saveTarget == uri && uri.authority == MediaStore.AUTHORITY
        val sender = if (media) runCatching { MediaStore.createWriteRequest(context.contentResolver, listOf(uri)).intentSender }.getOrNull() else null
        if (sender != null) {
            writeRequest.launch(IntentSenderRequest.Builder(sender).build())
        } else if (saveTarget == uri) {
            // the file itself: it may be chosen once in the system file picker (which may write it)
            accessOpen = true
        } else {
            toast(context.getString(R.string.markup_choose_location))
            saveAs.launch(basics.name.removeSuffix(".pdf").removeSuffix(".PDF") + context.getString(R.string.markup_file_suffix) + ".pdf")
        }
    }

    // In markup mode, saved markup on the pages in view becomes editable (eraser, undo).
    LaunchedEffect(ink.active, doc.editGen) { selector.clear() }

    // Also after a save while still in markup mode (leaving the app saves quietly): what was just
    // written is taken out again, or the eraser and lasso could not reach it.
    LaunchedEffect(ink.active, doc.editGen) {
        if (!ink.active) return@LaunchedEffect
        snapshotFlow { state.visibleRange() }.collect { range ->
            var changed = false
            // A mark reaching onto the next page is written there too, as a copy (see
            // InkSession.ghostsOf): the copies are left out, and both pages are taken out together
            // (else the copy stays in the file while the mark moves, or is dropped with no mark to
            // write it again).
            val queue = ArrayDeque(range.toList())
            try {
            while (queue.isNotEmpty()) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val i = queue.removeFirst()
                if (i in ink.loadedPages || i !in 0 until doc.pageCount) continue
                // taken off the page and handed to the markup as one step, never cut in two: marks
                // taken off but dropped (markup mode ending meanwhile) would be out of reach, and
                // gone from the file at the next save
                val got = withContext(kotlinx.coroutines.NonCancellable) {
                    try {
                        doc.takeInk(i)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.w("LumiliPDF", "take markup off page $i", e)
                        emptyList()
                    }
                }
                val (copies, own) = got.partition { ink.isCopy(it) }
                ink.loaded(i, own)
                if (got.isNotEmpty()) changed = true
                copies.forEach { queue += ink.homeOf(it) }
                own.forEach { st -> ink.reach(st).forEach { queue += it } }
            }
            } finally {
                // also when stopped halfway: the pages taken off must render without their marks
                if (changed) doc.editGen += 1
            }
        }
    }

    // Other apps' stamps taken up are pictures (PdfDoc.liftOthers): shown bigger than they were
    // drawn (resized, zoomed in), drawn again sharper once the view settles (PdfDoc.sharperOther).
    LaunchedEffect(ink.active) {
        if (!ink.active) return@LaunchedEffect
        snapshotFlow { Triple(state.zoom, ink.strokes.filter { it.other != null }, ink.moving) }
            .collectLatest { (zoom, list, moving) ->
                if (moving || list.isEmpty()) return@collectLatest
                kotlinx.coroutines.delay(350)
                for (st in list) {
                    val o = st.other ?: continue
                    if (st.page !in 0 until state.pageCount) continue
                    val img = o.sharper ?: st.image ?: continue
                    val q = st.fullQuad
                    val a = kotlin.math.hypot(q[2] - q[0], q[3] - q[1])
                    val b = kotlin.math.hypot(q[6] - q[0], q[7] - q[1])
                    if (a <= 0f || b <= 0f) continue
                    val shown = maxOf(a, b) * state.pageW / state.ptsW(st.page) * zoom
                    val have = maxOf(img.width, img.height)
                    if (shown <= have * 1.25f) continue
                    // a little sharper than shown; never a huge picture (long side, pixels)
                    val ratio = minOf(a, b) / maxOf(a, b)
                    var want = minOf(shown * 1.2f, 3072f)
                    if (want * want * ratio > 6e6f) want = kotlin.math.sqrt(6e6f / ratio)
                    if (want <= have * 1.1f) continue
                    doc.sharperOther(o, want.roundToInt())?.let { o.sharper = it }
                }
            }
    }

    // Other apps' stamps the lasso took: taken up whole (to move, resize or delete as one, see
    // PdfDoc.liftOthers) and selected with the rest. Once taken up they must become marks, or
    // the next save would take them for deleted: never cut off halfway, never during a save.
    LaunchedEffect(ink.lassoSeq) {
        val seq = ink.lassoSeq
        if (seq == 0 || !ink.active) return@LaunchedEffect
        val found = try {
            doc.othersOn(ink.lassoPages())
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("LumiliPDF", "other stamps", e)
            emptyList()
        }
        val hits = found.filter { ink.lassoTakes(it) }
        if (hits.isEmpty()) return@LaunchedEffect
        withContext(kotlinx.coroutines.NonCancellable) {
            inkLock.withLock {
                if (!ink.active) return@withLock
                val got = try {
                    doc.liftOthers(hits)
                } catch (e: Exception) {
                    android.util.Log.w("LumiliPDF", "lift other stamps", e)
                    emptyList()
                }
                if (got.isEmpty()) return@withLock
                ink.adopt(got, seq)
                doc.editGen += 1
            }
        }
    }

    /** Page and point (page points) at the middle of the screen, kept a little inside the page. */
    fun viewCenter(): Triple<Int, Float, Float> {
        val z = state.zoom
        val sx = state.viewportW / 2
        val sy = (state.viewportH + state.padTop - state.padBottom) / 2
        val p = state.pageAtDocY((sy + state.offY) / z)
        val left = state.margin * z - state.offX
        val top = state.tops[p] * z - state.offY
        val x = (sx - left) / (state.pageW * z / state.ptsW(p))
        val y = (sy - top) / (state.heights[p] * z / state.ptsH(p))
        val m = 30f
        return Triple(p, x.coerceIn(m, state.ptsW(p) - m), y.coerceIn(m, state.ptsH(p) - m))
    }

    /** Points per screen dp at the current zoom on page [p]. */
    fun ptPerDp(p: Int) = density.density / (state.pageW * state.zoom / state.ptsW(p))

    fun insertShape(k: ShapeKind) {
        val (p, x, y) = viewCenter()
        ink.insert(shapeStrokes(k, p, x, y, 110f * ptPerDp(p), ink.color(InkTool.Pen), ink.width(InkTool.Pen)))
    }

    fun insertText(text: String, weight: Int) {
        val (p, x, y) = viewCenter()
        textStroke(text, 0, weight, p, x, y, 18f, ink.color(InkTool.Pen))?.let { ink.insert(listOf(it)) }
    }

    fun insertSignature(sig: Signature) {
        val (p, x, y) = viewCenter()
        ink.insert(signatureStrokes(sig, p, x, y, 180f * ptPerDp(p), ink.color(InkTool.Pen)))
    }

    fun insertPhoto(img: android.graphics.Bitmap) {
        val (p, x, y) = viewCenter()
        ink.insert(listOf(photoStroke(img, p, x, y, 200f * ptPerDp(p), state.ptsW(p), state.ptsH(p))))
    }

    // the system photo picker: no storage permission needed
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { picked ->
        if (picked == null) return@rememberLauncherForActivityResult
        scope.launch {
            val img = withContext(Dispatchers.IO) { decodePhoto(context, picked) }
            if (img == null) Toast.makeText(context, context.getString(R.string.cant_read_photo), Toast.LENGTH_SHORT).show()
            else insertPhoto(img)
        }
    }

    fun enterInk() {
        if (doc.encrypted) { lockedAsked++; return }
        ink.active = true
        chrome = true
        paletteCollapsed = false
    }

    /** Ends markup mode (what is drawn is saved first), then [after]. */
    fun exitInk(after: () -> Unit = {}) {
        android.util.Log.i("LumiliPDF", "markup ends: changed ${ink.dirty}, ${ink.pending().size} marks to save, ${ink.selection.size} selected")
        colorOpen = false
        widthOpen = false
        selColorOpen = false
        plusOpen = false
        commit(back = false) { ink.active = false; after() }
    }

    fun leave() {
        if (!doc.held) return commit(after = onBack)
        // a copy is being saved (另存): what is left to save waits behind it on the document's
        // thread, the home screen does not. Saved without asking anything; what cannot be written
        // back now stays in the app's copy for the next time the file is opened (WorkCopy).
        doc.hold()
        val job = scope.launch(kotlinx.coroutines.NonCancellable) {
            try {
                if (saveInk(interactive = false)) writeBack(interactive = false)
            } finally {
                doc.release()
            }
        }
        PdfDoc.finishLater(uri, job)
        onBack()
    }

    /**
     * [then], for a copy of the document (另存副本, 加密副本, 解锁副本): markup mode ends first, what
     * is drawn saved. While it is on, the marks edited are out of the open document, the ones not
     * saved yet were never in it, and other apps' stamps taken up are hidden there: the copy would
     * lack them (saving alone is not enough: the pages in view are taken out again at once).
     */
    fun markupIn(then: () -> Unit) = if (ink.active) exitInk(then) else then()

    /**
     * 恢复原版: the backup goes into the file; what was done since (saved or not) is dropped, and
     * the file is opened anew.
     */
    fun restoreNow() {
        scope.launch {
            try {
                val backup = WorkCopy.backupFile(context, uri)
                val to = writeUri ?: run {
                    // may the file be written through its own link? if not, through one kept
                    val ok = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openFileDescriptor(uri, "rw")?.close() }.isSuccess }
                    if (ok) null else withContext(Dispatchers.IO) { FileInfo.writableTwin(context, uri) }?.also { writeUri = it }
                }
                if (to != null) doc.restore(context, backup, to) else doc.restore(context, backup)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: SecurityException) {
                toast(context.getString(R.string.markup_no_permission))
                return@launch
            } catch (e: Exception) {
                android.util.Log.w("LumiliPDF", "restore", e)
                toast(context.getString(R.string.restore_failed, e.message ?: e.javaClass.simpleName))
            }
            // its size changed: the reading place and recognised text go with it
            followSize()
            onReload(null)
        }
    }


    /**
     * 解密: what is not saved yet goes into the file first, then the file itself is written without
     * its encryption and restrictions (the file as it was is kept for 恢复原版), and opened anew.
     */
    fun decryptNow() = commit {
        scope.launch {
            try {
                val to = writeUri ?: run {
                    // may the file be written through its own link? if not, through one kept
                    val ok = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openFileDescriptor(uri, "rw")?.close() }.isSuccess }
                    if (ok) null else withContext(Dispatchers.IO) { FileInfo.writableTwin(context, uri) }?.also { writeUri = it }
                }
                if (to != null) doc.decryptFile(context, to) else doc.decryptFile(context)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: SecurityException) {
                toast(context.getString(R.string.markup_no_permission))
                return@launch
            } catch (e: Exception) {
                android.util.Log.w("LumiliPDF", "decrypt", e)
                toast(context.getString(R.string.decrypt_failed, e.message ?: e.javaClass.simpleName))
                return@launch
            }
            toast(context.getString(R.string.decrypted))
            // its size changed: the reading place and recognised text go with it
            followSize()
            onReload(null)
        }
    }

    /**
     * 加密: as [decryptNow], the file itself then needing [pw] to open (it is opened anew with it).
     */
    fun encryptNow(pw: String) = commit {
        scope.launch {
            toast(context.getString(R.string.encrypting))
            try {
                val to = writeUri ?: run {
                    val ok = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openFileDescriptor(uri, "rw")?.close() }.isSuccess }
                    if (ok) null else withContext(Dispatchers.IO) { FileInfo.writableTwin(context, uri) }?.also { writeUri = it }
                }
                if (to != null) doc.encryptFile(context, pw, to) else doc.encryptFile(context, pw)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: SecurityException) {
                toast(context.getString(R.string.markup_no_permission))
                return@launch
            } catch (e: Exception) {
                android.util.Log.w("LumiliPDF", "encrypt", e)
                toast(e.message?.let { context.getString(R.string.encrypt_failed_reason, it) } ?: context.getString(R.string.encrypt_failed))
                return@launch
            }
            toast(context.getString(R.string.encrypt_done))
            followSize()
            onReload(pw)
        }
    }

    // ---- top bar: markup on/off morphs it like the search bar does (EdgeMorph): the title's glass
    // becomes [undo redo], ⋯ stays ⋯ (✓ grows in beside it) and back, edge by edge; the old content fades out,
    // the new fades in. 0: settled; 1: morphing (the rows draw no glass, the two capsules are it)
    var barInk by remember { mutableStateOf(ink.active) }
    var barPhase by remember { mutableIntStateOf(0) }
    val normalRects = remember { mutableStateListOf(Rect.Zero, Rect.Zero) } // title, ⋯
    /** The bottom toolbar (标注 first), where [LockedPills] come out. */
    var bottomBar by remember { mutableStateOf(Rect.Zero) }
    val inkRects = remember { mutableStateListOf(Rect.Zero, Rect.Zero) } // [undo redo], ✓ (the ⋯ becomes it)
    var barFrom by remember { mutableStateOf(listOf(Rect.Zero, Rect.Zero)) }
    var barOrigin by remember { mutableStateOf(Offset.Zero) }
    val barMorphs = remember { List(2) { EdgeMorph() } }
    val barOld = remember { Animatable(0f) }
    val barNew = remember { Animatable(1f) }
    val barGlass = remember { Animatable(0f) }
    fun barTo(i: Int) = (if (barInk) inkRects else normalRects)[i]
    fun barNow(i: Int) = barMorphs[i].rect(barFrom[i], barTo(i))
    LaunchedEffect(ink.active) {
        if (ink.active == barInk) return@LaunchedEffect
        val morphing = barPhase == 1
        val from = if (morphing) List(2) { barNow(it) } else (if (barInk) inkRects else normalRects).toList()
        val oldAlpha = if (morphing) barNew.value else 1f
        if (from.any { it.width <= 0f }) { barInk = ink.active; barPhase = 0; return@LaunchedEffect }
        // measured afresh where the new row is laid out now
        val target = if (ink.active) inkRects else normalRects
        target[0] = Rect.Zero; target[1] = Rect.Zero
        barFrom = from
        barMorphs.forEach { m -> listOf(m.l, m.r, m.t, m.b).forEach { it.snapTo(0f) } }
        barOld.snapTo(oldAlpha)
        barNew.snapTo(0f)
        barGlass.snapTo(1f)
        barInk = ink.active
        barPhase = 1
        snapshotFlow { target.all { it.width > 0f } }.first { it }
        kotlinx.coroutines.coroutineScope {
            launch { barOld.animateTo(0f, tween(90)) }
            val fadeIn = launch { delay(170); barNew.animateTo(1f, tween(160)) }
            barMorphs.forEachIndexed { i, m -> launch { m.go(1f, from[i], barTo(i), density.density) } }
            fadeIn.join()
        }
        // settled: the capsules are exactly the row's own glass now, so it just takes over (fading
        // one into the other would put two shadows on top of each other for a moment)
        barPhase = 0
    }

    // ---- 管理页面: the pages as cards to move, turn, copy, delete (see PageBoard) ----
    val pageThumbs = remember(doc) { PageThumbs() }
    var pagesOpen by remember { mutableStateOf(false) }
    // new markup: the older copies of the pages would not have it
    LaunchedEffect(ink.dirty) { if (ink.dirty) doc.clearPageHistory() }

    /**
     * All markup into the open document (not into the file yet), so it is part of its page and
     * goes wherever the page goes. The file changes at the next save, as with any page edit.
     */
    suspend fun flushInk() {
        inkLock.withLock {
            val list = ink.pending()
            val changed = ink.dirty
            doc.putBackInk(list, unchanged = !changed)
            val g = doc.editGen + 1
            ink.markSaved(list, g)
            // drawn by us until the page shows them: the pages are about to move
            ink.strokes.clear()
            doc.editGen = g
            if (changed) doc.pagesDirty = true
        }
    }

    fun openPages() {
        menuOpen = false
        if (doc.encrypted) { lockedAsked++; return }
        scope.launch {
            if (ink.active) {
                colorOpen = false; widthOpen = false; selColorOpen = false; plusOpen = false
                ink.active = false
            }
            selector.clear()
            runCatching { flushInk() }.onFailure {
                toast(context.getString(R.string.markup_save_failed, it.message ?: it.javaClass.simpleName))
                return@launch
            }
            val ids = doc.pageIds
            if (ids != null && ids.size == doc.pageCount) pageThumbs.set(ids) else pageThumbs.reset(doc.pageCount)
            pagesOpen = true
        }
    }

    /** The pages changed: lay them out again, with [focus] (or the page that was there) at the top. */
    suspend fun pagesEdited(focus: Int?) {
        selector.clear()
        if (search.query.isNotBlank()) search.clear()
        ink.strokes.clear()
        val n = doc.pageCount
        val at = (focus ?: state.currentPage).coerceIn(0, n - 1)
        state.setPages(doc.pageSizes(0, n), at)
        // the words of inserted texts, moved with their pages (or back, for an undo)
        ink.texts?.replace(doc.texts)
        doc.editGen += 1
    }

    // Leaving the app (home, recents): save quietly so nothing is lost if the process dies.
    DisposableEffect(ink) {
        val lifecycle = (context as? androidx.activity.ComponentActivity)?.lifecycle
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP && (ink.dirty || doc.pagesDirty)) scope.launch { saveInk(interactive = false) }
        }
        lifecycle?.addObserver(obs)
        onDispose { lifecycle?.removeObserver(obs) }
    }

    fun toggleDark() {
        dark = !dark
        prefs.setDark(uri, dark)
        prefs.twins(uri).forEach { prefs.setDark(it, dark) }
    }

    LaunchedEffect(search) {
        snapshotFlow { search.query }.collectLatest { q ->
            delay(300)
            search.run(q, state.currentPage) { jumpTo(it) }
        }
    }

    /** Something over the page that back closes first (the handler below). */
    val popupOpen = titleMenuOpen || renameOpen || selector.sel != null || protectOpen || copyAsk != null || menuOpen || infoOpen ||
        gotoOpen || searchOpen || colorOpen || widthOpen || selColorOpen || plusOpen || sigPadOpen || sigManageOpen || sigPopOpen ||
        textOpen || shapeOpen || changedOpen || accessOpen || restoreOpen
    BackHandler(enabled = popupOpen || ink.active) {
        when {
            changedOpen -> { changedOpen = false; afterSave = null; toast(context.getString(R.string.markup_not_saved)) }
            accessOpen -> { accessOpen = false; afterSave = null; toast(context.getString(R.string.markup_not_saved)) }
            restoreOpen -> restoreOpen = false
            renameOpen -> renameOpen = false
            titleMenuOpen -> titleMenuOpen = false
            protectOpen -> protectOpen = false
            copyAsk != null -> copyAsk = null
            selector.sel != null -> selector.clear()
            sigPadOpen -> sigPadOpen = false
            sigManageOpen -> sigManageOpen = false
            sigPopOpen -> sigPopOpen = false
            textOpen -> textOpen = false
            shapeOpen -> shapeOpen = false
            menuOpen -> menuOpen = false
            colorOpen -> colorOpen = false
            widthOpen -> widthOpen = false
            selColorOpen -> selColorOpen = false
            plusOpen -> plusOpen = false
            infoOpen -> infoOpen = false
            gotoOpen -> gotoOpen = false
            searchOpen -> { searchOpen = false; search.clear() }
            ink.active -> { android.util.Log.i("LumiliPDF", "back: ends markup"); exitInk() }
        }
    }
    // Back out of the reader: unsaved markup is written first.
    // Registered after the one above, so it would come first: it waits while anything is open
    // (管理页面 has a handler of its own).
    BackHandler(enabled = (ink.dirty || doc.pagesDirty || doc.pendingBack) && !ink.active && !popupOpen && !pagesOpen) { leave() }

    GlassTextMenu(style) {
    Box(Modifier.fillMaxSize()) {
        PdfViewer(
            doc = doc,
            state = state,
            dark = dark,
            onPainted = onPainted,
            matches = { search.matches },
            currentMatch = { search.current },
            onTap = {
                if (selector.sel != null) selector.clear()
                else if (!searchOpen && !ink.active) chrome = !chrome
            },
            onLongPress = { pos ->
                if (!ink.active && state.isReady) scope.launch {
                    val z = state.zoom
                    val p = state.pageAtDocY((pos.y + state.shownOffY) / z)
                    val left = state.margin * z - state.shownOffX
                    val top = state.tops[p] * z - state.shownOffY
                    val x = (pos.x - left) / (state.pageW * z / state.ptsW(p))
                    val y = (pos.y - top) / (state.heights[p] * z / state.ptsH(p))
                    if (x in 0f..state.ptsW(p) && y in 0f..state.ptsH(p) && selector.selectWord(p, x, y)) {
                        view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    }
                }
            },
            ink = ink,
            onInkNavigate = { paletteCollapsed = true; colorOpen = false; widthOpen = false; selColorOpen = false; plusOpen = false },
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { size = it }
                .layerBackdrop(backdrop),
        )

        TextSelectionLayer(
            selector, state, backdrop, style,
            topLimit = topInset + with(density) { (8.dp + BarHeight + BarGap).toPx() },
            bottomLimit = size.height - bottomInset - with(density) { (BarGap * 2 + BarHeight).toPx() },
            onCopy = { t ->
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(basics.name, t))
                Toast.makeText(context, context.getString(R.string.copied), Toast.LENGTH_SHORT).show()
                selector.clear()
            },
            onSearch = { t ->
                selector.clear()
                searchOpen = true
                search.query = t.replace('\n', ' ').take(80)
            },
        )

        // frosted status bar: the pages scroll under it (fades with the system bars)
        StatusBarGlass(
            backdrop, if (dark) ReaderGapDark else ReaderGapLight, chrome || searchOpen,
            Modifier.align(Alignment.TopCenter),
        )

        Scrubber(state, backdrop, style, pageDark = dark, onTap = { if (!searchOpen && !ink.active) chrome = !chrome }, onGrabbed = { scrubbing = it })

        // ---- top bar ----
        // one row of it: the markup layout or the usual one; [bare]: no glass of its own (see barPhase)
        @Composable
        fun TopRow(inkRow: Boolean, bare: Boolean, alpha: () -> Float, blocked: Boolean) {
            androidx.compose.runtime.CompositionLocalProvider(LocalBareGlass provides bare) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(bars.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(start = 12.dp, end = 12.dp, top = 8.dp)
                    .then(
                        // the row on its way out takes no taps
                        if (blocked) Modifier.pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).changes.forEach { it.consume() }
                            }
                        } else Modifier,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // the content fades, the glass morphs
                val fade = Modifier.graphicsLayer { this.alpha = alpha() }
                // stays as it is through the morph: drawn once, with its own glass, by the row coming in
                if (blocked) Spacer(Modifier.size(BarHeight))
                else androidx.compose.runtime.CompositionLocalProvider(LocalBareGlass provides false) {
                    GlassIconButton(backdrop, style, Glyphs.Back, ::leave)
                }
                Spacer(Modifier.width(10.dp))
                if (inkRow) {
                    Spacer(Modifier.weight(1f))
                    GlassToolbar(backdrop, style, Modifier.onGloballyPositioned { inkRects[0] = it.boundsInRoot() }.then(fade)) {
                        ToolbarItem(style, Glyphs.Undo, ink::undo, enabled = ink.canUndo)
                        ToolbarItem(style, Glyphs.Redo, ink::redo, enabled = ink.canRedo)
                    }
                    Spacer(Modifier.width(10.dp))
                    // ✓, a theme-coloured button (its icon white or black, whichever stands out), in
                    // the ⋯'s place: finishes markup. No menu meanwhile (a copy, 管理页面, another file
                    // would each have to settle the markup first). Its glass is the ⋯'s, morphed and
                    // tinted on the way (see the morphing glass below)
                    GlassTintButton(
                        backdrop, style, Glyphs.Check, { exitInk() },
                        Modifier.onGloballyPositioned { inkRects[1] = it.boundsInRoot() }.then(fade),
                    )
                } else {
                // Title takes all the room between the two buttons, but only as wide as it needs.
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    GlassBox(
                        backdrop, style,
                        Modifier
                            .height(BarHeight)
                            .onSizeChanged { titleSize = it }
                            .onGloballyPositioned { normalRects[0] = it.boundsInRoot() }
                            .then(fade),
                        onClick = { titleMenuOpen = true },
                    ) {
                        Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                            Txt(
                                basics.name.removeSuffix(".pdf").removeSuffix(".PDF"),
                                style.content,
                                Modifier.weight(1f, fill = false),
                                size = 17.sp, weight = FontWeight.SemiBold, maxLines = 1,
                            )
                            Box(Modifier.padding(horizontal = 10.dp).size(width = 1.dp, height = 18.dp).background(style.separator))
                            Txt("${state.currentPage + 1} / ${doc.pageCount}", style.secondary, size = 15.sp, weight = FontWeight.Medium, maxLines = 1)
                        }
                    }
                }
                Spacer(Modifier.width(10.dp))
                GlassIconButton(
                    backdrop, style, Glyphs.More, { menuOpen = true },
                    // Hands over to the menu that grows out of it.
                    // alpha per draw call: an offscreen layer would cut its shadow off at a square
                    Modifier
                        .onGloballyPositioned { normalRects[1] = it.boundsInRoot() }
                        .graphicsLayer {
                            this.alpha = alpha() * (1f - (menuAnim.value * 5f).coerceIn(0f, 1f))
                            compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                        },
                )
                }
            }
            }
        }
        AnimatedVisibility(
            visible = chrome || searchOpen,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = fadeIn(tween(180)) + slideInVertically { -it / 2 },
            exit = fadeOut(tween(160)) + slideOutVertically { -it / 2 },
        ) {
            Box(Modifier.fillMaxWidth().onGloballyPositioned { barOrigin = it.positionInRoot() }) {
                // the morphing glass, under the rows: their content goes over it
                if (barPhase != 0) for (i in 0 until 2) {
                    Box(
                        Modifier
                            .layout { measurable, _ ->
                                val rc = barNow(i).translate(-barOrigin)
                                val w = rc.width.roundToInt().coerceAtLeast(1)
                                val h = rc.height.roundToInt().coerceAtLeast(1)
                                val pl = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(w, h))
                                layout(w, h) { pl.place(rc.left.roundToInt(), rc.top.roundToInt()) }
                            }
                            .graphicsLayer {
                                alpha = barGlass.value
                                compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                            }
                            .glass(
                                backdrop, style, CapsuleShape,
                                // the ⋯ becoming ✓ (or back) takes on the theme colour as it goes
                                surfaceNow = if (i == 1) ({
                                    val k = if (barInk) barNew.value else 1f - barNew.value
                                    androidx.compose.ui.graphics.lerp(style.tint, accentColor(style.dark).copy(alpha = TintAlpha), k)
                                }) else null,
                            ),
                    )
                }
                if (barPhase == 1) {
                    TopRow(!barInk, bare = true, alpha = { barOld.value }, blocked = true)
                    TopRow(barInk, bare = true, alpha = { barNew.value }, blocked = false)
                } else {
                    TopRow(barInk, bare = false, alpha = { 1f }, blocked = false)
                }
            }
        }

        // ---- a save that failed: 未保存 · 点击重试 under the title's glass (and 另存 beside it) ----
        SaveFailedPills(
            backdrop, style, saveFails, saveFlash,
            anchor = { (if (barInk) inkRects else normalRects)[0] },
            topFallback = topInset + with(density) { (8.dp + BarHeight).toPx() },
            onRetry = { retry() },
            onSaveAs = { saveAs.launch(baseName + context.getString(R.string.markup_file_suffix) + ".pdf") },
        )

        // ---- bottom toolbars ----
        AnimatedVisibility(
            visible = chrome && !searchOpen && !ink.active,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(180)) + slideInVertically { it / 2 },
            exit = fadeOut(tween(160)) + slideOutVertically { it / 2 },
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(bars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 12.dp, vertical = BarGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // all on the right, markup first (file info is in the title's menu, dark mode in the … menu)
                Spacer(Modifier.weight(1f))
                GlassToolbar(backdrop, style, Modifier.onGloballyPositioned { bottomBar = it.boundsInRoot() }) {
                    ToolbarItem(style, Glyphs.Markup, ::enterInk)
                    ToolbarItem(style, Glyphs.Share, ::share)
                    ToolbarItem(style, Glyphs.Search, { searchOpen = true; chrome = true })
                }
            }
        }

        // ---- an encrypted file: read only, over the bottom toolbar (解密 over 标注) ----
        LockedPills(
            // (with the toolbar: gone with it when a tap on the page puts it away)
            backdrop, style, lockedShown && chrome && !searchOpen && !ink.active,
            toolbar = { bottomBar },
            onDismiss = { lockedShown = false },
            onDecrypt = { lockedShown = false; decryptNow() },
        )

        // ---- markup palette ----
        AnimatedVisibility(
            visible = ink.active,
            modifier = Modifier.fillMaxSize(),
            enter = fadeIn(tween(180)) + slideInVertically { it / 10 },
            exit = fadeOut(tween(160)) + slideOutVertically { it / 10 },
        ) {
            InkPalette(
                backdrop, style, ink,
                collapsed = paletteCollapsed,
                onCollapsedChange = { paletteCollapsed = it; colorOpen = false; widthOpen = false; plusOpen = false },
                onWidth = { plusOpen = false; colorOpen = false; widthOpen = !widthOpen },
                onColor = { plusOpen = false; widthOpen = false; colorOpen = !colorOpen },
                onPlus = { colorOpen = false; widthOpen = false; plusOpen = !plusOpen },
                onSideInset = { paletteSide = it },
                modifier = Modifier
                    .windowInsetsPadding(bars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 12.dp, vertical = BarGap),
            )
        }

        // ---- search bar ----
        AnimatedVisibility(
            visible = searchOpen,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(180)) + slideInVertically { it / 2 },
            exit = fadeOut(tween(160)) + slideOutVertically { it / 2 },
        ) {
            SearchBar(
                backdrop, style, search,
                pending = if (ocrJob?.isActive == true) 0 else ocrPending,
                onRecognize = { runOcr() },
                onPrev = { search.step(-1)?.let(::jumpTo) },
                onNext = { search.step(1)?.let(::jumpTo) },
                onClose = { searchOpen = false; search.clear() },
                modifier = Modifier
                    .windowInsetsPadding(WindowInsets.ime.union(bars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)))
                    .padding(horizontal = 12.dp, vertical = BarGap),
            )
        }

        // ---- "…" menu ----
        if (menuVisible) {
            Box(
                Modifier
                    .fillMaxSize()
                    .then(if (menuOpen) Modifier.pointerInput(Unit) { detectTapGestures { menuOpen = false } } else Modifier),
            ) {
                Column(
                    Modifier
                        .align(Alignment.TopEnd)
                        .windowInsetsPadding(bars.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .padding(top = 8.dp + BarHeight + MenuGap, end = 12.dp)
                        // only as wide as its longest row, like the browser's menus
                        .width(androidx.compose.foundation.layout.IntrinsicSize.Max)
                        .widthIn(min = 190.dp, max = 280.dp)
                        .onSizeChanged { menuSize = it }
                        // iOS 26 style: the "…" button itself swells into the menu (and shrinks back).
                        .glassPanel(
                            backdrop, style,
                            shape = {
                                val v = menuAnim.value.coerceIn(0f, 1f)
                                val full = with(density) { (minOf(menuSize.width, menuSize.height) / 2f).toDp() }
                                RoundedRectangle(lerp(full, 26.dp, v))
                            },
                        ) {
                            val v = menuAnim.value
                            val button = BarHeight.toPx()
                            val w = this.size.width.coerceAtLeast(1f)
                            val h = this.size.height.coerceAtLeast(1f)
                            transformOrigin = TransformOrigin(1f, 0f)
                            scaleX = lerp(button / w, 1f, v)
                            scaleY = lerp(button / h, 1f, v)
                            translationY = -(BarHeight + MenuGap).toPx() * (1f - v)
                            alpha = (v * 4f).coerceIn(0f, 1f)
                        }
                        .swallowTaps()
                        .graphicsLayer { alpha = ((menuAnim.value - 0.45f) / 0.4f).coerceIn(0f, 1f) }
                        .padding(vertical = 6.dp),
                ) {
                    MenuRow(
                        style, null,
                        stringResource(if (dark) R.string.background_dark else R.string.background_light),
                        iconContent = { ContrastGlyph(dark, it) },
                    ) { toggleDark() }
                    MenuDivider(style)
                    MenuRow(style, Glyphs.Pages, stringResource(R.string.manage_pages)) { openPages() }
                    MenuDivider(style)
                    MenuRow(style, Glyphs.GoTo, stringResource(R.string.go_to_page_menu)) { menuOpen = false; gotoOpen = true }
                    MenuRow(style, Glyphs.Search, stringResource(R.string.search)) { menuOpen = false; searchOpen = true }
                    if (ocrJob?.isActive == true) {
                        MenuRow(style, Glyphs.TextScan, stringResource(R.string.stop_recognizing)) { menuOpen = false; ocrJob?.cancel() }
                    } else {
                        MenuRow(style, Glyphs.TextScan, stringResource(R.string.recognize_text)) { menuOpen = false; runOcr() }
                    }
                    MenuDivider(style)
                    MenuRow(style, Glyphs.SaveCopy, stringResource(R.string.reader_save_copy)) { menuOpen = false; markupIn { copyDark = false; saveCopy(CopyKind.Plain) } }
                    // the file itself, over what it is (backed up first): never a copy
                    if (doc.encrypted) {
                        MenuRow(style, Glyphs.Unlock, stringResource(R.string.decrypt_menu)) { menuOpen = false; markupIn { decryptNow() } }
                    } else {
                        MenuRow(style, Glyphs.Lock, stringResource(R.string.save_protected_menu)) { menuOpen = false; markupIn { protectOpen = true } }
                        MenuRow(style, Glyphs.Trash, stringResource(R.string.clean_menu)) { menuOpen = false; markupIn { cleanNow() } }
                    }
                    MenuRow(style, Glyphs.Folder, stringResource(R.string.open_other_menu)) {
                        menuOpen = false
                        // the other file takes this one's place at once: what is not saved yet goes in first
                        commit(after = onOpenOther)
                    }
                }
            }
        }

        // ---- title menu: the title capsule itself swells into it (same morph as the "…" menu) ----
        if (titleMenuVisible) {
            Box(
                Modifier
                    .fillMaxSize()
                    .then(if (titleMenuOpen) Modifier.pointerInput(Unit) { detectTapGestures { titleMenuOpen = false } } else Modifier),
            ) {
                Column(
                    Modifier
                        .align(Alignment.TopStart)
                        .windowInsetsPadding(bars.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .padding(start = 12.dp + BarHeight + 10.dp, top = 8.dp + BarHeight + MenuGap)
                        .width(230.dp)
                        .onSizeChanged { titleMenuSize = it }
                        .glassPanel(
                            backdrop, style,
                            shape = {
                                val v = titleAnim.value.coerceIn(0f, 1f)
                                val full = with(density) { (minOf(titleMenuSize.width, titleMenuSize.height) / 2f).toDp() }
                                RoundedRectangle(lerp(full, 26.dp, v))
                            },
                        ) {
                            val v = titleAnim.value
                            val w = this.size.width.coerceAtLeast(1f)
                            val h = this.size.height.coerceAtLeast(1f)
                            transformOrigin = TransformOrigin(0f, 0f)
                            scaleX = lerp(titleSize.width.toFloat() / w, 1f, v)
                            scaleY = lerp(titleSize.height.toFloat() / h, 1f, v)
                            translationY = -(BarHeight + MenuGap).toPx() * (1f - v)
                            alpha = (v * 4f).coerceIn(0f, 1f)
                        }
                        .swallowTaps()
                        .graphicsLayer { alpha = ((titleAnim.value - 0.45f) / 0.4f).coerceIn(0f, 1f) }
                        .padding(vertical = 6.dp),
                ) {
                    MenuRow(style, Glyphs.Info, stringResource(R.string.file_info)) { titleMenuOpen = false; infoOpen = true }
                    MenuRow(style, Glyphs.Pencil, stringResource(R.string.rename_menu), enabled = renameCaps.rename) { titleMenuOpen = false; renameOpen = true }
                    if (backupAt != null) {
                        MenuRow(style, Glyphs.Undo, stringResource(R.string.restore_original)) { titleMenuOpen = false; restoreOpen = true }
                    }
                    MenuDivider(style)
                    if (doc.pageCount > 1) {
                        MenuRow(style, Glyphs.Image, stringResource(R.string.export_page)) { titleMenuOpen = false; exportImages(false) }
                        MenuRow(style, Glyphs.Image, pluralStringResource(R.plurals.export_all, doc.pageCount, doc.pageCount)) { titleMenuOpen = false; exportImages(true) }
                    } else {
                        MenuRow(style, Glyphs.Image, stringResource(R.string.export_image)) { titleMenuOpen = false; exportImages(false) }
                    }
                }
            }
        }
        LaunchedEffect(titleMenuOpen) {
            if (titleMenuOpen) {
                renameCaps = withContext(Dispatchers.IO) { RecentOps.caps(context, uri) }
                backupAt = withContext(Dispatchers.IO) { WorkCopy.backupTime(context, uri) }
            }
        }
        Overlay(restoreOpen, { restoreOpen = false }) { p ->
            val t = backupAt ?: 0L
            RestoreDialog(
                backdrop, style, p,
                Modifier.align(Alignment.Center),
                time = android.text.format.DateUtils.formatDateTime(
                    context, t,
                    android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME,
                ),
                onRestore = { restoreOpen = false; restoreNow() },
                onCancel = { restoreOpen = false },
            )
        }
        Overlay(renameOpen, { renameOpen = false }) { p ->
            RenameDialog(
                backdrop, style, basics.name, p,
                Modifier.align(Alignment.Center).windowInsetsPadding(WindowInsets.ime),
                onConfirm = { renameOpen = false; renameDoc(it) },
                onCancel = { renameOpen = false },
            )
        }

        // ---- export progress ----
        AnimatedVisibility(
            visible = exportJob?.isActive == true && exportTotal > 1,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(bars.only(WindowInsetsSides.Top))
                .padding(top = 8.dp + BarHeight + BarGap),
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(200)),
        ) {
            GlassBox(backdrop, style, Modifier.height(40.dp)) {
                Row(Modifier.padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Txt(stringResource(R.string.export_progress, minOf(exportDone + 1, exportTotal), exportTotal), style.content, size = 14.sp, weight = FontWeight.Medium)
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier.size(32.dp).pressable(style.press) { exportJob?.cancel() },
                        contentAlignment = Alignment.Center,
                    ) { Glyph(Glyphs.Close, style.secondary, size = 16.dp) }
                }
            }
        }

        // ---- text recognition progress ----
        AnimatedVisibility(
            visible = ocrJob?.isActive == true && ocrTotal > 0,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(bars.only(WindowInsetsSides.Top))
                .padding(top = 8.dp + BarHeight + BarGap),
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(200)),
        ) {
            GlassBox(backdrop, style, Modifier.height(40.dp)) {
                Row(Modifier.padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Txt(
                        if (ocrWaiting) stringResource(R.string.ocr_downloading) else stringResource(R.string.ocr_progress, minOf(ocrDone + 1, ocrTotal), ocrTotal),
                        style.content, size = 14.sp, weight = FontWeight.Medium,
                    )
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier.size(32.dp).pressable(style.press) { ocrJob?.cancel() },
                        contentAlignment = Alignment.Center,
                    ) { Glyph(Glyphs.Close, style.secondary, size = 16.dp) }
                }
            }
        }

        // ---- lasso selection actions: float just above (or below) the selected strokes ----
        var selBarSize by remember { mutableStateOf(IntSize.Zero) }
        // where the bar was last placed: kept while it fades out after the selection is gone
        val selBarAt = remember { arrayOf(IntOffset.Zero) }
        AnimatedVisibility(
            // not while cropping: a tap anywhere but the photo ends it, a button there would only look like the way out
            visible = ink.active && ink.selection.isNotEmpty() && !ink.moving && !ink.cropping,
            modifier = Modifier.fillMaxSize(),
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(120)),
        ) {
            Box(Modifier.fillMaxSize()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .onSizeChanged { selBarSize = it }
                    .offset {
                        val r = ink.selectionBounds() ?: return@offset selBarAt[0]
                        val p = ink.selection[0].page
                        val z = state.zoom
                        val sx = state.pageW * z / state.ptsW(p)
                        val sy = state.heights[p] * z / state.ptsH(p)
                        val left = state.margin * z - state.shownOffX
                        val top = state.tops[p] * z - state.shownOffY
                        val gap = 14.dp.toPx()
                        val bw = selBarSize.width.toFloat()
                        val bh = selBarSize.height.toFloat()
                        val minY = topInset + (8.dp + BarHeight + BarGap).toPx()
                        val maxY = size.height - bottomInset - (BarGap * 2 + 76.dp).toPx() - bh
                        val rTop = top + r.top * sy
                        val rBottom = top + r.bottom * sy
                        var y = rTop - gap - bh
                        if (y < minY) y = rBottom + gap
                        y = y.coerceIn(minY, maxOf(minY, maxY))
                        val cx = left + (r.left + r.right) / 2 * sx
                        val m = 12.dp.toPx()
                        val x = (cx - bw / 2).coerceIn(m, maxOf(m, size.width - m - bw))
                        IntOffset(x.roundToInt(), y.roundToInt()).also { selBarAt[0] = it }
                    }
                    // after the offset: where the bar really is on screen
                    .onGloballyPositioned { selBarRect = it.boundsInRoot() },
            ) {
            // a signature's line weight, from the pencil in the bar
            if ((sigWeightOpen || sigAnim.value > 0.001f) && ink.sigSelected) {
                var stripLeft by remember { mutableFloatStateOf(0f) }
                var stripTop by remember { mutableFloatStateOf(0f) }
                var stripW by remember { mutableFloatStateOf(1f) }
                var stripH by remember { mutableFloatStateOf(1f) }
                val stripUnder = rememberLayerBackdrop()
                Box(
                    Modifier
                        .height(48.dp)
                        .onGloballyPositioned {
                            val b = it.boundsInRoot()
                            stripLeft = b.left; stripTop = b.top
                            stripW = it.size.width.toFloat().coerceAtLeast(1f); stripH = it.size.height.toFloat().coerceAtLeast(1f)
                        }
                        // grows out of the pencil itself (below the strip), as the "…" menu out of its button
                        .morphPanel(
                            backdrop, style, { sigAnim.value },
                            TransformOrigin.Center,
                            radius = 24.dp, export = stripUnder,
                            from = { Offset(sigPenX - (stripLeft + stripW / 2), sigPenY - (stripTop + stripH / 2)) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    SigWeightSlider(style, ink.sigWeight, onChange = ink::previewSigWeight, onEnd = ink::endSigWeight, under = stripUnder)
                }
            }
            ink.roundSelected?.round?.let { q ->
                GlassBox(backdrop, style, Modifier.height(48.dp)) {
                    RadiusSlider(
                        style, q[4], minOf(q[2] - q[0], q[3] - q[1]) / 2,
                        onChange = ink::previewRadius, onEnd = ink::endRadius,
                    )
                }
            }
            GlassToolbar(backdrop, style) {
                // colour of the selection: tap to recolour it (photos have none)
                if (ink.selectionColored) {
                    val selColor = ink.selection.firstOrNull { it.image == null }?.color ?: 0xFF000000.toInt()
                    Box(
                        Modifier.size(width = 52.dp, height = 50.dp).pressable(style.press, insetX = 4.dp, insetY = 4.dp) {
                            plusOpen = false; colorOpen = false; widthOpen = false
                            selColorOpen = !selColorOpen
                        },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(26.dp).background(Color(selColor), CapsuleShape).border(0.7.dp, style.separator, CapsuleShape))
                    }
                    Box(Modifier.size(width = 1.dp, height = 26.dp).background(style.separator))
                }
                // right of the line a little closer together
                val itemW = 46.dp
                run {
                    // filled or outline, for closed shapes: the square shows which it is now
                    if (ink.canFill) {
                        val filled = ink.selectionFilled
                        ToolbarItem(style, ink::toggleFill, width = itemW) { alpha ->
                            val c = style.content.copy(alpha = alpha)
                            val sq = androidx.compose.foundation.shape.RoundedCornerShape(5.dp)
                            Box(
                                Modifier.size(20.dp).then(
                                    if (filled) Modifier.background(c, sq) else Modifier.border(2.dp, c, sq),
                                ),
                            )
                        }
                    }
                    ToolbarItem(
                        style, if (ink.lockAspect) Glyphs.Lock else Glyphs.Unlock,
                        { ink.toggleLockAspect() }, active = ink.lockAspect, width = itemW,
                    )
                    if (ink.canCrop) ToolbarItem(style, Glyphs.Crop, ink::toggleCrop, width = itemW)
                    // inserted text: its words, typeface and weight again
                    ink.textSelected?.let { t -> ToolbarItem(style, Glyphs.Pencil, { textTarget = t; textOpen = true }, width = itemW) }
                    // a signature: its line weight
                    if (ink.sigSelected) Box(Modifier.onGloballyPositioned { it.boundsInRoot().center.let { c -> sigPenX = c.x; sigPenY = c.y } }) {
                        ToolbarItem(style, Glyphs.Pencil, { sigWeightOpen = !sigWeightOpen }, active = sigWeightOpen, width = itemW)
                    }
                    if (ink.canCopy) ToolbarItem(style, Glyphs.Copy, ink::copySelection, width = itemW)
                    ToolbarItem(style, Glyphs.Trash, ink::deleteSelection, tint = Color(0xFFFF453A), width = itemW)
                }
            }
            }
            }
        }

        // ---- markup: width (left, from the tool), colour (right, from the ring) and "+" ----
        Overlay(widthOpen, { widthOpen = false }, dim = false) { p ->
            InkWidthPanel(
                backdrop, style, ink, p,
                Modifier
                    .align(Alignment.BottomStart)
                    .windowInsetsPadding(bars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(start = 16.dp + paletteSide, bottom = BarGap * 2 + 76.dp),
            )
        }
        Overlay(colorOpen, { colorOpen = false }, dim = false) { p ->
            InkColorPanel(
                backdrop, style, stringResource(ink.tool.label), ink.color(), ink.colorMode, { ink.colorMode = it }, p,
                Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(WindowInsets.ime.union(bars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)))
                    .padding(end = 16.dp + paletteSide, bottom = BarGap * 2 + 76.dp),
            ) { ink.colors[ink.tool] = it }
        }
        // selection colour: opens next to the selection bar (below it when there is room)
        var selPanelSize by remember { mutableStateOf(IntSize.Zero) }
        val selPanelBelow = with(density) {
            selBarRect.top - 8.dp.toPx() - selPanelSize.height < topInset + 8.dp.toPx()
        }
        Overlay(selColorOpen, { selColorOpen = false }, dim = false) { p ->
            InkColorPanel(
                backdrop, style, stringResource(R.string.color), ink.selection.firstOrNull { it.image == null }?.color ?: ink.color(), ink.colorMode, { ink.colorMode = it }, p,
                Modifier
                    .onSizeChanged { selPanelSize = it }
                    .offset {
                        val w = selPanelSize.width.toFloat()
                        val h = selPanelSize.height.toFloat()
                        val m = 12.dp.toPx()
                        val x = selBarRect.left.coerceIn(m, maxOf(m, size.width - m - w))
                        val y = if (selPanelBelow) selBarRect.bottom + 8.dp.toPx() else selBarRect.top - 8.dp.toPx() - h
                        IntOffset(x.roundToInt(), y.roundToInt())
                    },
                origin = TransformOrigin(0.1f, if (selPanelBelow) 0f else 1f),
            ) { ink.recolorSelection(it) }
        }
        Overlay(plusOpen, { plusOpen = false }, dim = false) { p ->
            Column(
                Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(bars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(end = 16.dp + paletteSide, bottom = BarGap * 2 + 72.dp)
                    .width(220.dp)
                    .morphPanel(backdrop, style, p, TransformOrigin(1f, 1f))
                    .swallowTaps()
                    .padding(vertical = 6.dp),
            ) {
                MenuRow(style, Glyphs.TextBox, stringResource(R.string.add_text)) { plusOpen = false; textTarget = null; textOpen = true }
                MenuRow(style, Glyphs.Signature, stringResource(R.string.add_signature)) {
                    plusOpen = false
                    if (signatures.isEmpty()) { sigPadInserts = true; sigPadOpen = true } else sigPopOpen = true
                }
                MenuRow(style, Glyphs.Shapes, stringResource(R.string.add_shape)) { plusOpen = false; shapeOpen = true }
                MenuRow(style, Glyphs.Photo, stringResource(R.string.add_photo)) {
                    plusOpen = false
                    photoPicker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
            }
        }

        // ---- markup: insert shape / text / signature ----
        Overlay(shapeOpen, { shapeOpen = false }, dim = false) { p ->
            ShapePicker(
                backdrop, style, p,
                Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(bars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(end = 16.dp + paletteSide, bottom = BarGap * 2 + 76.dp),
            ) { shapeOpen = false; insertShape(it) }
        }
        Overlay(protectOpen, { protectOpen = false }) { p ->
            PasswordDialog(
                backdrop, style, p,
                Modifier
                    .align(Alignment.Center)
                    .windowInsetsPadding(WindowInsets.ime),
                onConfirm = { pw ->
                    protectOpen = false
                    encryptNow(pw)
                },
                onCancel = { protectOpen = false },
            )
        }
        Overlay(changedOpen, { changedOpen = false; afterSave = null; toast(context.getString(R.string.markup_not_saved)) }) { p ->
            FileChangedDialog(
                backdrop, style, p,
                Modifier.align(Alignment.Center),
                onOverwrite = {
                    changedOpen = false
                    overwriteOk = true
                    retry()
                },
                onSaveAs = {
                    changedOpen = false
                    saveAs.launch(baseName + context.getString(R.string.markup_file_suffix) + ".pdf")
                },
            )
        }
        Overlay(accessOpen, { accessOpen = false; afterSave = null; toast(context.getString(R.string.markup_not_saved)) }) { p ->
            ReadOnlyDialog(
                backdrop, style, p,
                Modifier.align(Alignment.Center),
                onChoose = {
                    accessOpen = false
                    grantPick.launch(arrayOf("application/pdf"))
                },
                onSaveAs = {
                    accessOpen = false
                    saveAs.launch(baseName + context.getString(R.string.markup_file_suffix) + ".pdf")
                },
            )
        }
        Overlay(copyAsk != null, { copyAsk = null }) { p ->
            val kind = copyAsked
            SaveCopyDialog(
                backdrop, style,
                stringResource(R.string.reader_save_copy),
                p,
                Modifier.align(Alignment.Center),
                darkOption = dark,
                onConfirm = { keep, flat ->
                    copyAsk = null
                    copyDark = keep
                    copyFlat = flat
                    saveCopy(kind, ask = false)
                },
                onCancel = { copyAsk = null },
            )
        }
        // closed without "Done": a weight being tried on the page goes back
        Overlay(textOpen, { textOpen = false; ink.endText(false) }) { p ->
            key(textTarget) {
                val target = textTarget
                TextDialog(
                    backdrop, style, p, target?.text,
                    Modifier
                        .align(Alignment.Center)
                        .windowInsetsPadding(WindowInsets.ime),
                    onDone = { t, w ->
                        textOpen = false
                        val now = target?.text
                        if (target == null) insertText(t, w)
                        else if (now != null) {
                            ink.previewText(target, now.with(t, w))
                            ink.endText(true)
                        }
                    },
                    onCancel = { textOpen = false; ink.endText(false) },
                    onPreview = { w -> target?.text?.let { ink.previewText(target, it.with(it.text, w)) } },
                )
            }
        }
        Overlay(sigPopOpen, { sigPopOpen = false }, dim = false) { p ->
            SignaturePopover(
                backdrop, style, p, signatures,
                Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(bars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(end = 16.dp + paletteSide, bottom = BarGap * 2 + 76.dp),
                onUse = { sigPopOpen = false; insertSignature(it) },
                onManage = { sigPopOpen = false; sigManageOpen = true },
            )
        }
        Overlay(sigManageOpen, { }) { p ->
            SignatureManager(
                style, p, signatures,
                onNew = { sigPadInserts = false; sigPadOpen = true },
                onDelete = { i -> signatures = signatures.filterIndexed { k, _ -> k != i }; prefs.saveSignatures(signatures) },
                onDone = { sigManageOpen = false },
            )
        }
        Overlay(sigPadOpen, { }) { p ->
            SignaturePad(
                style, p,
                onCancel = { sigPadOpen = false },
                onDone = { sig ->
                    sigPadOpen = false
                    signatures = listOf(sig) + signatures
                    prefs.saveSignatures(signatures)
                    if (sigPadInserts) insertSignature(sig)
                },
            )
        }

        // ---- file info ----
        Overlay(infoOpen, { infoOpen = false }) { p ->
            InfoSheet(
                backdrop, style, doc, state, uri, basics.copy(size = fileSize), p,
                Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(bars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 12.dp, vertical = BarGap),
                onClose = { infoOpen = false },
            )
        }

        // ---- go to page ----
        Overlay(gotoOpen, { gotoOpen = false }) { p ->
            GoToDialog(
                backdrop, style, state.pageCount, state.currentPage, p,
                Modifier
                    .align(Alignment.Center)
                    .windowInsetsPadding(WindowInsets.ime),
                onGo = { gotoOpen = false; scrollToPage(it) },
                onCancel = { gotoOpen = false },
            )
        }

        // ---- 管理页面 ----
        if (pagesOpen) {
            PageBoard(
                doc, pageThumbs, style, dark,
                statusTop = with(density) { topInset.toDp() },
                navBottom = with(density) { bottomInset.toDp() },
                ratioOf = { i -> if (i in 0 until state.pageCount) state.ptsW(i) / state.ptsH(i).coerceAtLeast(1f) else 0.707f },
                onEdited = { pagesEdited(it) },
                onOpen = { i ->
                    pagesOpen = false
                    state.setOffsets(0f, state.offsetForPage(i))
                },
                onClose = { pagesOpen = false },
            )
        }
    }
}
}

/**
 * 未保存 · 点击重试, popping out under the top left glass (its middle under the glass's middle) each
 * time a save fails, with a red tint that fades in and out once; tapping it tries again. After two
 * retries failed too, 另存 comes out beside it. It stays until a save works.
 */
@Composable
private fun SaveFailedPills(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    fails: Int,
    flash: Int,
    anchor: () -> Rect,
    topFallback: Float,
    onRetry: () -> Unit,
    onSaveAs: () -> Unit,
) {
    val density = LocalDensity.current
    val red = remember { Animatable(0f) }
    LaunchedEffect(flash) {
        if (flash == 0 || fails == 0) return@LaunchedEffect
        red.snapTo(0f)
        red.animateTo(1f, tween(220))
        red.animateTo(0f, tween(700, easing = FastOutSlowInEasing))
    }
    var mainSize by remember { mutableStateOf(IntSize.Zero) }
    val enter = androidx.compose.animation.expandHorizontally(spring(dampingRatio = 1f, stiffness = 700f), expandFrom = Alignment.CenterHorizontally, clip = false) +
        androidx.compose.animation.scaleIn(spring(dampingRatio = 1f, stiffness = 900f), initialScale = 0.8f) + fadeIn(tween(120))
    val exit = androidx.compose.animation.shrinkHorizontally(tween(260, delayMillis = 60), shrinkTowards = Alignment.CenterHorizontally, clip = false) +
        androidx.compose.animation.scaleOut(tween(220), targetScale = 0.15f) + fadeOut(tween(200, delayMillis = 40))
    /** Where the main pill's middle goes (root px): under the glass's middle, kept on the screen. */
    fun place(w: Int): IntOffset = with(density) {
        val a = anchor()
        val m = 12.dp.toPx()
        val cx = if (a.width > 0f) a.center.x else m + w / 2f
        val top = (if (a.height > 0f) a.bottom else topFallback) + 8.dp.toPx()
        IntOffset((cx - w / 2f).coerceAtLeast(m).roundToInt(), top.roundToInt())
    }
    @Composable
    fun Pill(text: String, tinted: Boolean, onClick: () -> Unit) {
        GlassBox(backdrop, style, Modifier.height(44.dp), onClick = onClick) {
            Box(
                Modifier.fillMaxHeight().drawBehind {
                    val a = if (tinted) red.value else 0f
                    if (a > 0.005f) drawRoundRect(Color(0xFFFF3B30), alpha = 0.42f * a, cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2f))
                }.padding(horizontal = 18.dp),
                contentAlignment = Alignment.Center,
            ) { Txt(text, style.content, size = 15.sp, weight = FontWeight.Medium, maxLines = 1) }
        }
    }
    Box(Modifier.offset { place(mainSize.width) }.onSizeChanged { mainSize = it }) {
        AnimatedVisibility(visible = fails > 0, enter = enter, exit = exit) {
            Pill(stringResource(R.string.save_failed_retry), tinted = true, onClick = onRetry)
        }
    }
    Box(Modifier.offset { place(mainSize.width).let { IntOffset(it.x + mainSize.width + 8.dp.roundToPx(), it.y) } }) {
        AnimatedVisibility(visible = fails >= 3, enter = enter, exit = exit) {
            Pill(stringResource(R.string.save_as_short), tinted = false, onClick = onSaveAs)
        }
    }
}

/**
 * 加密文件只能阅读 over the bottom toolbar ([toolbar]), in the middle of the screen, and 解密 beside
 * it on the right: both pop out the same way, 解密 nudged a little further right as the words
 * widen (it keeps to their edge). Tapping the words puts them away (so does the reader after a
 * few seconds).
 */
@Composable
private fun LockedPills(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    shown: Boolean,
    toolbar: () -> Rect,
    onDismiss: () -> Unit,
    onDecrypt: () -> Unit,
) {
    val density = LocalDensity.current
    /** The words' pill as wide as it is now (it grows as it comes out: 解密 keeps to its edge). */
    var mainW by remember { mutableIntStateOf(0) }
    var rowW by remember { mutableIntStateOf(0) }
    val gap = with(density) { 8.dp.roundToPx() }
    val enter = androidx.compose.animation.expandHorizontally(spring(dampingRatio = 1f, stiffness = 700f), expandFrom = Alignment.CenterHorizontally, clip = false) +
        androidx.compose.animation.scaleIn(spring(dampingRatio = 1f, stiffness = 900f), initialScale = 0.8f) + fadeIn(tween(120))
    val exit = androidx.compose.animation.shrinkHorizontally(tween(260, delayMillis = 60), shrinkTowards = Alignment.CenterHorizontally, clip = false) +
        androidx.compose.animation.scaleOut(tween(220), targetScale = 0.15f) + fadeOut(tween(200, delayMillis = 40))
    /** Their top (root px): just over the toolbar. */
    fun top(): Int = with(density) { (toolbar().top - 10.dp.toPx() - 44.dp.toPx()).roundToInt() }
    @Composable
    fun Pill(text: String, accent: Boolean, onClick: () -> Unit) {
        GlassBox(backdrop, style, Modifier.height(44.dp), onClick = onClick) {
            Box(Modifier.fillMaxHeight().padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                Txt(text, if (accent) accentColor(style.dark) else style.content, size = 15.sp, weight = if (accent) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
            }
        }
    }
    // (only once the toolbar has been laid out: it is on the screen when they are asked for)
    if (toolbar().width <= 0f) return
    Box(Modifier.fillMaxWidth().onSizeChanged { rowW = it.width }.offset { IntOffset(0, top()) }) {
        Box(Modifier.offset { IntOffset((rowW + mainW) / 2 + gap, 0) }) {
            AnimatedVisibility(visible = shown, enter = enter, exit = exit) {
                Pill(stringResource(R.string.decrypt_menu), accent = true, onClick = onDecrypt)
            }
        }
    }
    Box(Modifier.fillMaxWidth().offset { IntOffset(0, top()) }, contentAlignment = Alignment.TopCenter) {
        AnimatedVisibility(visible = shown, enter = enter, exit = exit, modifier = Modifier.onSizeChanged { mainW = it.width }) {
            Pill(stringResource(R.string.encrypted_read_only), accent = false, onClick = onDismiss)
        }
    }
}

/** Full-screen layer: tap outside the content to dismiss; keeps content composed while it animates out. */
@Composable
internal fun Overlay(open: Boolean, onDismiss: () -> Unit, dim: Boolean = true, content: @Composable BoxScope.(() -> Float) -> Unit) {
    // Same motion as the "…" menu: one springy swell past full size and back; calm on the way in.
    val anim = remember { Animatable(0f) }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    /** A field in this overlay has the focus (not one elsewhere: the search bar, another dialog coming in). */
    val inside = remember { booleanArrayOf(false) }
    LaunchedEffect(open) {
        if (open) {
            // what it said when it last went away (its field gone with it, unheard) does not count
            inside[0] = false
            // one underdamped spring: overshoots ~5% and settles in a single motion (a tween to
            // 1.06 followed by a separate spring back stalled at the peak)
            anim.animateTo(1f, spring(dampingRatio = 0.7f, stiffness = 400f))
        } else {
            // a field in it (the hex code) lets go first: its handles and 剪切/复制 menu live in
            // windows of their own, left behind flying off as the panel shrinks away; the keyboard goes too
            if (inside[0]) focus.clearFocus()
            anim.animateTo(0f, spring(dampingRatio = 1f, stiffness = 650f))
        }
    }
    val p = anim.value
    if (!open && p <= 0.001f) return
    Box(
        Modifier
            .fillMaxSize()
            .then(if (dim) Modifier.background(Color.Black.copy(alpha = 0.18f * p.coerceIn(0f, 1f))) else Modifier)
            .then(if (open) Modifier.pointerInput(Unit) { detectTapGestures { onDismiss() } } else Modifier)
            .onFocusChanged { inside[0] = it.hasFocus }
            .focusGroup(),
    ) { content { anim.value } }
}

internal fun Modifier.swallowTaps() = pointerInput(Unit) { detectTapGestures { } }

@Composable
internal fun MenuRow(
    style: GlassStyle,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    label: String,
    tint: Color? = null,
    enabled: Boolean = true,
    /** Drawn in place of [icon] (an animated one), given the row's colour. */
    iconContent: (@Composable (Color) -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(46.dp)
            .then(if (enabled) Modifier.pillPress(style.dark, insetX = 6.dp, insetY = 1.dp, onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val c = (tint ?: style.content).copy(alpha = if (enabled) 1f else 0.3f)
        if (iconContent != null) iconContent(c) else if (icon != null) Glyph(icon, c, size = 21.dp)
        Spacer(Modifier.width(12.dp))
        Txt(label, c, size = 15.sp)
    }
}

/** Half-width menu button (icon over label), for a pair such as undo / redo at the top of a menu. */
@Composable
private fun MenuHalf(
    style: GlassStyle,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val a = if (enabled) 1f else 0.3f
    Column(
        modifier
            .then(if (enabled) Modifier.pressable(if (style.dark) Color(0x57FFFFFF) else Color(0x38000000), panelShape(16.dp), onClick = onClick) else Modifier)
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Glyph(icon, style.content.copy(alpha = a), size = 22.dp)
        Spacer(Modifier.height(4.dp))
        Txt(label, style.content.copy(alpha = a), size = 13.sp)
    }
}

@Composable
internal fun MenuDivider(style: GlassStyle) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 4.dp)
            .height(0.7.dp)
            .background(style.separator),
    )
}

@Composable
private fun SearchBar(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    search: SearchController,
    /** Pages that may hold text not recognised yet (offered above the bar). */
    pending: Int,
    onRecognize: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(modifier.fillMaxWidth()) {
    AnimatedVisibility(
        visible = pending > 0 && search.query.isNotBlank() && !search.running,
        enter = fadeIn(tween(160)) + expandVertically(),
        exit = fadeOut(tween(120)) + shrinkVertically(),
    ) {
        GlassBox(backdrop, style, Modifier.padding(bottom = 8.dp).height(40.dp), onClick = onRecognize) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(Glyphs.TextScan, style.content, size = 18.dp)
                Spacer(Modifier.width(8.dp))
                Txt(pluralStringResource(R.plurals.ocr_pending, pending, pending), style.content, size = 14.sp, maxLines = 1)
                Spacer(Modifier.width(8.dp))
                Txt(stringResource(R.string.recognize), style.accent, size = 14.sp, weight = FontWeight.SemiBold)
            }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        GlassBox(backdrop, style, Modifier.weight(1f).height(BarHeight)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(Glyphs.Search, style.secondary, size = 19.dp)
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f)) {
                    if (search.query.isEmpty()) Txt(stringResource(R.string.search_placeholder), style.secondary, size = 17.sp, maxLines = 1)
                    BasicTextField(
                        value = search.query,
                        onValueChange = { search.query = it },
                        singleLine = true,
                        textStyle = TextStyle(color = style.content, fontSize = 17.sp),
                        cursorBrush = SolidColor(style.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); onNext() }),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                }
                val n = search.matches.size
                val label = when {
                    search.query.isBlank() -> ""
                    n == 0 && search.running -> stringResource(R.string.searching)
                    n == 0 -> stringResource(R.string.no_results)
                    else -> "${search.current + 1}/$n" + if (search.running) "+" else ""
                }
                if (label.isNotEmpty()) {
                    Spacer(Modifier.width(8.dp))
                    Txt(label, style.secondary, size = 14.sp, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        GlassToolbar(backdrop, style) {
            ToolbarItem(style, Glyphs.Up, onPrev)
            ToolbarItem(style, Glyphs.Down, onNext)
        }
        Spacer(Modifier.width(8.dp))
        GlassIconButton(backdrop, style, Glyphs.Close, onClose)
    }
    }
}

@Composable
private fun InfoSheet(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    doc: PdfDoc,
    state: ViewerState,
    uri: Uri,
    basics: FileBasics,
    p: () -> Float,
    modifier: Modifier,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val meta by produceState(emptyList<Pair<String, String>>(), uri) {
        value = PdfMeta.read(context, uri, basics.size)
    }
    fun copy(label: String, value: String) {
        context.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(context, context.getString(R.string.copied_field, label), Toast.LENGTH_SHORT).show()
    }
    val page = state.currentPage
    val rows = buildList {
        add(stringResource(R.string.info_name) to basics.name)
        add(stringResource(R.string.info_size) to FileInfo.formatSize(basics.size))
        add(stringResource(R.string.info_pages) to pluralStringResource(R.plurals.page_count, doc.pageCount, doc.pageCount))
        add(
            stringResource(R.string.info_page_size) to FileInfo.formatPageSize(state.ptsW(page), state.ptsH(page)).let {
                if (doc.pageCount > 1) stringResource(R.string.info_page_size_on, it, page + 1) else it
            },
        )
        basics.modified?.let { add(context.getString(R.string.info_file_modified) to FileInfo.formatTime(it)) }
        // what the file says of itself: the technical part (version, the title and tools it was
        // made with: often a web page's name) last; where it is comes before the dates
        val times = listOf(R.string.info_created, R.string.info_modified).map { context.getString(it) }
        val tech = listOf(R.string.info_pdf_version, R.string.info_title, R.string.info_creator, R.string.info_producer).map { context.getString(it) }
        addAll(meta.filter { it.first !in times && it.first !in tech })
        add(stringResource(R.string.info_location) to basics.location)
        addAll(meta.filter { it.first in times })
        add(stringResource(R.string.info_encryption) to stringResource(if (doc.encrypted) R.string.info_encrypted else R.string.info_not_encrypted))
        doc.ocr.count { it.value.lines.isNotEmpty() }.takeIf { it > 0 }?.let { add(context.getString(R.string.info_ocr) to context.resources.getQuantityString(R.plurals.info_ocr_pages, it, it)) }
        tech.forEach { label -> meta.firstOrNull { it.first == label }?.let { add(it) } }
    }
    Column(
        modifier
            .fillMaxWidth()
            .heightIn(max = 560.dp)
            .glassCard(backdrop, style, panelShape(30.dp)) {
                val v = p()
                alpha = v.coerceIn(0f, 1f)
                translationY = (1f - v) * 80.dp.toPx()
            }
            .swallowTaps()
            .padding(top = 6.dp, bottom = 14.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(stringResource(R.string.file_info), style.content, Modifier.weight(1f), size = 19.sp, weight = FontWeight.SemiBold)
            Box(Modifier.size(44.dp).pressable(style.press, onClick = onClose), contentAlignment = Alignment.Center) {
                Glyph(Glyphs.Close, style.secondary, size = 18.dp)
            }
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 10.dp)) {
            rows.forEachIndexed { i, (k, v) ->
                if (i > 0) Box(Modifier.padding(horizontal = 12.dp).fillMaxWidth().height(0.7.dp).background(style.separator))
                Row(
                    Modifier
                        .fillMaxWidth()
                        // Long press copies just the value, not the field name.
                        .pressable(style.press, RoundedRectangle(14.dp), insetY = 2.dp, onLongClick = { copy(k, v) }) {}
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Txt(k, style.secondary, Modifier.width(dimensionResource(R.dimen.info_label_width)), size = 15.sp)
                    Txt(v, style.content, Modifier.weight(1f), size = 15.sp)
                }
            }
        }
    }
}

@Composable
private fun GoToDialog(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    pageCount: Int,
    current: Int,
    p: () -> Float,
    modifier: Modifier,
    onGo: (Int) -> Unit,
    onCancel: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun submit() {
        val n = text.trim().toIntOrNull() ?: return
        onGo((n - 1).coerceIn(0, pageCount - 1))
    }
    Column(
        modifier
            .width(300.dp)
            .glassPanel(backdrop, style, panelShape(30.dp)) {
                val v = p()
                alpha = v.coerceIn(0f, 1f)
                scaleX = 0.85f + 0.15f * v
                scaleY = 0.85f + 0.15f * v
            }
            .swallowTaps()
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Txt(stringResource(R.string.go_to_page), style.content, size = 18.sp, weight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Txt(stringResource(R.string.page_of, current + 1, pageCount), style.secondary, size = 14.sp)
        Spacer(Modifier.height(16.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .background(style.separator, CapsuleShape)
                .padding(horizontal = 18.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (text.isEmpty()) Txt("1 – $pageCount", style.secondary, size = 18.sp)
            BasicTextField(
                value = text,
                onValueChange = { v -> text = v.filter { it.isDigit() }.take(6) },
                singleLine = true,
                textStyle = TextStyle(color = style.content, fontSize = 18.sp),
                cursorBrush = SolidColor(style.accent),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { submit() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DialogButton(stringResource(R.string.cancel), style.content, style.separator, Modifier.weight(1f), onCancel)
            DialogButton(stringResource(R.string.go), Color.White, accentColor(style.dark), Modifier.weight(1f)) { submit() }
        }
    }
}

/** The kinds of copy 「保留深色背景」 is asked for. */
enum class CopyKind { Plain }

@Composable
fun DialogButton(label: String, fg: Color, bg: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .height(46.dp)
            .background(bg, CapsuleShape)
            .pressable(Color(0x1F000000), onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Txt(label, fg, size = 16.sp, weight = FontWeight.Medium)
    }
}
