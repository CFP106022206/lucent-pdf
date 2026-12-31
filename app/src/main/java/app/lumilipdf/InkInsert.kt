package app.lumilipdf

import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.LayerBackdrop
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

enum class ShapeKind(@androidx.annotation.StringRes val label: Int) {
    Rect(R.string.shape_rect), RoundRect(R.string.shape_round_rect), Ellipse(R.string.shape_ellipse),
    Line(R.string.shape_line), Arrow(R.string.shape_arrow),
}

/** Shape outline around ([cx], [cy]), [size] points tall, as straight-segment strokes. */
fun shapeStrokes(kind: ShapeKind, page: Int, cx: Float, cy: Float, size: Float, color: Int, width: Float): List<InkStroke> {
    val hw = size * 0.7f
    val hh = size * 0.5f
    fun s(p: FloatArray) = InkStroke(page, InkTool.Pen, color, width, p, smooth = false)
    return when (kind) {
        ShapeKind.Rect -> listOf(s(floatArrayOf(cx - hw, cy - hh, cx + hw, cy - hh, cx + hw, cy + hh, cx - hw, cy + hh, cx - hw, cy - hh)))
        ShapeKind.RoundRect -> {
            val rad = hh * 0.36f
            listOf(
                InkStroke(page, InkTool.Pen, color, width, roundRectPts(cx - hw, cy - hh, cx + hw, cy + hh, rad), smooth = false,
                    round = floatArrayOf(cx - hw, cy - hh, cx + hw, cy + hh, rad)),
            )
        }
        ShapeKind.Ellipse -> {
            val n = 72
            listOf(s(FloatArray((n + 1) * 2) { i ->
                val a = (i / 2) * 2 * PI / n
                if (i % 2 == 0) cx + hw * cos(a).toFloat() else cy + hh * sin(a).toFloat()
            }))
        }
        ShapeKind.Line -> listOf(s(floatArrayOf(cx - hw, cy, cx + hw, cy)))
        ShapeKind.Arrow -> {
            val tipX = cx + hw
            val head = size * 0.22f
            val a = atan2(0f, 1f)
            val l = a + 2.6f
            val r = a - 2.6f
            listOf(
                s(floatArrayOf(cx - hw, cy, tipX, cy)),
                s(floatArrayOf(tipX + head * cos(l), cy + head * sin(l), tipX, cy, tipX + head * cos(r), cy + head * sin(r))),
            )
        }
    }
}

/** Typefaces for inserted text: 0 黑体 (sans), 1 宋体 (serif). Weights: 300, 400, 700. */
val TextFonts = intArrayOf(0, 1)
val TextWeights = intArrayOf(300, 400, 700)

/**
 * Inserted text: what it says, its typeface ([font], see [TextFonts]) and [weight], its font size
 * [size] in points, and [m] (3×3 values) placing the outlines, centred on 0, 0, on the page: moved,
 * scaled and turned along with the mark, so it can be written anew where it is.
 */
class InkText(val text: String, val font: Int, val weight: Int, val size: Float, val m: FloatArray) {
    private fun matrix() = android.graphics.Matrix().apply { setValues(m) }

