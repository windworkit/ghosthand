package com.ghosthand.app.vision

import com.ghosthand.app.solver.PfTrack
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Pixels of one captured frame. */
class PfImage(val argb: IntArray, val w: Int, val h: Int) {
    fun at(x: Float, y: Float) = argb[y.toInt().coerceIn(0, h - 1) * w + x.toInt().coerceIn(0, w - 1)]
    fun at(x: Int, y: Int) = argb[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]
}

/**
 * Where the game sits on this display. The five waiting slots are the ruler: [pitch] is their
 * spacing, and every other part of the screen is a fixed multiple of it away from [slotY].
 */
data class PfLayout(val cx: Float, val slotY: Float, val pitch: Float, val floor: Int, val score: Int) {
    val u get() = pitch / 149.6f
    fun slotX(i: Int) = cx + (i - 2) * pitch
    val boardLeft get() = cx - 318 * u
    val boardRight get() = cx + 318 * u
    val boardTop get() = slotY - 1000 * u
    val boardBottom get() = slotY - 305 * u
}

/** Cube lattice. The lattice covers the whole inner area; empty outer lanes are harmless. */
data class PfGrid(val x0: Float, val y0: Float, val cw: Float, val ch: Float, val cols: Int, val rows: Int, val score: Float) {
    fun x(c: Int) = x0 + (c + .5f) * cw
    fun y(r: Int) = y0 + (r + .5f) * ch
}

data class PfSeenPig(
    val x: Float, val y: Float, val rgb: Int,
    /** 0 is the front (tappable) row. */
    val row: Int,
    val hidden: Boolean,
    val linkRight: Boolean = false, val linkDownLeft: Boolean = false, val linkDownRight: Boolean = false,
    /** Tied to the pig two rows further back in the next column. */
    val linkFarLeft: Boolean = false, val linkFarRight: Boolean = false,
    /** Tied to a pig three or more rows further back, which stands out of sight. */
    val linkDeep: Boolean = false,
)

data class PfScene(val layout: PfLayout, val slots: List<PfSeenPig?>, val columns: List<List<PfSeenPig>>)

internal object PfColor {
    fun r(c: Int) = c shr 16 and 255
    fun g(c: Int) = c shr 8 and 255
    fun b(c: Int) = c and 255
    fun lum(c: Int) = (r(c) * 3 + g(c) * 6 + b(c)) / 10
    fun chroma(c: Int) = maxOf(r(c), g(c), b(c)) - minOf(r(c), g(c), b(c))
    fun gap(a: Int, b: Int) = maxOf(abs(r(a) - r(b)), abs(g(a) - g(b)), abs(b(a) - b(b)))
    fun median(px: IntArray, n: Int = px.size): Int {
        fun ch(shift: Int): Int { val v = IntArray(n) { px[it] shr shift and 255 }; v.sort(); return v[n / 2] }
        return ch(16) shl 16 or (ch(8) shl 8) or ch(0)
    }

    fun lab(c: Int): FloatArray {
        fun lin(v: Int): Float { val s = v / 255f; return if (s <= .04045f) s / 12.92f else Math.pow(((s + .055f) / 1.055f).toDouble(), 2.4).toFloat() }
        val r = lin(r(c)); val g = lin(g(c)); val b = lin(b(c))
        fun f(t: Float) = if (t > .008856f) cbrt(t) else 7.787f * t + 16f / 116f
        val x = f((.4124f * r + .3576f * g + .1805f * b) / .9505f)
        val y = f(.2126f * r + .7152f * g + .0722f * b)
        val z = f((.0193f * r + .1192f * g + .9505f * b) / 1.089f)
        return floatArrayOf(116 * y - 16, 500 * (x - y), 200 * (y - z))
    }

    /** [face] may be the shaded side of a cube with this [top]. Light blue turns a good deal bluer there. */
    fun sideOf(top: Int, face: Int): Boolean {
        val far = distance(top, face)
        if (far < 30f) return true
        val darker = r(face) <= r(top) + 4 && g(face) <= g(top) + 4 && b(face) <= b(top) + 4
        return far < 45f && darker && chroma(top) >= 150 && chroma(face) >= 150 && g(top) > 200 && g(face) > 150 && b(face) > g(face) && b(top) >= g(top)
    }

    /** Hue matters most; shading moves lightness, and saturation with it. */
    fun distance(a: Int, b: Int): Float {
        val p = lab(a); val q = lab(b)
        val ca = sqrt(p[1] * p[1] + p[2] * p[2]); val cb = sqrt(q[1] * q[1] + q[2] * q[2])
        val dl = (p[0] - q[0]) * .55f; val dc = (ca - cb) * .85f
        val da = p[1] - q[1]; val db = p[2] - q[2]
        val dh2 = max(0f, da * da + db * db - (ca - cb) * (ca - cb))
        // Tints are mostly noise in near-black shades.
        val k = (max(p[0], q[0]) / 42f).coerceIn(.35f, 1f)
        // Pale ice and white cubes differ by little else than a tint.
        val pale = p[0] > 60 && q[0] > 60 && min(chroma(a), chroma(b)) < 28 && max(chroma(a), chroma(b)) > 52
        return sqrt(dl * dl + (dc * dc + dh2 * 1.6f) * k * k) + if (pale) 14f else 0f
    }
}

/** One pig on the belt: its step along the track and its rough colour. */
class PfRider(val pos: Int, val rgb: Int)

/** [seen] marks the steps of the belt that are not hidden by the pipe. */
class PfBelt(val riders: List<PfRider>, val seen: BooleanArray)

class PixelFlowReader {
    private var layout: PfLayout? = null

    // ---- layout -------------------------------------------------------------------------------

