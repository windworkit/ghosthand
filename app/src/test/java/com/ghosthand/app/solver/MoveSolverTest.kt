package com.ghosthand.app.solver

import com.ghosthand.app.game.ClearRules
import com.ghosthand.app.game.ObstacleRule
import com.ghosthand.app.vision.PieceCell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveSolverTest {
    private val lines8 = Rules(ClearRules(rows = true, columns = true, boxSize = 0), ObstacleRule.BLOCKS_LINES)
    private val woodoku9 = Rules(ClearRules(rows = true, columns = true, boxSize = 3), ObstacleRule.BLOCKS_LINES)

    private fun shape(vararg xy: Int) = Shape(xy.toList().chunked(2).map { PieceCell(it[0], it[1]) })
    private fun board(n: Int, vararg rows: String): BoardBits =
        BoardBits.fromCodes(n, IntArray(n * n) { i -> rows.getOrNull(i / n)?.getOrNull(i % n)?.digitToInt() ?: 0 })

    @Test
    fun rowAndColumnClearTogether() {
        val b = board(8,
            "11111110",
            "00000001",
            "00000001",
            "00000001",
            "00000001",
            "00000001",
            "00000001",
            "00000000")
        // single cell at (0,7) completes row 0; (7,7) column 7 needs one more
        val r = lines8.place(b, shape(0, 0), 0, 7)
        assertEquals(1, r.linesCleared)
        val r2 = lines8.place(BoardBits(8, r.blocks, b.obstacles), shape(0, 0), 7, 7)
        assertEquals(0, r2.linesCleared) // (0,7) was cleared with row 0, so column 7 is not full
        val b3 = board(8, "11111110", "00000001", "00000001", "00000001", "00000001", "00000001", "00000001", "00000001")
        val r3 = lines8.place(b3, shape(0, 0), 0, 7)
        assertEquals(2, r3.linesCleared) // row 0 and column 7 at once
        assertEquals(1, r3.clearedRows); assertEquals(1, r3.clearedCols)
        assertTrue(r3.blocks.all { it == 0 })
    }

    @Test
    fun obstacleBlocksLineCompletion() {
        val b = board(8, "11122111")
        assertEquals(0, lines8.clearLines(8, b.blocks, b.obstacles).linesCleared)
        val counts = Rules(ClearRules(), ObstacleRule.COUNTS_AS_FILLED)
        val r = counts.clearLines(8, b.blocks, b.obstacles)
        assertEquals(1, r.linesCleared)
        assertEquals(0, r.blocks[0]) // blocks cleared, obstacles stay in the obstacle mask
        assertTrue(b.obstacles[0] != 0)
    }

    @Test
    fun obstaclesAreNeverPlacedOn() {
        val b = board(8, "00200000")
        assertFalse(lines8.fits(b, shape(0, 0, 1, 0), 0, 1))
        assertTrue(lines8.fits(b, shape(0, 0, 1, 0), 0, 3))
    }

    @Test
    fun threeByThreeBoxClearsOnNineByNine() {
        val b = board(9,
            "110000000",
            "111000000",
            "111000000")
        val r = woodoku9.place(b, shape(0, 0), 0, 2)
        assertEquals(1, r.clearedBoxes)
        assertEquals(1, r.linesCleared)
        assertTrue(r.blocks.all { it == 0 })
        // row + box at the same time from the same pre-clear state
        val b2 = board(9,
            "110111111",
            "111000000",
            "111000000")
        val r2 = woodoku9.place(b2, shape(0, 0), 0, 2)
        assertEquals(2, r2.linesCleared)
        assertEquals(1, r2.clearedRows); assertEquals(1, r2.clearedBoxes)
        assertTrue(r2.blocks.all { it == 0 })
    }

    @Test
    fun noBoxClearsOnEightByEight() {
        val b = board(8, "11100000", "11100000", "11000000")
        assertEquals(0, lines8.place(b, shape(0, 0), 2, 2).linesCleared)
    }

    @Test
    fun diagonalPiecePlacesOnBothCells() {
        val diag = shape(0, 0, 1, 1)
        val b = board(8, "01000000", "10000000")
        assertTrue(lines8.fits(b, diag, 0, 0)) // (0,0) and (1,1) are free; the corners are filled
        val r = lines8.place(b, diag, 0, 0)
        assertEquals(0b11, r.blocks[0])
        assertEquals(0b11, r.blocks[1])
    }

    @Test
    fun solverPrefersClearingAndPlacesEveryPiece() {
        val b = board(8,
            "11111100",
            "11111100")
        val plan = MoveSolver(lines8).solve(b, listOf(shape(0, 0, 1, 0, 0, 1, 1, 1)))
        assertEquals(listOf(Placement(0, 0, 6)), plan.moves)
        assertEquals(2, plan.lines)
        assertTrue(plan.placedAll)
    }

    @Test
    fun solverAvoidsObstacleLinesAndReportsPartialPlans() {
        val full = BoardBits.fromCodes(8, IntArray(64) { 1 }.also { it[0] = 0 })
        val plan = MoveSolver(lines8).solve(full, listOf(shape(0, 0, 1, 0)))
        assertTrue(plan.moves.isEmpty())
        assertFalse(plan.placedAll)
    }

    @Test
    fun threePiecesOnAnEmptyBoardSolveQuickly() {
        val empty = BoardBits.fromCodes(8, IntArray(64))
        val pieces = listOf(shape(0, 0, 1, 0, 2, 0, 2, 1, 2, 2), shape(0, 0, 1, 0, 2, 0, 1, 1), shape(0, 0, 1, 0, 1, 1, 1, 2))
        val t0 = System.nanoTime()
        val plan = MoveSolver(lines8).solve(empty, pieces)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(3, plan.moves.size)
        assertTrue("solve took $ms ms", ms < 4000)
    }
}
