package app.lumilipdf

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import kotlin.math.sign

/**
 * Jelly for something dragged around (text loupe, markup ball). Its leading side goes exactly where
 * it is taken; its trailing side is a soft spring that lags behind and gets dragged along, so it
 * stretches one-sidedly along the way it moves (and thins across), most when the speed changes.
 * Running into a wall knocks it into a squash (shorter that way, a bit longer across) that springs
 * back by itself. [w] and [h] are its size in dp.
 */
@Stable
class DragJelly(
    private val w: Float,
    private val h: Float,
    /** Damping ratio of the trailing side: lower is springier. */
    damping: Float = 0.68f,
    /** Stiffness of the trailing side: higher catches up sooner (follows the finger more tightly). */
    private val stiffness: Float = LagK,
) {
    private val lagC = damping * 2f * kotlin.math.sqrt(stiffness)

    /** Leading minus trailing side, dp. */
    private var lagX by mutableFloatStateOf(0f)
    private var lagY by mutableFloatStateOf(0f)
    /** Wall squash, < 0 squashed. */
    private var jx by mutableFloatStateOf(0f)
    private var jy by mutableFloatStateOf(0f)

    private fun ex() = (abs(lagX) * LagStretch / w).coerceAtMost(0.45f)
    private fun ey() = (abs(lagY) * LagStretch / h).coerceAtMost(0.45f)

    fun scaleX() = (1f + ex()) * (1f - 0.4f * ey()) * (1f + jx) * (1f - 0.55f * jy)
    fun scaleY() = (1f + ey()) * (1f - 0.4f * ex()) * (1f + jy) * (1f - 0.55f * jx)

    /** The stretch grows backwards only: how far (px) to move the centre back. */
    fun shift(density: Float) = Offset(
        -sign(lagX) * ex() * w * density / 2f,
        -sign(lagY) * ey() * h * density / 2f,
    )

    /**
     * Follows [head] (top-left in px, where it is drawn) every frame while anything moves, and
     * sleeps while it is still. [walls] says whether it is held against a side horizontally / vertically.
     */
    suspend fun run(density: Float, head: () -> Offset, walls: () -> Pair<Boolean, Boolean>) {
        var tail = Offset.Unspecified
        var tv = Offset.Zero
        var dx = 0f
        var dy = 0f
        var prev = Offset.Unspecified
        var v = Offset.Zero
        var lastT = 0L
        var wallX = false
        var wallY = false
        var moved = false
        while (true) {
            // asleep only when nothing moved last frame either: a steady drag starts with zero lag,
            // and sleeping then would restart the trailing side under the finger every frame
            if (!moved && abs(lagX) < 0.05f && abs(lagY) < 0.05f && abs(jx) < 0.002f && abs(jy) < 0.002f &&
                tv.getDistance() < 0.5f && abs(dx) < 0.01f && abs(dy) < 0.01f
            ) {
                // at rest: forget everything and sleep until it moves (a jump starts afresh there)
                lagX = 0f; lagY = 0f; jx = 0f; jy = 0f; dx = 0f; dy = 0f
                tv = Offset.Zero; v = Offset.Zero; lastT = 0L
                val still = head()
                snapshotFlow { head() }.first { it != still }
                tail = Offset.Unspecified
                prev = Offset.Unspecified
                walls().let { wallX = it.first; wallY = it.second }
            }
            withFrameNanos { t ->
                val dt = if (lastT == 0L) 1f / 60f else ((t - lastT) / 1e9f).coerceIn(0.001f, 0.05f)
                lastT = t
                val p = head()
                val hd = Offset(p.x / density, p.y / density)
                if (tail == Offset.Unspecified) tail = hd
                val acc = (hd - tail) * stiffness - tv * lagC
                tv += acc * dt
                tail += tv * dt
                lagX = hd.x - tail.x
                lagY = hd.y - tail.y
                moved = prev == Offset.Unspecified || hd != prev
                if (prev != Offset.Unspecified) v += ((hd - prev) / dt - v) * 0.35f
                prev = hd
                val (hitX, hitY) = walls()
                // only a real knock squashes (not resting against a side)
                if (hitX && !wallX && abs(v.x) > 120f) dx -= (0.003f * abs(v.x)).coerceAtMost(4f)
                if (hitY && !wallY && abs(v.y) > 120f) dy -= (0.003f * abs(v.y)).coerceAtMost(4f)
                wallX = hitX; wallY = hitY
                dx += (-JellyK * jx - JellyC * dx) * dt
                dy += (-JellyK * jy - JellyC * dy) * dt
                jx = (jx + dx * dt).coerceIn(-0.4f, 0.4f)
                jy = (jy + dy * dt).coerceIn(-0.4f, 0.4f)
            }
        }
    }

    companion object {
        /** Default trailing-side stiffness (soft). */
        const val LagK = 60f
        /** How much of the lag shows as stretch. */
        const val LagStretch = 0.6f
    }
}