    /**
     * [opening]: no level runs yet. A board that still fades in can be measured a little too narrow, so it
     * is measured anew on every picture until the level starts.
     */
    fun findLayout(im: PfImage, opening: Boolean = false): PfLayout? {
        val old = layout
        if (opening && old != null) {
            layout = null
            val fresh = findLayout(im)
            if (fresh != null && fresh.score >= old.score) return fresh
            layout = old
        }
        layout?.let { l ->
            // A known board only has to still be there: pigs may cover most of the rail and some slots.
            // A dialog dims the floor, which gives it away.
            // Five parked pigs hide the slots' middles, but never the strip below their feet.
            // Full slots glow red all round, so the floor above them counts as well.
            if (l.cx == im.w / 2f && rail(im, l) >= 2 && (FEET.any { d ->
                    slotScore(im, l.slotY + d * l.pitch, l.pitch)?.let { it.first >= 24 && PfColor.gap(it.second, l.floor) < 10 } == true
                } || (-1..5).count { PfColor.gap(im.at(l.cx + it * .5f * l.pitch, l.slotY - l.pitch), l.floor) < 10 } >= 6)) return l
        }
        val ties = ArrayList<PfLayout>()
        var best = 0
        val dy = max(1, im.h / 660)
        // Below the slots at least the front pigs must have room.
        for (y in im.h * 2 / 5 until im.h * 17 / 20 step dy) for (k in 130..200 step 2) {
            val p = im.w * k / 1000f
            val (s, f) = slotScore(im, y.toFloat(), p) ?: continue
            if (s > best) { best = s; ties.clear() }
            if (s == best) ties += PfLayout(im.w / 2f, y.toFloat(), p, f, s)
        }
        if (best < 30) return null
        // Pigs in the slots split the matching rows into bands; use the pitch, then measure height.
        val pitch = ties.map { it.pitch }.sorted()[ties.size / 2]
        val sample = ties.minBy { abs(it.pitch - pitch) }
        val centre = slotCentre(im, sample) ?: return null
        // Full slots glow red, on the floor between them too. Taken for the floor's own colour, a faint glow
        // would turn the shaded floor around the picture into cubes, and stay when the glow is gone.
        val floor = old?.floor?.takeIf { !opening && glows(sample.floor, it) } ?: sample.floor
        val l = PfLayout(im.w / 2f, centre, pitch, floor, best)
        if (!railBright(im, l)) return null
        layout = l
        return l
    }

    /** True when [seen] is [floor] with some of the slots' red glow on it. */
    private fun glows(seen: Int, floor: Int) = PfColor.r(seen) > PfColor.r(floor) &&
        PfColor.g(floor) - PfColor.g(seen) in -2..16 && PfColor.b(floor) - PfColor.b(seen) in -2..16

    private fun slotScore(im: PfImage, y: Float, p: Float): Pair<Int, Int>? {
        val cx = im.w / 2f
        val gaps = IntArray(4) { im.at(cx + (it - 1.5f) * p, y) }
        val f = PfColor.median(gaps)
        if (gaps.any { PfColor.gap(it, f) > 12 } || PfColor.chroma(f) > 90) return null
        val fl = PfColor.lum(f)
        var s = 0
        for (i in -2..2) {
            val x = cx + i * p
            for (d in INSIDE) if (fl - PfColor.lum(im.at(x + d * p, y)) in 5..45) s++
            for (d in OUTSIDE) if (PfColor.gap(im.at(x + d * p, y), f) < 9) s++
        }
        return s to f
    }

    /** Vertical middle of the slots, from their side margins, which parked pigs leave uncovered. */
    private fun slotCentre(im: PfImage, l: PfLayout): Float? {
        val fl = PfColor.lum(l.floor)
        val mids = ArrayList<Float>(); val ends = ArrayList<Float>()
        for (i in 0..4) for (side in listOf(-.385f, .385f)) {
            val x = l.slotX(i) + side * l.pitch
            fun dark(y: Float) = fl - PfColor.lum(im.at(x, y)) in 5..45
            if (!dark(l.slotY)) continue
            var a = l.slotY; var b = l.slotY
            while (dark(a - 1) && l.slotY - a < l.pitch) a--
            while (dark(b + 1) && b - l.slotY < l.pitch) b++
            if (b - a in l.pitch * .5f..l.pitch * .95f) mids += (a + b) / 2
            ends += b
        }
        // Pigs in most of the slots: only the lower ends show.
        if (mids.size < 3 && ends.size >= 8) return ends.sorted().let { e -> if (e[e.size - 2] - e[1] < l.pitch * .04f) e[e.size / 2] - l.pitch * FOOT else null }
        if (mids.size < 3) return null
        mids.sort()
        return mids[mids.size / 2]
    }

    /** The belt's lower edge has a near-white highlight. A dimmed board (dialog on top) has not. */
    private fun railBright(im: PfImage, l: PfLayout) = rail(im, l) >= 11

    private fun rail(im: PfImage, l: PfLayout): Int {
        var hit = 0
        for (i in -8..8) {
            val x = l.cx + i * 28 * l.u
            var top = 0
            var y = l.slotY - 215 * l.u
            while (y < l.slotY - 165 * l.u) { top = max(top, PfColor.lum(im.at(x, y))); y++ }
            if (top > 205) hit++
        }
        return hit
    }

    // ---- belt ---------------------------------------------------------------------------------

    /** Middle of the belt at each step of [track], measured from real screenshots. */
    internal fun beltPath(l: PfLayout, g: PfGrid, track: PfTrack): Array<FloatArray> {
        val u = l.u; val k = track.corner
        val left = l.cx - 365 * u; val right = l.cx + 368 * u; val low = l.slotY - 246 * u; val high = l.slotY - 1066 * u
        val gx1 = g.x0 + g.cols * g.cw; val gy1 = g.y0 + g.rows * g.ch
        val out = ArrayList<FloatArray>(track.length)
        fun corner(x0: Float, y0: Float, x1: Float, y1: Float) { for (i in 1..k) { val t = i / (k + 1f); out += floatArrayOf(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t) } }
        for (c in 0 until g.cols) out += floatArrayOf(g.x(c), low)
        corner(gx1, low, right, gy1)
        for (r in g.rows - 1 downTo 0) out += floatArrayOf(right, g.y(r))
        corner(right, g.y0, gx1, high)
        for (c in g.cols - 1 downTo 0) out += floatArrayOf(g.x(c), high)
        corner(g.x0, high, left, g.y0)
        for (r in 0 until g.rows) out += floatArrayOf(left, g.y(r))
        corner(left, gy1, g.x0, low)
        return out.toTypedArray()
    }

