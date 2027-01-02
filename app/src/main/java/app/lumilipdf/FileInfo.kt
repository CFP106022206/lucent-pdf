package app.lumilipdf

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class FileBasics(val name: String, val size: Long, val modified: Long?, val location: String)

object FileInfo {

    /**
     * What tells whether the file was changed meanwhile (by another app or window): its size and a
     * hash of its last 64 KB. Any save rewrites a PDF or appends to its end, so the tail changes;
     * unlike the provider's modified time, which some bring up to date only later. Null when the
     * file cannot be read that way (then nothing is compared).
     */
    fun signature(context: Context, uri: Uri): String? = runCatching {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return@runCatching null
        android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            val size = pfd.statSize
            if (size < 0) return@runCatching null
            val ch = input.channel
            ch.position(maxOf(0L, size - 65536))
            val md = java.security.MessageDigest.getInstance("SHA-1")
            val buf = java.nio.ByteBuffer.allocate(1 shl 16)
            while (ch.read(buf) > 0) {
                buf.flip()
                md.update(buf)
                buf.clear()
            }
            "$size:" + md.digest().joinToString("") { "%02x".format(it) }
        }
    }.getOrNull()

    private const val EXTERNAL_DOCS = "com.android.externalstorage.documents"

    /** Where volume [vol] (primary, or a card's id such as 1A2B-3C4D) is mounted. */
    private fun volumeRoot(vol: String) = if (vol == "primary") "/storage/emulated/0" else "/storage/$vol"

    /** The system file picker's document id (primary:Download/a.pdf) as a path on the device. */
    private fun volumePath(id: String): String? {
        val vol = id.substringBefore(':', "")
        if (vol.isEmpty()) return null
        return volumeRoot(vol) + "/" + id.substringAfter(':')
    }

    /**
     * Where the file is on the device (/storage/emulated/0/Download/a.pdf), as far as its link
     * tells: a file path, the system file picker's documents, media and downloads items, or a file
     * provider's path under shared storage (a file manager hands over external_files/Download/a.pdf).
     * A guess for other providers: only used to find the same file, whose bytes are compared too.
     */
    fun devicePath(context: Context, uri: Uri): String? = runCatching {
        if (uri.scheme == "file") return@runCatching uri.path
        if (uri.scheme != "content") return@runCatching null
        if (DocumentsContract.isDocumentUri(context, uri)) {
            val id = DocumentsContract.getDocumentId(uri)
            if (uri.authority == EXTERNAL_DOCS) return@runCatching volumePath(id)
            if (id.startsWith("raw:")) return@runCatching id.removePrefix("raw:")
        }
        mediaPath(context, uri)?.let { return@runCatching it }
        // a file provider: /<its name for the root>/<path under it>
        val segs = uri.pathSegments
        if (segs.size < 2) return@runCatching null
        val rest = segs.drop(1).joinToString("/")
        if (rest.startsWith("storage/")) "/$rest" else "/storage/emulated/0/$rest"
    }.getOrNull()

    private fun mediaPath(context: Context, uri: Uri): String? = runCatching {
        val media = if (uri.authority == android.provider.MediaStore.AUTHORITY) uri
        else android.provider.MediaStore.getMediaUri(context, uri) ?: return null
        val cols = arrayOf(
            android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
            android.provider.MediaStore.MediaColumns.DISPLAY_NAME,
            android.provider.MediaStore.MediaColumns.VOLUME_NAME,
        )
        context.contentResolver.query(media, cols, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return null
            val rel = c.getString(0)?.trim('/') ?: return null
            val name = c.getString(1) ?: return null
            val vol = c.getString(2).orEmpty()
            val root = if (vol.isEmpty() || vol == android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY) volumeRoot("primary")
            else volumeRoot(vol.uppercase(Locale.ROOT))
            "$root/$rel/$name"
        }
    }.getOrNull()

    /**
     * The same file through a link this app may write (kept from when it was opened with 打开 PDF
     * or chosen in the system file picker), when [uri] only lets it read (a file manager hands a
     * file over for reading). The same place on the device and the same bytes; null if there is none.
     */
    fun writableTwin(context: Context, uri: Uri): Uri? {
        val path = devicePath(context, uri) ?: return null
        val sig = signature(context, uri) ?: return null
        for (perm in context.contentResolver.persistedUriPermissions) {
            if (!perm.isWritePermission || perm.uri == uri) continue
            val cand = runCatching { twinIn(context, perm.uri, path) }.getOrNull() ?: continue
            if (signature(context, cand) == sig) return cand
        }
        return null
    }

    /**
     * Whether [other] is the file [uri] is, reached another way: the same place on the device
     * ([path], [uri]'s) and the same bytes (the size and the last 64 KB, [signature]; [sig] is
     * [uri]'s, worked out once by the caller). False when either cannot be told (no path for a
     * cloud file, [other] no longer readable).
     */
    fun sameFile(context: Context, other: Uri, path: String, sig: Lazy<String?>): Boolean {
        if (devicePath(context, other) != path) return false
        val s = sig.value ?: return false
        return signature(context, other) == s
    }

    /** [granted] itself if it is the file at [path], or the file in it if it is a folder holding [path]. */
    private fun twinIn(context: Context, granted: Uri, path: String): Uri? {
        if (DocumentsContract.isTreeUri(granted)) {
            if (granted.authority != EXTERNAL_DOCS) return null
            val treeId = DocumentsContract.getTreeDocumentId(granted)
            val treePath = volumePath(treeId)?.trimEnd('/') ?: return null
            if (!path.startsWith("$treePath/")) return null
            val vol = treeId.substringBefore(':')
            return DocumentsContract.buildDocumentUriUsingTree(granted, vol + ":" + path.removePrefix(volumeRoot(vol) + "/"))
        }
        return if (devicePath(context, granted) == path) granted else null
    }

    /** The folder holding [uri] in the system file picker, to open it there; null when not known. */
    fun pickerFolder(context: Context, uri: Uri): Uri? {
        val path = devicePath(context, uri) ?: return null
        val root = volumeRoot("primary")
        if (!path.startsWith("$root/")) return null
        val folder = path.removePrefix("$root/").substringBeforeLast('/', "")
        return DocumentsContract.buildDocumentUri(EXTERNAL_DOCS, "primary:$folder")
    }

    /**
     * The file is there but this app may not read it: the access it was given has ended (a file
     * handed over by another app for one look), or a file:// path outside what it may read.
     */
    fun isNoAccess(e: Throwable): Boolean {
        var t: Throwable? = e
        while (t != null) {
            if (t is SecurityException) return true
            val m = t.message.orEmpty()
            if ("EACCES" in m || "Permission denied" in m || "Permission Denial" in m) return true
            t = t.cause
        }
        return false
    }

    /**
     * The file's own size, from a descriptor on it (-1 if there is none to be had). What the
     * provider says ([basics]) may still be the size before a write for a while after it.
     */
    fun realSize(context: Context, uri: Uri): Long =
        runCatching { context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: -1L

    fun basics(context: Context, uri: Uri): FileBasics {
        var name: String? = null
        var size = -1L
        var modified: Long? = null
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = c.getString(it) }
                    c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { size = c.getLong(it) }
                    c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                        .takeIf { it >= 0 && !c.isNull(it) }?.let { modified = c.getLong(it).takeIf { v -> v > 0 } }
                }
            }
        }
        if (uri.scheme == "file") {
            uri.path?.let { java.io.File(it) }?.let { f ->
                if (name == null) name = f.name
                if (size < 0) size = f.length()
                if (modified == null) modified = f.lastModified()
            }
        }
        // a provider may still say 0 for a file it has not looked at again since it was written
        if (size <= 0) {
            size = runCatching { context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: -1L
        }
        return FileBasics(
            name = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "PDF",
            size = size,
            modified = modified,
            location = location(context, uri),
        )
    }

    private fun location(context: Context, uri: Uri): String {
        if (uri.scheme == "file") return uri.path ?: uri.toString()
        if (DocumentsContract.isDocumentUri(context, uri)) {
            val id = DocumentsContract.getDocumentId(uri)
            if (uri.authority == "com.android.externalstorage.documents") {
                val vol = id.substringBefore(':')
                val path = id.substringAfter(':', "")
                return (if (vol == "primary") context.getString(R.string.internal_storage) else vol) + "/" + path
            }
            if (id.startsWith("raw:")) return id.removePrefix("raw:")
        }
        mediaLocation(context, uri)?.let { return it }
        val path = Uri.decode(uri.encodedPath ?: "")
        return "${uri.authority ?: ""}$path"
    }

    /**
     * Where a file handed over as a media or downloads item is (下载, 最近, the media picker give
     * document:1991 and the like): its folder, asked of the media store, as 内部存储/Download/….
     */
    private fun mediaLocation(context: Context, uri: Uri): String? = runCatching {
        val media = if (uri.authority == android.provider.MediaStore.AUTHORITY) uri
        else android.provider.MediaStore.getMediaUri(context, uri) ?: return null
        val cols = arrayOf(
            android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
            android.provider.MediaStore.MediaColumns.DISPLAY_NAME,
            android.provider.MediaStore.MediaColumns.VOLUME_NAME,
        )
        context.contentResolver.query(media, cols, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return null
            val rel = c.getString(0)?.trim('/') ?: return null
            val name = c.getString(1).orEmpty()
            val vol = c.getString(2).orEmpty()
            val root = if (vol.isEmpty() || vol == android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY) context.getString(R.string.internal_storage) else vol
            listOf(root, rel, name).filter { it.isNotEmpty() }.joinToString("/")
        }
    }.getOrNull()

    fun formatSize(bytes: Long): String = when {
        bytes < 0 -> "—"
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.ROOT, "%.2f MB", bytes / 1024.0 / 1024.0)
    }

    /**
     * Date and time the way the app's language writes them: 2026-12-28 15:45 in Simplified
     * Chinese (as before), otherwise the locale's own pattern (Dec 28, 2026, 3:45 PM; 2026年12月28日 下午3:45).
     */
    fun formatTime(ms: Long, withTime: Boolean = true): String {
        val loc = Locale.getDefault()
        val pattern = when {
            loc.language == "zh" && !hant(loc) -> if (withTime) "yyyy-MM-dd HH:mm" else "yyyy-MM-dd"
            else -> android.text.format.DateFormat.getBestDateTimePattern(loc, if (withTime) "yMMMdjmm" else "yMMMd")
        }
        return SimpleDateFormat(pattern, loc).format(Date(ms))
    }

    /** Traditional Chinese: zh-Hant, or zh written in Taiwan, Hong Kong or Macau. */
    fun hant(loc: Locale) = loc.script == "Hant" || (loc.script.isEmpty() && loc.country in setOf("TW", "HK", "MO"))

    /** Page size in points → "210 × 297 mm（A4）"; in inches where they are used (US): "8.5 × 11 in (Letter)". */
    fun formatPageSize(wPt: Float, hPt: Float): String {
        val loc = Locale.getDefault()
        val w = wPt * 25.4f / 72f
        val h = hPt * 25.4f / 72f
        val name = PAPER.firstOrNull { (_, pw, ph) ->
            (kotlin.math.abs(w - pw) < 3 && kotlin.math.abs(h - ph) < 3) || (kotlin.math.abs(w - ph) < 3 && kotlin.math.abs(h - pw) < 3)
        }?.first
        val base = if (loc.country == "US") {
            fun inch(pt: Float) = String.format(Locale.ROOT, "%.1f", pt / 72f).removeSuffix(".0")
            "${inch(wPt)} × ${inch(hPt)} in"
        } else {
            "${w.toInt()} × ${h.toInt()} mm"
        }
        return when {
            name == null -> base
            loc.language == "zh" -> "$base（$name）"
            else -> "$base ($name)"
        }
    }

    private val PAPER = listOf(
        Triple("A3", 297f, 420f), Triple("A4", 210f, 297f), Triple("A5", 148f, 210f),
        Triple("B4", 250f, 353f), Triple("B5", 176f, 250f), Triple("B5 (JIS)", 182f, 257f),
        Triple("Letter", 215.9f, 279.4f), Triple("Legal", 215.9f, 355.6f),
    )
}

