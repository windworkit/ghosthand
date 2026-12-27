package com.ghosthand.app.agent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PixelFlowTapsTest {
    private val three = listOf(.1f to .8f, .5f to .8f, .9f to .8f)

    @Test fun reportsEachTap() = runBlocking {
        val b = TapBurst(three)
        assertEquals(TapBurst.State.WAITING, b.state(0))
        b.down(0, 100); assertEquals(100L, b.downAt(0)); assertEquals(TapBurst.State.DOWN, b.state(0))
        b.up(0, true); b.down(1, 170); b.up(1, false)
        assertFalse(b.finished)
        b.finish()
        assertTrue(b.finished)
        assertEquals(listOf(true, false, false), b.await())
        assertEquals(TapBurst.State.LOST, b.state(1))
        assertEquals(TapBurst.State.NOT_SENT, b.state(2))
    }

    @Test fun aTapCutShortCountsAsLost() = runBlocking {
        val b = TapBurst(three); b.down(0, 5); b.finish()
        assertEquals(TapBurst.State.LOST, b.state(0))
        assertEquals(listOf(false, false, false), b.await())
    }

    @Test fun oneTimingLineASecond() {
        val t = PixelFlowTiming
        t.line(1000) // starts the first second, or ends one another test began
        t.line(9000)
        t.captured(3); t.taken(9000, 9004, 9005); t.taken(9020, 9028, 9029)
        t.step(10); t.step(20); t.down(9000, 9030); t.up(45, true); t.up(12, false)
        assertNull(t.line(9999))
        assertEquals("TIME 1000ms captured=3 used=2 age=6/8 copy=1/1 step=15/20 seen-to-down=30/30 down-to-up=29/45 taps=1 lost=1", t.line(10_000))
        assertEquals("TIME 1000ms captured=0 used=0 age=- copy=- step=- seen-to-down=- down-to-up=- taps=0 lost=0", t.line(11_000))
    }
}