    /** Pigs riding the belt, seen as breaks in its even colour. Null when the belt cannot be made out. */
    fun readBelt(im: PfImage, l: PfLayout, g: PfGrid, track: PfTrack): PfBelt? {
        val u = l.u; val path = beltPath(l, g, track); val n = path.size
        // The entrance pipe and the exit stripes hide the belt at the lower left.
        val seen = BooleanArray(n) { val (x, y) = path[it]; !(x < l.cx - 290 * u && y > l.slotY - 450 * u) }
        val shades = path.indices.filter { seen[it] }.map { im.at(path[it][0], path[it][1]) }.toIntArray()
        if (shades.size < 20) return null
        val belt = PfColor.median(shades)
        if (PfColor.gap(belt, BELT) > 45) return null
        val on = BooleanArray(n) { i ->
            if (!seen[i]) return@BooleanArray false
            val a = path[maxOf(0, i - 1)]; val b = path[minOf(n - 1, i + 1)]
            val dx = b[0] - a[0]; val dy = b[1] - a[1]; val len = sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
            (-1..1).count { d -> PfColor.gap(im.at(path[i][0] - dy / len * d * 13 * u, path[i][1] + dx / len * d * 13 * u), belt) > 38 } >= 2
        }
        if (on.count { it } > seen.count { it } * 7 / 10) return null
        val riders = ArrayList<PfRider>()
        var i = 0
        while (i < n) {
            if (!on[i]) { i++; continue }
            var e = i
            while (e + 1 < n && (on[e + 1] || e + 2 < n && on[e + 2])) e++
            var long = 0f
            for (j in i until e) long += sqrt((path[j + 1][0] - path[j][0]).let { it * it } + (path[j + 1][1] - path[j][1]).let { it * it })
            long += g.cw
            if (long > 45 * u) {
                val pigs = max(1, (long / (112 * u)).roundToInt())
                for (k in 0 until pigs) { val at = i + ((e - i) * (2 * k + 1)) / (2 * pigs); riders += PfRider(at, body(im, path[at][0], path[at][1], u, belt)) }
            }
            i = e + 1
        }
        return PfBelt(riders, seen)
    }

    private fun body(im: PfImage, x: Float, y: Float, u: Float, belt: Int): Int {
        val buf = IntArray(169); var n = 0
        for (i in -6..6) for (j in -6..6) {
            val c = im.at(x + i * 6 * u, y + j * 6 * u)
            if (PfColor.lum(c) > 40 && PfColor.gap(c, belt) > 25) buf[n++] = c
        }
        return if (n == 0) 0 else PfColor.median(buf, n) and 0xffffff
    }

    // ---- cube lattice -------------------------------------------------------------------------

    fun findGrid(im: PfImage, l: PfLayout): PfGrid? {
        val x0 = l.boardLeft.roundToInt(); val x1 = l.boardRight.roundToInt()
        val y0 = l.boardTop.roundToInt().coerceAtLeast(0); val y1 = l.boardBottom.roundToInt()
        val w = x1 - x0; val h = y1 - y0
        val lum = Array(h) { y -> IntArray(w) { x -> PfColor.lum(im.at(x0 + x, y0 + y)) } }
        val r = max(1, (2 * l.u).roundToInt())
        val gx = FloatArray(w); val gy = FloatArray(h)
        for (x in 2 * r until w - 2 * r) {
            var s = 0
            for (y in 0 until h) s += ((lum[y][x - 2 * r] + lum[y][x + 2 * r]) / 2 - lum[y][x]).coerceIn(-30, 30)
            gx[x] = s.toFloat() / h
        }
        for (y in 2 * r until h - 2 * r) {
            var s = 0
            for (x in 0 until w) s += ((lum[y - 2 * r][x] + lum[y + 2 * r][x]) / 2 - lum[y][x]).coerceIn(-30, 30)
            gy[y] = s.toFloat() / w
        }
        return lattice(im, l, gx, gy, x0, x1, y0, y1) ?: run {
            // Little of the picture left: measure the seams against the part that is still there.
            fun busy(n: Int, m: Int, at: (Int, Int) -> Int) = (0 until n).count { i -> (0 until m step 3).count { j -> PfColor.gap(at(i, j), l.floor) >= 24 } * 3 > m / 25 }
            val rows = busy(h, w) { y, x -> im.at(x0 + x, y0 + y) }; val cols = busy(w, h) { x, y -> im.at(x0 + x, y0 + y) }
            if (rows < h / 12 || cols < w / 12 || rows > h * 3 / 4 && cols > w * 3 / 4) return null
            for (i in gx.indices) gx[i] *= h.toFloat() / rows
            for (i in gy.indices) gy[i] *= w.toFloat() / cols
            val whole = lattice(im, l, gx, gy, x0, x1, y0, y1)
            if (rows > h / 4 && cols > w / 4) whole else remnant(im, l, gx, x0, x1, y0, y1) ?: whole
        }
    }

