package com.ghosthand.app.vision

import com.ghosthand.app.solver.Pour
import com.ghosthand.app.solver.WaterSortSolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WaterSortReaderTest {
    @Test fun readsAlignedRowsWithFullMixedAndEmptyTubes() {
        val image = scene(listOf(listOf(RED, BLUE, BLUE, RED), listOf(BLUE, RED, RED, BLUE), emptyList()))
        val board = checkNotNull(WaterSortReader.read(image, WIDTH, HEIGHT))
        assertEquals(listOf(listOf(1, 2, 2, 1), listOf(2, 1, 1, 2), emptyList()), board.stacks)
        assertTrue(board.tubes[2].y > board.tubes[0].y)
        assertTrue(board.tubes[0].x < board.tubes[1].x)
    }

    @Test fun verifiesExpectedPourAgainstAnIndependentRead() {
        val first = checkNotNull(WaterSortReader.read(
            scene(listOf(listOf(RED, BLUE, BLUE, RED), listOf(BLUE, RED, RED, BLUE), emptyList())), WIDTH, HEIGHT
        ))
        val second = checkNotNull(WaterSortReader.read(
            scene(listOf(listOf(RED, BLUE, BLUE), listOf(BLUE, RED, RED, BLUE), listOf(RED))), WIDTH, HEIGHT
        ))
        val expected = checkNotNull(WaterSortSolver.apply(first.stacks, Pour(0, 2)))
        assertTrue(second.matches(expected, first))
        assertFalse(second.matches(first.stacks, first))
    }

    @Test fun rejectsAnObscuredLayerAndAnEmptyScreen() {
        val pixels = scene(listOf(listOf(RED, BLUE, BLUE, RED), listOf(BLUE, RED, RED, BLUE), emptyList()))
        for (y in 254 until 264) for (x in 96 until 124) pixels[y * WIDTH + x] = 0xb1afaa
        assertNull(WaterSortReader.read(pixels, WIDTH, HEIGHT))
        assertNull(WaterSortReader.read(IntArray(WIDTH * HEIGHT) { BACKGROUND }, WIDTH, HEIGHT))
    }

    private fun scene(stacks: List<List<Int>>): IntArray {
        val image = IntArray(WIDTH * HEIGHT) { index ->
            val shade = index / WIDTH / 80
            BACKGROUND + shade * 0x010101
        }
        for ((index, stack) in stacks.withIndex()) {
            val x = listOf(110, 230, 180)[index]
            val floor = if (index == 2) 445 else 290
            for (y in floor - 105..floor) {
                for (column in x - 17..x + 17) {
                    val layer = (floor - 3 - y) / 12
                    val rgb = when {
                        column <= x - 15 || column >= x + 15 || y >= floor - 2 -> 0xbad0e3
                        y <= floor - 3 && y > floor - 3 - 12 * stack.size ->
                            stack[layer] + if (column < x - 3) 0x080808 else 0
                        else -> image[y * WIDTH + column]
                    }
                    image[y * WIDTH + column] = rgb
                }
            }
        }
        return image
    }

    companion object {
        private const val WIDTH = 360
        private const val HEIGHT = 720
        private const val BACKGROUND = 0x232a40
        private const val RED = 0xde271d
        private const val BLUE = 0x2858d9
    }
}
