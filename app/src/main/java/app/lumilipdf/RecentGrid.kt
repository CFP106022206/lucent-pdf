package app.lumilipdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * First-page thumbnails for the recent files: rendered once, small (300 px wide), and kept as WebP
 * in the cache folder, keyed by URI and file size (so a file saved with new markup gets a new one).
 */
object Thumbs {
    private const val WIDTH = 300
    private val mem = android.util.LruCache<String, Bitmap>(16)

    /**
     * The thumbnail last shown for each file, by URI alone: drawn in the very first frame when the
     * home screen is built again (back from a document, a tile moving up the list) instead of an
     * empty page for one frame; [load] then checks it against the file as it is now.
     */
    private val shown = android.util.LruCache<String, Bitmap>(40)

    /** Files that want a password to open (no thumbnail: a lock instead). */
    private val locked = java.util.Collections.synchronizedSet(HashSet<String>())

    /** [uri] wants a password to open: its last [load] found so. */
    fun isLocked(uri: Uri): Boolean = uri.toString() in locked

    /** [dark]: as 深色背景 shows the page (each look has its own thumbnail). */
    fun peek(uri: Uri, dark: Boolean): Bitmap? = shown.get(shownKey(uri, dark))

    suspend fun load(context: Context, uri: Uri, dark: Boolean): Bitmap? = withContext(Dispatchers.IO) {
        loadFresh(context, uri, dark)?.also { shown.put(shownKey(uri, dark), it) }
    }

    private fun shownKey(uri: Uri, dark: Boolean) = if (dark) "$uri|dark" else uri.toString()

    @android.annotation.SuppressLint("NewApi") // RenderParams: Android 15, as the app (see PdfDoc)
    private suspend fun loadFresh(context: Context, uri: Uri, dark: Boolean): Bitmap? =
        runCatching {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return@runCatching null
            val key = MessageDigest.getInstance("SHA-1")
                // ink2: dark ones made before the stamps were looked at first had the markup turned dark too
                .digest("$uri|${pfd.statSize}|ink2${if (dark) "|dark" else ""}".toByteArray())
                .joinToString("") { "%02x".format(it) }
            mem.get(key)?.let { pfd.close(); return@runCatching it }
            val dir = File(context.cacheDir, "thumbs").apply { mkdirs() }
            val f = File(dir, "$key.webp")
            if (f.exists()) {
                BitmapFactory.decodeFile(f.path)?.let { pfd.close(); mem.put(key, it); return@runCatching it }
            }
            if (dark) {
                pfd.close()
                // as the reader shows it: the page through DarkMatrix (unless dark of itself), the
                // markup in its own colours on top; a locked file throws (no thumbnail)
                val bm = PdfDoc.open(context, uri, null).use { doc ->
                    val sz = doc.pageSizes(0, 1)
                    val h = (WIDTH * sz[1] / sz[0].coerceAtLeast(1f)).toInt().coerceIn(60, WIDTH * 3)
                    doc.renderFull(0, WIDTH, h, withInk = true, dark = true)
                }
                f.outputStream().use { bm.compress(Bitmap.CompressFormat.WEBP_LOSSY, 82, it) }
                prune(dir)
                mem.put(key, bm)
                return@runCatching bm
            }
            // PdfRenderer owns the descriptor from here and closes it; a locked file throws (no
            // thumbnail), the descriptor then ours to close
            val renderer = try {
                PdfRenderer(pfd)
            } catch (e: Throwable) {
                runCatching { pfd.close() }
                throw e
            }
            renderer.use { r ->
                r.openPage(0).use { pg ->
                    val h = (WIDTH.toFloat() * pg.height / pg.width.coerceAtLeast(1)).toInt().coerceIn(60, WIDTH * 3)
                    val bm = Bitmap.createBitmap(WIDTH, h, Bitmap.Config.ARGB_8888)
                    bm.eraseColor(android.graphics.Color.WHITE)
                    // with markup (stamps), as the reader shows it
                    pg.render(bm, null, null, PdfDoc.RENDER_PARAMS)
                    f.outputStream().use { bm.compress(Bitmap.CompressFormat.WEBP_LOSSY, 82, it) }
                    prune(dir)
                    mem.put(key, bm)
                    bm
                }
            }
        }.onSuccess { locked.remove(uri.toString()) }.onFailure { e ->
            if (e is SecurityException || e is PasswordRequiredException) locked.add(uri.toString())
        }.getOrNull()

    /** What the thumbnails take on disk (设置 › 缩略图缓存). */
    suspend fun size(context: Context): Long = withContext(Dispatchers.IO) {
        File(context.cacheDir, "thumbs").listFiles()?.sumOf { it.length() } ?: 0L
    }

    /** 清除缩略图缓存: made again as the recent files are shown. */
    suspend fun clear(context: Context) = withContext(Dispatchers.IO) {
        mem.evictAll()
        shown.evictAll()
        File(context.cacheDir, "thumbs").listFiles()?.forEach { it.delete() }
    }

    private fun prune(dir: File) {
        val files = dir.listFiles() ?: return
        if (files.size <= 80) return
        files.sortedByDescending { it.lastModified() }.drop(80).forEach { it.delete() }
    }
}

