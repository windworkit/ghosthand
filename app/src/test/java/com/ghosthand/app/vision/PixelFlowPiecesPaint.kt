package com.ghosthand.app.vision

import kotlin.math.abs
import kotlin.math.hypot

/** Draws the special pieces with the look they have in recordings of the game. Places are in cells of the picture. */
class PixelFlowPiecesPaint(private val cells: Array<IntArray>, private val cell: Float = 30f) {
    val p = PixelFlowPaint()
    private val u = p.u; private val cw = cell * u; private val ch = cw * .94f
    private val x0 = p.cx - cells[0].size * cw / 2; private val y0 = p.slotY - 650 * u - cells.size * ch / 2
    val layout = PfLayout(p.cx, p.slotY, 149.6f * u, FLOOR, 60)
    init { p.scene(cells, cell) }

    private fun X(c: Float) = x0 + c * cw
    private fun Y(r: Float) = y0 + r * ch
    /** Paints every pixel of a box, given in cells, whose place in the box has a colour. */
    private fun shape(c0: Float, r0: Float, c1: Float, r1: Float, color: (Float, Float) -> Int?) {
        for (y in Y(r0).toInt()..Y(r1).toInt()) for (x in X(c0).toInt()..X(c1).toInt()) color((x + .5f - x0) / cw, (y + .5f - y0) / ch)?.let { p.px[y * p.w + x] = it }
    }
    private fun clear(c: Int, r: Int, w: Int, h: Int) = p.rect(X(c.toFloat()) - 1, Y(r.toFloat()) - 1, X((c + w).toFloat()) + 1, Y((r + h).toFloat()) + 1, FLOOR)

    /** Two cells wide, [n] long, its head at the far (right or lower) end. */
    fun gate(c: Int, r: Int, n: Int, across: Boolean, rgb: Int) {
        if (across) clear(c, r, n, 2) else clear(c, r, 2, n)
        val mid = (if (across) r else c) + 1f; val from = (if (across) c else r).toFloat(); val to = from + n
        shape(c - .1f, r - .1f, (if (across) to else c + 2f) + .1f, (if (across) r + 2f else to) + .1f) { x, y ->
            val along = if (across) x else y; val off = abs((if (across) y else x) - mid); val head = along > to - 1.4f; val half = if (head) .92f else .74f
            when { along < from || along > to || off > half -> null; off > half - .1f || along > to - .1f || along < from + .1f -> INK
                !head && (to - along) % 3f > 1.5f && (to - along) % 3f < 3f -> 0xf8ebfc; else -> rgb }
        }
    }

    /** A tube along crossings given as (column, row) corners, its nest at the last one. */
    fun snake(path: List<Pair<Int, Int>>, rgb: Int) {
        val pts = path.zipWithNext().flatMap { (a, b) -> val n = maxOf(abs(a.first - b.first), abs(a.second - b.second)) * 8; (0..n).map { a.first + (b.first - a.first) * it / n.toFloat() to a.second + (b.second - a.second) * it / n.toFloat() } }
        val c0 = path.minOf { it.first }; val c1 = path.maxOf { it.first }; val r0 = path.minOf { it.second }; val r1 = path.maxOf { it.second }
        for (q in pts) clear((q.first - .99f).toInt().coerceAtLeast(c0 - 1), (q.second - .99f).toInt().coerceAtLeast(r0 - 1), 2, 2)
        shape(c0 - 1f, r0 - 1f, c1 + 1f, r1 + 1f) { x, y ->
            val d = pts.minOf { hypot(it.first - x, it.second - y) }; val e = path.last().let { maxOf(abs(it.first - x), abs(it.second - y)) }
            if (e < .82f) rgb else if (e < .94f) INK else if (d < .68f) rgb else if (d < .8f) INK else null
        }
    }

