package com.ghosthand.app.vision

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Board placement in frame pixels. Cell (r, c) spans x0 + c*pitch .. x0 + (c+1)*pitch. */
data class BoardGeometry(
    val x0: Float,
    val y0: Float,
    val pitch: Float,
    val n: Int,
    /** Inner edges of the board frame the lattice was fitted in. */
    val frameLeft: Int,
    val frameTop: Int,
    val frameRight: Int,
    val frameBottom: Int,
    val score: Float,
) {
    fun cellCenterX(c: Int) = x0 + (c + 0.5f) * pitch
    fun cellCenterY(r: Int) = y0 + (r + 0.5f) * pitch
    val right: Float get() = x0 + n * pitch
    val bottom: Float get() = y0 + n * pitch
}

/**
 * Finds the n x n board without magic screen fractions:
 *  1. the board frame is the pair of long straight vertical edges and the pair of
 *     long straight horizontal edges that enclose a square;
 *  2. the cell lattice (pitch, centred in the frame) is the one whose seams carry
 *     the most edge energy compared with the cell centres.
 * Measured on Woodoku Blast cover frames: frame 18..1061 x 695..1738, pitch 127.9.
 */
object BoardLocator {
    private const val EDGE_THRESHOLD = 12

    fun locate(frame: Frame, n: Int, lum: IntArray = frame.lumPlane()): BoardGeometry? {
        val w = frame.width
        val h = frame.height
        val short = minOf(w, h)
        val vRuns = verticalEdgeRuns(lum, w, h)
        val hRuns = horizontalEdgeRuns(lum, w, h)
        val minLen = short * 0.3f
        val vx = bestPair(vRuns, minLen, short * 0.35f, w.toFloat())
            ?: return locateFromSurfaceBounds(frame, n, lum)
        val xl = vx.first + 1
        val xr = vx.second + 1
        val bw = xr - xl
        val hy = bestPair(hRuns, minLen, bw * 0.97f, bw * 1.03f)
            ?: return locateFromSurfaceBounds(frame, n, lum)
        val yt = hy.first + 1
        val yb = hy.second + 1
        val bh = yb - yt
        if (bw < n * 6 || bh < n * 6) return locateFromSurfaceBounds(frame, n, lum)

        val colEnergy = smooth(columnEnergy(lum, w, xl, xr, yt, yb))
        val rowEnergy = smooth(rowEnergy(lum, w, xl, xr, yt, yb))
        val side = minOf(bw, bh).toFloat()
        var best: Triple<Float, Float, Float>? = null // score, pitch, unused
        var p = side / n * 0.90f
        while (p <= side / n * 1.0001f) {
            val ox = (bw - n * p) / 2f
            val oy = (bh - n * p) / 2f
            val s = latticeScore(colEnergy, ox, p, n) + latticeScore(rowEnergy, oy, p, n)
            if (best == null || s > best.first) best = Triple(s, p, 0f)
            p += 0.1f
        }
        var (score, pitch, _) = best ?: return null
        var ox = (bw - n * pitch) / 2f
        var oy = (bh - n * pitch) / 2f
        // Joint refinement: pitch +-1.5 px, offsets +-4 px. Frames with thick or
        // asymmetric borders are not exactly centred on the lattice.
        val p0 = pitch
        var pp = p0 - 1.5f
        while (pp <= p0 + 1.5f) {
            val cx = (bw - n * pp) / 2f
            val cy = (bh - n * pp) / 2f
            var bx = Float.NEGATIVE_INFINITY; var bxo = cx
            var by = Float.NEGATIVE_INFINITY; var byo = cy
            var d = -4f
            while (d <= 4f) {
                val sx = latticeScore(colEnergy, cx + d, pp, n)
                if (sx > bx) { bx = sx; bxo = cx + d }
                val sy = latticeScore(rowEnergy, cy + d, pp, n)
                if (sy > by) { by = sy; byo = cy + d }
                d += 0.25f
            }
            if (bx + by > score) { score = bx + by; pitch = pp; ox = bxo; oy = byo }
            pp += 0.05f
        }
        if (score <= 0f) return null
        return BoardGeometry(
            x0 = xl + ox,
            y0 = yt + oy,
            pitch = pitch,
            n = n,
            frameLeft = xl, frameTop = yt, frameRight = xr, frameBottom = yb,
            score = score,
        )
    }

