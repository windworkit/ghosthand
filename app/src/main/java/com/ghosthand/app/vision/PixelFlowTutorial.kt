package com.ghosthand.app.vision

/** Pixels of a frame that must not be looked at or tapped: GhostHand's own pill. */
data class PfHole(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun has(x: Int, y: Int) = x in left..right && y in top..bottom
}

/**
 * The game's lessons darken the whole screen except the one thing they want tapped: a pig in the
 * queue or in a slot, or a round booster button at the bottom. [target] is that thing, as a
 * fraction of the screen, or null when this is not such a screen.
 */
object PixelFlowTutorial {
    private fun top(c: Int) = maxOf(c shr 16 and 255, c shr 8 and 255, c and 255)
    private fun low(c: Int) = minOf(c shr 16 and 255, c shr 8 and 255, c and 255)
    private fun lit(c: Int) = top(c) > 190 && (top(c) - low(c)) * 2 > top(c)
    /** The booster buttons' blue; the pointing hand on top of them is orange. */
    private fun blue(c: Int) = (c and 255) > 225 && (c and 255) - (c shr 16 and 255) > 120 && (c shr 8 and 255) > 140

    private fun coin(c: Int) = (c shr 16 and 255) > 235 && (c shr 8 and 255) in 175..225 && (c and 255) < 95

    fun dark(im: PfImage): Boolean {
        val coarse = maxOf(1, im.w / 90)
        var dark = 0; var all = 0
        for (y in 0 until im.h step coarse) for (x in 0 until im.w step coarse) { all++; if (top(im.at(x, y)) < 60) dark++ }
        return dark * 2 >= all
    }

    fun target(im: PfImage, pill: PfHole? = null): Pair<Float, Float>? {
        if (!dark(im)) return null
        val step = maxOf(1, im.w / 180)
        val from = (im.h * .62f).toInt()
        var best: Pair<Float, Float>? = null
        var bestSize = 0
        for (b in blobs(im, step, from, im.h, 2) { x, y, c -> lit(c) && pill?.has(x, y) != true }) {
            if (b.count <= bestSize) continue
            var x0 = b.x0; var x1 = b.x1; var y0 = b.y0; var y1 = b.y1
            val blues = b.points.filter { (x, y) -> blue(im.at(x, y)) }
            val booster = b.y0 > im.h * .88f && blues.size * 3 >= b.count
            // A coin on it is a price.
            if (booster && b.points.count { (x, y) -> coin(im.at(x, y)) } * 25 > b.count) continue
            // Measure and aim at the button itself: the pointing hand makes the lit patch much wider.
            if (booster) { x0 = blues.minOf { it.first }; x1 = blues.maxOf { it.first }; y0 = blues.minOf { it.second }; y1 = blues.maxOf { it.second } }
            val w = (x1 - x0 + step).toFloat() / im.w; val h = (y1 - y0 + step).toFloat() / im.w
            // The pill may hide most of a booster button: what still shows of it is enough.
            if (w !in .07f..(.2f) || h < (if (booster) .035f else .08f) || h > .3f) continue
            val x = (x0 + x1 + step) * .5f; val y = (y0 + y1 + step) * .5f
            if (pill?.has(x.toInt(), y.toInt()) == true) continue
            bestSize = b.count
            best = x / im.w to y / im.h
        }
        return best
    }

