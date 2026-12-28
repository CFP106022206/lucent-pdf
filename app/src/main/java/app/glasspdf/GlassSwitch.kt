package app.glasspdf

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * Shared design: this file is the same in 流璃 and 流璃PDF but for its package line. It needs
 * only GlassStyle, CapsuleShape and Modifier.glassThumb from Glass.kt (the same in both).
 */

/**
 * On / off switch, iOS 26: a white pill in a capsule track (63 × 28 dp). Pressed, the pill swells
 * into a clear glass lens, taller than the track, the track seen magnified through it; it slides
 * across (under the finger if dragged, rubber-banding past the ends) while the track turns to
 * [onColor], and once there shrinks back into the pill.
 *
 * A tap flips it; a drag sets it by where the thumb is let go; a finger that goes up or down
 * instead (scrolling the page) leaves it as it was.
 *
 * [under]: what holds the switch (e.g. a glass panel), for the lens to look through as well.
 */
@Composable
fun GlassSwitch(
    on: Boolean,
    onChange: (Boolean) -> Unit,
    dark: Boolean,
    modifier: Modifier = Modifier,
    onColor: Color = if (dark) Color(0xFF30D158) else Color(0xFF34C759),
    offColor: Color = if (dark) Color(0x5C787880) else Color(0x29787880),
    enabled: Boolean = true,
    under: Backdrop? = null,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val track = rememberLayerBackdrop()
    val behind = if (under != null) rememberCombinedBackdrop(under, track) else track
    val style = GlassStyle.of(dark, readable = false)
    /** Thumb: 0 off … 1 on (a little past either while dragged). */
    val pos = remember { Animatable(if (on) 1f else 0f) }
    /** 0 = the white pill, 1 = the glass lens. */
    val lift = remember { Animatable(0f) }
    var held by remember { mutableStateOf(false) }
    // the gesture lives across recompositions: read the latest values, not the first ones
    val current by rememberUpdatedState(on)
    val change by rememberUpdatedState(onChange)
    LaunchedEffect(on) {
        val to = if (on) 1f else 0f
        if (!held && pos.targetValue != to) pos.animateTo(to, Travel)
    }
    val travelPx = with(density) { (TrackW - ThumbW - Pad * 2).toPx() }
    val padPx = with(density) { Pad.toPx() }
    val thumbAt: androidx.compose.ui.unit.Density.() -> IntOffset = {
        IntOffset((padPx + pos.value * travelPx).roundToInt(), padPx.roundToInt())
    }
    Box(
        modifier
            .size(TrackW, TrackH)
            .semantics {
                role = Role.Switch
                stateDescription = if (on) "开" else "关"
                if (enabled) onClick { change(!current); true }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val d = awaitFirstDown()
                    held = true
                    scope.launch { lift.animateTo(1f, Swell) }
                    val from = pos.value
                    var moved = false
                    var dropped = false
                    while (true) {
                        val e = awaitPointerEvent()
                        val ch = e.changes.firstOrNull { it.id == d.id } ?: run { dropped = true; null } ?: break
                        if (!ch.pressed) break
                        if (!moved && ch.isConsumed) { dropped = true; break } // the page scrolls
                        val dx = ch.position.x - d.position.x
                        val dy = ch.position.y - d.position.y
                        if (!moved) {
                            if (abs(dy) > viewConfiguration.touchSlop && abs(dy) > abs(dx)) { dropped = true; break }
                            if (abs(dx) > viewConfiguration.touchSlop) moved = true
                        }
                        if (moved) {
                            ch.consume()
                            val raw = from + dx / travelPx
                            // rubber band past the ends
                            fun band(x: Float) = x * 0.25f / (1f + x * 2f)
                            val t = when {
                                raw < 0f -> -band(-raw)
                                raw > 1f -> 1f + band(raw - 1f)
                                else -> raw
                            }
                            scope.launch { pos.snapTo(t) }
                        }
                    }
                    held = false
                    val to = when {
                        dropped -> current
                        moved -> pos.value > 0.5f
                        else -> !current
                    }
                    if (to != current) change(to)
                    scope.launch {
                        launch { pos.animateTo(if (to) 1f else 0f, Travel) }
                        // a tap crosses as the lens, then settles; a drag has already got there
                        delay(if (moved || dropped) 60 else 200)
                        lift.animateTo(0f, Settle)
                    }
                }
            },
    ) {
        // the track: what the lens looks at (its colour follows the thumb across)
        Box(
            Modifier
                .size(TrackW, TrackH)
                .layerBackdrop(track)
                .drawBehind {
                    val f = pos.value.coerceIn(0f, 1f)
                    drawRoundRect(lerp(offColor, onColor, f), cornerRadius = CornerRadius(size.height / 2f))
                },
        )
        // resting thumb: the white pill, fading as the lens swells
        Box(
            Modifier
                .offset(thumbAt)
                .size(ThumbW, ThumbH)
                .graphicsLayer {
                    alpha = (1f - lift.value * 1.6f).coerceIn(0f, 1f)
                    val k = 1f + 0.3f * lift.value
                    scaleX = k
                    scaleY = k
                    shadowElevation = 2.dp.toPx() * alpha
                    shape = CapsuleShape
                    clip = true
                }
                .drawBehind { drawRect(Color.White) },
        )
        if (lift.value > 0.01f) {
            Box(
                Modifier
                    .offset(thumbAt)
                    .size(ThumbW, ThumbH)
                    .glassThumb(
                        behind, style,
                        alpha = { (lift.value * 1.4f).coerceIn(0f, 1f) },
                        scaleX = { 1f + (LensX - 1f) * lift.value },
                        scaleY = { 1f + (LensY - 1f) * lift.value },
                    ),
            )
        }
    }
}

private val TrackW = 63.dp
private val TrackH = 28.dp
private val Pad = 2.dp
private val ThumbW = 37.dp
private val ThumbH = 24.dp
/** The lens against the pill: about 56 × 38 dp, standing out of the track above and below. */
private const val LensX = 1.5f
private const val LensY = 1.58f

private val Swell = spring<Float>(dampingRatio = 0.62f, stiffness = 600f)
private val Travel = spring<Float>(dampingRatio = 0.68f, stiffness = 420f)
private val Settle = spring<Float>(dampingRatio = 0.85f, stiffness = 420f)