    /** The glyph outlines centred on 0, 0 (system font, so Chinese works). */
    fun outlinesAt0(): Path {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            typeface = Typeface.create(if (font == 1) Typeface.SERIF else Typeface.DEFAULT, weight, false)
        }
        val lineH = size * 1.3f
        val out = Path()
        val p = Path()
        text.trimEnd().lines().forEachIndexed { i, line ->
            paint.getTextPath(line, 0, line.length, 0f, i * lineH, p)
            out.addPath(p)
        }
        val b = android.graphics.RectF().also { out.computeBounds(it, true) }
        out.offset(-b.centerX(), -b.centerY())
        return out
    }

    fun outlines(): Path = outlinesAt0().apply { transform(matrix()) }

    /** The same text with [mx] applied after where it is. */
    fun placed(mx: android.graphics.Matrix): InkText {
        val n = matrix().apply { postConcat(mx) }
        return InkText(text, font, weight, size, FloatArray(9).also { n.getValues(it) })
    }

    /** Other words or typeface, same place. */
    fun with(text: String, font: Int, weight: Int) = InkText(text, font, weight, size, m)

    fun centre(): Pair<Float, Float> = floatArrayOf(0f, 0f).also { matrix().mapPoints(it) }.let { it[0] to it[1] }

    /** How much it has been scaled (with its proportions; text keeps them unless unlocked). */
    fun scale(): Float = kotlin.math.sqrt(kotlin.math.abs(m[0] * m[4] - m[1] * m[3]))

    fun toJson(): org.json.JSONObject = org.json.JSONObject().apply {
        put("t", text); put("f", font); put("w", weight); put("s", size.toDouble())
        put("m", org.json.JSONArray().apply { m.forEach { put(it.toDouble()) } })
    }

    companion object {
        fun fromJson(o: org.json.JSONObject): InkText? = runCatching {
            val a = o.getJSONArray("m")
            InkText(o.getString("t"), o.getInt("f"), o.getInt("w"), o.getDouble("s").toFloat(), FloatArray(9) { a.getDouble(it).toFloat() })
        }.getOrNull()
    }
}

/**
 * Text as glyph outlines, centred on ([cx], [cy]); [sizePt] is the font size in points. (The
 * platform's free-text annotation only has the standard Latin fonts.)
 */
fun textStroke(text: String, font: Int, weight: Int, page: Int, cx: Float, cy: Float, sizePt: Float, color: Int): InkStroke? {
    if (text.isBlank()) return null
    val t = InkText(text, font, weight, sizePt, FloatArray(9).also { android.graphics.Matrix().apply { setTranslate(cx, cy) }.getValues(it) })
    return InkStroke(page, InkTool.Pen, color, 0f, FloatArray(0), shape = t.outlines(), fill = true, text = t)
}

/**
 * What the file's text marks say: the PDF keeps only their outlines, so the words, typeface and
 * placement are kept beside it (in the app's settings, for this file), found again by where the
 * outlines are. [json]: as saved; [save] stores it again.
 */
class TextBook(json: String?, private val save: (String) -> Unit) {
    private class Entry(val page: Int, val box: android.graphics.RectF, val color: Int, val text: InkText)
    private val entries = ArrayList<Entry>()

    init {
        runCatching {
            val a = org.json.JSONArray(json ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val b = o.getJSONArray("b")
                val t = InkText.fromJson(o.getJSONObject("x")) ?: continue
                entries += Entry(o.getInt("p"), android.graphics.RectF(b.getDouble(0).toFloat(), b.getDouble(1).toFloat(), b.getDouble(2).toFloat(), b.getDouble(3).toFloat()), o.getInt("c"), t)
            }
        }
    }

    private fun boxOf(s: InkStroke) = android.graphics.RectF().also { s.shape?.computeBounds(it, true) }

    /** The text whose outlines [s] is (read back from the file), if it is one of ours. */
    fun find(s: InkStroke): InkText? {
        if (s.shape == null || !s.fill || s.text != null) return null
        val b = boxOf(s)
        val tol = 0.5f
        return entries.firstOrNull { e ->
            (e.color and 0xFFFFFF) == (s.color and 0xFFFFFF) &&
                kotlin.math.abs(e.box.left - b.left) < tol && kotlin.math.abs(e.box.top - b.top) < tol &&
                kotlin.math.abs(e.box.right - b.right) < tol && kotlin.math.abs(e.box.bottom - b.bottom) < tol
        }?.text
    }

