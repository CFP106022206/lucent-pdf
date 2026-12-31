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

/** 设置 → 提升可视度 (on by default): a theme colour too dark on dark screens, or too light on light ones, is mended. */
internal var accentFix by androidx.compose.runtime.mutableStateOf(true)
    private set

/**
 * [argb] lighter (on a dark screen) or darker (on a light one), hue and saturation kept, by just
 * enough to stand 3 : 1 against the grey of cells and glass there (WCAG's least for controls).
 * Colours that already do are left as they are (the system blues do, either way).
 */
internal fun legibleAccent(argb: Int, dark: Boolean): Int {
    // relative luminance and contrast ratio as WCAG 2 measures them
    fun lin(v: Int): Double { val c = v / 255.0; return if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4) }
    fun lum(x: Int) = 0.2126 * lin(x shr 16 and 255) + 0.7152 * lin(x shr 8 and 255) + 0.0722 * lin(x and 255)
    val bgLum = lum(if (dark) 0x2C2C2E else 0xF2F2F7)
    fun ok(x: Int): Boolean { val l = lum(x); return (maxOf(l, bgLum) + 0.05) / (minOf(l, bgLum) + 0.05) >= 3.0 }
    val c = argb or (0xFF shl 24)
    if (ok(c)) return c
    // to hue / saturation / lightness and back
    val r = (c shr 16 and 255) / 255f; val g = (c shr 8 and 255) / 255f; val b = (c and 255) / 255f
    val mx = maxOf(r, g, b); val mn = minOf(r, g, b); val d = mx - mn
    val l0 = (mx + mn) / 2
    val sat = if (d == 0f) 0f else d / (1 - kotlin.math.abs(2 * l0 - 1))
    val hue = when {
        d == 0f -> 0f
        mx == r -> 60 * (((g - b) / d) % 6)
        mx == g -> 60 * ((b - r) / d + 2)
        else -> 60 * ((r - g) / d + 4)
    }.let { if (it < 0) it + 360 else it }
    fun withL(l: Float): Int {
        val ch = (1 - kotlin.math.abs(2 * l - 1)) * sat
        val x = ch * (1 - kotlin.math.abs((hue / 60) % 2 - 1))
        val m = l - ch / 2
        val (r1, g1, b1) = when ((hue / 60).toInt()) {
            0 -> Triple(ch, x, 0f); 1 -> Triple(x, ch, 0f); 2 -> Triple(0f, ch, x)
            3 -> Triple(0f, x, ch); 4 -> Triple(x, 0f, ch); else -> Triple(ch, 0f, x)
        }
        fun q(v: Float) = ((v + m) * 255 + 0.5f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (q(r1) shl 16) or (q(g1) shl 8) or q(b1)
    }
    // between the colour (too faint) and white or black (enough): the least change that is enough
    var lo = l0
    var hi = if (dark) 1f else 0f
    repeat(20) {
        val mid = (lo + hi) / 2
        if (ok(withL(mid))) hi = mid else lo = mid
    }
    return withL(hi)
}

/** 设置 → 壁纸模糊: the home screen's wallpaper drawn blurred. */
internal var wallBlur by androidx.compose.runtime.mutableStateOf(false)
    private set

/** 通透 (false) / 易读 (true) glass, from 设置; a state, so all glass follows at once. */
internal var readableGlass by androidx.compose.runtime.mutableStateOf(false)
    private set

/** 设置 → 跟随系统深色模式 (on by default): the reader's glass also turns dark with the system; off: only with dark pages. */
internal var glassFollowsSystem by androidx.compose.runtime.mutableStateOf(true)
    private set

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

    fun position(name: String, size: Long): ViewerState.Anchor? {
        val s = sp.getString(posKey(name, size), null) ?: return null
        val parts = s.split(',')
        return runCatching { ViewerState.Anchor(parts[0].toInt(), parts[1].toFloat()) }.getOrNull()
    }

    fun savePosition(name: String, size: Long, a: ViewerState.Anchor) {
        sp.edit().putString(posKey(name, size), "${a.page},${a.fraction}").apply()
    }

    fun recents(): List<RecentFile> =
        (sp.getString("recents", "") ?: "").lines().filter { it.contains('\t') }.map {
            val f = it.split('\t')
            RecentFile(Uri.parse(f[0]), f[1], f.getOrNull(2)?.toLongOrNull() ?: -1L)
        }

    private fun saveRecents(list: List<RecentFile>) {
        sp.edit().putString("recents", list.take(12).joinToString("\n") { "${it.uri}\t${it.name}\t${it.size}" }).apply()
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

    /** What this file's inserted texts say (see TextBook): JSON, or null. */
    fun texts(uri: Uri): String? = sp.getString("texts:$uri", null)

    fun saveTexts(uri: Uri, json: String) {
        sp.edit().apply { if (json == "[]") remove("texts:$uri") else putString("texts:$uri", json) }.apply()
    }

    /** Reading position follows a renamed file. */
    fun movePosition(oldName: String, newName: String, size: Long) {
        val v = sp.getString(posKey(oldName, size), null) ?: return
        sp.edit().putString(posKey(newName, size), v).remove(posKey(oldName, size)).apply()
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
