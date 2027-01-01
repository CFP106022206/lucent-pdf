package app.lumilipdf

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 设置 → 紧凑页距. Off by default: pages 8 dp apart, so where one ends is plain. On: no space at
 * all, like one long sheet, for writing and marking up across pages; a hairline drawn over the
 * seam (under the markup) still shows where a page ends (see PdfViewer). Shared with the
 * browser's reader (kept in the reader's own preferences file in both apps).
 */
object PageGap {
    var compact by mutableStateOf(false)
        private set

    private var sp: SharedPreferences? = null

    fun load(context: Context) {
        if (sp != null) return
        val p = context.applicationContext.getSharedPreferences("lumilipdf", Context.MODE_PRIVATE)
        sp = p
        compact = p.getBoolean("compact_pages", false)
    }

    fun set(on: Boolean) {
        compact = on
        sp?.edit()?.putBoolean("compact_pages", on)?.apply()
    }

    /** The space between pages, at zoom 1. */
    val gap: Dp get() = if (compact) 0.dp else 8.dp
}