    /** Posts two cells wide and tall, a dark line between them. */
    fun wall(c: Int, r: Int, n: Int) {
        clear(c, r, 2, n)
        shape(c.toFloat(), r.toFloat(), c + 2f, (r + n).toFloat()) { x, y ->
            val off = abs(x - c - 1f); val k = (y - r + .1f) % 2f
            when { off > .95f -> null; off > .85f -> INK; k < .2f -> 0x6b3f23; off > .5f -> 0xab7a60; else -> 0xe0b989 }
        }
    }

    fun question(c: Int, r: Int, base: Int = 0x74779a) {
        p.rect(X(c.toFloat()), Y(r.toFloat()), X(c + 1f), Y(r + 1f), 0x5d6088)
        p.rect(X(c.toFloat()) + 1, Y(r.toFloat()) + 1, X(c + 1f) - 1, Y(r + 1f) - 1, base)
        val ink = setOf(23 + 4, 28, 29, 30, 38, 39, 42, 43, 54, 55, 66, 67, 76, 77, 78, 87, 88, 89, 99, 100, 112, 113)
        shape(c.toFloat(), r.toFloat(), c + .99f, r + .99f) { x, y -> val a = ((x - c) * 12).toInt(); val b = ((y - r) * 12).toInt(); if (b * 12 + a in ink) 0xb4b8d8 else null }
    }

    /** Two by two cells. */
    fun key(c: Int, r: Int) {
        clear(c, r, 2, 2)
        fun gold(x: Float, y: Float, grow: Float): Boolean {
            val d = hypot(x, y - .46f)
            return d in (.25f - grow)..(.72f + grow) || abs(x) < .18f + grow && y in .9f..(1.72f + grow) || x in 0f..(.48f + grow) && y in (1.45f - grow)..(1.72f + grow)
        }
        shape(c.toFloat(), r - .4f, c + 2f, r + 2f) { a, b -> val x = a - c - 1; val y = b - r; if (gold(x, y, 0f)) 0xdec672 else if (gold(x, y, .1f)) INK else null }
    }

    fun pipe(c: Int, r: Int, rgb: Int, n: Int) {
        p.rect(X(c.toFloat()), Y(r.toFloat()), X(c + 3f), Y(r + 3f), INK)
        p.rect(X(c.toFloat()) + 1, Y(r.toFloat()) + 1, X(c + 3f) - 1, Y(r + 3f) - 1, rgb)
        shape(c.toFloat(), r - .2f, c + 3f, r + 2f) { x, y -> val d = maxOf(abs(x - c - 1.5f), abs(y - r - .55f)); if (d in .72f..(.84f)) INK else null }
        p.number("$n", X(c + 1.5f), Y(r + 2.1f), ch * .95f)
    }

    fun slab(c: Int, r: Int, w: Int, h: Int, n: Int, wood: Boolean) {
        p.rect(X(c.toFloat()), Y(r.toFloat()), X((c + w).toFloat()), Y((r + h).toFloat()), if (wood) 0xb77c4c else 0xa0eefa)
        for (j in 0 until h * 2) if (wood && j % 4 == 0) p.rect(X(c.toFloat()), Y(r + j / 2f), X((c + w).toFloat()), Y(r + j / 2f) + 1, 0x8c592e)
        if (!wood) for (i in 1 until w) p.rect(X((c + i).toFloat()), Y(r.toFloat()), X((c + i).toFloat()) + 1, Y((r + h).toFloat()), 0xb4f4fd)
        p.number("$n", X(c + w / 2f), Y(r + h / 2f), ch * 1.9f)
    }

    /** A tray of 2 x 2 eggs, four cells wide and tall; a missing egg is null. */
    fun eggs(c: Int, r: Int, rgb: List<Int?>) {
        p.rect(X(c.toFloat()), Y(r.toFloat()), X(c + 4f), Y(r + 4f), INK); p.rect(X(c.toFloat()) + 2, Y(r.toFloat()) + 2, X(c + 4f) - 2, Y(r + 4f) - 2, 0xc9ccec)
        rgb.forEachIndexed { k, color -> if (color != null) {
            val mx = c + 1f + k % 2 * 2; val my = r + 1f + k / 2 * 2
            shape(mx - 1, my - 1, mx + 1, my + 1) { x, y -> val d = hypot((x - mx) / .78f, (y - my) / .92f); if (d < .88f) color else if (d < 1f) INK else null }
        } }
    }

