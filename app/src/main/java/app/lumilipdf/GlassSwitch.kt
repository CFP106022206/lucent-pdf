package app.lumilipdf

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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpOffset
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
import kotlin.math.sign
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.first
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
    val view = androidx.compose.ui.platform.LocalView.current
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
    val changeTo by rememberUpdatedState(onChange)
    // every flip gives a tick as iOS's: a tap's (or accessibility's) as it flips, a drag's each
    // time the thumb crosses the middle under the finger
    val tick: (Boolean) -> Unit = { v ->
        view.performHapticFeedback(
            if (v) android.view.HapticFeedbackConstants.TOGGLE_ON else android.view.HapticFeedbackConstants.TOGGLE_OFF,
        )
    }
    val change: (Boolean) -> Unit = { v ->
        tick(v)
        changeTo(v)
    }
    LaunchedEffect(on) {
        val to = if (on) 1f else 0f
        if (!held && pos.targetValue != to) pos.animateTo(to, Travel)
    }
    val onText = stringResource(R.string.switch_on)
    val offText = stringResource(R.string.switch_off)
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
                stateDescription = if (on) onText else offText
                if (enabled) onClick { change(!current); true }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val d = awaitFirstDown()
                    held = true
                    scope.launch { lift.animateTo(1f, Swell) }
                    val from = pos.value
                    var side = from > 0.5f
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
                            if ((t > 0.5f) != side) {
                                side = t > 0.5f
                                tick(side)
                            }
                        }
                    }
                    held = false
                    val to = when {
                        dropped -> current
                        moved -> pos.value > 0.5f
                        else -> !current
                    }
                    // a drag has ticked as it crossed
                    if (to != current) if (moved) changeTo(to) else change(to)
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
            // the lens, at its full size (bigger than the switch: measured as it is, not squeezed
            // into the track's box), centred on the thumb (it grows out of the pill)
            Box(
                Modifier
                    .layout { m, _ ->
                        val w = LensW.roundToPx()
                        val h = LensH.roundToPx()
                        val p = m.measure(Constraints.fixed(w, h))
                        layout(0, 0) {
                            val cx = padPx + pos.value * travelPx + ThumbW.toPx() / 2f
                            val cy = padPx + ThumbH.toPx() / 2f
                            p.place((cx - w / 2f).roundToInt(), (cy - h / 2f).roundToInt())
                        }
                    }
                    .switchLens(behind, dark, surface) { lift.value },
            )
        }
    }
}

/**
 * The switch's lens, as iOS 26's (fitted to a screenshot of it): what is under it is shrunk (0.8
 * tall, 0.92 wide), so more of the clear glass itself shows, and its rim pulls in hard from further
 * inside (as the buttons' glass does, but much more), which draws what lies round the track into
 * thick curling bands. [lift] 0..1 grows it out of the pill.
 */
private fun Modifier.switchLens(
    backdrop: Backdrop,
    dark: Boolean,
    surface: Color,
    /** Its size at rest (lift 0) against its full size: the pill it grows out of. */
    restX: Float = ThumbW / LensW,
    restY: Float = ThumbH / LensH,
    /** The slider knob's jelly: stretched along its way (> 1 wide) or squashed against an end. */
    jellyX: () -> Float = { 1f },
    jellyY: () -> Float = { 1f },
    lift: () -> Float,
): Modifier = drawBackdrop(
    backdrop = backdrop,
    shape = { CapsuleShape },
    effects = {
        val l = lift()
        val mx = 1f + (MinifyX - 1f) * l
        val my = 1f + (MinifyY - 1f) * l
        runtimeShaderEffect("GlassSwitchLens", LensShader, "content") {
            setFloatUniform("size", size.width, size.height)
            setFloatUniform("offset", -padding, -padding)
            setFloatUniform("rimHeight", size.height * RimShare)
            // the pull is in what is seen, which is shrunk
            setFloatUniform("amount", size.height * PullShare * mx, size.height * PullShare * my)
            setFloatUniform("tint", LensTint)
            // its shading, as iOS's (fitted): an inner shadow from the top left, a little light along the edge
            val pt = size.height / 39f
            setFloatUniform("innerOffset", 4f * pt, 10f * pt)
            setFloatUniform("innerBlur", 5f * 1.6f * pt)
            setFloatUniform("innerAlpha", if (dark) 0.42f else 0.25f)
            setFloatUniform("glow", 0.05f, 2.5f * pt)
        }
    },
    highlight = { LensRim },
    // a soft shadow below it (none above), and a thin dark line round it
    shadow = {
        Shadow(radius = 10.dp, offset = DpOffset(0.dp, 7.dp), color = Color.Black.copy(alpha = if (dark) 0.3f else 0.12f))
    },
    onDrawBehind = {
        val w = 1.4.dp.toPx()
        drawRoundRect(
            Color.Black.copy(alpha = if (dark) 0.5f else 0.18f),
            cornerRadius = CornerRadius(size.height / 2f),
            style = androidx.compose.ui.graphics.drawscope.Stroke(w),
        )
    },
    layerBlock = {
        val l = lift()
        alpha = (l * 1.4f).coerceIn(0f, 1f)
        scaleX = (restX + (1f - restX) * l) * jellyX()
        scaleY = (restY + (1f - restY) * l) * jellyY()
        compositingStrategy = CompositingStrategy.ModulateAlpha
    },
    onDrawBackdrop = { draw ->
        // round the shrunk track: what it sits on
        drawRect(surface)
        val l = lift()
        val mx = 1f + (MinifyX - 1f) * l
        val my = 1f + (MinifyY - 1f) * l
        // undo the layer's growing, then shrink
        scale(mx / ((restX + (1f - restX) * l) * jellyX()), my / ((restY + (1f - restY) * l) * jellyY()), center) { draw() }
    },
)

