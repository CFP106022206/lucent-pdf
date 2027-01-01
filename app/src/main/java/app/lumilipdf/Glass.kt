package app.lumilipdf

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.tween
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle

/** Colors for glass on a light (white pages) or dark (inverted pages) document. */
@Immutable
data class GlassStyle(
    val dark: Boolean,
    val tint: Color,
    val panelTint: Color,
    val content: Color,
    val secondary: Color,
    val separator: Color,
    /** What the glass sits over: the page's colour (dark glass can sit over white pages, see ReaderScreen). */
    val behind: Color = if (dark) Color(0xFF161618) else Color.White,
) {

    /**
     * The theme colour for things on this glass, mended (设置 › 提升可视度) for how the glass looks:
     * its tint over what is behind it (dark glass over a light page: over the reader's grey, the
     * darkest a light page gets). On dark glass only ever lighter, on light only darker, as its
     * own text (white / black) stands out. As far as its own text stands out, times 0.375, at most
     * 3 : 1: clear dark glass over a light page is mid grey, where even white is only ~3.4 : 1 and
     * a colour gets ~1.26 : 1 (still clear by its hue); over a dark page, or 易读 glass, 3 : 1.
     */
    val accent: Color get() {
        val under = when {
            dark && behind.luminance() > 0.5f -> ReaderGapLight
            dark -> Color(0xFF161618)
            else -> Color.White
        }
        val looks = tint.compositeOver(under)
        val own = if (dark) Color.White else Color.Black
        val target = (contrastOf(own.toArgb(), looks.toArgb()) * 0.375).coerceIn(1.0, 3.0)
        return mendAccent(rawAccent(dark), looks, if (dark) 1 else -1, target)
    }

    /** The theme colour for things on the page behind the glass (text selection). */
    val pageAccent: Color get() = mendAccent(rawAccent(dark), behind)

    /** Fill shown under a pressed row or button (as the browser's). */
    val press: Color get() = if (dark) Color(0x1FFFFFFF) else Color(0x12000000)

    /** Fill that stays: the track of a switch, a selected tool, a button's own capsule. */
    val well: Color get() = if (dark) Color(0x26FFFFFF) else Color(0x16000000)

    companion object {
        // the browser's glass, both apps alike: 通透 (clear) or 易读 (readable, more opaque)
        private val ClearLight = GlassStyle(
            dark = false,
            tint = Color(0x73FAFAFC), // white base: text behind stays out of the way, still clearly glass
            panelTint = Color(0x80F4F4F7),
            content = Color(0xFF111114),
            secondary = Color(0x99111114),
            separator = Color(0x22000000),
        )
        private val ClearDark = GlassStyle(
            dark = true,
            tint = Color(0x7D14141A), // black base
            panelTint = Color(0x801C1C20),
            content = Color(0xFFF5F5F7),
            secondary = Color(0x99F5F5F7),
            separator = Color(0x26FFFFFF),
        )
        private val ReadableLight = ClearLight.copy(tint = Color(0xD6FAFAFC), panelTint = Color(0xE3F4F4F7))
        private val ReadableDark = ClearDark.copy(tint = Color(0xD914141A), panelTint = Color(0xE31C1C20))

        /** The glass for a light / dark screen, 通透 or 易读 (the settings preview shows both). */
        fun of(dark: Boolean, readable: Boolean): GlassStyle = when {
            dark && readable -> ReadableDark
            dark -> ClearDark
            readable -> ReadableLight
            else -> ClearLight
        }

        /** [readableGlass]: the app's 通透 / 易读 setting. */
        val Light: GlassStyle get() = of(false, readableGlass)
        val Dark: GlassStyle get() = of(true, readableGlass)
    }
}

val CapsuleShape: Shape = Capsule()

/**
 * Press highlight inside a piece of glass (iOS 26: the glass lights up from where it is touched).
 * [center] is in the glass's own coordinates; [level] fades it in and out.
 */
@androidx.compose.runtime.Stable
class GlassGlow {
    var center by androidx.compose.runtime.mutableStateOf(androidx.compose.ui.geometry.Offset.Unspecified)
    val level = androidx.compose.animation.core.Animatable(0f)
    /** Where the glass is on screen, so buttons inside can say where they are. */
    var rect: Rect = Rect.Zero