    /**
     * "Select a color": a cube near the middle of the board. Its neighbourhood must be one colour, so not a gap
     * or a shot, with more cubes all round: the game does not react to a touch on the top row. Each place in
     * [tried] did nothing before.
     */
    fun cube(im: PfImage, tried: List<Pair<Float, Float>> = emptyList()): Pair<Float, Float>? {
        val d = maxOf(1, im.w / 120)
        val cx = im.w / 2; val cy = im.h * 36 / 100
        val far = im.w * 8 / 100
        val places = (im.h * 15 / 100 until im.h * 56 / 100 step d).flatMap { y -> (im.w * 15 / 100 until im.w * 85 / 100 step d).map { it to y } }
            .filter { (x, y) -> tried.none { (a, b) -> kotlin.math.hypot(x - a * im.w, y - b * im.h) < im.w * .06f } }
            .sortedBy { (x, y) -> (x - cx) * (x - cx) + (y - cy) * (y - cy) }
            .filter { (x, y) ->
                val c = im.at(x, y)
                lit(c) && listOf(-d to 0, d to 0, 0 to -d, 0 to d).all { (a, b) -> PfColor.gap(im.at(x + a, y + b), c) < 30 }
            }
        fun inside(p: Pair<Int, Int>) = listOf(-far to 0, far to 0, 0 to -far, 0 to far).all { (a, b) ->
            // A dark line runs between two cubes, so look at a few points.
            (0..3).any { k -> lit(im.at(p.first + a + k * d, p.second + b + k * d)) }
        }
        return (places.firstOrNull(::inside) ?: places.firstOrNull())?.let { (x, y) -> x.toFloat() / im.w to y.toFloat() / im.h }
    }

    private fun skin(c: Int) = (c shr 16 and 255) > 230 && (c shr 8 and 255) in 130..230 && (c and 255) in 90..195 && (c shr 16 and 255) - (c and 255) in 55..150

    /** For a lit thing of an unknown kind: where the lesson's pointing hand has its fingertip, a little to the upper left of it. */
    fun hand(im: PfImage): Pair<Float, Float>? {
        if (!dark(im)) return null
        val step = maxOf(1, im.w / 180)
        val b = blobs(im, step, im.h / 10, im.h, 1) { _, _, c -> skin(c) }.filter { it.w in .06f..(.25f) && it.h in .06f..(.25f) }.singleOrNull() ?: return null
        // The finger points up and to the left; its tip is the hand's point furthest that way.
        val (x, y) = b.points.minBy { it.first + it.second }
        // Coins beside the finger are a price.
        val r = im.w / 10
        val near = (y - r..y + r step step).flatMap { yy -> (x - r..x + r step step).map { im.at(it, yy) } }
        if (near.count(::coin) * 50 > near.size) return null
        return ((x - im.w * .03f) / im.w).coerceIn(.02f, .98f) to ((y - im.w * .01f) / im.h).coerceIn(.02f, .98f)
    }

    /**
     * After a booster is pressed a blue banner says what to pick ("HAND: Pick any pig or item in the
     * queue."), and the board moves aside. Returns the banner's top and bottom, in pixels.
     */
    fun banner(im: PfImage): Pair<Int, Int>? {
        val step = maxOf(1, im.w / 180)
        return blobs(im, step, im.h * 35 / 100, im.h * 90 / 100, 1) { _, _, c -> PixelFlowPanel.blue(c) }
            .singleOrNull { it.w in .8f..(.97f) && it.h in .12f..(.35f) }?.let { it.y0 to it.y1 }
            // It lies over the board, whose floor shows on both sides. The sky of the title picture has none.
            ?.takeIf { (y0, y1) -> listOf(1, 99).all { val c = im.at(im.w * it / 100, (y0 + y1) / 2); top(c) < 150 && top(c) - low(c) < 90 } }
    }

