package com.ghosthand.app.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Screens of the real game (720 px wide, raw RGB), kept outside the project. Give their folder in PF_REAL. */
class PixelFlowRealTest {
    private val dir = System.getenv("PF_REAL")?.let(::File)
    private fun load(f: File): PfImage {
        val b = f.readBytes(); val w = 720; val h = b.size / 3 / w
        return PfImage(IntArray(w * h) { -0x1000000 or (b[it * 3].toInt() and 255 shl 16) or (b[it * 3 + 1].toInt() and 255 shl 8) or (b[it * 3 + 2].toInt() and 255) }, w, h)
    }

    @Test fun lessons() {
        assumeTrue(dir != null)
        for (n in listOf("level1_tutorial.rgb", "tut2.rgb")) assertNotNull(n, PixelFlowTutorial.target(load(File(dir, n))).also { println("PF lesson $n $it") })
        dir!!.listFiles()!!.filter { it.name.startsWith("p_") && it.extension == "rgb" }.forEach { assertNull(it.name, PixelFlowTutorial.target(load(it))) }
    }

    /** Level 22 was first measured while it faded in, 1 % too narrow; two columns were cut off and it stood still. */
    @Test fun aNarrowFirstMeasureIsCorrectedBeforeTheStart() {
        val f = File(System.getenv("PF_REAL") ?: "", "l22_stall.rgb"); assumeTrue(f.exists())
        val im = load(f); val r = PixelFlowReader(); val l = r.findLayout(im)!!
        PixelFlowReader::class.java.getDeclaredField("layout").apply { isAccessible = true }.set(r, l.copy(pitch = 128.16f))
        assertEquals("kept while playing", 128.16f, r.findLayout(im)!!.pitch, .01f)
        val better = r.findLayout(im, opening = true)!!
        assertEquals(129.6f, better.pitch, .3f)
        r.findGrid(im, better)!!.let { assertEquals(21, it.cols); assertEquals(25, it.rows) }
    }

    /** Level 22: cyan 20 is chained to a pig four rows back. No other front pig of any picture is. */
    @Test fun aDeepChainIsSeen() {
        val dir = File(System.getenv("PF_REAL") ?: ""); assumeTrue(File(dir, "l22_chain.rgb").exists())
        for (f in dir.walk().filter { it.extension == "rgb" }.sorted()) {
            val im = load(f); val r = PixelFlowReader(); val l = r.findLayout(im) ?: continue
            val deep = r.readPigs(im, l).columns.mapIndexedNotNull { c, q -> c.takeIf { q.any { it.linkDeep } } }
            if (deep.isNotEmpty()) println("PF deep ${f.name} $deep")
            if (f.name == "l22_chain.rgb") assertEquals(listOf(1), deep) else if (f.name == "l26_chain.rgb") assertEquals(listOf(0), deep) else assertTrue("${f.name} $deep", deep.isEmpty())
        }
    }

    /** What stands still on the belt is no pig when the counter says so; without a counter nothing is dropped. */
    @Test fun stillPigsAreNoPigs() {
        fun table() = com.ghosthand.app.agent.PixelFlowTable(PixelFlowReader()) { error("not used") }
        val still = listOf(PfRider(49, 0xffffff), PfRider(53, 0xffffff))
        var t = table(); assertEquals(2, t.moving(still, 0, 1000).size); assertEquals(0, t.moving(still, 0, 2100).size)
        assertEquals("one real pig passes", listOf(20), t.moving(still + PfRider(20, 1), 1, 2200).map { it.pos })
        t = table(); t.moving(still, null, 1000); assertEquals(2, t.moving(still, null, 5000).size); assertEquals(2, t.moving(still, 2, 9000).size)
    }