    /** > 0: a small light of this radius (px) around the finger, for a button in the glass. */
    var spot by androidx.compose.runtime.mutableFloatStateOf(0f)

    /** Only this part of the glass lights up (glass coordinates), e.g. one of ‹ ›; null: all of it. */
    var clip: Rect? = null

    /** Set by a tap (a click, not a press that turned into a swipe): it lights up fully first. */
    var tapped = false

    suspend fun follow(pressed: Boolean, at: androidx.compose.ui.geometry.Offset = androidx.compose.ui.geometry.Offset.Unspecified) {
        if (pressed) {
            tapped = false
            center = at
            level.animateTo(1f, tween(90))
        } else {
            // a quick tap still lights up fully before it fades; a swipe just lets it go
            if (tapped && level.value < 0.95f) level.animateTo(1f, tween(70))
            tapped = false
            level.animateTo(0f, tween(if (level.value > 0.5f) 520 else 260))
        }
    }
}

/** The glow of the glass toolbar an item sits in. */
val LocalGlassGlow = staticCompositionLocalOf<GlassGlow?> { null }

/** true: [glass] lays out but draws nothing (its glass is drawn elsewhere, e.g. while it morphs). */
val LocalBareGlass = androidx.compose.runtime.compositionLocalOf { false }

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawGlow(g: GlassGlow, dark: Boolean) {
    val a = g.level.value
    if (a <= 0.005f) return
    val c = if (g.center.isSpecified) g.center else center
    val r = if (g.spot > 0f) g.spot else maxOf(size.height * 2.3f, size.width * 0.62f)
    val peak = if (g.spot > 0f) (if (dark) 0.8f else 1f) else if (dark) 0.6f else 0.95f
    val clip = g.clip
    if (clip != null) {
        clipRect(clip.left, clip.top, clip.right, clip.bottom) { glowRect(c, r, peak, a) }
        return
    }
    glowRect(c, r, peak, a)
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.glowRect(c: androidx.compose.ui.geometry.Offset, r: Float, peak: Float, a: Float) {
    drawRect(
        Brush.radialGradient(
            0f to Color.White.copy(alpha = peak * a),
            0.5f to Color.White.copy(alpha = peak * 0.62f * a),
            1f to Color.Transparent,
            center = c,
            radius = r,
        ),
    )
}

/** Set by the reader so glass can see how bright the page under it is. */
val LocalContentSampler = staticCompositionLocalOf<ContentSampler?> { null }

/** Edge highlight like iOS 26: light from above, so the top and bottom rims shine, sides stay dim. */
private val RimHighlight = Highlight(
    width = 0.8.dp,
    blurRadius = 0.6.dp,
    alpha = 0.55f,
    style = HighlightStyle.Default(color = Color.White.copy(alpha = 0.5f), angle = 90f, falloff = 2f),
)
private val PanelHighlight = RimHighlight.copy(width = 0.7.dp)

private class GlassBits {
    var rect: Rect = Rect.Zero
}

/**
 * Small floating glass: wide refracting rim (with a hint of dispersion), almost no blur; the same
 * glass as the browser's (no film of its own over white or black pages).
 */
@Composable
fun Modifier.glass(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    shape: Shape = CapsuleShape,
    glow: GlassGlow? = null,
    scale: () -> Float = { 1f },
    /** Extra non-uniform scale on top of [scale] (jelly). */
    stretchX: () -> Float = { 1f },
    stretchY: () -> Float = { 1f },
    /** Tinted glass (a button in the theme colour): this over what is behind instead of the style's film. */
    surface: Color? = null,
): Modifier {
    val bits = remember { GlassBits() }
    if (LocalBareGlass.current) return this.onGloballyPositioned { bits.rect = it.boundsInRoot(); glow?.rect = bits.rect }
    return this
        .onGloballyPositioned { bits.rect = it.boundsInRoot(); glow?.rect = bits.rect }
        .drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                vibrancy()
                blur(0.5.dp.toPx())
                // iOS bends only a narrow band at the rim; the middle stays flat (no depth effect).
                lens(
                    refractionHeight = 11.dp.toPx(),
                    refractionAmount = 30.dp.toPx(),
                    depthEffect = false,
                    chromaticAberration = true,
                )
            },
            highlight = { RimHighlight },
            shadow = { Shadow(radius = 16.dp, color = Color.Black.copy(alpha = if (style.dark) 0.35f else 0.12f)) },
            layerBlock = {
                val s = scale()
                scaleX = s * stretchX()
                scaleY = s * stretchY()
            },
            onDrawSurface = {
                drawRect(surface ?: style.tint)
                glow?.let { drawGlow(it, style.dark) }
            },
        )
}

