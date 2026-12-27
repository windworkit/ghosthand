package com.ghosthand.app.vision

import kotlin.math.abs

/**
 * The game's blue cards on a darkened screen, told from pixels alone because reading words takes a
 * few hundred milliseconds. Measured on 0.41.0 and on footage of two builds that draw the card at
 * different sizes, so everything is measured in button heights.
 */
object PixelFlowPanel {
    /** The green button, as fractions of the screen. [won]: the trophy of the win panel stands above it. */
    data class Button(val x: Float, val y: Float, val w: Float, val h: Float, val won: Boolean)

    private fun r(c: Int) = c shr 16 and 255
    private fun g(c: Int) = c shr 8 and 255
    private fun b(c: Int) = c and 255
    private fun green(c: Int) = g(c) > 195 && g(c) - r(c) > 85 && g(c) - b(c) > 75
    private fun gold(c: Int) = r(c) > 220 && g(c) in 141..234 && b(c) < 140 && r(c) - b(c) > 100
    internal fun blue(c: Int) = b(c) > 200 && b(c) - r(c) > 140 && g(c) in 111..214
    private fun dark(c: Int) = maxOf(r(c), g(c), b(c)) < 75

    /**
     * The one green button of a card. A button with gold in it (a coin, so a price) does not count, and
     * the ad reward next to Continue is yellow, so it never matches.
     */
    fun button(im: PfImage): Button? {
        val step = maxOf(1, im.w / 180)
        return blobs(im, step, im.h * 2 / 5, im.h * 94 / 100, 1) { _, _, c -> green(c) }.mapNotNull { check(im, it, step) }.singleOrNull()
    }

    /**
     * The map's yellow Play button. Other yellow buttons cost something or start an ad, so the map
     * itself has to be there: blue from edge to edge, and the golden path coming down to the button.
     */
    fun play(im: PfImage): Button? {
        val step = maxOf(1, im.w / 180)
        return blobs(im, step, im.h / 2, im.h * 9 / 10, 1) { _, _, c -> gold(c) }.mapNotNull { b ->
            val cx = (b.x0 + b.w * im.w / 2) / im.w; val cy = b.y0 + (b.h * im.w / 2).toInt()
            if (b.w !in .38f..(.62f) || b.h !in .14f..(.28f) || abs(cx - .5f) > .03f) return@mapNotNull null
            if (listOf(.03f, .12f, .88f, .97f).any { !sea(im.at((it * im.w).toInt(), cy)) }) return@mapNotNull null
            var path = 0
            val side = im.w * 35 / 1000
            for (y in im.h / 10 until b.y0) {
                val c = im.at(im.w / 2, y)
                if (r(c) > 130 && g(c) > 125 && b(c) < 110 && sea(im.at(im.w / 2 - side, y)) && sea(im.at(im.w / 2 + side, y))) path++
            }
            if (path < im.w * 12 / 100) null else Button(cx, cy.toFloat() / im.h, b.w, b.h * im.w / im.h, false)
        }.singleOrNull()
    }
    /** Gold coins stand on the button at [x], [y]: pressing it costs or earns them. */
    fun coins(im: PfImage, x: Float, y: Float): Boolean {
        val w = im.w; val step = maxOf(1, w / 240); var n = 0
        for (dy in -w / 24..w / 24 step step) for (dx in -w / 4..w / 4 step step) if (gold(im.at(x * w + dx, y * im.h + dy))) n++
        return n * 900 > w / step * (w / step)
    }

    /**
     * A lesson outside the board: the whole page is darkened, one thing on it is lit and a big white arrow
     * points at it. Nothing else answers until that is touched. [pill] is GhostHand's own window.
     */
    fun spotlight(im: PfImage, pill: PfHole?): Pair<Float, Float>? {
        val w = im.w; val h = im.h; val step = maxOf(1, w / 240)
        val lit = ArrayList<Pair<Int, Int>>(); val white = ArrayList<Pair<Int, Int>>(); var bright = 0; var n = 0
        for (y in 0 until h step step) for (x in 0 until w step step) {
            if (pill != null && x >= pill.left - step && x <= pill.right + step && y >= pill.top - step && y <= pill.bottom + step) continue
            val c = im.at(x, y); val hi = maxOf(r(c), g(c), b(c)); val lo = minOf(r(c), g(c), b(c)); n++
            if (hi > 200) bright++
            if (hi > 225 && hi - lo > 110) lit += x to y else if (lo > 235) white += x to y
        }
        val whole = w / step * (w / step)
        if (bright * 20 > n || lit.size * 280 < whole || white.size * 280 < whole) return null
        fun mid(l: List<Int>, part: Int) = l.sorted()[l.size * part / 100]
        val xs = lit.map { it.first }; val ys = lit.map { it.second }
        if (mid(xs, 95) - mid(xs, 5) > w * 24 / 100 || mid(ys, 95) - mid(ys, 5) > w * 24 / 100) return null
        val x = (mid(xs, 5) + mid(xs, 95)) / 2; val y = (mid(ys, 5) + mid(ys, 95)) / 2
        val ax = mid(white.map { it.first }, 50); val ay = mid(white.map { it.second }, 50)
        // The row of buttons at the bottom is the boosters', whose lessons are read elsewhere.
        if (y > h * 88 / 100) return null
        // The arrow stands beside the lit thing, not on it.
        if (abs(ax - x) + abs(ay - y) !in w * 10 / 100..w * 45 / 100) return null
        return x.toFloat() / w to y.toFloat() / h
    }

