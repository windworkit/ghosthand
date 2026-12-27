package com.ghosthand.app.agent

import com.ghosthand.app.vision.PixelFlowPiecesPaint
import com.ghosthand.app.vision.PixelFlowReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shows the player a row of drawn pictures and looks at what it makes of them. */
class PixelFlowPiecesTableTest {
    private val red = 0xa62626; private val blue = 0x2f7fe0; private val green = 0x55b834
    private val n = 20
    /** Rows of red, blue and green, two each; [gone] cells are empty. */
    private fun picture(gone: (Int, Int) -> Boolean = { _, _ -> false }) = Array(n) { r -> IntArray(n) { c -> if (gone(c, r)) -1 else listOf(red, blue, green)[(r / 2 + c / 3) % 3] } }

    private inner class Play(private val level: Int? = 300) {
        val reader = PixelFlowReader(); val table = PixelFlowTable(reader) { PfNowThinker() }
        var now = 1000L; val taps = ArrayList<PixelFlowTable.Out.Tap>()
        /** Shows one picture for [ms]. Pigs never move here, so every tap comes to nothing. */
        fun show(ms: Long, gone: (Int, Int) -> Boolean = { _, _ -> false }, draw: PixelFlowPiecesPaint.() -> Unit) {
            val im = PixelFlowPiecesPaint(picture(gone), 27f).apply(draw).p.image(); val until = now + ms
            while (now < until) {
                val l = reader.findLayout(im); assertNotNull(l)
                val out = table.step(im, l!!, now, null, level)
                if (out is PixelFlowTable.Out.Tap) taps += out
                now += 100
            }
        }
        fun count(key: String) = Regex("$key=(\\d+)").find(table.describe())!!.groupValues[1].toInt()
        val queue get() = table.describe().substringAfter("queue=").substringBefore(" |").substringBefore(" pieces=").substringBefore(" places=")
        val text get() = table.describe()
    }
    private fun PixelFlowPiecesPaint.pigs() { pig(0, 3, 0, red, 20); pig(1, 3, 0, blue, 20); pig(2, 3, 0, green, 20) }

    @Test fun ordinaryBoardsStayAsTheyWere() {
        val p = Play(); p.show(1500) { pigs() }
        assertEquals(p.text, 0, p.count("blocks")); assertEquals(400, p.count("left")); assertTrue(p.taps.isNotEmpty())
    }

    @Test fun onlyWhatStandsInTheWayBlocks() {
        val p = Play(); p.show(1500) { pigs(); wall(0, 2, 15); key(5, 5); for (c in 9..12) for (r in 9..12) question(c, r) }
        // The reader may count the lowest cells of the wall as its front face.
        assertTrue(p.text, p.count("blocks") in 48..50); assertEquals(p.text, 350, p.count("left"))
    }

    @Test fun aSurpriseCubeShowsItsColour() {
        val p = Play(); p.show(1500) { pigs(); for (c in 9..12) for (r in 9..12) question(c, r) }
        assertEquals(16, p.count("blocks"))
        p.show(600) { pigs(); for (c in 9..12) for (r in 10..12) question(c, r) }
        assertEquals(p.text, 12, p.count("blocks")); assertEquals(388, p.count("left"))
    }

    @Test fun iceMelts() {
        val p = Play(); p.show(1500) { pigs(); slab(4, 4, 10, 8, 30, false) }
        assertEquals(p.text, 80, p.count("blocks")); assertTrue(p.text, "ICE x1[30]" in p.text)
        p.show(500) { pigs(); slab(4, 4, 10, 8, 12, false) }
        assertTrue(p.text, "ICE x1[12]" in p.text)
        p.show(900) { pigs() }
        assertEquals(p.text, 0, p.count("blocks")); assertEquals(400, p.count("left"))
    }

    @Test fun aGateGetsShorter() {
        val p = Play(); p.show(1500) { pigs(); gate(2, 6, 14, true, red) }
        assertEquals(p.text, 0, p.count("blocks")); assertEquals(400, p.count("left")); assertTrue(p.text, "GATE x1[28]" in p.text)
        p.show(300, { c, r -> r in 6..7 && c in 2..7 }) { pigs(); gate(8, 6, 8, true, red) }
        assertEquals(p.text, 388, p.count("left"))
        p.show(300, { c, r -> r in 6..7 && c in 2..15 }) { pigs() }
        assertEquals(p.text, 372, p.count("left"))
    }