    /** [pages] were written again with the marks [list] on them: their texts are these now. */
    fun written(pages: Set<Int>, list: List<InkStroke>) {
        val before = entries.size
        entries.removeAll { it.page in pages }
        val added = list.filter { it.text != null }
        if (added.isEmpty() && entries.size == before) return
        added.forEach { entries += Entry(it.page, boxOf(it), it.color, it.text!!) }
        save(org.json.JSONArray().apply {
            entries.forEach { e ->
                put(org.json.JSONObject().apply {
                    put("p", e.page); put("c", e.color)
                    put("b", org.json.JSONArray().apply { put(e.box.left.toDouble()); put(e.box.top.toDouble()); put(e.box.right.toDouble()); put(e.box.bottom.toDouble()) })
                    put("x", e.text.toJson())
                })
            }
        }.toString())
    }
}

/** A saved signature: strokes with x, y scaled so the pad width is 1. */
typealias Signature = List<FloatArray>

fun signatureStrokes(sig: Signature, page: Int, cx: Float, cy: Float, widthPt: Float, color: Int): List<InkStroke> {
    var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
    sig.forEach { p ->
        var i = 0
        while (i + 1 < p.size) {
            minX = minOf(minX, p[i]); maxX = maxOf(maxX, p[i])
            minY = minOf(minY, p[i + 1]); maxY = maxOf(maxY, p[i + 1])
            i += 2
        }
    }
    val k = widthPt / (maxX - minX).coerceAtLeast(0.01f)
    val ox = cx - (minX + maxX) / 2 * k
    val oy = cy - (minY + maxY) / 2 * k
    val w = (widthPt / 90f).coerceIn(0.8f, 3f)
    return sig.map { p ->
        InkStroke(page, InkTool.Pen, color, w, FloatArray(p.size) { if (it % 2 == 0) ox + p[it] * k else oy + p[it] * k }, sig = true)
    }
}

/**
 * A photo as a mark: [img] [widthPt] wide (at most most of the page), centred on [cx], [cy];
 * its corners are the stroke's points.
 */
fun photoStroke(img: android.graphics.Bitmap, page: Int, cx: Float, cy: Float, widthPt: Float, pageW: Float, pageH: Float): InkStroke {
    val ratio = img.height.toFloat() / img.width.coerceAtLeast(1)
    var w = minOf(widthPt, pageW * 0.8f)
    if (w * ratio > pageH * 0.8f) w = pageH * 0.8f / ratio
    val h = w * ratio
    val l = cx - w / 2; val t = cy - h / 2
    return InkStroke(page, InkTool.Pen, 0, 0f, floatArrayOf(l, t, l + w, t, l + w, t + h, l, t + h), smooth = false, image = img)
}

/**
 * Reads a picked photo for the page: upright as taken, at most [maxSide] pixels on its long side
 * (a photo goes into the PDF uncompressed by JPEG, so a full-size one would make it huge).
 */
fun decodePhoto(context: android.content.Context, uri: android.net.Uri, maxSide: Int = 1600): android.graphics.Bitmap? = runCatching {
    val src = android.graphics.ImageDecoder.createSource(context.contentResolver, uri)
    val bmp = android.graphics.ImageDecoder.decodeBitmap(src) { dec, info, _ ->
        dec.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
        val w = info.size.width; val h = info.size.height
        val k = maxSide.toFloat() / maxOf(w, h)
        if (k < 1f) dec.setTargetSize((w * k).toInt().coerceAtLeast(1), (h * k).toInt().coerceAtLeast(1))
    }
    if (bmp.config == android.graphics.Bitmap.Config.ARGB_8888) bmp
    else bmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false).also { bmp.recycle() }
}.onFailure { android.util.Log.w("LumiliPDF", "photo", it) }.getOrNull()

// ------------------------------------------------------------------ UI

internal fun Modifier.popIn(p: () -> Float, origin: TransformOrigin) = graphicsLayer {
    val v = p()
    alpha = v.coerceIn(0f, 1f)
    scaleX = 0.88f + 0.12f * v
    scaleY = 0.88f + 0.12f * v
    transformOrigin = origin
}