    /** "Pick any pig": one whose colour lies on the outside of the picture if there is one, else a front pig. */
    fun pig(im: PfImage, banner: Pair<Int, Int>, pill: PfHole? = null): Pair<Float, Float>? {
        val w = im.w; val d = maxOf(1, w / 180)
        fun lits(y: Int) = (w / 20 until w * 19 / 20 step d).count { lit(im.at(it, y)) } * d
        // Below the banner come the five slots, then the queue's front row.
        val top = (banner.second + w * 17 / 100 until im.h * 88 / 100 step d).firstOrNull { lits(it) > w / 10 } ?: return null
        val on = (0 until w step d).map { x -> (top until minOf(im.h, top + w * 12 / 100) step d).count { lit(im.at(x, it)) } >= 3 }
        val columns = ArrayList<IntArray>()
        for ((i, v) in on.withIndex()) if (v) columns.lastOrNull()?.takeIf { i * d - it[1] <= w * 3 / 100 }?.let { it[1] = i * d } ?: columns.add(intArrayOf(i * d, i * d))
        val edge = outside(im, banner.first)
        var best: Pair<Float, Float>? = null; var bestScore = -1
        for (row in 0..4) for (c in columns) {
            if (c[1] - c[0] !in w * 7 / 100..w * 20 / 100) continue
            val x = (c[0] + c[1]) / 2; val y = top + w * 75 / 1000 + row * w * 171 / 1000
            if (y > im.h * 9 / 10 || pill?.has(x, y) == true) continue
            val r = w * 5 / 100
            val hues = (y - r..y + r step d).flatMap { yy -> (x - r..x + r step d).map { im.at(it, yy) } }
            val own = hues.filter(::lit).map(::hue).sorted()
            if (own.size * 3 < hues.size) continue
            val score = edge.count { near(it, own[own.size / 2]) }
            // Rows come front to back, so an equal one further back does not win.
            if (score > bestScore) { bestScore = score; best = x.toFloat() / w to y.toFloat() / im.h }
        }
        return best
    }

    /** Hues met first when looking into the picture from the left and from the right. */
    private fun outside(im: PfImage, bottom: Int): List<Int> {
        val d = maxOf(1, im.w / 120)
        val xs = (im.w * 12 / 100 until im.w * 88 / 100 step d).toList()
        return (im.h * 8 / 100 until bottom - im.w * 3 / 100 step d).flatMap { y ->
            fun cube(x: Int) = lit(im.at(x, y)) && lit(im.at(x + d, y)) && lit(im.at(x - d, y))
            listOfNotNull(xs.firstOrNull(::cube), xs.lastOrNull(::cube)).map { hue(im.at(it, y)) }
        }
    }

    private fun near(a: Int, b: Int) = minOf(Math.floorMod(a - b, 360), Math.floorMod(b - a, 360)) < 14
    private fun hue(c: Int): Int {
        val r = c shr 16 and 255; val g = c shr 8 and 255; val b = c and 255
        val d = maxOf(1, top(c) - low(c))
        return Math.floorMod(when (top(c)) { r -> 60 * (g - b) / d; g -> 120 + 60 * (b - r) / d; else -> 240 + 60 * (r - g) / d }, 360)
    }
}

/** Connected pixels of one kind. [w] and [h] are in screen widths, everything else in pixels. */
internal class PfBlob(val points: List<Pair<Int, Int>>, step: Int, width: Int) {
    val x0 = points.minOf { it.first }; val x1 = points.maxOf { it.first }
    val y0 = points.minOf { it.second }; val y1 = points.maxOf { it.second }
    val w = (x1 - x0 + step).toFloat() / width; val h = (y1 - y0 + step).toFloat() / width
    val count get() = points.size
}

/** Looks at every [step]th pixel of the rows [top] until [bottom]; points up to [reach] steps apart belong together. */
internal fun blobs(im: PfImage, step: Int, top: Int, bottom: Int, reach: Int, match: (Int, Int, Int) -> Boolean): List<PfBlob> {
    val cols = im.w / step; val rows = (bottom - top) / step
    val on = BooleanArray(cols * rows) { val x = it % cols * step; val y = top + it / cols * step; match(x, y, im.at(x, y)) }
    val queue = IntArray(cols * rows)
    val out = ArrayList<PfBlob>()
    for (start in on.indices) {
        if (!on[start]) continue
        var head = 0; var tail = 0
        queue[tail++] = start; on[start] = false
        while (head < tail) {
            val at = queue[head++]
            for (dy in -reach..reach) for (dx in -reach..reach) {
                val nx = at % cols + dx; val ny = at / cols + dy
                if (nx !in 0 until cols || ny !in 0 until rows || !on[ny * cols + nx]) continue
                on[ny * cols + nx] = false; queue[tail++] = ny * cols + nx
            }
        }
        // Specks are never what is looked for.
        if (tail > 12) out += PfBlob(List(tail) { queue[it] % cols * step to top + queue[it] / cols * step }, step, im.w)
    }
    return out
}