    /** The lattice behind the last few cubes: their outline runs along its lines. */
    private fun remnant(im: PfImage, l: PfLayout, gx: FloatArray, x0: Int, x1: Int, y0: Int, y1: Int): PfGrid? {
        val w = x1 - x0; val h = y1 - y0
        val on = Array(h) { y -> BooleanArray(w) { x -> PfColor.gap(im.at(x0 + x, y0 + y), l.floor) >= 24 } }
        val ex = FloatArray(w); val ey = FloatArray(h)
        for (y in 1 until h) for (x in 1 until w) { if (on[y][x] != on[y][x - 1]) ex[x]++; if (on[y][x] && !on[y - 1][x]) ey[y]++ }
        val cw = comb(gx, 11f * l.u, 62f * l.u, .004f, null)?.first ?: return null
        fun phase(e: FloatArray, p: Float): Float {
            var best = 0f; var top = -1f
            var off = 0f
            while (off < p) {
                var s = 0f; var x = off
                while (x < e.size) { val i = x.roundToInt(); for (d in -1..1) s += e.getOrElse(i + d) { 0f } * (if (d == 0) 1.2f else 1f); x += p }
                if (s > top) { top = s; best = off }
                off += .5f
            }
            return best
        }
        // Only top edges count: the front of a cube reaches far below its own row.
        val ch = cw * .94f
        val fx = x0 + phase(ex, cw); val fy = y0 + phase(ey, ch)
        val cols = ((x1 - fx) / cw).toInt(); val rows = ((y1 - fy) / ch).toInt()
        return if (cols !in 6..64 || rows !in 6..64) null else PfGrid(fx, fy, cw, ch, cols, rows, 0f)
    }

    private fun lattice(im: PfImage, l: PfLayout, gx: FloatArray, gy: FloatArray, x0: Int, x1: Int, y0: Int, y1: Int): PfGrid? {
        val sx = comb(gx, 11f * l.u, 62f * l.u, .004f, null)?.let { settle(gx, it) } ?: return null
        // The camera tilt squeezes rows to about 0.94 of the column width.
        val sy = comb(gy, sx.first * .912f, sx.first * .952f, .002f, sx.first)?.let { settle(gy, it) } ?: return null
        fun grid(cw: Float, offX: Float, ch: Float, offY: Float): PfGrid? {
            val firstX = x0 + offX % cw; val firstY = y0 + offY % ch
            val cols = ((x1 - firstX) / cw).toInt(); val rows = ((y1 - firstY) / ch).toInt()
            return if (cols !in 6..64 || rows !in 6..64) null else PfGrid(firstX, firstY, cw, ch, cols, rows, sx.third)
        }
        // Where big blocks cover much of the picture, their spacing wins over that of the cubes.
        for (n in 4 downTo 2) {
            if (sx.first / n < 11f * l.u) continue
            val g = grid(sx.first / n, sx.second, sy.first / n, sy.second) ?: continue
            if (!finer(im, l, x0 + sx.second % sx.first, y0 + sy.second % sy.first, sx.first, sy.first, n)) continue
            return g
        }
        return grid(sx.first, sx.second, sy.first, sy.second)
    }

    /** True when part of the picture has seams that cut the cells of a coarse lattice into [n] x [n]. */
    private fun finer(im: PfImage, l: PfLayout, x0: Float, y0: Float, bigW: Float, bigH: Float, n: Int): Boolean {
        fun solid(x: Float, y: Float) = PfColor.gap(im.at(x, y), l.floor) >= 13
        val cw = bigW / n; val ch = bigH / n
        var v = 0; var vAll = 0; var h = 0; var hAll = 0
        // Whole coarse cells, so that a printed digit is not taken for a seam.
        for (r in 0 until ((l.boardBottom - y0) / bigH).toInt()) for (c in 0 until ((l.boardRight - x0) / bigW).toInt()) for (k in 1 until n) {
            val ex = x0 + c * bigW + k * cw; val ey = y0 + r * bigH + k * ch
            var a = 0; var b = 0; var na = 0; var nb = 0
            for (i in 0 until n) for (j in -2..2) {
                val y = y0 + r * bigH + (i + .5f + j * .14f) * ch; val x = x0 + c * bigW + (i + .5f + j * .14f) * cw
                if (solid(ex - cw * .36f, y) && solid(ex + cw * .36f, y)) { na++; if (PfSeams.upright(im, ex, y, cw)) a++ }
                if (solid(x, ey - ch * .36f) && solid(x, ey + ch * .36f)) { nb++; if (PfSeams.level(im, x, ey, ch)) b++ }
            }
            if (na >= n * 4) { vAll++; if (a >= na * .8f) v++ }
            if (nb >= n * 4) { hAll++; if (b >= nb * .8f) h++ }
        }
        return v >= max(4f, vAll * .08f) && h >= max(4f, hAll * .08f)
    }

    // ---- hard blocks --------------------------------------------------------------------------

    private val finder = PfBlockFinder()
    private var blocksOf: PfImage? = null
    private var blocksOn: PfGrid? = null
    private var blocks = emptyList<PfBlock>()

    private fun blocks(im: PfImage, l: PfLayout, g: PfGrid): List<PfBlock> {
        if (blocksOf !== im || blocksOn != g) { blocks = finder.find(im, l, g); blocksOf = im; blocksOn = g }
        return blocks
    }

    /**
     * The solid blocks that span several cells and carry a number. [cells] is what [readCells] gave
     * for the same picture; a block with a cell that is empty there is left out.
     */
    fun readBlocks(im: PfImage, l: PfLayout, g: PfGrid, cells: IntArray): List<PfBlock> =
        blocks(im, l, g).filter { b -> (b.r until b.r + b.h).all { y -> (b.c until b.c + b.w).all { x -> cells[y * g.cols + x] != NONE } } }

