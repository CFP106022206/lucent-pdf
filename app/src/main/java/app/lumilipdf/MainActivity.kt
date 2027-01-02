@file:OptIn(ExperimentalLayoutApi::class)

package app.lumilipdf

import android.app.Activity
import android.content.Intent
import android.view.WindowInsetsController
import android.graphics.Color as AColor
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.derivedStateOf
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.flow.first
import androidx.compose.animation.core.Animatable
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

class MainActivity : ComponentActivity() {

    // the app icon picked in Settings changes as the app is left (changing it closes the app)
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        AppIcon.applyPending(this)
    }

    override fun onDestroy() {
        if (isFinishing) AppIcon.applyPending(this)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // TEMP（测试版，查完删）："A resource failed to call close" 是谁没关：StrictMode 把打开它时的调用栈写进 logcat
        android.os.StrictMode.setVmPolicy(
            android.os.StrictMode.VmPolicy.Builder().detectLeakedClosableObjects().penaltyLog().build(),
        )
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AColor.TRANSPARENT),
        )
        window.isNavigationBarContrastEnforced = false
        super.onCreate(savedInstanceState)

        // 检查更新: a test server's address from adb (see Updater.setTestSource), then once a day by itself
        intent?.getStringExtra("update_source")?.let { Updater.setTestSource(this, it) }
        Updater.autoCheck(applicationContext)

        val launchUri = intentUri(intent)
        // Our own sample PDF from the home screen's "set as default": nothing to open, just report.
        if (DefaultPdf.isProbe(this, launchUri)) {
            val ours = DefaultPdf.status(this) is PdfDefault.Ours
            Toast.makeText(this, getString(if (ours) R.string.default_set else R.string.default_need_always), Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        // the settings (theme colour, glass, …) read before anything is shown, as the browser does
        val startPrefs = Prefs(this)
        setContent {
            val prefs = remember { startPrefs }
            // text chosen in our own fields (file names, search, the hex codes): the theme colour,
            // its handles too, instead of Compose's own blue (the magnifier stays the system's)
            val accent = accentColor(androidx.compose.foundation.isSystemInDarkTheme())
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.foundation.text.selection.LocalTextSelectionColors provides
                    androidx.compose.foundation.text.selection.TextSelectionColors(handleColor = accent, backgroundColor = accent.copy(alpha = 0.35f)),
            ) {
            androidx.compose.runtime.LaunchedEffect(Unit) { Wallpapers.load(applicationContext) }
            var current by remember { mutableStateOf(launchUri) }
            var showUnder by remember { mutableStateOf(false) }
            // The document grows out of its thumbnail on the home screen and shrinks back into it,
            // as the browser's tabs do with their cards (Lift.open / Lift.land): fly 0 = full screen,
            // 1 = on the tile ([tile], in the home screen's own coordinates; with none, a little
            // smaller in the middle, faded out). Meanwhile the home screen (its background and the
            // other files) comes in from the left, as it did under the old sideways slide.
            val fly = remember { Animatable(0f, visibilityThreshold = 0.0005f) }
            /** The thumbnail drawn over the page on the way, so the tile and the page meet. */
            val cover = remember { Animatable(0f) }
            var tile by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
            var coverPic by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
            /** The file whose pages on the screen are drawn (ReaderScreen's onPainted). */
            var painted by remember { mutableStateOf<Uri?>(null) }
            val scope = rememberCoroutineScope()
            var closing by remember { mutableStateOf(false) }
            fun openDoc(u: Uri) {
                scope.launch {
                    tile = Tiles.rect(u.toString())
                    coverPic = if (tile != null) Thumbs.peek(u, prefs.dark(u))?.asImageBitmap() else null
                    if (tile != null) Tiles.hidden = u.toString()
                    fly.snapTo(1f)
                    cover.snapTo(if (coverPic != null) 1f else 0f)
                    painted = null
                    current = u
                    // the picture (the first page) stands in only until the page is drawn: then the
                    // page itself, cut to at once (tile-sized, or moving fast: the change does not
                    // show; a fade would be the two at once for a while), is what grows
                    val swap = launch {
                        kotlinx.coroutines.withTimeoutOrNull(900) {
                            androidx.compose.runtime.snapshotFlow { painted }.first { it == u }
                        }
                        if (!closing) cover.snapTo(0f) // (the way back has the picture now)
                    }
                    // a moment for it to be drawn before it moves, on the tile still
                    kotlinx.coroutines.withTimeoutOrNull(120) { swap.join() }
                    fly.animateTo(0f, spring(dampingRatio = 0.86f, stiffness = 360f))
                    swap.join()
                    // (closed again meanwhile: the way back has these now)
                    if (closing || current != u) return@launch
                    tile = null
                    coverPic = null
                    Tiles.hidden = null
                }
            }
            // Back (the gesture or the back button): one fixed move, not following the finger.
            fun closeDoc() {
                if (closing) return
                val u = current ?: return
                val k = u.toString()
                closing = true
                scope.launch {
                    // the home screen comes up under the page: give it a moment to place the tile
                    // (the file is first in the list now)
                    tile = null
                    Tiles.forget(k)
                    Tiles.hidden = k
                    showUnder = true
                    var waited = 0
                    while (Tiles.rect(k) == null && waited++ < 12) withFrameNanos { }
                    tile = Tiles.rect(k)
                    // 深色背景 may have changed in the reader: the thumbnail in that look, made now if need be
                    val dark = prefs.dark(u)
                    coverPic = if (tile != null) Thumbs.peek(u, dark)?.asImageBitmap() else null
                    cover.snapTo(0f)
                    if (tile != null) launch {
                        if (coverPic == null) {
                            val b = Thumbs.load(applicationContext, u, dark) ?: return@launch
                            if (!closing || current != u) return@launch
                            coverPic = b.asImageBitmap()
                        }
                        // cut to at once as the page sets off (moving fast: the change does not
                        // show), so it is one picture that shrinks into the tile
                        androidx.compose.runtime.snapshotFlow { fly.value }.first { it >= 0.04f }
                        cover.snapTo(1f)
                    }
                    fly.animateTo(1f, spring(dampingRatio = 1f, stiffness = 300f))
                    current = null
                    Tiles.hidden = null
                    showUnder = false
                    fly.snapTo(0f)
                    cover.snapTo(0f)
                    tile = null
                    coverPic = null
                    closing = false
                }
            }
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked ->
                if (picked != null) {
                    runCatching {
                        // Read + write when the provider grants it (markup saves back into the file).
                        contentResolver.takePersistableUriPermission(
                            picked, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                        )
                    }.recoverCatching {
                        contentResolver.takePersistableUriPermission(picked, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    openDoc(picked)
                }
            }
            val open = { picker.launch(arrayOf("application/pdf")) }
            val uri = current
            // the home screen under the page while it is out of its place
            val under by remember { derivedStateOf { showUnder || fly.value > 0f } }
            // The reader's own handlers, registered later, still close its popups and save markup first.
            androidx.activity.compose.BackHandler(enabled = uri != null && !closing) { closeDoc() }
            val density = androidx.compose.ui.platform.LocalDensity.current
            Box(Modifier.fillMaxSize()) {
                // one place for the home screen, so it is not built anew when the page has gone
                if (uri == null || under) {
                    Box(Modifier.fillMaxSize().graphicsLayer {
                        if (uri != null) translationX = -(1f - fly.value) * size.width * 0.28f
                    }) {
                        HomeScreen(prefs, onPick = open, onOpen = { openDoc(it) })
                    }
                }
                if (uri != null) {
                    if (under) {
                        Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black.copy(alpha = 0.28f * (1f - fly.value))) })
                    }
                    val tileR = with(density) { 6.dp.toPx() }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val w = size.width
                                val h = size.height
                                val f = fly.value
                                if (f == 0f) return@graphicsLayer
                                fun lerp(a: Float, b: Float) = a + (b - a) * f
                                val c = tile
                                transformOrigin = TransformOrigin(0f, 0f)
                                if (c != null) {
                                    // the tile where it is with the home screen in place
                                    val s1 = c.width / w
                                    scaleX = lerp(1f, s1)
                                    scaleY = scaleX
                                    translationX = lerp(0f, c.left)
                                    translationY = lerp(0f, c.top)
                                    shape = TopBand(lerp(h, c.height / s1), lerp(0f, tileR / s1))
                                } else {
                                    scaleX = lerp(1f, 0.86f)
                                    scaleY = scaleX
                                    translationX = w * (1f - scaleX) / 2f
                                    translationY = h * (1f - scaleX) / 2f
                                    alpha = 1f - f
                                    shape = TopBand(h, 0f)
                                }
                                clip = true
                                shadowElevation = 18.dp.toPx() * (1f - f)
                            },
                    ) {
                        key(uri) {
                            ReaderScreen(
                                uri, prefs,
                                onBack = { closeDoc() },
                                onOpenOther = open,
                                // the renamed file opens again at once (no animation)
                                onRenamed = { current = it },
                                onPainted = { painted = uri },
                            )
                        }
                        val pic = coverPic
                        if (pic != null) {
                            // fills the band of the page that becomes the tile
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { alpha = cover.value }
                                    .drawBehind {
                                        // at its own proportions: the band ends up just as tall (the tile is the picture)
                                        val ph = size.width * pic.height / pic.width.coerceAtLeast(1)
                                        drawImage(
                                            pic,
                                            dstSize = androidx.compose.ui.unit.IntSize(size.width.roundToInt(), ph.roundToInt()),
                                        )
                                    },
                            )
                        }
                    }
                }
            }
        }
        }
    }

    override fun onResume() {
        super.onResume()
        // back from allowing 安装未知应用: the install that waited for it
        Updater.onResume(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("update_source")?.let { Updater.setTestSource(this, it) }
    }

    private fun intentUri(intent: Intent?): Uri? = when (intent?.action) {
        Intent.ACTION_VIEW -> intent.data
        Intent.ACTION_SEND -> intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else -> null
    }
}

