package com.ghosthand.app.vision

import com.ghosthand.app.game.ClearRules
import com.ghosthand.app.game.ObstacleRule
import com.ghosthand.app.solver.BoardBits
import com.ghosthand.app.solver.MoveSolver
import com.ghosthand.app.solver.Rules
import com.ghosthand.app.solver.Shape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StaleEmptyHintRecoveryTest {

    @Test
    fun analyzerRefreshesItsCachedHintWhenTheNextLevelChangesCellPalette() {
        val analyzer = GameFrameAnalyzer(com.ghosthand.app.game.WoodokuBlastProfile)
        val previousPalette = 0xFF6D3540.toInt()
        val previous = analyzer.analyze(tntCurtainBoard(previousPalette))
        assertTrue("the previous palette should be learnt", analyzer.emptyHint != null)
        assertTrue("same-sized board geometry should be found on previous level", previous.geometry != null)

        val current = analyzer.analyze(tntCurtainBoard())
        assertTrue("the board geometry should be reused across the level palette change", current.geometry != null)
        assertEquals("open rows must remain empty after the palette changes", CellKind.EMPTY, current.board!![3, 0])
        val hint = analyzer.emptyHint!!
        assertTrue(
            "cached hint should now match the current dark-blue empty cells: $hint",
            kotlin.math.abs(hint.r - 28f) + kotlin.math.abs(hint.g - 37f) +
                kotlin.math.abs(hint.b - 84f) < 24f
        )
    }

    @Test
    fun tntCurtainLevelRelearnsTheCurrentEmptyColourAndFindsLegalMoves() {
        val frame = tntCurtainBoard()
        val geometry = geometry()
        // Simulates the empty-cell colour retained from a previous level with a different palette.
        val staleHint = EmptyColour(110f, 42f, 55f)

        val read = BoardCellReader.read(
            frame = frame,
            g = geometry,
            maxEmptyValue = 150,
            emptyHint = staleHint,
            obstacleColours = listOf(0x6A4699, 0x5532AF),
            obstacleTolerance = 35,
        )

        assertTrue("the current level has 36 clearly empty cells; support=${read.emptySupport}",
            read.emptySupport >= 32)
        for (r in 3..6) for (c in 0 until 8) {
            assertEquals("open cell r$r c$c", CellKind.EMPTY, read[r, c])
        }
        assertEquals(CellKind.EMPTY, read[7, 0])
        assertEquals(CellKind.EMPTY, read[7, 1])
        assertEquals(CellKind.EMPTY, read[7, 6])
        assertEquals(CellKind.EMPTY, read[7, 7])
        for (c in 2..5) assertEquals("TNT cell c$c remains occupied", CellKind.BLOCK, read[7, c])
        assertEquals("curtain remains an unplaceable obstacle", CellKind.OBSTACLE, read[1, 3])

        val board = BoardBits.fromCodes(8, read.codes())
        val pinkThreeByThree = Shape((0..2).flatMap { y ->
            (0..2).map { x -> PieceCell(x, y) }
        })
        val blueTwoByTwo = Shape(listOf(
            PieceCell(0, 0), PieceCell(1, 0),
            PieceCell(0, 1), PieceCell(1, 1),
        ))
        val blueT = Shape(listOf(
            PieceCell(0, 0), PieceCell(1, 0), PieceCell(2, 0),
            PieceCell(1, 1),
        ))
        val plan = MoveSolver(
            Rules(ClearRules(rows = true, columns = true, boxSize = 0), ObstacleRule.BLOCKS_LINES)
        ).solve(board, listOf(pinkThreeByThree, blueTwoByTwo, blueT))

        assertTrue("this screenshot layout has legal moves; board=${read.asText()}, plan=${plan.moves}",
            plan.moves.isNotEmpty())
    }

    private fun geometry() = BoardGeometry(
        x0 = 20f, y0 = 20f, pitch = 24.5f, n = 8,
        frameLeft = 19, frameTop = 19, frameRight = 216, frameBottom = 216, score = 1f,
    )

    private fun tntCurtainBoard(emptyColour: Int = 0xFF1C2554.toInt()): Frame {
        val width = 240
        val height = 240
        val background = 0xFF172047.toInt()
        val pixels = IntArray(width * height) { background }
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
                r < 3 -> {
                    // Textured curtain fabric whose colour matches the profile's curtain palette.
                    for (y in top until bottom) for (x in left until right) {
                        pixels[y * width + x] =
                            if ((x * 3 + y * 7) % 5 == 0) 0xFF382060.toInt() else 0xFF6A4699.toInt()
                    }
                }
                r == 7 && c in 2..5 -> {
                    fill(left, top, right, bottom, 0xFFB25C36.toInt())
                    fill(left + 2, top + 8, right - 2, top + 15, 0xFFFFD75A.toInt())
                }
                else -> fill(left, top, right, bottom, emptyColour)
            }
        }
        // Preserve a strong full-size board frame so the analyzer caches identical geometry
        // across the simulated palette change, as it does between adjacent real levels.
        val frameColour = 0xFF6576D8.toInt()
        fill(17, 17, 220, 21, frameColour)
        fill(17, 215, 220, 219, frameColour)
        fill(17, 17, 21, 219, frameColour)
        fill(216, 17, 220, 219, frameColour)
        return Frame(width, height, pixels)
    }
}
