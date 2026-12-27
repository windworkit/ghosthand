package com.ghosthand.app.vision

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A solid block of [w] x [h] cells with its upper left cell at ([c], [r]). */
data class PfBlock(val c: Int, val r: Int, val w: Int, val h: Int, val rgb: Int, /** Hits left; 0 = could not read. */ val hits: Int)

/** The dark lines between cubes. */
internal object PfSeams {
    /** Dark line across x = [edge], at height [y]. [cw] is the cube width. */
    fun upright(im: PfImage, edge: Float, y: Float, cw: Float): Boolean {
        var low = 255; val d = cw * .17f
        var x = edge - d
        while (x <= edge + d) { low = min(low, PfColor.lum(im.at(x, y))); x += .5f }
        val s = min(PfColor.lum(im.at(edge - cw * .36f, y)), PfColor.lum(im.at(edge + cw * .36f, y)))
        return s - low > max(6, s / 9)
    }

    /** Dark line across y = [edge], at [x]. [ch] is the cube height; [side] is how far off the line, in cubes, its surroundings are looked at. */
    fun level(im: PfImage, x: Float, edge: Float, ch: Float, side: Float = .36f): Boolean {
        var low = 255; val d = ch * .17f
        var y = edge - d
        while (y <= edge + d) { low = min(low, PfColor.lum(im.at(x, y))); y += .5f }
        val s = min(PfColor.lum(im.at(x, edge - ch * side)), PfColor.lum(im.at(x, edge + ch * side)))
        return s - low > max(6, s / 9)
    }
}

/**
 * Finds hard blocks from their printed number: it stands exactly in the middle of the block, no
 * seam runs inside the block, and seams run around it.
 */
internal class PfBlockFinder {
    // Two things part neighbours: a dark line, or, next to a much darker or brighter cube, the change itself.
    private fun upright(im: PfImage, x: Float, y: Float, g: PfGrid) = PfSeams.upright(im, x, y, g.cw) || PfColor.gap(im.at(x - g.cw * .34f, y), im.at(x + g.cw * .34f, y)) > STEP
    private fun level(im: PfImage, x: Float, y: Float, g: PfGrid) = PfSeams.level(im, x, y, g.ch) || PfColor.gap(im.at(x, y - g.ch * .34f), im.at(x, y + g.ch * .34f)) > STEP

    private val digits = PfDigits()

    /** The highlight just above the lower edge of a block; between two blocks of one colour nothing else shows. */
    private fun glint(im: PfImage, x: Float, edge: Float, g: PfGrid): Boolean {
        var high = 0
        var y = edge - g.ch * .24f
        while (y <= edge - g.ch * .04f) { high = max(high, PfColor.lum(im.at(x, y))); y += .5f }
        return high - max(PfColor.lum(im.at(x, edge - g.ch * .42f)), PfColor.lum(im.at(x, edge + g.ch * .3f))) > 10
    }

    fun find(im: PfImage, l: PfLayout, g: PfGrid): List<PfBlock> {
        val found = ArrayList<PfBlock>()
        val taken = BooleanArray(g.cols * g.rows)
        val numbers = digits.scan(im, (g.x0 - 3).toInt(), (g.y0 - 3).toInt(), (g.x0 + g.cols * g.cw + 3).toInt(), (g.y0 + g.rows * g.ch + 3).toInt(), max(8f, g.ch * .42f), g.ch * 2.1f)
        // Clear numbers first, so that a doubtful patch cannot claim their cells.
        for (n in numbers.sortedBy { it.value == null }) {
            val b = around(im, l, g, n) ?: continue
            val cells = (b.r until b.r + b.h).flatMap { y -> (b.c until b.c + b.w).map { x -> y * g.cols + x } }
            if (cells.any { taken[it] }) continue
            cells.forEach { taken[it] = true }
            found += b
        }
        return found.sortedBy { it.r * g.cols + it.c }
    }

    private fun around(im: PfImage, l: PfLayout, g: PfGrid, n: PfDigits.Number): PfBlock? {
        val u = (n.x - g.x0) / g.cw; val v = (n.y - g.y0) / g.ch + RISE
        // Largest first: a digit's own outline can look like the seams of a smaller block.
        for (size in SIZES) {
            val w = size[0]; val h = size[1]
            if (!fits(u, w) || !fits(v, h)) continue
            val c = (u - w / 2f).roundToInt(); val r = (v - h / 2f).roundToInt()
            if (c < 0 || r < 0 || c + w > g.cols || r + h > g.rows) continue
            if (g.x0 + (c - .15f) * g.cw > n.x0 || g.x0 + (c + w + .15f) * g.cw < n.x1 || g.y0 + (r - .2f) * g.ch > n.y0) continue
            // One cube with a number on it would be new; believe it only when the number is clear.
            if (w * h == 1 && n.value == null) continue
            if (!edges(im, g, c, r, w, h) || !solid(im, g, n, c, r, w, h) || !ends(im, g, c, r, w, h)) continue
            val rgb = body(im, l, g, n, c, r, w, h) ?: continue
            return PfBlock(c, r, w, h, rgb, n.value ?: 0)
        }
        return null
    }

    /** True when a block of [size] cells around [mid] sits on the lattice. */
    private fun fits(mid: Float, size: Int): Boolean { val a = mid - size / 2f; return abs(a - a.roundToInt()) < .12f }