/**
 * Plain iOS-style background for the non-document screens, following the system light/dark
 * setting; or the wallpaper from 设置 (blurred with 壁纸模糊), a light veil over it so the title
 * and the words beside the glass stay readable.
 */
@Composable
private fun GlassBackground(backdrop: LayerBackdrop, dark: Boolean) {
    val wall = if (wallBlur) Wallpapers.homeBlurred else Wallpapers.home
    Box(
        Modifier
            .fillMaxSize()
            .layerBackdrop(backdrop)
            .background(if (dark) Color(0xFF1C1C1E) else Color(0xFFEEEEF0))
            .drawBehind {
                if (wall != null) {
                    drawCover(wall)
                    drawRect(if (dark) Color.Black.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.18f))
                }
            },
    )
}

/** Follows the system light/dark setting: glass style plus status/navigation bar icon colour. */
@Composable
private fun systemStyle(): GlassStyle {
    val dark = isSystemInDarkTheme()
    val view = LocalView.current
    LaunchedEffect(dark) {
        val ctl = (view.context as? Activity)?.window?.insetsController ?: return@LaunchedEffect
        val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        ctl.setSystemBarsAppearance(if (dark) 0 else mask, mask)
    }
    return if (dark) GlassStyle.Dark else GlassStyle.Light
}