    /** Moves a comb onto the very middle of the seams it found: a straight line through their peaks. */
    private fun settle(g: FloatArray, comb: Triple<Float, Float, Float>): Triple<Float, Float, Float> {
        var (p, off) = comb
        repeat(2) {
            val reach = max(1, (p * .16f).toInt())
            var n = 0f; var sk = 0f; var sx = 0f; var skk = 0f; var skx = 0f; var teeth = 0
            var k = 0
            while (off + k * p < g.size) {
                val mid = (off + k * p).roundToInt()
                var w = 0f; var at = 0f
                for (i in max(0, mid - reach)..min(g.size - 1, mid + reach)) { val v = max(0f, g[i] - 1.2f); w += v; at += v * i }
                if (w > 0f) {
                    val x = at / w; val c = min(w, 20f)
                    n += c; sk += c * k; sx += c * x; skk += c * k * k; skx += c * k * x; teeth++
                }
                k++
            }
            val d = n * skk - sk * sk
            if (teeth < 4 || d <= 0f) return comb
            val slope = (n * skx - sk * sx) / d
            if (abs(slope / p - 1) > .02f) return comb
            p = slope; off = (sx - slope * sk) / n
        }
        // Teeth are counted from the left end, so the first one may have moved past it.
        return Triple(p, ((off % p) + p) % p, comb.third)
    }

    /** Finds evenly spaced dark seams. Returns (spacing, offset, strength). */
    private fun comb(g: FloatArray, lo: Float, hi: Float, step: Float, known: Float?): Triple<Float, Float, Float>? {
        fun peak(x: Float): Float {
            val i = x.roundToInt()
            return if (i < 1 || i >= g.size - 1) 0f else maxOf(g[i - 1], g[i], g[i + 1])
        }
        val active = g.indices.filter { g[it] > 1.2f }
        if (active.size < 5) return null
        val a = active.first().toFloat() - 1; val b = active.last().toFloat() + 1
        val all = ArrayList<Triple<Float, Float, Float>>()
        var p = lo
        while (p <= hi) {
            var best = Triple(p, 0f, -1f)
            val phases = max(12, p.toInt() * 2)
            for (k in 0 until phases) {
                val off = k * p / phases
                var x = off; var n = 0; var hit = 0; var on = 0f; var mid = 0f
                while (x < g.size) {
                    if (x in a..b) {
                        val v = peak(x)
                        n++; on += min(v, 14f); if (v > 1.2f) hit++
                        mid += peak(x + p / 2).coerceIn(0f, 14f)
                    }
                    x += p
                }
                if (n < 4) continue
                val share = hit.toFloat() / n
                val s = (on - mid * .5f) / n * share * share
                if (s > best.third) best = Triple(p, off, s)
            }
            all += best
            p *= 1 + step
        }
        val top = all.maxOf { it.third }
        if (top < .8f) return null
        if (known != null) return all.maxBy { it.third }
        // Twice the true spacing scores as well as the true one, so take the finest strong comb.
        val first = all.first { it.third >= top * .72f }
        return all.filter { it.first in first.first * .97f..first.first * 1.04f }.maxBy { it.third }
    }

    /** Median colour of each cube, or [NONE] where the floor shows. */
    fun readCells(im: PfImage, l: PfLayout, g: PfGrid): IntArray {
        val out = IntArray(g.cols * g.rows) { NONE }
        val buf = IntArray(49)
        for (r in 0 until g.rows) for (c in 0 until g.cols) {
            var n = 0; var floor = 0
            for (i in -3..3) for (j in -3..3) {
                val p = im.at(g.x(c) + i * g.cw * .09f, g.y(r) + j * g.ch * .09f)
                buf[n++] = p
                if (PfColor.gap(p, l.floor) < 13) floor++
            }
            if (floor < 26) out[r * g.cols + c] = PfColor.median(buf, n) and 0xffffff
        }
        val solid = BooleanArray(out.size)
        for (b in blocks(im, l, g)) for (r in b.r until b.r + b.h) for (c in b.c until b.c + b.w) { out[r * g.cols + c] = b.rgb; solid[r * g.cols + c] = true }
        // The lowest cube of a run shows its side face, up to one row tall, with no seam above it.
        for (c in 0 until g.cols) for (r in g.rows - 1 downTo 1) {
            val here = r * g.cols + c
            if (out[here] == NONE || solid[here] || r < g.rows - 1 && out[here + g.cols] != NONE) continue
            val up = out[here - g.cols]
            if (up == NONE || PfColor.sideOf(up, out[here]) && !seam(im, g, c, r)) out[here] = NONE.takeIf { up != NONE } ?: out[here]
        }
        return out
    }

    /** True when a dark line separates row [r] from the row above it. */
    private fun seam(im: PfImage, g: PfGrid, c: Int, r: Int): Boolean {
        val edge = g.y0 + r * g.ch
        var hits = 0
        for (i in -2..2) {
            val x = g.x(c) + i * g.cw * .1f
            var low = 255
            var y = edge - g.ch * .16f
            while (y <= edge + g.ch * .16f) { low = min(low, PfColor.lum(im.at(x, y))); y += .5f }
            val a = PfColor.lum(im.at(x, edge - g.ch * .35f)); val b = PfColor.lum(im.at(x, edge + g.ch * .3f))
            if (min(a, b) - low > max(6, min(a, b) / 9)) hits++
        }
        return hits >= 3
    }

    // ---- numbers ------------------------------------------------------------------------------

    private val digits = PfDigits()

    /** Shots left in a waiting or parked pig from [readPigs]. Null when hidden, dimmed or unclear. */
    fun readAmmo(im: PfImage, l: PfLayout, p: PfSeenPig): Int? {
        // [readPigs] stops at the first place that shows enough of the number, which is a little high.
        val u = l.u
        if (p.row > 0) return if (p.hidden) null else readDimmed(im, p, u)
        return digits.find(im, p.x, p.y + 14 * u, 34 * u, 100 * u, 10 * u, 20 * u)?.value
    }

