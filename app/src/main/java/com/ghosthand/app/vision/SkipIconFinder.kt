package com.ghosthand.app.vision

import kotlin.math.abs

/**
 * The ">>" button ads show in a top corner to skip them: two arrowheads side by side, lighter or darker
 * than what they stand on. The owner asked for this one to be pressed besides the X; no other ad button is.
 */
object SkipIconFinder {
    /** The middle of the button in fractions of the picture; null when there is none, or more than one. */
    fun find(im: PfImage, pill: PfHole?): Pair<Float, Float>? {
        val w = im.w; val h = im.h
        val hits = ArrayList<Pair<Int, Int>>()
        for (y in h / 60..h * 13 / 100) for (x in w / 40 until w - w / 40) {
            if (x in w * 24 / 100..w * 76 / 100) continue
            if (pill != null && x in pill.left - 8..pill.right + 8 && y in pill.top - 8..pill.bottom + 8) continue
            if (SIZES.any { r -> marks(im, x, y, r * w / 720) }) hits += x to y
        }
        if (hits.isEmpty()) return null
        val x = hits.sumOf { it.first } / hits.size; val y = hits.sumOf { it.second } / hits.size
        if (hits.any { abs(it.first - x) > w / 45 || abs(it.second - y) > w / 45 }) return null
        return x.toFloat() / w to y.toFloat() / h
    }

    private val SIZES = 6..14

    /** Whether the first arrowhead has its tip at [x], [y], with arms of [r] pixels, and a second one follows. */
    private fun marks(im: PfImage, x: Int, y: Int, r: Int): Boolean {
        if (r < 4 || x - 2 * r < 0 || x + 4 * r >= im.w || y - 2 * r < 0 || y + 2 * r >= im.h) return false
        fun light(px: Int, py: Int) = im.at(px, py).let { (PfColor.r(it) * 3 + PfColor.g(it) * 6 + PfColor.b(it)) / 10 }
        val ink = light(x - 1, y)
        // The disc, inside the opening of the arrowhead.
        val disc = light(x - r, y)
        val sign = if (ink > disc) 1 else -1
        fun inked(px: Int, py: Int) = (light(px, py) - disc) * sign > 55
        fun bare(px: Int, py: Int) = abs(light(px, py) - disc) < 40
        if (!inked(x - 1, y)) return false
        fun head(tip: Int): Boolean {
            // Both arms at 45 degrees; one pixel of play, as captures are shrunk.
            for (i in 1..r) for (s in intArrayOf(-1, 1)) if (!inked(tip - i, y + s * i) && !inked(tip - i - 1, y + s * i) && !inked(tip - i + 1, y + s * i)) return false
            return bare(tip - r, y) && bare(tip, y - r) && bare(tip, y + r)
        }
        if (!head(x)) return false
        // Nothing before the first head and nothing after the second: letters stand between others.
        fun clear(columns: IntProgression) = columns.all { px -> (-r..r step 2).all { bare(px, y + it) } }
        if (!clear(x - 2 * r - 1..x - r - 4)) return false
        return (r..2 * r).any { d -> inked(x + d - 1, y) && head(x + d) && clear(x + d + 4..x + d + r + 1) }
    }
}
