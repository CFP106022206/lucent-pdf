@file:OptIn(ExperimentalLayoutApi::class)

package app.glasspdf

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
import androidx.compose.ui.graphics.Brush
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

    // TEMP self-test: write markup, read it back, rotate, read back, write again.
    private fun rotSelfTest() {
        val dir = getExternalFilesDir(null)!!
        fun f(n: String) = java.io.File(dir, n)
        kotlinx.coroutines.MainScope().launch {
            try {
                val doc = PdfDoc.open(this@MainActivity, Uri.fromFile(f("rt.pdf")), null)
                val list = (0 until 4).flatMap { pg ->
                    listOf(
                        InkStroke(pg, InkTool.Pen, 0xFFFF0000.toInt(), 4f, floatArrayOf(20f, 60f, 20f, 20f, 120f, 20f, 20f, 60f), smooth = false),
                        InkStroke(pg, InkTool.Pen, 0xFF0000FF.toInt(), 2f, floatArrayOf(200f, 100f, 250f, 150f), smooth = false),
                    )
                }
                f("rt1.pdf").createNewFile()
                doc.saveInk(this@MainActivity, list, Uri.fromFile(f("rt.pdf")), Uri.fromFile(f("rt1.pdf")))
                doc.close()
                val d2 = PdfDoc.open(this@MainActivity, Uri.fromFile(f("rt1.pdf")), null)
                for (pg in 0 until 4) d2.takeInk(pg).forEach { android.util.Log.d("ROT", "back1 p$pg " + it.bounds.toShortString()) }
                d2.close()
                val d3 = PdfDoc.open(this@MainActivity, Uri.fromFile(f("rt1.pdf")), null)
                d3.rotate(this@MainActivity, mapOf(1 to 90, 2 to 180))
                val taken = (0 until 4).flatMap { pg -> d3.takeInk(pg) }
                taken.forEach { android.util.Log.d("ROT", "back2 p${it.page} " + it.bounds.toShortString()) }
                d3.putBackInk(taken)
                f("rt2.pdf").createNewFile()
                d3.saveInk(this@MainActivity, emptyList(), Uri.fromFile(f("rt1.pdf")), Uri.fromFile(f("rt2.pdf")))
                d3.close()
                android.util.Log.d("ROT", "done")
            } catch (e: Throwable) {
                android.util.Log.e("ROT", "fail", e)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AColor.TRANSPARENT),
        )
        window.isNavigationBarContrastEnforced = false
        super.onCreate(savedInstanceState)

        val launchUri = intentUri(intent)
        if (intent.getBooleanExtra("rotTest", false)) rotSelfTest() // TEMP self-test
        setContent {
            val prefs = remember { Prefs(this) }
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

/** Soft gradient so glass on the non-document screens has something to refract. */
@Composable
private fun GlassBackground(backdrop: LayerBackdrop, dark: Boolean) {
    Box(
        Modifier
            .fillMaxSize()
            .layerBackdrop(backdrop)
            .background(
                Brush.linearGradient(
                    if (dark) listOf(Color(0xFF1B2A4A), Color(0xFF0B0B12), Color(0xFF2A1840))
                    else listOf(Color(0xFFD6E2F7), Color(0xFFF5F5F8), Color(0xFFE6DAF4)),
                ),
            ),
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
                    toast("已复制")
                }
                .onFailure { toast("复制失败：${it.message ?: it.javaClass.simpleName}") }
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
            Txt(stringResource(R.string.app_name), style.content, size = 34.sp, weight = FontWeight.Bold)
            Spacer(Modifier.height(24.dp))
            GlassBox(
                backdrop, style,
                Modifier.fillMaxWidth().height(58.dp),
                onClick = onPick,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(Glyphs.Folder, style.content)
                    Spacer(Modifier.width(10.dp))
                    Txt("打开 PDF 文件", style.content, size = 17.sp, weight = FontWeight.SemiBold)
                }
            }
            if (recents.isNotEmpty()) {
                Spacer(Modifier.height(30.dp))
                Txt("最近打开", style.secondary, Modifier.padding(start = 6.dp), size = 14.sp)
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
                            Toast.makeText(context, "文件已不可访问", Toast.LENGTH_SHORT).show()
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
                onCopy = { menuOpen = false; copyFrom = f; copier.launch(RecentOps.copyName(f.name)) },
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
                                .onFailure { toast("无法重命名：${it.message ?: "这个位置不支持"}") }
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
                                toast("已删除")
                            } else {
                                toast("无法删除这个文件（这个位置不允许）")
                            }
                        }
                    },
                    onCancel = { deleteFor = null },
                )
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
            Txt("需要密码", style.content, size = 19.sp, weight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Txt(if (wrong) "密码不对，请再试一次" else "「$name」受密码保护", if (wrong) Color(0xFFFF6961) else style.secondary, size = 14.sp)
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
                DialogButton("返回", style.content, style.separator, Modifier.weight(1f), onBack)
                DialogButton("打开", Color.White, Color(0xFF0A84FF), Modifier.weight(1f)) { onSubmit(text) }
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
            DialogButton("返回", Color.White, Color(0xFF0A84FF), Modifier.fillMaxWidth(), onBack)
        }
    }
}