    /** Seams along the left, right and upper edge. */
    private fun edges(im: PfImage, g: PfGrid, c: Int, r: Int, w: Int, h: Int): Boolean {
        val x0 = g.x0 + c * g.cw; val x1 = g.x0 + (c + w) * g.cw; val y0 = g.y0 + r * g.ch
        // Most sizes tried are wrong; leave as soon as that is sure.
        val spare = 7 * h * 26 / 100; var a = 0; var b = 0
        for (y in r until r + h) for (k in -3..3) {
            val py = g.y(y) + k * .1f * g.ch
            if (!upright(im, x0, py, g) && ++a > spare || !upright(im, x1, py, g) && ++b > spare) return false
        }
        var t = 0; var shine = 0
        for (x in c until c + w) for (k in -3..3) {
            val px = g.x(x) + k * .1f * g.cw
            // Closer in too: the outline of a flat-topped digit reaches almost up to the edge.
            if (level(im, px, y0, g) || PfSeams.level(im, px, y0, g.ch, .24f)) t++ else if (glint(im, px, y0, g)) shine++
        }
        return t >= 7 * w * .74f || t + shine >= 7 * w * .5f && shine >= 7 * w * .3f
    }

    /** No seam between the cells inside, away from the number. */
    private fun solid(im: PfImage, g: PfGrid, n: PfDigits.Number, c: Int, r: Int, w: Int, h: Int): Boolean {
        for (i in 1 until w) {
            val x = g.x0 + (c + i) * g.cw
            if (cut(n, h * 7, { x }, { g.y(r + it / 7) + (it % 7 - 3) * .11f * g.ch }, g.cw * .36f, 0f) { px, py -> if (upright(im, px, py, g)) 1 else 0 }) return false
        }
        for (j in 1 until h) {
            val y = g.y0 + (r + j) * g.ch
            if (cut(n, w * 7, { g.x(c + it / 7) + (it % 7 - 3) * .11f * g.cw }, { y }, 0f, g.ch * .36f) { px, py -> if (level(im, px, py, g)) 1 else if (glint(im, px, py, g)) 2 else 0 }) return false
        }
        return true
    }

    /**
     * True when a seam runs along [count] points. Points whose surroundings ([dx], [dy] to both
     * sides) touch the number say nothing.
     */
    private inline fun cut(n: PfDigits.Number, count: Int, xAt: (Int) -> Float, yAt: (Int) -> Float, dx: Float, dy: Float, mark: (Float, Float) -> Int): Boolean {
        for (pad in floatArrayOf(n.height * .3f + 1, n.height * .15f + 1)) {
            var seen = 0; var dark = 0; var shine = 0
            for (i in 0 until count) {
                val x = xAt(i); val y = yAt(i)
                if (x + dx > n.x0 - pad && x - dx < n.x1 + pad && y + dy > n.y0 - pad && y - dy < n.y1 + pad * 1.2f) continue
                seen++
                when (mark(x, y)) { 1 -> dark++; 2 -> shine++ }
            }
            if (seen >= 5) return dark >= 3 && dark > seen * .45f || shine >= seen * .3f
        }
        return false
    }

    /** The lower edge is a seam, or the darker side face starts there and ends within a row. */
    private fun ends(im: PfImage, g: PfGrid, c: Int, r: Int, w: Int, h: Int): Boolean {
        val y = g.y0 + (r + h) * g.ch; var hit = 0; var shine = 0; val k = w * 5
        for (i in 0 until k) {
            val x = g.x0 + (c + (i + .5f) * w / k) * g.cw
            if (level(im, x, y, g) || PfColor.gap(im.at(x, y - g.ch * .36f), im.at(x, y + g.ch * .5f)) > 9 && PfColor.gap(im.at(x, y + g.ch * .5f), im.at(x, y + g.ch * 1.3f)) > STEP) hit++ else if (glint(im, x, y, g)) shine++
        }
        return hit >= k * .6f || hit + shine >= k * .5f && shine >= k * .3f
    }

    /** The block's own colour, or null when its area is not of one colour. */
    private fun body(im: PfImage, l: PfLayout, g: PfGrid, n: PfDigits.Number, c: Int, r: Int, w: Int, h: Int): Int? {
        val pad = n.height * .22f + 1
        val buf = IntArray(49 * w * h); var k = 0
        for (y in r until r + h) for (x in c until c + w) for (i in -3..3) for (j in -3..3) {
            val px = g.x(x) + i * g.cw * .1f; val py = g.y(y) + j * g.ch * .1f
            if (px > n.x0 - pad && px < n.x1 + pad && py > n.y0 - pad && py < n.y1 + pad) continue
            buf[k++] = im.at(px, py)
        }
        if (k < 12) return null
        val mid = PfColor.median(buf, k) and 0xffffff
        if (PfColor.gap(mid, l.floor) < 13) return null
        // The colour right beside the number belongs to the block for certain.
        var beside = 0
        for (i in -2..2) for (side in -1..1 step 2) {
            val y = n.y + i * n.height * .15f; val x = if (side < 0) n.x0 else n.x1
            if ((1..5).any { PfColor.gap(im.at(x + side * (n.height * .1f + it), y), mid) < 30 }) beside++
        }
        if (beside < 6) return null
        var same = 0
        for (i in 0 until k) if (PfColor.gap(buf[i], mid) < 34) same++
        return if (same >= k * .72f) mid else null
    }

    private companion object {
        /** Numbers stand a little above the middle, by this share of a cube. */
        const val RISE = .11f
        const val MAX = 6; const val STEP = 18
        val SIZES = (1..MAX).flatMap { w -> (1..MAX).map { h -> intArrayOf(w, h) } }.sortedByDescending { it[0] * it[1] }
    }
}
