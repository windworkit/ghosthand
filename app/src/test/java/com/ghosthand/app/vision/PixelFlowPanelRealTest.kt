package com.ghosthand.app.vision

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Real screens as 720 px raw RGB, in the folder named by PF_REAL (not part of the project). */
class PixelFlowPanelRealTest {
    @Test fun continueIsFoundOnWinPanelsOnly() {
        val dir = System.getenv("PF_REAL")?.let(::File)
        assumeTrue(dir?.isDirectory == true)
        var wins = 0
        for (f in dir!!.listFiles { f -> f.extension == "rgb" }!!.sorted()) {
            val b = f.readBytes(); val h = b.size / 3 / 720
            val im = PfImage(IntArray(720 * h) { i -> (0xff shl 24) or ((b[i * 3].toInt() and 255) shl 16) or ((b[i * 3 + 1].toInt() and 255) shl 8) or (b[i * 3 + 2].toInt() and 255) }, 720, h)
            val go = PixelFlowPanel.button(im)
            if (go != null) println("PF panel ${f.name} $go")
            if (go?.won == true) { wins++; assertTrue(f.name, go.x in .24f..(.36f) || go.x in .47f..(.53f)); assertTrue(f.name, go.y in .6f..(.72f)) }
            if (f.name == "win_l14.rgb") assertTrue("level 14", go?.won == true)
        }
        println("PF panels won: $wins")
    }
}
