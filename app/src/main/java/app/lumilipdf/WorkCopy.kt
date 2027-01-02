package app.lumilipdf

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * The app's own copies of the files it edits, in filesDir/work (not the cache: they must outlive
 * a cleared cache and the process).
 *
 * Saving while a file is open (markup done, the app left for home) writes into a copy here and
 * never the file itself; the file gets the copy once, when it is left (see PdfDoc.writeBack: only
 * what the copy has past the file's end, when the copy grew from it by appending). A file
 * half-written then (no room, a cloud folder that went away) still has the copy to be written
 * again from, and the copy is never half-written: a save appends to the copy (PdfDoc.appendTo) or
 * writes a new one, and the record saying which file is the copy, and how long, moves on only
 * once it is complete (an end past that length is cut off when the file is next opened).
 *
 * Per file (by its address): `<key>.json` {uri, file, sig, len, t} while a copy waits to be written
 * back (sig: the file as the copy started from it, to tell a change made elsewhere), the copies
 * `<key>-*.pdf`, and `<key>.orig.pdf`: the file as it was before the app first wrote over it,
 * kept [BACKUP_DAYS] days for 恢复原版.
 */
object WorkCopy {
    /** A copy that waits to be written back into [uri]. */
    class Pending(val uri: Uri, val file: File, val sig: String?, val time: Long)

    private const val BACKUP_DAYS = 7L
    /** A copy never written back (the file never opened again) is given up after this long. */
    private const val PENDING_DAYS = 90L
    private const val DAY = 24L * 3600 * 1000

    fun dir(context: Context): File = File(context.filesDir, "work").apply { mkdirs() }

    private fun key(uri: Uri): String {
        val md = java.security.MessageDigest.getInstance("SHA-1")
        return md.digest(uri.toString().toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
    }

    /** A new, empty file for a copy of [uri]. */
    fun newCopy(context: Context, uri: Uri): File = File.createTempFile(key(uri) + "-", ".pdf", dir(context))

    private fun meta(context: Context, uri: Uri) = File(dir(context), key(uri) + ".json")

    fun backupFile(context: Context, uri: Uri) = File(dir(context), key(uri) + ".orig.pdf")

    /**
     * The copy waiting for [uri], if there is one (and it is still there). With [repair] (the file
     * is being opened, nothing writes the copy): cut back to the length the record gives, when
     * more was appended to it after that (a save the app was killed in; see PdfDoc.appendTo).
     */
    fun pending(context: Context, uri: Uri, repair: Boolean = false): Pending? = synchronized(this) {
        runCatching {
            val m = meta(context, uri)
            if (!m.isFile) return null
            val o = org.json.JSONObject(m.readText())
            if (o.optString("uri") != uri.toString()) return null
            val f = File(dir(context), o.getString("file"))
            if (!f.isFile || f.length() == 0L) return null
            val len = o.optLong("len", -1L)
            if (repair && len > 0 && f.length() > len) {
                java.io.RandomAccessFile(f, "rw").use { it.setLength(len) }
                android.util.Log.w("LumiliPDF", "copy cut back to $len bytes")
            }
            Pending(uri, f, o.optString("sig").ifEmpty { null }, o.optLong("t"))
        }.getOrNull()
    }

    /** [copy] is the copy of [uri] from now on (made from the file as [sig] says it was). */
    fun setPending(context: Context, uri: Uri, copy: File, sig: String?) = synchronized(this) {
        val o = org.json.JSONObject()
            .put("uri", uri.toString())
            .put("file", copy.name)
            .put("sig", sig ?: "")
            .put("path", FileInfo.devicePath(context, uri) ?: "")
            .put("len", copy.length())
            .put("t", System.currentTimeMillis())
        val m = meta(context, uri)
        val tmp = File(m.path + ".new")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(m)) {
            tmp.delete()
            error("can't write the copy's record")
        }
    }

    /** Nothing waits for [uri] any more (written back, or saved elsewhere instead). */
    fun clearPending(context: Context, uri: Uri) = synchronized(this) {
        meta(context, uri).delete()
    }

    /** Whether [f] is what a record points at (a copy still waiting): never deleted then. */
    fun isPendingCopy(context: Context, f: File): Boolean = synchronized(this) {
        dir(context).listFiles { g -> g.name.endsWith(".json") }?.any { m ->
            runCatching { org.json.JSONObject(m.readText()).getString("file") == f.name }.getOrDefault(false)
        } ?: false
    }

    /**
     * Keeps the file as it is before the app writes over it for the first time in [BACKUP_DAYS]
     * days (an older backup is replaced; a newer one is what 恢复原版 goes back to).
     */
    fun backupIfNone(context: Context, uri: Uri) {
        val b = backupFile(context, uri)
        if (b.isFile && b.lastModified() > System.currentTimeMillis() - BACKUP_DAYS * DAY) return
        val tmp = File(b.path + ".new")
        try {
            context.contentResolver.openInputStream(uri)!!.use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
            if (!tmp.renameTo(b)) error("can't keep the backup")
            b.setLastModified(System.currentTimeMillis())
        } finally {
            tmp.delete()
        }
    }

    /** When the backup of [uri] was made, or null when there is none to go back to. */
    fun backupTime(context: Context, uri: Uri): Long? {
        val b = backupFile(context, uri)
        val t = b.lastModified()
        return if (b.isFile && b.length() > 0 && t > System.currentTimeMillis() - BACKUP_DAYS * DAY) t else null
    }

    /**
     * [uri] opened, nothing waiting for it, but a copy waits for the same file reached through
     * another link (another app handed it over, or it was opened from 最近打开 before): the same
     * place on the device, and the file still as the copy started from it (its record's sig; one
     * changed since is left to be asked about where it was made). That copy, and the backup, wait
     * for [uri] from now on, as after a rename ([move]). [path]: [uri]'s on the device.
     */
    fun adoptTwin(context: Context, uri: Uri, path: String, sig: Lazy<String?>): Boolean = synchronized(this) {
        if (meta(context, uri).isFile) return false
        val records = dir(context).listFiles { g -> g.name.endsWith(".json") } ?: return false
        for (m in records) {
            val o = runCatching { org.json.JSONObject(m.readText()) }.getOrNull() ?: continue
            val other = o.optString("uri").takeIf { it.isNotEmpty() }?.let { Uri.parse(it) } ?: continue
            if (other == uri) continue
            val p = o.optString("path").ifEmpty { null } ?: FileInfo.devicePath(context, other)
            if (p != path) continue
            val want = o.optString("sig")
            if (want.isEmpty() || sig.value != want) continue
            move(context, other, uri)
            android.util.Log.i("LumiliPDF", "the copy waiting under another link is this file's now")
            return true
        }
        false
    }

    /** The file was renamed (its address changed): its copy and backup go with it. */
    fun move(context: Context, from: Uri, to: Uri) = synchronized(this) {
        runCatching {
            val b = backupFile(context, from)
            if (b.isFile) b.renameTo(backupFile(context, to))
            val p = pending(context, from) ?: return@runCatching
            setPending(context, to, p.file, p.sig)
            meta(context, from).delete()
        }
    }

    /**
     * Old files: backups after [BACKUP_DAYS] days, copies nothing points at (a document open then
     * has its own copy for far less than a week), copies never written back after [PENDING_DAYS].
     */
    fun sweep(context: Context): Unit = synchronized(this) {
        val now = System.currentTimeMillis()
        val files = dir(context).listFiles() ?: return
        val kept = HashSet<String>()
        for (m in files) {
            if (!m.name.endsWith(".json")) continue
            val o = runCatching { org.json.JSONObject(m.readText()) }.getOrNull()
            if (o == null || o.optLong("t") < now - PENDING_DAYS * DAY) {
                o?.optString("file")?.let { File(dir(context), it).delete() }
                m.delete()
            } else {
                kept += o.optString("file")
            }
        }
        for (f in files) {
            if (!f.isFile) continue
            val old = f.lastModified() < now - BACKUP_DAYS * DAY
            when {
                f.name.endsWith(".orig.pdf") -> if (old) f.delete()
                f.name.endsWith(".new") -> if (f.lastModified() < now - DAY) f.delete()
                f.name.endsWith(".pdf") -> if (old && f.name !in kept) f.delete()
            }
        }
    }
}