    /**
     * Some Woodoku levels draw flowers and vines over the board frame. Those decorations break
     * the long, continuous edge runs used by the primary locator even though the 8x8 dark-blue
     * board surface and its cell lattice are still clearly visible. In that case, find the square
     * board surface by its dark-blue cell pixels, then fit the same seam-vs-centre lattice score.
     *
     * This is deliberately a fallback: it is accepted only for a square, sufficiently large
     * blue surface with a positive lattice score. It does not classify individual cells as
     * occupied; BoardCellReader remains responsible for that.
     */
    private fun locateFromSurfaceBounds(frame: Frame, n: Int, lum: IntArray): BoardGeometry? {
        val surface = darkBoardSurfaceBounds(frame) ?: return null
        val xl = surface.left
        val yt = surface.top
        val xr = surface.right
        val yb = surface.bottom
        val bw = xr - xl
        val bh = yb - yt
        if (bw < n * 6 || bh < n * 6) return null
        if ((bw.toFloat() / bh) !in 0.85f..1.15f) return null

        val colEnergy = smooth(columnEnergy(lum, frame.width, xl, xr, yt, yb))
        val rowEnergy = smooth(rowEnergy(lum, frame.width, xl, xr, yt, yb))
        val side = minOf(bw, bh).toFloat()
        var bestScore = Float.NEGATIVE_INFINITY
        var bestPitch = side / n
        var p = side / n * 0.90f
        while (p <= side / n * 1.0001f) {
            val ox = (bw - n * p) / 2f
            val oy = (bh - n * p) / 2f
            val score = latticeScore(colEnergy, ox, p, n) +
                latticeScore(rowEnergy, oy, p, n)
            if (score > bestScore) {
                bestScore = score
                bestPitch = p
            }
            p += 0.1f
        }

        var pitch = bestPitch
        var ox = (bw - n * pitch) / 2f
        var oy = (bh - n * pitch) / 2f
        var pp = bestPitch - 1.5f
        while (pp <= bestPitch + 1.5f) {
            val cx = (bw - n * pp) / 2f
            val cy = (bh - n * pp) / 2f
            var bx = Float.NEGATIVE_INFINITY
            var bxo = cx
            var by = Float.NEGATIVE_INFINITY
            var byo = cy
            var d = -4f
            while (d <= 4f) {
                val sx = latticeScore(colEnergy, cx + d, pp, n)
                if (sx > bx) { bx = sx; bxo = cx + d }
                val sy = latticeScore(rowEnergy, cy + d, pp, n)
                if (sy > by) { by = sy; byo = cy + d }
                d += 0.25f
            }
            if (bx + by > bestScore) {
                bestScore = bx + by
                pitch = pp
                ox = bxo
                oy = byo
            }
            pp += 0.05f
        }
        if (bestScore <= 0f) return null
        return BoardGeometry(
            x0 = xl + ox,
            y0 = yt + oy,
            pitch = pitch,
            n = n,
            frameLeft = xl,
            frameTop = yt,
            frameRight = xr,
            frameBottom = yb,
            score = bestScore,
        )
    }

    private data class SurfaceBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