    /**
     * Pigs behind the front wear their number see-through: the body shines through both the white and
     * its outline. Undoing that with the body's own colour gives a number like any other.
     */
    private fun readDimmed(im: PfImage, p: PfSeenPig, u: Float): Int? {
        val left = (p.x - 62 * u).toInt(); val top = (p.y - 34 * u).toInt()
        val w = (124 * u).toInt(); val h = (90 * u).toInt()
        if (left < 0 || top < 0 || left + w > im.w || top + h > im.h) return null
        val br = PfColor.r(p.rgb); val bg = PfColor.g(p.rgb); val bb = PfColor.b(p.rgb)
        // A near-white body leaves no difference to see.
        if (minOf(br, bg, bb) > 190) return null
        val body = max(1, PfColor.lum(p.rgb))
        fun lift(v: Int, b: Int) = if (b > 200) 0f else (v - b) / (255f - b)
        val out = IntArray(w * h) { i ->
            val c = im.at(left + i % w, top + i / w)
            val shade = 1 - PfColor.lum(c).toFloat() / body
            val t = maxOf(lift(PfColor.r(c), br), lift(PfColor.g(c), bg), lift(PfColor.b(c), bb))
            val v = (if (shade > .08f) 120 - shade * 600 else 120 + max(0f, t) * 700).toInt().coerceIn(0, 255)
            v shl 16 or (v shl 8) or v
        }
        return digits.find(PfImage(out, w, h), p.x - left, p.y + 14 * u - top, 34 * u, 100 * u, 10 * u, 20 * u)?.value
    }

    /** Shots left in a pig on the belt. Null when it is behind something or unclear. */
    fun readAmmo(im: PfImage, l: PfLayout, g: PfGrid, track: PfTrack, rider: PfRider): Int? {
        val u = l.u; val (x, y) = beltPath(l, g, track)[rider.pos]
        val low = l.slotY - 246 * u; val high = l.slotY - 1066 * u; val left = l.cx - 365 * u; val right = l.cx + 368 * u
        // The number stands upright on every side of the belt, above the middle of the pig.
        val n = when {
            y > low - 4 * u -> digits.find(im, x + 4 * u, y - 28 * u, 29 * u, 90 * u, 24 * u, 16 * u)
            y < high + 4 * u -> digits.find(im, x - 2 * u, y - 62 * u, 29 * u, 90 * u, 46 * u, 21 * u)
            x > right - 4 * u -> digits.find(im, x + 6 * u, y - 26 * u, 29 * u, 90 * u, 10 * u, 34 * u)
            x < left + 4 * u -> digits.find(im, x - 9 * u, y - 23 * u, 29 * u, 90 * u, 10 * u, 34 * u)
            else -> digits.find(im, x, y - 40 * u, 29 * u, 90 * u, 45 * u, 34 * u)
        }
        return n?.value
    }

    /** Free places on the belt and how many it has, from the "3/5" beside its entrance. A booster adds a sixth. */
    fun readCounter(im: PfImage, l: PfLayout): Pair<Int, Int>? {
        val u = l.u
        val n = digits.find(im, l.cx - 346 * u, l.slotY - 138 * u, 34 * u, 110 * u, 24 * u, 16 * u) ?: return null
        if (n.digits.size != 3 || n.digits[1] >= 0) return null
        return (n.digits[0] to n.digits[2]).takeIf { (free, total) -> total in 5..9 && free in 0..total }
    }

    fun readFree(im: PfImage, l: PfLayout): Int? = readCounter(im, l)?.first

    /**
     * The button of the booster that adds a place to the belt, if the player owns one: its badge then has the colour
     * of the bar and a number. A green badge with a plus is the shop, and must never be pressed.
     */
    fun tray(im: PfImage, l: PfLayout): Pair<Float, Float>? {
        val u = l.pitch / 129.6f; val x = l.cx - 236 * u; val edge = l.cx - 356 * u // measured in pixels at this pitch
        fun at(px: Float, py: Float) = im.at(px, py)
        // The bar's upper edge, seen left of the first button; the button's middle is just above it.
        var y = l.slotY + 250 * u
        while (y < im.h - 60 * u && PfColor.gap(at(edge, y), l.floor) <= 60) y += u
        if (y >= im.h - 60 * u) return null
        val bar = PfColor.median(IntArray(9) { at(edge, y + (12 + it * 4) * u) })
        if (PfColor.chroma(bar) < 90 || shop(bar)) return null
        val cy = y - 10 * u
        // The white card on it, with its cross.
        val card = (-37..3).count { val c = at(x, cy + it * u); minOf(PfColor.r(c), PfColor.g(c), PfColor.b(c)) > 215 }
        if (card !in 26..40) return null
        val bx = x + 45 * u; val by = cy + 51 * u
        val ring = IntArray(24) { val t = it * Math.PI / 12; at(bx + (17 * u * cos(t)).toFloat(), by + (17 * u * sin(t)).toFloat()) }
        if (ring.any(::shop) || ring.count { PfColor.gap(it, bar) < 60 } < 14) return null
        fun white(px: Float, py: Float) = at(px, py).let { minOf(PfColor.r(it), PfColor.g(it), PfColor.b(it)) > 225 }
        // A number stands on it, tall and narrow; the arms of a plus reach out to both sides.
        val tall = (-15..15).count { j -> (-6..6).any { i -> white(bx + i * u, by + j * u) } }
        val plus = (-4..4).any { j -> (-11..11).all { i -> white(bx + i * u, by + j * u) } }
        return if (tall >= 18 && !plus) x to cy else null
    }

    private fun shop(c: Int) = PfColor.g(c) > PfColor.r(c) + 40 && PfColor.g(c) > PfColor.b(c) + 40

    // ---- pigs ---------------------------------------------------------------------------------

