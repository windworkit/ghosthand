package com.ghosthand.app.vision

import com.ghosthand.app.solver.PfTrack
import org.junit.Assert.*
import org.junit.Test

class PixelFlowPaletteTest {
    private val yellow = 0xffc820; private val red = 0xe01414; private val black = 0x3c3c40
    private val cells = IntArray(60) { when { it < 20 -> yellow; it < 40 -> red; it < 55 -> black; else -> PixelFlowReader.NONE } }

    @Test fun cubesOfAColourNoPigHasShownYetAreNoWalls() {
        val p = PfPalette(); p.learn(cells)
        val y = p.pig(yellow)
        val ids = cells.map { p.cube(it) }
        assertEquals(y.toByte(), ids[0])
        assertTrue(ids.none { it == PfTrack.BLOCK })
        assertEquals(3, ids.filter { it != PfTrack.EMPTY }.distinct().size)
        assertFalse(p.shown(ids[20].toInt())); assertTrue(p.shown(y))
        assertNull("a colour only cubes have is no pig", p.near(red))
        // The hidden pig shows itself: it takes the name its cubes already have, and nothing else changes.
        assertEquals(ids[20].toInt(), p.pig(red)); assertEquals(ids[40].toInt(), p.pig(black))
        assertEquals(ids, cells.map { p.cube(it) }); assertEquals(3, p.size)
    }

    @Test fun shadesOfThingsThatAreNoCubesNameNoCube() {
        val key = 0xb08a30; val p = PfPalette()
        // Six cells of a key, two of them missed by the finder; plus red cubes no pig has shown yet.
        val c = IntArray(40) { if (it < 8) key else if (it < 20) red else yellow }
        p.learn(c, (0..5).toSet()); val y = p.pig(yellow)
        assertEquals(PfTrack.BLOCK, p.cube(key)); assertNotEquals(PfTrack.BLOCK, p.cube(red)); assertEquals(y.toByte(), p.cube(yellow))
    }
}