internal fun Modifier.eatTaps() = pointerInput(Unit) { detectTapGestures { } }

@Composable
fun ShapePicker(backdrop: LayerBackdrop, style: GlassStyle, p: () -> Float, modifier: Modifier, onPick: (ShapeKind) -> Unit) {
    Row(
        modifier
            .morphPanel(backdrop, style, p, TransformOrigin(1f, 1f))
            .eatTaps()
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ShapeKind.entries.forEach { k ->
            Column(
                Modifier
                    .width(60.dp)
                    .pressable(style.press, RoundedRectangleShape) { onPick(k) }
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Canvas(Modifier.size(30.dp)) { drawShapeIcon(k, style.content) }
                Spacer(Modifier.height(4.dp))
                Txt(stringResource(k.label), style.secondary, size = 12.sp)
            }
        }
    }
}

private val RoundedRectangleShape = com.kyant.shapes.RoundedRectangle(16.dp)

private fun DrawScope.drawShapeIcon(k: ShapeKind, c: Color) {
    val w = size.width
    val st = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (k) {
        ShapeKind.Rect -> drawRect(c, Offset(w * 0.08f, w * 0.2f), androidx.compose.ui.geometry.Size(w * 0.84f, w * 0.6f), style = st)
        ShapeKind.RoundRect -> drawRoundRect(
            c, Offset(w * 0.08f, w * 0.2f), androidx.compose.ui.geometry.Size(w * 0.84f, w * 0.6f),
            androidx.compose.ui.geometry.CornerRadius(w * 0.18f), style = st,
        )
        ShapeKind.Ellipse -> drawOval(c, Offset(w * 0.06f, w * 0.18f), androidx.compose.ui.geometry.Size(w * 0.88f, w * 0.64f), style = st)
        ShapeKind.Line -> drawLine(c, Offset(w * 0.1f, w * 0.85f), Offset(w * 0.9f, w * 0.15f), st.width, StrokeCap.Round)
        ShapeKind.Arrow -> {
            drawLine(c, Offset(w * 0.1f, w * 0.85f), Offset(w * 0.88f, w * 0.12f), st.width, StrokeCap.Round)
            drawLine(c, Offset(w * 0.88f, w * 0.12f), Offset(w * 0.52f, w * 0.18f), st.width, StrokeCap.Round)
            drawLine(c, Offset(w * 0.88f, w * 0.12f), Offset(w * 0.82f, w * 0.48f), st.width, StrokeCap.Round)
        }
    }
}

/**
 * "Add text" (or, given [initial], editing it): the words, typeface and weight. Colour and size are
 * the mark's own, changed outside like any other (colour from the selection bar, size by its corners).
 */
@Composable
fun TextDialog(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    p: () -> Float,
    initial: InkText?,
    modifier: Modifier,
    onDone: (text: String, font: Int, weight: Int) -> Unit,
    onCancel: () -> Unit,
) {
    var text by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial?.text ?: "", androidx.compose.ui.text.TextRange(initial?.text?.length ?: 0))) }
    var font by remember { mutableIntStateOf(initial?.font ?: 0) }
    var weight by remember { mutableIntStateOf(initial?.weight ?: 400) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(
        modifier
            .width(320.dp)
            .glassPanel(backdrop, style, panelShape(28.dp))
            .popIn(p, TransformOrigin(0.5f, 0.5f))
            .eatTaps()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Txt(stringResource(if (initial == null) R.string.add_text else R.string.edit_text), style.content, size = 17.sp, weight = FontWeight.SemiBold)
        BasicTextField(
            text, { text = it },
            Modifier
                .fillMaxWidth()
                .heightIn(min = 90.dp)
                .background(style.well, panelShape(14.dp))
                .padding(12.dp)
                .focusRequester(focus),
            // shown in the typeface and weight it will have
            textStyle = TextStyle(
                color = style.content, fontSize = 17.sp,
                fontFamily = if (font == 1) androidx.compose.ui.text.font.FontFamily.Serif else androidx.compose.ui.text.font.FontFamily.SansSerif,
                fontWeight = FontWeight(weight),
            ),
            cursorBrush = SolidColor(accentColor(style.dark)),
        )
        Segments(style, listOf(R.string.font_sans, R.string.font_serif), TextFonts.indexOf(font)) { font = TextFonts[it] }
        Segments(style, listOf(R.string.weight_light, R.string.weight_regular, R.string.weight_bold), TextWeights.indexOf(weight)) { weight = TextWeights[it] }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DialogButton(stringResource(R.string.cancel), style.content, style.separator, Modifier.weight(1f), onCancel)
            DialogButton(stringResource(if (initial == null) R.string.add else R.string.pages_done), Color.White, accentColor(style.dark), Modifier.weight(1f)) {
                if (text.text.isNotBlank()) onDone(text.text, font, weight)
            }
        }
    }
}

