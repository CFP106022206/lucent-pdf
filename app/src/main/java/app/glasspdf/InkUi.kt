package app.glasspdf

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.launch
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.kyant.backdrop.backdrops.LayerBackdrop
import kotlin.math.min

val InkSwatches = listOf(
    0xFF1C1C1E, 0xFF8E8E93, 0xFFFFFFFF, 0xFFFF3B30, 0xFFFF9500, 0xFFFFD60A,
    0xFF34C759, 0xFF00C7BE, 0xFF0A84FF, 0xFF5E5CE6, 0xFFFF2D92, 0xFFA2845E,
).map { it.toInt() }

private val PaletteH = 76.dp
private val BallSize = 58.dp

/**
 * Bottom markup palette (iOS 26 style): pens standing up out of a glass capsule, a colour ring
 * and "+". [collapsed] morphs it into a small glass ball that shows the current tool.
 */
@Composable
fun InkPalette(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    ink: InkSession,
    collapsed: Boolean,
    onCollapsedChange: (Boolean) -> Unit,
    onColor: () -> Unit,
    onPlus: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c by animateFloatAsState(
        if (collapsed) 1f else 0f,
        spring(dampingRatio = 0.78f, stiffness = 420f),
        label = "palette",
    )
    // Where the collapsed ball has been dragged to (from its bottom-centre home).
    val ball = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val scope = rememberCoroutineScope()
    // Fills the screen (without catching touches) so the ball can be dragged anywhere and still be hit.
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        val full = min(maxWidth.value, 440f).dp
        val w = lerpDp(full, BallSize, c)
        val h = lerpDp(PaletteH, BallSize, c)
        val maxX = with(LocalDensity.current) { ((maxWidth - BallSize) / 2).toPx() }
        val maxUp = with(LocalDensity.current) { (maxHeight - BallSize - 70.dp).coerceAtLeast(0.dp).toPx() }
        LaunchedEffect(maxX, maxUp) { ball.updateBounds(Offset(-maxX, -maxUp), Offset(maxX, 0f)) }
        Box(
            Modifier
                .offset { IntOffset((ball.value.x * c).roundToInt(), (ball.value.y * c).roundToInt()) }
                .width(w)
                .height(h)
                .glass(backdrop, style, CapsuleShape)
                .clip(CapsuleShape)
                .pointerInput(collapsed) {
                    if (collapsed) return@pointerInput
                    var dy = 0f
                    detectVerticalDragGestures(
                        onDragStart = { dy = 0f },
                        onVerticalDrag = { ch, d -> dy += d; ch.consume() },
                        onDragEnd = {
                            if (dy > 24.dp.toPx()) onCollapsedChange(true)
                        },
                    )
                },
        ) {
            // expanded content
            if (c < 0.6f) {
                // grabber: hints that the card can be swiped down into a ball
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 6.dp)
                        .size(width = 36.dp, height = 5.dp)
                        .graphicsLayer { alpha = (1f - c * 2.5f).coerceIn(0f, 1f) }
                        .background(style.secondary.copy(alpha = 0.45f), CapsuleShape),
                )
                Row(
                    Modifier
                        .width(full)
                        .fillMaxHeight()
                        .align(Alignment.Center)
                        .graphicsLayer { alpha = (1f - c * 2.2f).coerceIn(0f, 1f) }
                        .padding(start = 16.dp, end = 12.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    InkTool.entries.forEach { t ->
                        val selected = ink.tool == t
                        val lift by animateFloatAsState(if (selected) 1f else 0f, spring(0.6f, 500f), label = "lift")
                        Box(
                            Modifier
                                .width(40.dp)
                                .fillMaxHeight()
                                .pointerInput(t) {
                                    detectTapGestures {
                                        if (ink.tool == t) { if (t != InkTool.Lasso) onColor() } else { ink.tool = t; ink.clearSelection() }
                                    }
                                },
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            Canvas(
                                Modifier
                                    .size(width = 28.dp, height = 64.dp)
                                    .offset(y = (16 - 10 * lift).dp),
                            ) { drawTool(t, ink.color(t), style) }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                        ColorRing(ink.color(), ink.tool != InkTool.Eraser && ink.tool != InkTool.Lasso, Modifier.pressable(style.press) { if (ink.tool != InkTool.Lasso) onColor() })
                        Spacer(Modifier.width(8.dp))
                        Box(
                            Modifier
                                .size(38.dp)
                                .background(style.press, CapsuleShape)
                                .pressable(style.press, onClick = onPlus),
                            contentAlignment = Alignment.Center,
                        ) { Glyph(Glyphs.Plus, style.content, size = 22.dp) }
                    }
                }
            }
            // collapsed ball: the current tool, tilted like it is lying in the ball
            if (c > 0.4f) {
                Box(
                    Modifier
                        .size(BallSize)
                        .align(Alignment.Center)
                        .graphicsLayer { alpha = ((c - 0.4f) / 0.5f).coerceIn(0f, 1f) }
                        .pointerInput(Unit) { detectTapGestures { onCollapsedChange(false) } }
                        .pointerInput(Unit) {
                            // Drag with momentum: let go while moving and it glides to a stop.
                            val tracker = VelocityTracker()
                            var acc = Offset.Zero
                            detectDragGestures(
                                onDragStart = {
                                    tracker.resetTracking()
                                    acc = Offset.Zero
                                    scope.launch { ball.stop() }
                                },
                                onDrag = { ch, d ->
                                    ch.consume()
                                    acc += d
                                    tracker.addPosition(ch.uptimeMillis, acc)
                                    scope.launch { ball.snapTo(ball.value + d) }
                                },
                                onDragEnd = {
                                    val v = tracker.calculateVelocity()
                                    scope.launch { ball.animateDecay(Offset(v.x, v.y), exponentialDecay(frictionMultiplier = 2.2f)) }
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(
                        Modifier
                            .size(width = 17.dp, height = 40.dp)
                            .graphicsLayer { rotationZ = 35f },
                    ) { drawTool(ink.tool, ink.color(), style) }
                }
            }
        }
    }
}

@Composable
private fun ColorRing(color: Int, enabled: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.size(38.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(30.dp).graphicsLayer { alpha = if (enabled) 1f else 0.35f }) {
            val r = size.minDimension / 2
            drawCircle(
                Brush.sweepGradient(
                    listOf(
                        Color(0xFFFF3B30), Color(0xFFFFD60A), Color(0xFF34C759), Color(0xFF00C7BE),
                        Color(0xFF0A84FF), Color(0xFF5E5CE6), Color(0xFFFF2D92), Color(0xFFFF3B30),
                    ),
                ),
                r,
            )
            drawCircle(Color.White, r * 0.70f)
            drawCircle(Color(color), r * 0.56f)
        }
    }
}

/** Colour swatches + three sizes for the current tool. */
@Composable
fun InkColorPanel(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    ink: InkSession,
    p: () -> Float,
    modifier: Modifier = Modifier,
    onDone: () -> Unit,
) {
    Column(
        modifier
            .width(300.dp)
            .glassPanel(backdrop, style, panelShape(26.dp)) {
                val v = p()
                alpha = v.coerceIn(0f, 1f)
                scaleX = 0.85f + 0.15f * v
                scaleY = 0.85f + 0.15f * v
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
            }
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Txt(ink.tool.label, style.content, size = 15.sp, weight = FontWeight.SemiBold)
        if (ink.tool == InkTool.Eraser) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .background(style.press, CapsuleShape)
                    .padding(3.dp),
            ) {
                listOf(false to "笔画橡皮擦", true to "像素橡皮擦").forEach { (px, label) ->
                    val sel = ink.pixelEraser == px
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(if (sel) (if (style.dark) Color(0x33FFFFFF) else Color.White) else Color.Transparent, CapsuleShape)
                            .pointerInput(px) { detectTapGestures { ink.pixelEraser = px } },
                        contentAlignment = Alignment.Center,
                    ) { Txt(label, if (sel) style.content else style.secondary, size = 14.sp, weight = if (sel) FontWeight.SemiBold else FontWeight.Normal) }
                }
            }
        } else {
            InkSwatches.chunked(6).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    row.forEach { col ->
                        val sel = ink.color() == col
                        Box(
                            Modifier
                                .size(34.dp)
                                .border(if (sel) 2.5.dp else 0.dp, if (sel) style.content else Color.Transparent, CapsuleShape)
                                .padding(if (sel) 4.dp else 0.dp)
                                .background(Color(col), CapsuleShape)
                                .border(0.7.dp, style.separator, CapsuleShape)
                                .pointerInput(col) { detectTapGestures { ink.colors[ink.tool] = col } },
                        )
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            for (i in 0..2) {
                val sel = (ink.sizes[ink.tool] ?: 1) == i
                Box(
                    Modifier
                        .size(48.dp)
                        .background(if (sel) style.press else Color.Transparent, CapsuleShape)
                        .pointerInput(i) { detectTapGestures { ink.sizes[ink.tool] = i } },
                    contentAlignment = Alignment.Center,
                ) {
                    val d = (6 + i * 7).dp
                    Box(
                        Modifier
                            .size(d)
                            .background(if (ink.tool == InkTool.Eraser) style.secondary else Color(ink.color()), CapsuleShape),
                    )
                }
            }
        }
    }
}