/**
 * Magnifier glass (text selection loupe): no blur or tint so the page stays crisp, the same refracting
 * rim as the buttons. [content] draws the magnified page; it gets the plain backdrop drawer.
 */
fun Modifier.glassLoupe(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    alpha: () -> Float,
    scaleX: () -> Float,
    scaleY: () -> Float,
    content: androidx.compose.ui.graphics.drawscope.DrawScope.(drawBackdrop: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit) -> Unit,
): Modifier = drawBackdrop(
    backdrop = backdrop,
    shape = { CapsuleShape },
    effects = {
        lens(
            // a thin decorative rim: the middle is what the loupe is for
            refractionHeight = 7.dp.toPx(),
            refractionAmount = 18.dp.toPx(),
            depthEffect = false,
            chromaticAberration = true,
        )
    },
    highlight = { RimHighlight },
    shadow = { Shadow(radius = 20.dp, color = Color.Black.copy(alpha = if (style.dark) 0.40f else 0.16f)) },
    layerBlock = {
        this.alpha = alpha()
        this.scaleX = scaleX()
        this.scaleY = scaleY()
        compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
    },
    onDrawBackdrop = content,
)

/**
 * Lifted segmented-control thumb (iOS 26): grows into a lens over the control's own track and labels.
 * It looks through the panel glass, the track and the labels, the way a button looks at the page.
 */
fun Modifier.glassThumb(
    backdrop: com.kyant.backdrop.Backdrop,
    style: GlassStyle,
    alpha: () -> Float,
    scaleX: () -> Float,
    scaleY: () -> Float,
    /** Its shadow and its rim's light (off for a layer of it drawn under or over another). */
    shadow: Boolean = true,
    rim: Boolean = true,
): Modifier = drawBackdrop(
    backdrop = backdrop,
    shape = { CapsuleShape },
    effects = {
        // clear like the loupe (the labels are read through it): no blur, colour boost or tint, only
        // the rim bends. The bend is scaled for a 32 dp thumb, so the label is not pulled out to the rim.
        lens(
            refractionHeight = 8.5.dp.toPx(),
            refractionAmount = 14.dp.toPx(),
            depthEffect = false,
            chromaticAberration = true,
        )
    },
    highlight = if (rim) ({ RimHighlight }) else null,
    shadow = if (shadow) ({ Shadow(radius = 16.dp, color = Color.Black.copy(alpha = if (style.dark) 0.35f else 0.12f)) }) else null,
    layerBlock = {
        this.alpha = alpha()
        this.scaleX = scaleX()
        this.scaleY = scaleY()
        compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
    },
)

/** Large glass for menus / sheets: more blur than the buttons so text on top stays readable. */
fun Modifier.glassPanel(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    shape: Shape,
    layer: (androidx.compose.ui.graphics.GraphicsLayerScope.() -> Unit)? = null,
): Modifier = glassPanel(backdrop, style, { shape }, null, layer)

/** Same, with a shape that may change every frame (used by the morphing menu). */
fun Modifier.glassPanel(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    shape: () -> Shape,
    /** Also record the finished panel glass here, for glass inside the panel to look through. */
    export: LayerBackdrop? = null,
    layer: (androidx.compose.ui.graphics.GraphicsLayerScope.() -> Unit)? = null,
): Modifier = drawBackdrop(
    backdrop = backdrop,
    shape = shape,
    effects = {
        vibrancy()
        blur(5.dp.toPx()) // as the browser's menus
        lens(16.dp.toPx(), 36.dp.toPx(), depthEffect = false, chromaticAberration = true)
    },
    highlight = { PanelHighlight },
    shadow = { Shadow(radius = 28.dp, color = Color.Black.copy(alpha = if (style.dark) 0.45f else 0.18f)) },
    layerBlock = layer,
    exportedBackdrop = export,
    onDrawSurface = { drawRect(style.panelTint) },
)

