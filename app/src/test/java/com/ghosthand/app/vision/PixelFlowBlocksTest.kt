package com.ghosthand.app.vision

import com.ghosthand.app.vision.PixelFlowPaint.Block
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PixelFlowBlocksTest {
    private val colors = listOf(0xfbfdfc, 0xa62626, 0x3fd0ea, 0x7d32ea, 0x44444a, 0xf4db60)
    private val n = 24
    private fun picture() = Array(n) { r -> IntArray(n) { c -> colors[(r / 3 + c / 4) % colors.size] } }

    private fun check(blocks: List<Block>, expect: List<Block> = blocks, cells: Array<IntArray> = picture()) {
        val p = PixelFlowPaint(); p.scene(cells, 540f / n, blocks)
        val im = p.image(); val r = PixelFlowReader(); val l = r.findLayout(im)!!
        val g = r.findGrid(im, l); assertNotNull(g); g!!
        assertTrue("cell ${g.cw}", abs(g.cw - 540f / n * p.u) < .2f)
        // The lattice may begin with empty lanes.
        val left = Math.round((p.cx - 270 * p.u - g.x0) / g.cw); val top = Math.round((p.slotY - 650 * p.u - n * 540f / n * p.u * .94f / 2 - g.y0) / g.ch)
        val raw = r.readCells(im, l, g); val got = r.readBlocks(im, l, g, raw)
        fun text(c: Int, r: Int, w: Int, h: Int, hits: Int) = "($c,$r ${w}x$h =$hits)"
        assertEquals(expect.map { text(it.c, it.r, it.w, it.h, it.hits!!) }.sorted(), got.map { text(it.c - left, it.r - top, it.w, it.h, it.hits) }.sorted())
        for (b in expect) for (y in b.r until b.r + b.h) for (x in b.c until b.c + b.w) assertEquals(b.rgb, raw[(top + y) * g.cols + left + x])
    }

    @Test fun readsBlocksOfAllSizesAmongCubes() = check(listOf(
        Block(1, 1, 2, 2, 0x44444a, 5), Block(5, 1, 1, 2, 0xbf3228, 2), Block(8, 1, 2, 1, 0xbf3228, 10), Block(12, 2, 4, 4, 0xf4d2fb, 14),
        Block(18, 1, 4, 1, 0x7d5d42, 5), Block(1, 6, 1, 3, 0xf4db60, 4), Block(4, 8, 4, 2, 0x9949f4, 12), Block(10, 9, 2, 4, 0xe476c8, 8),
        Block(15, 10, 3, 3, 0x60a6f7, 27), Block(20, 8, 2, 2, 0xfbfdfc, 3), Block(2, 14, 3, 1, 0x44444a, 9), Block(8, 16, 4, 4, 0x3fd0ea, 120)))

    @Test fun findsTheCubeSpacingWhenBlocksCoverMostOfThePicture() {
        // Neighbours alike in colour, as in the game's dark frames.
        val many = (0 until 12).flatMap { y -> (0 until 8).map { x -> Block(2 * x, 2 * y, 2, 2, listOf(0x44444a, 0xe4953a, 0xbf3228)[(x + y / 2) % 3], 1 + (x + y) % 9) } }
        check(many)
    }

    @Test fun plainBoardsHaveNoBlocks() {
        for (seed in 0..5) check(emptyList(), cells = Array(n) { r -> IntArray(n) { c -> if ((r * 7 + c * 5 + seed) % 11 == 0) -1 else colors[(r * r * 3 + c * (seed + 2) + r * c) % colors.size] } })
    }

    @Test fun aDialogHidesTheBoard() {
        val p = PixelFlowPaint(); p.scene(picture(), 540f / n, listOf(Block(1, 1, 2, 2, 0x44444a, 5)))
        assertNull(PixelFlowReader().findLayout(p.image(.45f)))
    }

    @Test fun aReusedPixelBufferDoesNotBringBackOldBlocks() {
        val a = PixelFlowPaint(); a.scene(picture(), 540f / n, listOf(Block(1, 1, 2, 2, 0x44444a, 5))); val b = PixelFlowPaint(); b.scene(picture(), 540f / n)
        val r = PixelFlowReader(); val one = a.image(); val l = r.findLayout(one)!!; val g = r.findGrid(one, l)!!
        assertEquals(1, r.readBlocks(one, l, g, r.readCells(one, l, g)).size)
        b.image().argb.copyInto(one.argb); val two = PfImage(one.argb, one.w, one.h)
        assertEquals(0, r.readBlocks(two, l, g, r.readCells(two, l, g)).size)
    }
}
