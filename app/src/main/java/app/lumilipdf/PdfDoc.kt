package app.lumilipdf

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.RenderParams
import android.graphics.pdf.component.PdfPageImageObject
import android.graphics.pdf.component.PdfPageObject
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
import kotlin.math.abs
import kotlin.math.roundToInt
import java.io.File
import java.util.concurrent.Executors

class PasswordRequiredException : Exception()

/**
 * Thin wrapper over the platform [PdfRenderer] (system pdfium: nothing native ships in the APK).
 * PdfRenderer is not thread-safe and allows one open page at a time, so every call runs on a
 * single dedicated thread; each call opens and closes its page, so renders and searches interleave.
 */
class PdfDoc private constructor(
    @Volatile private var pfd: ParcelFileDescriptor,
    private var renderer: PdfRenderer,
    private val password: String?,
    private val appContext: Context,
    /** Where the open document's bytes are when no working copy is in use. */
    private var fileUri: Uri,
    /** The file carries an /Encrypt dictionary: an open password and/or permission restrictions. */
    val encrypted: Boolean,
    /** The file the document is (what [writeBack] writes into). */
    private val original: Uri,
    /** The app's copy of it the document was opened from, when one waited to be written back (see [WorkCopy]). */
    private var copyFile: File?,
    /**
     * The file as the edits started from it ([FileInfo.signature]): if it differs when the edits are
     * written back, it was changed elsewhere meanwhile. Null: not known.
     */
    @Volatile var baseSig: String?,
) : Closeable {

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pdf-render").apply { priority = Thread.NORM_PRIORITY + 1 }
    }
    private val dispatcher = executor.asCoroutineDispatcher()

    @Volatile
    private var closed = false

    /** Changes with the page edits ([arrange], undo, redo). */
    var pageCount by mutableIntStateOf(renderer.pageCount)
        private set

    /** Bumped whenever the document content changes (annotations written): pages must re-render. */
    var editGen by mutableIntStateOf(0)

    /** Times [editGen] went up for the look alone ([redrawLook]). */
    private var lookBumps = 0

    /**
     * [editGen] less its bumps for the look alone: the marks on the pages are as they were while
     * this stays ([drawnByUs] is of it). 深色背景 draws the pages anew, the marks the same.
     */
    val marksGen: Int get() = synchronized(this) { editGen - lookBumps }

    /** The pages drawn anew for how they look (深色背景), their marks unchanged ([marksGen] stays). */
    fun redrawLook() {
        synchronized(this) {
            lookBumps++
            editGen += 1
        }
    }

    /** The pages were edited since the last save: the open copy differs from the file (see [arrange]). */
    var pagesDirty by mutableStateOf(false)

    /**
     * Saved into the app's copy ([copyFile]), not written back into the file yet ([writeBack], when
     * the file is left). [waiting] is the same for the document's own thread.
     */
    var pendingBack by mutableStateOf(copyFile != null)
        private set
    @Volatile private var waiting = copyFile != null

    /**
     * The file the renderer reads ([fileBytes]) is the document as it is in memory, all of it:
     * a copy is then that file, not the document written out anew (a big file takes seconds; the
     * copy stays the same to the byte), see [writeCopy]. Set only where the renderer goes on with
     * a file the whole document was written into; anything put in or taken out clears it.
     */
    private var asFile = true
    /** Not [asFile] only for marks taken off ([takeInk]): put back unchanged, it is again. */
    private var onlyTaken = false

    /**
     * Per page {rotate, x0, y0} (see [PdfRotate.pageGeometry]) of the file the renderer reads; read
     * the first time markup is written or taken out, again after the file changes.
     */
    private var geometry: FloatArray? = null
    private var geometryRead = false

    /**
     * The file the renderer reads, for the Java readers ([PdfBytes]: read as it is looked at, a
     * few blocks in memory, however big the file). Each caller its own, closed when done. Read
     * through a duplicate of the renderer's own descriptor, not opened again by name: the very
     * file the renderer reads, even when another app has put a new one in its place meanwhile
     * (or it came as a stream, into a copy without a name, see seekablePfd). Read at given
     * places only, so the renderer's own reading is not disturbed.
     */
    private fun fileBytes(): PdfBytes {
        // The stream owns the duplicate: closing it closes its channel and the descriptor both.
        val s = ParcelFileDescriptor.AutoCloseInputStream(pfd.dup())
        return try {
            PdfBytes.open(s.channel, s)
        } catch (e: Throwable) {
            runCatching { s.close() }
            throw e
        }
    }

    // ---- stamps that draw text: never read through the platform ----

    /**
     * Per page: 0 no stamps, 1 stamps, 2 a stamp the platform cannot read (see [PdfRotate.stampKinds], [kindsOf]). The platform's annotation
     * reader takes the app down on such a stamp (inside the platform, nothing to catch), so those
     * pages' annotations are never read: their stamps stay as they are, shown, not editable.
     */
    @Volatile private var textStamps: IntArray? = null
    /** [textStamps] is known for the file as it is now. */
    @Volatile private var stampsKnown = false
    /** A page was shown before that (as it is, stamps drawn by the renderer): shown again once known. */
    @Volatile private var shownUnknown = false
    private var stampsChecking = false
    private var fileVersion = 0
    private val stampsLock = Any()

    /** The file changed (saved, a page edit): its stamps are looked at again. */
    private fun stampsUnknown() = synchronized(stampsLock) {
        fileVersion++
        stampsKnown = false
        stampsChecking = false
    }

    /**
     * The renderer reads another file now that differs from the one before only by our own
     * stamps on [pages] (put in, finished by [PdfStampFix]): the kinds stay as they were, ours
     * readable there (1). Not looked at again: that takes a while for a big file, and meanwhile
     * the engine would draw our markup through 深色背景's filter ([paramsFor], kinds unknown).
     */
    private fun stampsKept(pages: Collection<Int>) = synchronized(stampsLock) {
        val t = textStamps
        if (!stampsKnown || t == null) return@synchronized stampsUnknown()
        fileVersion++ // a check still running is of the file before
        stampsChecking = false
        textStamps = t.copyOf().also { n -> for (i in pages) if (i in n.indices && n[i] == 0) n[i] = 1 }
    }

    /** Looks at the file's stamps in the background (a big file takes a while: pages show meanwhile). */
    private fun checkStampsLater() {
        val v = synchronized(stampsLock) {
            if (stampsKnown || stampsChecking) return
            stampsChecking = true
            fileVersion
        }
        val src = workFile
        val at = fileUri
        Thread({
            val res = runCatching {
                if (src != workFile || at != fileUri) null else fileBytes().use { kindsOf(it) }
            }.onFailure { android.util.Log.w("LumiliPDF", "stamp kinds", it) }
            val r = res.getOrNull()
            val redraw = synchronized(stampsLock) {
                if (v != fileVersion || closed) return@Thread
                if (outOfMemory(res)) {
                    // not known yet: looked at again when a page is drawn
                    stampsChecking = false
                    return@Thread
                }
                textStamps = r
                stampsKnown = true
                stampsChecking = false
                // redrawn only if there is something of ours it could be
                (shownUnknown && (r == null || r.any { it != 0 })).also { shownUnknown = false }
            }
            // pages shown meanwhile: drawn again, our markup by the viewer now where it is ours
            if (redraw) android.os.Handler(android.os.Looper.getMainLooper()).post { if (!closed) editGen += 1 }
        }, "pdf-stamps").start()
    }

    /**
     * [PdfRotate.stampKinds] of the document in [bytes]. An encrypted file's stamps are looked
     * at decrypted ([PdfDecryptor]); if it cannot be decrypted, no stamp of it is read.
     */
    private fun kindsOf(bytes: PdfBytes): IntArray? {
        val r = PdfRotate.stampKinds(bytes) ?: return null
        if (!encrypted || r.all { it == 0 }) return r
        val again = runCatching { plainOf(bytes).use { PdfRotate.stampKinds(it) } }
            .onFailure { android.util.Log.w("LumiliPDF", "stamps of an encrypted file", it) }.getOrNull()
        val out = if (again != null && again.size == r.size) again else IntArray(r.size) { if (r[it] != 0) 2 else 0 }
        android.util.Log.i("LumiliPDF", "stamps of an encrypted file: ${again?.contentToString()} -> ${out.contentToString()}")
        return out
    }

    /**
     * [bytes] (the open document, or a file written from it, still encrypted if it is) as the
     * Java readers and updaters take it, to close when done: decrypted when [locked]
     * ([PdfDecryptor], into a file of its own), else [bytes] itself (closing it twice is fine).
     */
    private fun plainOf(bytes: PdfBytes, locked: Boolean = encrypted): PdfBytes {
        if (!locked) return bytes
        val f = cacheFile(appContext, "plain")
        try {
            val did = f.outputStream().buffered().use { PdfDecryptor.decrypt(bytes, password, it) }
            if (!did) return bytes
            return PdfBytes.open(f)
        } finally {
            f.delete() // read while open; gone when closed
        }
    }

    /** [plainOf] the file the renderer reads. */
    private fun plainFileBytes(): PdfBytes {
        val b = fileBytes()
        if (!encrypted) return b
        val p = try { plainOf(b) } catch (e: Throwable) { b.close(); throw e }
        if (p !== b) b.close()
        return p
    }

    /** An update worked out on [plain] ([plainOf] [bytes]), to append to [bytes] itself: encrypted as it is when [locked]. */
    private fun tailFor(bytes: PdfBytes, plain: PdfBytes, tail: ByteArray, locked: Boolean): ByteArray =
        if (!locked || tail.isEmpty()) tail else PdfDecryptor.encryptUpdate(bytes, plain, tail, password)

    /** Tries since the file last changed that ran out of memory: after a few, the kinds stay unknown. */
    private var memoryTries = 0
    private var memoryTriesAt = -1

    /** [res] failed for want of memory, and trying again may still do (the file as it is now). */
    private fun outOfMemory(res: Result<*>): Boolean = synchronized(stampsLock) {
        if (res.exceptionOrNull() !is OutOfMemoryError) return@synchronized false
        if (memoryTriesAt != fileVersion) { memoryTriesAt = fileVersion; memoryTries = 0 }
        ++memoryTries <= 3
    }

    /** Page [index]'s annotations may be read through the platform (worked out here if not known yet). */
    private fun annotationsReadable(index: Int): Boolean {
        if (!stampsKnown) {
            val res = runCatching { fileBytes().use { kindsOf(it) } }
                .onFailure { android.util.Log.w("LumiliPDF", "stamp kinds", it) }
            // out of memory just then (the check of the file as it was still holds that): none read now, looked at again later
            if (outOfMemory(res)) return false
            val r = res.getOrNull()
            synchronized(stampsLock) {
                fileVersion++ // a check still running is for nothing now
                textStamps = r
                stampsKnown = true
                stampsChecking = false
            }
        }
        // unknown (the file could not be read that way, or not in the memory there is): none is
        // read, a page with another app's text stamp would take the app down
        val t = textStamps ?: return false
        return index !in t.indices || t[index] != 2
    }

    private fun geometryOf(index: Int): FloatArray {
        if (!geometryRead) {
            val r = runCatching { readFrom?.let { PdfRotate.pageGeometry(it) } ?: plainFileBytes().use { PdfRotate.pageGeometry(it) } }
                .onFailure { android.util.Log.w("LumiliPDF", "page geometry", it) }
            geometry = r.getOrNull()
            // out of memory just then (another big read at the same time): tried again next time
            geometryRead = r.exceptionOrNull() !is OutOfMemoryError
        }
        val g = geometry
        return if (g != null && index * 3 + 2 < g.size) floatArrayOf(g[index * 3], g[index * 3 + 1], g[index * 3 + 2])
        else floatArrayOf(0f, 0f, 0f)
    }

    /** Working copy in the cache that the renderer reads after a page edit (until the next save). */
    private var workFile: File? = null

    /** The file of ours the renderer reads (null: the file itself, as it was opened). */
    private var reading: File? = copyFile

    /** Strokes already added to the open document (so a retried save never adds them twice). */
    private val applied = HashSet<InkStroke>()

    /**
     * What the open document differs from the file the renderer reads by, so it can be written as
     * that file with an update appended ([inkUpdate]) instead of all of it by the engine: per page
     * written on since the renderer read its file, the kinds of the annotations the file has there
     * ([Shadow.types]), and what the page's annotation list is now, in the engine's order: an
     * entry of the file's list (its index) or a stamp of ours put there (the marks it holds). Only
     * [applyInk] and [takeInk] change the open document; every other change goes through a file
     * the renderer then reads ([readingAnew]).
     *
     * The platform's numbers for annotations are no positions (PdfPageComponentsIdManager): it
     * numbers them as it first lists them, only kinds it reads, never again after one is taken
     * away, and a new one gets a number of its own. So they are not used for where one is: the
     * platform lists a page's annotations in its order, which [listedAt] matches to the list here,
     * and a new one always goes at the end.
     */
    private val shadow = HashMap<Int, Shadow>()

    /**
     * A page in [shadow]: the file's annotations there by kind (/Subtype), the list now, and our
     * stamps of the file taken off it for the markup ([takeInk]): put back unchanged, the file's
     * own stays (see [keptIn]) instead of the engine writing it again (a photo each time, say).
     */
    private class Shadow(val types: Array<String?>, val list: MutableList<Any>) {
        val taken = ArrayList<Taken>()
        /** The kind of entry [i] of [list]: ours are stamps. */
        fun typeAt(i: Int): String? = when (val e = list[i]) { is Int -> types[e]; else -> "/Stamp" }
    }

    /** One of our stamps taken off a page: entry [entry] of the file's list, read as [marks], unlocked or not. */
    private class Taken(val entry: Int, val marks: List<InkStroke>, val free: Boolean) {
        var used = false
    }

    /** [marks] are exactly [t.marks]: the same strokes (not copies: any change makes new ones), as many. */
    private fun sameMarks(t: Taken, marks: List<InkStroke>) =
        t.marks.size == marks.size && marks.all { m -> t.marks.any { it === m } }

    /** A copy made again ([ghostsOf]) where [t] holds the one it was: the same kind of mark in the same place. */
    private fun sameCopy(t: Taken, m: InkStroke): Boolean {
        val o = t.marks.singleOrNull() ?: return false
        if (o.tool != m.tool || o.color != m.color || o.fill != m.fill || (o.image == null) != (m.image == null) ||
            o.text != null || m.text != null || abs(o.width - m.width) > 0.05f) return false
        val a = o.bounds
        val b = m.bounds
        val d = 0.5f
        return abs(a.left - b.left) <= d && abs(a.top - b.top) <= d && abs(a.right - b.right) <= d && abs(a.bottom - b.bottom) <= d
    }

    /**
     * Where in [sh] each of [listed] is (the platform's annotations of the page, as it lists them:
     * in the page's order, kinds it does not read left out), or null when they cannot be matched
     * so: of each kind listed, the page must have as many as are listed.
     */
    @SuppressLint("NewApi")
    private fun listedAt(sh: Shadow, listed: List<android.graphics.pdf.component.PdfAnnotation>): IntArray? {
        fun kind(a: Any) = "/" + a.javaClass.simpleName.removeSuffix("Annotation")
        val kinds = listed.map { kind(it) }
        for (k in kinds.toSet()) if ((0 until sh.list.size).count { sh.typeAt(it) == k } != kinds.count { it == k }) return null
        val out = IntArray(kinds.size)
        var at = 0
        for ((j, k) in kinds.withIndex()) {
            while (at < sh.list.size && sh.typeAt(at) != k) at++
            if (at == sh.list.size) return null
            out[j] = at++
        }
        return out
    }
    /** [shadow] could not be kept (the file not readable so): the document is written whole. */
    private var shadowLost = false

    /** Page [index]'s list in [shadow], begun as the file has it. Called before the page changes. */
    private fun shadowOf(index: Int): Shadow? {
        if (shadowLost) return null
        shadow[index]?.let { return it }
        val t = runCatching { fileBytes().use { PdfAppend.annotTypes(it, index) } }
            .onFailure { android.util.Log.w("LumiliPDF", "annotations of p$index", it) }.getOrNull()
        if (t == null) { shadowLost = true; return null }
        return Shadow(t, MutableList<Any>(t.size) { it }).also { shadow[index] = it }
    }

    /** The renderer reads a new file, which is the open document as it is. */
    private fun readingAnew() {
        shadow.clear()
        shadowLost = false
    }

    /**
     * What appended to the file the renderer reads makes it the open document ([shadow]): our
     * stamps put in are written by the engine into a blank page like theirs ([madePage]) and
     * taken from there ([PdfAppend.graft]), the file's own annotations stay as they are. Empty
     * when nothing differs; null when it cannot be told (the document is written whole then).
     */
    private fun inkUpdate(): ByteArray? {
        if (encrypted || shadowLost) return null
        val todo = shadow.entries.filter { (_, v) -> v.list.size != v.types.size || v.list.withIndex().any { (i, e) -> e != i } }
            .sortedBy { it.key }
        if (todo.isEmpty()) return ByteArray(0)
        // the list here against the engine's, where the platform may read the page
        for ((index, v) in todo) {
            if (!annotationsReadable(index)) continue
            val listed = renderer.openPage(index).use { page -> page.pageAnnotations.map { it.second } }
            if (listedAt(v, listed) == null) {
                android.util.Log.w("LumiliPDF", "shadow lost: p$index lists ${listed.size}, the list ${v.list.size}")
                shadowLost = true
                return null
            }
        }
        val made = ArrayList<File>()
        try {
            return fileBytes().use { src ->
                val pages = IntArray(todo.size) { todo[it].key }
                val orders = ArrayList<IntArray>()
                val frees = ArrayList<BooleanArray>()
                val bytes = ArrayList<PdfBytes?>()
                try {
                    for ((index, v) in todo) {
                        val groups = ArrayList<List<InkStroke>>()
                        orders += v.list.map { e ->
                            if (e is Int) e else { groups += (e as List<*>).filterIsInstance<InkStroke>(); -groups.size }
                        }.toIntArray()
                        frees += BooleanArray(groups.size) { j -> groups[j].isNotEmpty() && groups[j].all { it.free } }
                        bytes += if (groups.isEmpty()) null else madePage(src, index, groups).let { f -> made += f; PdfBytes.open(f) }
                    }
                    PdfAppend.graft(src, pages, orders.toTypedArray(), bytes.toTypedArray(), frees.toTypedArray())
                        .also { android.util.Log.i("LumiliPDF", "ink update: pages ${pages.joinToString()}, ${it.size} bytes") }
                } finally {
                    bytes.forEach { b -> b?.let { runCatching { it.close() } } }
                }
            }
        } finally {
            made.forEach { it.delete() }
        }
    }

    /**
     * Page [index] of [src] blank (same boxes and turn, see [PdfOthers.pageFile]) with [groups]
     * put on it as the open document has them ([stampsOnto], one stamp each), written by the
     * engine and finished ([fixStamps]): a small file, however big [src] is.
     */
    @SuppressLint("NewApi")
    private fun madePage(src: PdfBytes, index: Int, groups: List<List<InkStroke>>): File {
        val blank = cacheFile(appContext, "blank")
        val out = cacheFile(appContext, "made")
        try {
            blank.outputStream().buffered().use { PdfOthers.pageFile(src, index, IntArray(0), false, it) }
            val fd = ParcelFileDescriptor.open(blank, ParcelFileDescriptor.MODE_READ_ONLY)
            val r = try {
                openRenderer(fd, null)
            } catch (e: Exception) {
                runCatching { fd.close() }
                throw e
            }
            try {
                if (r.pageCount != 1) error("blank page not one page")
                r.openPage(0).use { page ->
                    var n = 0
                    for (g in groups) stampsOnto(page, index, g) { _, _ -> n++ }
                    if (n != groups.size) error("stamps made: $n of ${groups.size}")
                }
                ParcelFileDescriptor.open(out, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE)
                    .use { r.write(it, false) }
            } finally {
                runCatching { r.close() }
                runCatching { fd.close() }
            }
            fixStamps(out)
            return out
        } catch (e: Throwable) {
            out.delete()
            throw e
        } finally {
            blank.delete()
        }
    }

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

    /**
     * Pages whose own colours are already dark (a copy saved with 深色背景, dark slides): 深色背景
     * shows them as they are instead of turning them light. Filled in as pages are rendered.
     */
    val darkPages = androidx.compose.runtime.mutableStateMapOf<Int, Boolean>()

    /** For every page, whether it is dark of itself (see [darkPages]). */
    suspend fun darkOfThemselves(): BooleanArray = withContext(dispatcher) { BooleanArray(pageCount) { isDarkPageNow(it) } }

    /** [isDarkPage] from inside the document's own thread. */
    private fun isDarkPageNow(index: Int): Boolean = darkPages[index] ?: renderer.openPage(index).use { page ->
        val w = 48
        val h = (w * page.height.toFloat() / page.width.coerceAtLeast(1)).toInt().coerceIn(8, 200)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        page.render(bmp, null, null, paramsFor(index, page))
        mostlyDark(bmp).also { bmp.recycle(); darkPages[index] = it }
    }

    /** Whether page [index] is dark of itself (see [darkPages]); renders a small picture if not known yet. */
    suspend fun isDarkPage(index: Int): Boolean = darkPages[index] ?: withPage(index) { page ->
        val w = 48
        val h = (w * page.height.toFloat() / page.width.coerceAtLeast(1)).toInt().coerceIn(8, 200)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        page.render(bmp, null, null, paramsFor(index, page))
        val d = mostlyDark(bmp)
        bmp.recycle()
        darkPages[index] = d
        d
    }

    /**
     * Renders the whole page scaled to the bitmap. [withInk]: our own markup too, where the viewer
     * would draw it itself (see [drawnByUs]): for a picture of the page. [dark]: as 深色背景 shows it.
     */
    suspend fun renderFull(index: Int, width: Int, height: Int, withInk: Boolean = false, dark: Boolean = false): Bitmap {
        // other apps' stamps out of the dark filter, as the viewer shows them (see [darkLayers])
        val apart = dark && withContext(dispatcher) { !closed && prepareApart(index, now = withInk) }
        return withPage(index) { page -> renderFullNow(page, index, width, height, withInk, dark, apart) }
    }

    private fun renderFullNow(page: PdfRenderer.Page, index: Int, width: Int, height: Int, withInk: Boolean, dark: Boolean, apart0: Boolean): Bitmap {
        var bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        // a picture of the page (thumbnails, 管理页面): the stamps looked at now, not later, or our
        // markup would be drawn by the renderer and go through the dark filter with the page
        val params0 = paramsFor(index, page, now = withInk)
        val apart = apart0 && params0 !== NO_STAMPS
        val params = if (apart) NO_STAMPS else params0
        page.render(bmp, null, null, params)
        val darkOfItself = mostlyDark(bmp)
        darkPages[index] = darkOfItself
        if (dark && !darkOfItself) {
            // as the viewer shows it: the page through DarkMatrix, the markup in its own colours
            val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val paint = android.graphics.Paint().apply {
                colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix(DarkMatrix))
            }
            android.graphics.Canvas(out).drawBitmap(bmp, 0f, 0f, paint)
            bmp.recycle()
            bmp = out
        }
        if (apart) stampLayer(index, width, height, null)?.let { layer ->
            android.graphics.Canvas(bmp).drawBitmap(layer, 0f, 0f, null)
            layer.recycle()
        }
        // only when the stamps were left out of the render (else they are in the picture already)
        val ours = if (params0 === NO_STAMPS) drawnByUs[index]?.second.orEmpty() else emptyList()
        if (withInk && ours.isNotEmpty()) {
            val c = android.graphics.Canvas(bmp)
            c.scale(width.toFloat() / page.width, height.toFloat() / page.height)
            val painter = InkPainter()
            for (st in ours) painter.draw(c, st, dark = dark)
        }
        return bmp
    }

    /**
     * The page for the viewer, and its stamps on a clear layer of their own when they are kept out
     * of 深色背景's filter ([darkLayers]): the page then is rendered without them.
     */
    suspend fun renderLayered(index: Int, width: Int, height: Int): Layered = layered(index, width, height, null)

    /** [renderRegion] the same way ([renderLayered]). */
    suspend fun renderRegionLayered(index: Int, width: Int, height: Int, matrix: Matrix): Pair<Bitmap, Bitmap?> =
        layered(index, width, height, matrix).let { it.page to it.stamps }

    /**
     * The page, its stamps on a layer of their own, and whether the page leaves them out. In 浅色
     * the page has them in, and a whole page's layer comes along all the same where that is cheap
     * (the file itself cut, [layersCheap]): the viewer keeps it for when 深色背景 comes on, to
     * cover the stamps the filter turns until the page is drawn anew.
     */
    private suspend fun layered(index: Int, width: Int, height: Int, matrix: Matrix?): Layered {
        val dark = darkLayers
        val apart = withContext(dispatcher) {
            !closed && (dark || (matrix == null && layersCheap())) && prepareApart(index, now = false)
        }
        return withPage(index) { page ->
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            val marks = marksGen
            val params0 = paramsFor(index, page, gen = marks)
            val split = apart && params0 !== NO_STAMPS
            page.render(bmp, null, matrix, if (split && dark) NO_STAMPS else params0)
            if (matrix == null) darkPages[index] = mostlyDark(bmp)
            Layered(bmp, if (split) stampLayer(index, width, height, matrix) else null, split && dark, dark, marks)
        }
    }

    /**
     * [renderLayered]'s page; its stamps on a layer of their own (or null); whether the page leaves
     * them out; whether it was drawn for 深色背景 (which may have been switched since); the
     * [marksGen] it was drawn at (our markup the viewer draws on it: [drawnByUs] while of that).
     */
    data class Layered(val page: Bitmap, val stamps: Bitmap?, val apart: Boolean, val dark: Boolean, val marks: Int)

    /** A page's stamp layer can be had without writing the document out ([sourceForLayers]). */
    private fun layersCheap() = layerSource?.first == stampsGen || (asFile && !encrypted)

    // ---- 深色背景: other apps' stamps out of the page's filter ----

    /**
     * 深色背景 is on (set by the viewer): a page whose stamps the engine draws (another app's among
     * them) is rendered without them, and they come on a layer of their own that the viewer does
     * not put through the dark filter, so they keep their colours, as our markup does, and as they
     * look when taken up ([liftOthers]). A picture of the page in 深色背景 ([renderFull] dark) the same.
     */
    @Volatile var darkLayers = false

    /**
     * Changes whenever the open document's annotations may have (marks put in or taken out, the
     * renderer reading another file): the stamp layers ([layers]) are cut anew only then, not at
     * every redraw ([editGen] also changes with 深色背景, a page looked at again …). The
     * document is written out whole for them only while it differs from the file, or is encrypted.
     */
    @Volatile private var stampsGen = 0

    /** [stampsGen], for the viewer: a stamp layer it keeps is of the stamps as they are while this stays. */
    val stampsVersion: Int get() = stampsGen

    /**
     * Page [index]'s stamps are drawn apart now: the engine draws them (the page is not ours
     * alone, see [drawnByUs]) and the stamp layer can be had. Before the page is opened to render:
     * the layer is cut from the open document.
     */
    @SuppressLint("NewApi")
    private fun prepareApart(index: Int, now: Boolean): Boolean {
        if (index !in 0 until renderer.pageCount) return false
        val params = renderer.openPage(index).use { paramsFor(index, it, now) }
        if (params === NO_STAMPS || !stampsKnown) return false
        val t = textStamps ?: return false
        if (index !in t.indices || t[index] == 0) return false
        return layerRenderer(index) != null
    }

    /**
     * Where the stamp layers are cut from ([PdfOthers.pageFile]), with the [stampsGen] it is of:
     * the file the renderer reads when that is the document and not encrypted (nothing written);
     * else the document written out (decrypted) once, open until the stamps change.
     */
    private var layerSource: Pair<Int, PdfBytes>? = null

    /** Per page: its stamps alone, a file of one page ([PdfOthers.pageFile]), with the [stampsGen] it is of. The last few looked at. */
    private val layers = object : LinkedHashMap<Int, Triple<Int, ParcelFileDescriptor, PdfRenderer>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Triple<Int, ParcelFileDescriptor, PdfRenderer>>): Boolean {
            if (size <= 12) return false
            closeLayer(eldest.value)
            return true
        }
    }

    /** Pages whose layer could not be had, with the [stampsGen] then: not tried again until it changes. */
    private val layersFailed = HashMap<Int, Int>()

    /**
     * Page [index]'s stamp layer, drawn from a file of that page alone: a few KB to MB however
     * big the document (it used to be a copy of all of it, the pages' own content taken out).
     */
    @SuppressLint("NewApi")
    private fun layerRenderer(index: Int): PdfRenderer? {
        val g = stampsGen
        layers[index]?.let {
            if (it.first == g) return it.third
            layers.remove(index)
            closeLayer(it)
        }
        if (layersFailed[index] == g) return null
        val f = cacheFile(appContext, "stamps")
        try {
            f.outputStream().buffered().use { PdfOthers.pageFile(sourceForLayers(g), index, null, false, it) }
            val fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
            val r = try {
                openRenderer(fd, null)
            } catch (e: Exception) {
                runCatching { fd.close() }
                throw e
            }
            layers[index] = Triple(g, fd, r)
            return r
        } catch (e: Throwable) {
            if (e !is Exception && e !is OutOfMemoryError) throw e
            layersFailed[index] = g
            android.util.Log.w("LumiliPDF", "stamp layer p$index", e)
            return null
        } finally {
            f.delete() // read through the descriptor while open
        }
    }

    private fun sourceForLayers(g: Int): PdfBytes {
        layerSource?.let { if (it.first == g) return it.second }
        layerSource?.second?.let { runCatching { it.close() } }
        layerSource = null
        val src = if (asFile && !encrypted) fileBytes() else {
            val f = cacheFile(appContext, "stamps")
            try {
                // (the file itself, decrypted, when that is the document)
                val tail = if (asFile) null else runCatching { inkUpdate() }.onFailure { android.util.Log.w("LumiliPDF", "ink update", it) }.getOrNull()
                val b = if (asFile) fileBytes() else if (tail != null) PdfBytes.joined(fileBytes(), tail) else { writeDocTo(f); PdfBytes.open(f) }
                val p = try { plainOf(b) } catch (e: Throwable) { b.close(); throw e }
                if (p !== b) b.close()
                p
            } finally {
                f.delete() // read while open; gone when closed
            }
        }
        layerSource = g to src
        return src
    }

    private fun closeLayer(l: Triple<Int, ParcelFileDescriptor, PdfRenderer>) {
        runCatching { l.third.close() }
        runCatching { l.second.close() }
    }

    private fun dropLayers() {
        layers.values.forEach { closeLayer(it) }
        layers.clear()
        layerSource?.second?.let { runCatching { it.close() } }
        layerSource = null
    }

    /** Page [index]'s stamps alone on a clear bitmap ([matrix]: page points to pixels; null: the page fills it). */
    @SuppressLint("NewApi")
    private fun stampLayer(index: Int, width: Int, height: Int, matrix: Matrix?): Bitmap? {
        val l = layers[index]?.takeIf { it.first == stampsGen } ?: return null
        return runCatching {
            l.third.openPage(0).use { p ->
                val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                p.render(b, null, matrix, STAMPS_ONLY)
                premultiplied(b)
            }
        }.onFailure { android.util.Log.w("LumiliPDF", "stamp layer p$index", it) }.getOrNull()
    }

    /** Renders a region: [matrix] maps page points to bitmap pixels. */
    suspend fun renderRegion(index: Int, width: Int, height: Int, matrix: Matrix): Bitmap =
        withPage(index) { page ->
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            page.render(bmp, null, matrix, paramsFor(index, page))
            bmp
        }

    /**
     * Our own markup that the viewer draws itself on a page, with the generation it goes with
     * ([marksGen] when the page was looked at: not [editGen], which 深色背景 bumps too, the marks
     * the same; the viewer would leave them off the page it shows until the page is drawn anew).
     * A highlighter has to blend under the text (multiply), which the renderer cannot do with our stamps: it paints them over the text; and
     * in dark mode the page is shown through an inverting filter, which ink must not go through
     * (it keeps the colour it was given). So a page with our markup is rendered without stamps, and
     * the markup is drawn by the viewer, as in markup mode. Not when the page also has stamps from
     * other apps (they would go missing): those pages render as they are.
     */
    val drawnByUs = java.util.concurrent.ConcurrentHashMap<Int, Pair<Int, List<InkStroke>>>()

    @SuppressLint("NewApi")
    private fun paramsFor(index: Int, page: PdfRenderer.Page, now: Boolean = false, gen: Int = marksGen): RenderParams {
        val known = drawnByUs[index]
        val list = if (known != null && known.first == gen) known.second else {
            if (!stampsKnown && !now) {
                // not known yet whether its stamps may be read: as it is for now (see checkStampsLater)
                shownUnknown = true
                checkStampsLater()
                return RENDER_PARAMS
            }
            val found = runCatching { ourInk(index, page) }.getOrNull().orEmpty()
            drawnByUs[index] = gen to found
            found
        }
        return if (list.isEmpty()) RENDER_PARAMS else NO_STAMPS
    }

    /** All of this app's markup on [page] as strokes, without taking it off; null if other stamps are there too. */
    @SuppressLint("NewApi")
    private fun ourInk(index: Int, page: PdfRenderer.Page): List<InkStroke>? {
        if (!annotationsReadable(index)) return null
        val out = ArrayList<InkStroke>()
        for (pair in page.pageAnnotations) {
            val a = pair.second as? StampAnnotation ?: continue
            out += stampStrokes(index, page, a) ?: return null
        }
        return out
    }

    /** Text recognised on pages without a text layer (see [Ocr]); replaced as a whole when it grows. */
    @Volatile
    var ocr: Map<Int, OcrPage> = emptyMap()

    /**
     * What the text marks on the pages say (TextBook's JSON: the file holds only their outlines),
     * by page; goes with the pages through 管理页面 and its undo, as [ocr] does.
     */
    @Volatile
    var texts: String? = null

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

    /**
     * What [index] needs from recognition: nothing, the whole page (no text layer), or its
     * pictures. Pictures are only counted, never decoded (the image list carries alt text only).
     */
    suspend fun ocrKind(index: Int): OcrKind = withPage(index) { page ->
        val text = page.textContents.sumOf { it.text?.count { c -> !c.isWhitespace() } ?: 0 }
        when {
            text < 8 -> OcrKind.Scan
            runCatching { page.imageContents.isNotEmpty() }.getOrDefault(false) -> OcrKind.Mixed
            else -> OcrKind.None
        }
    }

    /** The page's text, from its text layer or else from recognition; null when there is none. */
    suspend fun anyText(index: Int): String? =
        pageText(index).ifBlank { null } ?: ocr[index]?.text?.ifBlank { null }

    /** Pages were edited (管理页面) since the document was opened: what is saved gets [PdfCompact]ed. */
    private var pagesEdited = false

    /**
     * The document as it is now into [f]; after page edits without what nothing points at any more
     * (pages taken out would otherwise still be in the file, see [PdfCompact]). If that fails,
     * [f] is simply the engine's copy.
     */
    private fun writeTo(f: File, unlock: Boolean) {
        writeDocTo(f)
        if (encrypted) {
            // only read (ReaderScreen: no markup, no 管理页面): nothing of ours to finish in it.
            // As it is, or without the encryption (the engine would keep that of a file with only
            // restrictions: taken off here)
            if (!unlock) return
            val d = File(f.path + ".plain")
            try {
                val did = PdfBytes.open(f).use { src -> d.outputStream().buffered().use { PdfDecryptor.decrypt(src, password, it) } }
                if (did && !d.renameTo(f)) error("can't replace the file")
            } finally {
                d.delete()
            }
            return
        }
        if (pagesEdited) {
            val c = File(f.path + ".compact")
            try {
                val did = PdfBytes.open(f).use { src -> c.outputStream().buffered().use { PdfCompact.compact(src, it) } }
                if (did && !c.renameTo(f)) error("can't replace the file")
            } catch (e: Throwable) {
                if (e is OutOfMemoryError || e is Exception) android.util.Log.w("LumiliPDF", "compact", e) else throw e
            } finally {
                c.delete()
            }
        }
        if (inkWritten) fixStamps(f)
        if (lifted.isNotEmpty()) settleLifted(f)
    }

    /**
     * The document as it is in memory into [f], as it is (still encrypted, if it is): the file it
     * is read from, copied, when that is all of it ([asFile]); else written out by the engine,
     * which holds every object of the file in memory for it and takes seconds for a big one.
     */
    private fun writeDocTo(f: File) {
        if (asFile) {
            fileBytes().use { src -> f.outputStream().buffered().use { src.writeTo(it) } }
            return
        }
        // the file it is read from and what it differs by: no work for the engine
        val tail = runCatching { inkUpdate() }.onFailure { android.util.Log.w("LumiliPDF", "ink update", it) }.getOrNull()
        if (tail != null) {
            fileBytes().use { src -> f.outputStream().buffered().use { src.writeTo(it); it.write(tail) } }
            return
        }
        android.util.Log.i("LumiliPDF", "written whole by the engine (encrypted $encrypted, shadow lost $shadowLost)")
        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE)
            .use { renderer.write(it, false) }
    }

    /** Our markup was put into the document this time: what is written gets [fixStamps]. */
    private val inkWritten get() = applied.isNotEmpty() || lifted.isNotEmpty()

    /**
     * Finishes our stamps in [f] as the platform cannot ([PdfStampFix]: print flag, one object
     * each, the highlighter under the text). Never fails the save: without it they only print
     * and blend less well.
     */
    private fun fixStamps(f: File) {
        try {
            val tail = PdfBytes.open(f).use { PdfStampFix.fixUpdate(it, "/Multiply") }
            if (tail.isNotEmpty()) java.io.FileOutputStream(f, true).use { it.write(tail) }
        } catch (e: Throwable) {
            if (e is OutOfMemoryError || e is Exception) android.util.Log.w("LumiliPDF", "fix stamps", e) else throw e
        }
    }

    /**
     * Writes a copy of the document to [out], as it is (still encrypted, if it was: 解密 is
     * [decryptFile]'s). With [dark], 深色背景 goes into the copy
     * ([PdfDark]); with [flat], the annotations are painted into the pages ([PdfFlatten],
     * 把标注固定到页面). Both are worked out on the plain text; an encrypted copy gets them
     * encrypted as it is ([PdfDecryptor.encryptUpdate]), its password and restrictions as they were.
     */
    suspend fun writeCopy(context: Context, out: ParcelFileDescriptor, dark: Boolean, flat: Boolean = false) = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        // 另存 gives it without old versions ([PdfCompact.clean]: what markup was before it was
        // changed or deleted would go along); an encrypted one as it is
        if (encrypted) return@withContext writeCopyAsIs(context, out, dark, flat)
        val whole = if (asFile && lifted.isEmpty() && !pagesEdited && !dark && !flat) null else cacheFile(context, "whole")
        val clean = cacheFile(context, "clean")
        try {
            if (whole != null) ParcelFileDescriptor.open(whole, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
                .use { writeCopyAsIs(context, it, dark, flat) }
            val did = try {
                (if (whole != null) PdfBytes.open(whole) else fileBytes()).use { src -> clean.outputStream().buffered().use { PdfCompact.clean(src, it) } }
            } catch (e: Throwable) {
                if (e is OutOfMemoryError || e is Exception) { android.util.Log.w("LumiliPDF", "clean copy", e); false } else throw e
            }
            android.util.Log.i("LumiliPDF", "copy: old versions " + if (did) "left out, ${clean.length()} bytes" else "none")
            java.io.FileOutputStream(out.fileDescriptor).buffered().use { o ->
                when {
                    did -> clean.inputStream().use { it.copyTo(o, 1 shl 16) }
                    whole != null -> whole.inputStream().use { it.copyTo(o, 1 shl 16) }
                    else -> fileBytes().use { it.writeTo(o) }
                }
            }
        } finally {
            whole?.delete()
            clean.delete()
        }
    }

    /**
     * The document, as it is now, without old versions ([PdfCompact.clean]) into [out]: false, and
     * nothing written, when there are none. Throws [PdfCompact.Signed]. Not for an encrypted one.
     */
    suspend fun writeClean(out: java.io.OutputStream): Boolean = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        if (encrypted) error("encrypted")
        cleanInto(out)
    }

    private fun cleanInto(out: java.io.OutputStream): Boolean {
        if (asFile) return fileBytes().use { PdfCompact.clean(it, out) }
        val f = cacheFile(appContext, "copy")
        try {
            writeTo(f, unlock = false)
            return PdfBytes.open(f).use { PdfCompact.clean(it, out) }
        } finally {
            f.delete()
        }
    }

    /**
     * 清除旧版本: the document without old versions goes into the file, over what is there
     * ([overwrite]: backed up first). Sizes before and after; null when there was nothing to
     * leave out. Throws [PdfCompact.Signed]. Not for an encrypted one.
     */
    suspend fun cleanFile(context: Context, to: Uri = original): Pair<Long, Long>? = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        if (encrypted) error("encrypted")
        (context.contentResolver.openFileDescriptor(to, "rw") ?: error("can't write the file")).close()
        val before = fileBytes().use { it.length.toLong() }
        val f = cacheFile(context, "work")
        val did = try {
            f.outputStream().buffered().use { cleanInto(it) }
        } catch (e: Throwable) {
            f.delete()
            throw e
        }
        if (!did) {
            f.delete()
            return@withContext null
        }
        val after = f.length()
        overwrite(context, to, f, password)
        android.util.Log.i("LumiliPDF", "edit history cleared: $before -> $after")
        before to after
    }

    private suspend fun writeCopyAsIs(context: Context, out: ParcelFileDescriptor, dark: Boolean, flat: Boolean) = withContext(dispatcher) {
        val locked = encrypted
        // the file the renderer reads is the document: the copy is made from it
        val fromFile = asFile && lifted.isEmpty() && !pagesEdited
        if (fromFile && !dark && !flat) {
            java.io.FileOutputStream(out.fileDescriptor).buffered().use { o -> fileBytes().use { it.writeTo(o) } }
            return@withContext
        }
        if (!dark && !flat && !pagesEdited && !inkWritten) {
            renderer.write(out, false)
            return@withContext
        }
        if (fromFile) {
            fileBytes().use { bytes -> plainOf(bytes, locked).use { plain -> writeChanged(out, bytes, plain, locked, dark, flat) } }
            return@withContext
        }
        val tmp = cacheFile(context, "copy")
        if (!dark && !flat) {
            try {
                writeTo(tmp, unlock = false)
                java.io.FileOutputStream(out.fileDescriptor).use { o -> tmp.inputStream().use { it.copyTo(o, 1 shl 16) } }
            } finally {
                tmp.delete()
            }
            return@withContext
        }
        try {
            writeTo(tmp, unlock = false)
            PdfBytes.open(tmp).use { bytes -> plainOf(bytes, locked).use { plain -> writeChanged(out, bytes, plain, locked, dark, flat) } }
        } finally {
            tmp.delete()
        }
    }

    /** [writeCopy] of the document in [bytes] ([plain]: [plainOf] it) with [dark] and / or [flat] put in. */
    private fun writeChanged(out: ParcelFileDescriptor, bytes: PdfBytes, plain: PdfBytes, locked: Boolean, dark: Boolean, flat: Boolean) {
        // dark first: the annotations painted in after it keep their colours, as in the viewer
        var tail = ByteArray(0)
        if (dark) {
            val already = BooleanArray(pageCount) { isDarkPageNow(it) }
            tail = PdfDark.darkUpdate(plain, already)
            // our highlighter on dark paper lightens (as the viewer draws it): a saved one
            // multiplies, which would darken it away
            tail += runCatching { PdfStampFix.fixUpdate(plain.plus(tail), "/Screen") }.getOrDefault(ByteArray(0))
        }
        if (flat) {
            val before = plain.plus(tail)
            tail += PdfFlatten.flattenUpdate(before)
        }
        java.io.FileOutputStream(out.fileDescriptor).buffered().use { o ->
            if (locked) {
                bytes.writeTo(o)
                o.write(tailFor(bytes, plain, tail, locked))
            } else {
                plain.writeTo(o)
                o.write(tail)
            }
        }
    }

    /**
     * Writes [strokes] into the document and saves it. When [target] is the file the document was
     * opened from, the file is not touched: a new copy in the app ([WorkCopy]) has it all, and the
     * renderer reads that from now on; [writeBack] puts it into the file. Any other [target] is
     * written directly (a file chosen with 另存). Throws [SecurityException] when [target] is not
     * writable; nothing is lost then.
     */
    suspend fun saveInk(context: Context, strokes: List<InkStroke>, source: Uri, target: Uri) = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        placeLifted(strokes)
        applyInk(strokes.filter { it !in applied })
        val cr = context.contentResolver
        if (target != source) {
            if (pagesEdited || inkWritten) {
                val copy = cacheFile(context, "copy")
                try {
                    writeTo(copy, unlock = false)
                    (cr.openOutputStream(target, "wt") ?: error("can't write the file")).use { out ->
                        copy.inputStream().use { it.copyTo(out, 1 shl 16) }
                    }
                } finally {
                    copy.delete()
                }
            } else {
                (cr.openFileDescriptor(target, "wt") ?: error("can't write the file")).use { renderer.write(it, false) }
            }
            // the open document goes on: its lifted stamps shown again as they were left
            if (lifted.isNotEmpty()) {
                val f = cacheFile(context, "work")
                try {
                    writeTo(f, unlock = false)
                    reopen(f)
                    asFile = true
                    lifted.clear()
                } catch (e: Exception) {
                    f.delete()
                    android.util.Log.w("LumiliPDF", "settle lifted stamps", e)
                }
            }
            withContext(Dispatchers.Main) { pagesDirty = false }
            return@withContext
        }
        // the renderer reads the copy already: what is new goes on its end, nothing is copied
        val cur = copyFile
        if (cur != null && reading == cur && !pagesEdited && !encrypted && appendTo(context, cur)) return@withContext
        // else a new copy: the one the record points at is complete until the record moves on
        val f = WorkCopy.newCopy(context, original)
        val (nextPfd, next) = try {
            writeTo(f, unlock = false)
            openCopy(context, f)
        } catch (e: Throwable) {
            f.delete()
            throw e
        }
        adopt(nextPfd, next, f)
    }

    /** A renderer for [f], the copy from now on (the record says so once it reads). */
    private fun openCopy(context: Context, f: File): Pair<ParcelFileDescriptor, PdfRenderer> {
        val np = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        val nr = try {
            openRenderer(np, password)
        } catch (e: Exception) {
            runCatching { np.close() }
            throw e
        }
        try {
            WorkCopy.setPending(context, original, f, baseSig)
        } catch (e: Exception) {
            runCatching { nr.close() }
            runCatching { np.close() }
            throw e
        }
        return np to nr
    }

    /**
     * [saveInk] into the copy the renderer reads: the open document's update ([inkUpdate]) and the
     * stamp fixes appended to it. The record ([WorkCopy.setPending]) gives its length only once
     * all of it is there: an end half-written (the app killed) is cut off when the copy is next
     * opened, one that failed at once. False, with nothing written, when what the document differs
     * by cannot be told (a new copy is written whole then).
     */
    private suspend fun appendTo(context: Context, f: File): Boolean {
        val tail = if (asFile) ByteArray(0) else runCatching { inkUpdate() }
            .onFailure { android.util.Log.w("LumiliPDF", "ink update", it) }.getOrNull() ?: return false
        val was = f.length()
        val (nextPfd, next) = try {
            java.io.FileOutputStream(f, true).use { it.write(tail); it.fd.sync() }
            if (inkWritten) fixStamps(f)
            if (lifted.isNotEmpty()) settleLifted(f)
            java.io.RandomAccessFile(f, "rw").use { it.fd.sync() }
            openCopy(context, f)
        } catch (e: Throwable) {
            runCatching { java.io.RandomAccessFile(f, "rw").use { it.setLength(was) } }
            throw e
        }
        android.util.Log.i("LumiliPDF", "saved: ${f.length() - was} bytes onto the copy")
        adopt(nextPfd, next, f)
        return true
    }

    /** The renderer reads [f], the copy just saved, from now on: it is the open document. */
    private suspend fun adopt(nextPfd: ParcelFileDescriptor, next: PdfRenderer, f: File) {
        runCatching { renderer.close() }
        runCatching { pfd.close() }
        pfd = nextPfd
        renderer = next
        readingAnew()
        reading = f
        stampsGen++
        fileUri = Uri.fromFile(f)
        copyFile?.let { if (it != f) it.delete() }
        copyFile = f
        waiting = true
        asFile = true
        onlyTaken = false
        geometryRead = false
        // other apps' stamps settled (moved to another page, say): looked at again
        if (lifted.isEmpty()) stampsKept(applied.map { it.page }) else stampsUnknown()
        applied.clear()
        lifted.clear()
        dropWork()
        withContext(Dispatchers.Main) {
            pagesDirty = false
            pendingBack = true
        }
    }

    /**
     * Puts what was saved into the app's copy into the file itself (when the file is left). The
     * file as it was is kept first (see [WorkCopy.backupIfNone]). If writing breaks off, the copy
     * is still there, complete, to be written again. Throws [SecurityException] when the file is
     * not writable. [to]: the same file through a link that may write it, when the one it was
     * opened with may only read (see [FileInfo.writableTwin]).
     */
    suspend fun writeBack(context: Context, to: Uri = original) = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        val f = copyFile
        if (!waiting || f == null) return@withContext
        val cr = context.contentResolver
        // Probe write access before anything irreversible.
        (cr.openFileDescriptor(to, "rw") ?: error("can't write the file")).close()
        runCatching { WorkCopy.backupIfNone(context, original) }
            .onFailure { android.util.Log.w("LumiliPDF", "backup", it) }
        // the renderer reads the copy, never the file being written. The file as it is, then what
        // the copy has past it (saves only append: a few KB however big the file), else all of it
        val added = runCatching { appendBack(cr, to, f) }
            .onFailure { android.util.Log.w("LumiliPDF", "write back by appending", it) }.getOrDefault(-1L)
        if (added >= 0) {
            android.util.Log.i("LumiliPDF", "write back: $added bytes appended")
        } else {
            (cr.openOutputStream(to, "wt") ?: error("can't write the file")).use { out ->
                f.inputStream().use { it.copyTo(out, 1 shl 16) }
            }
            android.util.Log.i("LumiliPDF", "write back: whole, ${f.length()} bytes")
        }
        WorkCopy.clearPending(context, original)
        // the renderer goes on reading the copy, the same bytes now (reopening it here would bring
        // back marks markup mode took out of it); the copy goes when the document closes
        waiting = false
        withContext(Dispatchers.Main) { pendingBack = false }
    }

    /**
     * [f] into [to] by writing only what it has past [to]'s end, when [to] is the start of [f]
     * (its first and last 64 KB the same as there: the file the copy grew from by appending, not
     * changed since). Returns how much was written, or −1 with nothing changed: not so, or [to]
     * cannot be written at a place (a stream). Writing that breaks off is cut off again.
     */
    private fun appendBack(cr: android.content.ContentResolver, to: Uri, f: File): Long {
        (cr.openFileDescriptor(to, "rw") ?: return -1).use { pfd ->
            val fd = pfd.fileDescriptor
            val size = pfd.statSize
            val total = f.length()
            if (size < 1024 || size >= total) {
                android.util.Log.i("LumiliPDF", "append back: file $size bytes, copy $total")
                return -1
            }
            java.io.RandomAccessFile(f, "r").use { src ->
                val n = minOf(65536L, size).toInt()
                fun same(at: Long): Boolean {
                    val a = ByteArray(n)
                    val b = ByteArray(n)
                    var k = 0
                    while (k < n) {
                        val r = android.system.Os.pread(fd, a, k, n - k, at + k)
                        if (r <= 0) return false
                        k += r
                    }
                    src.seek(at)
                    src.readFully(b)
                    return a.contentEquals(b)
                }
                if (!same(0)) { android.util.Log.i("LumiliPDF", "append back: start differs ($size / $total)"); return -1 }
                if (!same(size - n)) { android.util.Log.i("LumiliPDF", "append back: end differs ($size / $total)"); return -1 }
                val buf = ByteArray(1 shl 16)
                var at = size
                src.seek(size)
                try {
                    while (at < total) {
                        val r = src.read(buf, 0, minOf(buf.size.toLong(), total - at).toInt())
                        if (r <= 0) error("copy shorter than it was")
                        var k = 0
                        while (k < r) {
                            val w = android.system.Os.pwrite(fd, buf, k, r - k, at + k)
                            if (w <= 0) error("nothing written")
                            k += w
                        }
                        at += r
                    }
                    runCatching { android.system.Os.fsync(fd) }
                    if (pfd.statSize != total) error("file is ${pfd.statSize} bytes, not $total")
                } catch (e: Throwable) {
                    runCatching { android.system.Os.ftruncate(fd, size) }
                    throw e
                }
                return total - size
            }
        }
    }

    /** The copy is not to be written back (saved elsewhere, or 恢复原版): it goes when the document closes. */
    suspend fun forgetCopy(context: Context) = withContext(dispatcher) {
        WorkCopy.clearPending(context, original)
        waiting = false
        withContext(Dispatchers.Main) { pendingBack = false }
    }

    /**
     * 恢复原版: [backup] goes into the file, over what is there (the open copy and its edits are
     * dropped). The reader opens the file anew afterwards.
     */
    suspend fun restore(context: Context, backup: File, to: Uri = original) = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        val cr = context.contentResolver
        (cr.openFileDescriptor(to, "rw") ?: error("can't write the file")).close()
        // pdfium reads lazily: never from a file being written
        runCatching { renderer.close() }
        runCatching { pfd.close() }
        photoBook.clear()
        lifted.clear()
        try {
            (cr.openOutputStream(to, "wt") ?: error("can't write the file")).use { out ->
                backup.inputStream().use { it.copyTo(out, 1 shl 16) }
            }
        } finally {
            WorkCopy.clearPending(context, original)
            waiting = false
            // the backup is what the file is now: read from it until the reader opens the file again
            pfd = ParcelFileDescriptor.open(backup, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = openRenderer(pfd, password)
            readingAnew()
            reading = backup
            stampsGen++
            asFile = false
            onlyTaken = false
            fileUri = Uri.fromFile(backup)
            dropWork()
            geometryRead = false
            stampsUnknown()
            applied.clear()
            withContext(Dispatchers.Main) { pendingBack = false; pagesDirty = false }
        }
    }

    /**
     * 解密: the document, as it is now, without its encryption and restrictions goes into the file,
     * over what is there ([overwrite]). The reader opens the file anew afterwards. Throws
     * [SecurityException] when the file is not writable.
     */
    suspend fun decryptFile(context: Context, to: Uri = original) = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        (context.contentResolver.openFileDescriptor(to, "rw") ?: error("can't write the file")).close()
        val f = cacheFile(context, "work")
        try {
            writeTo(f, unlock = true)
        } catch (e: Throwable) {
            f.delete()
            throw e
        }
        overwrite(context, to, f, password)
    }

    /**
     * 加密: the document, as it is now, needing [newPassword] to open (AES-256, [PdfEncryptor],
     * all permissions) goes into the file, over what is there ([overwrite]). Only for a file
     * without encryption. The reader opens the file anew afterwards, with [newPassword].
     */
    suspend fun encryptFile(context: Context, newPassword: String, to: Uri = original) = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        if (encrypted) error("already encrypted")
        (context.contentResolver.openFileDescriptor(to, "rw") ?: error("can't write the file")).close()
        val plain = cacheFile(context, "copy")
        val f = cacheFile(context, "work")
        try {
            writeTo(plain, unlock = true)
            PdfBytes.open(plain).use { src -> f.outputStream().buffered().use { PdfEncryptor.encrypt(src, newPassword, it) } }
        } catch (e: Throwable) {
            f.delete()
            throw e
        } finally {
            plain.delete()
        }
        overwrite(context, to, f, newPassword)
    }

    /**
     * [f] goes into the file [to], over what is there: the file as it was is kept first (see
     * [WorkCopy.backupIfNone]; 恢复原版 brings it back), nothing waits to be written back any
     * more, and until the reader opens the file again it reads [f] (opened with [pw]).
     */
    private suspend fun overwrite(context: Context, to: Uri, f: File, pw: String?) {
        val cr = context.contentResolver
        runCatching { WorkCopy.backupIfNone(context, original) }
            .onFailure { android.util.Log.w("LumiliPDF", "backup", it) }
        // pdfium reads lazily: never from a file being written
        runCatching { renderer.close() }
        runCatching { pfd.close() }
        try {
            (cr.openOutputStream(to, "wt") ?: error("can't write the file")).use { out ->
                f.inputStream().use { it.copyTo(out, 1 shl 16) }
            }
        } finally {
            WorkCopy.clearPending(context, original)
            waiting = false
            pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = openRenderer(pfd, pw)
            readingAnew()
            reading = f
            stampsGen++
            asFile = false // (another password, maybe: opened anew by the reader anyway)
            onlyTaken = false
            fileUri = Uri.fromFile(f)
            if (workFile != f) dropWork()
            workFile = f
            photoBook.clear()
            lifted.clear()
            geometryRead = false
            stampsUnknown()
            applied.clear()
            withContext(Dispatchers.Main) { pendingBack = false; pagesDirty = false }
        }
    }

    // ---- page edits (管理页面) ----

    /**
     * One state of the pages and what goes with it. The state's file is [historyBase] followed by
     * the [delta] of every step up to and including this one (the first step has none): each edit is
     * an incremental update, so a step costs its few kilobytes, not a copy of the document.
     */
    private class PageStep(val delta: File?, val ocr: Map<Int, OcrPage>, val texts: String?, val ids: List<Long>)

    /**
     * The states the page edits went through, oldest first; [stepAt] is the one open. Undo and redo
     * just reopen another one: nothing is worked out backwards. Cleared when the markup changes
     * (the older states would not have it), see [clearPageHistory]. At most [MAX_PAGE_UNDO] undos:
     * past that the oldest step is folded into [historyBase].
     */
    private val steps = ArrayList<PageStep>()
    private var stepAt = -1
    private var historyBase: File? = null
    var canUndoPages by mutableStateOf(false)
        private set
    var canRedoPages by mutableStateOf(false)
        private set

    /** The page board's ids for the pages as they are now, while there is a history; else null. */
    val pageIds: List<Long>? get() = steps.getOrNull(stepAt)?.ids

    /**
     * Puts the pages in a new order (see [PdfPages.arrange] for [src], [turn], [like]); [ids] and
     * [newOcr] go with the result, [oldIds] with the pages as they were (the first step). The open
     * document, with whatever markup is in it, is the starting point.
     *
     * Returns false when the edit went through but cannot be undone: there was no room on the
     * device for the history, so it was let go. Fails with [PagesNoSpace] when there is not even
     * room for the edit, or [PagesNoMemory]; nothing changes then.
     */
    suspend fun arrange(
        context: Context, src: IntArray, turn: IntArray, like: IntArray,
        oldIds: List<Long>, ids: List<Long>, newOcr: Map<Int, OcrPage>, newTexts: String?,
    ): Boolean = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        try {
            roomy { arrangeKept(context, src, turn, like, oldIds, ids, newOcr, newTexts) }
            pagesEdited = true
            true
        } catch (e: PagesNoSpace) {
            // the history needs a copy of the document more: let it go and do the edit alone
            forgetHistory()
            roomy { arrangeAlone(context, src, turn, like) }
            pagesEdited = true
            ocr = newOcr
            texts = newTexts
            updateSteps()
            false
        }
    }

    /** [arrange], kept in the history. */
    private suspend fun arrangeKept(
        context: Context, src: IntArray, turn: IntArray, like: IntArray,
        oldIds: List<Long>, ids: List<Long>, newOcr: Map<Int, OcrPage>, newTexts: String?,
    ) {
        var made: File? = null
        val first = steps.isEmpty()
        if (first) {
            made = newWork(context)
            ParcelFileDescriptor.open(
                made,
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
            ).use { renderer.write(it, false) }
        }
        val delta = newWork(context, "delta")
        val f = newWork(context)
        try {
            writeState(if (first) listOf(made!!) else stateParts(stepAt), f)
            val tail = PdfBytes.open(f).use { PdfPages.arrangeUpdate(it, src, turn, like) }
            delta.writeBytes(tail)
            java.io.FileOutputStream(f, true).use { it.write(tail) }
            switchTo(f)
        } catch (e: Throwable) {
            made?.delete()
            delta.delete()
            if (workFile != f) f.delete()
            throw e
        }
        if (first) {
            historyBase = made
            steps += PageStep(null, ocr, texts, oldIds)
            stepAt = 0
        }
        while (steps.size > stepAt + 1) steps.removeAt(steps.lastIndex).delta?.delete()
        steps += PageStep(delta, newOcr, newTexts, ids)
        stepAt = steps.lastIndex
        // keep the last MAX_PAGE_UNDO undos: the oldest edit becomes part of the base
        if (steps.size > MAX_PAGE_UNDO + 1) {
            val d = steps[1].delta!!
            runCatching {
                java.io.FileOutputStream(historyBase!!, true).use { out -> d.inputStream().use { it.copyTo(out) } }
            }.onSuccess {
                d.delete()
                steps.removeAt(0)
                steps[0] = PageStep(null, steps[0].ocr, steps[0].texts, steps[0].ids)
                stepAt--
            }
        }
        ocr = newOcr
        texts = newTexts
        updateSteps()
    }

    /** [arrange] without a history: one copy of the document, the edit appended to it. */
    private suspend fun arrangeAlone(context: Context, src: IntArray, turn: IntArray, like: IntArray) {
        val f = newWork(context)
        try {
            ParcelFileDescriptor.open(
                f,
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
            ).use { renderer.write(it, false) }
            val tail = PdfBytes.open(f).use { PdfPages.arrangeUpdate(it, src, turn, like) }
            java.io.FileOutputStream(f, true).use { it.write(tail) }
            switchTo(f)
        } catch (e: Throwable) {
            if (workFile != f) f.delete()
            throw e
        }
    }

    private fun forgetHistory() {
        steps.forEach { it.delta?.delete() }
        steps.clear()
        historyBase?.delete()
        historyBase = null
        stepAt = -1
    }

    /** The files that make the document as it is at step [k]: the base and the updates up to it. */
    private fun stateParts(k: Int): List<File> = listOf(historyBase!!) + (1..k).map { steps[it].delta!! }

    /** [parts] one after the other into [to]. */
    private fun writeState(parts: List<File>, to: File) {
        to.outputStream().buffered().use { out -> for (p in parts) p.inputStream().use { it.copyTo(out, 1 shl 16) } }
    }

    /** Runs [block], turning running out of memory or storage into [PagesNoMemory] / [PagesNoSpace]. */
    private inline fun <T> roomy(block: () -> T): T = try {
        block()
    } catch (e: OutOfMemoryError) {
        throw PagesNoMemory()
    } catch (e: java.io.IOException) {
        val m = e.message.orEmpty() + (e.cause?.message ?: "")
        if ("ENOSPC" in m || "No space left" in m) throw PagesNoSpace() else throw e
    }

    /** Back to the pages as they were before the last edit. */
    suspend fun undoPages() = goToStep(-1)

    suspend fun redoPages() = goToStep(1)

    private suspend fun goToStep(d: Int) = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        val to = stepAt + d
        if (to !in steps.indices) return@withContext
        roomy {
            val f = newWork(appContext)
            try {
                f.outputStream().use { out ->
                    historyBase!!.inputStream().use { it.copyTo(out) }
                    for (k in 1..to) steps[k].delta!!.inputStream().use { it.copyTo(out) }
                }
                switchTo(f)
            } catch (e: Throwable) {
                if (workFile != f) f.delete()
                throw e
            }
            stepAt = to
            ocr = steps[to].ocr
            texts = steps[to].texts
            updateSteps()
        }
    }

    /** Forgets the page history (keeps the copy that is open). */
    suspend fun clearPageHistory() = withContext(dispatcher) {
        forgetHistory()
        updateSteps()
    }

    private suspend fun updateSteps() {
        val u = stepAt > 0
        val r = stepAt in 0 until steps.lastIndex
        withContext(Dispatchers.Main) {
            canUndoPages = u
            canRedoPages = r
        }
    }

    private fun newWork(context: Context, kind: String = "work") = cacheFile(context, kind)

    /** The working copy, if there is one. */
    private fun dropWork() {
        workFile?.delete()
        workFile = null
    }

    /** The renderer reads [f] from now on (until the next save); the file itself changes at the next save. */
    private suspend fun switchTo(f: File) {
        val nextPfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        val next = try {
            openRenderer(nextPfd, password)
        } catch (e: Exception) {
            runCatching { nextPfd.close() }
            throw e
        }
        runCatching { renderer.close() }
        runCatching { pfd.close() }
        pfd = nextPfd
        renderer = next
        readingAnew()
        reading = f
        stampsGen++
        geometryRead = false
        stampsUnknown()
        if (workFile != f) dropWork()
        workFile = f
        drawnByUs.clear()
        photoBook.clear() // pages moved: other numbers
        lifted.clear()
        darkPages.clear()
        asFile = false
        onlyTaken = false
        val n = next.pageCount
        withContext(Dispatchers.Main) {
            pageCount = n
            pagesDirty = true
        }
    }

    /**
     * Puts strokes taken out by [takeInk] back into the open document, without writing the file.
     * [unchanged]: they are what was taken out, as it was (the markup ended with nothing changed).
     */
    suspend fun putBackInk(strokes: List<InkStroke>, unchanged: Boolean = false) = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        val same = unchanged && onlyTaken && lifted.isEmpty()
        placeLifted(strokes)
        val pages = applyInk(strokes.filter { it !in applied })
        // as the file has it again
        if (same) { asFile = true; onlyTaken = false }
        // Where the engine draws our stamps itself (another app's stamp on the page too), it draws
        // them as put back, without what PdfStampFix gives them at a save (line ends, a highlighter
        // under the text): the renderer reads them finished from a copy; the file is not touched.
        // Other apps' stamps taken up: shown again where they were left (or gone), the same way.
        if (pages.isEmpty() && lifted.isEmpty()) return@withContext
        val byEngine = lifted.isNotEmpty() || pages.any { p ->
            !annotationsReadable(p) || runCatching { renderer.openPage(p).use { ourInk(p, it) } == null }.getOrDefault(false)
        }
        if (!byEngine) return@withContext
        val f = cacheFile(appContext, "work")
        try {
            writeTo(f, unlock = false)
            reopen(f, kept = if (lifted.isEmpty()) applied.map { it.page } else null)
            asFile = true
            lifted.clear()
        } catch (e: Throwable) {
            if (e !is Exception && e !is OutOfMemoryError) throw e
            f.delete()
            android.util.Log.w("LumiliPDF", "finish stamps put back", e)
        }
        Unit
    }

    /**
     * Takes this app's markup (stamps made only of stroked paths) off [index] in the open document
     * and returns it as strokes, so it can be edited; the file itself is untouched until a save.
     */
    @SuppressLint("NewApi")
    suspend fun takeInk(index: Int): List<InkStroke> = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        if (!annotationsReadable(index)) return@withContext takeAround(index)
        renderer.openPage(index).use { page ->
            val out = ArrayList<InkStroke>()
            val listed = page.pageAnnotations
            // ours: where in the list the platform gave, its number for it, the marks
            val taken = ArrayList<Triple<Int, Int, List<InkStroke>>>()
            var stamps = 0
            for ((j, pair) in listed.withIndex()) {
                val a = pair.second as? StampAnnotation ?: continue
                stamps++
                val got = stampStrokes(index, page, a) ?: continue
                taken += Triple(j, pair.first, got)
            }
            if (taken.isNotEmpty()) {
                // (the page as it is, before any is taken off)
                val sh = shadowOf(index)
                val at = sh?.let { listedAt(it, listed.map { p -> p.second }) }
                if (sh != null && at == null) {
                    android.util.Log.w("LumiliPDF", "shadow lost: p$index lists ${listed.size}, the file has ${sh.types.size}, the list ${sh.list.size}")
                    shadowLost = true
                }
                // which were unlocked (InkStroke.free): put there since the file was read, as they
                // were; the file's own, as it marks them
                val fileFree by lazy {
                    runCatching { fileBytes().use { PdfAppend.freeFlags(it, index) } }
                        .onFailure { android.util.Log.w("LumiliPDF", "free flags p$index", it) }.getOrNull()
                }
                for ((j, _, got) in taken) {
                    val e = if (at != null && sh != null) sh.list[at[j]] else null
                    val free = when (e) {
                        is Int -> fileFree?.getOrNull(e) ?: false
                        is List<*> -> e.isNotEmpty() && e.all { (it as? InkStroke)?.free == true }
                        else -> false
                    }
                    if (free) got.forEach { it.free = true }
                    if (e is Int && sh != null) sh.taken += Taken(e, got.toList(), free)
                    out += got
                }
                // from the last: those before stay where they are
                for ((j, id, _) in taken.asReversed()) {
                    page.removePageAnnotation(id)
                    if (at != null && sh != null && !shadowLost) sh.list.removeAt(at[j])
                }
            }
            if (taken.isNotEmpty()) {
                onlyTaken = asFile || onlyTaken
                asFile = false
                // none left on the page: no stamp layer is wanted for it any more, so the one there
                // is still does (see layerRenderer)
                val t = textStamps
                if (t != null && taken.size == stamps && index in t.indices) t[index] = 0 else stampsGen++
            }
            out
        }
    }

    /**
     * [takeInk] for a page the platform must not read (another app's stamp there draws text, see
     * [textStamps]): the open document is written out and the page split by our own reading of the
     * file ([PdfStampFix.splitPage]). The platform reads our stamps from a copy with only them on
     * the page, and the renderer goes on with one that has everything but them (else they would
     * show twice while edited; [putBackInk] writes them again as usual, which is safe there: only
     * reading takes the app down). Other apps' stamps are not touched. All or nothing: when any of
     * ours cannot be read, the page stays as it is, not editable.
     */
    @SuppressLint("NewApi")
    private fun takeAround(index: Int): List<InkStroke> {
        // (an encrypted file is only read: no markup)
        if (encrypted) return emptyList()
        // none of ours in the file there, none put there since: nothing to write out for
        if (applied.none { it.page == index } &&
            runCatching { fileBytes().use { PdfStampFix.splitPage(it, index) } == null }.getOrDefault(false)
        ) return emptyList()
        val all = cacheFile(appContext, "work")
        val only = cacheFile(appContext, "read")
        var kept = false
        try {
            writeDocTo(all)
            val bytes = PdfBytes.open(all)
            val out = ArrayList<InkStroke>()
            try {
            val split = PdfStampFix.splitPage(bytes, index) ?: return emptyList()
            // only read from: the page alone, only our stamps on it
            only.outputStream().buffered().use { PdfOthers.pageFile(bytes.plus(split.ours), index, null, false, it) }
            var read = 0
            readFrom = bytes // the photos as the open document has them (see wholePhoto)
            try {
                val fd = ParcelFileDescriptor.open(only, ParcelFileDescriptor.MODE_READ_ONLY)
                val r = try {
                    openRenderer(fd, password)
                } catch (e: Exception) {
                    runCatching { fd.close() }
                    throw e
                }
                try {
                    if (r.pageCount != 1) return emptyList()
                    val free = runCatching { PdfBytes.open(only).use { PdfAppend.freeFlags(it, 0) } }.getOrNull()
                    r.openPage(0).use { page ->
                        // (only our stamps there, each listed: in the page's order, as the flags are)
                        for ((j, pair) in page.pageAnnotations.withIndex()) {
                            val a = pair.second as? StampAnnotation ?: continue
                            val got = stampStrokes(index, page, a) ?: return emptyList()
                            if (free?.getOrNull(j) == true) got.forEach { it.free = true }
                            out += got
                            read++
                        }
                    }
                } finally {
                    runCatching { r.close() }
                    runCatching { fd.close() }
                }
            } finally {
                readFrom = null
            }
            if (read != split.count) return emptyList()
            java.io.FileOutputStream(all, true).use { it.write(split.others) }
            } finally {
                bytes.close()
            }
            reopen(all)
            kept = true
            android.util.Log.i("LumiliPDF", "take around p$index: ${out.size} marks")
            return out
        } catch (e: Throwable) {
            if (e !is Exception && e !is OutOfMemoryError) throw e
            android.util.Log.w("LumiliPDF", "take around p$index", e)
            return emptyList()
        } finally {
            only.delete()
            if (!kept) all.delete()
        }
    }

    // ---- other apps' stamps, moved or deleted whole (see PdfOthers, OtherStamp) ----

    /** Other apps' stamps that may be moved, per page ([PdfOthers.list]), for the file as it is ([fileVersion]). */
    private var othersFound: Pair<Int, Array<DoubleArray>?>? = null

    /** Taken up for the markup ([liftOthers]): hidden in the open document, shown by the viewer as marks; by object number. */
    private val lifted = LinkedHashMap<Int, OtherStamp>()

    /** Where each lifted stamp is now ([placeLifted]): page and /Rect (PDF space), or null: deleted. Not there: where it was. */
    private val liftedTo = HashMap<Int, Pair<Int, FloatArray>?>()

    /** Other apps' stamps on [pages] that can be taken up now (not lifted already), with their boxes in page points. */
    @SuppressLint("NewApi")
    suspend fun othersOn(pages: IntRange): List<OtherStamp> = withContext(dispatcher) {
        if (closed) return@withContext emptyList()
        val v = synchronized(stampsLock) { fileVersion }
        val found = othersFound?.takeIf { it.first == v }?.second
            ?: runCatching { plainFileBytes().use { PdfOthers.list(it) } }.onFailure { android.util.Log.w("LumiliPDF", "other stamps", it) }
                .getOrNull().also { othersFound = v to it }
            ?: return@withContext emptyList()
        val out = ArrayList<OtherStamp>()
        for (p in pages) {
            if (p !in found.indices || p >= renderer.pageCount) continue
            val a = found[p]
            if (a.isEmpty()) continue
            renderer.openPage(p).use { page ->
                val place = placement(p, page)
                var k = 0
                while (k + 5 < a.size) {
                    val num = a[k].toInt()
                    val gen = a[k + 1].toInt()
                    if (num !in lifted) {
                        val c0 = place.fromUser(a[k + 2].toFloat(), a[k + 3].toFloat())
                        val c1 = place.fromUser(a[k + 4].toFloat(), a[k + 5].toFloat())
                        val l = minOf(c0[0], c1[0]); val r = maxOf(c0[0], c1[0])
                        val t = minOf(c0[1], c1[1]); val b = maxOf(c0[1], c1[1])
                        out += OtherStamp(p, num, gen, floatArrayOf(l, t, r, t, r, b, l, b))
                    }
                    k += 6
                }
            }
        }
        out
    }

    /**
     * Takes other apps' stamps up for the markup: each is drawn alone (from a copy of the open
     * document's page with nothing else on it, [PdfOthers.pageFile]) into a picture the viewer shows,
     * and hidden in the open document ([PdfOthers.hide]). Marks like photos from then on; what
     * becomes of them is written at the next save or when the markup ends ([settleLifted]).
     */
    @SuppressLint("NewApi")
    suspend fun liftOthers(list: List<OtherStamp>): List<InkStroke> = withContext(dispatcher) {
        if (closed) throw CancellationException("document closed")
        val todo = list.filter { it.num !in lifted }.distinctBy { it.num }
        // (an encrypted file is only read: no markup)
        if (todo.isEmpty() || encrypted) return@withContext emptyList()
        val all = cacheFile(appContext, "work")
        var kept = false
        try {
            writeDocTo(all)
            val bytes = PdfBytes.open(all)
            val out = ArrayList<InkStroke>()
            val took = try {
            for (o in todo) {
                val img = runCatching { drawAlone(bytes, o) }
                    .onFailure { android.util.Log.w("LumiliPDF", "draw stamp ${o.num} alone", it) }.getOrNull() ?: continue
                out += InkStroke(o.page, InkTool.Pen, 0, 0f, o.quad.copyOf(), smooth = false, image = img, other = o)
            }
            if (out.isEmpty()) return@withContext emptyList()
            val t = out.map { it.other!! }
            java.io.FileOutputStream(all, true).use { it.write(PdfOthers.hide(bytes, t.map { it.num }.toIntArray())) }
            t
            } finally {
                bytes.close()
            }
            reopen(all)
            kept = true
            took.forEach { lifted[it.num] = it; liftedTo.remove(it.num) }
            out
        } catch (e: Throwable) {
            if (e !is Exception && e !is OutOfMemoryError) throw e
            android.util.Log.w("LumiliPDF", "lift other stamps", e)
            emptyList()
        } finally {
            if (!kept) all.delete()
        }
    }

    /**
     * Another app's stamp taken up ([liftOthers]) drawn again with its long side [longSide] px:
     * for one shown bigger than it was taken up with. Null when it is not taken up (any more).
     */
    suspend fun sharperOther(o: OtherStamp, longSide: Int): Bitmap? = withContext(dispatcher) {
        if (closed || o.num !in lifted) return@withContext null
        runCatching { plainFileBytes().use { drawAlone(it, o, longSide) } }
            .onFailure { android.util.Log.w("LumiliPDF", "draw stamp ${o.num} again", it) }.getOrNull()
    }

    /** What stamp [o] draws, alone on a clear picture of its box ([longSide]: its long side, px; else as big as sharp enough to zoom in on a little). */
    @SuppressLint("NewApi")
    private fun drawAlone(bytes: PdfBytes, o: OtherStamp, longSide: Int = 0): Bitmap? {
        val f = cacheFile(appContext, "alone")
        try {
            // its page alone, nothing on it but the stamp (shown even though taken up)
            f.outputStream().buffered().use { PdfOthers.pageFile(bytes, o.page, intArrayOf(o.num), true, it) }
            val fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
            val r = try {
                openRenderer(fd, null)
            } catch (e: Exception) {
                runCatching { fd.close() }
                throw e
            }
            try {
                return r.openPage(0).use { page ->
                    val q = o.quad
                    val w = q[2] - q[0]
                    val h = q[5] - q[1]
                    if (w <= 0f || h <= 0f) return null
                    // sharp enough to zoom in on a little; never a huge picture
                    var k = if (longSide > 0) longSide / maxOf(w, h) else (1536f / maxOf(w, h)).coerceAtMost(4f)
                    if (w * h * k * k > 6e6f) k = kotlin.math.sqrt(6e6f / (w * h))
                    val bw = (w * k).roundToInt().coerceAtLeast(1)
                    val bh = (h * k).roundToInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                    val m = Matrix().apply { setTranslate(-q[0], -q[1]); postScale(bw / w, bh / h) }
                    page.render(bmp, null, m, RENDER_PARAMS)
                    premultiplied(bmp)
                }
            } finally {
                runCatching { r.close() }
                runCatching { fd.close() }
            }
        } finally {
            f.delete()
        }
    }

    /** Where the lifted stamps are among [strokes] (the whole markup): moved, or not there any more (deleted). */
    @SuppressLint("NewApi")
    private fun placeLifted(strokes: List<InkStroke>) {
        liftedTo.clear()
        for (num in lifted.keys) {
            val st = strokes.firstOrNull { it.other?.num == num }
            liftedTo[num] = st?.let { s ->
                renderer.openPage(s.page).use { page ->
                    val place = placement(s.page, page)
                    var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
                    for (k in 0 until 4) {
                        val u = place.toUser(s.pts[k * 2], s.pts[k * 2 + 1])
                        x0 = minOf(x0, u[0]); x1 = maxOf(x1, u[0]); y0 = minOf(y0, u[1]); y1 = maxOf(y1, u[1])
                    }
                    s.page to floatArrayOf(x0, y0, x1, y1)
                }
            }
        }
    }

    /**
     * The lifted stamps shown again in [f] (just written from the open document): moved where
     * they were left, taken off their page, or where they were ([PdfOthers.place]). If this
     * fails the save fails too: the file would have them hidden.
     */
    private fun settleLifted(f: File) {
        val list = lifted.values.toList()
        val nums = IntArray(list.size)
        val from = IntArray(list.size)
        val to = IntArray(list.size)
        val what = IntArray(list.size)
        val rects = FloatArray(list.size * 4)
        list.forEachIndexed { i, o ->
            nums[i] = o.num
            from[i] = o.page
            to[i] = o.page
            if (!liftedTo.containsKey(o.num)) {
                what[i] = PdfOthers.STAY
            } else {
                val at = liftedTo[o.num]
                if (at == null) {
                    what[i] = PdfOthers.DELETE
                } else {
                    what[i] = PdfOthers.MOVE
                    to[i] = at.first
                    at.second.copyInto(rects, i * 4)
                }
            }
        }
        val tail = PdfBytes.open(f).use { PdfOthers.place(it, nums, from, to, what, rects) }
        if (tail.isNotEmpty()) java.io.FileOutputStream(f, true).use { it.write(tail) }
    }

    /**
     * The renderer reads [f] from now on: the open document as it is, only its stamps listed
     * differently ([takeAround]), so the pages, their pictures and what is pending stay.
     * [kept]: it differs only by our stamps on these pages ([stampsKept]); null: the kinds are looked at again.
     */
    private fun reopen(f: File, kept: Collection<Int>? = null) {
        val nextPfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        val next = try {
            openRenderer(nextPfd, password)
        } catch (e: Exception) {
            runCatching { nextPfd.close() }
            throw e
        }
        runCatching { renderer.close() }
        runCatching { pfd.close() }
        pfd = nextPfd
        renderer = next
        readingAnew()
        reading = f
        stampsGen++
        if (kept != null) stampsKept(kept) else stampsUnknown()
        if (workFile != f) dropWork()
        workFile = f
        drawnByUs.clear()
        // (the callers that wrote the whole document into [f] say so: [asFile])
        asFile = false
        onlyTaken = false
    }

    /**
     * How the platform places path objects, measured on API 37: the annotation's rectangle is
     * mapped from page (display) coordinates to PDF space correctly, but the path points are mapped
     * without the visible box's offset (CropBox origin), and the object matrix is rebuilt as if
     * the page were upright. Display d → PDF u is u = L·d + t + c (L is its own inverse for the
     * four turns, t from the turn and display size, c the box origin); the path gets L·d + t, and
     * a matrix of scale k comes out with translation (1 − k)·h, h = (0, display height).
     */
    private class Placement(val l: FloatArray, val tx: Float, val ty: Float, val hd: Float, val cx: Float, val cy: Float) {
        fun lx(x: Float, y: Float) = l[0] * x + l[1] * y
        fun ly(x: Float, y: Float) = l[2] * x + l[3] * y

        /** Display point (page points, y down) → PDF space. */
        fun toUser(x: Float, y: Float) = floatArrayOf(lx(x, y) + tx + cx, ly(x, y) + ty + cy)

        /** PDF space → display point (L is its own inverse). */
        fun fromUser(x: Float, y: Float): FloatArray {
            val ux = x - tx - cx; val uy = y - ty - cy
            return floatArrayOf(lx(ux, uy), ly(ux, uy))
        }

        /** Shift (display points) to add to path points written 1/[k] times larger with scale [k]. */
        fun writeShift(k: Float): Pair<Float, Float> {
            val ax = (1 - k) * tx + cx
            val ay = (1 - k) * (ty - hd) + cy
            return lx(ax, ay) to ly(ax, ay)
        }

        /** Offset to add after scaling a read path by [k] when its matrix translation is ([mx], [my]). */
        fun readOffset(k: Float, mx: Float, my: Float): Pair<Float, Float> {
            // F·m + (1 − k)(h − t) − c, then L
            val ax = mx - (1 - k) * tx - cx
            val ay = -my + (1 - k) * (hd - ty) - cy
            return lx(ax, ay) to ly(ax, ay)
        }
    }

    private fun placement(index: Int, page: PdfRenderer.Page): Placement {
        val g = geometryOf(index)
        val rot = g[0].toInt()
        val wd = page.width.toFloat()
        val hd = page.height.toFloat()
        val wu = if (rot == 90 || rot == 270) hd else wd
        val hu = if (rot == 90 || rot == 270) wd else hd
        return when (rot) {
            90 -> Placement(floatArrayOf(0f, 1f, 1f, 0f), 0f, 0f, hd, g[1], g[2])
            180 -> Placement(floatArrayOf(-1f, 0f, 0f, 1f), wu, 0f, hd, g[1], g[2])
            270 -> Placement(floatArrayOf(0f, -1f, -1f, 0f), wu, hu, hd, g[1], g[2])
            else -> Placement(floatArrayOf(1f, 0f, 0f, -1f), 0f, hd, hd, g[1], g[2])
        }
    }

    /**
     * A stamp of ours as marks: made only of paths (one stroke each; several in one stamp are a
     * signature) or of one photo. Null when it holds anything else (another app's stamp).
     */
    @SuppressLint("NewApi")
    private fun stampStrokes(index: Int, page: PdfRenderer.Page, a: StampAnnotation): List<InkStroke>? {
        val all = a.objects
        val marks = all.filter { isMark(it) }
        // not ours (another app's, or from before the sign): never taken apart, left as it is
        if (marks.isEmpty()) return null
        val objs = all.filterNot { it in marks }
        if (objs.isEmpty()) return null
        val place = placement(index, page)
        val h = page.height.toFloat()
        if (objs.size == 1 && objs[0] is PdfPageImageObject) {
            val o = objs[0] as PdfPageImageObject
            val q = photoQuad(o, place, h) ?: return null
            val img = runCatching { wholePhoto(index, page, q, place) }
                .onFailure { android.util.Log.w("LumiliPDF", "whole photo p$index", it) }.getOrNull() ?: argb(o.bitmap)
            return listOf(InkStroke(index, InkTool.Pen, 0, 0f, q, smooth = false, image = img))
        }
        if (objs.any { it !is PdfPagePathObject }) return null
        val strokes = objs.mapNotNull { toStroke(index, it as PdfPagePathObject, place) }
        if (strokes.size != objs.size) return null
        return if (strokes.size > 1) strokes.map { it.signed() } else strokes
    }

    /**
     * The platform hands an image's placement over as a "device" matrix of the image's unit square
     * (y down) built from the PDF one Q with the page height H (image_object.cc,
     * GetPageToDeviceMatrix / SetDeviceToPageMatrix): a = Qa, b = −Qb, c = −Qc, d = Qd,
     * e = Qe + Qc, f = H − Qf − Qd. Q itself is in PDF space, so the page's turn and box origin
     * come in through [Placement.toUser].
     */
    private fun photoMatrix(pts: FloatArray, place: Placement, h: Float): Matrix {
        val tl = place.toUser(pts[0], pts[1]); val tr = place.toUser(pts[2], pts[3]); val bl = place.toUser(pts[6], pts[7])
        val qa = tr[0] - tl[0]; val qb = tr[1] - tl[1]
        val qc = tl[0] - bl[0]; val qd = tl[1] - bl[1]
        val qe = bl[0]; val qf = bl[1]
        return Matrix().apply { setValues(floatArrayOf(qa, -qc, qe + qc, -qb, qd, h - qf - qd, 0f, 0f, 1f)) }
    }

    /** Where an image object sits on the page: its corners (top left, top right, bottom right, bottom left). */
    @SuppressLint("NewApi")
    private fun photoQuad(o: PdfPageImageObject, place: Placement, h: Float): FloatArray? {
        val v = o.matrix ?: return null
        val m = when (v.size) {
            9 -> v
            6 -> floatArrayOf(v[0], v[2], v[4], v[1], v[3], v[5], 0f, 0f, 1f)
            else -> return null
        }
        val qa = m[0]; val qc = -m[1]; val qe = m[2] - qc
        val qb = -m[3]; val qd = m[4]; val qf = h - m[5] - qd
        // corners of the unit square (y up): top left (0, 1), top right, bottom right, bottom left
        val user = floatArrayOf(qc + qe, qd + qf, qa + qc + qe, qb + qd + qf, qa + qe, qb + qf, qe, qf)
        val pts = FloatArray(8)
        for (k in 0 until 4) {
            val d = place.fromUser(user[k * 2], user[k * 2 + 1])
            pts[k * 2] = d[0]; pts[k * 2 + 1] = d[1]
        }
        return pts
    }

    /**
     * Photos as they were put into the pages this time (page → corners, picture). The platform hands
     * a stamp's picture over only as far as the stamp's box shows it, the rest transparent (and on
     * a turned photo not even that part right): a photo reaching past its page would lose the
     * rest at the next save. So it is taken from here, or else from the file ([PdfStampFix.photos]).
     */
    private val photoBook = java.util.concurrent.ConcurrentHashMap<Int, MutableList<Pair<FloatArray, Bitmap>>>()

    private fun keepPhoto(page: Int, q: FloatArray, bmp: Bitmap) {
        val l = photoBook.getOrPut(page) { ArrayList() }
        synchronized(l) {
            l.removeAll { sameQuad(it.first, q) }
            l += q.copyOf() to bmp
        }
    }

    private fun sameQuad(a: FloatArray, b: FloatArray) = a.size >= 8 && b.size >= 8 && (0 until 8).all { kotlin.math.abs(a[it] - b[it]) < 0.5f }

    /**
     * [a] is [b] moved a little, all corners alike: the platform turns its page height into whole
     * points (594.96 → 594) where the file has the real one, so a photo read through it sits up to
     * a point off from the same photo read from the file.
     */
    private fun shiftedQuad(a: FloatArray, b: FloatArray): Boolean {
        if (a.size < 8 || b.size < 8) return false
        val dx = a[0] - b[0]; val dy = a[1] - b[1]
        if (kotlin.math.abs(dx) > 1.5f || kotlin.math.abs(dy) > 1.5f) return false
        return (0 until 4).all { k -> kotlin.math.abs(a[k * 2] - b[k * 2] - dx) < 0.5f && kotlin.math.abs(a[k * 2 + 1] - b[k * 2 + 1] - dy) < 0.5f }
    }

    /** The whole picture of the photo with corners [q] on page [index]; null when the platform's is all of it. */
    @SuppressLint("NewApi")
    private fun wholePhoto(index: Int, page: PdfRenderer.Page, q: FloatArray, place: Placement): Bitmap? {
        photoBook[index]?.let { l -> synchronized(l) { l.firstOrNull { sameQuad(it.first, q) }?.second } }?.let { return it }
        // all on the page: nothing cut off
        val w = page.width + 0.5f; val h = page.height + 0.5f
        if ((0 until 4).all { k -> q[k * 2] in -0.5f..w && q[k * 2 + 1] in -0.5f..h }) return null
        var best: PdfStampFix.Photo? = null
        var bestErr = Float.MAX_VALUE
        val photos = readFrom?.let { PdfStampFix.photos(it, index) } ?: plainFileBytes().use { PdfStampFix.photos(it, index) }
        for (ph in photos) {
            val m = ph.m
            val user = floatArrayOf(m[2] + m[4], m[3] + m[5], m[0] + m[2] + m[4], m[1] + m[3] + m[5], m[0] + m[4], m[1] + m[5], m[4], m[5])
            val d = FloatArray(8)
            for (k in 0 until 4) {
                val p = place.fromUser(user[k * 2], user[k * 2 + 1])
                d[k * 2] = p[0]; d[k * 2 + 1] = p[1]
            }
            if (!shiftedQuad(d, q)) continue
            val err = (0 until 8).maxOf { kotlin.math.abs(d[it] - q[it]) }
            if (err < bestErr) { best = ph; bestErr = err }
        }
        val ph = best ?: return null
        val b = Bitmap.createBitmap(ph.argb, ph.width, ph.height, Bitmap.Config.ARGB_8888)
        keepPhoto(index, q, b)
        return b
    }

    /** While [takeAround] reads: the open document as written out, which the file may not be yet. */
    @Volatile private var readFrom: PdfBytes? = null

    private fun argb(bmp: Bitmap): Bitmap =
        if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, false)

    @SuppressLint("NewApi")
    private fun toStroke(page: Int, o: PdfPagePathObject, place: Placement): InkStroke? {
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
            val vals = FloatArray(9).also { m.getValues(it) }
            k = kotlin.math.sqrt(kotlin.math.abs(vals[Matrix.MSCALE_X] * vals[Matrix.MSCALE_Y]))
            if (vals[Matrix.MSKEW_X] == 0f && vals[Matrix.MSKEW_Y] == 0f) {
                // undo the platform's placement (see Placement): scale, then the measured offset
                val (ox, oy) = place.readOffset(k, vals[Matrix.MTRANS_X], vals[Matrix.MTRANS_Y])
                path.transform(Matrix().apply { setScale(k, k); postTranslate(ox, oy) })
            } else {
                path.transform(m)
            }
        } else if (extent > 3000f) {
            path.transform(Matrix().apply { setScale(1f / PRECISION, 1f / PRECISION) })
            k = 1f / PRECISION
        }
        if (o.renderMode == PdfPagePathObject.RENDER_MODE_FILL) {
            // text outlines: kept as one piece
            return InkStroke(page, InkTool.Pen, o.fillColor or (0xFF shl 24), 0f, FloatArray(0), shape = path, fill = true)
        }
        val filled = o.renderMode == PdfPagePathObject.RENDER_MODE_FILL_STROKE
        if (o.renderMode != PdfPagePathObject.RENDER_MODE_STROKE && !filled) return null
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
        return InkStroke(page, tool, color or (0xFF shl 24), w, pts, smooth = false, fill = filled)
    }

    /**
     * This app's sign inside each of its stamps: a filled path that goes out along a staircase and
     * back the same way, so it encloses nothing and paints nothing. Its legs' lengths spell
     * [MARK_CODE] ("liuli" and the version), 0.01 pt a unit (about 3 × 2 pt in all), from the mark's own first point: a
     * reader that paints a pixel for it paints it in the mark's own colour, on the mark. Only
     * stamps carrying it are taken apart for editing (anything else is left as it is).
     *
     * Read back by the legs' lengths relative to one another (so the page's turn and the 1/100
     * matrix change nothing), in order, out and back: no other app's path matches by chance. A
     * path rather than text or the annotation's own entries: the platform can write neither
     * (and a text object in a stamp takes its reader down). If another program drops it, the stamp
     * only stops being editable here; nothing is lost. Never fails the save.
     */
    @SuppressLint("NewApi")
    private fun markOf(s: InkStroke, up: Matrix, down: Matrix): PdfPagePathObject? = runCatching {
        val at = FloatArray(2)
        val img = s.image
        val color = if (img != null) {
            at[0] = s.pts[0]; at[1] = s.pts[1]
            img.getPixel(0, 0) or (0xFF shl 24)
        } else {
            val a = s.path.approximate(0.5f)
            if (a.size >= 3) { at[0] = a[1]; at[1] = a[2] } else { at[0] = s.bounds.left; at[1] = s.bounds.top }
            s.argb
        }
        // a staircase: across, down, across… (no leg lines up with the next). Written 100× larger, a
        // unit is one whole step there: the engine rounds every corner alike, so the legs stay exact
        val pts = ArrayList<FloatArray>()
        // on that grid from the start
        var x = kotlin.math.round(at[0] * PRECISION) / PRECISION; var y = kotlin.math.round(at[1] * PRECISION) / PRECISION
        pts += floatArrayOf(x, y)
        MARK_CODE.forEachIndexed { k, c ->
            if (k % 2 == 0) x += c * MARK_UNIT else y += c * MARK_UNIT
            pts += floatArrayOf(x, y)
        }
        val p = android.graphics.Path().apply {
            moveTo(pts[0][0], pts[0][1])
            for (k in 1 until pts.size) lineTo(pts[k][0], pts[k][1])
            for (k in pts.size - 2 downTo 0) lineTo(pts[k][0], pts[k][1])
            close()
            transform(up)
        }
        PdfPagePathObject(p).apply {
            setFillColor(color)
            setRenderMode(PdfPagePathObject.RENDER_MODE_FILL)
            setMatrix(down)
        }
    }.onFailure { android.util.Log.w("LumiliPDF", "stamp mark", it) }.getOrNull()

    /** The sign written by [markOf], as read back (see there). */
    @SuppressLint("NewApi")
    private fun isMark(o: PdfPageObject): Boolean = runCatching {
        if (o !is PdfPagePathObject || o.renderMode != PdfPagePathObject.RENDER_MODE_FILL) return false
        val a = o.toPath().approximate(0.01f)
        // its corners, in order (repeated points dropped: the engine merges them, the closing one too)
        val v = ArrayList<FloatArray>()
        var k = 0
        while (k + 2 < a.size) {
            val px = a[k + 1]; val py = a[k + 2]
            val last = v.lastOrNull()
            if (last == null || kotlin.math.abs(last[0] - px) > 1e-3f || kotlin.math.abs(last[1] - py) > 1e-3f) v += floatArrayOf(px, py)
            k += 3
        }
        val n = MARK_CODE.size
        if (v.size != 2 * n + 1) return false
        val legs = FloatArray(n) { kotlin.math.hypot(v[it + 1][0] - v[it][0], v[it + 1][1] - v[it][1]) }
        if (legs[0] <= 0f) return false
        // a corner may round a step the other way (seen: up to 1.2 units off): 2.5 units either way
        // (the version steps by 20)
        val unit = legs.sum() / MARK_CODE.sum()
        val tol = unit * 2.5f
        // back the same way
        for (i in 0..n) {
            val f = v[i]; val b = v[2 * n - i]
            if (kotlin.math.hypot(f[0] - b[0], f[1] - b[1]) > tol) return false
        }
        MARK_CODE.indices.all { kotlin.math.abs(legs[it] - MARK_CODE[it] * unit) <= tol }
    }.getOrDefault(false)

    /** Copies of a mark for the other pages it reaches (see InkSession.ghostsOf), written along with it. */
    @Volatile var ghostsOf: ((InkStroke) -> List<InkStroke>)? = null


    /** Adds [strokes0] (and their copies on other pages) to the open document; the pages written on. */
    private fun applyInk(strokes0: List<InkStroke>): Set<Int> {
        val g = ghostsOf
        // a copy right after its mark: each page gets them in the marks' own order, so one mark
        // over another is over it on every page both reach
        val own = strokes0.filter { it.other == null }
        // each copy's mark
        val homes = java.util.IdentityHashMap<InkStroke, InkStroke>()
        val strokes = if (g == null) own else own.flatMap { st ->
            listOf(st) + runCatching { g(st) }.getOrDefault(emptyList()).onEach { homes[it] = st }
        }
        val byPage = strokes.groupBy { it.page }
        if (byPage.isNotEmpty()) { asFile = false; onlyTaken = false }
        // the stamp layer is of pages other apps' stamps are on too; pages with ours alone never
        // get one (the viewer draws ours, see drawnByUs)
        val t = textStamps
        if (byPage.keys.any { t == null || it !in t.indices || t[it] != 0 }) stampsGen++
        for ((index, list) in byPage) {
            renderer.openPage(index).use { page ->
                // (before anything is put there: the page as the file has it)
                val sh = shadowOf(index)
                // (the engine puts a new one at the end of the page's list; the number it gives
                // back is no position, see shadow)
                var kept = 0
                var all = 0
                stampsOnto(page, index, list) { _, marks ->
                    val k = sh?.let { keptIn(it, marks, homes) }
                    all++
                    if (k != null) kept++
                    sh?.list?.add(k ?: marks)
                }
                android.util.Log.i("LumiliPDF", "put onto p$index: $all stamps, $kept as the file has them")
            }
        }
        return byPage.keys
    }

    /**
     * The file's own stamp for [marks], just put back onto [sh]'s page, when they are as they were
     * taken off ([Shadow.taken]): the same strokes, locked or not as then; for a copy of a mark
     * ([homes]), its mark unchanged on its own page and a copy taken off here in the same place.
     * Null: written anew. Each taken stamp stands for one put back at most.
     */
    private fun keptIn(sh: Shadow, marks: List<InkStroke>, homes: Map<InkStroke, InkStroke>): Int? {
        val free = marks.isNotEmpty() && marks.all { it.free }
        val home = marks.singleOrNull()?.let { homes[it] }
        val t = if (home == null) sh.taken.firstOrNull { !it.used && it.free == free && sameMarks(it, marks) }
        else {
            val hs = shadow[home.page] ?: return null
            if (hs.taken.none { it.free == home.free && sameMarks(it, listOf(home)) }) return null
            sh.taken.firstOrNull { !it.used && it.free == free && sameCopy(it, marks[0]) }
        } ?: return null
        t.used = true
        return t.entry
    }

    /**
     * [list] (marks on page [index]) as our stamps onto [page]: the open document's, or one like it
     * that the stamps are written into alone ([madePage]). One stamp each, a signature's strokes in
     * one (last); [added] after each, with where it went in the page's annotations and the marks it holds.
     */
    @SuppressLint("NewApi")
    private fun stampsOnto(page: PdfRenderer.Page, index: Int, list: List<InkStroke>, added: (Int, List<InkStroke>) -> Unit) {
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
        val (sx, sy) = placement(index, page).writeShift(1f / PRECISION)
        up.preTranslate(sx, sy)
        val down = Matrix().apply { setScale(1f / PRECISION, 1f / PRECISION) }
        val place = placement(index, page)
        // A stamp's picture is cut off at its rect (its /BBox). Each page's copy of a mark
        // reaching past it gets a rect ending at the page: other readers draw stamps past
        // the page edge too (Preview: over the gap and the next page, out of line with the
        // copy there), and that way every page shows just its own part.
        fun onPage(r: RectF) = RectF(r).apply { if (!intersect(0f, 0f, page.width.toFloat(), page.height.toFloat())) set(r) }
        // a signature's strokes go into one stamp (so it reads back as one)
        val sigObjs = ArrayList<PdfPagePathObject>()
        val sigBounds = RectF()
        for (s in list) {
            val img = s.image
            if (img != null) {
                val h = page.height.toFloat()
                val c = s.crop
                val shown = if (c == null) img else {
                    val x0 = (c[0] * img.width).roundToInt().coerceIn(0, img.width - 1)
                    val y0 = (c[1] * img.height).roundToInt().coerceIn(0, img.height - 1)
                    val x1 = (c[2] * img.width).roundToInt().coerceIn(x0 + 1, img.width)
                    val y1 = (c[3] * img.height).roundToInt().coerceIn(y0 + 1, img.height)
                    Bitmap.createBitmap(img, x0, y0, x1 - x0, y1 - y0)
                }
                val obj = PdfPageImageObject(shown).apply { setMatrix(photoMatrix(s.pts, place, h)) }
                keepPhoto(index, s.pts, shown)
                val b = RectF(s.bounds).also { toPdf.mapRect(it) }
                // a cropped photo is saved as just the part shown: the rest is gone from then on
                added(page.addPageAnnotation(StampAnnotation(onPage(b)).apply { addObject(obj); markOf(s, up, down)?.let { addObject(it) } }), listOf(s))
                applied += s
                continue
            }
            // The platform writes a closed subpath as a plain line back to its start, so the
            // last corner would get two flat ends: run on along the first edge instead.
            val pts = s.pts
            val closed = s.shape == null && !s.smooth && pts.size >= 8 &&
                kotlin.math.hypot(pts[pts.size - 2] - pts[0], pts[pts.size - 1] - pts[1]) < 0.01f
            val src = if (closed) {
                android.graphics.Path().apply {
                    moveTo(pts[0], pts[1])
                    var i = 2
                    while (i + 1 < pts.size) { lineTo(pts[i], pts[i + 1]); i += 2 }
                    lineTo(pts[2], pts[3])
                }
            } else s.path
            val path = android.graphics.Path(src).apply { transform(up) }
            val obj = PdfPagePathObject(path).apply {
                if (s.fill && s.shape == null) {
                    // a filled shape: filled and outlined (so it reads back as a shape)
                    setFillColor(s.argb)
                    setStrokeColor(s.argb)
                    setStrokeWidth(s.width * PRECISION)
                    setRenderMode(PdfPagePathObject.RENDER_MODE_FILL_STROKE)
                } else if (s.fill) {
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
            if (s.sig) {
                if (sigObjs.isEmpty()) sigBounds.set(b) else sigBounds.union(b)
                sigObjs += obj
            } else {
                added(page.addPageAnnotation(StampAnnotation(onPage(b)).apply { addObject(obj); markOf(s, up, down)?.let { addObject(it) } }), listOf(s))
            }
            applied += s
        }
        // (a one-stroke signature reads back as an ordinary stroke)
        if (sigObjs.isNotEmpty()) {
            added(
                page.addPageAnnotation(
                    StampAnnotation(onPage(sigBounds)).apply {
                        sigObjs.forEach { addObject(it) }
                        markOf(list.first { it.sig }, up, down)?.let { addObject(it) }
                    },
                ),
                list.filter { it.sig },
            )
        }
    }

    private val holdLock = Any()
    private var holds = 0
    private var closeAsked = false

    /**
     * Keeps the document open until [release]: closed meanwhile (the reader left), it closes
     * then. For work started from the reader that must finish (a copy being saved, 另存).
     */
    fun hold() = synchronized(holdLock) { holds++ }

    /** Held now ([hold]): a copy being saved, say. */
    val held get() = synchronized(holdLock) { holds > 0 }

    fun release() {
        val now = synchronized(holdLock) { holds--; holds == 0 && closeAsked }
        if (now) close()
    }

    override fun close() {
        synchronized(holdLock) {
            if (holds > 0) { closeAsked = true; return }
        }
        if (closed) return
        closed = true
        executor.execute {
            dropLayers()
            runCatching { renderer.close() }
            runCatching { pfd.close() }
            workFile?.delete()
            steps.forEach { it.delta?.delete() }
            historyBase?.delete()
            // a copy still waiting stays for the next time the file is opened
            if (!waiting) copyFile?.delete()
        }
        executor.shutdown()
    }

    companion object {
        /** As [RENDER_PARAMS] without stamps: our markup on the page is drawn by the viewer (see [drawnByUs]). */
        private val NO_STAMPS: RenderParams = RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY)
            .setRenderFlags(
                RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS or RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS or
                    RenderParams.FLAG_RENDER_FREETEXT_ANNOTATIONS,
            )
            .build()

        /** Only the stamps (for the layer 深色背景 leaves unfiltered, see [darkLayers]). */
        private val STAMPS_ONLY: RenderParams = RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY)
            .setRenderFlags(RenderParams.FLAG_RENDER_STAMP_ANNOTATIONS)
            .build()

        /** Display rendering with annotations drawn (ours and other apps' highlights, notes, stamps). */
        internal val RENDER_PARAMS: RenderParams = RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY)
            .setRenderFlags(
                RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS or RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS or
                    RenderParams.FLAG_RENDER_STAMP_ANNOTATIONS or RenderParams.FLAG_RENDER_FREETEXT_ANNOTATIONS,
            )
            .build()

        /** Work on a file still going on after its reader was left ([finishLater]), by the file's URI. */
        private val finishing = java.util.concurrent.ConcurrentHashMap<Uri, kotlinx.coroutines.Job>()

        /**
         * [job] writes into [uri] (its copy, then the file) after the reader has left it: the file
         * opened again meanwhile is opened once that is done ([open] waits), not halfway.
         */
        fun finishLater(uri: Uri, job: kotlinx.coroutines.Job) {
            finishing[uri] = job
            job.invokeOnCompletion { finishing.remove(uri, job) }
        }

        suspend fun open(context: Context, uri: Uri, password: String?): PdfDoc =
            withContext(Dispatchers.IO) {
                finishing[uri]?.join()
                sweepCache(context)
                runCatching { WorkCopy.sweep(context) }
                // a copy waiting for the same file under another link is this one's (once what is
                // being written back, it may be that one, is done)
                runCatching {
                    FileInfo.devicePath(context, uri)?.let { path ->
                        finishing.values.toList().forEach { it.join() }
                        WorkCopy.adoptTwin(context, uri, path, lazy { FileInfo.signature(context, uri) })
                    }
                }
                // saved into a copy last time and never written back (the app was closed first): that is the document
                val waiting = WorkCopy.pending(context, uri, repair = true)
                val sig = waiting?.sig ?: FileInfo.signature(context, uri)
                val pfd = if (waiting != null) ParcelFileDescriptor.open(waiting.file, ParcelFileDescriptor.MODE_READ_ONLY) else seekablePfd(context, uri)
                // the file says so itself: a password at hand (the file was encrypted when it was
                // last opened, 解密 since) makes no file encrypted, all of it would be taken for
                // encrypted text (decrypted for every save, our stamp fixes failing)
                val encrypted = try {
                    hasEncryptDict(pfd) || (password != null && encryptedByTrailer(pfd))
                } catch (e: Throwable) {
                    runCatching { pfd.close() }
                    throw e
                }
                val pw = if (encrypted) password else null
                val renderer = try {
                    openRenderer(pfd, pw)
                } catch (e: Exception) {
                    runCatching { pfd.close() }
                    throw e
                }
                PdfDoc(
                    pfd, renderer, pw, context.applicationContext,
                    if (waiting != null) Uri.fromFile(waiting.file) else uri,
                    encrypted,
                    uri, waiting?.file, sig,
                )
            }

        /** Page annotations take top-left page coordinates (verified on API 37); kept for clarity. */
        private const val INK_FLIP_Y = false

        /**
         * A new file in the cache, its name never used before: two documents open at once (another
         * window, a file opened from another app) never write over each other's working copies.
         */
        internal fun cacheFile(context: Context, kind: String): File = File.createTempFile("$kind-", ".pdf", context.cacheDir)

        /**
         * Working copies left behind by a document that never closed (the app killed meanwhile):
         * gone after a week; one still in use is not that old (a document open for a week aside).
         */
        private fun sweepCache(context: Context) {
            val week = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
            val kinds = listOf("work-", "delta-", "save-", "copy-", "protect-", "stream-", "plain-")
            context.cacheDir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.endsWith(".pdf") && kinds.any { f.name.startsWith(it) } && f.lastModified() < week) f.delete()
            }
        }

        /**
         * The sign in our stamps (see markOf): its legs' lengths, in [MARK_UNIT]s: "liuli" in ASCII,
         * then 20 × the sign's version. Never changed once files carry it.
         */
        private const val MARK_VERSION = 1
        private val MARK_CODE = ("liuli".map { it.code } + MARK_VERSION * 20).toIntArray()

        /** One unit of [MARK_CODE], in page points: one whole step once written [PRECISION] times larger. */
        private const val MARK_UNIT = 0.01f // 1 / PRECISION

        /** How many page edits 管理页面 can undo. */
        const val MAX_PAGE_UNDO = 30

        /** Path coordinates are written this many times larger (see applyInk). */
        private const val PRECISION = 100f

        private fun seekablePfd(context: Context, uri: Uri): ParcelFileDescriptor {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: error("can't open the file")
            if (isSeekable(pfd)) return pfd
            // Some providers hand out pipes; PdfRenderer needs a seekable file.
            runCatching { pfd.close() }
            val tmp = cacheFile(context, "stream")
            try {
                context.contentResolver.openInputStream(uri)!!.use { input ->
                    tmp.outputStream().use { input.copyTo(it, 1 shl 16) }
                }
                return ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
            } finally {
                // read through the descriptor alone from here: the name goes, the bytes stay while it is open
                tmp.delete()
            }
        }

        /**
         * The renderer gets a duplicate of [pfd], its own: it takes the descriptor it is given (on
         * newer versions it is no longer valid right after), and [fileBytes] reads through ours.
         * The caller still closes [pfd], as before.
         */
        private fun openRenderer(pfd: ParcelFileDescriptor, password: String?): PdfRenderer {
            val own = pfd.dup()
            return try {
                if (password == null) PdfRenderer(own)
                else PdfRenderer(own, LoadParams.Builder().setPassword(password).build())
            } catch (e: SecurityException) {
                runCatching { own.close() }
                throw PasswordRequiredException()
            } catch (e: Throwable) {
                runCatching { own.close() }
                throw e
            }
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

        /**
         * The trailer, found through the cross-references ([PdfDecryptor.isEncrypted]: only those
         * and the trailer are read), names /Encrypt; true when it cannot be read. For when
         * [hasEncryptDict], looking at the head and tail alone, did not see it.
         */
        private fun encryptedByTrailer(pfd: ParcelFileDescriptor): Boolean {
            val s = ParcelFileDescriptor.AutoCloseInputStream(pfd.dup())
            val b = try {
                PdfBytes.open(s.channel, s)
            } catch (e: Throwable) {
                runCatching { s.close() }
                return true
            }
            return b.use { PdfDecryptor.isEncrypted(it) }
        }

        private fun isSeekable(pfd: ParcelFileDescriptor): Boolean = try {
            Os.lseek(pfd.fileDescriptor, 0, OsConstants.SEEK_SET)
            true
        } catch (e: ErrnoException) {
            false
        }
    }
}

