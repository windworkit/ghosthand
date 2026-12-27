package com.ghosthand.app.vision

import kotlin.math.abs

/**
 * The button ads show in a top corner to skip them, a symbol without words: ">>" as two arrowheads, or solid
 * as two triangles or a triangle and a bar, lighter or darker than what they stand on. The owner asked for
 * this one to be pressed besides the X; no other ad button is. With words beside it ("Google Play") it may
 * lead to the store, so it is left alone.
 */
object SkipIconFinder {
    /** The middle of the button in fractions of the picture; null when there is none, or more than one. */
    fun find(im: PfImage, pill: PfHole?): Pair<Float, Float>? {
        val w = im.w; val h = im.h
        val hits = ArrayList<Pair<Int, Int>>()
        for (y in h / 60..h * 13 / 100) for (x in w / 40 until w - w / 40) {
            if (x in w * 24 / 100..w * 76 / 100) continue
            if (pill != null && x in pill.left - 8..pill.right + 8 && y in pill.top - 8..pill.bottom + 8) continue
            if (SIZES.any { r -> marks(im, x, y, r * w / 720) } || solid(im, x, y)) hits += x to y
        }
        if (hits.isEmpty()) return null
        val x = hits.sumOf { it.first } / hits.size; val y = hits.sumOf { it.second } / hits.size
        if (hits.any { abs(it.first - x) > w / 45 || abs(it.second - y) > w / 45 }) return null
        return x.toFloat() / w to y.toFloat() / h
    }

    private val SIZES = 6..14
    /** Smaller marks are specks in a picture. */
    private val HALVES = 6..15
    private val LONG = floatArrayOf(1f, 1.25f, 1.5f, 1.8f)

    private fun light(im: PfImage, x: Int, y: Int) = im.at(x, y).let { (PfColor.r(it) * 3 + PfColor.g(it) * 6 + PfColor.b(it)) / 10 }

    /** Whether a solid triangle has its tip at [x], [y], pointing right, with a second one or a bar right after it. */
    private fun solid(im: PfImage, x: Int, y: Int): Boolean {
        // A little before the tip: a bar or second triangle may touch it.
        val ink = light(im, x - 3, y); val disc = light(im, x - 3, y - 6)
        // Most places end here.
        if (abs(ink - disc) <= 55 || abs(light(im, x - 3, y + 6) - disc) >= 60) return false
        val sign = if (ink > disc) 1 else -1
        // The ground may shine through the disc and change its shade halfway, so the middle between both decides.
        val middle = maxOf(55, abs(ink - disc) * 6 / 10)
        fun inked(px: Int, py: Int) = (light(im, px, py) - disc) * sign > middle
        fun bare(px: Int, py: Int) = (light(im, px, py) - disc) * sign in -70..middle * 7 / 10
        /** A triangle [long] wide and 2 * [half] high at its left side. */
        fun triangle(tip: Int, half: Int, long: Int, first: Boolean): Boolean {
            for (i in 3..9 step 2) {
                val px = tip - long * i / 10; val edge = half * i / 10f
                val inner = (edge * .6f).toInt(); val outer = (edge + maxOf(2.5f, half * .25f)).toInt() + 1
                if (!inked(px, y) || !inked(px, y - inner) || !inked(px, y + inner) || !bare(px, y - outer) || !bare(px, y + outer)) return false
            }
            // Its left side is straight. The first tip may touch the second triangle there.
            val before = tip - long - maxOf(2, half / 5) - 1
            return (if (first) intArrayOf(-half * 3 / 5, 0, half * 3 / 5) else intArrayOf(-half * 3 / 5, half * 3 / 5)).all { bare(before, y + it) }
        }
        fun clear(columns: IntProgression, half: Int) = columns.all { px -> (-half..half step 2).all { bare(px, y + it) } }
        for (h in HALVES) for (k in LONG) {
            val half = h * im.w / 720; val long = (half * k).toInt()
            if (half < 4 || x - 2 * long - half < 0 || x + 3 * half >= im.w || y - 2 * half < 0 || y + 2 * half >= im.h) continue
            if (!triangle(x, half, long, true) || !clear(x - long - half * 2 / 3..x - long - half / 3, half)) continue
            val second = (long * 3 / 4..long * 3 / 2).firstOrNull { d -> triangle(x + d, half, long, false) && clear(x + d + 3..x + d + half * 2 / 3, half) }
            val end = if (second != null) x + second else bar(half, x, y, ::inked, ::bare) ?: continue
            if (!worded(im, end, y, half, disc, sign)) return true
        }
        return false
    }

    /** The right side of an upright bar as high as the triangle whose tip is at [x]; null without one. */
    private fun bar(half: Int, x: Int, y: Int, inked: (Int, Int) -> Boolean, bare: (Int, Int) -> Boolean): Int? {
        fun full(px: Int) = intArrayOf(-half * 3 / 4, -half / 3, 0, half / 3, half * 3 / 4).all { inked(px, y + it) }
        val left = (x - 1..x + half).firstOrNull(::full) ?: return null
        var right = left
        while (right - left <= half && full(right + 1)) right++
        val high = half + maxOf(3, half * 2 / 5)
        if (right - left > half * 4 / 5 || !bare((left + right) / 2, y - high) || !bare((left + right) / 2, y + high)) return null
        return right.takeIf { r -> (r + 3..r + maxOf(4, half * 2 / 3)).all { px -> (-half..half step 2).all { bare(px, y + it) } } }
    }

    /** Whether letters follow: rows that change between ink and ground again and again. */
    private fun worded(im: PfImage, end: Int, y: Int, half: Int, disc: Int, sign: Int): Boolean {
        val rows = intArrayOf(-half / 2, -half / 4, 0, half / 4, half / 2).count { dy ->
            var changes = 0; var was = false
            for (px in end + 3..minOf(im.w - 1, end + 9 * half)) {
                val now = (light(im, px, y + dy) - disc) * sign > 55
                if (now != was) { changes++; was = now }
            }
            changes >= 6
        }
        return rows >= 2
    }

    /** Whether the first arrowhead has its tip at [x], [y], with arms of [r] pixels, and a second one follows. */
    private fun marks(im: PfImage, x: Int, y: Int, r: Int): Boolean {
        if (r < 4 || x - 2 * r < 0 || x + 4 * r >= im.w || y - 2 * r < 0 || y + 2 * r >= im.h) return false
        fun light(px: Int, py: Int) = light(im, px, py)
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
            // Next to the tip there is only the tip: an upright bar is as high everywhere.
            return bare(tip - r, y) && bare(tip, y - r) && bare(tip, y + r) && bare(tip - 1, y - r) && bare(tip - 1, y + r)
        }
        if (!head(x)) return false
        // Nothing before the first head and nothing after the second: letters stand between others.
        fun clear(columns: IntProgression) = columns.all { px -> (-r..r step 2).all { bare(px, y + it) } }
        if (!clear(x - 2 * r - 1..x - r - 4)) return false
        return (r..2 * r).any { d -> inked(x + d - 1, y) && head(x + d) && clear(x + d + 4..x + d + r + 1) }
    }
}