@Composable
private fun HomeScreen(prefs: Prefs, onPick: () -> Unit, onOpen: (Uri) -> Unit) {
    val context = LocalContext.current
    val backdrop = rememberLayerBackdrop()
    val style = systemStyle()
    var recents by remember { mutableStateOf(prefs.recents()) }
    val scope = rememberCoroutineScope()
    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    // long-press menu and what it opens
    var menuFor by remember { mutableStateOf<RecentFile?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var menuAt by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
    var caps by remember { mutableStateOf(RecentOps.Caps(false, false)) }
    var infoFor by remember { mutableStateOf<RecentFile?>(null) }
    var renameFor by remember { mutableStateOf<RecentFile?>(null) }
    var deleteFor by remember { mutableStateOf<RecentFile?>(null) }
    var copyFrom by remember { mutableStateOf<RecentFile?>(null) }
    var settingsOpen by remember { mutableStateOf(false) }
    var rootSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    var menuSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    // Renaming a file the app didn't make may need the system's OK; then it is tried again.
    var renameAsk by remember { mutableStateOf<Pair<RecentFile, String>?>(null) }
    lateinit var renameFile: (RecentFile, String) -> Unit
    val renameConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val (f, name) = renameAsk ?: return@rememberLauncherForActivityResult
        renameAsk = null
        if (r.resultCode == Activity.RESULT_OK) renameFile(f, name)
    }
    renameFile = { f, name ->
        scope.launch {
            runCatching { RecentOps.rename(context, f.uri, name) }
                .onSuccess { next ->
                    prefs.replaceRecent(f.uri, next, name)
                    prefs.movePosition(f.name, name, f.size)
                    runCatching { Ocr.move(context, f.name, f.size, name, f.size) }
                    WorkCopy.move(context, f.uri, next)
                    recents = prefs.recents()
                }
                .onFailure {
                    if (it is RecentOps.NeedsConsent) {
                        renameAsk = f to name
                        renameConsent.launch(androidx.activity.result.IntentSenderRequest.Builder(it.request).build())
                    } else {
                        toast(context.getString(R.string.rename_failed, it.message ?: context.getString(R.string.not_supported_here)))
                    }
                }
        }
    }
    val copier = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { dest ->
        val src = copyFrom ?: return@rememberLauncherForActivityResult
        copyFrom = null
        if (dest == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching { RecentOps.copy(context, src.uri, dest) }
                .onSuccess {
                    runCatching {
                        context.contentResolver.takePersistableUriPermission(
                            dest, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                        )
                    }
                    val b = FileInfo.basics(context, dest)
                    prefs.addRecent(dest, b.name, b.size)
                    recents = prefs.recents()
                    toast(context.getString(R.string.file_copied))
                }
                .onFailure { toast(context.getString(R.string.copy_failed, it.message ?: it.javaClass.simpleName)) }
        }
    }
    // 新建 PDF: an empty A4 page, saved where the user picks, then opened (for notes and the like)
    val creator = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { dest ->
        if (dest == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val bytes = PdfPages.blank(PdfPages.A4_W, PdfPages.A4_H, "Lumili PDF")
                    (context.contentResolver.openOutputStream(dest, "wt") ?: error("can't write the file")).use { it.write(bytes) }
                }
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        dest, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }
            }
                .onSuccess { onOpen(dest) }
                .onFailure { toast(context.getString(R.string.new_pdf_failed, it.message ?: it.javaClass.simpleName)) }
        }
    }
    androidx.activity.compose.BackHandler(enabled = menuOpen || infoFor != null || renameFor != null || deleteFor != null) {
        when {
            renameFor != null -> renameFor = null
            deleteFor != null -> deleteFor = null
            infoFor != null -> infoFor = null
            else -> menuOpen = false
        }
    }
    GlassTextMenu(style) {
    Box(Modifier.fillMaxSize().onSizeChanged { rootSize = it }.then(Modifier.onGloballyPositioned { Tiles.root = it })) {
        GlassBackground(backdrop, style.dark)
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 28.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(stringResource(R.string.app_name), style.content, Modifier.weight(1f), size = 34.sp, weight = FontWeight.Bold)
                Box {
                    GlassIconButton(backdrop, style, Glyphs.Gear, { settingsOpen = true }, size = 46.dp)
                    // a newer version is out (设置 → the app's row)
                    if (Updater.latest != null) {
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(top = 1.dp, end = 1.dp).size(11.dp)
                                .background(Color(0xFFFF3B30), CircleShape),
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            // new above open: the recent files list under it belongs with opening
            GlassBox(
                backdrop, style,
                Modifier.fillMaxWidth().height(58.dp),
                onClick = {
                    val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                    creator.launch(context.getString(R.string.new_pdf_name, day) + ".pdf")
                },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(Glyphs.AddPage, style.content)
                    Spacer(Modifier.width(10.dp))
                    Txt(stringResource(R.string.new_pdf), style.content, size = 17.sp, weight = FontWeight.SemiBold, maxLines = 1)
                }
            }
            Spacer(Modifier.height(12.dp))
            GlassBox(
                backdrop, style,
                Modifier.fillMaxWidth().height(58.dp),
                onClick = onPick,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(Glyphs.Folder, style.content)
                    Spacer(Modifier.width(10.dp))
                    Txt(stringResource(R.string.open_pdf), style.content, size = 17.sp, weight = FontWeight.SemiBold, maxLines = 1)
                }
            }
            DefaultPdfBar(backdrop, style)
            if (recents.isNotEmpty()) {
                Spacer(Modifier.height(30.dp))
                Txt(stringResource(R.string.recent), style.secondary, Modifier.padding(start = 6.dp), size = 14.sp)
                Spacer(Modifier.height(10.dp))
                RecentGrid(
                    style, recents, prefs,
                    onOpen = { r ->
                        val err = runCatching {
                            context.contentResolver.openFileDescriptor(r.uri, "r")?.close()
                        }.exceptionOrNull()
                        if (err == null) onOpen(r.uri) else {
                            prefs.removeRecent(r.uri)
                            recents = prefs.recents()
                            // no access any more is not the file gone: say which
                            val msg = if (FileInfo.isNoAccess(err)) R.string.file_no_access else R.string.file_gone
                            Toast.makeText(context, context.getString(msg), Toast.LENGTH_LONG).show()
                        }
                    },
                    onLongPress = { r, rect ->
                        menuFor = r
                        menuAt = rect
                        caps = RecentOps.caps(context, r.uri)
                        menuOpen = true
                    },
                )
            }
            Spacer(Modifier.height(30.dp))
        }

        // ---- long-press menu: under the tile, or above it near the bottom ----
        val density = androidx.compose.ui.platform.LocalDensity.current
        val below = with(density) { menuAt.bottom + 8.dp.toPx() + menuSize.height < rootSize.height - 24.dp.toPx() }
        Overlay(menuOpen, { menuOpen = false }) { p ->
            val f = menuFor
            if (f != null) RecentMenu(
                backdrop, style, caps, p,
                TransformOrigin(0.2f, if (below) 0f else 1f),
                Modifier
                    .onSizeChanged { menuSize = it }
                    .offset {
                        val m = 12.dp.toPx()
                        val x = menuAt.left.coerceIn(m, maxOf(m, rootSize.width - m - menuSize.width))
                        val y = if (below) menuAt.bottom + 8.dp.toPx() else menuAt.top - 8.dp.toPx() - menuSize.height
                        androidx.compose.ui.unit.IntOffset(x.roundToInt(), y.roundToInt())
                    },
                onInfo = { menuOpen = false; infoFor = f },
                onRename = { menuOpen = false; renameFor = f },
                onCopy = { menuOpen = false; copyFrom = f; copier.launch(RecentOps.copyName(context, f.name)) },
                onRemove = {
                    menuOpen = false
                    prefs.removeRecent(f.uri)
                    recents = prefs.recents()
                },
                onDelete = { menuOpen = false; deleteFor = f },
            )
        }
        Overlay(infoFor != null, { infoFor = null }) { p ->
            var last by remember { mutableStateOf(infoFor) }
            infoFor?.let { last = it }
            last?.let { f ->
                RecentInfoSheet(
                    backdrop, style, f, p,
                    Modifier
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(12.dp),
                    onClose = { infoFor = null },
                )
            }
        }
        Overlay(renameFor != null, { renameFor = null }) { p ->
            var last by remember { mutableStateOf(renameFor) }
            renameFor?.let { last = it }
            last?.let { f ->
                RenameDialog(
                    backdrop, style, f.name, p,
                    Modifier.align(Alignment.Center).windowInsetsPadding(WindowInsets.ime),
                    onConfirm = { name ->
                        renameFor = null
                        renameFile(f, name)
                    },
                    onCancel = { renameFor = null },
                )
            }
        }
        Overlay(deleteFor != null, { deleteFor = null }) { p ->
            var last by remember { mutableStateOf(deleteFor) }
            deleteFor?.let { last = it }
            last?.let { f ->
                DeleteDialog(
                    backdrop, style, f.name, p,
                    Modifier.align(Alignment.Center),
                    onConfirm = {
                        deleteFor = null
                        scope.launch {
                            val ok = runCatching { RecentOps.delete(context, f.uri) }.getOrDefault(false)
                            if (ok) {
                                prefs.removeRecent(f.uri)
                                recents = prefs.recents()
                                toast(context.getString(R.string.deleted))
                            } else {
                                toast(context.getString(R.string.delete_not_allowed))
                            }
                        }
                    },
                    onCancel = { deleteFor = null },
                )
            }
        }

        // ---- settings: pushed in from the right, as in Lumili Browser ----
        androidx.compose.animation.AnimatedVisibility(
            visible = settingsOpen,
            enter = androidx.compose.animation.slideInHorizontally(tween(300)) { it } + androidx.compose.animation.fadeIn(tween(200)),
            exit = androidx.compose.animation.slideOutHorizontally(tween(300)) { it } + androidx.compose.animation.fadeOut(tween(200)),
        ) {
            SettingsScreen(prefs, style.dark, onClose = { settingsOpen = false }, onRecentsCleared = { recents = prefs.recents() })
        }
    }
    }
}

