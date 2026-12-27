package com.ghosthand.app.agent

import com.ghosthand.app.vision.PfHole
import com.ghosthand.app.vision.PfImage
import com.ghosthand.app.vision.PixelFlowPanel
import com.ghosthand.app.vision.PixelFlowTutorial
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** Screens of the real game (720 px wide, raw RGB), kept outside the project. Give their folder in PF_SCREENS. */
class PixelFlowRealScreensTest {
    private val dir = System.getenv("PF_SCREENS")?.let(::File)
    private fun load(name: String): PfImage {
        val b = File(dir, "$name.rgb").readBytes(); val w = 720
        return PfImage(IntArray(b.size / 3) { -0x1000000 or (b[it * 3].toInt() and 255 shl 16) or (b[it * 3 + 1].toInt() and 255 shl 8) or (b[it * 3 + 2].toInt() and 255) }, w, b.size / 3 / w)
    }
    /** The captures' names are one step off: loading.png shows the win card, claim_tray.png already the lesson. */
    private val wins = listOf("loading", "x_221725", "m_223109", "m_223113", "f_222136", "f_now", "f_stuck_231201", "f_u4506491", "f_u4528116", "f_u4548158")
    private val features = listOf("f_222006", "f_222010")
    /** The map before level 11. */
    private val maps = listOf("m_223128", "m_223133")
    private val boosters = listOf("claim_tray", "powerup_lesson", "x_221852")
    private val pigs = listOf("level1_tutorial", "tut2")

    @Test fun realWinCardIsFoundAndNothingElseIs() {
        assumeTrue(dir != null)
        for (f in dir!!.listFiles()!!.filter { it.extension == "rgb" }.map { it.nameWithoutExtension }.sorted()) {
            val im = load(f)
            val t0 = System.nanoTime(); repeat(10) { PixelFlowPanel.button(im) }; val ms = (System.nanoTime() - t0) / 1e7
            val b = PixelFlowPanel.button(im)
            println("PF $f button=$b ${"%.1f".format(ms)} ms lesson=${PixelFlowTutorial.target(im, PfHole(27, 1564, 505, 1646))} x=${CloseIconFinder.find(im)} popup=${JellyMenus.cross(im.argb, im.w, im.h, true)}")
            if (f in wins) { assertTrue(b!!.won); assertTrue(if (f.startsWith("m_") || f == "f_now" || f.startsWith("f_stuck") || f.startsWith("f_u")) b.x in .28f..(.38f) else abs(b.x - .5f) < .01f); assertEquals(1138f / 1680, b.y, .015f) } else assertNull(f, b)
            val n = PixelFlowPanel.featureButton(im)
            if (f in features) { assertEquals(.5f, n!!.x, .01f); assertEquals(1387f / 1680, n.y, .01f) } else assertNull(f, n)
            val p = PixelFlowPanel.play(im)
            if (f in maps) { println("PF $f play=$p"); assertEquals(.5f, p!!.x, .01f); assertEquals(1275f / 1680, p.y, .015f) } else assertNull(f, p)
        }
    }

    @Test fun realHandBoosterIsPlayedThrough() {
        assumeTrue(dir != null)
        val (x, y) = PixelFlowTutorial.target(load("f_powerup_lesson2"))!!
        assertTrue("$x $y", abs(x * 720 - 279) < 25 && abs(y * 1680 - 1585) < 30)
        println("PF hand of the lessons: " + (boosters + pigs + "f_powerup_lesson2").map { it to PixelFlowTutorial.hand(load(it)) })
        for (n in listOf("f_hand_step1", "f_hand_step3")) {
            val im = load(n); val at = PixelFlowTutorial.pig(im, PixelFlowTutorial.banner(im)!!)!!
            println("PF $n banner=${PixelFlowTutorial.banner(im)} pig=$at colour=${Integer.toHexString(im.at(at.first * 720 - 25, at.second * 1680 + 20))}")
            // Three columns and five rows of pigs; the picture's rim is pink.
            assertTrue(abs(at.first - .315f) < .02f || abs(at.first - .5f) < .02f || abs(at.first - .68f) < .02f)
        }
        for (f in dir!!.listFiles()!!.map { it.nameWithoutExtension }) if ("hand_step" !in f && f != "super_pig") assertNull(f, PixelFlowTutorial.banner(load(f)))
    }

    @Test fun realBoosterLessonIsFoundBesideThePill() {
        assumeTrue(dir != null)
        for (n in boosters) {
            val (x, y) = PixelFlowTutorial.target(load(n), PfHole(27, 1564, 505, 1646))!!
            // The button is a disc around (124, 1590), 65 px wide each way; the pill covers it from 1566 down.
            assertTrue("$n $x $y", abs(x * 720 - 124) < 40 && y * 1680 in 1526f..1563f)
        }
        for (n in pigs) assertTrue(n, PixelFlowTutorial.target(load(n)) != null)
        for (f in dir!!.listFiles()!!.map { it.nameWithoutExtension }.filter { it.startsWith("p_") || it.startsWith("l3") || it.startsWith("tray") || it.startsWith("m_") || it.startsWith("f_") && "lesson" !in it || it in wins || it == "win_l2" })
            assertNull(f, PixelFlowTutorial.target(load(f), PfHole(27, 1564, 505, 1646)))
    }

