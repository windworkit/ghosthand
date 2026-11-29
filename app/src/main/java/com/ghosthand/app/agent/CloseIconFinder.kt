package com.ghosthand.app.agent

import com.ghosthand.app.vision.Frame
import com.ghosthand.app.vision.PixelRect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Finds an ad's close icon (a bare "✕", or an ✕ inside a filled circle) in any of the four display corners of
 * a frame. Deliberately strict: one small, near-square mark whose pixels lie on both diagonals of
 * its box. Used only after Back has failed on a full-screen ad (user rule, 2026-11-28).
 */
object CloseIconFinder {
    data class Hit(val x: Float, val y: Float, val size: Int, val kind: String)

    const val TOP_FRAC = 0.13f // fraction of height used for each top/bottom edge band
    const val SIDE_FRAC = 0.25f

    fun find(frame: Frame, exclude: PixelRect? = null): Hit? {
        val w = frame.width; val h = frame.height
        val yBand = (h * TOP_FRAC).toInt()
        val side = (w * SIDE_FRAC).toInt()
        val hits = ArrayList<Hit>()
        // Ads may position a close icon in any corner; keep the same strict glyph/size tests
        // in each corner, and reject the frame if more than one plausible mark is found.
        for (ry in listOf(0, h - yBand)) {
            for (rx in listOf(0, w - side)) {
                hits += scan(frame, rx, ry, rx + side, ry + yBand, exclude)
            }
        }
        // Exactly one convincing mark, or nothing: multiple candidates are ambiguous.
        return hits.singleOrNull()
    }

    private fun lum(px: Int) = (((px shr 16) and 0xFF) * 299 + ((px shr 8) and 0xFF) * 587 + (px and 0xFF) * 114) / 1000

    private fun scan(frame: Frame, x0: Int, y0: Int, x1: Int, y1: Int, exclude: PixelRect?): List<Hit> {
        val w = frame.width
        val rw = x1 - x0; val rh = y1 - y0
        val l = IntArray(rw * rh)
        for (y in 0 until rh) for (x in 0 until rw) l[y * rw + x] = lum(frame.argb[(y0 + y) * w + x0 + x])
        val bg = median(l)
        val mask = BooleanArray(l.size) { abs(l[it] - bg) > CONTRAST }
        if (exclude != null) {
            for (y in 0 until rh) for (x in 0 until rw) {
                val gx = x0 + x; val gy = y0 + y
                if (gx >= exclude.left && gx <= exclude.right && gy >= exclude.top && gy <= exclude.bottom) mask[y * rw + x] = false
            }
        }
        val out = ArrayList<Hit>()
        val seen = BooleanArray(mask.size)
        val qx = IntArray(mask.size); val qy = IntArray(mask.size)
        for (start in mask.indices) {
            if (!mask[start] || seen[start]) continue
            var head = 0; var tail = 0
            qx[tail] = start % rw; qy[tail] = start / rw; tail++; seen[start] = true
            var bx0 = rw; var by0 = rh; var bx1 = -1; var by1 = -1
            while (head < tail) {
                val cx = qx[head]; val cy = qy[head]; head++
                bx0 = min(bx0, cx); bx1 = max(bx1, cx); by0 = min(by0, cy); by1 = max(by1, cy)
                if (tail > MAX_COMPONENT) continue
                for ((dx, dy) in NB) {
                    val nx = cx + dx; val ny = cy + dy
                    if (nx < 0 || ny < 0 || nx >= rw || ny >= rh) continue
                    val ni = ny * rw + nx
                    if (mask[ni] && !seen[ni]) { seen[ni] = true; qx[tail] = nx; qy[tail] = ny; tail++ }
                }
            }
            if (tail > MAX_COMPONENT) continue
            val bw = bx1 - bx0 + 1; val bh = by1 - by0 + 1
            if (bw !in MIN_SIZE..MAX_SIZE || bh !in MIN_SIZE..MAX_SIZE) continue
            if (bw > bh * 1.3f || bh > bw * 1.3f) continue
            // Touching the region edge: probably part of something larger.
            if (bx0 == 0 || by0 == 0 || bx1 == rw - 1 || by1 == rh - 1) continue
            val fill = tail.toFloat() / (bw * bh)
            val sub = BooleanArray(bw * bh)
            for (i in 0 until tail) sub[(qy[i] - by0) * bw + (qx[i] - bx0)] = true
            val kind = when {
                fill in 0.10f..0.55f && isX(sub, bw, bh) -> "x"
                fill > 0.55f && circleWithX(frame, x0 + bx0, y0 + by0, bw, bh) -> "circle_x"
                else -> null
            } ?: continue
            out += Hit(x0 + bx0 + bw / 2f, y0 + by0 + bh / 2f, max(bw, bh), kind)
        }
        return out
    }

