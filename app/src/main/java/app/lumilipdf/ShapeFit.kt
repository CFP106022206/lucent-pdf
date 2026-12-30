package app.lumilipdf

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Turns a roughly closed freehand stroke into a clean circle/ellipse, triangle or rectangle/square.
 * Plain geometry over the stroke's points, run once when the finger rests: no model, no cost while
 * drawing. Returns the outline as a closed polyline (x, y pairs), or null when nothing fits well.
 */
object ShapeFit {

    fun isClosed(p: FloatArray): Boolean {
        if (p.size < 16) return false
        val d = diag(p)
        val gap = hypot(p[p.size - 2] - p[0], p[p.size - 1] - p[1])
        return d > 0f && gap < 0.22f * d && length(p) > 1.8f * d
    }

    fun fit(p: FloatArray): FloatArray? {
        if (!isClosed(p)) return null
        ellipse(p)?.let { return it }
        val d = diag(p)
        val corners = cornersOf(p, 0.07f * d)
        return when (corners.size / 2) {
            3 -> corners + floatArrayOf(corners[0], corners[1])
            4 -> rectangle(corners)
            else -> null
        }
    }

    // ---- ellipse: principal axes from the covariance, then how far points stray from it

    private fun ellipse(p: FloatArray): FloatArray? {
        val n = p.size / 2
        var cx = 0.0; var cy = 0.0
        for (i in 0 until n) { cx += p[i * 2]; cy += p[i * 2 + 1] }
        cx /= n; cy /= n
        var sxx = 0.0; var syy = 0.0; var sxy = 0.0
        for (i in 0 until n) {
            val dx = p[i * 2] - cx; val dy = p[i * 2 + 1] - cy
            sxx += dx * dx; syy += dy * dy; sxy += dx * dy
        }
        sxx /= n; syy /= n; sxy /= n
        var theta = 0.5 * atan2(2 * sxy, sxx - syy)
        val c = cos(theta); val s = sin(theta)
        var vu = 0.0; var vv = 0.0
        for (i in 0 until n) {
            val dx = p[i * 2] - cx; val dy = p[i * 2 + 1] - cy
            val u = dx * c + dy * s; val v = -dx * s + dy * c
            vu += u * u; vv += v * v
        }
        var a = sqrt(2 * vu / n); var b = sqrt(2 * vv / n)
        if (a < 1e-3 || b < 1e-3) return null
        var err = 0.0
        for (i in 0 until n) {
            val dx = p[i * 2] - cx; val dy = p[i * 2 + 1] - cy
            val u = dx * c + dy * s; val v = -dx * s + dy * c
            err += abs(sqrt((u / a) * (u / a) + (v / b) * (v / b)) - 1)
        }
        if (err / n > 0.11) return null
        // tidy up: near-equal axes → circle; nearly level → level
        if (abs(a - b) / max(a, b) < 0.13) { val r = (a + b) / 2; a = r; b = r; theta = 0.0 }
        theta = snapAngle(theta)
        val m = 72
        val out = FloatArray((m + 1) * 2)
        val ct = cos(theta); val st = sin(theta)
        for (k in 0..m) {
            val t = 2 * PI * k / m
            val u = a * cos(t); val v = b * sin(t)
            out[k * 2] = (cx + u * ct - v * st).toFloat()
            out[k * 2 + 1] = (cy + u * st + v * ct).toFloat()
        }
        return out
    }

    // ---- polygons: Douglas–Peucker on the closed loop gives the corners

    private fun cornersOf(p: FloatArray, eps: Float): FloatArray {
        val n = p.size / 2
        // split the loop at the point farthest from the start, simplify both halves
        var far = 0; var best = -1f
        for (i in 0 until n) {
            val d = hypot(p[i * 2] - p[0], p[i * 2 + 1] - p[1])
            if (d > best) { best = d; far = i }
        }
        val keep = BooleanArray(n)
        keep[0] = true; keep[far] = true
        dp(p, 0, far, eps, keep)
        dp(p, far, n - 1, eps, keep)
        val idx = (0 until n - 1).filter { keep[it] }.toMutableList() // last point ≈ first
        // drop near-collinear or crowded vertices
        var changed = true
        while (changed && idx.size > 3) {
            changed = false
            for (k in idx.indices) {
                val a = idx[(k - 1 + idx.size) % idx.size]; val b = idx[k]; val c = idx[(k + 1) % idx.size]
                val turn = turnAngle(p, a, b, c)
                val near = hypot(p[b * 2] - p[a * 2], p[b * 2 + 1] - p[a * 2 + 1]) < eps * 1.5f
                if (turn < 0.45 || near) { idx.removeAt(k); changed = true; break }
            }
        }
        return FloatArray(idx.size * 2) { if (it % 2 == 0) p[idx[it / 2] * 2] else p[idx[it / 2] * 2 + 1] }
    }

