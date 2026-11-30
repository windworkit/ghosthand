package com.ghosthand.app.vision

import com.ghosthand.app.game.ClearRules
import com.ghosthand.app.game.ObstacleRule
import com.ghosthand.app.game.WoodokuBlastProfile
import com.ghosthand.app.solver.BoardBits
import com.ghosthand.app.solver.MoveSolver
import com.ghosthand.app.solver.Rules
import com.ghosthand.app.solver.Shape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression for the balloon-objective level where a GhostHand restart used to make play resume. */
class BalloonLevelNoFitRegressionTest {

    @Test
    fun balloonObjectiveBoardLeavesLegalMovesForAllThreeTrayPieces() {
        val frame = balloonBoard()
        val geometry = geometry()
        val read = BoardCellReader.read(
            frame = frame,
            g = geometry,
            maxEmptyValue = WoodokuBlastProfile.maxEmptyCellValue,
            emptyHint = EmptyColour(108f, 49f, 62f), // stale colour from a previous level
        )

        assertEquals("the 3x4 balloon objective is occupied", 12,
            (0 until 3).sumOf { r -> (2..5).count { c -> read[r, c] != CellKind.EMPTY } })
        for (r in 0 until 3) for (c in 2..5) {
            assertEquals("balloon tile r$r c$c", CellKind.BLOCK, read[r, c])
        }
        assertEquals(CellKind.BLOCK, read[7, 5])
        assertEquals(CellKind.BLOCK, read[7, 7])
        assertEquals("all other 50 cells should be playable", 50, read.cells.count { it == CellKind.EMPTY })

        val pinkTwoByThree = Shape((0..2).flatMap { y -> (0..1).map { x -> PieceCell(x, y) } })
        val purpleTwoByThreeWithTnt = Shape((0..2).flatMap { y -> (0..1).map { x -> PieceCell(x, y) } })
        val greenFourByOne = Shape((0..3).map { x -> PieceCell(x, 0) })
        val plan = MoveSolver(
            Rules(ClearRules(rows = true, columns = true, boxSize = 0), ObstacleRule.BLOCKS_LINES)
        ).solve(BoardBits.fromCodes(8, read.codes()), listOf(
            pinkTwoByThree, purpleTwoByThreeWithTnt, greenFourByOne,
        ))

        assertTrue("this screenshot has many valid placements; board=${read.asText()}",
            plan.moves.isNotEmpty())
    }

    @Test
    fun visionResetDropsBothCachedGeometryAndEmptyPalette() {
        val analyzer = GameFrameAnalyzer(WoodokuBlastProfile)
        val first = analyzer.analyze(balloonBoard(0xFF6D3540.toInt()))
        assertNotNull("first board geometry should be found", first.geometry)
        assertNotNull("first board should teach its empty palette", analyzer.emptyHint)

        analyzer.reset()
        assertNull("restart-style reset must clear geometry", analyzer.geometry)
        assertNull("restart-style reset must clear the learned palette", analyzer.emptyHint)

        val next = analyzer.analyze(balloonBoard())
        assertNotNull("fresh geometry should be reacquired", next.geometry)
        assertEquals(CellKind.EMPTY, next.board!![3, 0])
    }

    private fun geometry() = BoardGeometry(
        x0 = 20f, y0 = 20f, pitch = 24.5f, n = 8,
        frameLeft = 19, frameTop = 19, frameRight = 216, frameBottom = 216, score = 1f,
    )

    private fun balloonBoard(emptyColour: Int = 0xFF1C2554.toInt()): Frame {
        val width = 240
        val height = 240
        val pixels = IntArray(width * height) { 0xFF172047.toInt() }
        val g = geometry()

        fun fill(left: Int, top: Int, right: Int, bottom: Int, colour: Int) {
            for (y in top.coerceIn(0, height) until bottom.coerceIn(0, height)) {
                for (x in left.coerceIn(0, width) until right.coerceIn(0, width)) {
                    pixels[y * width + x] = colour
                }
            }
        }

        for (r in 0 until 8) for (c in 0 until 8) {
            val left = (g.x0 + c * g.pitch).toInt() + 1
            val top = (g.y0 + r * g.pitch).toInt() + 1
            val right = (g.x0 + (c + 1) * g.pitch).toInt() - 1
            val bottom = (g.y0 + (r + 1) * g.pitch).toInt() - 1
            when {
                r in 0..2 && c in 2..5 ->
                    fill(left, top, right, bottom, 0xFF75D8E7.toInt())
                r == 7 && c == 5 ->
                    fill(left, top, right, bottom, 0xFFE87B28.toInt())
                r == 7 && c == 7 ->
                    fill(left, top, right, bottom, 0xFFE87B28.toInt())
                else -> fill(left, top, right, bottom, emptyColour)
            }
        }

        // Stable square board frame and dark seams, matching the real board's geometry.
        val frameColour = 0xFF6576D8.toInt()
        fill(17, 17, 220, 21, frameColour)
        fill(17, 215, 220, 219, frameColour)
        fill(17, 17, 21, 219, frameColour)
        fill(216, 17, 220, 219, frameColour)
        return Frame(width, height, pixels)
    }
}
