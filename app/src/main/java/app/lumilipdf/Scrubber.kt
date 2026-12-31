package app.lumilipdf

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.layout
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.input.pointer.util.VelocityTracker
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

private const val HOLD_MS = 200L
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
    /** A finger holds the thumb (grabbed also stays on while it glides after a throw, for the page bubble): it shows wide. */
    var held by remember { mutableStateOf(false) }
    /** Counts glides: one ending lets go of the thumb only if no touch has caught it since. */
    val glides = remember { intArrayOf(0) }
    /** Bumped by a touch on the strip, and when it lifts: the thumb shows again, 1.5 s from then. */
    var poke by remember { mutableIntStateOf(0) }

    LaunchedEffect(state) {
        var first = true
        // the pages moving, a touch, and the bounce past an end (no scroll, but it looks like one)
        snapshotFlow { Triple(state.offY, poke, state.bounce) }.collectLatest {
            if (first) { first = false; return@collectLatest }
            visible = true
            delay(1500)
            while (grabbed) delay(200)
            visible = false
        }
    }

    val alpha by animateFloatAsState(if (visible || grabbed) 1f else 0f, tween(if (visible) 120 else 350), label = "scrubAlpha")
    val thumbW by animateDpAsState(if (held) 9.dp else 4.5.dp, spring(0.6f, 1500f), label = "thumbW")
    if (alpha == 0f && !visible) return

    val edge = with(density) { 6.dp.toPx() }
    val minThumb = with(density) { 44.dp.toPx() }
    val maxThumb = with(density) { 200.dp.toPx() }
    /** Track the thumb runs along, end to end (thumb included). */
    fun trackAll() = (state.viewportH - state.padBottom - edge - (state.padTop + edge)).coerceAtLeast(1f)
    /**
     * As iOS: as long as the part of the document on screen is of the whole (a short document a long
     * thumb, zooming in a shorter one), never under 44 dp, never over 200 dp (the most the system keeps
     * from the back gesture, so all of the thumb is always quick to grab). A function: read when it is used, so the
     * touch code (set up once) sees it change too.
     */
    fun thumbH(): Float {
        val range = state.maxOffY - state.minOffY
        val shown = state.viewportH / (range + state.viewportH).coerceAtLeast(1f)
        // coerceAtLeast, then coerceAtMost: coerceIn throws when a short track (before layout) is under 44 dp.
        return (trackAll() * shown).coerceAtLeast(minThumb).coerceAtMost(maxThumb).coerceAtMost(trackAll())
    }
    fun trackTop() = state.padTop + edge
    fun trackLen() = (trackAll() - thumbH()).coerceAtLeast(1f)
    /** The room round the thumb kept from the back gesture: 44 dp past each end, 200 dp at most (the system's limit). */
    fun exclusionH() = with(density) { (thumbH() + 88.dp.toPx()).coerceAtMost(200.dp.toPx()) }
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
            .width(52.dp)
            .alpha(alpha)
            .pointerInput(state) {
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    // a touch as the thumb fades keeps it (else it goes under the finger, the touch
                    // cancelled and taken for a tap)
                    visible = true
                    poke++
                    // a touch stops the pages where they are (a fling going on would move the thumb
                    // away from the finger and fight the drag). A thumb gliding after a throw only
                    // stops: taking hold of it again is a hold as any (and the touch is no tap).
                    val gliding = grabbed
                    glides[0]++
                    state.fling?.stop()
                    grabbed = false
                    val y0 = thumbY()
                    val onThumb = down.position.y in (y0 - 44.dp.toPx())..(y0 + thumbH() + 44.dp.toPx())
                    var outcome = if (onThumb) PENDING else NOT_THUMB
                    if (outcome == PENDING) {
                        // Member withTimeoutOrNull of AwaitPointerEventScope.
                        withTimeoutOrNull(HOLD_MS) {
                            while (true) {
                                val c = awaitPointerEvent().changes.first()
                                if (!c.pressed) { outcome = UP; break }
                                // a finger held still still wobbles a little: twice the slop before it counts as a drag
                                if ((c.position - down.position).getDistance() > slop * 2) { outcome = MOVED; break }
                            }
                        }
                        if (outcome == PENDING) outcome = HELD
                    }
                    when (outcome) {
                        HELD -> {
                            grabbed = true
                            held = true
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            val startFrac = state.scrollFraction
                            val startY = down.position.y
                            val tracker = VelocityTracker()
                            tracker.addPosition(down.uptimeMillis, down.position)
                            while (true) {
                                val c = awaitPointerEvent().changes.first()
                                if (!c.pressed) break
                                c.consume()
                                tracker.addPosition(c.uptimeMillis, c.position)
                                state.scrollToFraction(startFrac + (c.position.y - startY) / trackLen())
                            }
                            held = false
                            // thrown: the thumb glides on (the page bubble showing till it stops)
                            val v = tracker.calculateVelocity().y
                            val f = state.fling
                            val n = ++glides[0]
                            if (f != null && kotlin.math.abs(v) > 400f) f.glide(state, v, trackLen(), density.density) { if (glides[0] == n) grabbed = false }
                            else grabbed = false
                        }
                        UP -> if (!gliding) onTap()
                        else -> {
                            // Not a hold: act like the page underneath (scroll, or tap to toggle the bars).
                            var lastPos = down.position
                            var movedAny = outcome == MOVED
                            val tracker = VelocityTracker()
                            tracker.addPosition(down.uptimeMillis, down.position)
                            while (true) {
                                val c = awaitPointerEvent().changes.first()
                                if (!c.pressed) {
                                    if (!movedAny) { if (!gliding) onTap() }
                                    // flung as the page would be
                                    else tracker.calculateVelocity().let { v -> state.fling?.fling(state, -v.x, -v.y, density.density) }
                                    break
                                }
                                tracker.addPosition(c.uptimeMillis, c.position)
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
                    poke++ // lifted: shown 1.5 s more from here
                }
            },
    ) {
        // Where the thumb can be taken hold of is kept out of the system's back gesture (the right
        // edge with gesture navigation): else the system holds every touch there ~150 ms to see
        // whether it is a swipe back before the app gets it. Only while the scrubber shows; the
        // system allows 200 dp of such room per edge.
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(0, (thumbY() + thumbH() / 2 - exclusionH() / 2).roundToInt()) }
                .width(52.dp)
                .height(with(density) { exclusionH().toDp() })
                .systemGestureExclusion(),
        )
        // Past either end (the bounce) the thumb is squashed against that end as iOS's: as much
        // shorter as the pages are past it, down to a dot; its end at the edge stays put. Read in
        // layout, so it follows the bounce frame by frame.
        fun squash() = kotlin.math.abs(state.bounce)
        fun shownH() = (thumbH() - squash()).coerceAtLeast(with(density) { thumbW.toPx() })
        fun shownY() = if (state.bounce < 0f) thumbY() + thumbH() - shownH() else thumbY()
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(-with(density) { 4.dp.roundToPx() }, shownY().roundToInt()) }
                .layout { m, _ ->
                    val pl = m.measure(Constraints.fixed(thumbW.roundToPx(), shownH().roundToInt()))
                    layout(pl.width, pl.height) { pl.place(0, 0) }
                }
                // iOS-like: dark thumb on light pages (light on dark ones), one even colour (no
                // lighter outline round a darker middle)
                .background(
                    (if (pageDark) Color.White else Color.Black).copy(alpha = if (held) 0.72f else 0.42f),
                    CapsuleShape,
                ),
        )
    }
}