    /** The event page as captured under its hint, and the same page with the dimming taken back out. */
    @Test fun theEventPageIsLeftThroughItsHintAndItsX() {
        assumeTrue(dir != null && File(dir, "fire_quest.rgb").exists())
        fun w(t: String, x: Float, y: Float) = com.ghosthand.app.vision.OcrWord(t, x, y, .2f, .02f)
        val words = listOf(w("FIRE QUEST", .51f, .09f), w("Beat 7 levels without failing", .5f, .15f), w("to win the challenge!", .5f, .17f), w("LEVELS", .27f, .21f), w("0/7", .27f, .25f), w("23h 59m", .53f, .3f), w("PLAYERS", .73f, .21f), w("100/100", .72f, .25f))
        val dim = load("fire_quest")
        val clear = PfImage(IntArray(dim.argb.size) { i ->
            val c = dim.argb[i]; val p = listOf(c shr 16 and 255, c shr 8 and 255, c and 255)
            if (p.max() > 36) c else p.fold(255) { a, v -> (a shl 8) or minOf(255, v * 255 / 35) }
        }, dim.w, dim.h)
        println("PF event x=${PixelFlowPanel.close(clear)} dimmed=${PixelFlowPanel.close(dim)} banner=${PixelFlowTutorial.banner(clear)} dark=${PixelFlowTutorial.dark(clear)}")
        assertTrue(PixelFlowTutorial.dark(dim)); assertFalse(PixelFlowTutorial.dark(clear)); assertNull(PixelFlowPanel.close(dim))
        val guide = PixelFlowGuide(); val taps = ArrayList<PixelFlowGuide.Act.Tap>()
        for (now in 1_000L..4_000L step 300) {
            guide.inside(now)
            val im = if (taps.isEmpty()) dim else clear
            val v = PixelFlowGuide.View(now, im)
            (guide.frame(v) ?: guide.words(v, im, words)).let { if (it is PixelFlowGuide.Act.Tap) taps += it }
            if (taps.size == 2) break
        }
        assertEquals(listOf("Dismiss hint", "Close event"), taps.map { it.name })
        assertEquals(659f / 720, taps[1].x, .01f); assertEquals(165f / 1680, taps[1].y, .005f)
    }

    /** Every real screen on which something lies over the board, and none on which the board can be played. */
    @Test fun aDimmedBoardIsCovered() {
        assumeTrue(dir != null)
        val covered = boosters + pigs + listOf("hand_step1", "hand_step3", "claim_super", "f_powerup_lesson2")
        for (f in dir!!.listFiles()!!.filter { it.extension == "rgb" }.map { it.nameWithoutExtension }.sorted()) {
            val c = PixelFlowPanel.covered(load(f)); if (c) println("PF covered $f")
            if (f in covered) assertTrue(f, c)
            if (f.startsWith("board_") || f == "l24_hard") assertFalse(f, c) // hard levels have purple buttons
        }
    }

    /** On the real level 18 a touch on the top row (y .360) did nothing, one row lower it took the colour. */
    @Test fun superPigTakesACubeInsideThePicture() {
        assumeTrue(dir != null)
        val im = load("super_pig"); val tried = ArrayList<Pair<Float, Float>>()
        repeat(4) { val (x, y) = PixelFlowTutorial.cube(im, tried)!!; println("PF super pig $x $y"); assertTrue("$y", y in .368f..(.66f)); assertTrue("$x", x in .2f..(.8f)); tried += x to y }
    }

    /** A page of offers that looks like a board: only its X may be found, and on boards there is none. */
    @Test fun theOfferPageHasItsCross() {
        assumeTrue(dir != null)
        for (f in dir!!.list()!!.sorted()) {
            val im = load(f.removeSuffix(".rgb"))
            val a = PixelFlowPanel.close(im); val board = com.ghosthand.app.vision.PixelFlowReader().findLayout(im) != null
            if (a != null || f.startsWith("gift")) println("PF cross $f $a board=$board covered=${PixelFlowPanel.covered(im)}")
            if (f.startsWith("board_")) org.junit.Assert.assertNull(f, a)
            if (f.startsWith("gift")) org.junit.Assert.assertFalse("offers are no board", board)
        }
        val (x, y) = PixelFlowPanel.close(load("gift_parade"))!!
        assertTrue("$x $y", x in .87f..(.92f) && y in .065f..(.09f))
        PixelFlowPanel.close(load("pass_page")).let { assertTrue("$it", it != null && it.first in .89f..(.92f) && it.second in .035f..(.055f)) }
        PixelFlowPanel.close(load("pass_price")).let { assertTrue("$it", it != null && it.first in .83f..(.87f) && it.second in .16f..(.19f)) }
    }

    /** The ">>" of a video ad, and nothing like it on any page of the game. */
    @Test fun theSkipButtonOfAnAdIsFound() {
        assumeTrue(dir != null)
        val (x, y) = com.ghosthand.app.vision.SkipIconFinder.find(load("ad_pangle_skip"), null)!!
        assertTrue("$x $y", x in .905f..(.945f) && y in .034f..(.046f))
        for (f in dir!!.list()!!.sorted()) if (!f.startsWith("ad_pangle")) org.junit.Assert.assertNull(f, com.ghosthand.app.vision.SkipIconFinder.find(load(f.removeSuffix(".rgb")), null))
    }

    /** The home page after level 22: a white arrow points at the lit gift, and Play does nothing until that is touched. */
    @Test fun theLitThingOfALessonIsFound() {
        assumeTrue(dir != null)
        for (f in dir!!.list()!!.sorted()) {
            val at = PixelFlowPanel.spotlight(load(f.removeSuffix(".rgb")), PfHole(144, 0, 250, 125))
            if (at != null) println("PF spotlight $f $at")
            if (f == "home_arrow.rgb") { assertTrue("$at", at!!.first in .83f..(.91f) && at.second in .24f..(.31f)) } else org.junit.Assert.assertNull(f, at)
        }
    }
}
