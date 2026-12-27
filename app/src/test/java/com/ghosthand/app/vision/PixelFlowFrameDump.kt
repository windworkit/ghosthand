package com.ghosthand.app.vision

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File

/** Prints what the reader sees in local frames (PF_FRAMES=dir of .raw files). Skipped without them. */
class PixelFlowFrameDump {
    @Test fun dump() {
        val dir = System.getenv("PF_FRAMES")?.let(::File)
        assumeTrue(dir != null && dir.isDirectory)
        val out = StringBuilder()
        for (f in dir!!.listFiles()!!.filter { it.extension == "raw" }.sorted()) {
            val im = DataInputStream(f.inputStream().buffered()).use { d ->
                val w = d.readInt(); val h = d.readInt(); val b = d.readBytes()
                PfImage(IntArray(w * h) { i -> (b[3 * i].toInt() and 255 shl 16) or (b[3 * i + 1].toInt() and 255 shl 8) or (b[3 * i + 2].toInt() and 255) }, w, h)
            }
            val r = PixelFlowReader()
            val t0 = System.nanoTime()
            val l = r.findLayout(im)
            out.appendLine("PF == ${f.name} ${im.w}x${im.h} layout=$l")
            if (l == null) continue
            val t1 = System.nanoTime(); val g = r.findGrid(im, l); val t2 = System.nanoTime()
            val s = r.readPigs(im, l)
            val pal = PfPalette()
            if (g != null) pal.learn(r.readCells(im, l, g))
            fun show(p: PfSeenPig?) = if (p == null) "-" else "%06x#%d%s%s%s%s".format(p.rgb, pal.pig(p.rgb), if (p.hidden) "?" else "", if (p.linkRight) ">" else "", if (p.linkDownLeft) "/" else "", if (p.linkDownRight) "\\" else "") + (if (p.linkFarLeft) "//" else "") + (if (p.linkFarRight) "\\\\" else "")
            out.appendLine("PF slots ${s.slots.joinToString(" ") { show(it) }}")
            s.columns.forEachIndexed { i, c -> out.appendLine("PF col$i ${c.joinToString(" ") { show(it) }}") }
            out.appendLine("PF grid=$g  ms layout ${(t1 - t0) / 1000000} grid ${(t2 - t1) / 1000000}")
            if (g == null) continue
            val cells = r.readCells(im, l, g)
            r.readBelt(im, l, g, com.ghosthand.app.solver.PfTrack(g.cols, g.rows)).let { b -> out.appendLine("PF belt len=${2 * (g.cols + g.rows) + 12} riders=" + b?.riders?.joinToString { "${it.pos}:%06x".format(it.rgb) }) }
            out.appendLine("PF seeds " + (0 until pal.size).joinToString { "$it=%06x".format(pal.rgb(it)) })
            for (y in 0 until g.rows) out.appendLine("PF " + (0 until g.cols).joinToString("") { x ->
                when (val c = pal.cube(cells[y * g.cols + x]).toInt()) { -1 -> "."; -2 -> "#"; else -> ('0' + c).toString() } })
        }
        File(dir, "dump.txt").writeText(out.toString())
    }
}
