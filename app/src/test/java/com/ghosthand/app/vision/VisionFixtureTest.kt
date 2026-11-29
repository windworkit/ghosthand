package com.ghosthand.app.vision

import com.ghosthand.app.fixtures.Fixtures
import com.ghosthand.app.game.WoodokuBlastProfile
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Every vision step against real Fold 7 cover-display screencaps. */
class VisionFixtureTest {
    private val profile = WoodokuBlastProfile

    private fun gameplay() = Fixtures.names().filter { Fixtures.kind(Fixtures.expected(it)) == "gameplay" }

    @Test
    fun fixturesArePresent() {
        assertTrue("expected at least 15 fixtures", Fixtures.names().size >= 15)
        assertTrue(gameplay().size >= 10)
    }

    @Test
    fun boardGeometryMatchesOnEveryBoardFrame() {
        for (name in Fixtures.names()) {
            val e = Fixtures.expected(name)
            val b = e["board"]?.jsonObject ?: continue
            val frame = Fixtures.frame(name)
            val g = BoardLocator.locate(frame, 8)
            assertNotNull("$name: board not found", g)
            g!!
            // 4 px is 0.03 of a cell on the cover display
            assertTrue("$name x0 ${g.x0} vs ${Fixtures.num(b, "x0")}", abs(g.x0 - Fixtures.num(b, "x0")) <= 4f)
            assertTrue("$name y0 ${g.y0} vs ${Fixtures.num(b, "y0")}", abs(g.y0 - Fixtures.num(b, "y0")) <= 4f)
            assertTrue("$name pitch ${g.pitch} vs ${Fixtures.num(b, "pitch")}", abs(g.pitch - Fixtures.num(b, "pitch")) <= 1f)
        }
    }

    @Test
    fun boardCellsMatchHandCheckedExpectations() {
        for (name in gameplay()) {
            val e = Fixtures.expected(name)
            val a = GameFrameAnalyzer(profile).analyze(Fixtures.frame(name))
            assertNotNull("$name: board", a.board)
            val got = (0 until 8).map { r -> (0 until 8).joinToString("") { c -> a.board!![r, c].code.toString() } }
            assertEquals("$name cells", Fixtures.cells(e), got)
        }
    }

    @Test
    fun trayPiecesMatchIncludingDiagonals() {
        for (name in gameplay()) {
            val e = Fixtures.expected(name)
            val a = GameFrameAnalyzer(profile).analyze(Fixtures.frame(name))
            val got = a.pieces.sortedBy { it.left }.map { p -> p.cells.map { it.x to it.y } }
            assertEquals("$name tray", Fixtures.tray(e), got)
            assertTrue("$name: every tray cell sampled crisply", a.pieces.all { it.crisp })
            assertNull("$name should be readable gameplay but: ${a.problem}", a.problem)
        }
    }

    @Test
    fun diagonalPieceIsOnePiece() {
        val a = GameFrameAnalyzer(profile).analyze(Fixtures.frame("cover_diagonal"))
        val diag = a.pieces.single { it.slot == 2 }
        assertEquals(listOf(PieceCell(0, 0), PieceCell(1, 1)), diag.cells)
    }

    @Test
    fun trayPitchIsAnchoredToBoardPitch() {
        // one small piece alone must not be read as a larger shape
        val a = GameFrameAnalyzer(profile).analyze(Fixtures.frame("cover_single_small"))
        val p = a.pieces.single()
        assertEquals(3, p.cells.size)
        assertTrue(abs(p.trayPitch / a.geometry!!.pitch - profile.trayScale) < 0.05f)
    }

    @Test
    fun curtainsAreObstaclesButButterflyAndAppleBlocksAreBlocks() {
        val crowded = GameFrameAnalyzer(profile).analyze(Fixtures.frame("cover_l115_crowded")).board!!
        assertEquals(CellKind.OBSTACLE, crowded[0, 4])
        assertEquals(CellKind.BLOCK, crowded[0, 6])  // yellow block with a butterfly
        assertEquals(CellKind.BLOCK, crowded[6, 1])  // pink block with a butterfly
        val small = GameFrameAnalyzer(profile).analyze(Fixtures.frame("cover_single_small")).board!!
        assertEquals(CellKind.BLOCK, small[0, 2])    // large butterfly over the seam
        assertEquals(CellKind.BLOCK, small[1, 2])
        val apples = GameFrameAnalyzer(profile).analyze(Fixtures.frame("cover_apples_blue")).board!!
        assertEquals(0, apples.cells.count { it == CellKind.OBSTACLE })
    }

    @Test
    fun nonGameplayScreensAreNotPlayed() {
        for (name in Fixtures.names().filter { Fixtures.kind(Fixtures.expected(it)) == "other" }) {
            val a = GameFrameAnalyzer(profile).analyze(Fixtures.frame(name))
            assertTrue("$name must not be treated as gameplay", !a.isGameplay)
        }
    }

    @Test
    fun cachedGeometryIsRevalidatedAcrossFrames() {
        val an = GameFrameAnalyzer(profile)
        val first = an.analyze(Fixtures.frame("cover_l115_start"))
        val g1 = first.geometry!!
        val second = an.analyze(Fixtures.frame("cover_tray2"))
        assertTrue(second.isGameplay)
        assertEquals(g1, an.geometry)
        // a menu frame invalidates the cached board
        an.analyze(Fixtures.frame("cover_menu"))
        val back = an.analyze(Fixtures.frame("cover_tray1"))
        assertTrue(back.isGameplay)
    }

    @Test
    fun analysisIsFastEnoughForThePhone() {
        val frame = Fixtures.frame("cover_l115_crowded")
        val an = GameFrameAnalyzer(profile)
        an.analyze(frame)
        val t0 = System.nanoTime()
        repeat(5) { an.analyze(frame) }
        val ms = (System.nanoTime() - t0) / 5_000_000
        assertTrue("analysis took $ms ms", ms < 400)
    }
}