@Composable
fun PasswordScreen(name: String, wrong: Boolean, onBack: () -> Unit, onSubmit: (String) -> Unit) {
    val backdrop = rememberLayerBackdrop()
    val style = systemStyle()
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    GlassTextMenu(style) {
    Box(Modifier.fillMaxSize()) {
        GlassBackground(backdrop, style.dark)
        Column(
            Modifier
                .align(Alignment.Center)
                .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.ime))
                .padding(24.dp)
                .fillMaxWidth()
                .glassPanel(backdrop, style, panelShape(30.dp))
                .padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Txt(stringResource(R.string.password_required), style.content, size = 19.sp, weight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Txt(if (wrong) stringResource(R.string.password_wrong) else stringResource(R.string.password_protected, name), if (wrong) Color(0xFFFF6961) else style.secondary, size = 14.sp)
            Spacer(Modifier.height(18.dp))
            Box(
                Modifier.fillMaxWidth().height(48.dp).background(style.separator, CapsuleShape).padding(horizontal = 18.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    textStyle = TextStyle(color = style.content, fontSize = 17.sp),
                    cursorBrush = SolidColor(accentColor(style.dark)),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onSubmit(text) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DialogButton(stringResource(R.string.back), style.content, style.separator, Modifier.weight(1f), onBack)
                DialogButton(stringResource(R.string.open), Color.White, accentColor(style.dark), Modifier.weight(1f)) { onSubmit(text) }
            }
        }
    }
    }
}