/**
 * The switch lens's bend on its own, for other glass that sits on a track (the tab switch's
 * lifted thumb): the track under it is shown shrunk ([minify] 0..1 of the way to the switch's
 * 0.92 × 0.8) and its rim pulls in hard from further inside, so the track's edges curl round the
 * rim as the switch's do. Nothing is drawn round the shrunk track (that is for a layer below to
 * show) and there is no shading: the glass above does that.
 */
fun Modifier.trackLens(
    backdrop: Backdrop,
    alpha: () -> Float,
    scaleX: () -> Float,
    scaleY: () -> Float,
    minify: () -> Float,
): Modifier = drawBackdrop(
    backdrop = backdrop,
    shape = { CapsuleShape },
    effects = {
        val l = minify()
        val mx = 1f + (MinifyX - 1f) * l
        val my = 1f + (MinifyY - 1f) * l
        runtimeShaderEffect("GlassTrackLens", LensShader, "content") {
            setFloatUniform("size", size.width, size.height)
            setFloatUniform("offset", -padding, -padding)
            setFloatUniform("rimHeight", size.height * RimShare)
            setFloatUniform("amount", size.height * TrackPullShare * mx * l, size.height * TrackPullShare * my * l)
            setFloatUniform("tint", 0f)
            setFloatUniform("innerOffset", 0f, 0f)
            setFloatUniform("innerBlur", 1f)
            setFloatUniform("innerAlpha", 0f)
            setFloatUniform("glow", 0f, 1f)
        }
    },
    highlight = null,
    shadow = null,
    layerBlock = {
        this.alpha = alpha()
        this.scaleX = scaleX()
        this.scaleY = scaleY()
        compositingStrategy = CompositingStrategy.ModulateAlpha
    },
    onDrawBackdrop = { draw ->
        val l = minify()
        // the backdrop comes drawn as it really lies (the library undoes the layer's growing)
        scale(1f + (MinifyX - 1f) * l, 1f + (MinifyY - 1f) * l, center) { draw() }
    },
)

/**
 * Stepless slider with the switch's glass: a [knobFill] pill (white by default; [knobRing] a ring
 * inside its edge), the switch's own thumb, on the track that [track] draws (given the knob's
 * middle and half its width). Pressed, the pill swells into the switch's clear lens, just as the
 * switch's does: it grows, the white fades, a soft shadow falls below it and the track shows
 * through it; let go, it shrinks back. [fraction] 0..1; [onChange] while the finger is down (a
 * tap moves it there too), [onEnd] once it lifts. [under]: what holds the slider (a glass panel),
 * for the lens to look through as well; else [surface] shows round the track.
 */