/** A page edit stopped because the device's storage is full; nothing was changed. */
class PagesNoSpace : java.io.IOException("no space")

/** A page edit stopped because the document did not fit in memory; nothing was changed. */
class PagesNoMemory : java.io.IOException("no memory")

/**
 * [bmp] as the engine drew it on a clear bitmap, made right for drawing. The engine writes its
 * colours as they are, with the alpha beside them (not premultiplied), where Android takes them
 * as premultiplied: a see-through pixel the engine left white (as it does around a turned
 * picture with a soft mask, the whole box the picture's corners are in) would then draw white.
 * Only for a clear bitmap: on an opaque one (the pages) it makes no difference.
 */
internal fun premultiplied(bmp: Bitmap): Bitmap {
    val w = bmp.width
    val row = IntArray(w)
    for (y in 0 until bmp.height) {
        // read as they are (not premultiplied: nothing converted), written back premultiplied
        bmp.isPremultiplied = false
        bmp.getPixels(row, 0, w, 0, y, w, 1)
        bmp.isPremultiplied = true
        bmp.setPixels(row, 0, w, 0, y, w, 1)
    }
    return bmp
}

/**
 * A page that is dark of itself: its average brightness, over a grid of samples, is below 0.4
 * (paper is about 1, a page saved with 深色背景 about 0.1).
 */
internal fun mostlyDark(bmp: Bitmap): Boolean {
    val n = 40
    val row = IntArray(bmp.width)
    var sum = 0f
    var count = 0
    for (gy in 0 until n) {
        val y = ((gy + 0.5f) / n * bmp.height).toInt().coerceIn(0, bmp.height - 1)
        bmp.getPixels(row, 0, bmp.width, 0, y, bmp.width, 1)
        for (gx in 0 until n) {
            val c = row[((gx + 0.5f) / n * bmp.width).toInt().coerceIn(0, bmp.width - 1)]
            sum += (0.2126f * (c shr 16 and 0xFF) + 0.7152f * (c shr 8 and 0xFF) + 0.0722f * (c and 0xFF)) / 255f
            count++
        }
    }
    return sum / count < 0.4f
}
