package app.lumilipdf

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The 预设 colours (the markup palette, 主题颜色): the built-in ones, any of which the user can
 * replace with a colour of their own (the ＋ by the colour on the spectrum and sliders pages, then
 * the slot). Kept; loaded the first time a colour picker shows.
 */
object Swatches {
    private var sp: SharedPreferences? = null
    val colors = mutableStateListOf<Int>().also { it.addAll(InkSwatches) }

    /**
     * A colour waiting to go into a slot (＋ tapped): the slots show ringed. A tap anywhere else on
     * the picker's panel lets it go (the panel stays, on 预设).
     */
    var placing by mutableStateOf<Int?>(null)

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

    /** Any slot changed from the built-in colours. */
    val changed: Boolean get() = colors.toList() != InkSwatches

    /** The built-in colours back in every slot. */
    fun reset() {
        colors.clear()
        colors.addAll(InkSwatches)
        sp?.edit()?.remove("swatches")?.apply()
    }

    /** Slot [i] gets [color]. */
    fun set(i: Int, color: Int) {
        if (i !in colors.indices) return
        colors[i] = color
        sp?.edit()?.putString("swatches", colors.joinToString(",") { "%08X".format(it) })?.apply()
    }
}
