package app.lumilipdf

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * 检查更新: the newest release on GitHub, its notes (the CHANGELOG's sections newer than this
 * version, in the app's language), downloaded in the background ([UpdateService]) and handed to
 * the system's installer, never installed by itself. A download is used only if it is this app,
 * signed with the same key and newer than what is installed.
 *
 * Checked by itself at most once a day when the app opens (设置 → 自动检查更新, on by default),
 * and whenever the version row in 设置 is tapped. A check that fails by itself shows nothing.
 */
object Updater {
    private const val REPO = "CFP106022206/lumili-pdf"
    private const val GITHUB = "https://api.github.com/repos/$REPO"
    private const val DAY = 24 * 60 * 60 * 1000L
    const val ACTION_INSTALL = "app.lumilipdf.action.INSTALL_UPDATE"
    private const val CHANNEL = "update"
    private const val NOTE_ID = 7

    /** [url]: GitHub's; [mirrors]: the same file elsewhere (see [mirrorsIn]). */
    class Release(val tag: String, val version: String, val url: String, val size: Long, val mirrors: List<String> = emptyList())

    class Progress(val done: Long, val total: Long, val perSecond: Double) {
        val percent get() = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
        /** Seconds left at the speed so far, null before there is one. */
        val secondsLeft get() = if (perSecond > 1 && total > 0) ((total - done) / perSecond).toInt().coerceAtLeast(1) else null
    }

    /** A version newer than this one (shown as 有新版本！ and the dot on the home screen's settings button). */
    var latest by mutableStateOf<Release?>(null)
        private set
    /** Its notes, Markdown (null: not read, or could not be). */
    var notes by mutableStateOf<String?>(null)
        private set
    var checking by mutableStateOf(false)
        private set
    /** What the last check asked for by a tap found: true 已是最新版本, false 检查失败, null nothing to say. */
    var told by mutableStateOf<Boolean?>(null)
        private set
    /** Being downloaded. */
    var progress by mutableStateOf<Progress?>(null)
        private set
    /** Downloaded and checked: ready to install. */
    var ready by mutableStateOf(false)
        private set
    var auto by mutableStateOf(true)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var sp: SharedPreferences? = null
    private var app: Context? = null
    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    /** 安装 was asked for before installing apps was allowed: done when the app comes back. */
    private var installWhenAllowed = false

    // ---- this app ------------------------------------------------------------------------------

    private fun info(c: Context) = c.packageManager.getPackageInfo(c.packageName, 0)
    /** "0.3.0", or "0.3.0-full" for the build with the text recognition inside. */
    fun versionName(c: Context) = info(c).versionName ?: ""
    fun versionCode(c: Context) = info(c).longVersionCode
    private fun full(c: Context) = versionName(c).endsWith("-full")
    private fun assetName(c: Context) = if (full(c)) "LumiliPDF-full.apk" else "LumiliPDF.apk"

    /** a newer than b, as dotted numbers ("0.10.0" after "0.9.2"); anything after '-' ignored. */
    fun newer(a: String, b: String): Boolean {
        fun parts(v: String) = v.removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    private fun dir(c: Context) = File(c.filesDir, "update").apply { mkdirs() }
    fun file(c: Context) = File(dir(c), "update.apk")

    // ---- where releases come from --------------------------------------------------------------

    /**
     * For testing on a phone through `adb reverse`: a server on this computer standing in for
     * GitHub's API (same paths), e.g. `adb shell am start -n app.lumilipdf/.MainActivity --es
     * update_source http://127.0.0.1:8765`. Only 127.0.0.1, for an hour; what it serves still
     * has to pass [verify] to be installed.
     */
    fun setTestSource(c: Context, url: String?) {
        val p = c.getSharedPreferences("lumilipdf", Context.MODE_PRIVATE)
        if (url.isNullOrEmpty()) p.edit().remove("update_source").apply()
        else if (url.startsWith("http://127.0.0.1:")) {
            p.edit().putString("update_source", url.trimEnd('/')).putLong("update_source_at", System.currentTimeMillis()).apply()
        }
    }

    private fun api(): String {
        val p = sp ?: return GITHUB
        val test = p.getString("update_source", null) ?: return GITHUB
        if (System.currentTimeMillis() - p.getLong("update_source_at", 0) > 60 * 60 * 1000L) {
            p.edit().remove("update_source").apply()
            return GITHUB
        }
        return test
    }

    private fun open(url: String, accept: String? = null): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "LumiliPDF")
            if (accept != null) setRequestProperty("Accept", accept)
        }

    private fun text(url: String, accept: String? = null): String {
        val c = open(url, accept)
        try {
            if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    // ---- state ---------------------------------------------------------------------------------

    /** Once, when the app starts: what was found before, and a download made before. */
    fun load(context: Context) {
        if (sp != null) return
        val c = context.applicationContext
        app = c
        val p = c.getSharedPreferences("lumilipdf", Context.MODE_PRIVATE)
        sp = p
        auto = p.getBoolean("update_auto", true)
        val tag = p.getString("update_tag", null)
        val url = p.getString("update_url", null)
        if (tag != null && url != null && newer(tag, versionName(c))) {
            val mirrors = p.getString("update_mirrors", null)?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
            latest = Release(tag, tag.removePrefix("v"), url, p.getLong("update_size", 0), mirrors)
            notes = p.getString("update_notes", null)
            // checked in full when it was downloaded, and kept where only this app can write: whole
            // is enough here (no reading the APK through while the app starts; the installer checks it too)
            val f = file(c)
            val size = p.getLong("update_size", 0)
            ready = f.exists() && (size <= 0 || f.length() == size)
            if (!ready) f.delete()
        } else {
            // installed (or gone): nothing to keep
            forget(c)
        }
    }

    private fun forget(c: Context) {
        sp?.edit()?.remove("update_tag")?.remove("update_url")?.remove("update_size")?.remove("update_mirrors")?.remove("update_notes")?.apply()
        latest = null
        notes = null
        ready = false
        dir(c).listFiles()?.forEach { it.delete() }
    }

    fun turnAuto(on: Boolean) {
        auto = on
        sp?.edit()?.putBoolean("update_auto", on)?.apply()
    }

    /** When the app opens: a check if 自动检查更新 is on and the last one was a day ago or more. */
    fun autoCheck(context: Context) {
        load(context)
        val p = sp ?: return
        if (!auto || System.currentTimeMillis() - p.getLong("update_last", 0) < DAY) return
        check(context, byTap = false)
    }

    /** Looks for a newer release now. [byTap]: say what was found (已是最新版本 / 检查失败). */
    fun check(context: Context, byTap: Boolean) {
        load(context)
        val c = app ?: return
        if (checking || progress != null) return
        checking = true
        told = null
        checkJob = scope.launch {
            try {
                val json = withContext(Dispatchers.IO) { JSONObject(text("${api()}/releases/latest", "application/vnd.github+json")) }
                sp?.edit()?.putLong("update_last", System.currentTimeMillis())?.apply()
                val tag = json.getString("tag_name")
                if (!newer(tag, versionName(c))) {
                    forget(c)
                    if (byTap) told = true
                    return@launch
                }
                val assets = json.getJSONArray("assets")
                val want = assetName(c)
                var url: String? = null
                var size = 0L
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name") == want) {
                        url = a.getString("browser_download_url")
                        size = a.optLong("size")
                    }
                }
                if (url == null) error("no $want")
                if (latest?.tag != tag) {
                    // a newer one than the one downloaded: that one is no use now
                    dir(c).listFiles()?.forEach { it.delete() }
                    ready = false
                    notes = null
                }
                val mirrors = mirrorsIn(json.optString("body"), tag, want)
                latest = Release(tag, tag.removePrefix("v"), url, size, mirrors)
                sp?.edit()?.putString("update_tag", tag)?.putString("update_url", url)?.putLong("update_size", size)
                    ?.putString("update_mirrors", mirrors.joinToString("\n"))?.apply()
                // what is new, best effort: without it the card says where to read it
                val md = withContext(Dispatchers.IO) { runCatching { notesFor(c, tag) }.getOrNull() }
                if (md != null) {
                    notes = md
                    sp?.edit()?.putString("update_notes", md)?.apply()
                }
            } catch (_: Exception) {
                if (byTap) told = false
            } finally {
                checking = false
            }
        }
    }

    /** The CHANGELOG in the app's language at [tag]: its sections for the versions newer than this one. */
    private fun notesFor(c: Context, tag: String): String? {
        val loc = c.resources.configuration.locales[0] ?: Locale.getDefault()
        val name = when {
            loc.language != "zh" -> "CHANGELOG.md"
            loc.script == "Hant" || loc.country in setOf("TW", "HK", "MO") -> "CHANGELOG.zh-TW.md"
            else -> "CHANGELOG.zh-CN.md"
        }
        val md = text("${api()}/contents/$name?ref=$tag", "application/vnd.github.raw+json")
        val mine = versionName(c)
        val out = StringBuilder()
        var keep = false
        for (line in md.lines()) {
            if (line.startsWith("## ")) {
                val v = line.removePrefix("## ").trim()
                keep = newer(v, mine)
                if (!keep && out.isNotEmpty()) break
            }
            if (keep) out.appendLine(line)
        }
        return out.toString().trim().ifEmpty { null }
    }

    /**
     * Mirrors named in the release's description, hidden there as comments, one per line:
     * `<!-- lumili-mirror: https://example.com/releases/{tag}/{name} -->` ({tag}: v0.4.0, {name}:
     * LumiliPDF.apk or LumiliPDF-full.apk). Only https. Editing the latest release's description
     * is enough to add one: nothing in the app changes.
     */
    private fun mirrorsIn(body: String, tag: String, name: String): List<String> =
        Regex("""<!--\s*lumili-mirror:\s*(\S+)\s*-->""").findAll(body)
            .map { it.groupValues[1].replace("{tag}", tag).replace("{name}", name) }
            .filter { it.startsWith("https://") || it.startsWith("http://127.0.0.1:") }
            .distinct().toList()

    /** Mainland China, where GitHub's downloads are slow: the mirrors are tried first there. */
    private fun inChina(): Boolean {
        val tz = java.util.TimeZone.getDefault().id
        return Locale.getDefault().country == "CN" ||
            tz in setOf("Asia/Shanghai", "Asia/Chongqing", "Asia/Harbin", "Asia/Urumqi", "Asia/Kashgar", "PRC")
    }

    private fun sources(rel: Release) = if (inChina()) rel.mirrors + rel.url else listOf(rel.url) + rel.mirrors

    /** A source given up on: too slow to be worth waiting for while another is left to try. */
    private class TooSlow : Exception()

    // ---- download ------------------------------------------------------------------------------

    /** 下载并安装: in [UpdateService], in the background. */
    fun download(context: Context) {
        if (latest == null || progress != null || ready) return
        progress = Progress(0, latest?.size ?: 0, 0.0)
        context.startForegroundService(Intent(context, UpdateService::class.java))
    }

    /**
     * The download itself, run by [UpdateService]; [onProgress] for its notification. Each source
     * in turn ([sources]): one that cannot be reached, is slower than 48 KB/s 6 s in, or gives a
     * file that fails [verify], is left for the next; the last one is waited for however slow.
     */
    internal suspend fun runDownload(c: Context, onProgress: (Release, Progress) -> Unit): Boolean {
        val rel = latest ?: run { progress = null; return false }
        val part = File(dir(c), "update.apk.part")
        val out = file(c)
        out.delete()
        val urls = sources(rel)
        var ok = false
        for ((i, url) in urls.withIndex()) {
            val last = i == urls.lastIndex
            progress = Progress(0, rel.size, 0.0)
            val got = withContext(Dispatchers.IO) {
                try {
                    fetch(url, part, rel.size, last) { p -> withContext(Dispatchers.Main) { progress = p; onProgress(rel, p) } }
                    part.renameTo(out) && verify(c, out)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            }
            part.delete()
            if (got) {
                ok = true
                break
            }
            out.delete()
        }
        progress = null
        ready = ok
        return ok
    }

    /** [url] into [part]; throws when it fails (or, unless [last], is [TooSlow]). */
    private suspend fun fetch(url: String, part: File, size: Long, last: Boolean, report: suspend (Progress) -> Unit) {
        val conn = open(url).apply {
            if (!last) {
                connectTimeout = 8_000
                readTimeout = 10_000
            }
        }
        try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: size
            val start = System.nanoTime()
            var done = 0L
            var speed = 0.0
            var lastT = start
            var lastDone = 0L
            conn.inputStream.use { input ->
                part.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        done += n
                        val now = System.nanoTime()
                        val dt = (now - lastT) / 1e9
                        if (dt >= 0.25) {
                            val inst = (done - lastDone) / dt
                            // smoothed, so the time left does not jump about
                            speed = if (speed == 0.0) inst else speed * 0.7 + inst * 0.3
                            lastT = now
                            lastDone = done
                            report(Progress(done, total, speed))
                        }
                        val elapsed = (now - start) / 1e9
                        if (!last && elapsed > 6 && done / elapsed < 48 * 1024) throw TooSlow()
                    }
                }
            }
            if (total > 0 && done != total) error("short")
        } finally {
            conn.disconnect()
        }
    }

    /** This app, signed with the key this one is, and newer than it. */
    fun verify(c: Context, f: File): Boolean = try {
        val pm = c.packageManager
        val a = pm.getPackageArchiveInfo(f.path, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        val signers = a?.signingInfo?.apkContentsSigners
        a != null && a.packageName == c.packageName && a.longVersionCode > versionCode(c) &&
            !signers.isNullOrEmpty() &&
            signers.all { pm.hasSigningCertificate(c.packageName, it.toByteArray(), PackageManager.CERT_INPUT_RAW_X509) }
    } catch (_: Exception) {
        false
    }

    // ---- install -------------------------------------------------------------------------------

    /** Hands the download to the system's installer (asking first to allow installing apps from here). */
    fun install(activity: Activity) {
        val f = file(activity)
        if (!ready || !f.exists()) return
        if (!activity.packageManager.canRequestPackageInstalls()) {
            installWhenAllowed = true
            activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            return
        }
        installWhenAllowed = false
        activity.getSystemService(NotificationManager::class.java)?.cancel(NOTE_ID)
        activity.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse("content://${activity.packageName}.update/update.apk"), "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Back in the app: installs if it was waiting for 安装未知应用 to be allowed. */
    fun onResume(activity: Activity) {
        if (installWhenAllowed && activity.packageManager.canRequestPackageInstalls()) install(activity)
        else installWhenAllowed = false
    }

    // ---- notifications -------------------------------------------------------------------------

    internal fun channel(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, c.getString(R.string.update_channel), NotificationManager.IMPORTANCE_DEFAULT))
    }

    internal fun noteId() = NOTE_ID

    internal fun downloading(c: Context, rel: Release, p: Progress?): Notification {
        val left = p?.secondsLeft
        val text = buildString {
            append("${p?.percent ?: 0}%")
            if (left != null) {
                append(" · ")
                append(if (left < 60) c.getString(R.string.update_left_sec, left) else c.getString(R.string.update_left_min, (left + 59) / 60))
            }
        }
        return Notification.Builder(c, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(c.getString(R.string.update_notif_downloading, "${c.getString(R.string.app_name)} ${rel.version}"))
            .setContentText(text)
            .setProgress(100, p?.percent ?: 0, p == null || p.total <= 0)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(openApp(c))
            .build()
    }

    internal fun finished(c: Context, rel: Release, ok: Boolean): Notification {
        val b = Notification.Builder(c, CHANNEL).setAutoCancel(true)
        return if (ok) {
            b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(c.getString(R.string.update_notif_done, "${c.getString(R.string.app_name)} ${rel.version}"))
                .setContentText(c.getString(R.string.update_notif_tap))
                .setContentIntent(
                    PendingIntent.getActivity(
                        c, 1, Intent(c, InstallActivity::class.java).setAction(ACTION_INSTALL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                ).build()
        } else {
            b.setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(c.getString(R.string.update_notif_failed))
                .setContentText(c.getString(R.string.update_notif_failed_sub))
                .setContentIntent(openApp(c))
                .build()
        }
    }

    private fun openApp(c: Context) = PendingIntent.getActivity(
        c, 0, c.packageManager.getLaunchIntentForPackage(c.packageName) ?: Intent(),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/** Downloads the update ([Updater.runDownload]) with a progress notification, then says it is ready. */
class UpdateService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Updater.load(this)
        val rel = Updater.latest
        Updater.channel(this)
        if (rel == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(Updater.noteId(), Updater.downloading(this, rel, null), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (running) return START_NOT_STICKY
        running = true
        val nm = getSystemService(NotificationManager::class.java)
        scope.launch {
            var lastPost = 0L
            val ok = Updater.runDownload(this@UpdateService) { r, p ->
                // the notification at most a few times a second
                val now = System.currentTimeMillis()
                if (now - lastPost > 500) {
                    lastPost = now
                    nm?.notify(Updater.noteId(), Updater.downloading(this@UpdateService, r, p))
                }
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            nm?.notify(Updater.noteId(), Updater.finished(this@UpdateService, rel, ok))
            running = false
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }
}

/** 下载完成，点此安装 (the notification): straight to the installer, no screen of its own. */
class InstallActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Updater.load(this)
        Updater.install(this)
        finish()
    }
}

/** Gives the system's installer the downloaded update (and only that). */
class UpdateProvider : ContentProvider() {
    override fun onCreate() = true

    override fun getType(uri: Uri) = "application/vnd.android.package-archive"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(Updater.file(context!!), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val f = Updater.file(context!!)
        return MatrixCursor(cols, 1).apply {
            addRow(cols.map {
                when (it) {
                    OpenableColumns.DISPLAY_NAME -> "LumiliPDF.apk"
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
