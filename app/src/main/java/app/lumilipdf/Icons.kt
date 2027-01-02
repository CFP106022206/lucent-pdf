package app.lumilipdf

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Hand-drawn thin-stroke icons (SF Symbols-like), 24×24 grid. Tinted at draw time. */
object Glyphs {
    private fun icon(name: String, block: ImageVector.Builder.() -> Unit) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply(block).build()

    private fun ImageVector.Builder.stroke(width: Float = 1.9f, p: PathBuilder.() -> Unit) =
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = p,
        )

    private fun ImageVector.Builder.fill(p: PathBuilder.() -> Unit) =
        path(fill = SolidColor(Color.Black), pathBuilder = p)

    private fun PathBuilder.roundSquare(x: Float, y: Float, side: Float, r: Float) {
        moveTo(x + r, y)
        lineTo(x + side - r, y); arcTo(r, r, 0f, false, true, x + side, y + r)
        lineTo(x + side, y + side - r); arcTo(r, r, 0f, false, true, x + side - r, y + side)
        lineTo(x + r, y + side); arcTo(r, r, 0f, false, true, x, y + side - r)
        lineTo(x, y + r); arcTo(r, r, 0f, false, true, x + r, y)
        close()
    }

    /** The gear's outline: per tooth its root, tip, tip, root corners (radius, angle) as x, y, isTip. */
    private fun gearPoints(): List<Triple<Float, Float, Boolean>> {
        val out = ArrayList<Triple<Float, Float, Boolean>>()
        for (k in 0 until 8) {
            val th = k * 45.0 - 90.0
            for ((rad, da) in listOf(7.3 to -16.0, 9.6 to -10.0, 9.6 to 10.0, 7.3 to 16.0)) {
                val a = Math.toRadians(th + da)
                out += Triple((12 + rad * kotlin.math.cos(a)).toFloat(), (12 + rad * kotlin.math.sin(a)).toFloat(), rad > 8.0)
            }
        }
        return out
    }

    /** A closed polygon with each corner cut back by [tip] / [root] along its edges and rounded. */
    private fun PathBuilder.roundedPolygon(pts: List<Triple<Float, Float, Boolean>>, tip: Float, root: Float) {
        val m = pts.size
        fun cut(i: Int): Pair<FloatArray, FloatArray> {
            val (x0, y0) = pts[(i - 1 + m) % m]
            val (x1, y1, isTip) = pts[i]
            val (x2, y2) = pts[(i + 1) % m]
            val r = if (isTip) tip else root
            val d01 = kotlin.math.hypot(x1 - x0, y1 - y0)
            val d12 = kotlin.math.hypot(x2 - x1, y2 - y1)
            val t0 = minOf(r / d01, 0.5f)
            val t1 = minOf(r / d12, 0.5f)
            return floatArrayOf(x1 + (x0 - x1) * t0, y1 + (y0 - y1) * t0) to floatArrayOf(x1 + (x2 - x1) * t1, y1 + (y2 - y1) * t1)
        }
        val start = cut(0).second
        moveTo(start[0], start[1])
        for (k in 1..m) {
            val i = k % m
            val (a, b) = cut(i)
            lineTo(a[0], a[1])
            quadTo(pts[i].first, pts[i].second, b[0], b[1])
        }
        close()
    }

    private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
        moveTo(cx - r, cy)
        arcToRelative(r, r, 0f, true, true, 2 * r, 0f)
        arcToRelative(r, r, 0f, true, true, -2 * r, 0f)
        close()
    }

    val Back = icon("back") { stroke(2.2f) { moveTo(15f, 4.5f); lineTo(7.5f, 12f); lineTo(15f, 19.5f) } }

    val Forward = icon("forward") { stroke(2.2f) { moveTo(9f, 4.5f); lineTo(16.5f, 12f); lineTo(9f, 19.5f) } }

    /**
     * Gear: settings. Eight teeth, narrower at the tip than at the root, every corner rounded (as
     * the folder and the new-page icons), round a hole.
     */
    val Gear = icon("gear") {
        stroke(1.8f) {
            roundedPolygon(gearPoints(), tip = 1.1f, root = 0.9f)
            circle(12f, 12f, 4f)
        }
    }

    val Info = icon("info") {
        fill { circle(12f, 5.2f, 1.6f) }
        stroke(2.1f) {
            moveTo(9.5f, 9.5f); lineTo(12.3f, 9.5f); lineTo(12.3f, 19.5f)
            moveTo(9.3f, 19.5f); lineTo(15.3f, 19.5f)
        }
    }

    val Search = icon("search") {
        stroke(2f) { circle(10.5f, 10.5f, 6.5f); moveTo(15.3f, 15.3f); lineTo(20.5f, 20.5f) }
    }

    /** iOS "square.and.arrow.up": rounded box open at the top, arrow rising out of it. */
    val Share = icon("share") {
        stroke(1.8f) {
            // wide rounded box, open at the top just around the arrow
            moveTo(9.6f, 9.3f); lineTo(8.6f, 9.3f)
            arcTo(3f, 3f, 0f, false, false, 5.6f, 12.3f)
            lineTo(5.6f, 18.5f)
            arcTo(3f, 3f, 0f, false, false, 8.6f, 21.5f)
            lineTo(15.4f, 21.5f)
            arcTo(3f, 3f, 0f, false, false, 18.4f, 18.5f)
            lineTo(18.4f, 12.3f)
            arcTo(3f, 3f, 0f, false, false, 15.4f, 9.3f)
            lineTo(14.4f, 9.3f)
            // arrow
            moveTo(12f, 2.7f); lineTo(12f, 14.6f)
            moveTo(8.3f, 6.4f); lineTo(12f, 2.7f); lineTo(15.7f, 6.4f)
        }
    }

    /** Half-filled circle: dark background toggle. */
    /** iOS "arrow.uturn.backward". */
    val Undo = icon("undo") {
        stroke(2f) {
            moveTo(8.5f, 4.8f); lineTo(4.5f, 8.8f); lineTo(8.5f, 12.8f)
            moveTo(4.8f, 8.8f); lineTo(14.5f, 8.8f)
            arcTo(5.25f, 5.25f, 0f, false, true, 14.5f, 19.3f); lineTo(9.5f, 19.3f)
        }
    }

    /** iOS "arrow.uturn.forward". */
    val Redo = icon("redo") {
        stroke(2f) {
            moveTo(15.5f, 4.8f); lineTo(19.5f, 8.8f); lineTo(15.5f, 12.8f)
            moveTo(19.2f, 8.8f); lineTo(9.5f, 8.8f)
            arcTo(5.25f, 5.25f, 0f, false, false, 9.5f, 19.3f); lineTo(14.5f, 19.3f)
        }
    }

    /** Text box: frame with handles on its sides, 字 inside. */
    val TextBox = icon("textbox") {
        stroke(1.7f) {
            moveTo(3.5f, 10f); lineTo(3.5f, 7.5f); arcTo(1.8f, 1.8f, 0f, false, true, 5.3f, 5.7f); lineTo(18.7f, 5.7f)
            arcTo(1.8f, 1.8f, 0f, false, true, 20.5f, 7.5f); lineTo(20.5f, 10f)
            moveTo(3.5f, 14f); lineTo(3.5f, 16.5f); arcTo(1.8f, 1.8f, 0f, false, false, 5.3f, 18.3f); lineTo(18.7f, 18.3f)
            arcTo(1.8f, 1.8f, 0f, false, false, 20.5f, 16.5f); lineTo(20.5f, 14f)
        }
        fill { circle(3.5f, 12f, 1f); circle(20.5f, 12f, 1f) }
        stroke(1.4f) {
            moveTo(12f, 7.6f); lineTo(12f, 8.6f)
            moveTo(8.6f, 10.4f); lineTo(8.6f, 9.2f); lineTo(15.4f, 9.2f); lineTo(15.4f, 10.4f)
            moveTo(9.6f, 11.3f); lineTo(14.2f, 11.3f); lineTo(12f, 12.9f); lineTo(12f, 16.2f)
            quadTo(12f, 16.9f, 11.1f, 16.6f)
            moveTo(8.4f, 13.7f); lineTo(15.6f, 13.7f)
        }
    }

    /** Signature: a scribbled name on a line, with the little x. */
    val Signature = icon("signature") {
        stroke(1.6f) {
            moveTo(2.8f, 18.8f); lineTo(21.2f, 18.8f)
            moveTo(3.2f, 14.6f); lineTo(5.2f, 16.6f); moveTo(5.2f, 14.6f); lineTo(3.2f, 16.6f)
            moveTo(6.8f, 9.2f)
            curveTo(8.4f, 5.6f, 11.6f, 6.2f, 10.2f, 9.8f)
            curveTo(9.2f, 12.4f, 6.6f, 15.8f, 7.6f, 16.6f)
            curveTo(8.8f, 17.6f, 12f, 11.2f, 13.2f, 10.4f)
            curveTo(14.2f, 9.8f, 12.6f, 14.4f, 13.8f, 14.2f)
            curveTo(15.4f, 13.8f, 16.6f, 8.6f, 18f, 8.4f)
            curveTo(19.2f, 8.3f, 17.6f, 13f, 16.4f, 16f)
            lineTo(15.4f, 21f)
        }
    }

    /** Shapes: a circle behind a rounded square. */
    val Shapes = icon("shapes") {
        stroke(1.7f) {
            moveTo(16.42f, 11f)
            arcTo(6.5f, 6.5f, 0f, true, false, 11f, 16.42f)
            moveTo(13.5f, 11f); lineTo(18.5f, 11f); arcTo(2.5f, 2.5f, 0f, false, true, 21f, 13.5f); lineTo(21f, 18.5f)
            arcTo(2.5f, 2.5f, 0f, false, true, 18.5f, 21f); lineTo(13.5f, 21f); arcTo(2.5f, 2.5f, 0f, false, true, 11f, 18.5f)
            lineTo(11f, 13.5f); arcTo(2.5f, 2.5f, 0f, false, true, 13.5f, 11f); close()
        }
    }

    /** Photo: a framed picture with a hill and the sun. */
    val Photo = icon("photo") {
        stroke(1.7f) {
            moveTo(5.5f, 5f); lineTo(18.5f, 5f); arcTo(2.2f, 2.2f, 0f, false, true, 20.7f, 7.2f); lineTo(20.7f, 16.8f)
            arcTo(2.2f, 2.2f, 0f, false, true, 18.5f, 19f); lineTo(5.5f, 19f); arcTo(2.2f, 2.2f, 0f, false, true, 3.3f, 16.8f)
            lineTo(3.3f, 7.2f); arcTo(2.2f, 2.2f, 0f, false, true, 5.5f, 5f); close()
            moveTo(3.6f, 16.6f); lineTo(9f, 11.4f); lineTo(13.4f, 15.6f); lineTo(15.6f, 13.5f); lineTo(20.4f, 17.8f)
        }
        fill { circle(15.8f, 9.2f, 1.6f) }
    }

    /** Crop: two corner brackets crossing. */
    val Crop = icon("crop") {
        stroke(1.8f) {
            moveTo(6.8f, 2.8f); lineTo(6.8f, 17.2f); lineTo(21.2f, 17.2f)
            moveTo(2.8f, 6.8f); lineTo(17.2f, 6.8f); lineTo(17.2f, 21.2f)
        }
    }

    /** iOS "doc.on.doc": two overlapping rounded sheets. */
    val Copy = icon("copy") {
        stroke(1.8f) {
            moveTo(9f, 7f); lineTo(9f, 5.5f); arcTo(2f, 2f, 0f, false, true, 11f, 3.5f); lineTo(18.5f, 3.5f)
            arcTo(2f, 2f, 0f, false, true, 20.5f, 5.5f); lineTo(20.5f, 14.5f); arcTo(2f, 2f, 0f, false, true, 18.5f, 16.5f); lineTo(17f, 16.5f)
            moveTo(5.5f, 7.5f); lineTo(13f, 7.5f); arcTo(2f, 2f, 0f, false, true, 15f, 9.5f); lineTo(15f, 18.5f)
            arcTo(2f, 2f, 0f, false, true, 13f, 20.5f); lineTo(5.5f, 20.5f); arcTo(2f, 2f, 0f, false, true, 3.5f, 18.5f); lineTo(3.5f, 9.5f)
            arcTo(2f, 2f, 0f, false, true, 5.5f, 7.5f); close()
        }
    }

    /** iOS "trash". */
    val Trash = icon("trash") {
        stroke(1.8f) {
            moveTo(3.8f, 6.2f); lineTo(20.2f, 6.2f)
            moveTo(9f, 6.2f); lineTo(9f, 4.6f); arcTo(1.3f, 1.3f, 0f, false, true, 10.3f, 3.3f); lineTo(13.7f, 3.3f)
            arcTo(1.3f, 1.3f, 0f, false, true, 15f, 4.6f); lineTo(15f, 6.2f)
            moveTo(5.6f, 6.2f); lineTo(6.6f, 19f); arcTo(2f, 2f, 0f, false, false, 8.6f, 20.8f); lineTo(15.4f, 20.8f)
            arcTo(2f, 2f, 0f, false, false, 17.4f, 19f); lineTo(18.4f, 6.2f)
            moveTo(10f, 10f); lineTo(10.3f, 17f); moveTo(14f, 10f); lineTo(13.7f, 17f)
        }
    }

    val Plus = icon("plus") { stroke(2.2f) { moveTo(12f, 5f); lineTo(12f, 19f); moveTo(5f, 12f); lineTo(19f, 12f) } }

    val Contrast = icon("contrast") {
        stroke(1.9f) { circle(12f, 12f, 8.5f) }
        fill { moveTo(12f, 3.5f); arcTo(8.5f, 8.5f, 0f, false, false, 12f, 20.5f); close() }
    }

    /** Markup (iOS "pencil.tip.crop.circle"): a pen nib pointing up inside a circle. */
    val Markup = icon("markup") {
        stroke(1.8f) {
            circle(12f, 12f, 9.5f)
            moveTo(9f, 21f); lineTo(9f, 13.2f); lineTo(12f, 6.3f); lineTo(15f, 13.2f); lineTo(15f, 21f)
            moveTo(9f, 13.2f); lineTo(15f, 13.2f)
        }
        fill { moveTo(12f, 6.3f); lineTo(13.4f, 9.5f); lineTo(10.6f, 9.5f); close() }
    }

    /** Open padlock: shackle swung up off the right side. */
    val Unlock = icon("unlock") {
        stroke(1.9f) {
            moveTo(7.5f, 10.5f); lineTo(16.5f, 10.5f)
            arcTo(2.5f, 2.5f, 0f, false, true, 19f, 13f); lineTo(19f, 18f)
            arcTo(2.5f, 2.5f, 0f, false, true, 16.5f, 20.5f); lineTo(7.5f, 20.5f)
            arcTo(2.5f, 2.5f, 0f, false, true, 5f, 18f); lineTo(5f, 13f)
            arcTo(2.5f, 2.5f, 0f, false, true, 7.5f, 10.5f); close()
            // the shackle raised, its right leg out of the body: open
            moveTo(8.5f, 10.5f); lineTo(8.5f, 5.3f)
            arcTo(3.5f, 3.5f, 0f, false, true, 15.5f, 5.3f); lineTo(15.5f, 6.6f)
        }
        fill { circle(12f, 15.5f, 1.3f) }
    }

    /** Page turned a quarter to the left: a page with an arrow curling down its left side. */
    val RotateLeft = icon("rotleft") {
        stroke(1.8f) {
            moveTo(11.8f, 10f); lineTo(17.6f, 10f)
            arcTo(1.8f, 1.8f, 0f, false, true, 19.4f, 11.8f); lineTo(19.4f, 18.7f)
            arcTo(1.8f, 1.8f, 0f, false, true, 17.6f, 20.5f); lineTo(11.8f, 20.5f)
            arcTo(1.8f, 1.8f, 0f, false, true, 10f, 18.7f); lineTo(10f, 11.8f)
            arcTo(1.8f, 1.8f, 0f, false, true, 11.8f, 10f); close()
        }
        stroke(1.9f) {
            moveTo(13.5f, 4.5f); lineTo(9.5f, 4.5f)
            arcTo(5f, 5f, 0f, false, false, 4.5f, 9.5f); lineTo(4.5f, 12.5f)
            moveTo(2.2f, 10.2f); lineTo(4.5f, 12.5f); lineTo(6.8f, 10.2f)
        }
    }

    /** Page turned a quarter to the right (mirror of [RotateLeft]). */
    val RotateRight = icon("rotright") {
        stroke(1.8f) {
            moveTo(6.4f, 10f); lineTo(12.2f, 10f)
            arcTo(1.8f, 1.8f, 0f, false, true, 14f, 11.8f); lineTo(14f, 18.7f)
            arcTo(1.8f, 1.8f, 0f, false, true, 12.2f, 20.5f); lineTo(6.4f, 20.5f)
            arcTo(1.8f, 1.8f, 0f, false, true, 4.6f, 18.7f); lineTo(4.6f, 11.8f)
            arcTo(1.8f, 1.8f, 0f, false, true, 6.4f, 10f); close()
        }
        stroke(1.9f) {
            moveTo(10.5f, 4.5f); lineTo(14.5f, 4.5f)
            arcTo(5f, 5f, 0f, false, true, 19.5f, 9.5f); lineTo(19.5f, 12.5f)
            moveTo(17.2f, 10.2f); lineTo(19.5f, 12.5f); lineTo(21.8f, 10.2f)
        }
    }

    /** Rename: a pencil writing on a line. */
    val Pencil = icon("pencil") {
        stroke(1.8f) {
            moveTo(14.8f, 5.2f); lineTo(18.8f, 9.2f)
            moveTo(16.6f, 3.4f)
            arcTo(1.6f, 1.6f, 0f, false, true, 18.9f, 3.4f); lineTo(20.6f, 5.1f)
            arcTo(1.6f, 1.6f, 0f, false, true, 20.6f, 7.4f); lineTo(9.5f, 18.5f)
            lineTo(4.5f, 19.5f); lineTo(5.5f, 14.5f); close()
        }
    }

    /** Picture: a frame with a hill and a sun. */
    val Image = icon("image") {
        stroke(1.8f) {
            moveTo(6f, 4.5f); lineTo(18f, 4.5f)
            arcTo(2.5f, 2.5f, 0f, false, true, 20.5f, 7f); lineTo(20.5f, 17f)
            arcTo(2.5f, 2.5f, 0f, false, true, 18f, 19.5f); lineTo(6f, 19.5f)
            arcTo(2.5f, 2.5f, 0f, false, true, 3.5f, 17f); lineTo(3.5f, 7f)
            arcTo(2.5f, 2.5f, 0f, false, true, 6f, 4.5f); close()
            moveTo(3.8f, 16.5f); lineTo(9f, 11.5f); lineTo(13.5f, 16f); lineTo(16f, 13.5f); lineTo(20.2f, 17.5f)
        }
        fill { circle(15.5f, 8.8f, 1.6f) }
    }

    /** Remove from a list: minus in a circle. */
    val Remove = icon("remove") {
        stroke(1.8f) { circle(12f, 12f, 8.5f); moveTo(8f, 12f); lineTo(16f, 12f) }
    }

    /** Text recognition: a viewfinder around lines of text. */
    val TextScan = icon("textscan") {
        stroke(1.9f) {
            moveTo(4f, 8.5f); lineTo(4f, 6.5f); arcTo(2.5f, 2.5f, 0f, false, true, 6.5f, 4f); lineTo(8.5f, 4f)
            moveTo(15.5f, 4f); lineTo(17.5f, 4f); arcTo(2.5f, 2.5f, 0f, false, true, 20f, 6.5f); lineTo(20f, 8.5f)
            moveTo(20f, 15.5f); lineTo(20f, 17.5f); arcTo(2.5f, 2.5f, 0f, false, true, 17.5f, 20f); lineTo(15.5f, 20f)
            moveTo(8.5f, 20f); lineTo(6.5f, 20f); arcTo(2.5f, 2.5f, 0f, false, true, 4f, 17.5f); lineTo(4f, 15.5f)
            moveTo(8.5f, 9f); lineTo(15.5f, 9f)
            moveTo(8.5f, 12f); lineTo(15.5f, 12f)
            moveTo(8.5f, 15f); lineTo(12.5f, 15f)
        }
    }

    /** Closed padlock. */
    val Lock = icon("lock") {
        stroke(1.9f) {
            moveTo(7.5f, 10.5f); lineTo(16.5f, 10.5f)
            arcTo(2.5f, 2.5f, 0f, false, true, 19f, 13f); lineTo(19f, 18f)
            arcTo(2.5f, 2.5f, 0f, false, true, 16.5f, 20.5f); lineTo(7.5f, 20.5f)
            arcTo(2.5f, 2.5f, 0f, false, true, 5f, 18f); lineTo(5f, 13f)
            arcTo(2.5f, 2.5f, 0f, false, true, 7.5f, 10.5f); close()
            moveTo(8.2f, 10.5f); lineTo(8.2f, 7.3f)
            arcTo(3.8f, 3.8f, 0f, false, true, 15.8f, 7.3f); lineTo(15.8f, 10.5f)
        }
        fill { circle(12f, 15.5f, 1.3f) }
    }

    val More = icon("more") {
        fill { circle(5.5f, 12f, 1.8f); circle(12f, 12f, 1.8f); circle(18.5f, 12f, 1.8f) }
    }

    val Close = icon("close") {
        stroke(2.1f) { moveTo(6.5f, 6.5f); lineTo(17.5f, 17.5f); moveTo(17.5f, 6.5f); lineTo(6.5f, 17.5f) }
    }

    val Up = icon("up") { stroke(2.2f) { moveTo(5.5f, 15f); lineTo(12f, 8.5f); lineTo(18.5f, 15f) } }
    val Down = icon("down") { stroke(2.2f) { moveTo(5.5f, 9f); lineTo(12f, 15.5f); lineTo(18.5f, 9f) } }

    val GoTo = icon("goto") {
        stroke(1.9f) {
            moveTo(5f, 5f); lineTo(5f, 10.5f)
            arcToRelative(4.5f, 4.5f, 0f, false, false, 4.5f, 4.5f)
            lineTo(19f, 15f)
            moveTo(15f, 11f); lineTo(19f, 15f); lineTo(15f, 19f)
        }
    }

    /** A folder with rounded corners: open a file. */
    val Folder = icon("folder") {
        stroke(1.9f) {
            moveTo(3.5f, 7.5f)
            arcTo(2f, 2f, 0f, false, true, 5.5f, 5.5f)
            lineTo(9.2f, 5.5f); lineTo(11.2f, 7.5f); lineTo(18.5f, 7.5f)
            arcTo(2f, 2f, 0f, false, true, 20.5f, 9.5f)
            lineTo(20.5f, 17f)
            arcTo(2f, 2f, 0f, false, true, 18.5f, 19f)
            lineTo(5.5f, 19f)
            arcTo(2f, 2f, 0f, false, true, 3.5f, 17f)
            close()
        }
    }

    /** Four rounded squares, evenly spaced: 管理页面. */
    val Pages = icon("pages") {
        stroke(1.8f) {
            for (x in listOf(3.5f, 13.5f)) for (y in listOf(3.5f, 13.5f)) roundSquare(x, y, 7f, 1.6f)
        }
    }

    /** A page in front of the one it is a copy of: 另存 PDF. */
    val SaveCopy = icon("savecopy") {
        stroke(1.8f) {
            // a page in front (folded corner at its top right) and the one it is a copy of behind
            moveTo(13.2f, 7.5f); lineTo(7f, 7.5f)
            arcTo(2f, 2f, 0f, false, false, 5f, 9.5f); lineTo(5f, 19.5f)
            arcTo(2f, 2f, 0f, false, false, 7f, 21.5f); lineTo(14f, 21.5f)
            arcTo(2f, 2f, 0f, false, false, 16f, 19.5f); lineTo(16f, 10.3f); close()
            moveTo(13.2f, 7.5f); lineTo(13.2f, 10.3f); lineTo(16f, 10.3f)
            moveTo(8.5f, 5.5f); lineTo(8.5f, 4.5f)
            arcTo(2f, 2f, 0f, false, true, 10.5f, 2.5f); lineTo(17f, 2.5f)
            arcTo(2f, 2f, 0f, false, true, 19f, 4.5f); lineTo(19f, 15.5f)
            arcTo(2f, 2f, 0f, false, true, 17f, 17.5f)
        }
    }

    /** A page with rounded corners and a plus at its lower right: a new page, a new document. */
    val AddPage = icon("addpage") {
        stroke(1.8f) {
            moveTo(11f, 20.5f); lineTo(7.5f, 20.5f)
            arcTo(2f, 2f, 0f, false, true, 5.5f, 18.5f)
            lineTo(5.5f, 5.5f)
            arcTo(2f, 2f, 0f, false, true, 7.5f, 3.5f)
            lineTo(12.5f, 3.5f); lineTo(17.5f, 8.5f); lineTo(17.5f, 12f)
            moveTo(12.5f, 3.5f); lineTo(12.5f, 7f)
            arcTo(1.5f, 1.5f, 0f, false, false, 14f, 8.5f)
            lineTo(17.5f, 8.5f)
        }
        stroke(2f) { moveTo(18f, 14.5f); lineTo(18f, 21.5f); moveTo(14.5f, 18f); lineTo(21.5f, 18f) }
    }

    val Check = icon("check") { stroke(2.2f) { moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 7f) } }

    val Document = icon("doc") {
        stroke(1.7f) {
            moveTo(7f, 3.5f); lineTo(14f, 3.5f); lineTo(18.5f, 8f); lineTo(18.5f, 20.5f); lineTo(7f, 20.5f); close()
            moveTo(14f, 3.5f); lineTo(14f, 8f); lineTo(18.5f, 8f)
        }
    }
}

