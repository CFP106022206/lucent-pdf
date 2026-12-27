package app.glasspdf

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
) {
    /** Fill shown under a pressed row or button. */
    val press: Color get() = if (dark) Color(0x26FFFFFF) else Color(0x16000000)

    companion object {
        val Light = GlassStyle(
            dark = false,
            tint = Color(0x69FAFAFC), // white base: text behind stays out of the way, still clearly glass
            panelTint = Color(0xA3F4F4F7),
            content = Color(0xFF111114),
            secondary = Color(0x99111114),
            separator = Color(0x22000000),
        )
        val Dark = GlassStyle(
            dark = true,
            tint = Color(0x7314141A), // black base
            panelTint = Color(0x9E1C1C20),
            content = Color(0xFFF5F5F7),
            secondary = Color(0x99F5F5F7),
            separator = Color(0x26FFFFFF),
        )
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

    suspend fun follow(pressed: Boolean, at: androidx.compose.ui.geometry.Offset = androidx.compose.ui.geometry.Offset.Unspecified) {
        if (pressed) {
            center = at
            level.animateTo(1f, tween(110))
        } else {
            level.animateTo(0f, tween(520))
        }
    }
}

/** The glow of the glass toolbar an item sits in. */
val LocalGlassGlow = staticCompositionLocalOf<GlassGlow?> { null }

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawGlow(g: GlassGlow, dark: Boolean) {
    val a = g.level.value
    if (a <= 0.005f) return
    val c = if (g.center.isSpecified) g.center else center
    val r = maxOf(size.height * 1.7f, size.width * 0.45f)
    val peak = if (dark) 0.30f else 0.55f
    drawRect(
        Brush.radialGradient(
            0f to Color.White.copy(alpha = peak * a),
            0.45f to Color.White.copy(alpha = peak * 0.35f * a),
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
    /** 0 = no film, 1 = dark film (over white), 2 = light film (over black). */
    var level by mutableIntStateOf(0)
}

/**
 * Picks the film from the brightness underneath with wide hysteresis, so normal text/blank changes
 * while scrolling never flip it; it only changes when the backdrop really goes white↔black.
 */
private fun nextFilmLevel(level: Int, lum: Float): Int = when (level) {
    1 -> if (lum < 0.12f) 2 else if (lum < 0.55f) 0 else 1
    2 -> if (lum > 0.80f) 1 else if (lum > 0.35f) 0 else 2
    else -> if (lum > 0.72f) 1 else if (lum < 0.18f) 2 else 0
}

/**
 * Small floating glass: wide refracting rim (with a hint of dispersion), almost no blur, and a film
 * that adapts to what is underneath (darker over white, lighter over black).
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
): Modifier {
    val bits = remember { GlassBits() }
    val sampler = LocalContentSampler.current
    val film by animateColorAsState(
        when (bits.level) {
            1 -> Color.Black.copy(alpha = 0.06f)
            2 -> Color.White.copy(alpha = 0.06f)
            else -> Color.Transparent
        },
        tween(400),
        label = "film",
    )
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
                drawRect(style.tint)
                sampler?.luminance(bits.rect)?.let { lum ->
                    val next = nextFilmLevel(bits.level, lum)
                    if (next != bits.level) bits.level = next
                }
                if (film.alpha > 0f) drawRect(film)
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
    highlight = { RimHighlight },
    shadow = { Shadow(radius = 16.dp, color = Color.Black.copy(alpha = if (style.dark) 0.35f else 0.12f)) },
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
        blur(12.dp.toPx())
        lens(16.dp.toPx(), 36.dp.toPx(), depthEffect = false, chromaticAberration = true)
    },
    highlight = { PanelHighlight },
    shadow = { Shadow(radius = 28.dp, color = Color.Black.copy(alpha = if (style.dark) 0.45f else 0.18f)) },
    layerBlock = layer,
    exportedBackdrop = export,
    onDrawSurface = { drawRect(style.panelTint) },
)

fun panelShape(radius: Dp = 28.dp): Shape = RoundedRectangle(radius)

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
            .clickable(interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon, style.content)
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
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val alpha by animateFloatAsState(if (!enabled) 0.3f else if (pressed) 0.45f else 1f, label = "itemPress")
    val glow = LocalGlassGlow.current
    var at by remember { androidx.compose.runtime.mutableStateOf(Rect.Zero) }
    androidx.compose.runtime.LaunchedEffect(pressed) {
        glow?.follow(pressed, at.center - glow.rect.topLeft)
    }
    Box(
        Modifier
            .onGloballyPositioned { at = it.boundsInRoot() }
            .size(width = 52.dp, height = 50.dp)
            .clickable(interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(
            icon,
            (tint ?: if (active) Color(0xFF0A84FF) else style.content).copy(alpha = alpha),
        )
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
    androidx.compose.runtime.LaunchedEffect(pressed) { glow.follow(pressed) }
    Box(
        modifier
            .glass(backdrop, style, shape, glow, scale = { scale })
            .clickable(interaction, indication = null, onClick = onClick),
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
 * Frosted status bar over the pages (as in Glass Browser): a light blur of what scrolls under it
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
