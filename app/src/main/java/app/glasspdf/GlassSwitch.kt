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
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.scale
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.runtimeShaderEffect
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.Shadow
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * Shared design: this file is the same in 流璃 and 流璃PDF but for its package line. It needs
 * only CapsuleShape from Glass.kt (the same in both).
 */

/**
 * On / off switch, iOS 26: a white pill in a capsule track (63 × 28 dp). Pressed, the pill swells
 * into a clear glass lens, taller than the track, the track seen shrunk through it (so more of the
 * clear glass itself shows, as on iOS); it slides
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
    /** The colour the switch sits on (iOS's grouped cell by default): the lens shows it round the shrunk track. */
    surface: Color = if (dark) Color(0xFF1C1C1E) else Color.White,
    under: Backdrop? = null,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val track = rememberLayerBackdrop()
    val behind = if (under != null) rememberCombinedBackdrop(under, track) else track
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
            // the lens, at its full size, centred on the thumb (it grows out of the pill)
            val lensAt: androidx.compose.ui.unit.Density.() -> IntOffset = {
                val cx = padPx + pos.value * travelPx + ThumbW.toPx() / 2f
                val cy = padPx + ThumbH.toPx() / 2f
                IntOffset((cx - LensW.toPx() / 2f).roundToInt(), (cy - LensH.toPx() / 2f).roundToInt())
            }
            Box(Modifier.offset(lensAt).size(LensW, LensH).switchLens(behind, dark, surface) { lift.value })
        }
    }
}

/**
 * The switch's lens, unlike the buttons' glass: what is under it is shrunk in the middle (so more of
 * the clear glass itself shows), and the rim magnifies instead of squeezing — a band round the edge
 * shows a stretched slice of what lies just inside it. [lift] 0..1 grows it out of the pill.
 */
private fun Modifier.switchLens(backdrop: Backdrop, dark: Boolean, surface: Color, lift: () -> Float): Modifier = drawBackdrop(
    backdrop = backdrop,
    shape = { CapsuleShape },
    effects = {
        runtimeShaderEffect("GlassSwitchLens", LensShader, "content") {
            setFloatUniform("size", size.width, size.height)
            setFloatUniform("offset", -padding, -padding)
            setFloatUniform("rim", size.height * RimShare)
            setFloatUniform("edgeSlope", EdgeSlope)
        }
    },
    highlight = { LensRim },
    shadow = { Shadow(radius = 14.dp, color = Color.Black.copy(alpha = if (dark) 0.35f else 0.14f)) },
    layerBlock = {
        val l = lift()
        alpha = (l * 1.4f).coerceIn(0f, 1f)
        scaleX = lensScaleX(l)
        scaleY = lensScaleY(l)
        compositingStrategy = CompositingStrategy.ModulateAlpha
    },
    onDrawBackdrop = { draw ->
        // round the shrunk track: what it sits on
        drawRect(surface)
        val l = lift()
        val m = 1f + (Minify - 1f) * l
        // undo the layer's growing, then shrink
        scale(m / lensScaleX(l), m / lensScaleY(l), center) { draw() }
    },
)

private fun lensScaleX(l: Float) = ThumbW / LensW + (1f - ThumbW / LensW) * l
private fun lensScaleY(l: Float) = ThumbH / LensH + (1f - ThumbH / LensH) * l

private val LensRim = Highlight(
    width = 0.8.dp,
    blurRadius = 0.6.dp,
    alpha = 0.6f,
    style = HighlightStyle.Default(color = Color.White.copy(alpha = 0.5f), angle = 90f, falloff = 2f),
)

/**
 * Rim that magnifies (a capsule, wider than tall): a pixel [e] from the edge, within the rim, shows
 * what is a little further in, so that the band is stretched — not at all where the rim begins,
 * [edgeSlope] times (< 1: magnified) at the very edge, smoothly in between.
 */
private const val LensShader = """
uniform shader content;
uniform float2 size;
uniform float2 offset;
uniform float rim;
uniform float edgeSlope;

half4 main(float2 coord) {
    float2 h = size * 0.5;
    float2 p = coord + offset - h;
    float r = h.y;
    float a = max(h.x - r, 0.0);
    float2 q = float2(sign(p.x) * max(abs(p.x) - a, 0.0), p.y);
    float len = length(q);
    float e = r - len;
    if (e >= rim || len < 0.0001) return content.eval(coord);
    float t = (rim - max(e, 0.0)) / rim;
    float se = rim - rim * (t - (1.0 - edgeSlope) * t * t * 0.5);
    float2 n = q / len;
    return content.eval(coord + n * (e - se));
}
"""

private val TrackW = 63.dp
private val TrackH = 28.dp
private val Pad = 2.dp
private val ThumbW = 37.dp
private val ThumbH = 24.dp
/** The lens: standing out of the track above and below. */
private val LensW = 56.dp
private val LensH = 38.dp
/** What the lens shows, against the real thing: shrunk, as iOS's. */
private const val Minify = 0.7f
/** The magnifying rim: its width (share of the lens's height) and how stretched it is at the very edge. */
private const val RimShare = 0.34f
private const val EdgeSlope = 0.3f

private val Swell = spring<Float>(dampingRatio = 0.62f, stiffness = 600f)
private val Travel = spring<Float>(dampingRatio = 0.68f, stiffness = 420f)
private val Settle = spring<Float>(dampingRatio = 0.85f, stiffness = 420f)