/** A row of choices in a well, the chosen one on a white pill. */
@Composable
private fun Segments(style: GlassStyle, labels: List<Int>, selected: Int, onPick: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().height(40.dp).background(style.well, CapsuleShape).padding(3.dp)) {
        labels.forEachIndexed { i, labelRes ->
            val label = stringResource(labelRes)
            val sel = i == selected
            Box(
                Modifier
                    .weight(1f)
                    .height(34.dp)
                    .background(if (sel) (if (style.dark) Color(0x33FFFFFF) else Color.White) else Color.Transparent, CapsuleShape)
                    .pointerInput(i) { detectTapGestures { onPick(i) } },
                contentAlignment = Alignment.Center,
            ) { Txt(label, if (sel) style.content else style.secondary, size = 14.sp, weight = if (sel) FontWeight.SemiBold else FontWeight.Normal) }
        }
    }
}

/** "Add signature" card: saved signatures to tap, and the way to add or remove them. */
@Composable
fun SignaturePopover(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    p: () -> Float,
    saved: List<Signature>,
    modifier: Modifier,
    onUse: (Signature) -> Unit,
    onManage: () -> Unit,
) {
    Column(
        modifier
            .width(320.dp)
            .morphPanel(backdrop, style, p, TransformOrigin(1f, 1f))
            .eatTaps()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        saved.forEach { sig ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(96.dp)
                    .pressable(style.press, panelShape(20.dp)) { onUse(sig) }
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            ) { Canvas(Modifier.matchParentSize()) { drawSignature(sig, ink = style.content) } }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(58.dp)
                .background(style.well, CapsuleShape)
                .pressable(style.press, onClick = onManage),
            contentAlignment = Alignment.Center,
        ) { Txt(stringResource(R.string.manage_signatures), style.content, size = 17.sp, weight = FontWeight.Medium) }
    }
}

/** Full-screen sheet with a top bar of round buttons, like the iOS signature screens. */
@Composable
private fun SheetFrame(
    style: GlassStyle,
    p: () -> Float,
    title: String,
    left: @Composable () -> Unit,
    right: @Composable () -> Unit,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val bg = if (style.dark) Color(0xFF1C1C1E) else Color(0xFFF2F2F7)
    Column(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                val v = p()
                translationY = (1f - v) * size.height
            }
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(top = 6.dp)
            .background(bg, androidx.compose.foundation.shape.RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
            .eatTaps(),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            left()
            Txt(title, style.content, Modifier.weight(1f), size = 17.sp, weight = FontWeight.SemiBold, center = true)
            right()
        }
        content()
    }
}