/**
 * Glass for a big card over the page (文件信息): any page can be behind a card full of text, so
 * it is blurred more than a menu's and the tint is a little denser, still letting the page show
 * through (more so with 通透). The same as the browser's cards over a web page (its glassCard).
 */
fun Modifier.glassCard(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    shape: Shape,
    layer: (androidx.compose.ui.graphics.GraphicsLayerScope.() -> Unit)? = null,
): Modifier = drawBackdrop(
    backdrop = backdrop,
    shape = { shape },
    effects = {
        vibrancy()
        blur(12.dp.toPx())
        lens(16.dp.toPx(), 36.dp.toPx(), depthEffect = false, chromaticAberration = true)
    },
    highlight = { PanelHighlight },
    shadow = { Shadow(radius = 28.dp, color = Color.Black.copy(alpha = if (style.dark) 0.45f else 0.18f)) },
    layerBlock = layer,
    onDrawSurface = { drawRect(cardTint(style)) },
)

/** [glassCard]'s tint: 通透 50% → ~62%, 易读 89% → ~92% (as the browser's). */
fun cardTint(style: GlassStyle): Color {
    val t = style.panelTint
    return t.copy(alpha = t.alpha + (1f - t.alpha) * 0.25f)
}

fun panelShape(radius: Dp = 28.dp): Shape = RoundedRectangle(radius)

/**
 * Icon tiles (settings rows, site and extension icons): iOS's app-icon corner, 22.37 % of the
 * side, continuous (as measured on the iOS Settings list).
 */
fun iconShape(size: Dp): Shape = RoundedRectangle(size * 0.2237f)

/** Round glass button that swells a little while pressed. */
@Composable
fun GlassIconButton(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 50.dp,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 1.12f else 1f,
        spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
        label = "press",
    )
    val glow = remember { GlassGlow() }
    androidx.compose.runtime.LaunchedEffect(pressed) { glow.follow(pressed) }
    Box(
        modifier
            .size(size)
            .glass(backdrop, style, CapsuleShape, glow, scale = { scale })
            .clickable(interaction, indication = null, onClick = { glow.tapped = true; onClick() }),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon, style.content)
    }
}

/**
 * How much of the theme colour a tinted button shows (the rest is what is behind), for every ✓ in
 * the theme colour: as much as the other buttons' film in 易读 (so it is not the clearest one
 * there), at least [TintAlpha] in 通透 (less would wash the colour out).
 */
const val TintAlpha = 0.62f

fun tintAlpha(style: GlassStyle): Float = maxOf(style.tint.alpha, TintAlpha)

/**
 * [GlassIconButton] in tinted glass: the theme colour fills it (still bending what is behind at
 * the rim), the icon white. iOS's 完成 button. [appear]: 0..1 as it comes in (it grows and fades in).
 */
@Composable
fun GlassTintButton(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 50.dp,
    appear: () -> Float = { 1f },
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 1.12f else 1f,
        spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
        label = "press",
    )
    val glow = remember { GlassGlow() }
    androidx.compose.runtime.LaunchedEffect(pressed) { glow.follow(pressed) }
    val tint = accentColor(style.dark).copy(alpha = tintAlpha(style))
    // its own glass always: it has nothing to morph from (see LocalBareGlass)
    androidx.compose.runtime.CompositionLocalProvider(LocalBareGlass provides false) {
        Box(
            modifier
                .size(size)
                // alpha per draw call: an offscreen layer would cut its shadow off at a square
                .graphicsLayer {
                    alpha = appear().coerceIn(0f, 1f)
                    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                }
                .glass(backdrop, style, CapsuleShape, glow, scale = { scale * (0.6f + 0.4f * appear().coerceIn(0f, 1f)) }, surface = tint)
                .clickable(interaction, indication = null, onClick = { glow.tapped = true; onClick() }),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(icon, Color.White)
        }
    }
}

