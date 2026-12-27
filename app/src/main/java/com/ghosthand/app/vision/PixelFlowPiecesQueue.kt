package com.ghosthand.app.vision

import kotlin.math.abs

/** What stands in one place of the queue. */
enum class PfStand {
    PIG, HIDDEN, LOCK, HAMMER, PIG_PIPE, FROZEN, UNKNOWN;
    /** Leaves the queue by itself, without a tap, and the column moves up. */
    val leavesAlone get() = this == LOCK || this == HAMMER
}

/** One place of a column, front first. [count] is the number of pigs inside a pig pipe, 0 when unread. */
class PfPlace(val stand: PfStand, val pig: PfSeenPig, val count: Int = 0)

/**
 * Sorts the queue into pigs that can be used and things that only look like it. Anything that is
 * not clearly a pig is handed on as a hidden one, which nothing further down will ever tap.
 */
class PfQueueSorter {
    private val digits = PfDigits()

    /** Columns that have anything in the front row. The reader alone does not see one behind a lock. */
    fun columns(im: PfImage, l: PfLayout, reader: Int): Int {
        fun filled(n: Int) = (0 until n).count { floorShare(im, l, x(l, it, n), l.slotY + FRONT * l.u) < 45 }
        val seen = filled(reader)
        // More columns than the reader found only count when they show more, never when they show the same.
        return (1..6).filter { it != reader && filled(it) > seen && filled(it) == it }.maxByOrNull { filled(it) } ?: reader
    }

    fun sort(im: PfImage, l: PfLayout, scene: PfScene): List<List<PfPlace>> {
        val n = scene.columns.size
        return scene.columns.mapIndexed { c, col ->
            val x = x(l, c, n); val out = ArrayList<PfPlace>()
            for (p in col) {
                if (p.row > 0 && !clear(im, l, p.x, p.y)) return@mapIndexed out
                val s = stand(im, l, p.x, p.y, p)
                out += PfPlace(s, if (s == PfStand.PIG) p else p.copy(hidden = true), if (s == PfStand.PIG_PIPE) count(im, l, p.x, p.y) else 0)
                if (s == PfStand.PIG_PIPE) return@mapIndexed out
            }
            // The reader stops at the first thing that is no pig. What stands behind the front is dimmed.
            for (row in col.size..2) {
                val y = l.slotY + (FRONT + row * PixelFlowReader.ROW) * l.u
                if (floorShare(im, l, x, y) > 65 || row > 0 && !clear(im, l, x, y)) break
                val p = PfSeenPig(x, y, body(im, l, x, y) ?: 0, row, false)
                val s = stand(im, l, x, y, null).let { if (it == PfStand.PIG && (row == 0 || p.rgb == 0)) PfStand.UNKNOWN else it }
                out += PfPlace(s, p.copy(hidden = s != PfStand.PIG), if (s == PfStand.PIG_PIPE) count(im, l, x, y) else 0)
                if (s == PfStand.PIG_PIPE) break
            }
            out
        }
    }

    private fun x(l: PfLayout, c: Int, n: Int) = l.cx + (c - (n - 1) / 2f) * 150 * l.u

    private fun stand(im: PfImage, l: PfLayout, x: Float, y: Float, pig: PfSeenPig?): PfStand {
        val u = l.u
        // The flanks of the body, clear of the number and of whatever hangs on the sides.
        var gold = 0; var ice = 0; var violet = 0; var all = 0
        for (side in intArrayOf(-1, 1)) for (i in 0..2) for (j in 0..5) {
            val c = im.at(x + side * (26 + i * 6) * u, y + (-6 + j * 11) * u); all++
            if (PfPieceFinder.golden(c)) gold++
            if (PfPieceFinder.icy(c)) ice++
            if (violet(c)) violet++
        }
        var white = 0; var dark = 0; var pale = 0
        for (i in -4..4) for (j in -3..5) {
            val c = im.at(x + i * 5 * u, y + j * 6 * u); val v = PfColor.lum(c)
            if (PfPieceFinder.white(c)) white++
            if (v < 90) dark++
            if (v > 200) pale++
        }
        if (pipe(im, l, x, y)) return PfStand.PIG_PIPE
        // A keyhole in gold, and no number.
        if (gold * 3 >= all * 2 && dark in 6..45 && white <= 2 && floatArrayOf(0f, -10f, 10f).any { keyhole(im, u, x + it * u, y) }) return PfStand.LOCK
        if (ice * 10 >= all * 6) return PfStand.FROZEN
        if (violet * 10 >= all * 6 && (pig == null || pig.row > 0 || !pig.hidden)) return if (pig?.row == 0) PfStand.PIG else PfStand.HIDDEN
        if (pig?.hidden == true) return PfStand.HIDDEN
        if (pig?.row == 0) return PfStand.PIG
        val open = floorShare(im, l, x, y)
        if (open > 25) return if (hammer(im, l, x, y)) PfStand.HAMMER else PfStand.UNKNOWN
        return PfStand.PIG
    }

