package app.lumilipdf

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
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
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
import com.kyant.backdrop.backdrops.layerBackdrop
import kotlin.math.min

/** Everyday colours, four rows: greys, strong, deep, soft (soft ones suit the highlighter). */
val InkSwatches = listOf(
    // columns: red, orange, yellow, green, blue, purple; rows: greys (black to white), vivid
    // (theme colour, what must catch the eye), deep (writing: ≥ 4.4 : 1 on white), pale
    // (highlighter), muted (Morandi: ~30 % saturation, ~60 % lightness)
    0xFF1C1C1E, 0xFF3A3A3C, 0xFF636366, 0xFF8E8E93, 0xFFC7C7CC, 0xFFFFFFFF,
    0xFFFF3B30, 0xFFFF9500, 0xFFFFCC00, 0xFF34C759, 0xFF0A84FF, 0xFFAF52DE,
    0xFFB3261E, 0xFFC45500, 0xFF9A7200, 0xFF1F7A3A, 0xFF0B4F9C, 0xFF6E2C91,
    0xFFFF8FA3, 0xFFFFC48C, 0xFFFFF08A, 0xFFA8E6A1, 0xFF9ED8FF, 0xFFD3B8FF,
    0xFFB67F7C, 0xFFB6997C, 0xFFB6A872, 0xFF7CB68B, 0xFF7C99B6, 0xFFA37CB6,
).map { it.toInt() }

/** All three colour tabs are this tall, so switching tabs doesn't make the panel jump. */
private val ColorTabH = 236.dp

private val PaletteH = 76.dp
/** The collapsed ball is as tall as the open palette. */
private val BallSize = PaletteH

/**
 * The open palette as wide as what is in it (the pens, a gap, the colour ring and "+"), on a
 * narrow screen as wide as the screen; never wider, so a tablet or a phone on its side has no
 * empty stretch in the middle.
 */