    /** [columnCount] keeps the layout fixed once columns start to run empty. */
    fun readPigs(im: PfImage, l: PfLayout, columnCount: Int? = null): PfScene {
        val u = l.u
        val slots = (0..4).map { i ->
            (-52..-28 step 4).firstNotNullOfOrNull { d -> pig(im, l, l.slotX(i), l.slotY + d * u, -1) }
        }
        // From the third row on they stand behind the round booster buttons.
        val behind = boosters(im, l)
        var columns = emptyList<List<PfSeenPig>>()
        for (n in if (columnCount != null) columnCount..columnCount else 1..6) {
            val cols = (0 until n).map { c ->
                val x = l.cx + (c - (n - 1) / 2f) * 150 * u
                val front = (92..150 step 4).firstNotNullOfOrNull { d -> pig(im, l, x, l.slotY + d * u, 0) }
                    ?: return@map emptyList()
                val list = arrayListOf(front)
                for (row in 1..4) {
                    val y = front.y + row * ROW * u
                    // The booster bar crosses the whole screen; behind it there is nothing to read.
                    if (y > im.h * .965f || row >= 2 && behind || PfColor.gap(im.at(l.cx - 2.35f * l.pitch, y), l.floor) > 40) break
                    val p = listOf(0, -5, 5, -10, 10).firstNotNullOfOrNull { d -> pig(im, l, x, y + d * u, row) } ?: break
                    list += p
                }
                list
            }
            if (columnCount != null || cols.count { it.isNotEmpty() } > columns.count { it.isNotEmpty() }) columns = cols
        }
        // Round booster buttons stand in front of the third row from their level on; their rims look like bars.
        val end = if (boosters(im, l)) l.slotY + 365 * u else im.h.toFloat()
        fun bar(x: Float, y: Float): Boolean {
            if (y > end) return false
            var n = 0
            for (i in -2..2) for (j in -2..2) if (PfColor.gap(im.at(x + i * 3 * u, y + j * 3 * u), l.floor) > 34) n++
            return n >= 17
        }
        // A pig's place is found up to 16 units above its true middle. Two points far enough apart tell
        // this slant from the other one, which crosses at the same spot.
        fun slanted(p: PfSeenPig, side: Int) = (0..24 step 6).any { down ->
            listOf(-11, 11).all { bar(p.x + side * (75 + it) * u, p.y + (75 + it + down) * u) }
        }
        // A steep bar passes the gap beside the pig behind this one, where a level one would lie as well.
        fun steep(p: PfSeenPig, side: Int) = (0..24 step 6).any { down ->
            listOf(-10, 10).all { bar(p.x + side * (75 + it) * u, p.y + (ROW + it * 2 * ROW / 150 + down) * u) }
        }
        fun level(p: PfSeenPig) = listOf(0, 12, 24).any { d -> listOf(-12, 12).all { bar(p.x + (75 + it) * u, p.y + d * u) } }
        // An even steeper one runs down across the pig behind: an unbroken strip in one colour, with other
        // colours on both sides. On 88 real screens chains reach .81 and more, anything else .69 at most.
        fun deep(p: PfSeenPig, side: Int) = (3..8).any { k -> (0..24 step 8).any { down ->
            val y0 = l.slotY + (106 + down) * u
            val ys = (84 until minOf(236, k * ROW / 2 - 12) step 6).filter { y0 + it * u < end }
            if (ys.size < 12) return@any false
            fun x(y: Int) = p.x + side * y * 150f / (k * ROW) * u
            val strip = IntArray(ys.size) { im.at(x(ys[it]), y0 + ys[it] * u) }
            val c = PfColor.median(strip)
            if (PfColor.gap(c, p.rgb) > 60) return@any false
            fun other(dx: Int) = ys.count { PfColor.gap(im.at(x(it) + dx * u, y0 + it * u), c) > 40 }
            minOf(strip.count { PfColor.gap(it, c) < 34 }, other(-24), other(24)) > ys.size * .79f
        } }
        val linked = columns.mapIndexed { c, list ->
            list.map { p ->
                p.copy(
                    linkRight = c < columns.size - 1 && level(p),
                    linkFarRight = c < columns.size - 1 && steep(p, 1), linkFarLeft = c > 0 && steep(p, -1),
                    linkDeep = list.first() === p && (c < columns.size - 1 && deep(p, 1) || c > 0 && deep(p, -1)),
                    linkDownRight = c < columns.size - 1 && slanted(p, 1),
                    linkDownLeft = c > 0 && slanted(p, -1))
            }
        }
        // Full slots glow red, and the glow fills the gaps between them. A bar is a strip in another colour.
        fun glow(x: Float, y: Float): Boolean {
            val c = im.at(x, y); val f = l.floor
            val t = (PfColor.r(c) - PfColor.r(f)) / (PfColor.r(GLOW) - PfColor.r(f)).toFloat()
            fun mix(ch: (Int) -> Int) = abs(ch(c) - (ch(f) + t * (ch(GLOW) - ch(f)))) < 14
            return t > .05f && mix(PfColor::g) && mix(PfColor::b)
        }
        val parked = slots.mapIndexed { i, p ->
            p?.copy(linkRight = i < 4 && listOf(0, 10).any { bar(p.x + 75 * u, p.y + it * u) && !glow(p.x + 75 * u, p.y + it * u) })
        }
        return PfScene(l, parked, linked)
    }

    private fun boosters(im: PfImage, l: PfLayout) = PfColor.gap(im.at(im.w * .006f, im.h * .985f), l.floor) > 40

    /** A pig carries a white number with a black outline on its back. */
    private fun pig(im: PfImage, l: PfLayout, x: Float, y: Float, row: Int): PfSeenPig? {
        val u = l.u
        var white = 0; var black = 0
        for (i in -12..12) for (j in -5..5) {
            val c = im.at(x + i * 3 * u, y + j * 3 * u)
            if (PfColor.chroma(c) < 40) {
                val v = PfColor.lum(c)
                if (v > 205) white++
                if (v < 34) black++
            }
        }
        if (row <= 0 && (white < 14 || black < 22)) return null
        val buf = IntArray(60); var n = 0
        for (i in -4..5) for (j in 0..2) buf[n++] = im.at(x + i * 6 * u, y + (36 + j * 5) * u)
        for (i in 0..4) for (j in 0..2) {
            buf[n++] = im.at(x - (38 - i) * u, y + (4 + j * 8) * u)
            buf[n++] = im.at(x + (38 - i) * u, y + (4 + j * 8) * u)
        }
        val body = PfColor.median(buf, n) and 0xffffff
        if (PfColor.gap(body, l.floor) < 14) return null
        // Rows behind the front are dimmed and their numbers tinted. Pigs of an even shade, only.
        if (row > 0 && buf.count { PfColor.distance(it, body) < 26f } < n * 6 / 10) return null
        // White pigs are as white as the question mark; the violet of a "?" pig is its own.
        return PfSeenPig(x, y, body, row, row > 0 && white >= 8 && PfColor.gap(body, HIDDEN) < 34)
    }

