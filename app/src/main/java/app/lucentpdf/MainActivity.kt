@file:OptIn(ExperimentalLayoutApi::class)

package app.lucentpdf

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

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AColor.TRANSPARENT),
        )
        window.isNavigationBarContrastEnforced = false
        super.onCreate(savedInstanceState)

        val launchUri = intentUri(intent)
        // Our own sample PDF from the home screen's "set as default": nothing to open, just report.
        if (DefaultPdf.isProbe(this, launchUri)) {
            val ours = DefaultPdf.status(this) is PdfDefault.Ours
            Toast.makeText(this, getString(if (ours) R.string.default_set else R.string.default_need_always), Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        setContent {
            val prefs = remember { Prefs(this) }
            androidx.compose.runtime.LaunchedEffect(Unit) { Wallpapers.load(applicationContext) }
            var current by remember { mutableStateOf(launchUri) }
            // Reader slide: 0 = in place, 1 = off to the right (home shows underneath).
            val slide = remember { Animatable(0f) }
            val scope = rememberCoroutineScope()
            var closing by remember { mutableStateOf(false) }
            fun openDoc(u: Uri) {
                scope.launch {
                    slide.snapTo(1f)
                    current = u
                    slide.animateTo(0f, tween(340, easing = FastOutSlowInEasing))
                }
            }
            fun closeDoc() {
                if (closing) return
                closing = true
                scope.launch {
                    slide.animateTo(1f, tween(260, easing = FastOutSlowInEasing))
                    current = null
                    slide.snapTo(0f)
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
            val showHome by remember { derivedStateOf { slide.value > 0f } }
            if (uri == null) {
                HomeScreen(prefs, onPick = open, onOpen = { openDoc(it) })
            } else {
                // Back from a document goes to the home list, following the finger (predictive
                // back): the page slides off to the right over the home screen. The reader's own
                // handlers, registered later, still close its popups and save markup first.
                PredictiveBackHandler(enabled = !closing) { progress ->
                    try {
                        progress.collect { e -> slide.snapTo(e.progress * 0.8f) }
                        closeDoc()
                    } catch (e: CancellationException) {
                        scope.launch { slide.animateTo(0f, tween(200, easing = FastOutSlowInEasing)) }
                        throw e
                    }
                }
                Box(Modifier.fillMaxSize()) {
                    if (showHome) {
                        Box(Modifier.fillMaxSize().graphicsLayer { translationX = -(1f - slide.value) * size.width * 0.28f }) {
                            HomeScreen(prefs, onPick = open, onOpen = { openDoc(it) })
                        }
                        Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black.copy(alpha = 0.28f * (1f - slide.value))) })
                    }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                translationX = slide.value * size.width
                                shadowElevation = if (slide.value > 0f) 28.dp.toPx() else 0f
                            },
                    ) {
                        key(uri) {
                            ReaderScreen(
                                uri, prefs,
                                onBack = { closeDoc() },
                                onOpenOther = open,
                                // the renamed file opens again at once (no slide)
                                onRenamed = { current = it },
                            )
                        }
                    }
                }
            }
        }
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
                    val bytes = PdfPages.blank(PdfPages.A4_W, PdfPages.A4_H, "Lucent PDF")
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
    Box(Modifier.fillMaxSize().onSizeChanged { rootSize = it }) {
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
                GlassIconButton(backdrop, style, Glyphs.Gear, { settingsOpen = true }, size = 46.dp)
            }
            Spacer(Modifier.height(24.dp))
            Row(Modifier.fillMaxWidth()) {
                GlassBox(
                    backdrop, style,
                    Modifier.weight(1f).height(58.dp),
                    onClick = onPick,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Glyph(Glyphs.Folder, style.content)
                        Spacer(Modifier.width(10.dp))
                        Txt(stringResource(R.string.open_pdf), style.content, size = 17.sp, weight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
                Spacer(Modifier.width(12.dp))
                GlassBox(
                    backdrop, style,
                    Modifier.weight(1f).height(58.dp),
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
            }
            DefaultPdfBar(backdrop, style)
            if (recents.isNotEmpty()) {
                Spacer(Modifier.height(30.dp))
                Txt(stringResource(R.string.recent), style.secondary, Modifier.padding(start = 6.dp), size = 14.sp)
                Spacer(Modifier.height(10.dp))
                RecentGrid(
                    style, recents,
                    onOpen = { r ->
                        val ok = runCatching {
                            context.contentResolver.openFileDescriptor(r.uri, "r")?.close()
                        }.isSuccess
                        if (ok) onOpen(r.uri) else {
                            prefs.removeRecent(r.uri)
                            recents = prefs.recents()
                            Toast.makeText(context, context.getString(R.string.file_gone), Toast.LENGTH_SHORT).show()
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
                        scope.launch {
                            runCatching { RecentOps.rename(context, f.uri, name) }
                                .onSuccess { next ->
                                    prefs.replaceRecent(f.uri, next, name)
                                    prefs.movePosition(f.name, name, f.size)
                                    recents = prefs.recents()
                                }
                                .onFailure { toast(context.getString(R.string.rename_failed, it.message ?: context.getString(R.string.not_supported_here))) }
                        }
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

        // ---- settings: pushed in from the right, as in Lucent Browser ----
        androidx.compose.animation.AnimatedVisibility(
            visible = settingsOpen,
            enter = androidx.compose.animation.slideInHorizontally(tween(300)) { it } + androidx.compose.animation.fadeIn(tween(200)),
            exit = androidx.compose.animation.slideOutHorizontally(tween(300)) { it } + androidx.compose.animation.fadeOut(tween(200)),
        ) {
            SettingsScreen(prefs, style.dark, onClose = { settingsOpen = false }, onRecentsCleared = { recents = prefs.recents() })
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
                    cursorBrush = SolidColor(Color(0xFF0A84FF)),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onSubmit(text) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DialogButton(stringResource(R.string.back), style.content, style.separator, Modifier.weight(1f), onBack)
                DialogButton(stringResource(R.string.open), Color.White, Color(0xFF0A84FF), Modifier.weight(1f)) { onSubmit(text) }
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
            DialogButton(stringResource(R.string.back), Color.White, Color(0xFF0A84FF), Modifier.fillMaxWidth(), onBack)
        }
    }
}