    /** Pixels hug both diagonals, and both diagonals are drawn end to end. */
    fun isX(m: BooleanArray, bw: Int, bh: Int): Boolean {
        var n = 0; var near = 0
        for (y in 0 until bh) for (x in 0 until bw) {
            if (!m[y * bw + x]) continue
            n++
            val u = (x + 0.5f) / bw; val v = (y + 0.5f) / bh
            if (min(abs(u - v), abs(u + v - 1f)) < 0.2f) near++
        }
        if (n == 0 || near < n * 0.8f) return false
        fun covered(diag: Int): Boolean {
            var ok = 0
            for (k in 1..9) {
                val t = k / 10f
                val cx = (t * bw).toInt(); val cy = ((if (diag == 0) t else 1f - t) * bh).toInt()
                var hit = false
                for (dy in -2..2) for (dx in -2..2) {
                    val x = cx + dx; val y = cy + dy
                    if (x in 0 until bw && y in 0 until bh && m[y * bw + x]) hit = true
                }
                if (hit) ok++
            }
            return ok >= 8
        }
        // The centre must be inked (strokes cross) — a "<>" or two separate bars fail here.
        val c = (bh / 2) * bw + bw / 2
        return covered(0) && covered(1) && m[c]
    }

    /** A filled disc whose interior holds an ✕ of a contrasting colour. */
    private fun circleWithX(frame: Frame, ox: Int, oy: Int, bw: Int, bh: Int): Boolean {
        val w = frame.width
        // corners of the box should be background (it's a disc, not a square button)
        val inset = (min(bw, bh) * 0.2f).toInt()
        val ix0 = ox + inset; val iy0 = oy + inset
        val iw = bw - 2 * inset; val ih = bh - 2 * inset
        if (iw < 10 || ih < 10) return false
        val l = IntArray(iw * ih)
        for (y in 0 until ih) for (x in 0 until iw) l[y * iw + x] = lum(frame.argb[(iy0 + y) * w + ix0 + x])
        val disc = median(l)
        val sub = BooleanArray(l.size) { abs(l[it] - disc) > CONTRAST }
        val fill = sub.count { it }.toFloat() / sub.size
        if (fill !in 0.10f..0.55f) return false
        val cornerBg = listOf(ox to oy, ox + bw - 1 to oy, ox to oy + bh - 1, ox + bw - 1 to oy + bh - 1)
            .count { (x, y) -> abs(lum(frame.argb[y * w + x]) - disc) > CONTRAST }
        return cornerBg >= 3 && isX(sub, iw, ih)
    }

    private fun median(a: IntArray): Int {
        val hist = IntArray(256)
        for (v in a) hist[v.coerceIn(0, 255)]++
        var acc = 0
        for (v in 0..255) { acc += hist[v]; if (acc * 2 >= a.size) return v }
        return 128
    }

    private const val CONTRAST = 60
    private const val MIN_SIZE = 22
    private const val MAX_SIZE = 120
    private const val MAX_COMPONENT = 20_000
    private val NB = arrayOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
}