    companion object {
        const val NONE = -1
        const val ROW = 152
        private const val BELT = 0x504f77
        private const val HIDDEN = 0x7069ca
        /** The red around the slots when all are taken. */
        private const val GLOW = 0xf51d4e
        /** Where to look for the slots, from their middle down, in slot pitches. */
        private val FEET = floatArrayOf(0f, .31f, .29f, .33f)
        /** From a slot's middle to the lower end of its dark inside, in slot pitches. */
        private const val FOOT = .336f
        private val INSIDE = floatArrayOf(-.385f, -.3f, 0f, .3f, .385f)
        private val OUTSIDE = floatArrayOf(-.44f, .44f)
    }
}

/**
 * Names colours for one level. The picture's own dominant shades are the references: a pig takes
 * the shade nearest its body, and cubes join the nearest shade that some pig has. Shades no pig
 * has shown yet get a name too: a hidden pig, or one further back, will have that colour.
 */
class PfPalette {
    private val shades = ArrayList<Int>()
    private val aliens = ArrayList<Int>()
    private val seeds = ArrayList<Int>()
    /** Null while no pig of this colour has been seen. */
    private val bodies = ArrayList<Int?>()
    private var complete = false
    private val cache = object : LinkedHashMap<Int, Byte>() { override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, Byte>?) = size > 20_000 }
    private var cachedFor = -1
    val size get() = seeds.size
    fun rgb(id: Int) = seeds[id]

    /** [foreign]: cells of things that are no cubes (keys, walls, "?" cubes); their shades never name a cube. */
    fun learn(cells: IntArray, foreign: Set<Int> = emptySet()) {
        complete = false
        shades.clear(); shades += dominant(cells.indices.filter { it !in foreign }.map { cells[it] })
        aliens.clear(); if (foreign.isNotEmpty()) aliens += dominant(foreign.map { cells[it] })
    }

    private fun dominant(cells: List<Int>): List<Int> {
        val out = ArrayList<Int>()
        for (g in cells.filter { it != PixelFlowReader.NONE }.groupBy { it and 0xf0f0f0 }.values.sortedByDescending { it.size }) {
            if (g.size < 3) break
            val c = PfColor.median(g.toIntArray()) and 0xffffff
            if (out.none { PfColor.distance(it, c) < ONE }) out += c
        }
        return out
    }

    fun pig(body: Int): Int {
        val known = nearest(body)
        val off = if (known == null) Float.MAX_VALUE else minOf(PfColor.distance(bodies[known]!!, body), PfColor.distance(seeds[known], body))
        // Measured on real screens: one colour's shades lie up to 18 apart, two colours at least 28.
        if (known != null && off < ONE) return known
        val shade = shades.filter { s -> seeds.indices.none { seeds[it] == s && bodies[it] != null } }
            .minByOrNull { PfColor.distance(it, body) }?.takeIf { PfColor.distance(it, body) < 30f }
        // The shine on a pig's back moves its measured shade a good way. A new name needs a shade of
        // its own that fits clearly better, or one colour ends up with several names.
        if (known != null && off < SAME && (shade == null || PfColor.distance(shade, body) > off * .6f || PfColor.distance(shade, seeds[known]) < 14f)) return known
        // The first pig of a colour whose cubes already have a name.
        val named = if (shade == null) -1 else seeds.indexOf(shade)
        if (named >= 0) { bodies[named] = body; return named }
        seeds += shade ?: body
        bodies += body
        return seeds.lastIndex
    }

    /** By the pig first seen and by the cubes together: that one pig may have been measured in the middle of its glow. */
    private fun nearest(rgb: Int): Int? = bodies.indices.filter { bodies[it] != null }.minByOrNull { PfColor.distance(bodies[it]!!, rgb) + PfColor.distance(seeds[it], rgb) }

    /** The names given so far, for the log: each cube colour and the pig first seen of it. */
    fun describe() = seeds.indices.joinToString { i -> "$i=%06x/".format(seeds[i] and 0xffffff) + (bodies[i]?.let { "%06x".format(it and 0xffffff) } ?: "-") }

    /** Whether a pig of this colour has been seen in this level. */
    fun shown(id: Int) = bodies.getOrNull(id) != null

    /** The named pig colour nearest to a rough reading. */
    fun near(rgb: Int): Int? = nearest(rgb)?.takeIf { PfColor.distance(bodies[it]!!, rgb) < 30f }

    fun cube(rgb: Int): Byte {
        if (rgb == PixelFlowReader.NONE) return PfTrack.EMPTY
        if (!complete) {
            complete = true
            for (s in shades) if (aliens.none { PfColor.distance(it, s) < 14f } && seeds.none { PfColor.distance(it, s) < CUBE_LIMIT }) { seeds += s; bodies += null }
        }
        if (cachedFor != seeds.size) { cache.clear(); cachedFor = seeds.size }
        // Colour distance is slow and the same shades come back in every capture.
        return cache.getOrPut(rgb) {
            val near = seeds.indices.minByOrNull { PfColor.distance(seeds[it], rgb) } ?: return PfTrack.BLOCK
            if (PfColor.distance(seeds[near], rgb) < CUBE_LIMIT) near.toByte() else PfTrack.BLOCK
        }
    }

    companion object { const val CUBE_LIMIT = 22f; private const val SAME = 26f; private const val ONE = 20f }
}
