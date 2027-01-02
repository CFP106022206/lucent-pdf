package app.lumilipdf

import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** 设置 → 主题颜色 (ARGB): what is blue by default (checks, chosen buttons, the text cursor); 0 = the system blue. */
internal var themeAccent by androidx.compose.runtime.mutableIntStateOf(0)
    private set

/** The theme colour on a light / dark screen (the system blue is a shade lighter on dark). */
internal fun accentColor(dark: Boolean): androidx.compose.ui.graphics.Color = when {
    themeAccent != 0 -> androidx.compose.ui.graphics.Color(if (accentFix) legibleAccent(themeAccent, dark) else themeAccent)
    dark -> androidx.compose.ui.graphics.Color(0xFF0A84FF)
    else -> androidx.compose.ui.graphics.Color(0xFF007AFF)
}

/** 设置 → 自动提升可视度 (on by default): a theme colour too dark on dark screens, or too light on light ones, is mended. */
internal var accentFix by androidx.compose.runtime.mutableStateOf(true)
    private set

/** [argb] mended for a dark or light screen: against the grey of cells and glass there (see [legibleOn]). */
internal fun legibleAccent(argb: Int, dark: Boolean): Int = legibleOn(argb, if (dark) 0xFF2C2C2E.toInt() else 0xFFF2F2F7.toInt())

/** The theme colour as chosen (the system blue by default), not mended. */
internal fun rawAccent(dark: Boolean): Int = when {
    themeAccent != 0 -> themeAccent
    dark -> 0xFF0A84FF.toInt()
    else -> 0xFF007AFF.toInt()
}

/** 提升可视度 is on. */
internal fun accentMending(): Boolean = accentFix

/** 设置 → 壁纸模糊: the home screen's wallpaper drawn blurred. */
internal var wallBlur by androidx.compose.runtime.mutableStateOf(false)
    private set

/** 通透 (false) / 易读 (true) glass, from 设置; a state, so all glass follows at once. */
internal var readableGlass by androidx.compose.runtime.mutableStateOf(false)
    private set

/** 设置 → 液态玻璃颜色跟随系统 (on by default): the reader's glass also turns dark with the system; off: only with dark pages. */
internal var glassFollowsSystem by androidx.compose.runtime.mutableStateOf(true)
    private set

/** Records kept per file (reading place, 深色背景, inserted texts' words), by their keys' start. */
private val PerFile = listOf("pos:", "posu:", "dark:", "texts:")

/** A file off 最近打开 keeps them this many days after it was last opened. */
private const val KEEP_DAYS = 90L

/** How many files 最近打开 keeps. */
const val MAX_RECENTS = 30

