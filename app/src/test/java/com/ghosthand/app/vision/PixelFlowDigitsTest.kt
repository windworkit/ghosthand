package com.ghosthand.app.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PixelFlowDigitsTest {
    private val bodies = listOf(0x3c3c42, 0xf4db60, 0xfbfdfc, 0x3fd0ea, 0xbf3228)

    private fun picture(text: String, size: Float, tilt: Float, body: Int): PfImage {
        val p = PixelFlowPaint(220, 160, background = body)
        p.number(text, 110.3f, 80.4f, size, tilt); return p.image()
    }

    @Test fun readsNumbersAtManySizesAndTilts() {
        val d = PfDigits(); var right = 0; var missed = 0; val wrong = ArrayList<String>(); val upright = ArrayList<String>()
        val numbers = (0..60).toList() + listOf(75, 80, 99, 100, 118, 120, 250, 347, 906, 999)
        for ((i, n) in numbers.withIndex()) for (size in listOf(12f, 16f, 24f, 34f, 45f)) for (tilt in listOf(-14f, -8f, 0f, 8f, 14f)) {
            val got = d.read(picture("$n", size, tilt, bodies[i % bodies.size]), 110f, 80f, size, size * 2.9f)
            when (got) { n -> right++; null -> { missed++; if (tilt == 0f && size >= 24f) upright += "$n@$size" }; else -> wrong += "$n@$size/$tilt=$got" }
        }
        println("PF digits right $right missed $missed wrong $wrong upright missed $upright")
        assertEquals(emptyList<String>(), wrong); assertEquals(emptyList<String>(), upright)
        assertTrue("$right of ${right + missed}", right >= (right + missed) * .95)
    }

    @Test fun refusesWhatIsNoNumberOrOnlyPartOfOne() {
        val d = PfDigits()
        assertNull(d.read(PixelFlowPaint(220, 160).image(), 110f, 80f, 24f, 70f))
        val box = PixelFlowPaint(220, 160); box.rect(95f, 64f, 125f, 96f, 0); box.rect(100f, 68f, 118f, 92f, 0xffffff)
        assertNull(d.read(box.image(), 110f, 80f, 24f, 70f))
        // Half of "20" covered: the "0" alone stands off the middle.
        val half = PixelFlowPaint(220, 160); half.number("20", 110f, 80f, 24f); half.rect(80f, 60f, 109f, 100f, 0x3fd0ea)
        assertNull(d.read(half.image(), 110f, 80f, 24f, 70f))
        assertNull(d.read(picture("1234", 24f, 0f, 0x3c3c42), 110f, 80f, 24f, 110f))
    }
}