@Composable
fun GlassSlider(
    fraction: Float,
    onChange: (Float) -> Unit,
    dark: Boolean,
    modifier: Modifier = Modifier,
    knobFill: Color = Color.White,
    knobRing: Color? = null,
    onEnd: () -> Unit = {},
    surface: Color = if (dark) Color(0xFF1C1C1E) else Color.White,
    under: Backdrop? = null,
    track: DrawScope.(knobX: Float, knobHalfW: Float) -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val trackBd = rememberLayerBackdrop()
    val behind = if (under != null) rememberCombinedBackdrop(under, trackBd) else trackBd
    /** 0 = the resting pill, 1 = the glass lens. */
    val lift = remember { Animatable(0f) }
    val f by rememberUpdatedState(fraction.coerceIn(0f, 1f))
    val change by rememberUpdatedState(onChange)
    val end by rememberUpdatedState(onEnd)
    var widthPx by remember { mutableFloatStateOf(0f) }
    val r = with(density) { ThumbW.toPx() / 2f }
    val lensHalf = with(density) { LensW.toPx() / 2f }
    fun span() = (widthPx - 2 * r).coerceAtLeast(1f)
    /**
     * The knob, 0..1 along the track, as the tab switch's thumb: it springs after the finger (not
     * after the rounded value), goes a little past an end against a rubber band, and bounces back.
     */
    val pos = remember { Animatable(f) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(f) { if (!dragging && !pos.isRunning) pos.snapTo(f) }
    // Jelly (the tab switch's): moving fast stretches the knob; reaching an end knocks it into a
    // squash that springs back by itself. > 0 stretches, < 0 squashes.
    var jelly by remember { mutableFloatStateOf(0f) }
    var wallSide by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var dv = 0f
        var wasWall = false
        var lastT = 0L
        while (true) {
            if (abs(jelly) < 0.002f && abs(dv) < 0.01f && !pos.isRunning) {
                jelly = 0f; dv = 0f; lastT = 0L
                snapshotFlow { pos.isRunning }.first { it }
            }
            withFrameNanos { t ->
                val dt = if (lastT == 0L) 1f / 60f else ((t - lastT) / 1e9f).coerceIn(0.001f, 0.05f)
                lastT = t
                val v = abs(pos.velocity) * span() / (2 * r)   // knob widths a second
                val o = pos.value.let { if (it < 0f) it else if (it > 1f) it - 1f else 0f }
                val wall = o != 0f
                if (wall && !wasWall) {
                    wallSide = sign(o)
                    dv -= (0.5f * v).coerceIn(1.2f, 4.5f)
                }
                wasWall = wall
                val target = if (wall) 0f else (v * 0.02f).coerceAtMost(0.22f)
                dv += (-JellyK * (jelly - target) - JellyC * dv) * dt
                jelly = (jelly + dv * dt).coerceIn(-0.34f, 0.3f)
            }
        }
    }
    fun jx() = 1f + jelly
    fun jy() = 1f - jelly * 0.55f
    fun knobX() = r + span() * pos.value.coerceIn(0f, 1f)
    /** Squashed against an end, the far side gives way: the side at the end stays put. */
    fun squashShift(half: Float) = if (jelly < 0f) wallSide * half * -jelly else 0f
    Box(
        modifier
            .onSizeChanged { widthPx = it.width.toFloat() }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val d = awaitFirstDown()
                    d.consume()
                    dragging = true
                    scope.launch { lift.animateTo(1f, Swell) }
                    val sp = (size.width - 2 * r).coerceAtLeast(1f)
                    val k = sp / (2 * r)                                   // 1 = a knob's width
                    fun band(e: Float) = e * 0.3f / (1f + e * 0.8f)       // the tab switch's rubber band
                    fun aim(x: Float): Float {
                        val t = (x - r) / sp
                        return when {
                            t < 0f -> -band(-t * k) / k
                            t > 1f -> 1f + band((t - 1f) * k) / k
                            else -> t
                        }
                    }
                    change(((d.position.x - r) / sp).coerceIn(0f, 1f))
                    scope.launch { pos.animateTo(aim(d.position.x), KnobBounce) }
                    while (true) {
                        val e = awaitPointerEvent()
                        val ch = e.changes.firstOrNull { it.id == d.id } ?: break
                        if (!ch.pressed) break
                        ch.consume()
                        change(((ch.position.x - r) / sp).coerceIn(0f, 1f))
                        val a = aim(ch.position.x)
                        scope.launch { pos.animateTo(a, KnobFollow) }
                    }
                    dragging = false
                    end()
                    scope.launch {
                        launch { pos.animateTo(pos.targetValue.coerceIn(0f, 1f), KnobBounce) }
                        delay(60)
                        lift.animateTo(0f, Settle)
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        // the track: what the lens looks at
        Box(Modifier.matchParentSize().layerBackdrop(trackBd).drawBehind { track(knobX(), r) })
        // resting pill, fading as the lens swells (the switch's thumb)
        Box(
            Modifier
                .offset { IntOffset((knobX() - r + squashShift(r)).roundToInt(), 0) }
                .size(ThumbW, ThumbH)
                .graphicsLayer {
                    alpha = (1f - lift.value * 1.6f).coerceIn(0f, 1f)
                    val k = 1f + 0.3f * lift.value
                    scaleX = k * jx()
                    scaleY = k * jy()
                    // a tight shadow: on the thin track a switch's (2 dp) spreads too far
                    shadowElevation = 0.8.dp.toPx() * alpha
                    ambientShadowColor = Color.Black.copy(alpha = 0.5f)
                    spotShadowColor = Color.Black.copy(alpha = 0.35f)
                    shape = CapsuleShape
                    clip = true
                }
                .drawBehind {
                    drawRect(knobFill)
                    if (knobRing != null) {
                        val w = 2.5.dp.toPx()
                        drawRoundRect(
                            knobRing, Offset(w / 2f, w / 2f), Size(size.width - w, size.height - w),
                            CornerRadius((size.height - w) / 2f), style = androidx.compose.ui.graphics.drawscope.Stroke(w),
                        )
                    }
                },
        )
        if (lift.value > 0.01f) {
            // the lens at its full size, centred on the pill (it grows out of it). The box lays
            // its 0 × 0 child out at the start, halfway down: place round that.
            Box(
                Modifier
                    .layout { m, _ ->
                        val w = LensW.roundToPx()
                        val h = LensH.roundToPx()
                        val p = m.measure(Constraints.fixed(w, h))
                        layout(0, 0) { p.place((knobX() + squashShift(lensHalf) - w / 2f).roundToInt(), -h / 2) }
                    }
                    .switchLens(behind, dark, surface, jellyX = { jx() }, jellyY = { jy() }) { lift.value },
            )
        }
    }
}

/** Bright along the top and the bottom, as iOS's; the sides stay dark. */
private val LensRim = Highlight(
    width = 0.5.dp,
    blurRadius = 0.2.dp,
    alpha = 0.85f,
    style = HighlightStyle.Default(color = Color.White.copy(alpha = 0.8f), angle = 90f, falloff = 2f),
)

/**
 * The rim (a capsule, wider than tall): within [rimHeight] of the edge a pixel shows what is
 * further in along the normal, by up to [amount] at the very edge (a quarter circle's profile,
 * as the buttons' lens); a little white over all of it.
 */
private const val LensShader = """
uniform shader content;
uniform float2 size;
uniform float2 offset;
uniform float rimHeight;
uniform float2 amount;
uniform float tint;
uniform float2 innerOffset;
uniform float innerBlur;
uniform float innerAlpha;
uniform float2 glow;

float capsule(float2 p, float2 h) {
    float r = h.y;
    float a = max(h.x - r, 0.0);
    return length(float2(max(abs(p.x) - a, 0.0), p.y)) - r;
}

half4 main(float2 coord) {
    float2 h = size * 0.5;
    float2 p = coord + offset - h;
    float r = h.y;
    float a = max(h.x - r, 0.0);
    float2 q = float2(sign(p.x) * max(abs(p.x) - a, 0.0), p.y);
    float len = length(q);
    float e = r - len;
    float2 at = coord;
    if (e < rimHeight && len > 0.0001) {
        float u = 1.0 - max(e, 0.0) / rimHeight;
        float d = 1.0 - sqrt(max(1.0 - u * u, 0.0));
        at = coord - (q / len) * d * amount;
    }
    half4 c = content.eval(at);
    // inner shadow: dark where the shape, moved by innerOffset, does not reach (softened)
    float s = smoothstep(-innerBlur, innerBlur, capsule(p - innerOffset, h));
    c.rgb *= 1.0 - innerAlpha * s;
    // a little white over it all (screen), and light along the very edge
    c.rgb += (c.a - c.rgb) * tint;
    c.rgb += c.a * glow.x * exp(-max(e, 0.0) / glow.y);
    return c;
}
"""

private val TrackW = 63.dp
private val TrackH = 28.dp
private val Pad = 2.dp
/** How thick the line is that a GlassSlider runs along (the blue fill and the grey rest). */
val TrackLine = 10.dp
private val ThumbW = 37.dp
private val ThumbH = 24.dp
/** The lens: standing out of the track above and below. */
private val LensW = 60.dp
private val LensH = 39.dp
/** What the lens shows, against the real thing: shrunk, as iOS's (fitted). */
private const val MinifyX = 0.92f
private const val MinifyY = 0.8f
/**
 * The rim: its width and how far its edge pulls in, as shares of the lens's height (9.5 and 19.5
 * of 39; stronger than the still frame it was fitted to, as on the phone iOS's pulls the green
 * further round the edge).
 */
private const val RimShare = 0.245f
private const val PullShare = 0.5f
/** The same for [trackLens]: less (a wide, flat thumb would pull in too much of what lies round it). */
private const val TrackPullShare = 0.37f
/** White over what is seen through it (screen blend: lifts the dark, keeps the colour). */
private const val LensTint = 0.08f

private val Swell = spring<Float>(dampingRatio = 0.62f, stiffness = 600f)
/** The slider knob, as the tab switch's thumb: bouncy to a tap or back off an end, tight after the finger. */
private val KnobBounce = spring<Float>(dampingRatio = 0.6f, stiffness = 300f)
private val KnobFollow = spring<Float>(dampingRatio = 0.85f, stiffness = 1500f)
private val Travel = spring<Float>(dampingRatio = 0.68f, stiffness = 420f)
private val Settle = spring<Float>(dampingRatio = 0.85f, stiffness = 420f)
