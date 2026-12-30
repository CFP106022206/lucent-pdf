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
    themeAccent != 0 -> androidx.compose.ui.graphics.Color(themeAccent)
    dark -> androidx.compose.ui.graphics.Color(0xFF0A84FF)
    else -> androidx.compose.ui.graphics.Color(0xFF007AFF)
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
        wallBlur = sp.getBoolean("wall_blur", false)
        Stylus.load(context)
    }

    var accent: Int
        get() = themeAccent
        set(v) {
            themeAccent = v
            sp.edit().putInt("accent", v).apply()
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

    var dark: Boolean
        get() = sp.getBoolean("dark", systemDark)
        set(v) = sp.edit().putBoolean("dark", v).apply()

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
        saveRecents(listOf(RecentFile(uri, name, size)) + recents().filterNot(same))
    }

    fun removeRecent(uri: Uri) = saveRecents(recents().filter { it.uri != uri })

    /** The entry for [old] now lives at [uri] under [name] (after a rename); keeps its place. */
    fun replaceRecent(old: Uri, uri: Uri, name: String) =
        saveRecents(recents().map { if (it.uri == old) RecentFile(uri, name, it.size) else it })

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
