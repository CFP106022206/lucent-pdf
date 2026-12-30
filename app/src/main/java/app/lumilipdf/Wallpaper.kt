package app.lumilipdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * The picture chosen in 设置 → 壁纸, behind the home screen; with 壁纸模糊 a blurred copy (made
 * once, when it is loaded). Kept in the app's own files, scaled to the screen, so the original in
 * the gallery can go. (As Lumili Browser's start page wallpaper.)
 */
object Wallpapers {
    var home by mutableStateOf<ImageBitmap?>(null)
        private set
    /** Already blurred (small: it is drawn scaled up, which smooths it further). */
    var homeBlurred by mutableStateOf<ImageBitmap?>(null)
        private set

    private fun file(context: Context) = File(File(context.filesDir, "wallpaper").apply { mkdirs() }, "home.jpg")

    suspend fun load(context: Context) = withContext(Dispatchers.IO) {
        val f = file(context)
        if (!f.exists()) return@withContext
        val bmp = runCatching { decode(ImageDecoder.createSource(f), context) }.getOrNull() ?: return@withContext
        publish(bmp)
    }

    /** Takes [uri] (from the photo picker) as the wallpaper. */
    suspend fun set(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val bmp = runCatching { decode(ImageDecoder.createSource(context.contentResolver, uri), context) }.getOrNull()
            ?: return@withContext false
        runCatching { file(context).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
        publish(bmp)
        true
    }

    fun clear(context: Context) {
        file(context).delete()
        home = null
        homeBlurred = null
    }

    private suspend fun publish(bmp: Bitmap) {
        val blurred = withContext(Dispatchers.Default) { blur(bmp) }
        withContext(Dispatchers.Main) {
            home = bmp.asImageBitmap()
            homeBlurred = blurred.asImageBitmap()
        }
    }

    /** Decoded no bigger than needed to cover the screen (either way round), in software memory. */
    private fun decode(src: ImageDecoder.Source, context: Context): Bitmap {
        val dm = context.resources.displayMetrics
        val long = maxOf(dm.widthPixels, dm.heightPixels)
        val short = minOf(dm.widthPixels, dm.heightPixels)
        return ImageDecoder.decodeBitmap(src) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            // enough for the screen's long side along the picture's long side, and the short
            // side along the short one
            val scale = maxOf(long / maxOf(w, h).toFloat(), short / minOf(w, h).toFloat()).coerceAtMost(1f)
            if (scale < 1f) d.setTargetSize((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
        }
    }

    /** A strong, smooth blur: down to a sixth, three box blurs (≈ a gaussian), drawn scaled up. */
    private fun blur(src: Bitmap): Bitmap {
        val w = (src.width / 6).coerceAtLeast(8)
        val h = (src.height / 6).coerceAtLeast(8)
        val small = Bitmap.createScaledBitmap(src, w, h, true).copy(Bitmap.Config.ARGB_8888, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        repeat(3) {
            boxPass(px, tmp, w, h, 5, horizontal = true)
            boxPass(tmp, px, w, h, 5, horizontal = false)
        }
        small.setPixels(px, 0, w, 0, 0, w, h)
        return small
    }

    private fun boxPass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val n = if (horizontal) w else h
        val lines = if (horizontal) h else w
        val div = 2 * r + 1
        for (line in 0 until lines) {
            fun at(i: Int): Int {
                val c = i.coerceIn(0, n - 1)
                return if (horizontal) src[line * w + c] else src[c * w + line]
            }
            var sr = 0; var sg = 0; var sb = 0
            for (i in -r..r) {
                val p = at(i)
                sr += (p shr 16) and 0xFF; sg += (p shr 8) and 0xFF; sb += p and 0xFF
            }
            for (i in 0 until n) {
                val out = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                if (horizontal) dst[line * w + i] = out else dst[i * w + line] = out
                val add = at(i + r + 1)
                val sub = at(i - r)
                sr += ((add shr 16) and 0xFF) - ((sub shr 16) and 0xFF)
                sg += ((add shr 8) and 0xFF) - ((sub shr 8) and 0xFF)
                sb += (add and 0xFF) - (sub and 0xFF)
            }
        }
    }
}

/**
 * Draws [img] to cover a screen of [screen] size (centre crop), shifted up by [top] px: for a box
 * that starts [top] below the top of the screen, so its picture lines up with one drawn full screen.
 */
fun DrawScope.drawCover(img: ImageBitmap, screen: Size = size, top: Float = 0f, alpha: Float = 1f) {
    val iw = img.width.toFloat()
    val ih = img.height.toFloat()
    val scale = maxOf(screen.width / iw, screen.height / ih)
    val sw = screen.width / scale
    val sh = screen.height / scale
    val sx = (iw - sw) / 2f
    val sy = (ih - sh) / 2f
    drawImage(
        img,
        srcOffset = IntOffset(sx.roundToInt(), sy.roundToInt()),
        srcSize = IntSize(sw.roundToInt().coerceAtLeast(1), sh.roundToInt().coerceAtLeast(1)),
        dstOffset = IntOffset(0, (-top).roundToInt()),
        dstSize = IntSize(screen.width.roundToInt(), screen.height.roundToInt()),
        alpha = alpha,
        filterQuality = FilterQuality.High,
    )
}