    /** Level 16, five linked pigs in all five slots; and the same reader on screens where the board is covered. */
    @Test fun fullSlotsAreStillABoard() {
        val dir = File(System.getenv("PF_REAL") ?: ""); val full = File(dir, "stuck_232350.rgb"); assumeTrue(full.exists())
        val fresh = PixelFlowReader().findLayout(load(full))
        assertNotNull("after a restart", fresh); assertEquals(1195.5f, fresh!!.slotY, 2f); assertEquals(129.6f, fresh.pitch, 1.5f)
        val r = PixelFlowReader(); val normal = r.findLayout(load(File(dir, "tray_after1.rgb")))!!
        val l = r.findLayout(load(full)); assertNotNull("while playing", l); assertEquals(normal.slotY, l!!.slotY, 2f)
        val s = r.readPigs(load(full), l)
        assertEquals(listOf(7, 16, 4, 0, 0), s.slots.map { r.readAmmo(load(full), l, it!!) })
        assertEquals("chains between the slots", listOf(true, false, true, true, false), s.slots.map { it!!.linkRight })
        val c = s.columns
        assertTrue("20 and 10 side by side", c[0][0].linkRight); assertTrue("blue 10 to white 10", c[2][0].linkDownRight)
        assertEquals("no other chain", 2, c.flatten().count { it.linkRight } + c.flatten().count { it.linkDownRight || it.linkDownLeft })
        assertFalse("a white pig is no ?", c[3][1].hidden)
        // Its pale number on white is not read; it then counts as unknown.
        assertTrue(r.readAmmo(load(full), l, c[3][1]) in listOf(null, 10))
        assertTrue("a real ?", r.readPigs(load(File(dir, "l11_dead.rgb")), l).columns[0][1].hidden)
        for (f in listOf("win_l14", "powerup_lesson", "powerup_lesson2", "claim_tray")) assertNull(f, r.findLayout(load(File(dir, "$f.rgb"))))
    }

    /** Two minutes of level 16: six colours, plain and linked pigs, on the belt's way back and parked. */
    @Test fun oneNamePerColour() {
        val files = File(System.getenv("PF_REAL") ?: "", "l16").listFiles { f -> f.extension == "rgb" }?.sorted() ?: emptyList(); assumeTrue(files.isNotEmpty())
        val r = PixelFlowReader(); val pal = PfPalette(); var g: PfGrid? = null; val names = java.util.TreeMap<Int, MutableSet<String>>(); val screens = HashMap<Int, MutableSet<String>>()
        for (f in files) {
            val im = load(f); val l = r.findLayout(im) ?: continue
            if (g == null) { g = r.findGrid(im, l) ?: continue; pal.learn(r.readCells(im, l, g)) }
            val s = r.readPigs(im, l)

            for (p in s.slots.filterNotNull() + s.columns.flatten().filter { !it.hidden }) names.getOrPut(pal.pig(p.rgb)) { java.util.TreeSet() } += "%06x".format(p.rgb).also { _ -> screens.getOrPut(pal.pig(p.rgb)) { HashSet() } += f.name }
            r.readCells(im, l, g).forEach { pal.cube(it) }
        }
        println("PF names ${files.size} screens: " + names.map { (k, v) -> "$k(${"%06x".format(pal.rgb(k))}): ${v.take(6)}" } + " of ${pal.size}")
        // A pig caught in mid-change may get a name of its own, but no colour goes on under two.
        println("PF rare " + screens.filter { it.value.size < 4 })
        assertTrue("$names", screens.values.count { it.size > 1 } <= 6)
    }

