package app.lumilipdf

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File

/**
 * What 分享 sends when the file is sent without its old versions (PdfDoc.writeClean): a copy in
 * cache/share/<n>/<the file's name>, read-only, to whoever the share gives it to. The copy of the
 * share before is left a day (the other app may still be reading it), then goes.
 */
class ShareProvider : ContentProvider() {
    companion object {
        private const val DAY = 24L * 3600 * 1000

        private fun dir(context: Context) = File(context.cacheDir, "share")

        /** A new, empty place for the file [name]; earlier ones over a day old go. */
        fun newFile(context: Context, name: String): File {
            val root = dir(context)
            val old = System.currentTimeMillis() - DAY
            root.listFiles()?.forEach { if (it.lastModified() < old) it.deleteRecursively() }
            val d = File(root, System.nanoTime().toString(36)).apply { mkdirs() }
            val safe = name.replace('/', '_').ifBlank { "document.pdf" }
            return File(d, if (safe.endsWith(".pdf", ignoreCase = true)) safe else "$safe.pdf")
        }

        fun uriFor(context: Context, f: File): Uri = Uri.Builder().scheme("content")
            .authority(context.packageName + ".share")
            .appendPath(f.parentFile!!.name).appendPath(f.name).build()
    }

    /** The file [uri] names, only ever one under cache/share. */
    private fun fileOf(uri: Uri): File? {
        val segs = uri.pathSegments
        if (segs.size != 2) return null
        val root = dir(context!!).canonicalFile
        val f = File(File(root, segs[0]), segs[1]).canonicalFile
        return if (f.parentFile?.parentFile == root && f.isFile) f else null
    }

    override fun onCreate() = true

    override fun getType(uri: Uri) = "application/pdf"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val f = fileOf(uri) ?: throw java.io.FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val f = fileOf(uri)
        return MatrixCursor(cols, 1).apply {
            if (f != null) addRow(cols.map {
                when (it) {
                    OpenableColumns.DISPLAY_NAME -> f.name
                    OpenableColumns.SIZE -> f.length()
                    else -> null
                }
            })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
}