/**
 * Best-effort read of the PDF header version and the trailer's /Info dictionary (title, author,
 * producer, dates). The platform renderer exposes none of this. Gives up quietly on encrypted
 * files or when /Info lives in a compressed object stream.
 */
object PdfMeta {
    private const val MAX_BYTES = 32L * 1024 * 1024
    private val KEYS = linkedMapOf(
        "Title" to R.string.info_title, "Author" to R.string.info_author, "Subject" to R.string.info_subject,
        "Keywords" to R.string.info_keywords, "Creator" to R.string.info_creator, "Producer" to R.string.info_producer,
        "CreationDate" to R.string.info_created, "ModDate" to R.string.info_modified,
    )

    suspend fun read(context: Context, uri: Uri, size: Long): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        runCatching {
            val out = ArrayList<Pair<String, String>>()
            val bytes = context.contentResolver.openInputStream(uri)!!.use { input ->
                if (size in 1..MAX_BYTES) input.readBytes() else input.readNBytes(1024)
            }
            val text = String(bytes, Charsets.ISO_8859_1)
            Regex("%PDF-(\\d\\.\\d)").find(text.take(1024))?.let { out += context.getString(R.string.info_pdf_version) to it.groupValues[1] }
            if (bytes.size < 2048 || text.contains("/Encrypt")) return@runCatching out
            val info = Regex("/Info\\s+(\\d+)\\s+(\\d+)\\s+R").findAll(text).lastOrNull() ?: return@runCatching out
            val (num, gen) = info.destructured
            val obj = Regex("(?<![0-9])$num\\s+$gen\\s+obj").findAll(text).lastOrNull() ?: return@runCatching out
            val endObj = text.indexOf("endobj", obj.range.last).let { if (it < 0) text.length else it }
            val dict = text.substring(obj.range.last + 1, endObj)
            for ((key, label) in KEYS) {
                val raw = valueOf(dict, key) ?: continue
                val decoded = decode(raw).trim().trimEnd('\u0000')
                if (decoded.isEmpty()) continue
                out += context.getString(label) to (if (key.endsWith("Date")) formatDate(decoded) else decoded)
            }
            out
        }.getOrDefault(emptyList())
    }

    /** Raw bytes of a literal (…) or hex <…> string value for /key. */
    private fun valueOf(dict: String, key: String): ByteArray? {
        val m = Regex("/$key(?![A-Za-z])\\s*").find(dict) ?: return null
        var i = m.range.last + 1
        if (i >= dict.length) return null
        return when (dict[i]) {
            '(' -> {
                val buf = java.io.ByteArrayOutputStream()
                var depth = 1
                i++
                while (i < dict.length && depth > 0) {
                    val ch = dict[i]
                    when {
                        ch == '\\' && i + 1 < dict.length -> {
                            i++
                            when (val e = dict[i]) {
                                'n' -> buf.write('\n'.code)
                                'r' -> buf.write('\r'.code)
                                't' -> buf.write('\t'.code)
                                'b' -> buf.write(8)
                                'f' -> buf.write(12)
                                '\r', '\n' -> { if (e == '\r' && i + 1 < dict.length && dict[i + 1] == '\n') i++ }
                                in '0'..'7' -> {
                                    var v = e - '0'
                                    var n = 1
                                    while (n < 3 && i + 1 < dict.length && dict[i + 1] in '0'..'7') { i++; v = v * 8 + (dict[i] - '0'); n++ }
                                    buf.write(v and 0xFF)
                                }
                                else -> buf.write(e.code and 0xFF)
                            }
                        }
                        ch == '(' -> { depth++; buf.write(ch.code) }
                        ch == ')' -> { depth--; if (depth > 0) buf.write(ch.code) }
                        else -> buf.write(ch.code and 0xFF)
                    }
                    i++
                }
                buf.toByteArray()
            }
            '<' -> {
                val end = dict.indexOf('>', i)
                if (end < 0) return null
                val hex = dict.substring(i + 1, end).filter { it.isLetterOrDigit() }.let { if (it.length % 2 == 1) it + "0" else it }
                ByteArray(hex.length / 2) { k -> hex.substring(k * 2, k * 2 + 2).toInt(16).toByte() }
            }
            else -> null
        }
    }

    private fun decode(b: ByteArray): String = when {
        b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> String(b, 2, b.size - 2, Charsets.UTF_16BE)
        b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> String(b, 2, b.size - 2, Charsets.UTF_16LE)
        b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte() -> String(b, 3, b.size - 3, Charsets.UTF_8)
        else -> pdfDoc(b)
    }

    /**
     * PDFDocEncoding (PDF 32000 Annex D): Latin-1 except 0x18–0x1F and 0x80–0xA0, where e.g.
     * 0x92 is ™ and 0xA0 is €. Decoding those as Latin-1 leaves unprintable control characters.
     */
    private fun pdfDoc(b: ByteArray): String = buildString(b.size) {
        for (x in b) {
            val v = x.toInt() and 0xFF
            append(
                when (v) {
                    in 0x18..0x1F -> PDFDOC_18[v - 0x18]
                    in 0x80..0xA0 -> PDFDOC_80[v - 0x80]
                    else -> v.toChar()
                }
            )
        }
    }

    private const val PDFDOC_18 = "\u02D8\u02C7\u02C6\u02D9\u02DD\u02DB\u02DA\u02DC"
    private const val PDFDOC_80 =
        "\u2022\u2020\u2021\u2026\u2014\u2013\u0192\u2044\u2039\u203A\u2212\u2030\u201E\u201C\u201D\u2018" +
            "\u2019\u201A\u2122\uFB01\uFB02\u0141\u0152\u0160\u0178\u017D\u0131\u0142\u0153\u0161\u017E\uFFFD\u20AC"

    /** "D:20260511103000+08'00'" → "2026-05-11 10:30", as written (not moved to this time zone). */
    private fun formatDate(s: String): String {
        val m = Regex("D?:?(\\d{4})(\\d{2})?(\\d{2})?(\\d{2})?(\\d{2})?").find(s) ?: return s
        val g = m.groupValues.map { it.toIntOrNull() }
        if (g[2] == null) return g[1].toString()
        val cal = java.util.GregorianCalendar(g[1]!!, g[2]!! - 1, g[3] ?: 1, g[4] ?: 0, g[5] ?: 0)
        return FileInfo.formatTime(cal.timeInMillis, withTime = g[4] != null)
    }
}