    @Test fun boards() {
        assumeTrue(dir != null)
        for (f in dir!!.listFiles()!!.filter { it.extension == "rgb" }.sorted()) {
            val im = load(f); val r = PixelFlowReader()
            val l = r.findLayout(im) ?: run { println("PF ${f.name}: no board"); null } ?: continue
            val g = r.findGrid(im, l)
            val s = r.readPigs(im, l)
            fun say(p: PfSeenPig?) = p?.let { (if (it.linkRight) "+" else "") + (if (it.linkDownLeft) "/" else "") + (if (it.linkDownRight) "\\" else "") + if (it.hidden) "?" else "${r.readAmmo(im, l, it)}" } ?: "-"
            var out = "PF ${f.name}: free=${r.readFree(im, l)} slots=${s.slots.map(::say)} queue=${s.columns.map { it.map(::say) }}"
            if (g != null) {
                val cells = r.readCells(im, l, g); val t = PfTrackOf(g)
                out += " grid=${g.cols}x${g.rows} cw=${g.cw} cubes=${cells.count { it != PixelFlowReader.NONE }} blocks=${r.readBlocks(im, l, g, cells).map { "${it.c},${it.r} ${it.w}x${it.h}=${it.hits}" }}" +
                    " belt=${r.readBelt(im, l, g, t)?.riders?.map { "${it.pos}:${r.readAmmo(im, l, g, t, it)}" }}"
            } else out += " NO GRID"
            repeat(3) { r.findLayout(im); r.readPigs(im, l).let { x -> x.columns.flatten().forEach { r.readAmmo(im, l, it) } }; g?.let { r.readCells(im, l, it) } }
            val t0 = System.nanoTime(); r.findLayout(im); val sc = r.readPigs(im, l); val t1 = System.nanoTime(); sc.columns.flatten().forEach { r.readAmmo(im, l, it) }; val t2 = System.nanoTime(); g?.let { r.readCells(im, l, it) }; val t3 = System.nanoTime()
            println(out + " ms: pigs=${(t1 - t0) / 1e6} numbers=${(t2 - t1) / 1e6} cells=${(t3 - t2) / 1e6}")
        }
    }

    /** Level 75: the shaded side of its small light blue cubes was taken for one more row of cubes. */
    @Test fun theSideOfALightBlueCubeIsNoCube() {
        val f = dir?.let { File(it, "level75.rgb") }; assumeTrue(f?.exists() == true)
        val im = load(f!!); val r = PixelFlowReader(); val l = r.findLayout(im, true)!!; val g = r.findGrid(im, l)!!
        val cells = r.readCells(im, l, g)
        val rows = (0 until g.rows).filter { y -> (0 until g.cols).any { cells[y * g.cols + it] != PixelFlowReader.NONE } }
        assertEquals(40, rows.size)
        assertEquals(40 * 34, cells.count { it != PixelFlowReader.NONE })
        // Real cubes of other colours under a light blue one stay.
        assertFalse(PfColor.sideOf(0x40f5ff, 0x006eff)); assertFalse(PfColor.sideOf(0x40f5ff, 0xb8ccff)); assertFalse(PfColor.sideOf(0xf3ffff, 0x27caff))
        assertTrue(PfColor.sideOf(0x40f5ff, 0x27caff)); assertTrue(PfColor.sideOf(0x07e3ff, 0x04baff))
    }

    /** Writes a level's picture down as text, to be played in the simulator: PF_LEVEL is the picture's file. */
    @Test fun levelAsText() {
        val f = System.getenv("PF_LEVEL")?.let(::File); assumeTrue(f != null)
        val im = load(f!!); val r = PixelFlowReader(); val l = r.findLayout(im, true)!!; val g = r.findGrid(im, l)!!
        val cells = r.readCells(im, l, g); val names = ArrayList<Int>()
        fun name(c: Int): Char { if (c == PixelFlowReader.NONE) return '.'; val i = names.indexOfFirst { PfColor.distance(it, c) < 9 }.takeIf { it >= 0 } ?: names.size.also { names += c }; return 'A' + i }
        println("PF grid ${g.cols}x${g.rows}")
        for (y in 0 until g.rows) println("PF row " + (0 until g.cols).map { name(cells[y * g.cols + it]) }.joinToString(""))
        names.forEachIndexed { i, c -> println("PF colour ${'A' + i} ${PfColor.r(c)},${PfColor.g(c)},${PfColor.b(c)} ${cells.count { it != PixelFlowReader.NONE && name(it) == 'A' + i }}") }
        r.readPigs(im, l).columns.forEachIndexed { i, q -> println("PF column $i ${q.map { "${r.readAmmo(im, l, it)} right=${it.linkRight} dl=${it.linkDownLeft} dr=${it.linkDownRight} hidden=${it.hidden}" }}") }
    }

