package com.ghosthand.app.agent

import com.ghosthand.app.fixtures.Fixtures
import com.ghosthand.app.vision.Frame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class CloseIconFinderTest {
    private val w = 1080; private val h = 2520

    private fun canvas(bg: Int) = IntArray(w * h) { bg }
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    /** Thick line from (x0,y0) to (x1,y1). */
    private fun line(px: IntArray, x0: Int, y0: Int, x1: Int, y1: Int, t: Float, c: Int) {
        val minX = minOf(x0, x1) - t.toInt() - 1; val maxX = maxOf(x0, x1) + t.toInt() + 1
        val minY = minOf(y0, y1) - t.toInt() - 1; val maxY = maxOf(y0, y1) + t.toInt() + 1
        val dx = (x1 - x0).toFloat(); val dy = (y1 - y0).toFloat(); val len = hypot(dx, dy)
        for (y in minY..maxY) for (x in minX..maxX) {
            val u = ((x - x0) * dx + (y - y0) * dy) / (len * len)
            if (u < 0f || u > 1f) continue
            val d = abs((x - x0) * dy - (y - y0) * dx) / len
            if (d <= t / 2) px[y * w + x] = c
        }
    }
    private fun cross(px: IntArray, cx: Int, cy: Int, s: Int, t: Float, c: Int) {
        line(px, cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2, t, c)
        line(px, cx - s / 2, cy + s / 2, cx + s / 2, cy - s / 2, t, c)
    }
    private fun disc(px: IntArray, cx: Int, cy: Int, r: Int, c: Int) {
        for (y in cy - r..cy + r) for (x in cx - r..cx + r) if (hypot((x - cx).toFloat(), (y - cy).toFloat()) <= r) px[y * w + x] = c
    }

    @Test fun bareGreyXTopRightOnWhite() {
        val px = canvas(rgb(250, 250, 250)); cross(px, 1010, 160, 44, 6f, rgb(90, 90, 90))
        val hit = CloseIconFinder.find(Frame(w, h, px))
        assertNotNull(hit); assertEquals(1010f, hit!!.x, 6f); assertEquals(160f, hit.y, 6f)
    }

    @Test fun whiteXTopLeftOnDarkVideo() {
        val px = canvas(rgb(20, 22, 30)); cross(px, 70, 230, 36, 5f, rgb(240, 240, 240))
        assertNotNull(CloseIconFinder.find(Frame(w, h, px)))
    }

    @Test fun circledXTopRight() {
        val px = canvas(rgb(200, 220, 240)); disc(px, 1000, 200, 34, rgb(40, 40, 40)); cross(px, 1000, 200, 30, 5f, rgb(255, 255, 255))
        val hit = CloseIconFinder.find(Frame(w, h, px))
        assertNotNull(hit); assertEquals("circle_x", hit!!.kind)
    }

    @Test fun rejectsPlusRingSquareAndMidScreenX() {
        val px = canvas(rgb(250, 250, 250))
        line(px, 990, 160, 1040, 160, 6f, rgb(60, 60, 60)); line(px, 1015, 135, 1015, 185, 6f, rgb(60, 60, 60)) // plus
        assertNull(CloseIconFinder.find(Frame(w, h, px)))
        val ring = canvas(rgb(250, 250, 250)); disc(ring, 70, 200, 30, rgb(60, 60, 60)); disc(ring, 70, 200, 24, rgb(250, 250, 250))
        assertNull(CloseIconFinder.find(Frame(w, h, ring)))
        val sq = canvas(rgb(250, 250, 250)); for (y in 150..200) for (x in 990..1040) sq[y * w + x] = rgb(60, 60, 60)
        assertNull(CloseIconFinder.find(Frame(w, h, sq)))
        val mid = canvas(rgb(250, 250, 250)); cross(mid, 540, 1200, 44, 6f, rgb(60, 60, 60))
        assertNull(CloseIconFinder.find(Frame(w, h, mid)))
    }

    @Test fun bottomRightCloseIconIsFoundButBottomCenterIsNot() {
        val px = canvas(rgb(250, 250, 250))
        cross(px, w - 70, h - 160, 44, 6f, rgb(90, 90, 90))
        val hit = CloseIconFinder.find(Frame(w, h, px))
        assertNotNull(hit)
        assertEquals((w - 70).toFloat(), hit!!.x, 6f)
        assertEquals((h - 160).toFloat(), hit.y, 6f)

        val center = canvas(rgb(250, 250, 250))
        cross(center, w / 2, h - 160, 44, 6f, rgb(90, 90, 90))
        assertNull(CloseIconFinder.find(Frame(w, h, center)))
    }

    @Test fun twoCandidatesMeansNoTap() {
        val px = canvas(rgb(250, 250, 250)); cross(px, 1010, 160, 44, 6f, rgb(90, 90, 90)); cross(px, 70, 160, 44, 6f, rgb(90, 90, 90))
        assertNull(CloseIconFinder.find(Frame(w, h, px)))
    }

    @Test fun nothingOnAnyRealWoodokuFrame() {
        for (name in Fixtures.names()) {
            val hit = CloseIconFinder.find(Fixtures.frame(name))
            assertNull("$name: unexpected close icon $hit", hit)
        }
    }
}
