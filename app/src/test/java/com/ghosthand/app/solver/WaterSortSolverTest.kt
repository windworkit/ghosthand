package com.ghosthand.app.solver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WaterSortSolverTest {
    @Test fun poursOnlyTheMatchingRunThatFits() {
        val board = listOf(listOf(1, 2, 2, 2), listOf(1, 1, 2), listOf(1), emptyList())
        assertEquals(listOf(listOf(1, 2, 2), listOf(1, 1, 2, 2), listOf(1), emptyList()),
            WaterSortSolver.apply(board, Pour(0, 1)))
        assertNull(WaterSortSolver.apply(board, Pour(0, 2)))
        assertNull(WaterSortSolver.apply(board, Pour(2, 0)))
    }

    @Test fun completesABoardThatRequiresMovingThroughEmptyTubes() {
        val board = listOf(
            listOf(1, 2, 3, 2), listOf(2, 1, 3, 3), listOf(3, 1, 2, 1),
            emptyList(), emptyList()
        )
        val result = WaterSortSolver.solve(board) as WaterSortSolver.Result.Plan
        val end = result.pours.fold(board) { state, move -> checkNotNull(WaterSortSolver.apply(state, move)) }
        assertEquals(board.flatten().sorted(), end.flatten().sorted())
        assertTrue(end.all { it.isEmpty() || (it.size == 4 && it.distinct().size == 1) })
    }

    @Test fun distinguishesImpossibleLayoutsAndSearchLimits() {
        val board = listOf(listOf(1, 1, 2, 2), listOf(1, 2, 1, 2))
        assertEquals(WaterSortSolver.Result.NoSolution, WaterSortSolver.solve(board))
        assertEquals(WaterSortSolver.Result.SearchLimit, WaterSortSolver.solve(board) { true })
        assertEquals(WaterSortSolver.Result.Plan(emptyList()),
            WaterSortSolver.solve(listOf(listOf(1, 1, 1, 1), emptyList())))
    }

    @Test fun solvesTheFifteenTubeClassicReplayWithinTheAppStateBudget() {
        val board = listOf(
            emptyList(), listOf(1, 2, 3, 4), emptyList(), listOf(5, 6, 7, 5), listOf(8, 1, 2, 9),
            listOf(8, 3, 10, 8), listOf(6, 11, 8, 6), listOf(7, 11, 6, 1), listOf(9, 7, 11, 3),
            listOf(9, 12, 2, 9), listOf(13, 12, 11, 3), listOf(4, 13, 12, 5), listOf(1, 4, 2, 5),
            listOf(10, 13, 7, 10), listOf(10, 4, 13, 12)
        )
        val plan = WaterSortSolver.solve(board, maxStates = 32_000) as WaterSortSolver.Result.Plan
        val end = plan.pours.fold(board) { state, move -> checkNotNull(WaterSortSolver.apply(state, move)) }
        assertEquals(13, end.count { it.size == 4 && it.distinct().size == 1 })
    }
}