/** Capsule holding several icon buttons, like the iOS bottom toolbar groups. */
@Composable
fun GlassToolbar(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val glow = remember { GlassGlow() }
    androidx.compose.runtime.CompositionLocalProvider(LocalGlassGlow provides glow) {
        Row(
            modifier
                .height(50.dp)
                .glass(backdrop, style, CapsuleShape, glow)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

@Composable
fun ToolbarItem(
    style: GlassStyle,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    active: Boolean = false,
    enabled: Boolean = true,
    tint: Color? = null,
    width: androidx.compose.ui.unit.Dp = 52.dp,
) {
    ToolbarItem(style, onClick, enabled, width) { alpha ->
        Glyph(
            icon,
            (tint ?: if (active) style.accent else style.content).copy(alpha = alpha),
        )
    }
}

/** A toolbar item with its own drawing: [content] gets the press/disabled alpha to apply. */
@Composable
fun ToolbarItem(
    style: GlassStyle,
    onClick: () -> Unit,
    enabled: Boolean = true,
    width: androidx.compose.ui.unit.Dp = 52.dp,
    content: @Composable (alpha: Float) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val alpha by animateFloatAsState(if (!enabled) 0.3f else if (pressed) 0.45f else 1f, label = "itemPress")
    val glow = LocalGlassGlow.current
    var at by remember { androidx.compose.runtime.mutableStateOf(Rect.Zero) }
    // like the address bar's icons: a soft light around the finger that follows it, not cut off at
    // the item's edges (so it can spill a little into the neighbour, as on iOS)
    var finger by remember { androidx.compose.runtime.mutableStateOf(androidx.compose.ui.geometry.Offset.Unspecified) }
    val spot = with(androidx.compose.ui.platform.LocalDensity.current) { 50.dp.toPx() }
    androidx.compose.runtime.LaunchedEffect(pressed) {
        if (glow == null) return@LaunchedEffect
        if (pressed) {
            glow.clip = null
            glow.spot = spot
        }
        val c = if (finger.isSpecified) finger else at.center - glow.rect.topLeft
        glow.follow(pressed, c)
    }
    Box(
        Modifier
            .onGloballyPositioned { at = it.boundsInRoot() }
            .size(width = width, height = 50.dp)
            .pointerInput(glow) {
                if (glow == null) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // in the toolbar glass's own coordinates
                    val origin = at.topLeft - glow.rect.topLeft
                    finger = origin + down.position
                    if (glow.level.value > 0f && pressed) glow.center = finger
                    while (true) {
                        val ev = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        finger = origin + ch.position
                        if (pressed) glow.center = finger
                    }
                }
            }
            .clickable(interaction, indication = null, enabled = enabled, onClick = { glow?.tapped = true; onClick() }),
        contentAlignment = Alignment.Center,
    ) {
        content(alpha)
    }
}

@Composable
fun GlassBox(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    modifier: Modifier = Modifier,
    shape: Shape = CapsuleShape,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    if (onClick == null) {
        Box(modifier.glass(backdrop, style, shape), contentAlignment = Alignment.Center, content = content)
        return
    }
    // Same feel as GlassIconButton: the glass itself swells a little, no flat overlay.
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 1.05f else 1f,
        spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
        label = "boxPress",
    )
    val glow = remember { GlassGlow() }
    // the glass lights up where the finger is and follows it, like the address bar
    var at by remember { androidx.compose.runtime.mutableStateOf(androidx.compose.ui.geometry.Offset.Unspecified) }
    androidx.compose.runtime.LaunchedEffect(pressed) { glow.follow(pressed, at) }
    Box(
        modifier
            .glass(backdrop, style, shape, glow, scale = { scale })
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    at = down.position
                    glow.center = down.position
                    while (true) {
                        val ev = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) break
                        glow.center = c.position
                    }
                }
            }
            .clickable(interaction, indication = null, onClick = { glow.tapped = true; onClick() }),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

