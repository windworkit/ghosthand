package com.ghosthand.app.vision

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** Draws boards and numbers with the measured look of the game. */
class PixelFlowPaint(val w: Int = 720, val h: Int = 1680, val slotY: Float = 1020f, val u: Float = .85f, background: Int = 0x4d4d69) {
    val px = IntArray(w * h) { background }
    val cx = w / 2f

    class Block(val c: Int, val r: Int, val w: Int, val h: Int, val rgb: Int, val hits: Int?)

    fun rect(x0: Float, y0: Float, x1: Float, y1: Float, c: Int) {
        for (y in y0.roundToInt().coerceAtLeast(0) until y1.roundToInt().coerceAtMost(h)) for (x in x0.roundToInt().coerceAtLeast(0) until x1.roundToInt().coerceAtMost(w)) px[y * w + x] = c
    }

    /** The shade map at a point between its samples, so that contours come out smooth. */
    private fun shade(map: String, x: Float, y: Float): Float {
        val cx = x.coerceIn(0f, PfDigits.W - 1f); val cy = y.coerceIn(0f, PfDigits.H - 1f); val i = cx.toInt().coerceAtMost(PfDigits.W - 2); val j = cy.toInt().coerceAtMost(PfDigits.H - 2)
        fun p(a: Int, b: Int) = (map[b * PfDigits.W + a] - '0').toFloat()
        val tx = cx - i; val ty = cy - j
        return (p(i, j) * (1 - tx) + p(i + 1, j) * tx) * (1 - ty) + (p(i, j + 1) * (1 - tx) + p(i + 1, j + 1) * tx) * ty
    }

    /** White digits [size] pixels tall in a dark outline, turned by [tilt] degrees around ([x], [y]). */
    fun number(text: String, x: Float, y: Float, size: Float, tilt: Float = 0f) {
        val maps = text.map { PfDigits.MAPS[it - '0'] }; val gap = .15f
        val wide = maps.sumOf { it.second.toDouble() }.toFloat() + gap * (maps.size - 1)
        val s = sin(tilt * PI / 180).toFloat(); val c = cos(tilt * PI / 180).toFloat()
        fun ink(px: Float, py: Float): Boolean {
            val a = (px * c + py * s) / size + wide / 2; val b = (-px * s + py * c) / size + .5f
            if (b < 0 || b >= 1) return false
            var left = 0f
            for ((map, w) in maps) {
                if (a >= left && a < left + w) return shade(map, (a - left) / w * PfDigits.W - .5f, b * PfDigits.H - .5f) >= 4.5f
                left += w + gap
            }
            return false
        }
        val reach = (size * wide + size).toInt(); val rim = (size * .13f).coerceAtLeast(1.6f); val x0 = x.toInt(); val y0 = y.toInt()
        val on = Array(2 * reach + 1) { j -> FloatArray(2 * reach + 1) { i ->
            var n = 0
            for (k in 0 until 9) if (ink(x0 + i - reach + (k % 3 + .5f) / 3 - x, y0 + j - reach + (k / 3 + .5f) / 3 - y)) n++
            n / 9f
        } }
        val far = rim.toInt() + 1
        for (j in far..2 * reach - far) for (i in far..2 * reach - far) {
            val py = y0 + j - reach; val qx = x0 + i - reach
            if (py !in 0 until h || qx !in 0 until w) continue
            var near = false
            for (dj in -far..far) for (di in -far..far) if (on[j + dj][i + di] > .5f && hypot(di.toFloat(), dj.toFloat()) <= rim) near = true
            if (!near && on[j][i] == 0f) continue
            val v = (255 * on[j][i]).toInt(); px[py * w + qx] = v * 0x10101
        }
    }

    /** Belt edge, slots and a centred picture of cubes [cell] units wide; -1 is empty. */
    fun scene(cells: Array<IntArray>, cell: Float, blocks: List<Block> = emptyList()) {
        rect(cx - 400 * u, slotY - 275 * u, cx + 400 * u, slotY - 195 * u, 0x504f77)
        rect(cx - 400 * u, slotY - 196 * u, cx + 400 * u, slotY - 190 * u, 0xf4ffff)
        for (i in -2..2) rect(cx + (i * 149.6f - 61.5f) * u, slotY - 58 * u, cx + (i * 149.6f + 61.5f) * u, slotY + 58 * u, 0x33334f)
        val cw = cell * u; val ch = cw * .94f; val rows = cells.size; val cols = cells[0].size
        val x0 = cx - cols * cw / 2; val y0 = slotY - 650 * u - rows * ch / 2
        fun box(c: Int, r: Int, w: Int, h: Int, rgb: Int) {
            rect(x0 + c * cw, y0 + r * ch, x0 + (c + w) * cw, y0 + (r + h) * ch, 0x18181c)
            rect(x0 + c * cw + 1, y0 + r * ch + 1, x0 + (c + w) * cw - 1, y0 + (r + h) * ch - 1, rgb)
        }
        for (r in 0 until rows) for (c in 0 until cols) if (cells[r][c] >= 0) box(c, r, 1, 1, cells[r][c])
        for (b in blocks) {
            box(b.c, b.r, b.w, b.h, b.rgb)
            val size = ch * when (minOf(b.w, b.h)) { 1 -> .76f; 2, 3 -> .95f; else -> 1.45f }
            if (b.hits != null) number("${b.hits}", x0 + (b.c + b.w / 2f) * cw, y0 + (b.r + b.h / 2f - .11f) * ch, size)
        }
    }

    fun image(dim: Float = 1f) = PfImage(IntArray(px.size) { i -> listOf(16, 8, 0).sumOf { b -> ((px[i] shr b and 255) * dim).toInt() shl b } }, w, h)
}
