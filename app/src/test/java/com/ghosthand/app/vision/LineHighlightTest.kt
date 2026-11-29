package com.ghosthand.app.vision

import com.ghosthand.app.fixtures.Fixtures
import com.ghosthand.app.game.WoodokuBlastProfile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Live run 4: a right-edge move that completes row 1 (level 117). */
class LineHighlightTest {
    private val before = Fixtures.frame("cover_edge_hl_before")
    private val a = GameFrameAnalyzer(WoodokuBlastProfile).analyze(before)
    private val piece = a.pieces.single { it.cells == listOf(PieceCell(1, 0), PieceCell(1, 1), PieceCell(0, 2), PieceCell(1, 2)) }
    private val g = a.geometry!!
    private val n = g.n
    private val cells = setOf(0 * n + 7, 1 * n + 7, 2 * n + 6, 2 * n + 7)
    private val rows = 1 shl 1

    @Test
    fun onTargetShowsTheRowHighlight() {
        assertTrue(HeldPieceLocator.lineHighlight(before, Fixtures.frame("cover_edge_hl_held"), piece.colour, g, rows, 0, cells))
    }

    @Test
    fun pushedPastTheEdgeShowsNoHighlight() {
        assertFalse(HeldPieceLocator.lineHighlight(before, Fixtures.frame("cover_edge_pushed_held"), piece.colour, g, rows, 0, cells))
    }

    @Test
    fun noHighlightWithoutTheDrag() {
        assertFalse(HeldPieceLocator.lineHighlight(before, before, piece.colour, g, rows, 0, cells))
    }
}
