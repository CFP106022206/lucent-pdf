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
 *
 * A hand-drawn loop seldom ends exactly where it began: circles especially run on past the start
 * or stop a little short. So "closed" means the stroke comes back near its start anywhere in its
 * last stretch, and the loop is cut there (the overlap dropped). The loop is then resampled evenly
 * along its length, so slow and fast parts weigh the same, and each candidate shape is scored by
 * how far the points lie from its outline: the closest one wins.
 */
object ShapeFit {

    /** The loop's ends meet within this share of its size. */
    private const val GAP = 0.25f
    /** Mean distance from the outline, as a share of the loop's size, still taken as that shape. */
    private const val ELLIPSE_ERR = 0.035f
    private const val POLY_ERR = 0.04f
    private const val SAMPLES = 128

    fun isClosed(p: FloatArray): Boolean = loopOf(p) != null

    fun fit(p: FloatArray): FloatArray? {
        val loop = loopOf(p) ?: return null
        val q = resample(loop, SAMPLES)
        val d = diag(q)
        if (d <= 0f) return null
        var best: FloatArray? = null
        var bestErr = Float.MAX_VALUE
        ellipse(q)?.let { e ->
            val err = meanDist(q, e) / d
            if (err < ELLIPSE_ERR) { best = e; bestErr = err }
        }
        val corners = cornersOf(closeUp(q), 0.07f * d)
        val poly = when (corners.size / 2) {
            3 -> corners + floatArrayOf(corners[0], corners[1])
            4 -> rectangle(corners)
            else -> null
        }
        if (poly != null) {
            val err = meanDist(q, poly) / d
            if (err < POLY_ERR && err < bestErr) best = poly
        }
        return best
    }

    // ---- closing the loop

    /**
     * The closed part of [p] (x, y pairs, last point = first), or null when the stroke does not
     * come back round to its start. Looks for the closest meeting of the stroke's first and last
     * stretches with most of the stroke between them, so an end that runs on past the start, or
     * stops short of it, still closes.
     */
    private fun loopOf(p: FloatArray): FloatArray? {
        val n = p.size / 2
        if (n < 8) return null
        val acc = FloatArray(n)
        for (i in 1 until n) acc[i] = acc[i - 1] + hypot(p[i * 2] - p[i * 2 - 2], p[i * 2 + 1] - p[i * 2 - 1])
        val total = acc[n - 1]
        if (total <= 0f) return null
        var bi = -1; var bj = -1; var bestGap = Float.MAX_VALUE
        // i in the first 35% of the length, j in the last 35%, at least 65% of it between them
        var i = 0
        while (i < n && acc[i] <= 0.35f * total) {
            var j = n - 1
            while (j > i && acc[j] >= 0.65f * total) {
                if (acc[j] - acc[i] >= 0.65f * total) {
                    val g = hypot(p[j * 2] - p[i * 2], p[j * 2 + 1] - p[i * 2 + 1])
                    if (g < bestGap) { bestGap = g; bi = i; bj = j }
                }
                j--
            }
            i++
        }
        if (bi < 0) return null
        val loop = FloatArray((bj - bi + 2) * 2)
        p.copyInto(loop, 0, bi * 2, bj * 2 + 2)
        loop[loop.size - 2] = p[bi * 2]; loop[loop.size - 1] = p[bi * 2 + 1]
        val d = diag(loop)
        val len = acc[bj] - acc[bi]
        // and within half its narrow side, so a tall U is not taken for a closed box
        return if (d > 0f && bestGap < GAP * d && bestGap < 0.5f * narrow(loop) && len > 1.8f * d) loop else null
    }

    /** [m] points evenly spaced along the closed polyline [p] (its last point = its first). */
    private fun resample(p: FloatArray, m: Int): FloatArray {
        val n = p.size / 2
        var total = 0f
        for (i in 1 until n) total += hypot(p[i * 2] - p[i * 2 - 2], p[i * 2 + 1] - p[i * 2 - 1])
        val step = total / m
        val out = FloatArray(m * 2)
        out[0] = p[0]; out[1] = p[1]
        var k = 1
        var walked = 0f // along the polyline, up to the start of segment i
        var i = 1
        while (k < m && i < n) {
            val x0 = p[i * 2 - 2]; val y0 = p[i * 2 - 1]
            val seg = hypot(p[i * 2] - x0, p[i * 2 + 1] - y0)
            while (k < m && k * step <= walked + seg) {
                val f = if (seg > 0f) (k * step - walked) / seg else 0f
                out[k * 2] = x0 + (p[i * 2] - x0) * f
                out[k * 2 + 1] = y0 + (p[i * 2 + 1] - y0) * f
                k++
            }
            walked += seg
            i++
        }
        while (k < m) { out[k * 2] = p[p.size - 2]; out[k * 2 + 1] = p[p.size - 1]; k++ }
        return out
    }