    private fun PfTrackOf(g: PfGrid) = com.ghosthand.app.solver.PfTrack(g.cols, g.rows)

    /** Level 19 with all slots full: only lavender 16 and brown 11 are chained, the red glow is no chain. */
    @Test fun theGlowOfFullSlotsIsNoChain() {
        val full = File(System.getenv("PF_REAL") ?: "", "glow_full.rgb"); assumeTrue(full.exists())
        val r = PixelFlowReader(); r.findLayout(load(File(full.parentFile, "glow_none.rgb")))
        val s = r.readPigs(load(full), r.findLayout(load(full))!!)

        assertEquals(listOf(false, false, true, false, false), s.slots.map { it!!.linkRight })
    }

    /** Level 36: pigs hid the floor above the slots while these still glowed a little; 42 cubes too many for 20 s. */
    @Test fun theGlowOfFullSlotsIsNotTheFloor() {
        val f = File(System.getenv("PF_REAL") ?: "", "glow_none.rgb"); assumeTrue(f.exists())
        val im = load(f); val first = PixelFlowReader().findLayout(im)!!
        fun mix(c: Int, share: Float) = listOf(16, 8, 0).fold(-0x1000000) { out, s ->
            val a = c shr s and 255; val b = 0xf51d4e shr s and 255; out or ((a + (b - a) * share).toInt() shl s) }
        for (share in listOf(.05f, .12f)) {
            val r = PixelFlowReader(); val l = r.findLayout(im)!!; val g = r.findGrid(im, l)!!
            val cubes = r.readCells(im, l, g).count { it != PixelFlowReader.NONE }
            val strip = (l.slotY - l.pitch).toInt(); val slots = (l.slotY - l.pitch * .6f).toInt()..(l.slotY + l.pitch * .6f).toInt()
            val glow = PfImage(IntArray(im.argb.size) { i ->
                when (i / im.w) { in strip - 3..strip + 3 -> -0x4fb6f3; in slots -> mix(im.argb[i], share); else -> im.argb[i] }
            }, im.w, im.h)
            assertEquals("$share floor in the glow", Integer.toHexString(l.floor), Integer.toHexString(r.findLayout(glow)!!.floor))
            val after = r.findLayout(im)!!
            assertEquals("$share floor", Integer.toHexString(l.floor), Integer.toHexString(after.floor))
            assertEquals("$share cubes", cubes, r.readCells(im, after, g).count { it != PixelFlowReader.NONE })
        }
        // The other way round, a floor first measured in the glow is put right.
        val r = PixelFlowReader()
        PixelFlowReader::class.java.getDeclaredField("layout").apply { isAccessible = true }.set(r, first.copy(floor = mix(first.floor, .12f)))
        assertEquals(first.floor, r.findLayout(im)!!.floor)
    }

    /** A booster may only be pressed while the player owns one: a green plus in its place is the shop. */
    @Test fun onlyAnOwnedBoosterIsPressed() {
        val files = File(System.getenv("PF_REAL") ?: "", "tray").listFiles { f -> f.extension == "rgb" }?.sorted() ?: emptyList(); assumeTrue(files.isNotEmpty())
        val r = PixelFlowReader(); val board = r.findLayout(load(files.first { "own1" in it.name }))!!
        for (f in files) {
            val im = load(f); val at = r.tray(im, r.findLayout(im) ?: board)
            println("PF tray ${f.name} $at")
            if (f.name.startsWith("own")) { assertTrue(f.name, at != null && at.first in 110f..138f && at.second in 1480f..1600f) } else assertEquals(f.name, null, at)
        }
        // Nor on any other real picture without the bar.
        for (f in File(System.getenv("PF_REAL")).listFiles { f -> f.extension == "rgb" }!!) println("PF tray other ${f.name} ${runCatching { val im = load(f); r.findLayout(im)?.let { r.tray(im, it) } }.getOrNull()}")
    }
}