@Composable
private fun RoundButton(style: GlassStyle, icon: androidx.compose.ui.graphics.vector.ImageVector, blue: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier
            .size(48.dp)
            .background(if (blue && enabled) accentColor(style.dark) else style.well, CapsuleShape)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .pressable(Color(0x22000000)) { if (enabled) onClick() },
        contentAlignment = Alignment.Center,
    ) { Glyph(icon, if (blue && enabled) Color.White else style.content, size = 22.dp) }
}

/** Manage saved signatures: + draws a new one, the red minus removes one. */
@Composable
fun SignatureManager(
    style: GlassStyle,
    p: () -> Float,
    saved: List<Signature>,
    onNew: () -> Unit,
    onDelete: (Int) -> Unit,
    onDone: () -> Unit,
) {
    SheetFrame(
        style, p, stringResource(R.string.signatures),
        left = { RoundButton(style, Glyphs.Plus, onClick = onNew) },
        right = { RoundButton(style, Glyphs.Check, blue = true, onClick = onDone) },
    ) {
        Column(Modifier.padding(horizontal = 20.dp).verticalScroll(rememberScrollState())) {
            saved.forEachIndexed { i, sig ->
                Row(Modifier.fillMaxWidth().height(130.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(44.dp).pressable(style.press) { onDelete(i) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(24.dp).background(Color(0xFFFF453A), CapsuleShape), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(width = 11.dp, height = 2.2.dp).background(Color.White, CapsuleShape))
                        }
                    }
                    Canvas(Modifier.weight(1f).height(110.dp).padding(horizontal = 40.dp, vertical = 12.dp)) {
                        drawSignature(sig, ink = style.content)
                    }
                }
                Box(Modifier.fillMaxWidth().height(0.7.dp).background(style.separator))
            }
            if (saved.isEmpty()) {
                Txt(stringResource(R.string.no_signatures), style.secondary, Modifier.fillMaxWidth().padding(top = 40.dp), size = 15.sp, center = true)
            }
        }
    }
}