    private fun closeUp(q: FloatArray) = q + floatArrayOf(q[0], q[1])

    // ---- ellipse: axes' direction from the covariance, then their lengths and the centre fitted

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
        var theta = 0.5 * atan2(2 * sxy, sxx - syy)
        val c = cos(theta); val s = sin(theta)
        // least squares for A u² + B v² + C u + D v = 1 in the axes' frame (the centre may shift)
        val m = Array(4) { DoubleArray(5) }
        for (i in 0 until n) {
            val dx = p[i * 2] - cx; val dy = p[i * 2 + 1] - cy
            val u = dx * c + dy * s; val v = -dx * s + dy * c
            val row = doubleArrayOf(u * u, v * v, u, v)
            for (r in 0 until 4) { for (k in 0 until 4) m[r][k] += row[r] * row[k]; m[r][4] += row[r] }
        }
        val x = solve(m) ?: return null
        val (aa, bb, cc, dd) = x
        if (aa <= 0 || bb <= 0) return null
        val u0 = -cc / (2 * aa); val v0 = -dd / (2 * bb)
        val k = 1 + aa * u0 * u0 + bb * v0 * v0
        if (k <= 0) return null
        var a = sqrt(k / aa); var b = sqrt(k / bb)
        cx += u0 * c - v0 * s; cy += u0 * s + v0 * c
        if (a < 1e-3 || b < 1e-3) return null
        // tidy up: near-equal axes → circle; nearly level → level
        if (abs(a - b) / max(a, b) < 0.13) { val r = (a + b) / 2; a = r; b = r; theta = 0.0 }
        theta = snapAngle(theta)
        val steps = 72
        val out = FloatArray((steps + 1) * 2)
        val ct = cos(theta); val st = sin(theta)
        for (j in 0..steps) {
            val t = 2 * PI * j / steps
            val u = a * cos(t); val v = b * sin(t)
            out[j * 2] = (cx + u * ct - v * st).toFloat()
            out[j * 2 + 1] = (cy + u * st + v * ct).toFloat()
        }
        return out
    }

    /** Gauss–Jordan on an augmented 4×5 matrix; null when singular. */
    private fun solve(m: Array<DoubleArray>): DoubleArray? {
        val n = 4
        for (col in 0 until n) {
            var piv = col
            for (r in col + 1 until n) if (abs(m[r][col]) > abs(m[piv][col])) piv = r
            if (abs(m[piv][col]) < 1e-12) return null
            val t = m[col]; m[col] = m[piv]; m[piv] = t
            for (r in 0 until n) if (r != col) {
                val f = m[r][col] / m[col][col]
                for (k in col..n) m[r][k] -= f * m[col][k]
            }
        }
        return DoubleArray(n) { m[it][n] / m[it][it] }
    }

    /** Mean distance from the points [q] to the closed polyline [outline]. */
    private fun meanDist(q: FloatArray, outline: FloatArray): Float {
        val n = q.size / 2
        val m = outline.size / 2
        var sum = 0f
        for (i in 0 until n) {
            val px = q[i * 2]; val py = q[i * 2 + 1]
            var best = Float.MAX_VALUE
            for (k in 0 until m - 1) {
                best = min(best, segDist(px, py, outline[k * 2], outline[k * 2 + 1], outline[k * 2 + 2], outline[k * 2 + 3]))
            }
            sum += best
        }
        return sum / n
    }

    private fun segDist(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax; val dy = by - ay
        val l2 = dx * dx + dy * dy
        val t = if (l2 < 1e-8f) 0f else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0f, 1f)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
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

    private fun narrow(p: FloatArray): Float {
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        var i = 0
        while (i + 1 < p.size) { x0 = min(x0, p[i]); x1 = max(x1, p[i]); y0 = min(y0, p[i + 1]); y1 = max(y1, p[i + 1]); i += 2 }
        return min(x1 - x0, y1 - y0)
    }

    private fun diag(p: FloatArray): Float {
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        var i = 0
        while (i + 1 < p.size) { x0 = min(x0, p[i]); x1 = max(x1, p[i]); y0 = min(y0, p[i + 1]); y1 = max(y1, p[i + 1]); i += 2 }
        return hypot(x1 - x0, y1 - y0)
    }
}