    /** The keyhole is one dark patch in the middle, brighter on both sides at every height. */
    private fun keyhole(im: PfImage, u: Float, x: Float, y: Float): Boolean {
        var rows = 0
        for (j in 0..5) {
            val yy = y + (-2 + j * 6) * u
            val low = (-3..3).minOf { PfColor.lum(im.at(x + it * 5 * u, yy)) }
            val side = minOf(PfColor.lum(im.at(x - 30 * u, yy)), PfColor.lum(im.at(x + 30 * u, yy)))
            if (low * 5 < side * 3) rows++
        }
        // Below the hole the gold closes again; the outline of a digit would go on.
        val under = (-2..2).all { PfPieceFinder.golden(im.at(x + it * 8 * u, y + 52 * u)) }
        return rows >= 4 && under
    }

    /** A pale capsule wider than a pig: where a pig has ended, it has a darker rim of its own tint on both sides. */
    private fun pipe(im: PfImage, l: PfLayout, x: Float, y: Float): Boolean {
        val u = l.u; var n = 0
        for (j in -3..1) {
            val yy = y + j * 12 * u
            val mid = minOf(PfColor.lum(im.at(x - 24 * u, yy)), PfColor.lum(im.at(x + 34 * u, yy)))
            fun rim(c: Int) = PfColor.b(c) - PfColor.r(c) in 35..95 && abs(PfColor.r(c) - PfColor.g(c)) < 25 && PfColor.lum(c) in 85..190
            val inner = im.at(x + 34 * u, yy)
            if (mid > 145 && PfColor.b(inner) - PfColor.r(inner) in 4..66 && intArrayOf(-1, 1).all { s -> intArrayOf(44, 48, 52, 56).any { d -> im.at(x + s * d * u, yy).let { rim(it) && PfColor.lum(it) + 12 < mid } } }) n++
        }
        return n >= 3
    }

    private fun count(im: PfImage, l: PfLayout, x: Float, y: Float) = digits.find(im, x, y - 26 * l.u, 40 * l.u, 100 * l.u, 14 * l.u, 34 * l.u)?.value ?: 0

    /** A light head and a brown handle on open floor. */
    private fun hammer(im: PfImage, l: PfLayout, x: Float, y: Float): Boolean {
        var head = 0; var handle = 0
        for (i in -6..6) for (j in -6..6) {
            val c = im.at(x + i * 7 * l.u, y + j * 7 * l.u)
            if (PfColor.lum(c) > 165 && PfColor.chroma(c) < 60) head++
            if (PfPieceFinder.planks(c)) handle++
        }
        return head >= 17 && handle >= 8
    }

    private fun violet(c: Int) = abs(PfColor.r(c) - PfColor.g(c)) <= 16 && PfColor.b(c) - PfColor.r(c) in 42..100 && PfColor.r(c) in 70..185

    /** How much floor shows where the body of a pig would be, in percent. */
    private fun floorShare(im: PfImage, l: PfLayout, x: Float, y: Float): Int {
        var n = 0
        for (i in -4..4) for (j in -3..5) if (floor(im.at(x + i * 9 * l.u, y + j * 9 * l.u), l)) n++
        return n * 100 / 81
    }

    /** The floor, also where a shadow falls on it. */
    private fun floor(c: Int, l: PfLayout) = PfColor.gap(c, l.floor) < 26

    /**
     * True when floor shows between this place and the ones beside it. The booster buttons at the
     * bottom, and any other bar across the screen, cover that.
     */
    private fun clear(im: PfImage, l: PfLayout, x: Float, y: Float): Boolean {
        val u = l.u
        if (y + 60 * u > im.h) return false
        return listOf(-75f to -48f, 75f to -48f, -75f to 52f, 75f to 52f).count { (a, b) -> floor(im.at(x + a * u, y + b * u), l) } >= 3
    }

    /** Colour of a dimmed pig, or null when the place is not one even shade. As in the reader. */
    private fun body(im: PfImage, l: PfLayout, x: Float, y: Float): Int? {
        val u = l.u; val buf = IntArray(60); var n = 0
        for (i in -4..5) for (j in 0..2) buf[n++] = im.at(x + i * 6 * u, y + (36 + j * 5) * u)
        for (i in 0..4) for (j in 0..2) { buf[n++] = im.at(x - (38 - i) * u, y + (4 + j * 8) * u); buf[n++] = im.at(x + (38 - i) * u, y + (4 + j * 8) * u) }
        val mid = PfColor.median(buf, n) and 0xffffff
        return mid.takeIf { PfColor.gap(it, l.floor) >= 14 && buf.count { b -> PfColor.distance(b, it) < 26f } >= n * 6 / 10 }
    }

    private companion object { const val FRONT = 121 }
}
