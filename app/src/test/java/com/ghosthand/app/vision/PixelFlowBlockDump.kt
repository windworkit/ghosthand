package com.ghosthand.app.vision

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File

/** Prints grids, blocks and pig numbers of local frames (PF_FRAMES=dir of .raw files). Skipped without them. */
class PixelFlowBlockDump {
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
            val l = r.findLayout(im) ?: continue
            val g = r.findGrid(im, l)
            out.appendLine("== ${f.name} grid=${g?.let { "%.2f x %.2f at %.1f,%.1f %dx%d".format(it.cw, it.ch, it.x0, it.y0, it.cols, it.rows) }}")
            val s = r.readPigs(im, l)
            fun say(p: PfSeenPig?) = if (p == null) "-" else "${r.readAmmo(im, l, p)}" + (if (p.hidden) "?" else "")
            out.appendLine("slots ${s.slots.joinToString(" ") { say(it) }} pigs ${s.columns.joinToString(" | ") { c -> c.joinToString(" ") { say(it) } }}")
            if (g == null) continue
            var cells = r.readCells(im, l, g)
            val finder = PfBlockFinder()
            val blocks = r.readBlocks(im, l, g, cells)
            out.appendLine("blocks ${blocks.size} " + blocks.joinToString(" ") { "(${it.c},${it.r} ${it.w}x${it.h} %06x =${it.hits})".format(it.rgb) })
            val track = com.ghosthand.app.solver.PfTrack(g.cols, g.rows)
            out.appendLine("free ${r.readFree(im, l)} belt " + r.readBelt(im, l, g, track)?.riders?.joinToString("  ") { q -> "${q.pos}=${r.readAmmo(im, l, g, track, q)}" })
            val a = System.nanoTime(); var k = 0; repeat(300) { for (p in s.slots + s.columns.map { c -> c.firstOrNull() }) if (p != null) { k++; r.readAmmo(im, l, p) } }
            val b = System.nanoTime(); repeat(100) { finder.find(im, l, g) }; val e = System.nanoTime()
            out.appendLine("time %.3f ms a number, %.2f ms blocks".format((b - a) / 1e6 / k.coerceAtLeast(1), (e - b) / 1e8))
            val pal = PfPalette(); pal.learn(cells); s.columns.flatten().forEach { pal.pig(it.rgb) }
            val at = HashMap<Int, PfBlock>(); for (b in blocks) for (y in 0 until b.h) for (x in 0 until b.w) at[(b.r + y) * g.cols + b.c + x] = b
            for (y in 0 until g.rows) out.appendLine((0 until g.cols).joinToString("") { x ->
                val b = at[y * g.cols + x]; val c = cells[y * g.cols + x]
                if (b != null) (if (x == b.c && y == b.r) "[" else if (x == b.c + b.w - 1 && y == b.r + b.h - 1) "]" else if (x == b.c + b.w - 1) "|" else if (y == b.r + b.h - 1) "_" else "+") else if (c == PixelFlowReader.NONE) "." else "%06x".format(c).let { h -> "${h[0]}" } })
        }
        File(dir, "blocks.txt").writeText(out.toString())
    }
}
