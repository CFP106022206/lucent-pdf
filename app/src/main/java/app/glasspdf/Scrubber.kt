package app.glasspdf

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.LayerBackdrop
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt

private const val HOLD_MS = 260L
private const val PENDING = 0
private const val HELD = 1
private const val UP = 2
private const val MOVED = 3
private const val NOT_THUMB = 4

/**
 * iOS-style scroll indicator on the right edge. Shows while the document moves. Touch and hold
 * the thumb: it vibrates, swells, and then dragging scrubs through the whole document with a
 * page bubble beside it. A drag that starts without the hold just scrolls the page as usual.
 */
@Composable
fun BoxScope.Scrubber(
    state: ViewerState,
    backdrop: LayerBackdrop,
    style: GlassStyle,
    /** Pages shown inverted (dark): the thumb sits on the page, so it contrasts with the page, not the glass style. */
    pageDark: Boolean,
    onTap: () -> Unit,
    /** True while the thumb is held (the page bubble is showing). */
    onGrabbed: (Boolean) -> Unit = {},
) {
    if (state.pageCount < 2) return
    val density = LocalDensity.current
    val view = LocalView.current
    var visible by remember { mutableStateOf(false) }
    var grabbed by remember { mutableStateOf(false) }
    LaunchedEffect(grabbed) { onGrabbed(grabbed) }

    LaunchedEffect(state) {
        var first = true
        snapshotFlow { state.offY }.collectLatest {
            if (first) { first = false; return@collectLatest }
            visible = true
            delay(1300)
            while (grabbed) delay(200)
            visible = false
        }
    }

    val alpha by animateFloatAsState(if (visible || grabbed) 1f else 0f, tween(if (visible) 120 else 350), label = "scrubAlpha")
    val thumbW by animateDpAsState(if (grabbed) 9.dp else 4.5.dp, spring(0.6f), label = "thumbW")
    if (alpha == 0f && !visible) return

    val thumbH = with(density) { 44.dp.toPx() }
    val edge = with(density) { 6.dp.toPx() }
    fun trackTop() = state.padTop + edge
    fun trackLen() = (state.viewportH - state.padBottom - edge - trackTop() - thumbH).coerceAtLeast(1f)
    fun thumbY() = trackTop() + state.scrollFraction * trackLen()

    // Page bubble while scrubbing.
    if (grabbed) {
        GlassBox(
            backdrop, style,
            Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(-with(density) { 34.dp.roundToPx() }, (thumbY() - with(density) { 46.dp.toPx() }).coerceAtLeast(state.padTop).roundToInt()) }
                .height(40.dp),
        ) {
            BasicText(
                "${state.currentPage + 1} / ${state.pageCount}",
                Modifier.padding(horizontal = 16.dp),
                style = TextStyle(color = style.content, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
            )
        }
    }

    Box(
        Modifier
            .align(Alignment.TopEnd)
            .fillMaxHeight()
            .width(44.dp)
            .alpha(alpha)
            .pointerInput(state) {
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val y0 = thumbY()
                    val onThumb = down.position.y in (y0 - 36.dp.toPx())..(y0 + thumbH + 36.dp.toPx())
                    var outcome = if (onThumb) PENDING else NOT_THUMB
                    if (onThumb) {
                        // Member withTimeoutOrNull of AwaitPointerEventScope.
                        withTimeoutOrNull(HOLD_MS) {
                            while (true) {
                                val c = awaitPointerEvent().changes.first()
                                if (!c.pressed) { outcome = UP; break }
                                if ((c.position - down.position).getDistance() > slop) { outcome = MOVED; break }
                            }
                        }
                        if (outcome == PENDING) outcome = HELD
                    }
                    when (outcome) {
                        HELD -> {
                            grabbed = true
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            val startFrac = state.scrollFraction
                            val startY = down.position.y
                            while (true) {
                                val c = awaitPointerEvent().changes.first()
                                if (!c.pressed) break
                                c.consume()
                                state.scrollToFraction(startFrac + (c.position.y - startY) / trackLen())
                            }
                            grabbed = false
                        }
                        UP -> onTap()
                        else -> {
                            // Not a hold: act like the page underneath (scroll, or tap to toggle the bars).
                            var lastPos = down.position
                            var movedAny = outcome == MOVED
                            while (true) {
                                val c = awaitPointerEvent().changes.first()
                                if (!c.pressed) {
                                    if (!movedAny) onTap()
                                    break
                                }
                                if (!movedAny && (c.position - down.position).getDistance() <= slop) continue
                                movedAny = true
                                val d: Offset = c.position - lastPos
                                lastPos = c.position
                                c.consume()
                                state.scrollX(-d.x)
                                state.scrollY(-d.y)
                            }
                        }
                    }
                }
            },
    ) {
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(-with(density) { 4.dp.roundToPx() }, thumbY().roundToInt()) }
                .width(thumbW)
                .height(44.dp)
                // iOS-like: dark thumb on light pages (light on dark ones), with a faint opposite
                // outline so it still shows over pictures or mixed content.
                .background(
                    (if (pageDark) Color.White else Color.Black).copy(alpha = if (grabbed) 0.72f else 0.42f),
                    CapsuleShape,
                )
                .border(0.75.dp, (if (pageDark) Color.Black else Color.White).copy(alpha = 0.35f), CapsuleShape),
        )
    }
}