/** Full-screen pad to sign with a finger. */
@Composable
fun SignaturePad(style: GlassStyle, p: () -> Float, onCancel: () -> Unit, onDone: (Signature) -> Unit) {
    val strokes = remember { mutableStateListOf<FloatArray>() }
    var live by remember { mutableStateOf<List<Offset>>(emptyList()) }
    val ink = if (style.dark) Color.White else Color(0xFF1C1C1E)
    SheetFrame(
        style, p, stringResource(R.string.new_signature),
        left = { RoundButton(style, Glyphs.Close, onClick = onCancel) },
        right = { RoundButton(style, Glyphs.Check, blue = true, enabled = strokes.isNotEmpty()) { onDone(strokes.toList()) } },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(if (style.dark) DarkPaper else Color.White)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val pts = arrayListOf(down.position)
                        live = pts.toList()
                        while (true) {
                            val e = awaitPointerEvent()
                            val ch = e.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) break
                            pts += ch.position
                            live = pts.toList()
                            ch.consume()
                        }
                        val w = size.width.toFloat()
                        strokes += FloatArray(pts.size * 2) { if (it % 2 == 0) pts[it / 2].x / w else pts[it / 2].y / w }
                        live = emptyList()
                    }
                },
        ) {
            Canvas(Modifier.matchParentSize()) {
                val w = size.width
                val base = size.height - 150.dp.toPx()
                val line = Color(0x66888888)
                drawLine(line, Offset(w * 0.16f, base), Offset(w * 0.92f, base), 1.dp.toPx())
                val x0 = w * 0.09f
                val c = 10.dp.toPx()
                drawLine(line, Offset(x0 - c, base - c * 2.4f), Offset(x0 + c, base - c * 0.4f), 1.dp.toPx())
                drawLine(line, Offset(x0 + c, base - c * 2.4f), Offset(x0 - c, base - c * 0.4f), 1.dp.toPx())
                drawSignature(strokes, scale = w, ink = ink)
                if (live.size > 1) {
                    val path = androidx.compose.ui.graphics.Path().apply {
                        moveTo(live[0].x, live[0].y)
                        live.drop(1).forEach { lineTo(it.x, it.y) }
                    }
                    drawPath(path, ink, style = Stroke(2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
            Column(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 40.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    Modifier
                        .height(44.dp)
                        .pressable(style.press) { strokes.clear() }
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(Glyphs.Undo, style.secondary, size = 20.dp)
                    Spacer(Modifier.width(8.dp))
                    Txt(stringResource(R.string.clear), style.secondary, size = 19.sp)
                }
            }
        }
    }
}

/** Draws a signature scaled to fit (stored x, y are in pad widths); [scale] forces a scale. */
private fun DrawScope.drawSignature(sig: Signature, scale: Float? = null, ink: Color = Color(0xFF1C1C1E)) {
    if (sig.isEmpty()) return
    val k: Float
    val ox: Float
    val oy: Float
    if (scale != null) {
        k = scale; ox = 0f; oy = 0f
    } else {
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        sig.forEach { p ->
            var i = 0
            while (i + 1 < p.size) {
                minX = minOf(minX, p[i]); maxX = maxOf(maxX, p[i]); minY = minOf(minY, p[i + 1]); maxY = maxOf(maxY, p[i + 1]); i += 2
            }
        }
        k = minOf(size.width / (maxX - minX).coerceAtLeast(0.001f), size.height / (maxY - minY).coerceAtLeast(0.001f))
        ox = (size.width - (maxX - minX) * k) / 2 - minX * k
        oy = (size.height - (maxY - minY) * k) / 2 - minY * k
    }
    val st = Stroke(if (scale != null) 2.4.dp.toPx() else 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    sig.forEach { p ->
        if (p.size < 2) return@forEach
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(ox + p[0] * k, oy + p[1] * k)
            var i = 2
            if (p.size == 2) lineTo(ox + p[0] * k + 0.5f, oy + p[1] * k)
            while (i + 1 < p.size) { lineTo(ox + p[i] * k, oy + p[i + 1] * k); i += 2 }
        }
        drawPath(path, ink, style = st)
    }
}

/** Corner radius of the selected rounded rectangle: drag to change it live. */
@Composable
fun RadiusSlider(style: GlassStyle, value: Float, max: Float, onChange: (Float) -> Unit, onEnd: () -> Unit) {
    Row(Modifier.width(290.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt(stringResource(R.string.corner_radius), style.content, size = 15.sp, weight = FontWeight.Medium)
        Spacer(Modifier.width(12.dp))
        Canvas(
            Modifier
                .weight(1f)
                .height(36.dp)
                .pointerInput(max) {
                    awaitEachGesture {
                        val d = awaitFirstDown()
                        val knob = size.height * 0.36f
                        fun set(x: Float) = onChange(((x - knob) / (size.width - 2 * knob)).coerceIn(0f, 1f) * max)
                        set(d.position.x)
                        d.consume()
                        while (true) {
                            val e = awaitPointerEvent()
                            val ch = e.changes.firstOrNull { it.id == d.id } ?: break
                            if (!ch.pressed) break
                            set(ch.position.x)
                            ch.consume()
                        }
                        onEnd()
                    }
                },
        ) {
            val knob = size.height * 0.36f
            val y = size.height / 2
            val f = if (max > 0f) (value / max).coerceIn(0f, 1f) else 0f
            val x = knob + (size.width - 2 * knob) * f
            drawLine(style.separator, Offset(knob, y), Offset(size.width - knob, y), 4.dp.toPx(), StrokeCap.Round)
            drawLine(accentColor(style.dark), Offset(knob, y), Offset(x, y), 4.dp.toPx(), StrokeCap.Round)
            drawCircle(Color.White, knob, Offset(x, y))
            drawCircle(Color(0x22000000), knob, Offset(x, y), style = Stroke(0.8.dp.toPx()))
        }
    }
}