/**
 * Clickable with an iOS-style press highlight: a soft fill in [shape] (a capsule by default),
 * inset from the bounds, instead of Compose's flat rectangle.
 */
@Composable
fun Modifier.pressable(
    tint: Color,
    shape: Shape = CapsuleShape,
    insetX: Dp = 0.dp,
    insetY: Dp = 0.dp,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val a by animateFloatAsState(if (pressed) 1f else 0f, tween(if (pressed) 70 else 260), label = "pressFill")
    return this
        .drawBehind {
            if (a > 0f) {
                val ix = insetX.toPx()
                val iy = insetY.toPx()
                val sz = Size(size.width - 2 * ix, size.height - 2 * iy)
                translate(ix, iy) {
                    drawOutline(shape.createOutline(sz, layoutDirection, this), tint.copy(alpha = tint.alpha * a))
                }
            }
        }
        .combinedClickable(interaction, indication = null, onLongClick = onLongClick, onClick = onClick)
}

/**
 * Press highlight for a row of a glass menu: a pill that lights up the moment the finger lands
 * (also on a quick tap), brightest where the finger is and following it, like the address bar.
 * Moving past the touch slop hands the finger to the scrolling menu and puts the light out.
 */
@Composable
fun Modifier.pillPress(dark: Boolean, insetX: Dp = 6.dp, insetY: Dp = 2.dp, onClick: () -> Unit): Modifier {
    val level = remember { androidx.compose.animation.core.Animatable(0f) }
    var at by remember { androidx.compose.runtime.mutableStateOf(androidx.compose.ui.geometry.Offset.Unspecified) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val click by androidx.compose.runtime.rememberUpdatedState(onClick)
    return this
        .drawBehind {
            val a = level.value
            if (a <= 0.003f) return@drawBehind
            val ix = insetX.toPx()
            val iy = insetY.toPx()
            val sz = Size(size.width - 2 * ix, size.height - 2 * iy)
            val corner = androidx.compose.ui.geometry.CornerRadius(sz.height / 2f)
            translate(ix, iy) {
                // faint (a third of what it was): a row lights up a little, not as a bright pill
                drawRoundRect(if (dark) Color(0x1FFFFFFF) else Color(0x14000000), size = sz, cornerRadius = corner, alpha = a)
                val c = if (at.isSpecified) at - androidx.compose.ui.geometry.Offset(ix, iy) else androidx.compose.ui.geometry.Offset(sz.width / 2f, sz.height / 2f)
                val peak = if (dark) 0.2f else 0.3f
                drawRoundRect(
                    Brush.radialGradient(
                        0f to Color.White.copy(alpha = peak * a),
                        0.5f to Color.White.copy(alpha = peak * 0.5f * a),
                        1f to Color.Transparent,
                        center = c,
                        radius = maxOf(sz.width * 0.75f, sz.height * 3f),
                    ),
                    size = sz, cornerRadius = corner,
                )
            }
        }
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                at = down.position
                val rise = scope.launch { level.animateTo(1f, androidx.compose.animation.core.tween(60)) }
                val slop = viewConfiguration.touchSlop
                var tap = false
                while (true) {
                    val ev = awaitPointerEvent()
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (!c.pressed) {
                        tap = !c.isConsumed
                        break
                    }
                    if (c.isConsumed || (c.position - down.position).getDistance() > slop) break
                    at = c.position
                }
                scope.launch {
                    if (tap) {
                        rise.join()
                        level.animateTo(0f, androidx.compose.animation.core.tween(420))
                    } else {
                        rise.cancel()
                        level.animateTo(0f, androidx.compose.animation.core.tween(180))
                    }
                }
                if (tap) click()
            }
        }
}

/**
 * One capsule morphing between two places, edge by edge, the way the loupe moves: the edge in
 * front of the motion goes there briskly, the one behind follows on a softer, springier spring
 * (so it stretches out and settles back). Progress 0 = [from], 1 = the live [to].
 */
class EdgeMorph {
    val l = Animatable(0f)
    val r = Animatable(0f)
    val t = Animatable(0f)
    val b = Animatable(0f)

