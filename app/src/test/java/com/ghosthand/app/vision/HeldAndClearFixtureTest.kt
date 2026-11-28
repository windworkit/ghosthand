package com.ghosthand.app.vision

import com.ghosthand.app.fixtures.Fixtures
import com.ghosthand.app.game.WoodokuBlastProfile
import com.ghosthand.app.solver.BoardBits
import com.ghosthand.app.solver.Rules
import com.ghosthand.app.solver.Shape
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class HeldAndClearFixtureTest {
    private val profile = WoodokuBlastProfile

    private fun heldResult(name: String): Pair<HeldPieceLocator.Result?, Float> {
        val e = Fixtures.expected(name)
        val h = e["held"]!!.jsonObject
        val before = Fixtures.frame(h["before"]!!.jsonPrimitive.content)
        val now = Fixtures.frame(name)
        val a = GameFrameAnalyzer(profile).analyze(before)
        val cells = h["cells"]!!.jsonArray.map { PieceCell(it.jsonArray[0].jsonPrimitive.int, it.jsonArray[1].jsonPrimitive.int) }
        val piece = a.pieces.single { it.cells == cells }
        val g = a.geometry!!
        val p = g.pitch
        val win = PixelRect(0, (p * 2.3f).toInt(), now.width, now.height) // below the banner ad
        val r = HeldPieceLocator.locate(before, now, piece.colour, win, (g.bottom + 0.2f * p).toInt())
        val expectedPx = cells.size * 0.71f * p * p
        return r to (r?.count ?: 0) / expectedPx
    }

    @Test
    fun heldPieceIsFoundWhereThePlayerMeasuredIt() {
        val (r, ratio) = heldResult("cover_held_clean")
        assertNotNull(r)
        val c = Fixtures.pair(Fixtures.expected("cover_held_clean")["held"]!!.jsonObject["centroid"])
        assertTrue("centroid ${r!!.cx},${r.cy} vs $c", abs(r.cx - c.first) < 12 && abs(r.cy - c.second) < 12)
        assertTrue("clean ratio $ratio", ratio in 0.8f..1.25f)
    }

    @Test
    fun lineCompletionHighlightIsRecognisedAsUnclean() {
        val (r, ratio) = heldResult("cover_held_highlight")
        assertNotNull(r)
        assertTrue("highlight ratio $ratio should exceed 1.25", ratio > 1.25f)
    }

    @Test
    fun realRowClearMatchesTheRules() {
        // Before: one blue L in the tray, row 5 has cols 0-4 filled. The reference
        // player dropped the L at row 5, col 5; the game cleared row 5.
        val an = GameFrameAnalyzer(profile)
        val before = an.analyze(Fixtures.frame("cover_clear_before"))
        val after = GameFrameAnalyzer(profile).analyze(Fixtures.frame("cover_clear_after"))
        val board = BoardBits.fromCodes(8, before.board!!.codes())
        val shape = Shape(before.pieces.single().cells)
        val rules = Rules(profile.clearRules, profile.obstacleRule)
        assertTrue(rules.fits(board, shape, 5, 5))
        val res = rules.place(board, shape, 5, 5)
        assertEquals(1, res.linesCleared)
        assertEquals(1, res.clearedRows)
        val expected = BoardBits(8, res.blocks, board.obstacles).toCodes()
        val observed = after.board!!.codes()
        for (i in 0 until 64) {
            if (board.obstacles[i / 8] shr (i % 8) and 1 == 1) continue // curtain cells may change state
            assertEquals("cell ${i / 8},${i % 8}", expected[i] != 0, observed[i] != 0)
        }
        // the tray refilled with three new pieces after the last one was used
        assertEquals(3, after.pieces.size)
    }

    @Test
    fun fullColumnThroughCurtainsDoesNotClear() {
        // cover_diagonal: column 5 has blocks or curtain cells in every row, and
        // the game did not clear it. The rules must agree.
        val a = GameFrameAnalyzer(profile).analyze(Fixtures.frame("cover_diagonal"))
        val board = BoardBits.fromCodes(8, a.board!!.codes())
        val col5Full = (0 until 8).all { r -> !board.isFree(r, 5) }
        assertTrue(col5Full)
        val res = Rules(profile.clearRules, profile.obstacleRule).clearLines(8, board.blocks, board.obstacles)
        assertEquals(0, res.linesCleared)
    }
}