    // ---- queue --------------------------------------------------------------------------------

    private fun qx(c: Int, n: Int) = p.cx + (c - (n - 1) / 2f) * 150 * u
    private fun qy(row: Int) = p.slotY + (121 + row * 152) * u
    private fun oval(x: Float, y: Float, a: Float, b: Float, rgb: Int) {
        for (j in (-b * u).toInt()..(b * u).toInt()) for (i in (-a * u).toInt()..(a * u).toInt()) {
            val e = (i / (a * u)).let { it * it * it * it } + (j / (b * u)).let { it * it * it * it }
            if (e <= 1) p.px[(y + j).toInt() * p.w + (x + i).toInt()] = if (e > .8f) INK else rgb
        }
    }
    private fun dim(c: Int) = listOf(16, 8, 0).sumOf { ((c shr it and 255) * 3 / 4 + 40).coerceAtMost(255) shl it }

    fun pig(c: Int, n: Int, row: Int, rgb: Int, ammo: Int) {
        val x = qx(c, n); val y = qy(row); oval(x, y + 14 * u, 47f, 52f, if (row == 0) rgb else dim(rgb))
        if (row == 0) p.number("$ammo", x, y + 6 * u, 32 * u)
    }
    fun hiddenPig(c: Int, n: Int, row: Int) { val x = qx(c, n); val y = qy(row); oval(x, y + 14 * u, 47f, 52f, 0x7e78c8); p.rect(x - 6 * u, y - 16 * u, x + 8 * u, y + 20 * u, 0xf4f4fc) }
    fun frozen(c: Int, n: Int, row: Int) { val x = qx(c, n); val y = qy(row); oval(x, y + 14 * u, 47f, 52f, 0xb4eeea); p.rect(x - 8 * u, y - 10 * u, x + 8 * u, y + 20 * u, 0x7fb2cc) }
    fun lock(c: Int, n: Int, row: Int) {
        val x = qx(c, n); val y = qy(row)
        oval(x, y - 30 * u, 26f, 24f, 0xc0a064); oval(x, y - 26 * u, 14f, 16f, FLOOR)
        oval(x, y + 20 * u, 50f, 44f, 0xdec672); p.rect(x - 9 * u, y - 4 * u, x + 9 * u, y + 36 * u, 0x3f3328)
    }
    fun pigPipe(c: Int, n: Int, row: Int, count: Int) { val x = qx(c, n); val y = qy(row); oval(x, y + 20 * u, 61f, 100f, 0x777db2); oval(x, y + 12 * u, 46f, 88f, 0xd2dcfa); p.number("$count", x, y - 46 * u, 40 * u) }
    fun hammer(c: Int, n: Int, row: Int) { val x = qx(c, n); val y = qy(row); p.rect(x - 36 * u, y - 36 * u, x + 4 * u, y + 22 * u, 0xd4d8e4); p.rect(x + 4 * u, y - 12 * u, x + 46 * u, y + 8 * u, 0xb77c4c) }
    /** The round buttons and the blue bar at the bottom of the screen, a padlock on each. */
    fun boosters() {
        p.rect(0f, p.slotY + 560 * u, p.w.toFloat(), p.h.toFloat(), 0x73afea)
        for (i in 0..3) { val x = p.cx + (i - 1.5f) * 150 * u; val y = p.slotY + 540 * u; oval(x, y, 76f, 76f, 0xb8c4dc); oval(x, y + 10 * u, 28f, 24f, 0xf4f8ff) }
    }

    companion object { const val FLOOR = 0x4d4d69; const val INK = 0x18181c }
}
