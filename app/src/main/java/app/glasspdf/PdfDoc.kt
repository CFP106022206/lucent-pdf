package app.glasspdf

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.RenderParams
import android.graphics.pdf.component.PdfPagePathObject
import android.graphics.pdf.component.StampAnnotation
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors

class PasswordRequiredException : Exception()

/**
 * Thin wrapper over the platform [PdfRenderer] (system pdfium: nothing native ships in the APK).
 * PdfRenderer is not thread-safe and allows one open page at a time, so every call runs on a
 * single dedicated thread; each call opens and closes its page, so renders and searches interleave.
 */
class PdfDoc private constructor(
    private var pfd: ParcelFileDescriptor,
    private var renderer: PdfRenderer,
    private val password: String?,
    private val appContext: Context,
    /** Where the open document's bytes are when no working copy is in use. */
    private var fileUri: Uri,
    /** The file carries an /Encrypt dictionary: an open password and/or permission restrictions. */
    val encrypted: Boolean,
) : Closeable {

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pdf-render").apply { priority = Thread.NORM_PRIORITY + 1 }
    }
    private val dispatcher = executor.asCoroutineDispatcher()

    @Volatile
    private var closed = false

    val pageCount: Int = renderer.pageCount

    /** Bumped whenever the document content changes (annotations written): pages must re-render. */
    var editGen by mutableIntStateOf(0)

    /** Pages were turned since the last save: the open copy differs from the file (see [rotate]). */
    var rotationDirty by mutableStateOf(false)

    /** Each page's /Rotate in the file the renderer reads; read when markup is first written. */
    private var rotations: IntArray? = null
    private var rotationsRead = false

    private fun rotationOf(index: Int): Int {
        if (!rotationsRead) {
            rotationsRead = true
            rotations = runCatching {
                // the renderer owns its descriptor: read the file again by name
                val bytes = workFile?.readBytes()
                    ?: appContext.contentResolver.openInputStream(fileUri)!!.use { it.readBytes() }
                PdfRotate.pageRotations(bytes)
            }.onFailure { android.util.Log.w("GlassPDF", "page rotations", it) }.getOrNull()
        }
        return rotations?.getOrNull(index) ?: 0
    }

    /** Working copy in the cache that the renderer reads after a rotation (until the next save). */
    private var workFile: File? = null
    private var workSeq = 0

    /** Strokes already added to the open document (so a retried save never adds them twice). */
    private val applied = HashSet<InkStroke>()

    suspend fun <T> withPage(index: Int, block: (PdfRenderer.Page) -> T): T =
        withContext(dispatcher) {
            if (closed) throw CancellationException("document closed")
            renderer.openPage(index).use(block)
        }

    /** Page sizes in PDF points for [from, to). */
    suspend fun pageSizes(from: Int, to: Int): FloatArray = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        val out = FloatArray((to - from) * 2)
        for (i in from until to) {
            renderer.openPage(i).use { p ->
                out[(i - from) * 2] = p.width.toFloat()
                out[(i - from) * 2 + 1] = p.height.toFloat()
            }
        }
        out
    }

    /** Renders the whole page scaled to the bitmap. */
    suspend fun renderFull(index: Int, width: Int, height: Int): Bitmap = withPage(index) { page ->
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        page.render(bmp, null, null, RENDER_PARAMS)
        bmp
    }

    /** Renders a region: [matrix] maps page points to bitmap pixels. */
    suspend fun renderRegion(index: Int, width: Int, height: Int, matrix: Matrix): Bitmap =
        withPage(index) { page ->
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            page.render(bmp, null, matrix, RENDER_PARAMS)
            bmp
        }

    /** Text recognised on pages without a text layer (see [Ocr]); replaced as a whole when it grows. */
    @Volatile
    var ocr: Map<Int, OcrPage> = emptyMap()

    /** Each match is a list of rects (a match may wrap lines), in page points. */
    suspend fun search(index: Int, query: String): List<List<RectF>> {
        val native = withPage(index) { page -> page.searchText(query).map { it.bounds } }
        val o = ocr[index] ?: return native
        return native + o.search(query)
    }

    /** Text between two boundaries of the page's text layer (same point twice: the word there). */
    suspend fun selectText(
        index: Int,
        start: android.graphics.pdf.models.selection.SelectionBoundary,
        stop: android.graphics.pdf.models.selection.SelectionBoundary,
    ): android.graphics.pdf.models.selection.PageSelection? = withPage(index) { it.selectContent(start, stop) }

    /** The page's own text layer (empty for a scanned page). */
    suspend fun pageText(index: Int): String = withPage(index) { page ->
        page.textContents.joinToString("\n") { it.text ?: "" }.trim()
    }

    /** The page's text, from its text layer or else from recognition; null when there is none. */
    suspend fun anyText(index: Int): String? =
        pageText(index).ifBlank { null } ?: ocr[index]?.text?.ifBlank { null }

    /**
     * Writes the whole document to [out] with encryption and permission flags stripped (pdfium
     * save-as-copy: objects are copied as they are, nothing is re-rendered). Same idea as saving
     * with PDF_ENCRYPT_NONE in PyMuPDF.
     */
    suspend fun writeUnlocked(out: ParcelFileDescriptor) = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        renderer.write(out, true)
    }

    /**
     * Writes [strokes] into the document and saves it to [target]. When [target] is the file the
     * document was opened from, the new file is built in the cache first, the original is then
     * overwritten and reopened (pdfium reads lazily, so it must never read a half-written file).
     * Throws [SecurityException] when [target] is not writable; nothing is lost then.
     */
    suspend fun saveInk(context: Context, strokes: List<InkStroke>, source: Uri, target: Uri) = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        applyInk(strokes.filter { it !in applied })
        val cr = context.contentResolver
        if (target != source) {
            (cr.openFileDescriptor(target, "wt") ?: error("无法写入")).use { renderer.write(it, false) }
            withContext(Dispatchers.Main) { rotationDirty = false }
            return@withContext
        }
        // Probe write access before anything irreversible.
        (cr.openFileDescriptor(target, "rw") ?: error("无法写入")).close()
        val tmp = File(context.cacheDir, "save.pdf")
        ParcelFileDescriptor.open(
            tmp,
            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
        ).use { renderer.write(it, false) }
        runCatching { renderer.close() }
        runCatching { pfd.close() }
        try {
            (cr.openOutputStream(target, "wt") ?: error("无法写入")).use { out ->
                tmp.inputStream().use { it.copyTo(out, 1 shl 16) }
            }
        } catch (e: Exception) {
            // Keep working from the saved copy; the original may be incomplete now.
            pfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = openRenderer(pfd, password)
            fileUri = Uri.fromFile(tmp)
            workFile?.delete()
            workFile = null
            rotationsRead = false
            throw e
        }
        pfd = seekablePfd(context, target)
        renderer = openRenderer(pfd, password)
        fileUri = target
        rotationsRead = false
        applied.clear()
        tmp.delete()
        workFile?.delete()
        workFile = null
        withContext(Dispatchers.Main) { rotationDirty = false }
    }

    /**
     * Turns pages ([deltas]: page → degrees, multiples of 90). The open document (with any markup
     * already in it) is written out, /Rotate is set on the pages as an incremental update, and the
     * renderer reopens on that copy; the original file changes at the next save.
     */
    suspend fun rotate(context: Context, deltas: Map<Int, Int>) = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        val src = File(context.cacheDir, "rotate-src.pdf")
        ParcelFileDescriptor.open(
            src,
            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
        ).use { renderer.write(it, false) }
        val bytes = try { PdfRotate.rotate(src.readBytes(), deltas) } finally { src.delete() }
        val f = File(context.cacheDir, "work-${++workSeq}.pdf")
        f.writeBytes(bytes)
        val nextPfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        val next = try {
            openRenderer(nextPfd, password)
        } catch (e: Exception) {
            runCatching { nextPfd.close() }
            f.delete()
            throw e
        }
        runCatching { renderer.close() }
        runCatching { pfd.close() }
        pfd = nextPfd
        renderer = next
        rotationsRead = false
        workFile?.delete()
        workFile = f
        withContext(Dispatchers.Main) { rotationDirty = true }
    }

    /** Puts strokes taken out by [takeInk] back into the open document, without writing the file. */
    suspend fun putBackInk(strokes: List<InkStroke>) = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        applyInk(strokes.filter { it !in applied })
    }

    /**
     * Takes this app's markup (stamps made only of stroked paths) off [index] in the open document
     * and returns it as strokes, so it can be edited; the file itself is untouched until a save.
     */
    @SuppressLint("NewApi")
    suspend fun takeInk(index: Int): List<InkStroke> = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        renderer.openPage(index).use { page ->
            val out = ArrayList<InkStroke>()
            val remove = ArrayList<Int>()
            for (pair in page.pageAnnotations) {
                val a = pair.second as? StampAnnotation ?: continue
                val objs = a.objects
                if (objs.isEmpty() || objs.any { it !is PdfPagePathObject }) continue
                val shift = rotationShift(index, page)
                val strokes = objs.mapNotNull { toStroke(index, it as PdfPagePathObject, shift) }
                if (strokes.size != objs.size) continue
                out += strokes
                remove += pair.first
            }
            remove.sortedDescending().forEach { page.removePageAnnotation(it) }
            out
        }
    }

    /**
     * On a turned page the platform maps path points with the page's rotation but rebuilds the
     * object matrix as if the page were upright, so our 1/100 matrix comes out shifted by a
     * constant. Writing shifts the points by this much (display space, points) to cancel it; reading
     * back sees the same amount added. Null for an upright page.
     */
    private fun rotationShift(index: Int, page: PdfRenderer.Page): Pair<Float, Float>? {
        val rot = rotationOf(index)
        if (rot == 0) return null
        val wd = page.width.toFloat()
        val hd = page.height.toFloat()
        val wu = if (rot == 90 || rot == 270) hd else wd
        val hu = if (rot == 90 || rot == 270) wd else hd
        // display → PDF user space: u = L·d + t (L is its own inverse for these four)
        val (l, t) = when (rot) {
            90 -> floatArrayOf(0f, 1f, 1f, 0f) to floatArrayOf(0f, 0f)
            180 -> floatArrayOf(-1f, 0f, 0f, 1f) to floatArrayOf(wu, 0f)
            else -> floatArrayOf(0f, -1f, -1f, 0f) to floatArrayOf(wu, hu)
        }
        val k = 1f - 1f / PRECISION
        val dx = k * t[0]
        val dy = k * (t[1] - hd)
        return (l[0] * dx + l[1] * dy) to (l[2] * dx + l[3] * dy)
    }

    @SuppressLint("NewApi")
    private fun toStroke(page: Int, o: PdfPagePathObject, shift: Pair<Float, Float>?): InkStroke? {
        val path = o.toPath()
        // Our paths are stored 100× with a 1/100 object matrix; apply the matrix when the raw path
        // is clearly in that enlarged space (older saves and other tools' stamps have none).
        var k = 1f
        val raw = RectF().also { path.computeBounds(it, true) }
        val m = o.matrix?.let { v ->
            when (v.size) {
                9 -> Matrix().apply { setValues(v) }
                6 -> Matrix().apply { setValues(floatArrayOf(v[0], v[2], v[4], v[1], v[3], v[5], 0f, 0f, 1f)) }
                else -> null
            }
        }
        val extent = maxOf(maxOf(kotlin.math.abs(raw.left), kotlin.math.abs(raw.right)), maxOf(kotlin.math.abs(raw.top), kotlin.math.abs(raw.bottom)))
        if (m != null && !m.isIdentity && extent > 3000f) {
            path.transform(m)
            shift?.let { (qx, qy) -> path.offset(-qx, -qy) }
            val vals = FloatArray(9).also { m.getValues(it) }
            k = kotlin.math.sqrt(kotlin.math.abs(vals[Matrix.MSCALE_X] * vals[Matrix.MSCALE_Y]))
        } else if (extent > 3000f) {
            path.transform(Matrix().apply { setScale(1f / PRECISION, 1f / PRECISION) })
            k = 1f / PRECISION
        }
        if (o.renderMode == PdfPagePathObject.RENDER_MODE_FILL) {
            // text outlines: kept as one piece
            return InkStroke(page, InkTool.Pen, o.fillColor or (0xFF shl 24), 0f, FloatArray(0), shape = path, fill = true)
        }
        if (o.renderMode != PdfPagePathObject.RENDER_MODE_STROKE) return null
        val approx = path.approximate(0.25f) // [fraction, x, y] triples
        if (approx.size < 3) return null
        val pts = FloatArray(approx.size / 3 * 2)
        for (k in 0 until approx.size / 3) {
            pts[k * 2] = approx[k * 3 + 1]
            pts[k * 2 + 1] = approx[k * 3 + 2]
        }
        val color = o.strokeColor
        val w = o.strokeWidth * k
        val alpha = color ushr 24
        val tool = when {
            alpha < 200 -> InkTool.Highlighter
            w <= 1.7f -> InkTool.Fineliner
            else -> InkTool.Pen
        }
        // already finely flattened: draw as straight segments (keeps shape corners sharp)
        return InkStroke(page, tool, color or (0xFF shl 24), w, pts, smooth = false)
    }

    @SuppressLint("NewApi")
    private fun applyInk(strokes: List<InkStroke>) {
        for ((index, list) in strokes.groupBy { it.page }) {
            renderer.openPage(index).use { page ->
                val toPdf = Matrix()
                if (INK_FLIP_Y) {
                    toPdf.setScale(1f, -1f)
                    toPdf.postTranslate(0f, page.height.toFloat())
                }
                // Path coordinates get rounded to whole units on the way into the page, which turns
                // curves into staircases: write them 100× larger and scale back with the object matrix.
                val up = Matrix(toPdf).apply { postScale(PRECISION, PRECISION) }
                // On a turned page the platform maps the path points with the page's rotation but
                // rebuilds the object matrix as if the page were upright, which shifts our 1/100
                // matrix by a constant. Shift the points the other way (display space, points).
                rotationShift(index, page)?.let { (qx, qy) -> up.preTranslate(qx, qy) }
                val down = Matrix().apply { setScale(1f / PRECISION, 1f / PRECISION) }
                for (s in list) {
                    val path = android.graphics.Path(s.path).apply { transform(up) }
                    val obj = PdfPagePathObject(path).apply {
                        if (s.fill) {
                            setFillColor(s.argb)
                            setRenderMode(PdfPagePathObject.RENDER_MODE_FILL)
                        } else {
                            setStrokeColor(s.argb)
                            setStrokeWidth(s.width * PRECISION)
                            setRenderMode(PdfPagePathObject.RENDER_MODE_STROKE)
                        }
                        setMatrix(down)
                    }
                    val b = RectF(s.bounds).also { toPdf.mapRect(it) }
                    page.addPageAnnotation(StampAnnotation(b).apply { addObject(obj) })
                    applied += s
                }
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        executor.execute {
            runCatching { renderer.close() }
            runCatching { pfd.close() }
            workFile?.delete()
        }
        executor.shutdown()
    }

    companion object {
        /** Display rendering with annotations drawn (ours and other apps' highlights, notes, stamps). */
        private val RENDER_PARAMS: RenderParams = RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY)
            .setRenderFlags(
                RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS or RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS or
                    RenderParams.FLAG_RENDER_STAMP_ANNOTATIONS or RenderParams.FLAG_RENDER_FREETEXT_ANNOTATIONS,
            )
            .build()

        suspend fun open(context: Context, uri: Uri, password: String?): PdfDoc =
            withContext(Dispatchers.IO) {
                val pfd = seekablePfd(context, uri)
                // before the renderer takes the descriptor over
                val hasEncrypt = hasEncryptDict(pfd)
                val renderer = try {
                    openRenderer(pfd, password)
                } catch (e: Exception) {
                    runCatching { pfd.close() }
                    throw e
                }
                PdfDoc(pfd, renderer, password, context.applicationContext, uri, password != null || hasEncrypt)
            }

        /** Page annotations take top-left page coordinates (verified on API 37); kept for clarity. */
        private const val INK_FLIP_Y = false

        /** Path coordinates are written this many times larger (see applyInk). */
        private const val PRECISION = 100f

        private fun seekablePfd(context: Context, uri: Uri): ParcelFileDescriptor {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: error("无法打开文件")
            if (isSeekable(pfd)) return pfd
            // Some providers hand out pipes; PdfRenderer needs a seekable file.
            runCatching { pfd.close() }
            val tmp = File(context.cacheDir, "stream.pdf")
            context.contentResolver.openInputStream(uri)!!.use { input ->
                tmp.outputStream().use { input.copyTo(it, 1 shl 16) }
            }
            return ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        private fun openRenderer(pfd: ParcelFileDescriptor, password: String?): PdfRenderer = try {
            if (password == null) PdfRenderer(pfd)
            else PdfRenderer(pfd, LoadParams.Builder().setPassword(password).build())
        } catch (e: SecurityException) {
            throw PasswordRequiredException()
        }

        /**
         * Looks for /Encrypt in the trailer without reading the file: the last trailer (or xref
         * stream dictionary) sits in the tail, a linearized file's first one in the head.
         */
        private fun hasEncryptDict(pfd: ParcelFileDescriptor): Boolean = runCatching {
            val fd = pfd.fileDescriptor
            val size = Os.fstat(fd).st_size
            fun chunk(offset: Long, n: Int): String {
                val buf = ByteArray(n)
                val got = Os.pread(fd, buf, 0, n, offset)
                return String(buf, 0, maxOf(got, 0), Charsets.ISO_8859_1)
            }
            val head = 4096
            val tail = 32768
            chunk(0, minOf(size, head.toLong()).toInt()).contains("/Encrypt") ||
                (size > head && chunk(maxOf(size - tail, 0), minOf(size, tail.toLong()).toInt()).contains("/Encrypt"))
        }.getOrDefault(false)

        private fun isSeekable(pfd: ParcelFileDescriptor): Boolean = try {
            Os.lseek(pfd.fileDescriptor, 0, OsConstants.SEEK_SET)
            true
        } catch (e: ErrnoException) {
            false
        }
    }
}