private val PaletteW = 16.dp + 40.dp * 5 + 28.dp + 38.dp + 8.dp + 38.dp + 12.dp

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
    onWidth: () -> Unit,
    onColor: () -> Unit,
    onPlus: () -> Unit,
    modifier: Modifier = Modifier,
    /** How far in from each side of [modifier]'s room the open palette's edges are (its menus line up with them). */
    onSideInset: (androidx.compose.ui.unit.Dp) -> Unit = {},
) {
    // 0 open palette, 1 ball. A bouncy spring like the tab switch's glass thumb: it overshoots a
    // little either way (the capsule swells past its size, the ball squeezes), then settles.
    val morph = remember { Animatable(if (collapsed) 1f else 0f) }
    LaunchedEffect(collapsed) { morph.animateTo(if (collapsed) 1f else 0f, if (collapsed) MorphBounceIn else MorphBounce) }
    val c = morph.value
    // the glass during the morph: a stretch along the way it travels (between the ball's spot and
    // the bottom centre), from how fast it goes; a soft damped spring, as the tab switch's jelly
    var mj by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    // Where the collapsed ball sits, from the palette's bottom-centre spot. One animatable per axis:
    // a glide that hits the bottom edge keeps sliding sideways (and vice versa) instead of stopping.
    val ballX = remember { Animatable(0f) }
    var ballPlaced by remember { mutableStateOf(false) }
    val ballY = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    // Fills the screen (without catching touches) so the ball can be dragged anywhere and still be hit.
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        val full = min(maxWidth.value, PaletteW.value).dp
        val side = (maxWidth - full) / 2
        LaunchedEffect(side) { onSideInset(side) }
        val w = lerpDp(full, BallSize, c)
        val h = lerpDp(PaletteH, BallSize, c)
        val maxX = with(LocalDensity.current) { ((maxWidth - BallSize) / 2).toPx() }
        val maxUp = with(LocalDensity.current) { (maxHeight - BallSize - 70.dp).coerceAtLeast(0.dp).toPx() }
        LaunchedEffect(maxX, maxUp) {
            if (!ballPlaced) { ballX.snapTo(-maxX); ballPlaced = true } // first time: bottom-left corner
            ballX.updateBounds(-maxX, maxX)
            ballY.updateBounds(-maxUp, 0f)
        }
        val morphDens = LocalDensity.current.density
        LaunchedEffect(Unit) {
            var dv = 0f
            var lastT = 0L
            val d = morphDens
            while (true) {
                if (kotlin.math.abs(mj) < 0.002f && kotlin.math.abs(dv) < 0.01f && !morph.isRunning) {
                    mj = 0f; dv = 0f; lastT = 0L
                    androidx.compose.runtime.snapshotFlow { morph.isRunning }.first { it }
                }
                androidx.compose.runtime.withFrameNanos { t ->
                    val dt = if (lastT == 0L) 1f / 60f else ((t - lastT) / 1e9f).coerceIn(0.001f, 0.05f)
                    lastT = t
                    // the way between the two spots, and the growing / shrinking itself, in dp/s
                    val travel = kotlin.math.hypot(ballX.value, ballY.value) / d
                    val grow = (full - BallSize).value
                    val v = kotlin.math.abs(morph.velocity) * (travel + grow * 0.35f)
                    val target = if (morph.isRunning) (v * 0.00016f).coerceAtMost(0.16f) else 0f
                    dv += (-MorphJellyK * (mj - target) - (if (morph.targetValue == 1f) MorphJellyCIn else MorphJellyC) * dv) * dt
                    mj = (mj + dv * dt).coerceIn(-0.2f, 0.2f)
                }
            }
        }
        /** The morph stretch, along the way it travels (sideways when the ball sits low). */
        fun morphX(): Float {
            val l = kotlin.math.hypot(ballX.value, ballY.value)
            val ux = if (l < 1f) 1f else kotlin.math.abs(ballX.value) / l
            return 1f + mj * ux - 0.45f * mj * (1f - ux)
        }
        fun morphY(): Float {
            val l = kotlin.math.hypot(ballX.value, ballY.value)
            val ux = if (l < 1f) 1f else kotlin.math.abs(ballX.value) / l
            return 1f + mj * (1f - ux) - 0.45f * mj * ux
        }
        // ball jelly, like the text loupe: drags behind along the way it moves, squashes on the edges
        val jelly = remember { DragJelly(BallSize.value, BallSize.value, damping = 0.95f, stiffness = 140f) }
        val dens = LocalDensity.current.density
        LaunchedEffect(maxX, maxUp) {
            jelly.run(
                dens,
                head = { Offset(ballX.value, ballY.value) },
                walls = {
                    (kotlin.math.abs(ballX.value) >= maxX - 0.5f) to (ballY.value <= -maxUp + 0.5f || ballY.value >= -0.5f)
                },
            )
        }
        Box(
            Modifier
                .offset {
                    val sh = jelly.shift(dens)
                    IntOffset(((ballX.value + sh.x) * c).roundToInt(), ((ballY.value + sh.y) * c).roundToInt())
                }
                .width(w.coerceAtLeast(BallSize * 0.85f))
                .height(h.coerceAtLeast(BallSize * 0.85f))
                .glass(
                    backdrop, style, CapsuleShape,
                    stretchX = { (1f + (jelly.scaleX() - 1f) * c.coerceIn(0f, 1f)) * morphX() },
                    stretchY = { (1f + (jelly.scaleY() - 1f) * c.coerceIn(0f, 1f)) * morphY() },
                )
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
                Row(
                    Modifier
                        // fixed width while the capsule shrinks: clipped, never squeezed to 0
                        .requiredWidth(full)
                        .fillMaxHeight()
                        .align(Alignment.Center)
                        .graphicsLayer {
                            alpha = (1f - c * 2.2f).coerceIn(0f, 1f)
                            // the glass stretches, the tools keep their shape
                            scaleX = 1f / morphX()
                            scaleY = 1f / morphY()
                        }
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
                                        if (ink.tool == t) { if (t != InkTool.Lasso) onWidth() } else { ink.tool = t; ink.clearSelection() }
                                    }
                                },
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            Canvas(
                                Modifier
                                    .size(width = 28.dp, height = 80.dp)
                                    .offset(y = (16 - 10 * lift).dp),
                            ) { drawTool(t, ink.color(t), style) }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                        ColorRing(ink.color(), ink.tool != InkTool.Eraser && ink.tool != InkTool.Lasso, Modifier.pressable(style.press) { if (ink.tool != InkTool.Lasso && ink.tool != InkTool.Eraser) onColor() })
                        Spacer(Modifier.width(8.dp))
                        Box(
                            Modifier
                                .size(38.dp)
                                .background(style.well, CapsuleShape)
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
                                    scope.launch { ballX.stop() }
                                    scope.launch { ballY.stop() }
                                },
                                onDrag = { ch, d ->
                                    ch.consume()
                                    acc += d
                                    tracker.addPosition(ch.uptimeMillis, acc)
                                    scope.launch { ballX.snapTo(ballX.value + d.x) }
                                    scope.launch { ballY.snapTo(ballY.value + d.y) }
                                },
                                onDragEnd = {
                                    val v = tracker.calculateVelocity()
                                    val decay = exponentialDecay<Float>(frictionMultiplier = 2.2f)
                                    scope.launch { ballX.animateDecay(v.x, decay) }
                                    scope.launch { ballY.animateDecay(v.y, decay) }
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(
                        Modifier
                            .size(width = 22.dp, height = 52.dp)
                            // the glass wobbles, the pen inside keeps its shape
                            .graphicsLayer {
                                scaleX = 1f / ((1f + (jelly.scaleX() - 1f) * c.coerceIn(0f, 1f)) * morphX())
                                scaleY = 1f / ((1f + (jelly.scaleY() - 1f) * c.coerceIn(0f, 1f)) * morphY())
                            }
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

/** Line width for the current tool (and the eraser's mode); opens from the tool itself, on the left. */
@Composable
fun InkWidthPanel(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    ink: InkSession,
    p: () -> Float,
    modifier: Modifier = Modifier,
) {
    val under = com.kyant.backdrop.backdrops.rememberLayerBackdrop()
    Column(
        modifier
            .width(280.dp)
            .morphPanel(backdrop, style, p, androidx.compose.ui.graphics.TransformOrigin(0.15f, 1f), export = under)
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val t = ink.tool
        Txt(stringResource(t.label), style.content, size = 15.sp, weight = FontWeight.SemiBold)
        if (t == InkTool.Eraser) {
            Segmented(style, listOf(stringResource(R.string.eraser_object), stringResource(R.string.eraser_pixel)), if (ink.pixelEraser) 1 else 0, under) { ink.pixelEraser = it == 1 }
        }
        val cur = ink.width(t)
        val dot = if (t == InkTool.Eraser) style.secondary else Color(ink.color())
        // quick sizes (the slider's two ends and the three usual widths) above the stepless slider,
        // which keeps its own width: the one in use is the one with the grey behind it
        val presets = ink.quickWidths(t)
        val pick = ink.widthPick[t] ?: -1
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            for (i in presets.indices) {
                Box(
                    Modifier
                        .size(44.dp)
                        .background(if (pick == i) style.well else Color.Transparent, CapsuleShape)
                        .pointerInput(t, i) { detectTapGestures { ink.pickQuick(t, i) } },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size((3 + i * 5.5f).dp).background(dot, CapsuleShape))
                }
            }
        }
        WidthSlider(style, t, ink.sliderW[t] ?: cur, cur, pick == -1, dot, under, onPreview = { ink.useSlider(t) }) { ink.useSlider(t, it) }
    }
}

/**
 * Colour picker: everyday swatches, spectrum or sliders ([mode] is the page, kept by the session).
 * Used for the current tool and for recolouring a selection.
 */
@Composable
fun InkColorPanel(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    title: String,
    color: Int,
    mode: Int,
    onMode: (Int) -> Unit,
    p: () -> Float,
    modifier: Modifier = Modifier,
    origin: androidx.compose.ui.graphics.TransformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.85f, 1f),
    onPick: (Int) -> Unit,
) {
    val under = com.kyant.backdrop.backdrops.rememberLayerBackdrop()
    Column(
        modifier
            .width(300.dp)
            .morphPanel(backdrop, style, p, origin, export = under)
            // a tap on the panel itself keeps it open; saving a colour into a slot, it lets that go
            .pointerInput(Unit) { detectTapGestures { Swatches.placing = null } }
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Txt(title, style.content, Modifier.weight(1f), size = 15.sp, weight = FontWeight.SemiBold)
            // on 预设, once a slot has a colour of the user's: the built-in ones back (beside the
            // title: the slots have no room to spare)
            if (mode == 0 && Swatches.changed) Txt(
                stringResource(R.string.color_reset_presets), style.accent,
                Modifier.pointerInput(Unit) { detectTapGestures { Swatches.placing = null; Swatches.reset() } },
                size = 13.sp,
            )
        }
        ColorPicker(style, color, mode, onMode, under, onPick = onPick)
    }
}