@Composable
fun MessageScreen(title: String, message: String, onBack: () -> Unit) {
    val backdrop = rememberLayerBackdrop()
    val style = systemStyle()
    Box(Modifier.fillMaxSize()) {
        GlassBackground(backdrop, style.dark)
        Column(
            Modifier
                .align(Alignment.Center)
                .padding(24.dp)
                .fillMaxWidth()
                .glassPanel(backdrop, style, panelShape(30.dp))
                .padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Txt(title, style.content, size = 19.sp, weight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Txt(message, style.secondary, size = 14.sp)
            Spacer(Modifier.height(18.dp))
            DialogButton(stringResource(R.string.back), Color.White, accentColor(style.dark), Modifier.fillMaxWidth(), onBack)
        }
    }
}

/** The top [bottom] px of the layer, its corners rounded by [radius]. */
private data class TopBand(val bottom: Float, val radius: Float) : androidx.compose.ui.graphics.Shape {
    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density,
    ): androidx.compose.ui.graphics.Outline = androidx.compose.ui.graphics.Outline.Rounded(
        androidx.compose.ui.geometry.RoundRect(
            0f, 0f, size.width, bottom.coerceIn(1f, size.height),
            androidx.compose.ui.geometry.CornerRadius(radius),
        ),
    )
}
