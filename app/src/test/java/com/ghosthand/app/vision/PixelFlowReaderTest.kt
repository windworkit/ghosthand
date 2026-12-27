package com.ghosthand.app.vision

import com.ghosthand.app.solver.PfTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

/** A board painted with the positions and colours measured from real screenshots. */
class PixelFlowReaderTest {
    private val floor = 0x4d4d69; private val slot = 0x33334f; private val belt = 0x504f77
    private val white = 0xfbfdfc; private val red = 0xa62626; private val cyan = 0x3fd0ea; private val purple = 0x7d32ea
    private val colors = listOf(white, red, cyan, purple)

    private inner class Paint(val w: Int, val h: Int, val slotY: Float, val u: Float, val dim: Float = 1f) {
        val px = IntArray(w * h) { floor }; val cx = w / 2f
        fun rect(x0: Float, y0: Float, x1: Float, y1: Float, c: Int) {
            for (y in y0.roundToInt().coerceAtLeast(0) until y1.roundToInt().coerceAtMost(h)) for (x in x0.roundToInt().coerceAtLeast(0) until x1.roundToInt().coerceAtMost(w)) px[y * w + x] = c
        }
        fun box(x: Float, y: Float, rx: Float, ry: Float, c: Int) = rect(x - rx * u, y - ry * u, x + rx * u, y + ry * u, c)
        fun pig(x: Float, y: Float, c: Int, hidden: Boolean = false, front: Boolean = true) {
            box(x, y + 12 * u, 47f, 62f, 0x101018); box(x, y + 12 * u, 43f, 58f, c)
            if (front || hidden) { box(x, y, 30f, 15f, 0x000000); for (k in if (hidden) listOf(0) else listOf(-1, 1)) box(x + k * 14 * u, y, 9f, 10f, 0xffffff) }
        }
        fun scene(cells: Array<IntArray>, cell: Float) {
            rect(cx - 400 * u, slotY - 275 * u, cx + 400 * u, slotY - 195 * u, belt)
            rect(cx - 400 * u, slotY - 196 * u, cx + 400 * u, slotY - 190 * u, 0xf4ffff)
            for (i in -2..2) box(cx + i * 149.6f * u, slotY, 61.5f, 58f, slot)
            val cw = cell * u; val ch = cw * .935f; val rows = cells.size; val cols = cells[0].size
            val x0 = cx - cols * cw / 2; val y0 = slotY - 650 * u - rows * ch / 2
            for (r in 0 until rows) for (c in 0 until cols) if (cells[r][c] >= 0) {
                rect(x0 + c * cw, y0 + r * ch, x0 + (c + 1) * cw, y0 + (r + 1) * ch, 0x18181c)
                val g = maxOf(1f, 1.2f * u)
                rect(x0 + c * cw + g, y0 + r * ch + g, x0 + (c + 1) * cw - g, y0 + (r + 1) * ch - g, colors[cells[r][c]])
            }
        }
        fun image() = PfImage(IntArray(px.size) { i -> listOf(16, 8, 0).sumOf { b -> ((px[i] shr b and 255) * dim).toInt() shl b } }, w, h)
    }

    private fun picture(n: Int) = Array(n) { r -> IntArray(n) { c -> if ((r - n / 2) * (r - n / 2) + (c - n / 2) * (c - n / 2) > n * n / 4) -1 else (r / 3 + c / 4) % 4 } }

    @Test fun readsLayoutGridAndColoursAtCoverScreenShape() {
        for (n in listOf(20, 29, 36)) {
            val p = Paint(720, 1680, 1020f, .85f); val pic = picture(n)
            p.scene(pic, 540f / n)
            for (c in 0..3) p.pig(p.cx + (c - 1.5f) * 150 * p.u, p.slotY + 116 * p.u, colors[c])
            val im = p.image(); val reader = PixelFlowReader()
            val l = reader.findLayout(im); assertNotNull("layout n=$n", l); l!!
            assertTrue("unit ${l.u}", abs(l.u - p.u) < .02f); assertTrue("slot ${l.slotY}", abs(l.slotY - p.slotY) < 4)
            val g = reader.findGrid(im, l); assertNotNull("grid n=$n", g); g!!
            assertTrue("n=$n cell ${g.cw}", abs(g.cw - 540f / n * p.u) < .35f)
            val raw = reader.readCells(im, l, g); val scene = reader.readPigs(im, l)
            assertEquals(4, scene.columns.size); assertTrue(scene.slots.all { it == null })
            val pal = PfPalette().also { it.learn(raw) }
            assertEquals(listOf(0, 1, 2, 3), scene.columns.map { pal.pig(it[0].rgb) })
            val got = IntArray(4); for (v in raw) pal.cube(v).toInt().let { if (it >= 0) got[it]++ }
            val want = IntArray(4); pic.forEach { r -> r.forEach { if (it >= 0) want[it]++ } }
            for (k in 0..3) assertTrue("n=$n colour $k ${got[k]} vs ${want[k]}", abs(got[k] - want[k]) <= want[k] / 25 + 1)
            assertEquals(0, raw.count { pal.cube(it) == PfTrack.BLOCK })
        }
    }

    @Test fun seesParkedHiddenAndLinkedPigs() {
        val p = Paint(720, 1560, 1000f, .85f); p.scene(picture(24), 22.5f)
        val y = p.slotY + 116 * p.u; val x = { c: Int -> p.cx + (c - 1.5f) * 150 * p.u }
        p.box((x(0) + x(1)) / 2, y + 10 * p.u, 60f, 14f, red)
        for (c in 0..3) p.pig(x(c), y, colors[c])
        p.pig(x(1), y + 152 * p.u, 0x7069ca, hidden = true); p.pig(x(2), y + 152 * p.u, red, front = false)
        p.pig(p.cx - 2 * 149.6f * p.u, p.slotY - 42 * p.u, cyan)
        val im = p.image(); val r = PixelFlowReader(); val l = r.findLayout(im)!!; val s = r.readPigs(im, l)
        assertEquals(listOf(true, false, false, false, false), s.slots.map { it != null })
        assertTrue(s.columns[0][0].linkRight); assertTrue(!s.columns[2][0].linkRight)
        assertTrue(s.columns[1][1].hidden); assertTrue(!s.columns[2][1].hidden)
        assertEquals(listOf(1, 2, 2, 1), s.columns.map { it.size })
    }

    @Test fun aDialogOrAnotherScreenIsNotABoard() {
        val p = Paint(720, 1680, 1020f, .85f, dim = .45f); p.scene(picture(20), 27f)
        assertNull(PixelFlowReader().findLayout(p.image()))
        assertNull(PixelFlowReader().findLayout(PfImage(IntArray(720 * 1680) { 0xffffff }, 720, 1680)))
    }
}