/**
 * The colour chooser on its own (shared: the markup palette, the browser's 主题颜色): 预设 /
 * 光谱 / 滑块 tabs over one fixed-height area. [under] is what the tab switch's lens looks at.
 */
@Composable
fun ColorPicker(
    style: GlassStyle,
    color: Int,
    mode: Int,
    onMode: (Int) -> Unit,
    under: com.kyant.backdrop.Backdrop? = null,
    modifier: Modifier = Modifier,
    /** What it sits on when there is no [under] (the tab switch's lens shows it round the track). */
    surface: Color = Color.Unspecified,
    onPick: (Int) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    remember { Swatches.load(context) }
    // ＋ on the spectrum or sliders page: the colour waits to go into a 预设 slot (each ringed in
    // the theme colour); a slot takes it, a tap beside them (or another page) lets it go
    var placing by Swatches::placing
    LaunchedEffect(mode) { if (mode != 0) placing = null }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { Swatches.placing = null } }
    val save = { placing = color; onMode(0) }
    Column(
        // a tap on the picker beside what it holds (round the tabs, between the slots): not saving
        modifier.pointerInput(Unit) { detectTapGestures { Swatches.placing = null } },
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Segmented(style, listOf(stringResource(R.string.color_presets), stringResource(R.string.color_spectrum), stringResource(R.string.color_sliders)), mode, under, surface, onMode)
        Box(Modifier.fillMaxWidth().height(ColorTabH)) {
            when (mode) {
                1 -> Column(Modifier.fillMaxSize()) {
                    // The saturation the spectrum shows at: the user's, or for a colour from
                    // elsewhere (a preset, the sliders, the hex code) the one that has it
                    // and where the marker is: the user's (a grey at 0 % has no hue to find it by),
                    // or for a colour from elsewhere where the spectrum has it
                    var own by remember { mutableIntStateOf(color) }
                    var satChoice by remember { mutableFloatStateOf(spectrumSatFor(color)) }
                    var ownX by remember { mutableFloatStateOf(spectrumX(color, spectrumSatFor(color))) }
                    var ownY by remember { mutableFloatStateOf(spectrumY(color)) }
                    val mine = color == own
                    val sat = if (mine) satChoice else spectrumSatFor(color)
                    val fy = if (mine) ownY else spectrumY(color)
                    val foundX = remember(color, sat) { spectrumX(color, sat) }
                    val fx = if (mine) ownX else foundX
                    ColorSpectrum(color, sat, fx, fy, Modifier.fillMaxWidth().weight(1f)) { c, x, y ->
                        own = c; satChoice = sat; ownX = x; ownY = y; onPick(c)
                    }
                    Spacer(Modifier.height(10.dp))
                    SaturationSlider(style, sat, spectrumAt(fx, fy, 0f), spectrumAt(fx, fy, 1f), under) { v ->
                        val c = spectrumAt(fx, fy, v)
                        own = c; satChoice = v; ownX = fx; ownY = fy; onPick(c)
                    }
                    Spacer(Modifier.height(10.dp))
                    HexField(style, color, onPick, onSave = save)
                }
                2 -> RgbSliders(style, color, onPick, Modifier.fillMaxSize(), under, onSave = save)
                else -> Column(
                    Modifier
                        .fillMaxSize()
                        // a tap beside the slots: not saving after all
                        .pointerInput(Unit) { detectTapGestures { placing = null } },
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    val editing = placing
                    Swatches.colors.chunked(6).forEachIndexed { r, row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            row.forEachIndexed { k, col ->
                                val i = r * 6 + k
                                val sel = editing == null && color == col
                                val ring = editing != null || sel
                                Box(
                                    Modifier
                                        .size(36.dp)
                                        .border(if (ring) 2.5.dp else 0.dp, if (editing != null) style.accent else if (sel) style.content else Color.Transparent, CapsuleShape)
                                        .padding(if (ring) 4.dp else 0.dp)
                                        .background(Color(col), CapsuleShape)
                                        .border(0.7.dp, style.separator, CapsuleShape)
                                        .pointerInput(i, editing) {
                                            detectTapGestures {
                                                if (editing != null) {
                                                    Swatches.set(i, editing)
                                                    placing = null
                                                    onPick(editing)
                                                } else onPick(col)
                                            }
                                        },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Stepless width: logarithmic, so the thin end (where a tenth of a point shows) gets as much
 * travel as the thick end. The dot on the left previews the width.
 */
@Composable
private fun WidthSlider(
    style: GlassStyle,
    tool: InkTool,
    /** The slider's own width. */
    value: Float,
    /** The width in use (the number at the end): the slider's, or a quick size's. */
    shown: Float,
    /** The slider's width is the one in use: the preview dot has the grey behind it. */
    picked: Boolean,
    dot: Color,
    under: com.kyant.backdrop.Backdrop? = null,
    /** The preview dot tapped: back to the slider's width. */
    onPreview: () -> Unit,
    onChange: (Float) -> Unit,
) {
    val lo = tool.minW
    val hi = tool.maxW
    fun frac(w: Float) = (kotlin.math.ln(w / lo) / kotlin.math.ln(hi / lo)).coerceIn(0f, 1f)
    fun width(f: Float) = lo * Math.pow((hi / lo).toDouble(), f.toDouble()).toFloat()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // as big as a quick size's circle, so it sits right under the first one
        Box(
            Modifier
                .size(44.dp)
                .background(if (picked) style.well else Color.Transparent, CapsuleShape)
                .pointerInput(tool) { detectTapGestures { onPreview() } },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size((4f + 22f * frac(value)).dp).background(dot, CapsuleShape))
        }
        GlassSlider(
            frac(value),
            { f ->
                val w = width(f)
                onChange((w * 100).roundToInt() / 100f)
            },
            style.dark,
            Modifier.weight(1f).height(36.dp),
            under = under,
        ) { x, r ->
            val y = size.height / 2
            drawLine(style.separator, Offset(r, y), Offset(size.width - r, y), TrackLine.toPx(), StrokeCap.Round)
            drawLine(style.accent, Offset(r, y), Offset(x, y), TrackLine.toPx(), StrokeCap.Round)
        }
        Spacer(Modifier.width(8.dp))
        Txt(
            if (shown < 10f) "%.1f".format(shown) else "%.0f".format(shown),
            style.secondary, Modifier.width(32.dp), size = 13.sp, center = true,
        )
    }
}

/** Palette ⇄ ball: a bouncy spring (as the tab switch's thumb), and its jelly. */
private val MorphBounce = spring<Float>(dampingRatio = 0.8f, stiffness = 340f)
private const val MorphJellyK = 85f
private const val MorphJellyC = 11f
/** Shrinking back into the ball keeps the livelier bounce. */
private val MorphBounceIn = spring<Float>(dampingRatio = 0.68f, stiffness = 320f)
private const val MorphJellyCIn = 6.6f

private fun lerpDp(a: Dp, b: Dp, t: Float) = (a.value + (b.value - a.value) * t).dp

/**
 * A tool standing up, tip at the top, in the iOS 26 markup look: a matte barrel (black in dark mode,
 * pale grey-white in light mode), the tip and a band in the tool's current colour.
 */
private fun DrawScope.drawTool(tool: InkTool, color: Int, style: GlassStyle) {
    val w = size.width
    // tips keep their 28:64 proportions; a taller canvas just gets a longer barrel
    val h = min(size.height, w * 64f / 28f)
    if (w < 1f || h < 1f) return
    val ink = Color(color)
    val bodyW = w * 0.74f
    val bx = (w - bodyW) / 2
    val br = bx + bodyW
    val cx = w / 2
    // cylinder shading: dark edges, soft highlight a third of the way across
    val dark = style.dark
    val barrel = if (dark) Brush.horizontalGradient(
        0f to Color(0xFF2B2B2F), 0.30f to Color(0xFF55555B), 0.55f to Color(0xFF3B3B40), 1f to Color(0xFF26262A),
        startX = bx, endX = br,
    ) else Brush.horizontalGradient(
        0f to Color(0xFFCFCFD5), 0.30f to Color(0xFFFFFFFF), 0.55f to Color(0xFFEDEDF1), 1f to Color(0xFFC9C9CF),
        startX = bx, endX = br,
    )
    fun body(top: Float) = drawRect(barrel, Offset(bx, top), Size(bodyW, size.height - top + 2f))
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
            drawRect(if (dark) Color(0xFF45454A) else Color(0xFFB4B4BB), Offset(cx - w * 0.045f, h * 0.12f), Size(w * 0.09f, h * 0.09f + 1f))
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
                val gap = (w * 0.17f).coerceAtLeast(1f) // never 0: that would loop forever
                var x = -h
                while (x < w + h) {
                    drawLine(if (dark) Color(0xFF66666C) else Color(0xFFC2C2C8), Offset(x, top), Offset(x + h * 0.5f, 0f), strokeWidth = w * 0.065f)
                    x += gap
                }
            }
        }
    }
}

/**
 * Panel that grows out of the button that opened it, like the "…" menu: from a 48 dp capsule to
 * the card (corners morph too), glass first, content fading in last. [p] may overshoot past 1.
 */
@Composable
fun Modifier.morphPanel(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    p: () -> Float,
    origin: androidx.compose.ui.graphics.TransformOrigin,
    radius: Dp = 26.dp,
    export: LayerBackdrop? = null,
    /**
     * Where it grows from when that is not on it (a button outside it): from its middle to the
     * button's middle, in px. It starts there, button-sized, and moves into place as it opens.
     */
    from: (() -> androidx.compose.ui.geometry.Offset)? = null,
): Modifier {
    var sz by remember { mutableStateOf(androidx.compose.ui.unit.IntSize(1, 1)) }
    val density = LocalDensity.current
    return this
        .onSizeChanged { sz = it }
        .glassPanel(
            backdrop, style,
            shape = {
                val v = p().coerceIn(0f, 1f)
                val full = with(density) { (kotlin.math.min(sz.width, sz.height) / 2f).toDp() }
                com.kyant.shapes.RoundedRectangle(lerpDp(full, radius, v))
            },
            export = export,
        ) {
            val v = p()
            val btn = 48.dp.toPx()
            transformOrigin = origin
            scaleX = btn / size.width.coerceAtLeast(1f) + (1f - btn / size.width.coerceAtLeast(1f)) * v
            scaleY = btn / size.height.coerceAtLeast(1f) + (1f - btn / size.height.coerceAtLeast(1f)) * v
            alpha = (v * 4f).coerceIn(0f, 1f)
            if (from != null) {
                val d = from()
                translationX = d.x * (1f - v)
                translationY = d.y * (1f - v)
            }
        }
        .graphicsLayer { alpha = ((p() - 0.45f) / 0.4f).coerceIn(0f, 1f) }
}

/**
 * iOS 26 segmented control: a white pill that lifts into a glass lens while pressed or dragged.
 * The lens is three layers: what the control sits on ([under], the panel glass; or the plain
 * [surface] colour), the grey track shown shrunk with its edges pulled round the rim (as the
 * glass switch's), and the labels over it with the thumb's own clear bend, so they stay sharp.
 */
@Composable
fun Segmented(
    style: GlassStyle,
    labels: List<String>,
    selected: Int,
    under: com.kyant.backdrop.Backdrop? = null,
    surface: Color = Color.Unspecified,
    onSelect: (Int) -> Unit,
) {
    val n = labels.size
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    // the track (and the resting pill) and the labels, apart, for the lifted thumb to look through
    val trackBd = com.kyant.backdrop.backdrops.rememberLayerBackdrop()
    val seg = com.kyant.backdrop.backdrops.rememberLayerBackdrop()
    val ground = surface.takeOrElse { if (style.dark) Color(0xFF1C1C1E) else Color.White }
    var widthPx by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val pad = with(density) { 3.dp.toPx() }
    fun cell() = ((widthPx - 2 * pad) / n).coerceAtLeast(1f)
    /** Thumb position in cells (0 = first segment), bouncy when it moves. */
    val pos = remember { Animatable(selected.toFloat()) }
    /** 0 = resting white pill, 1 = lifted glass lens (pressed or travelling). */
    val lift = remember { Animatable(0f) }
    var held by remember { mutableStateOf(false) }
    // the gesture below lives across recompositions: read the latest values, not the first ones
    val current by androidx.compose.runtime.rememberUpdatedState(selected)
    val select by androidx.compose.runtime.rememberUpdatedState(onSelect)
    LaunchedEffect(selected) {
        if (!held && pos.targetValue != selected.toFloat()) pos.animateTo(selected.toFloat(), SegBounce)
    }
    val thumbW = with(density) { cell().toDp() }
    val thumbH = 32.dp
    // Jelly, as a soft damped spring: moving fast stretches the thumb along the way; reaching an end
    // knocks it into a squash (shorter, a bit taller) that springs back by itself, even while the
    // finger keeps pushing. jelly > 0 stretches, < 0 squashes.
    val last = (n - 1).toFloat()
    fun over() = pos.value.let { if (it < 0f) it else if (it > last) it - last else 0f }
    var jelly by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var wallSide by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    LaunchedEffect(n) {
        var dv = 0f
        var wasWall = false
        var lastT = 0L
        while (true) {
            if (kotlin.math.abs(jelly) < 0.002f && kotlin.math.abs(dv) < 0.01f && !pos.isRunning) {
                jelly = 0f; dv = 0f; lastT = 0L
                androidx.compose.runtime.snapshotFlow { pos.isRunning }.first { it }
            }
            androidx.compose.runtime.withFrameNanos { t ->
                val dt = if (lastT == 0L) 1f / 60f else ((t - lastT) / 1e9f).coerceIn(0.001f, 0.05f)
                lastT = t
                val v = kotlin.math.abs(pos.velocity)
                val o = over()
                val wall = o != 0f
                if (wall && !wasWall) {
                    wallSide = kotlin.math.sign(o)
                    dv -= (0.5f * v).coerceIn(1.2f, 4.5f)
                }
                wasWall = wall
                val target = if (wall) 0f else (v * 0.02f).coerceAtMost(0.22f)
                dv += (-JellyK * (jelly - target) - JellyC * dv) * dt
                jelly = (jelly + dv * dt).coerceIn(-0.34f, 0.3f)
            }
        }
    }
    fun fx() = 1f + jelly
    fun fy() = 1f - jelly * 0.55f
    val thumbAt: androidx.compose.ui.unit.Density.() -> IntOffset = {
        val c = cell()
        // squashed against a wall, the far side gives way: keep the wall side where it is
        val shift = if (jelly < 0f) wallSide * c * (-jelly) / 2f else 0f
        IntOffset((pad + pos.value.coerceIn(0f, last) * c + shift).roundToInt(), pad.roundToInt())
    }
    val shown = pos.value.roundToInt().coerceIn(0, n - 1)
    Box(
        Modifier
            .fillMaxWidth()
            .height(38.dp)
            .onSizeChanged { widthPx = it.width.toFloat() }
            .pointerInput(n) {
                awaitEachGesture {
                    val d = awaitFirstDown()
                    d.consume()
                    held = true
                    fun cellAt(x: Float) = ((x - pad) / cell()).toInt().coerceIn(0, n - 1)
                    val start = cellAt(d.position.x)
                    scope.launch { lift.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 520f)) }
                    scope.launch { pos.animateTo(start.toFloat(), SegBounce) }
                    var moved = false
                    while (true) {
                        val e = awaitPointerEvent()
                        val ch = e.changes.firstOrNull { it.id == d.id } ?: break
                        if (!ch.pressed) break
                        ch.consume()
                        if (!moved && kotlin.math.abs(ch.position.x - d.position.x) > viewConfiguration.touchSlop) moved = true
                        if (moved) {
                            // the thumb rides under the finger
                            val raw = (ch.position.x - pad) / cell() - 0.5f
                            // rubber band past the ends (shows as the squash)
                            fun band(e: Float) = e * 0.3f / (1f + e * 0.8f)
                            val t = when {
                                raw < 0f -> -band(-raw)
                                raw > last -> last + band(raw - last)
                                else -> raw
                            }
                            scope.launch { pos.animateTo(t, spring(dampingRatio = 0.85f, stiffness = 1500f)) }
                        }
                    }
                    val fin = if (moved) pos.value.roundToInt().coerceIn(0, n - 1) else start
                    held = false
                    if (fin != current) select(fin)
                    scope.launch {
                        launch { pos.animateTo(fin.toFloat(), SegBounce) }
                        kotlinx.coroutines.delay(140)
                        lift.animateTo(0f, spring(dampingRatio = 0.9f, stiffness = 380f))
                    }
                }
            },
    ) {
        Box(Modifier.matchParentSize().layerBackdrop(trackBd)) {
            Box(Modifier.matchParentSize().background(style.well, CapsuleShape))
            // resting thumb: plain pill under the label
            Box(
                Modifier
                    .offset(thumbAt)
                    .size(thumbW, thumbH)
                    .graphicsLayer { alpha = 1f - lift.value; scaleX = fx(); scaleY = fy() }
                    .background(if (style.dark) Color(0x40FFFFFF) else Color.White, CapsuleShape),
            )
        }
        Box(Modifier.matchParentSize().layerBackdrop(seg)) {
            Row(Modifier.matchParentSize().padding(3.dp)) {
                labels.forEachIndexed { i, label ->
                    val sel = i == shown
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        Txt(label, if (sel) style.content else style.secondary, size = 14.sp, weight = if (sel) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
        }
        // lifted thumb: a glass lens that swells over what is under it (no magnifying), like a button
        // over the page, in three layers (see above)
        if (lift.value > 0.01f) {
            val a = { lift.value.coerceIn(0f, 1f) }
            val sx = { (1f + 0.30f * lift.value) * fx() }
            val sy = { (1f + 0.48f * lift.value) * fy() }
            val thumb = Modifier.offset(thumbAt).size(thumbW, thumbH)
            // 1: what the control sits on, bent by the thumb's rim (it hides the real track below)
            if (under != null) {
                Box(thumb.glassThumb(under, style, a, sx, sy, rim = false))
            } else {
                Box(
                    thumb.graphicsLayer {
                        alpha = a()
                        scaleX = sx()
                        scaleY = sy()
                        shape = CapsuleShape
                        clip = true
                        shadowElevation = 6.dp.toPx() * a()
                    }.background(ground),
                )
            }
            // 2: the track, shrunk and pulled round the rim (as the switch's lens shows its track)
            Box(thumb.trackLens(trackBd, a, sx, sy) { lift.value.coerceIn(0f, 1f) })
            // 3: the labels, with the thumb's own clear bend, its rim light and (no) shadow
            Box(thumb.glassThumb(seg, style, a, sx, sy, shadow = false))
        }
    }
}

private val SegBounce = spring<Float>(dampingRatio = 0.6f, stiffness = 300f)
/** Jelly spring: soft (slow to settle, about half a second a wobble) and only lightly damped. */
internal const val JellyK = 85f
internal const val JellyC = 6.6f

/**
 * The spectrum's colour at [x], [y] (0–1) at saturation [sat]: hue top to bottom; across, white →
 * the hue at [sat] (the middle) → black. At full saturation as iOS's spectrum; less, the muted
 * colours (white and black in them both) iOS's lacks.
 */
internal fun spectrumAt(x: Float, y: Float, sat: Float): Int {
    val h = y.coerceIn(0f, 1f) * 360f
    val xx = x.coerceIn(0f, 1f)
    val s = sat.coerceIn(0f, 1f)
    val hsv = if (xx < 0.5f) floatArrayOf(h, xx * 2f * s, 1f) else floatArrayOf(h, s, 1f - (xx - 0.5f) * 2f)
    return android.graphics.Color.HSVToColor(hsv)
}

/** The saturation at which the spectrum has [color] exactly (full for the pale ones: they are on the left at any). */
internal fun spectrumSatFor(color: Int): Float {
    val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(color, it) }
    return if (hsv[2] >= 0.995f) 1f else hsv[1]
}

internal fun spectrumY(color: Int): Float {
    val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(color, it) }
    return hsv[0] / 360f
}

/** Where along its hue's row, at [sat], [color] is (or the nearest to it there). */
internal fun spectrumX(color: Int, sat: Float): Float {
    val fy = spectrumY(color)
    val cr = (color shr 16) and 0xFF; val cg = (color shr 8) and 0xFF; val cb = color and 0xFF
    var best = 0.5f
    var bestD = Int.MAX_VALUE
    for (i in 0..400) {
        val x = i / 400f
        val c = spectrumAt(x, fy, sat)
        val dr = ((c shr 16) and 0xFF) - cr; val dg = ((c shr 8) and 0xFF) - cg; val db = (c and 0xFF) - cb
        val d = dr * dr + dg * dg + db * db
        if (d < bestD) { bestD = d; best = x }
    }
    return best
}

/**
 * Free colour, iOS "spectrum" with a saturation below it (as Keynote's): hue top to bottom, pale
 * on the left, the hue at [sat] in the middle, deep on the right. Tap or drag to pick. [fx], [fy]:
 * where the marker is.
 */
@Composable
fun ColorSpectrum(color: Int, sat: Float, fx: Float, fy: Float, modifier: Modifier = Modifier, onPick: (color: Int, x: Float, y: Float) -> Unit) {
    val satNow by androidx.compose.runtime.rememberUpdatedState(sat)
    // the gesture is set up once: it calls the latest [onPick] (its saturation, its marker)
    val pickNow by androidx.compose.runtime.rememberUpdatedState(onPick)
    Canvas(
        modifier
            .clip(com.kyant.shapes.RoundedRectangle(16.dp))
            .pointerInput(Unit) {
                awaitEachGesture {
                    val d = awaitFirstDown()
                    fun pick(p: Offset) {
                        val x = (p.x / size.width).coerceIn(0f, 1f)
                        val y = (p.y / size.height).coerceIn(0f, 1f)
                        pickNow(spectrumAt(x, y, satNow), x, y)
                    }
                    pick(d.position)
                    d.consume()
                    while (true) {
                        val e = awaitPointerEvent()
                        val ch = e.changes.firstOrNull { it.id == d.id } ?: break
                        if (!ch.pressed) break
                        pick(ch.position)
                        ch.consume()
                    }
                }
            },
    ) {
        drawRect(
            Brush.verticalGradient(
                listOf(
                    Color(0xFFFF0000), Color(0xFFFFFF00), Color(0xFF00FF00), Color(0xFF00FFFF),
                    Color(0xFF0000FF), Color(0xFFFF00FF), Color(0xFFFF0000),
                ),
            ),
        )
        // less saturated: the hues mixed with white (HSV's s), before white / black across
        if (sat < 1f) drawRect(Color.White.copy(alpha = 1f - sat))
        drawRect(Brush.horizontalGradient(0f to Color.White, 0.5f to Color.Transparent, 1f to Color.Black))
        val m = Offset(fx * size.width, fy * size.height)
        drawCircle(Color(color), 11.dp.toPx(), m)
        drawCircle(Color(0xFF1C1C1E), 11.dp.toPx(), m, style = Stroke(2.5.dp.toPx()))
    }
}

/**
 * The spectrum's saturation: its bar (a little thinner than the knob) runs from grey to the full
 * colour where the marker is, so it shows what each place gives; the knob as the width slider's.
 */
@Composable
private fun SaturationSlider(style: GlassStyle, sat: Float, from: Int, to: Int, under: com.kyant.backdrop.Backdrop?, onValue: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Txt(stringResource(R.string.color_saturation), style.secondary, size = 13.sp)
        Spacer(Modifier.width(10.dp))
        GlassSlider(
            sat,
            { onValue(it.coerceIn(0f, 1f)) },
            style.dark,
            Modifier.weight(1f).height(30.dp),
            under = under,
        ) { _, _ ->
            val h = 16.dp.toPx()
            drawRoundRect(
                Brush.horizontalGradient(listOf(Color(from), Color(to))),
                topLeft = Offset(0f, (size.height - h) / 2), size = androidx.compose.ui.geometry.Size(size.width, h),
                cornerRadius = CornerRadius(h / 2),
            )
        }
        Spacer(Modifier.width(10.dp))
        Box(
            Modifier
                .width(56.dp)
                .background(if (style.dark) Color(0x66000000) else Color(0x14000000), CapsuleShape)
                .padding(vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) { Txt("${(sat * 100).roundToInt()}%", style.content, size = 15.sp) }
    }
}

/** Red, green, blue sliders (each track shows the colour it would give) and an editable hex code. */
@Composable
fun RgbSliders(style: GlassStyle, color: Int, onPick: (Int) -> Unit, modifier: Modifier = Modifier, under: com.kyant.backdrop.Backdrop? = null, onSave: (() -> Unit)? = null) {
    val r = (color shr 16) and 0xFF
    val g = (color shr 8) and 0xFF
    val b = color and 0xFF
    fun argb(rr: Int, gg: Int, bb: Int) = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
    Column(modifier, verticalArrangement = Arrangement.SpaceBetween) {
        ChannelSlider(style, stringResource(R.string.color_red), r, argb(0, g, b), argb(255, g, b), color, under) { onPick(argb(it, g, b)) }
        ChannelSlider(style, stringResource(R.string.color_green), g, argb(r, 0, b), argb(r, 255, b), color, under) { onPick(argb(r, it, b)) }
        ChannelSlider(style, stringResource(R.string.color_blue), b, argb(r, g, 0), argb(r, g, 255), color, under) { onPick(argb(r, g, it)) }
        HexField(style, color, onPick, onSave = onSave)
    }
}

/**
 * The colour picked so far, as a square swatch at the left (its corners as the spectrum's), and the
 * "Hex #RRGGBB" row at the right; typing six digits picks the colour.
 */
@Composable
fun HexField(style: GlassStyle, color: Int, onPick: (Int) -> Unit, onSave: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(40.dp)
                .background(Color(color), com.kyant.shapes.RoundedRectangle(16.dp))
                .border(0.7.dp, style.separator, com.kyant.shapes.RoundedRectangle(16.dp)),
        )
        val saveNow by androidx.compose.runtime.rememberUpdatedState(onSave)
        if (onSave != null) {
            // ＋: keep this colour in a 预设 slot (the presets page opens, a slot takes it)
            Spacer(Modifier.width(10.dp))
            Box(
                Modifier
                    .size(36.dp)
                    .background(if (style.dark) Color(0x66000000) else Color(0x14000000), CapsuleShape)
                    .pointerInput(Unit) { detectTapGestures { saveNow?.invoke() } },
                contentAlignment = Alignment.Center,
            ) { Glyph(Glyphs.Plus, style.accent, size = 20.dp) }
        }
        Spacer(Modifier.weight(1f))
        Txt("Hex #", style.accent, size = 15.sp)
        Spacer(Modifier.width(10.dp))
        var text by remember(color) { mutableStateOf("%06X".format(color and 0xFFFFFF)) }
        androidx.compose.foundation.text.BasicTextField(
            text,
            { v ->
                val clean = v.uppercase().filter { it in "0123456789ABCDEF" }.take(6)
                text = clean
                if (clean.length == 6) onPick((0xFF shl 24) or clean.toInt(16))
            },
            Modifier
                .width(104.dp)
                .background(if (style.dark) Color(0x66000000) else Color(0x14000000), CapsuleShape)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(
                color = style.content, fontSize = 17.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            ),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(style.accent),
        )
    }
}

@Composable
private fun ChannelSlider(style: GlassStyle, label: String, value: Int, from: Int, to: Int, current: Int, under: com.kyant.backdrop.Backdrop?, onValue: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Txt(label, style.secondary, size = 13.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlassSlider(
                value / 255f,
                { onValue((it * 255f).roundToInt().coerceIn(0, 255)) },
                style.dark,
                Modifier.weight(1f).height(30.dp),
                knobFill = Color(current),
                knobRing = Color.White,
                under = under,
            ) { _, _ ->
                drawRoundRect(Brush.horizontalGradient(listOf(Color(from), Color(to))), cornerRadius = CornerRadius(size.height / 2))
            }
            Spacer(Modifier.width(10.dp))
            Box(
                Modifier
                    .width(56.dp)
                    .background(if (style.dark) Color(0x66000000) else Color(0x14000000), CapsuleShape)
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) { Txt(value.toString(), style.content, size = 15.sp) }
        }
    }
}