    @Test fun aLockOpens() {
        val p = Play(); p.show(1500) { lock(0, 3, 0); pig(1, 3, 0, blue, 20); pig(2, 3, 0, green, 20); pig(0, 3, 1, red, 20); hiddenPig(0, 3, 2) }
        assertTrue(p.text, p.queue.startsWith("[[?:?, ")); val left = 360f / 720 - 150 * .85f / 720
        assertTrue("never the lock", p.taps.none { kotlin.math.abs(it.x - left) < .02f })
        p.show(1200) { pig(0, 3, 0, red, 20); pig(1, 3, 0, blue, 20); pig(2, 3, 0, green, 20); hiddenPig(0, 3, 1) }
        assertTrue(p.text, Regex("""known=\[\[\d:20, null:null]""").containsMatchIn(p.text))
        // The next attempt starts with the lock again.
        p.table.leave(); p.now += 1000; val before = p.taps.size
        p.show(1500) { lock(0, 3, 0); pig(1, 3, 0, blue, 20); pig(2, 3, 0, green, 20); pig(0, 3, 1, red, 20); hiddenPig(0, 3, 2) }
        assertTrue(p.text, "known=[[null:null, " in p.text); assertTrue(p.taps.drop(before).none { kotlin.math.abs(it.x - left) < .02f })
    }

    @Test fun aFrozenPigThaws() {
        val p = Play(); val left = 360f / 720 - 150 * .85f / 720
        p.show(2500) { frozen(0, 3, 0); pig(1, 3, 0, blue, 20); pig(2, 3, 0, green, 20) }
        assertTrue(p.text, p.queue.startsWith("[[?:?")); assertTrue(p.taps.none { kotlin.math.abs(it.x - left) < .02f })
        p.show(1500) { pigs() }
        assertTrue(p.text, Regex("""known=\[\[\d:20""").containsMatchIn(p.text)); assertTrue("goes on by itself", p.taps.isNotEmpty())
    }

    @Test fun thePigsInsideAPipeCount() {
        val p = Play(); p.show(1500) { pigs(); pigPipe(1, 3, 1, 5) }
        assertTrue(p.text, Regex("""\[\d:20, null:null, null:null, null:null\]""").containsMatchIn(p.text))
    }

    @Test fun brokenEggsDoNotShieldTheOthers() {
        val p = Play(); p.show(1500) { pigs(); eggs(1, 14, listOf(red, blue, green, red)) }
        assertEquals(p.text, 0, p.count("blocks")); assertTrue(p.text, "EGG x4[10, 10, 10, 10]" in p.text)
        p.show(900) { pigs(); eggs(1, 14, listOf(red, blue, null, null)) }
        assertEquals(p.text, 0, p.count("blocks"))
        p.show(900) { pigs(); eggs(1, 14, listOf(null, null, null, null)) }
        assertTrue(p.text, p.count("blocks") in 15..16)
        p.show(300, { c, r -> r in 14..17 && c in 1..4 }) { pigs() }
        assertEquals(p.text, 0, p.count("blocks")); assertEquals(384, p.count("left"))
    }

    @Test fun wallsAloneAreAClearedBoard() {
        val p = Play(); p.show(1500) { pigs(); wall(0, 2, 14); wall(18, 2, 14) }
        val before = p.taps.size
        p.show(300, { c, r -> c in 2..17 || r !in 2..15 }) { pigs(); wall(0, 2, 14); wall(18, 2, 14) }
        assertTrue(p.text, p.table.playing); assertEquals("no pig is sent for a wall", before, p.taps.size)
    }

    @Test fun aGateUnderIceIsFoundLater() {
        val p = Play(); p.show(1500) { pigs(); slab(2, 4, 16, 8, 30, false) }
        p.show(14_000) { pigs(); gate(3, 6, 14, true, red) }
        assertEquals(p.text, 0, p.count("blocks")); assertTrue(p.text, "GATE x1[28]" in p.text); assertTrue(p.table.playing)
    }

    /** Seen on the real level 17: a "surprise cube", 70 levels before the first one. */
    @Test fun nothingIsSeenBeforeItsTime() {
        val p = Play(17); p.show(1500) { pigs(); for (c in 9..12) for (r in 9..12) question(c, r); key(5, 5) }
        assertFalse(p.text, "HIDDEN_CUBE" in p.text || "KEY" in p.text); assertTrue(p.taps.isNotEmpty())
    }
}
