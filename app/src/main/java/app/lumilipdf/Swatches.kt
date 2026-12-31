package app.lumilipdf

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateListOf

/**
 * The 预设 colours (the markup palette, 主题颜色): the built-in ones, any of which the user can
 * replace with a colour of their own (the ＋ by the colour on the spectrum and sliders pages, then
 * the slot). Kept; loaded the first time a colour picker shows.
 */
object Swatches {
    private var sp: SharedPreferences? = null
    val colors = mutableStateListOf<Int>().also { it.addAll(InkSwatches) }

    fun load(context: Context) {
        if (sp != null) return
        val p = context.applicationContext.getSharedPreferences("lumilipdf", Context.MODE_PRIVATE)
        sp = p
        val saved = p.getString("swatches", null)?.split(',')?.mapNotNull { it.toLongOrNull(16)?.toInt() }
        if (saved != null && saved.size == InkSwatches.size) {
            colors.clear()
            colors.addAll(saved)
        }
    }

    /** Slot [i] gets [color]. */
    fun set(i: Int, color: Int) {
        if (i !in colors.indices) return
        colors[i] = color
        sp?.edit()?.putString("swatches", colors.joinToString(",") { "%08X".format(it) })?.apply()
    }
}
