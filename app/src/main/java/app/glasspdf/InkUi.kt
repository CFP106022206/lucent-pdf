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
    var ball by remember { mutableStateOf(Offset.Zero) }
    // Fills the screen (without catching touches) so the ball can be dragged anywhere and still be hit.
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        val full = min(maxWidth.value, 440f).dp
        val w = lerpDp(full, BallSize, c)
        val h = lerpDp(PaletteH, BallSize, c)
        val maxX = with(LocalDensity.current) { ((maxWidth - BallSize) / 2).toPx() }
        val maxUp = with(LocalDensity.current) { (maxHeight - BallSize - 70.dp).coerceAtLeast(0.dp).toPx() }
        Box(
            Modifier
                .offset { IntOffset((ball.x * c).roundToInt(), (ball.y * c).roundToInt()) }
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
                                        if (ink.tool == t) onColor() else ink.tool = t
                                    }
                                },
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            Canvas(
                                Modifier
                                    .size(width = 26.dp, height = 60.dp)
                                    .offset(y = (14 - 10 * lift).dp),
                            ) { drawTool(t, ink.color(t), style) }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                        ColorRing(ink.color(), ink.tool != InkTool.Eraser, Modifier.pressable(style.press, onClick = onColor))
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
                        .pointerInput(maxX, maxUp) {
                            detectDragGestures { ch, d ->
                                ch.consume()
                                ball = Offset(
                                    (ball.x + d.x).coerceIn(-maxX, maxX),
                                    (ball.y + d.y).coerceIn(-maxUp, 0f),
                                )
                            }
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

/** A pen standing up, its tip at the top: white body, tool-specific tip, colour band. */
private fun DrawScope.drawTool(tool: InkTool, color: Int, style: GlassStyle) {
    val w = size.width
    val h = size.height
    val ink = Color(color)
    val body = Color(0xFFF7F7F9)
    val edge = Color(0x33000000)
    val bodyTop = h * 0.34f
    val bodyW = w * 0.80f
    val bx = (w - bodyW) / 2
    fun bodyRect(top: Float, color: Color = body) {
        drawRoundRect(color, Offset(bx, top), Size(bodyW, h - top + 8f), CornerRadius(w * 0.18f))
        drawRoundRect(edge, Offset(bx, top), Size(bodyW, h - top + 8f), CornerRadius(w * 0.18f), style = Stroke(1f))
    }
    when (tool) {
        InkTool.Pen -> {
            bodyRect(bodyTop)
            val cone = Path().apply {
                moveTo(bx + 1f, bodyTop + 1f); lineTo(w / 2 - w * 0.10f, h * 0.10f)
                lineTo(w / 2 + w * 0.10f, h * 0.10f); lineTo(bx + bodyW - 1f, bodyTop + 1f); close()
            }
            drawPath(cone, body); drawPath(cone, edge, style = Stroke(1f))
            val tip = Path().apply {
                moveTo(w / 2 - w * 0.13f, h * 0.17f); lineTo(w / 2, h * 0.02f); lineTo(w / 2 + w * 0.13f, h * 0.17f); close()
            }
            drawPath(tip, ink)
            drawRect(ink, Offset(bx, h * 0.52f), Size(bodyW, h * 0.07f))
        }
        InkTool.Fineliner -> {
            bodyRect(bodyTop)
            val cone = Path().apply {
                moveTo(bx + 1f, bodyTop + 1f); lineTo(w / 2 - w * 0.12f, h * 0.16f)
                lineTo(w / 2 + w * 0.12f, h * 0.16f); lineTo(bx + bodyW - 1f, bodyTop + 1f); close()
            }
            drawPath(cone, body); drawPath(cone, edge, style = Stroke(1f))
            drawRect(Color(0xFF8E8E93), Offset(w / 2 - w * 0.035f, h * 0.03f), Size(w * 0.07f, h * 0.14f))
            drawRect(ink, Offset(bx, h * 0.52f), Size(bodyW, h * 0.07f))
        }
        InkTool.Highlighter -> {
            bodyRect(bodyTop)
            val chisel = Path().apply {
                moveTo(bx + 2f, bodyTop + 1f); lineTo(bx + 3f, h * 0.10f); lineTo(bx + bodyW - 3f, h * 0.02f)
                lineTo(bx + bodyW - 2f, bodyTop + 1f); close()
            }
            drawPath(chisel, ink)
            drawRect(ink.copy(alpha = 0.85f), Offset(bx, h * 0.52f), Size(bodyW, h * 0.07f))
        }
        InkTool.Eraser -> {
            bodyRect(h * 0.30f)
            drawRoundRect(ink, Offset(bx, h * 0.06f), Size(bodyW, h * 0.30f), CornerRadius(w * 0.22f))
            drawRoundRect(edge, Offset(bx, h * 0.06f), Size(bodyW, h * 0.30f), CornerRadius(w * 0.22f), style = Stroke(1f))
        }
    }
}