data class RecentFile(val uri: Uri, val name: String, val size: Long = -1)

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("lumilipdf", Context.MODE_PRIVATE)
    private val systemDark =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    init {
        readableGlass = sp.getBoolean("glass_readable", false)
        glassFollowsSystem = sp.getBoolean("glass_follow_system", true)
        themeAccent = sp.getInt("accent", 0)
        accentFix = sp.getBoolean("accent_fix", true)
        wallBlur = sp.getBoolean("wall_blur", false)
        Stylus.load(context)
        PageGap.load(context)
        sweep()
        // 深色背景 was one setting for all files: the files listed then keep the look they had
        if (!sp.getBoolean("dark_per_file", false)) {
            val was = sp.getBoolean("dark", systemDark)
            sp.edit().apply {
                if (was) for (r in recents()) putBoolean(darkKey(r.uri), true)
                remove("dark")
                putBoolean("dark_per_file", true)
            }.apply()
        }
    }

    var accent: Int
        get() = themeAccent
        set(v) {
            themeAccent = v
            sp.edit().putInt("accent", v).apply()
        }

    var fixAccent: Boolean
        get() = accentFix
        set(v) {
            accentFix = v
            sp.edit().putBoolean("accent_fix", v).apply()
        }

    var blurWallpaper: Boolean
        get() = wallBlur
        set(v) {
            wallBlur = v
            sp.edit().putBoolean("wall_blur", v).apply()
        }

    /** 清除最近打开的记录: the list only (the files and their reading positions stay). */
    fun clearRecents() = sp.edit().remove("recents").apply()

    var followSystem: Boolean
        get() = glassFollowsSystem
        set(v) {
            glassFollowsSystem = v
            sp.edit().putBoolean("glass_follow_system", v).apply()
        }

    /** 设置 → 玻璃效果: 易读 (more opaque glass) instead of 通透. */
    var readable: Boolean
        get() = readableGlass
        set(v) {
            readableGlass = v
            sp.edit().putBoolean("glass_readable", v).apply()
        }

    /**
     * 深色背景 of one file, by its address: each file keeps its own look (the home screen's
     * thumbnail shows it as it opens); a file opened for the first time is light.
     */
    fun dark(uri: Uri): Boolean = sp.getBoolean(darkKey(uri), false)

    fun setDark(uri: Uri, v: Boolean) {
        sp.edit().apply { if (v) putBoolean(darkKey(uri), true) else remove(darkKey(uri)) }.apply()
    }

    /** As [dark], also for the same file reached another way (a recent one of that name and size). */
    fun darkFor(uri: Uri, name: String, size: Long): Boolean =
        if (sp.contains(darkKey(uri)) || size < 0) dark(uri)
        else recents().firstOrNull { it.uri != uri && it.size == size && it.name == name }?.let { dark(it.uri) } ?: false

    private fun darkKey(uri: Uri) = "dark:$uri"

    /** Markup tool settings (tool, colours, widths), see [InkSession.dump]. */
    var inkTools: String?
        get() = sp.getString("inkTools", null)
        set(v) = sp.edit().putString("inkTools", v).apply()

    /** Keyed by name + size: the same file opened from different apps gets different URIs. */
    private fun posKey(name: String, size: Long) = "pos:" + (name + "|" + size).hashCode()

    /**
     * Also by the link it was opened with: a file written again (the markup saved into it) has
     * another size, and what the system says it is may lag behind for a while after.
     */
    private fun posUriKey(uri: Uri) = "posu:" + uri.toString().hashCode()

    fun position(name: String, size: Long, uri: Uri? = null): ViewerState.Anchor? {
        val s = uri?.let { sp.getString(posUriKey(it), null) } ?: sp.getString(posKey(name, size), null) ?: return null
        val parts = s.split(',')
        return runCatching { ViewerState.Anchor(parts[0].toInt(), parts[1].toFloat()) }.getOrNull()
    }

    fun savePosition(name: String, size: Long, a: ViewerState.Anchor, uri: Uri? = null) {
        val v = "${a.page},${a.fraction}"
        val e = sp.edit().putString(posKey(name, size), v)
        if (uri != null) e.putString(posUriKey(uri), v)
        e.apply()
    }

    fun recents(): List<RecentFile> =
        (sp.getString("recents", "") ?: "").lines().filter { it.contains('\t') }.map {
            val f = it.split('\t')
            RecentFile(Uri.parse(f[0]), f[1], f.getOrNull(2)?.toLongOrNull() ?: -1L)
        }

    private fun saveRecents(list: List<RecentFile>) {
        sp.edit().putString("recents", list.take(MAX_RECENTS).joinToString("\n") { "${it.uri}\t${it.name}\t${it.size}" }).apply()
    }

    /**
     * Puts the file first. The same file reached another way (another folder view in the picker
     * gives another address) is recognised by name and size, so it is listed once.
     */
    fun addRecent(uri: Uri, name: String, size: Long = -1) {
        val same = { r: RecentFile -> r.uri == uri || (size >= 0 && r.size == size && r.name == name) }
        val old = recents()
        // the same file reached another way keeps its 深色背景
        old.firstOrNull { it.uri != uri && same(it) }?.let { if (dark(it.uri) && !sp.contains(darkKey(uri))) setDark(uri, true) }
        saveRecents(listOf(RecentFile(uri, name, size)) + old.filterNot(same))
    }

    fun removeRecent(uri: Uri) = saveRecents(recents().filter { it.uri != uri })

    /** The entry for [old] now lives at [uri] under [name] (after a rename); keeps its place. */
    fun replaceRecent(old: Uri, uri: Uri, name: String) {
        saveRecents(recents().map { if (it.uri == old) RecentFile(uri, name, it.size) else it })
        // 深色背景 follows a renamed file whose address changed
        if (old != uri && dark(old)) { setDark(old, false); setDark(uri, true) }
        // and so do its texts' words
        if (old != uri) texts(old)?.let { sp.edit().putString("texts:$uri", it).remove("texts:$old").apply() }
    }

    /** [twinsOf]: the same file under other links, found when it was opened (for this run). */
    private val twinsOf = java.util.concurrent.ConcurrentHashMap<Uri, List<Uri>>()

    /** The same file under other links, as [findTwins] found them: what changes here goes there too. */
    fun twins(uri: Uri): List<Uri> = twinsOf[uri].orEmpty()

    /**
     * [uri] opened: the same file under the other links this app keeps something by (最近打开, texts'
     * words, 深色背景; [same] tells, it needs them still readable), kept for this run ([twins]), and
     * their texts' words and 深色背景 brought over. Through a link not kept ([kept] false: another
     * app handed the file over for this once) a twin's replace its own: the twin, in 最近打开, is
     * where they are current (what changed through this link went there too, it cannot be read to
     * be found again later); through a kept one only what it lacks.
     */
    fun findTwins(uri: Uri, kept: Boolean, same: (Uri) -> Boolean): List<Uri> {
        val mine = uri.toString()
        val recent = recents().map { it.uri }
        val others = (recent.map { it.toString() } + sp.all.keys.mapNotNull { k ->
            when {
                k.startsWith("texts:") -> k.removePrefix("texts:")
                k.startsWith("dark:") -> k.removePrefix("dark:")
                else -> null
            }
        }).distinct().filter { it != mine }.map { Uri.parse(it) }
        val found = others.filter { runCatching { same(it) }.getOrDefault(false) }
        twinsOf[uri] = found
        if (found.isEmpty()) return found
        // the one in 最近打开 first: changes through other links went there
        val from = found.sortedByDescending { it in recent }
        val e = sp.edit()
        var took = ""
        if (!kept || texts(uri) == null) from.firstNotNullOfOrNull { texts(it) }?.let { t ->
            if (t != texts(uri)) { e.putString("texts:$uri", t); took += " texts" }
        }
        if (!kept) {
            val d = dark(from.first())
            if (d != dark(uri)) { if (d) e.putBoolean(darkKey(uri), true) else e.remove(darkKey(uri)); took += " 深色背景" }
        } else if (!sp.contains(darkKey(uri)) && from.any { dark(it) }) {
            e.putBoolean(darkKey(uri), true); took += " 深色背景"
        }
        e.apply()
        android.util.Log.i("LumiliPDF", "the same file under ${found.size} other link(s)" + (if (took.isEmpty()) "" else ", from them:$took"))
        return found
    }

    /** What this file's inserted texts say (see TextBook): JSON, or null. */
    fun texts(uri: Uri): String? = sp.getString("texts:$uri", null)

    fun saveTexts(uri: Uri, json: String) {
        sp.edit().apply { if (json == "[]") remove("texts:$uri") else putString("texts:$uri", json) }.apply()
    }

    /** Reading position follows a renamed file, or one whose size changed (saved again). */
    fun movePosition(oldName: String, newName: String, size: Long, newSize: Long = size) {
        val from = posKey(oldName, size)
        val to = posKey(newName, newSize)
        if (from == to) return
        val v = sp.getString(from, null) ?: return
        sp.edit().putString(to, v).remove(from).apply()
    }

    /** The recent files entry for [uri] gets the file's new size (saved again). */
    fun resizeRecent(uri: Uri, size: Long) {
        val list = recents()
        if (list.none { it.uri == uri && it.size != size }) return
        saveRecents(list.map { if (it.uri == uri) it.copy(size = size) else it })
    }

    // ---- what is kept per file, and for how long ----

    private fun today() = System.currentTimeMillis() / 86_400_000L

    /** When each per-file record ([PerFile]) was last used, in days: "key\tday" lines. */
    private fun seen(): MutableMap<String, Long> =
        (sp.getString("seen", "") ?: "").lines().mapNotNull { l ->
            val t = l.lastIndexOf('\t')
            if (t <= 0) null else l.substring(0, t) to (l.substring(t + 1).toLongOrNull() ?: return@mapNotNull null)
        }.toMap(LinkedHashMap())

    private fun keys(uri: Uri, name: String, size: Long) = listOf(darkKey(uri), "texts:$uri", posKey(name, size), posUriKey(uri))

    /** The file was opened: its records (place, 深色背景, texts) count as used today. */
    fun opened(uri: Uri, name: String, size: Long) {
        val m = seen()
        val d = today()
        keys(uri, name, size).forEach { m[it] = d }
        sp.edit().putString("seen", m.entries.joinToString("\n") { "${it.key}\t${it.value}" }).apply()
    }

    /**
     * Once a day: the records of files no longer in 最近打开 and not opened for [KEEP_DAYS] days go
     * (a file that drops off the list keeps its place for a while, in case it is picked again).
     * One found without a date gets today's: its days start now.
     */
    private fun sweep() {
        val d = today()
        if (sp.getLong("sweep_day", -1) == d) return
        val listed = recents().flatMap { keys(it.uri, it.name, it.size) }.toSet()
        val m = seen()
        val e = sp.edit()
        val all = sp.all.keys.filter { k -> PerFile.any { k.startsWith(it) } }.toSet()
        for (k in all) {
            if (k in listed) { m[k] = d; continue }
            val at = m[k]
            if (at == null) m[k] = d
            else if (d - at > KEEP_DAYS) { e.remove(k); m.remove(k) }
        }
        m.keys.retainAll(all)
        e.putString("seen", m.entries.joinToString("\n") { "${it.key}\t${it.value}" })
        e.putLong("sweep_day", d)
        e.apply()
    }

    /** Saved signatures (newest first): strokes split by ';', numbers by ','. */
    fun signatures(): List<Signature> =
        (sp.getString("signatures", "") ?: "").lines().filter { it.isNotBlank() }.map { line ->
            line.split(';').map { st -> st.split(',').map { it.toFloat() }.toFloatArray() }
        }

    fun saveSignatures(list: List<Signature>) {
        sp.edit().putString(
            "signatures",
            list.take(6).joinToString("\n") { sig -> sig.joinToString(";") { st -> st.joinToString(",") { "%.4f".format(java.util.Locale.US, it) } } },
        ).apply()
    }
}