/**
 * Where each recent file's thumbnail is on the screen (root coordinates), by URI, while the home
 * screen shows it: a document grows out of its tile and shrinks back into it (MainActivity).
 */
object Tiles {
    /** The home screen's root: the tiles are measured against it, so its own movement does not count. */
    var root: androidx.compose.ui.layout.LayoutCoordinates? = null
    private val coords = HashMap<String, androidx.compose.ui.layout.LayoutCoordinates>()
    /** The file whose tile the flying page stands in for: drawn by the page, not by the grid. */
    var hidden by mutableStateOf<String?>(null)

    fun place(key: String, c: androidx.compose.ui.layout.LayoutCoordinates) { coords[key] = c }
    fun forget(key: String, c: androidx.compose.ui.layout.LayoutCoordinates?) { if (c == null || coords[key] === c) coords.remove(key) }
    fun forget(key: String) { coords.remove(key) }

    /** The thumbnail of [key] in the home screen's own coordinates, or null when it is not laid out. */
    fun rect(key: String): androidx.compose.ui.geometry.Rect? {
        val r = root ?: return null
        val c = coords[key] ?: return null
        if (!r.isAttached || !c.isAttached) return null
        return runCatching { r.localBoundingBoxOf(c, clipBounds = false) }.getOrNull()
    }
}

/** Recent files as page icons, three to a row; tap opens, long-press gives the file's menu. */
@Composable
fun RecentGrid(
    style: GlassStyle,
    recents: List<RecentFile>,
    /** Each file's own 深色背景: its thumbnail shows the page as the file opens. */
    prefs: Prefs,
    onOpen: (RecentFile) -> Unit,
    onLongPress: (RecentFile, androidx.compose.ui.geometry.Rect) -> Unit,
) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        recents.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                row.forEach { r ->
                    var rect by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
                    // size as the file is now (markup saves change it), the stored one until then
                    val size by androidx.compose.runtime.produceState(r.size, r.uri) {
                        value = withContext(Dispatchers.IO) { FileInfo.basics(context, r.uri).size.takeIf { it >= 0 } ?: r.size }
                    }
                    Column(
                        Modifier
                            .weight(1f)
                            .onGloballyPositioned { rect = it.boundsInRoot() }
                            // the long press vibrates by itself (combinedClickable)
                            .pressable(style.press, RoundedRectangle(14.dp), onLongClick = {
                                onLongPress(r, rect)
                            }) { onOpen(r) }
                            .padding(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.fillMaxWidth().aspectRatio(0.78f), contentAlignment = Alignment.BottomCenter) {
                            Thumb(style, r.uri, prefs.dark(r.uri))
                        }
                        Spacer(Modifier.height(8.dp))
                        Txt(r.name.removeSuffix(".pdf").removeSuffix(".PDF"), style.content, size = 13.sp, maxLines = 2, center = true)
                        if (size >= 0) {
                            Spacer(Modifier.height(2.dp))
                            Txt(FileInfo.formatSize(size), style.secondary, size = 11.sp, maxLines = 1, center = true)
                        }
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Thumb(style: GlassStyle, uri: Uri, dark: Boolean) {
    val context = LocalContext.current
    var bm by remember(uri, dark) { mutableStateOf(Thumbs.peek(uri, dark)) }
    var failed by remember(uri, dark) { mutableStateOf(false) }
    val key = uri.toString()
    val placed = remember(key) { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    androidx.compose.runtime.DisposableEffect(key) { onDispose { Tiles.forget(key, placed[0]) } }
    val place = Modifier
        .onGloballyPositioned { placed[0] = it; Tiles.place(key, it) }
        .graphicsLayer { alpha = if (Tiles.hidden == key) 0f else 1f }
    LaunchedEffect(uri, dark) {
        val b = Thumbs.load(context, uri, dark)
        if (b == null) { failed = true; bm = null } else bm = b
    }
    val shape = RoundedRectangle(6.dp)
    val b = bm
    if (b != null) {
        val ratio = b.width.toFloat() / b.height
        Image(
            b.asImageBitmap(), null,
            Modifier
                .aspectRatio(ratio, matchHeightConstraintsFirst = ratio < 0.78f)
                .then(place)
                .shadow(6.dp, shape, ambientColor = Color.Black.copy(alpha = 0.25f), spotColor = Color.Black.copy(alpha = 0.25f))
                .clip(shape)
                .border(0.6.dp, if (dark) Color(0x33FFFFFF) else Color(0x22000000), shape),
            contentScale = ContentScale.Fit,
        )
    } else {
        // loading, or a locked / unreadable file: a plain page
        Box(
            Modifier
                .aspectRatio(0.74f, matchHeightConstraintsFirst = true)
                .then(place)
                .background(if (style.dark) Color(0x22FFFFFF) else Color(0x12000000), shape),
            contentAlignment = Alignment.Center,
        ) {
            // (a file that wants a password: the lock of 加密…, a little bigger than the page)
            if (failed) {
                if (Thumbs.isLocked(uri)) Glyph(Glyphs.Lock, style.secondary, size = 30.dp)
                else Glyph(Glyphs.Document, style.secondary)
            }
        }
    }
}
