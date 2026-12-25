package app.glasspdf

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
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
    companion object {
        val Light = GlassStyle(
            dark = false,
            tint = Color(0x40F4F4F8),
            panelTint = Color(0xB8F2F2F6),
            content = Color(0xFF111114),
            secondary = Color(0x99111114),
            separator = Color(0x22000000),
        )
        val Dark = GlassStyle(
            dark = true,
            tint = Color(0x4D2A2A2E),
            panelTint = Color(0xB01E1E22),
            content = Color(0xFFF5F5F7),
            secondary = Color(0x99F5F5F7),
            separator = Color(0x26FFFFFF),
        )
    }
}

val CapsuleShape: Shape = Capsule()

/** Small floating glass: refracting lens edge + light blur, like iOS 26 controls. */
fun Modifier.glass(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    shape: Shape = CapsuleShape,
    scale: () -> Float = { 1f },
): Modifier = drawBackdrop(
    backdrop = backdrop,
    shape = { shape },
    effects = {
        vibrancy()
        blur(2.dp.toPx())
        lens(14.dp.toPx(), 28.dp.toPx())
    },
    shadow = { Shadow(radius = 16.dp, color = Color.Black.copy(alpha = if (style.dark) 0.35f else 0.12f)) },
    layerBlock = {
        val s = scale()
        scaleX = s
        scaleY = s
    },
    onDrawSurface = { drawRect(style.tint) },
)

/** Large glass for menus / sheets: heavier blur so text on top stays readable. */
fun Modifier.glassPanel(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    shape: Shape,
    layer: (androidx.compose.ui.graphics.GraphicsLayerScope.() -> Unit)? = null,
): Modifier = drawBackdrop(
    backdrop = backdrop,
    shape = { shape },
    effects = {
        vibrancy()
        blur(20.dp.toPx())
        lens(20.dp.toPx(), 40.dp.toPx())
    },
    shadow = { Shadow(radius = 28.dp, color = Color.Black.copy(alpha = if (style.dark) 0.45f else 0.18f)) },
    layerBlock = layer,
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
    Box(
        modifier
            .size(size)
            .glass(backdrop, style, CapsuleShape) { scale }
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
    Row(
        modifier
            .height(50.dp)
            .glass(backdrop, style, CapsuleShape)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
fun ToolbarItem(
    style: GlassStyle,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    active: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val alpha by animateFloatAsState(if (pressed) 0.45f else 1f, label = "itemPress")
    Box(
        Modifier
            .size(width = 52.dp, height = 50.dp)
            .clickable(interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(
            icon,
            (if (active) Color(0xFF0A84FF) else style.content).copy(alpha = alpha),
        )
    }
}

@Composable
fun GlassBox(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    modifier: Modifier = Modifier,
    shape: Shape = CapsuleShape,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.glass(backdrop, style, shape), contentAlignment = Alignment.Center, content = content)
}