@Composable
fun Glyph(icon: ImageVector, tint: Color, modifier: Modifier = Modifier, size: Dp = 25.dp) {
    Image(
        painter = rememberVectorPainter(icon),
        contentDescription = null,
        colorFilter = ColorFilter.tint(tint),
        modifier = modifier.size(size),
    )
}

/**
 * 深色背景's icon, after iOS's dark mode control: a ring, half a disc filled inside it on one side,
 * and on the other side the band from that disc's edge out to the ring filled (so the empty half
 * disc meets the filled one). [dark] turns it over: half a turn of the whole, during which the
 * disc swells out and the ring draws in, both settling back as it lands.
 */
@Composable
fun ContrastGlyph(dark: Boolean, tint: Color, size: Dp = 21.dp) {
    val turn = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(if (dark) 180f else 0f) }
    androidx.compose.runtime.LaunchedEffect(dark) {
        val to = if (dark) 180f else 0f
        turn.animateTo(to, androidx.compose.animation.core.spring(dampingRatio = 0.62f, stiffness = 240f))
    }
    androidx.compose.foundation.Canvas(Modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val c = center
        // how far through the turn: 0 at either end, 1 halfway
        val mid = kotlin.math.sin(Math.PI * (turn.value / 180f).coerceIn(0f, 1f)).toFloat()
        val r = 5.4f * u * (1f + 0.22f * mid)          // the disc swells
        val ringOut = 9.4f * u * (1f - 0.1f * mid)      // the ring draws in
        val ringW = 1.6f * u
        drawCircle(tint, radius = ringOut - ringW / 2, center = c, style = androidx.compose.ui.graphics.drawscope.Stroke(ringW))
        rotate(turn.value, c) {
            drawArc(
                tint, 90f, 180f, useCenter = true,
                topLeft = androidx.compose.ui.geometry.Offset(c.x - r, c.y - r),
                size = androidx.compose.ui.geometry.Size(2 * r, 2 * r),
            )
        }
        // the band: from the disc's edge out to the ring
        val bw = (ringOut - r).coerceAtLeast(ringW)
        val br = r + bw / 2
        rotate(turn.value, c) {
            drawArc(
                tint, -90f, 180f, useCenter = false,
                topLeft = androidx.compose.ui.geometry.Offset(c.x - br, c.y - br),
                size = androidx.compose.ui.geometry.Size(2 * br, 2 * br),
                style = androidx.compose.ui.graphics.drawscope.Stroke(bw),
            )
        }
    }
}