    /**
     * Row/column density of the board's dark-blue surface survives small flower/vine overlays.
     * Bounds use exclusive right/bottom coordinates, like BoardGeometry's frame metadata.
     */
    private fun darkBoardSurfaceBounds(frame: Frame): SurfaceBounds? {
        val w = frame.width
        val h = frame.height
        val rowCounts = IntArray(h)
        val colCounts = IntArray(w)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val px = frame.argb[row + x]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                // Navy board surface; exclude purple background, bright blocks, wooden crates,
                // and most green/pink flower decorations.
                if (r < 72 && g < 82 && b in 35..150 && b - r >= 18) {
                    rowCounts[y]++
                    colCounts[x]++
                }
            }
        }
        val threshold = (minOf(w, h) * 0.18f).toInt().coerceAtLeast(24)
        val horizontal = longestDenseRun(rowCounts, threshold) ?: return null
        val vertical = longestDenseRun(colCounts, threshold) ?: return null
        return SurfaceBounds(
            left = vertical.first,
            top = horizontal.first,
            right = vertical.last + 1,
            bottom = horizontal.last + 1,
        )
    }

    /** Longest density run; tolerate up to two missing rows/columns from overlays. */
    private fun longestDenseRun(counts: IntArray, threshold: Int): IntRange? {
        var start = -1
        var last = -1
        var best: IntRange? = null
        fun save() {
            if (start >= 0 && (best == null || last - start > best!!.last - best!!.first)) {
                best = start..last
            }
        }
        for (i in counts.indices) {
            if (counts[i] >= threshold) {
                if (start < 0) start = i
                last = i
            } else if (start >= 0 && i - last > 3) {
                save()
                start = -1
                last = -1
            }
        }
        save()
        return best
    }

    /**
     * Cheap per-frame check that a cached geometry still matches: the frame edges
     * must still be long straight edges at the same place.
     */
    fun stillMatches(frame: Frame, g: BoardGeometry, lum: IntArray = frame.lumPlane()): Boolean {
        val w = frame.width
        if (g.frameRight >= w - 1 || g.frameBottom >= frame.height - 1) return false
        val need = (g.frameBottom - g.frameTop) * 0.5f
        fun colRun(x: Int): Int {
            var best = 0; var cur = 0
            for (y in g.frameTop until g.frameBottom) {
                val d = abs(lum[y * w + x + 1] - lum[y * w + x - 1])
                cur = if (d > EDGE_THRESHOLD) cur + 1 else 0
                if (cur > best) best = cur
            }
            return best
        }
        fun rowRun(y: Int): Int {
            var best = 0; var cur = 0
            for (x in g.frameLeft until g.frameRight) {
                val d = abs(lum[(y + 1) * w + x] - lum[(y - 1) * w + x])
                cur = if (d > EDGE_THRESHOLD) cur + 1 else 0
                if (cur > best) best = cur
            }
            return best
        }
        fun anyNear(c: Int, f: (Int) -> Int) = (-2..2).any { f(c + it) >= need }
        val strongFrameEdges =
            anyNear(g.frameLeft - 1) { colRun(it.coerceIn(1, w - 2)) } &&
                anyNear(g.frameRight - 1) { colRun(it.coerceIn(1, w - 2)) } &&
                anyNear(g.frameTop - 1) { rowRun(it.coerceIn(1, frame.height - 2)) } &&
                anyNear(g.frameBottom - 1) { rowRun(it.coerceIn(1, frame.height - 2)) }
        if (strongFrameEdges) return true

        // Decorative vines/flowers can cover most of the board's outside frame. Keep a cached
        // fallback-detected geometry only while the same dark-blue board surface is still present.
        val surface = darkBoardSurfaceBounds(frame) ?: return false
        return abs(surface.left - g.frameLeft) <= 4 &&
            abs(surface.top - g.frameTop) <= 4 &&
            abs(surface.right - g.frameRight) <= 4 &&
            abs(surface.bottom - g.frameBottom) <= 4
    }

    /** Longest run of strong horizontal gradient per column; index x means edge at x+1. */
    internal fun verticalEdgeRuns(lum: IntArray, w: Int, h: Int): IntArray {
        val best = IntArray(w)
        val cur = IntArray(w)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w - 2) {
                if (abs(lum[row + x + 2] - lum[row + x]) > EDGE_THRESHOLD) {
                    val c = cur[x] + 1
                    cur[x] = c
                    if (c > best[x]) best[x] = c
                } else cur[x] = 0
            }
        }
        return best
    }

    internal fun horizontalEdgeRuns(lum: IntArray, w: Int, h: Int): IntArray {
        val best = IntArray(h)
        for (y in 0 until h - 2) {
            var cur = 0
            var b = 0
            val a = y * w
            val c = (y + 2) * w
            for (x in 0 until w) {
                if (abs(lum[c + x] - lum[a + x]) > EDGE_THRESHOLD) {
                    cur++
                    if (cur > b) b = cur
                } else cur = 0
            }
            best[y] = b
        }
        return best
    }

    private fun bestPair(runs: IntArray, minLen: Float, lo: Float, hi: Float): Pair<Int, Int>? {
        val idx = runs.indices.filter { runs[it] >= minLen }
        var best: Pair<Int, Int>? = null
        var bestScore = Float.NEGATIVE_INFINITY
        for (i in idx) for (j in idx) {
            val d = j - i
            if (d < lo || d > hi) continue
            val s = minOf(runs[i], runs[j]) + d * 0.01f
            if (s > bestScore) { bestScore = s; best = i to j }
        }
        return best
    }

    private fun columnEnergy(lum: IntArray, w: Int, xl: Int, xr: Int, yt: Int, yb: Int): FloatArray {
        val out = FloatArray(maxOf(1, xr - xl - 1))
        for (y in yt until yb) {
            val row = y * w
            for (i in out.indices) out[i] += abs(lum[row + xl + i + 1] - lum[row + xl + i]).toFloat()
        }
        return out
    }

    private fun rowEnergy(lum: IntArray, w: Int, xl: Int, xr: Int, yt: Int, yb: Int): FloatArray {
        val out = FloatArray(maxOf(1, yb - yt - 1))
        for (i in out.indices) {
            val a = (yt + i) * w
            val b = (yt + i + 1) * w
            var s = 0f
            for (x in xl until xr) s += abs(lum[b + x] - lum[a + x])
            out[i] = s
        }
        return out
    }

    private fun smooth(p: FloatArray): FloatArray {
        val k = floatArrayOf(1f, 2f, 3f, 2f, 1f)
        val out = FloatArray(p.size)
        for (i in p.indices) {
            var s = 0f
            for (j in -2..2) {
                val t = i + j
                if (t in p.indices) s += p[t] * k[j + 2]
            }
            out[i] = s / 9f
        }
        return out
    }

    private fun interp(p: FloatArray, x: Float): Float {
        if (x <= 0f) return p[0]
        if (x >= p.size - 1) return p[p.size - 1]
        val i = x.toInt()
        val f = x - i
        return p[i] * (1 - f) + p[i + 1] * f
    }

    internal fun latticeScore(p: FloatArray, off: Float, pitch: Float, n: Int): Float {
        val seams = FloatArray(n + 1) { interp(p, off + it * pitch) }
        var centres = 0f
        for (i in 0 until n) centres += interp(p, off + (i + 0.5f) * pitch)
        centres /= n
        if (n < 2) return seams.average().toFloat() - centres
        var mean = 0f
        for (i in 1 until n) mean += seams[i]
        mean /= (n - 1)
        var v = 0f
        for (i in 1 until n) v += (seams[i] - mean) * (seams[i] - mean)
        val sd = sqrt(v / (n - 1))
        return mean - centres + 0.25f * (seams[0] + seams[n]) / 2f - 0.5f * sd
    }

    fun describe(g: BoardGeometry) =
        "x0=${g.x0.roundToInt()} y0=${g.y0.roundToInt()} pitch=${"%.1f".format(g.pitch)} n=${g.n}"
}