    /**
     * The middle of the game's own close button, a white X on a red plate at the upper right of a page or
     * dialog. The x of a prize ("x20") stands on no red plate. Null when there is none or more than one.
     */
    fun close(im: PfImage): Pair<Float, Float>? {
        val w = im.w; val h = im.h
        fun white(x: Int, y: Int) = im.at(x, y).let { r(it) > 215 && g(it) > 205 && b(it) > 190 }
        fun red(x: Int, y: Int) = im.at(x, y).let { r(it) > 140 && g(it) < 80 && b(it) < 80 }
        val reach = w / 72
        val spots = ArrayList<Pair<Int, Int>>()
        for (y in h / 25..h * 55 / 100) for (x in w * 73 / 100 until w - w / 22) {
            if (!white(x, y) || !red(x - w / 26, y) && !red(x - w / 34, y)) continue
            val arms = (1..reach).all { i -> white(x - i, y - i) && white(x + i, y - i) && white(x - i, y + i) && white(x + i, y + i) }
            if (!arms) continue
            fun plate(dx: Int, dy: Int) = (w / 60..w / 24).any { red(x + dx * it, y + dy * it) }
            if (plate(-1, 0) && plate(1, 0) && plate(0, -1) && plate(0, 1)) spots += x to y
        }
        if (spots.isEmpty()) return null
        val x = spots.sumOf { it.first } / spots.size; val y = spots.sumOf { it.second } / spots.size
        if (spots.any { kotlin.math.abs(it.first - x) > w / 40 || kotlin.math.abs(it.second - y) > w / 40 }) return null
        return x.toFloat() / w to y.toFloat() / h
    }

    /**
     * A card, a lesson or a dialog lies over the board: the game then dims everything else, its blue pause
     * button too. The board can still be made out, but nothing on it answers.
     */
    fun covered(im: PfImage): Boolean {
        var bright = 0; var dim = 0; var n = 0
        for (x in 6..20) for (y in 15..32) {
            val c = im.at(im.w * x / 180, im.w * y / 180); n++
            // Blue on ordinary levels, purple on hard ones: what counts is how bright it is.
            val hi = maxOf(r(c), g(c), b(c)); val vivid = hi - minOf(r(c), g(c), b(c))
            if (hi > 190 && vivid > 60) bright++ else if (hi < 150 && vivid > 25) dim++
        }
        return bright * 12 < n && dim * 5 > n
    }

    /**
     * The yellow Continue of a "New Feature" page, on its deep blue from edge to edge. Yellow alone proves
     * nothing: only for a page whose words have been read.
     */
    fun featureButton(im: PfImage): Button? {
        val step = maxOf(1, im.w / 180)
        return blobs(im, step, im.h * 7 / 10, im.h * 94 / 100, 1) { _, _, c -> gold(c) }.mapNotNull { b ->
            val cx = (b.x0 + b.w * im.w / 2) / im.w; val cy = b.y0 + (b.h * im.w / 2).toInt()
            if (b.w !in .25f..(.5f) || b.h !in .08f..(.22f) || abs(cx - .5f) > .03f) return@mapNotNull null
            if (listOf(.03f, .15f, .85f, .97f).any { val c = im.at((it * im.w).toInt(), cy); b(c) !in 60..190 || b(c) - r(c) < 50 }) return@mapNotNull null
            Button(cx, cy.toFloat() / im.h, b.w, b.h * im.w / im.h, false)
        }.singleOrNull()
    }
    private fun sea(c: Int) = b(c) > 220 && b(c) - r(c) > 180 && b(c) - g(c) > 25

    private fun check(im: PfImage, blob: PfBlob, step: Int): Button? {
        if (blob.w !in .17f..(.5f) || blob.h !in .08f..(.22f) || blob.w / blob.h !in 1.6f..3.2f) return null
        val h = blob.h * im.w; val w = blob.w * im.w
        val x0 = blob.x0; val y0 = blob.y0; val cy = (y0 + h / 2).toInt()
        // Card on both sides of the button (the ad button is only a sliver of card away), darkness beside the card.
        fun card(x: Float, d: Int) = listOf(.08f, .12f, .16f, .2f).any { blue(im.at((x + d * it * h).toInt(), cy)) }
        if (!card(x0.toFloat(), -1) || !card(x0 + w, 1)) return null
        if (!dark(im.at(im.w * 2 / 100, cy)) || !dark(im.at(im.w * 98 / 100, cy))) return null
        var coin = 0; var white = 0; var n = 0
        val fine = maxOf(1, im.w / 360)
        for (y in (y0 + h * .1f).toInt()..(y0 + h * .9f).toInt() step fine) for (x in (x0 + w * .05f).toInt()..(x0 + w * .95f).toInt() step fine) {
            val c = im.at(x, y); n++
            if (gold(c)) coin++
            if (minOf(r(c), g(c), b(c)) > 200) white++
        }
        if (coin * 100 > n || white * 100 < n * 8 || white * 2 > n) return null
        var trophy = 0; var all = 0
        for (y in (y0 - 6.5f * h).toInt()..(y0 - 4.5f * h).toInt() step step) for (x in (im.w / 2 - .8f * h).toInt()..(im.w / 2 + .8f * h).toInt() step step) {
            all++; if (gold(im.at(x, y))) trophy++
        }
        return Button((x0 + w / 2) / im.w, cy.toFloat() / im.h, blob.w, h / im.h, trophy * 4 >= all)
    }
}