    fun rect(from: androidx.compose.ui.geometry.Rect, to: androidx.compose.ui.geometry.Rect) = androidx.compose.ui.geometry.Rect(
        from.left + (to.left - from.left) * l.value,
        from.top + (to.top - from.top) * t.value,
        from.right + (to.right - from.right) * r.value,
        from.bottom + (to.bottom - from.bottom) * b.value,
    )

    suspend fun go(target: Float, from: androidx.compose.ui.geometry.Rect, to: androidx.compose.ui.geometry.Rect, density: Float) =
        kotlinx.coroutines.coroutineScope {
            // which way it travels (towards [to] when opening, back to [from] when closing)
            val sign = if (target > 0.5f) 1f else -1f
            val dcx = (to.center.x - from.center.x) * sign
            val dcy = (to.center.y - from.center.y) * sign
            fun spec(d: Float, dc: Float): androidx.compose.animation.core.SpringSpec<Float> {
                val leading = kotlin.math.abs(dc) < 2 * density || kotlin.math.sign(d * sign) == kotlin.math.sign(dc)
                return if (leading) spring(dampingRatio = 0.85f, stiffness = 700f)
                else spring(dampingRatio = 0.68f, stiffness = 220f)
            }
            launch { l.animateTo(target, spec(to.left - from.left, dcx)) }
            launch { r.animateTo(target, spec(to.right - from.right, dcx)) }
            launch { t.animateTo(target, spec(to.top - from.top, dcy)) }
            launch { b.animateTo(target, spec(to.bottom - from.bottom, dcy)) }
        }
}

/**
 * Frosted status bar over the pages (as in Lumili Browser): a light blur of what scrolls under it
 * with a [tint] wash (the reader's background colour), solid down to about half the bar, then an
 * eased fade over the rest plus a short tail, so there is no hard edge. Fades with [visible]
 * (the system bars come and go with the reader's own).
 */
@Composable
fun StatusBarGlass(backdrop: LayerBackdrop, tint: Color, visible: Boolean, modifier: Modifier = Modifier) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val inset = WindowInsets.statusBars.getTop(density)
    // the inset drops to 0 the moment the bar hides: keep the last height while fading out
    var barPx by remember { androidx.compose.runtime.mutableIntStateOf(inset) }
    if (inset > 0) barPx = inset
    val alpha by animateFloatAsState(if (visible) 1f else 0f, androidx.compose.animation.core.tween(if (visible) 180 else 160), label = "statusGlass")
    if (barPx == 0 || alpha == 0f) return
    val fade = 28.dp
    val bar = with(density) { barPx.toDp() }
    Box(
        modifier
            .fillMaxWidth()
            .height(bar + fade)
            .graphicsLayer { this.alpha = alpha }
            .drawBackdrop(
                backdrop = backdrop,
                shape = { androidx.compose.ui.graphics.RectangleShape },
                effects = { blur(3.5.dp.toPx()) },
                highlight = null,
                shadow = null,
                layerBlock = { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen },
                onDrawSurface = { drawRect(tint.copy(alpha = 0.4f)) },
                onDrawFront = {
                    val b = (barPx / size.height).coerceIn(0f, 0.99f)
                    val s = b * 0.55f
                    fun at(f: Float) = s + (1f - s) * f
                    drawRect(
                        Brush.verticalGradient(
                            0f to Color.Black,
                            s to Color.Black,
                            at(0.6f) to Color.Black.copy(alpha = 0.55f),
                            at(0.8f) to Color.Black.copy(alpha = 0.22f),
                            at(0.93f) to Color.Black.copy(alpha = 0.06f),
                            1f to Color.Transparent,
                        ),
                        blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
                    )
                },
            ),
    )
}

/** [argb] mended for [bg] when 提升可视度 is on (see [legibleOn]); as it is when off. */
internal fun mendAccent(argb: Int, bg: Color, way: Int = 0, target: Double = 3.0): Color =
    Color(if (accentMending()) legibleOn(argb, bg.toArgb(), way, target) else argb)

