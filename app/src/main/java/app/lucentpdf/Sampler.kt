package app.lucentpdf

import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap

/**
 * Reads how bright the document is under a screen rect, straight from the page bitmaps we
 * already hold (a few pixels, no GPU readback). Glass uses it like iOS: over near-white it adds a
 * faint dark film, over near-black a faint light one, so icons stay readable.
 */
@Stable
class ContentSampler {
    internal var state: ViewerState? = null
    internal var cache: Map<Int, ImageBitmap> = emptyMap()
    internal var dark = false

    /** Average displayed luminance 0..1 under [rect] (root coordinates); null if unknown. */
    fun luminance(rect: Rect): Float? {
        val s = state ?: return null
        if (!s.isReady || rect.isEmpty) return null
        val z = s.zoom
        val ox = s.shownOffX
        val oy = s.shownOffY
        s.layoutVersion
        var sum = 0f
        var n = 0
        for (gy in 0 until 3) {
            for (gx in 0 until 6) {
                val x = rect.left + (gx + 0.5f) / 6f * rect.width
                val y = rect.top + (gy + 0.5f) / 3f * rect.height
                sum += sample((x + ox) / z, (y + oy) / z, s)
                n++
            }
        }
        val l = sum / n
        // Dark mode shows pages through an inverting filter (see DarkPageFilter).
        return if (dark) (1f - l) * 0.9f else l
    }

    /** Luminance of the undarkened content at a doc point. */
    private fun sample(dx: Float, dy: Float, s: ViewerState): Float {
        val bgLight = 0.86f // light-mode gap colour 0xDCDCE0
        if (dy < 0f || dy > s.docH || dx < s.margin || dx > s.margin + s.pageW) {
            return if (dark) 1f else bgLight // dark gap is black = "1" before inversion
        }
        val p = s.pageAtDocY(dy)
        val top = s.tops[p]
        if (dy < top || dy > top + s.heights[p]) return if (dark) 1f else bgLight
        val img = cache[p] ?: return 1f // blank page is white
        val bmp = img.asAndroidBitmap()
        val bx = ((dx - s.margin) / s.pageW * bmp.width).toInt().coerceIn(0, bmp.width - 1)
        val by = ((dy - top) / s.heights[p] * bmp.height).toInt().coerceIn(0, bmp.height - 1)
        val c = bmp.getPixel(bx, by)
        val r = (c shr 16 and 0xFF) / 255f
        val g = (c shr 8 and 0xFF) / 255f
        val b = (c and 0xFF) / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }
}

internal fun smoothstep(e0: Float, e1: Float, x: Float): Float {
    val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
