package app.glasspdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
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
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
) : Closeable {

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pdf-render").apply { priority = Thread.NORM_PRIORITY + 1 }
    }
    private val dispatcher = executor.asCoroutineDispatcher()

    @Volatile
    private var closed = false

    val pageCount: Int = renderer.pageCount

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
        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        bmp
    }

    /** Renders a region: [matrix] maps page points to bitmap pixels. */
    suspend fun renderRegion(index: Int, width: Int, height: Int, matrix: Matrix): Bitmap =
        withPage(index) { page ->
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            page.render(bmp, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bmp
        }

    /** Each match is a list of rects (a match may wrap lines), in page points. */
    suspend fun search(index: Int, query: String): List<List<RectF>> = withPage(index) { page ->
        page.searchText(query).map { it.bounds }
    }

    override fun close() {
        if (closed) return
        closed = true
        executor.execute {
            runCatching { renderer.close() }
            runCatching { pfd.close() }
        }
        executor.shutdown()
    }

    companion object {
        suspend fun open(context: Context, uri: Uri, password: String?): PdfDoc =
            withContext(Dispatchers.IO) {
                var pfd = context.contentResolver.openFileDescriptor(uri, "r")
                    ?: error("无法打开文件")
                if (!isSeekable(pfd)) {
                    // Some providers hand out pipes; PdfRenderer needs a seekable file.
                    runCatching { pfd.close() }
                    val tmp = File(context.cacheDir, "stream.pdf")
                    context.contentResolver.openInputStream(uri)!!.use { input ->
                        tmp.outputStream().use { input.copyTo(it, 1 shl 16) }
                    }
                    pfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
                }
                val renderer = try {
                    if (password == null) {
                        PdfRenderer(pfd)
                    } else {
                        PdfRenderer(pfd, LoadParams.Builder().setPassword(password).build())
                    }
                } catch (e: SecurityException) {
                    runCatching { pfd.close() }
                    throw PasswordRequiredException()
                } catch (e: Exception) {
                    runCatching { pfd.close() }
                    throw e
                }
                PdfDoc(pfd, renderer)
            }

        private fun isSeekable(pfd: ParcelFileDescriptor): Boolean = try {
            Os.lseek(pfd.fileDescriptor, 0, OsConstants.SEEK_SET)
            true
        } catch (e: ErrnoException) {
            false
        }
    }
}
