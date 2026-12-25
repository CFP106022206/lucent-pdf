package app.glasspdf

import android.content.Context
import android.content.res.Configuration
import android.net.Uri

data class RecentFile(val uri: Uri, val name: String)

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("glasspdf", Context.MODE_PRIVATE)
    private val systemDark =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    var dark: Boolean
        get() = sp.getBoolean("dark", systemDark)
        set(v) = sp.edit().putBoolean("dark", v).apply()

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
            RecentFile(Uri.parse(it.substringBefore('\t')), it.substringAfter('\t'))
        }

    fun addRecent(uri: Uri, name: String) {
        val list = listOf(RecentFile(uri, name)) + recents().filter { it.uri != uri }
        sp.edit().putString("recents", list.take(12).joinToString("\n") { "${it.uri}\t${it.name}" }).apply()
    }

    fun removeRecent(uri: Uri) {
        sp.edit().putString("recents", recents().filter { it.uri != uri }.joinToString("\n") { "${it.uri}\t${it.name}" }).apply()
    }
}
