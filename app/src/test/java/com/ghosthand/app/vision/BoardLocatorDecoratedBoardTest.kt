package com.ghosthand.app.vision

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class BoardLocatorDecoratedBoardTest {

    @Test
    fun flowerAndVineOverlaysDoNotHideTheDarkBlueBoardOrOccupyItsEmptyCells() {
        val frame = decoratedBoardFrame()
        val lum = frame.lumPlane()

        val geometry = BoardLocator.locate(frame, 8, lum)
        assertNotNull("decorated 8x8 board should still be located", geometry)
        geometry!!

        assertTrue("unexpected board pitch ${geometry.pitch}", abs(geometry.pitch - 78f) < 4f)
        assertTrue("unexpected x origin ${geometry.x0}", abs(geometry.x0 - 17f) < 5f)
        assertTrue("unexpected y origin ${geometry.y0}", abs(geometry.y0 - 429f) < 5f)
        assertTrue("fallback geometry should remain valid on the next frame",
            BoardLocator.stillMatches(frame, geometry, lum))

        val board = BoardCellReader.read(frame, geometry, maxEmptyValue = 150, lum = lum)
        assertTrue("dark empty cells under the decorative vines must not be marked occupied: ${board.asText()}",
            board.cells.all { it == CellKind.EMPTY })
    }

    /**
     * Synthetic Fold-cover screenshot: a navy 8x8 board with faint cell seams and flower/vine
     * ornaments that repeatedly interrupt the outside frame. The ornaments sit on grid seams,
     * not in cell centres, just as they do in the flower level.
     */
    private fun decoratedBoardFrame(): Frame {
        val width = 658
        val height = 1536
        val purple = 0xFF74318F.toInt()
        val navy = 0xFF1C2554.toInt()
        val seam = 0xFF16204B.toInt()
        val green = 0xFF28A85B.toInt()
        val pink = 0xFFE78FB4.toInt()
        val orange = 0xFFE39A35.toInt()
        val pixels = IntArray(width * height) { purple }

        fill(pixels, width, 10, 422, 648, 1061, navy)

        val x0 = 16.75f
        val y0 = 429f
        val pitch = 77.875f
        for (i in 0..8) {
            val x = (x0 + i * pitch).toInt()
            val y = (y0 + i * pitch).toInt()
            fill(pixels, width, x - 1, 422, x + 1, 1061, seam)
            fill(pixels, width, 10, y - 1, 648, y + 1, seam)
        }

        // Repeated flowers/leaves cover the outside border and leave no single long,
        // high-contrast vertical or horizontal frame edge for the primary detector.
        for (y in 430 until 1060 step 72) {
            fill(pixels, width, 8, y, 14, minOf(y + 34, 1061), green)
            fill(pixels, width, 644, y + 18, 650, minOf(y + 52, 1061), green)
            disc(pixels, width, 11, y + 16, 9, orange)
            disc(pixels, width, 647, y + 34, 9, pink)
        }
        for (x in 18 until 645 step 78) {
            fill(pixels, width, x, 418, minOf(x + 34, 648), 425, green)
            fill(pixels, width, x + 30, 1057, minOf(x + 64, 648), 1064, green)
            disc(pixels, width, x + 16, 422, 8, orange)
            disc(pixels, width, x + 46, 1060, 8, pink)
        }

        return Frame(width, height, pixels)
    }

    private fun fill(pixels: IntArray, width: Int, x0: Int, y0: Int, x1: Int, y1: Int, colour: Int) {
        val left = x0.coerceIn(0, width)
        val right = x1.coerceIn(0, width)
        val top = y0.coerceIn(0, pixels.size / width)
        val bottom = y1.coerceIn(0, pixels.size / width)
        for (y in top until bottom) for (x in left until right) {
            pixels[y * width + x] = colour
        }
    }

    private fun disc(pixels: IntArray, width: Int, cx: Int, cy: Int, radius: Int, colour: Int) {
        for (y in cy - radius..cy + radius) for (x in cx - radius..cx + radius) {
            if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= radius * radius) {
                if (x in 0 until width && y in 0 until pixels.size / width) {
                    pixels[y * width + x] = colour
                }
            }
        }
    }
}