/** WCAG 2's contrast ratio of two colours (1 to 21). */
internal fun contrastOf(a: Int, b: Int): Double {
    fun lin(v: Int): Double { val c = v / 255.0; return if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4) }
    fun lum(x: Int) = 0.2126 * lin(x shr 16 and 255) + 0.7152 * lin(x shr 8 and 255) + 0.0722 * lin(x and 255)
    val la = lum(a); val lb = lum(b)
    return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
}

/**
 * White or black for a glyph on [bg]: white as iOS keeps it (on orange, green, mid blues…), black
 * only on a really light colour (yellow, a pale theme colour), where white would hardly show.
 */
internal fun onColor(bg: Color): Color = if (bg.luminance() > 0.5f) Color.Black else Color.White

/**
 * [argb] made lighter or darker, hue and saturation kept, by just enough to stand [target] : 1
 * against [bg] (3 by default, WCAG's least for controls); whichever way needs the smaller change, or if neither gets
 * there, whichever gets furthest. Colours that already do are left as they are. [way] 1 / −1:
 * only lighter / only darker (on dark / light glass: the way its own white / black text stands out
 * from it, whatever page is behind).
 */
internal fun legibleOn(argb: Int, bg: Int, way: Int = 0, target: Double = 3.0): Int {
    // relative luminance and contrast ratio as WCAG 2 measures them
    fun lin(v: Int): Double { val c = v / 255.0; return if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4) }
    fun lum(x: Int) = 0.2126 * lin(x shr 16 and 255) + 0.7152 * lin(x shr 8 and 255) + 0.0722 * lin(x and 255)
    val bgLum = lum(bg)
    fun ratio(x: Int): Double { val l = lum(x); return (maxOf(l, bgLum) + 0.05) / (minOf(l, bgLum) + 0.05) }
    // stands out enough, and (one way only) on that side of [bg]: a dark colour on dark glass is no
    // good however much it stands out by being darker still
    fun ok(x: Int) = ratio(x) >= target && (way == 0 || (lum(x) >= bgLum) == (way > 0))
    val c = argb or (0xFF shl 24)
    if (ok(c)) return c
    // to hue / saturation / lightness and back
    val r = (c shr 16 and 255) / 255f; val g = (c shr 8 and 255) / 255f; val b = (c and 255) / 255f
    val mx = maxOf(r, g, b); val mn = minOf(r, g, b); val d = mx - mn
    val l0 = (mx + mn) / 2
    val sat = if (d == 0f) 0f else d / (1 - kotlin.math.abs(2 * l0 - 1))
    val hue = when {
        d == 0f -> 0f
        mx == r -> 60 * (((g - b) / d) % 6)
        mx == g -> 60 * ((b - r) / d + 2)
        else -> 60 * ((r - g) / d + 4)
    }.let { if (it < 0) it + 360 else it }
    fun withL(l: Float): Int {
        val ch = (1 - kotlin.math.abs(2 * l - 1)) * sat
        val x = ch * (1 - kotlin.math.abs((hue / 60) % 2 - 1))
        val m = l - ch / 2
        val (r1, g1, b1) = when ((hue / 60).toInt()) {
            0 -> Triple(ch, x, 0f); 1 -> Triple(x, ch, 0f); 2 -> Triple(0f, ch, x)
            3 -> Triple(0f, x, ch); 4 -> Triple(x, 0f, ch); else -> Triple(ch, 0f, x)
        }
        fun q(v: Float) = ((v + m) * 255 + 0.5f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (q(r1) shl 16) or (q(g1) shl 8) or q(b1)
    }
    // the least change towards white, and towards black, that is enough (or that end itself)
    fun toward(end: Float): Float {
        var lo = l0
        var hi = end
        if (!ok(withL(end))) return end
        repeat(20) {
            val mid = (lo + hi) / 2
            if (ok(withL(mid))) hi = mid else lo = mid
        }
        return hi
    }
    val up = toward(1f); val down = toward(0f)
    val upOk = ok(withL(up)); val downOk = ok(withL(down))
    val l = when {
        way > 0 -> up
        way < 0 -> down
        upOk && downOk -> if (up - l0 <= l0 - down) up else down
        upOk -> up
        downOk -> down
        else -> if (ratio(withL(up)) >= ratio(withL(down))) up else down
    }
    return withL(l)
}