private fun lerpDp(a: Dp, b: Dp, t: Float) = (a.value + (b.value - a.value) * t).dp

/**
 * A tool standing up, tip at the top, in the iOS 26 markup look: matte black barrel, the tip and a
 * band in the tool's current colour.
 */
private fun DrawScope.drawTool(tool: InkTool, color: Int, style: GlassStyle) {
    val w = size.width
    val h = size.height
    val ink = Color(color)
    val bodyW = w * 0.74f
    val bx = (w - bodyW) / 2
    val br = bx + bodyW
    val cx = w / 2
    // cylinder shading: dark edges, soft highlight a third of the way across
    val barrel = Brush.horizontalGradient(
        0f to Color(0xFF151517), 0.30f to Color(0xFF3A3A3E), 0.55f to Color(0xFF242427), 1f to Color(0xFF111113),
        startX = bx, endX = br,
    )
    fun body(top: Float) = drawRect(barrel, Offset(bx, top), Size(bodyW, h - top + 2f))
    fun band(y: Float, hh: Float, c: Color = ink) = drawRect(c, Offset(bx, y), Size(bodyW, hh))
    when (tool) {
        InkTool.Pen -> {
            val top = h * 0.42f
            body(top)
            val nw = w * 0.13f
            val cone = Path().apply {
                moveTo(bx, top)
                cubicTo(bx, h * 0.30f, cx - nw * 1.2f, h * 0.20f, cx - nw, h * 0.14f)
                lineTo(cx + nw, h * 0.14f)
                cubicTo(cx + nw * 1.2f, h * 0.20f, br, h * 0.30f, br, top)
                close()
            }
            drawPath(cone, barrel)
            val tip = Path().apply {
                moveTo(cx - nw, h * 0.145f)
                quadraticTo(cx - nw * 0.6f, h * 0.03f, cx, h * 0.02f)
                quadraticTo(cx + nw * 0.6f, h * 0.03f, cx + nw, h * 0.145f)
                close()
            }
            drawPath(tip, ink)
            band(h * 0.70f, h * 0.045f)
        }
        InkTool.Fineliner -> {
            val top = h * 0.50f
            body(top)
            val s1 = bodyW * 0.62f
            drawRoundRect(barrel, Offset(cx - s1 / 2, h * 0.33f), Size(s1, top - h * 0.33f + 2f), CornerRadius(w * 0.06f))
            val s2 = bodyW * 0.36f
            drawRoundRect(barrel, Offset(cx - s2 / 2, h * 0.21f), Size(s2, h * 0.12f + 2f), CornerRadius(w * 0.04f))
            drawRect(Color(0xFF2C2C2E), Offset(cx - w * 0.045f, h * 0.12f), Size(w * 0.09f, h * 0.09f + 1f))
            drawRoundRect(ink, Offset(cx - w * 0.05f, h * 0.035f), Size(w * 0.10f, h * 0.09f), CornerRadius(w * 0.05f))
            band(h * 0.80f, h * 0.04f)
        }
        InkTool.Highlighter -> {
            val top = h * 0.46f
            body(top)
            val nw = bodyW * 0.70f
            val neck = Path().apply {
                moveTo(bx, top + 1f)
                cubicTo(bx, h * 0.38f, cx - nw / 2, h * 0.37f, cx - nw / 2, h * 0.31f)
                lineTo(cx - nw / 2, h * 0.23f)
                lineTo(cx + nw / 2, h * 0.23f)
                lineTo(cx + nw / 2, h * 0.31f)
                cubicTo(cx + nw / 2, h * 0.37f, br, h * 0.38f, br, top + 1f)
                close()
            }
            drawPath(neck, barrel)
            val chisel = Path().apply {
                moveTo(cx - nw / 2, h * 0.235f)
                lineTo(cx - nw / 2, h * 0.13f)
                quadraticTo(cx - nw / 2, h * 0.11f, cx - nw / 2 + w * 0.05f, h * 0.105f)
                lineTo(cx + nw / 2, h * 0.05f)
                lineTo(cx + nw / 2, h * 0.235f)
                close()
            }
            drawPath(chisel, ink)
            band(h * 0.66f, h * 0.075f)
        }
        InkTool.Eraser -> {
            val top = h * 0.36f
            body(top)
            drawRoundRect(Color(0xFFE79A9A), Offset(bx, h * 0.12f), Size(bodyW, top - h * 0.12f + w * 0.2f), CornerRadius(w * 0.2f))
            body(top)
            drawRect(Color(0x33000000), Offset(bx, top), Size(bodyW, h * 0.012f))
        }
        InkTool.Lasso -> {
            val top = h * 0.36f
            body(top)
            val cone = Path().apply {
                moveTo(bx, top + 1f)
                quadraticTo(bx + bodyW * 0.08f, h * 0.20f, cx - w * 0.03f, h * 0.03f)
                quadraticTo(cx, h * 0.015f, cx + w * 0.03f, h * 0.03f)
                quadraticTo(br - bodyW * 0.08f, h * 0.20f, br, top + 1f)
                close()
            }
            drawPath(cone, barrel)
            // diagonal grooves on the cone
            clipPath(cone) {
                val gap = w * 0.17f
                var x = -h
                while (x < w + h) {
                    drawLine(Color(0xFF4A4A4F), Offset(x, top), Offset(x + h * 0.5f, 0f), strokeWidth = w * 0.065f)
                    x += gap
                }
            }
        }
    }
}