    private fun dp(p: FloatArray, a: Int, b: Int, eps: Float, keep: BooleanArray) {
        if (b <= a + 1) return
        var idx = -1; var best = eps
        val ax = p[a * 2]; val ay = p[a * 2 + 1]; val bx = p[b * 2]; val by = p[b * 2 + 1]
        for (i in a + 1 until b) {
            val d = lineDist(p[i * 2], p[i * 2 + 1], ax, ay, bx, by)
            if (d > best) { best = d; idx = i }
        }
        if (idx < 0) return
        keep[idx] = true
        dp(p, a, idx, eps, keep)
        dp(p, idx, b, eps, keep)
    }

    /** Rectangle from 4 rough corners: edge direction averaged (mod 90°), box around the corners. */
    private fun rectangle(c: FloatArray): FloatArray {
        var sx = 0.0; var sy = 0.0
        for (k in 0 until 4) {
            val x0 = c[k * 2]; val y0 = c[k * 2 + 1]; val x1 = c[(k + 1) % 4 * 2]; val y1 = c[(k + 1) % 4 * 2 + 1]
            val ang = atan2((y1 - y0).toDouble(), (x1 - x0).toDouble())
            val w = hypot(x1 - x0, y1 - y0)
            sx += w * cos(4 * ang); sy += w * sin(4 * ang)
        }
        val theta = snapAngle(atan2(sy, sx) / 4)
        val ct = cos(theta); val st = sin(theta)
        var minU = Double.MAX_VALUE; var maxU = -Double.MAX_VALUE; var minV = Double.MAX_VALUE; var maxV = -Double.MAX_VALUE
        var cx = 0.0; var cy = 0.0
        for (k in 0 until 4) { cx += c[k * 2] / 4.0; cy += c[k * 2 + 1] / 4.0 }
        for (k in 0 until 4) {
            val dx = c[k * 2] - cx; val dy = c[k * 2 + 1] - cy
            val u = dx * ct + dy * st; val v = -dx * st + dy * ct
            minU = min(minU, u); maxU = max(maxU, u); minV = min(minV, v); maxV = max(maxV, v)
        }
        var hw = (maxU - minU) / 2; var hh = (maxV - minV) / 2
        val mu = (maxU + minU) / 2; val mv = (maxV + minV) / 2
        if (abs(hw - hh) / max(hw, hh) < 0.12) { val h = (hw + hh) / 2; hw = h; hh = h } // square
        val pts = listOf(-hw to -hh, hw to -hh, hw to hh, -hw to hh, -hw to -hh)
        val out = FloatArray(pts.size * 2)
        pts.forEachIndexed { k, (u0, v0) ->
            val u = mu + u0; val v = mv + v0
            out[k * 2] = (cx + u * ct - v * st).toFloat()
            out[k * 2 + 1] = (cy + u * st + v * ct).toFloat()
        }
        return out
    }

    /** Within 8° of level (or upright): make it exact. */
    private fun snapAngle(t: Double): Double {
        val q = PI / 2
        val r = Math.round(t / q) * q
        return if (abs(t - r) < 8 * PI / 180) r else t
    }

    private fun turnAngle(p: FloatArray, a: Int, b: Int, c: Int): Double {
        val a1 = atan2((p[b * 2 + 1] - p[a * 2 + 1]).toDouble(), (p[b * 2] - p[a * 2]).toDouble())
        val a2 = atan2((p[c * 2 + 1] - p[b * 2 + 1]).toDouble(), (p[c * 2] - p[b * 2]).toDouble())
        var d = abs(a2 - a1)
        if (d > PI) d = 2 * PI - d
        return d
    }

    private fun lineDist(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax; val dy = by - ay
        val l = hypot(dx, dy)
        if (l < 1e-4f) return hypot(px - ax, py - ay)
        return abs((px - ax) * dy - (py - ay) * dx) / l
    }

    private fun diag(p: FloatArray): Float {
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        var i = 0
        while (i + 1 < p.size) { x0 = min(x0, p[i]); x1 = max(x1, p[i]); y0 = min(y0, p[i + 1]); y1 = max(y1, p[i + 1]); i += 2 }
        return hypot(x1 - x0, y1 - y0)
    }

    private fun length(p: FloatArray): Float {
        var d = 0f
        var i = 0
        while (i + 3 < p.size) { d += hypot(p[i + 2] - p[i], p[i + 3] - p[i + 1]); i += 2 }
        return d
    }
}
