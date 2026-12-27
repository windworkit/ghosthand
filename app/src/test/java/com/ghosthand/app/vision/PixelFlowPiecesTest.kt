package com.ghosthand.app.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

class PixelFlowPiecesTest {
    private val colors = listOf(0xfbfdfc, 0xa62626, 0x3fd0ea, 0x7d32ea, 0x44444a, 0xf4db60, 0xde9338, 0xf0e6b0)
    private val n = 20
    private fun picture(seed: Int = 0) = Array(n) { r -> IntArray(n) { c -> colors[(r / 2 + c / 3 + seed) % colors.size] } }

    private class Seen(val pieces: List<PfPiece>, val g: PfGrid, val left: Int, val top: Int, val raw: IntArray) {
        fun of(kind: PfKind) = pieces.filter { it.kind == kind }
        /** Column, row, width and height of a piece, counted from the corner of the drawn picture. */
        fun box(p: PfPiece): List<Int> { val c = p.cells.map { it % g.cols }; val r = p.cells.map { it / g.cols }; return listOf(c.min() - left, r.min() - top, c.max() - c.min() + 1, r.max() - r.min() + 1) }
    }

    private fun see(paint: PixelFlowPiecesPaint, size: Int = n, cell: Float = 27f): Seen {
        val im = paint.p.image(); val r = PixelFlowReader(); val l = r.findLayout(im); assertNotNull("layout", l)
        val g = r.findGrid(im, l!!); assertNotNull("grid", g); g!!
        assertTrue("cell ${g.cw}", abs(g.cw - cell * paint.p.u) < .25f)
        val raw = PfPieceFinder().mend(im, l, g, r.readCells(im, l, g))
        val left = ((paint.p.cx - size * cell / 2 * paint.p.u - g.x0) / g.cw).roundToInt(); val top = ((paint.p.slotY - 650 * paint.p.u - size * cell * paint.p.u * .94f / 2 - g.y0) / g.ch).roundToInt()
        return Seen(PfPieceFinder().find(im, l, g, raw, r.readBlocks(im, l, g, raw)), g, left, top, raw)
    }
    private fun paint(seed: Int = 0) = PixelFlowPiecesPaint(picture(seed), 27f)

    @Test fun plainBoardsHaveNoPieces() {
        for (seed in 0..7) assertEquals("seed $seed", emptyList<PfKind>(), see(PixelFlowPiecesPaint(Array(n) { r -> IntArray(n) { c -> if ((r * 7 + c * 5 + seed) % 13 == 0) -1 else colors[(r * r * 3 + c * (seed + 2) + r * c) % colors.size] } }, 27f)).pieces.map { it.kind })
        // Whole fields of one shade, those of ice, wood and question marks among them.
        for (rgb in colors + listOf(0x74779a, 0xb4b8d8, 0xb77c4c, 0xa0eefa, 0xdec672)) assertEquals("%06x".format(rgb), emptyList<PfKind>(), see(PixelFlowPiecesPaint(Array(n) { IntArray(n) { rgb } }, 27f)).pieces.map { it.kind })
    }

    @Test fun gatesWithTheHeadLast() {
        val a = paint(); a.gate(2, 4, 12, true, 0xc257a5); a.gate(17, 7, 11, false, 0x55b834)
        val s = see(a); assertEquals(s.pieces.map { it.kind }.toString(), 2, s.of(PfKind.GATE).size)
        val (x, y) = s.of(PfKind.GATE).partition { s.box(it)[3] == 2 }.let { it.first.single() to it.second.single() }
        assertEquals(listOf(2, 4, 12, 2), s.box(x)); assertEquals(listOf(17, 7, 2, 11), s.box(y))
        assertTrue("head right", x.cells[0] % s.g.cols - s.left >= 12); assertTrue("head low", y.cells[0] / s.g.cols - s.top >= 16)
        assertEquals(24, x.hits)
    }

    @Test fun aSnakeAlongItsPath() {
        val a = paint(); a.snake(listOf(5 to 5, 12 to 5, 12 to 12, 4 to 12, 4 to 16), 0xe59ab0)
        val s = see(a); assertEquals(listOf(PfKind.SNAKE), s.pieces.map { it.kind })
        val p = s.pieces[0]; assertEquals(listOf(3, 4, 10, 13), s.box(p)); assertTrue("nest first", p.cells[0] / s.g.cols - s.top >= 15)
    }

    @Test fun wallsAreForEver() {
        val a = paint(); a.wall(0, 2, 15); a.wall(18, 3, 14)
        val s = see(a); assertEquals(listOf(PfKind.WALL, PfKind.WALL), s.pieces.map { it.kind }); assertEquals(listOf(0, 2, 2, 15), s.box(s.pieces.minBy { s.box(it)[0] }))
    }

    @Test fun surpriseCubes() {
        val a = paint(); for (r in 5..12) for (c in 4..13) a.question(c, r)
        val s = see(a); assertEquals(listOf(PfKind.HIDDEN_CUBE), s.pieces.map { it.kind }); assertEquals(80, s.pieces[0].cells.size); assertEquals(listOf(4, 5, 10, 8), s.box(s.pieces[0]))
    }

    @Test fun keys() {
        val a = paint(); a.key(3, 4); a.key(3, 7); a.key(14, 10)
        val s = see(a); assertEquals(s.pieces.map { "${it.kind} ${s.box(it)}" }.toString(), 3, s.of(PfKind.KEY).size)
        assertEquals(listOf(listOf(3, 4, 2, 2), listOf(3, 7, 2, 2), listOf(14, 10, 2, 2)), s.of(PfKind.KEY).map(s::box)); assertEquals(3, s.pieces.size)
    }

    @Test fun pixelPipes() {
        val a = paint(); a.pipe(3, 4, 0xf2c23e, 20); a.pipe(12, 11, 0x4a8fe8, 7)
        val s = see(a); assertEquals(listOf(listOf(3, 4, 3, 3), listOf(12, 11, 3, 3)), s.of(PfKind.PIPE).map(s::box)); assertEquals(listOf(20, 7), s.of(PfKind.PIPE).map { it.hits }); assertEquals(2, s.pieces.size)
    }

    @Test fun iceAndWood() {
        val a = paint(); a.slab(2, 2, 14, 8, 100, false); a.slab(5, 12, 9, 6, 5, true)
        val s = see(a); assertEquals(setOf(PfKind.ICE, PfKind.WOOD), s.pieces.map { it.kind }.toSet())
        assertEquals(listOf(2, 2, 14, 8), s.box(s.of(PfKind.ICE).single())); assertEquals(100, s.of(PfKind.ICE)[0].hits)
        assertEquals(listOf(5, 12, 9, 6), s.box(s.of(PfKind.WOOD).single())); assertEquals(5, s.of(PfKind.WOOD)[0].hits)
    }

    @Test fun eggsInATray() {
        val a = paint(); a.eggs(1, 14, listOf(0x2f7fe0, 0xc02030, 0xf0c030, 0x70d838)); a.eggs(14, 3, listOf(0xc02030, null, null, 0x2f7fe0))
        val s = see(a); val e = s.of(PfKind.EGG)
        assertEquals(s.pieces.map { "${it.kind} ${s.box(it)}" }.toString(), 6, e.size)
        assertTrue(e.any { s.box(it) == listOf(1, 14, 2, 2) && PfColor.gap(it.rgb, 0x2f7fe0) < 10 }); assertTrue(s.of(PfKind.TRAY).isNotEmpty())
    }

    /** Something never seen before: a big smooth thing of a cube colour. */
    @Test fun unknownThingsBlock() {
        val a = paint(); a.p.rect(300f, 440f, 400f, 520f, 0x101014); a.p.rect(303f, 443f, 397f, 517f, 0xa62626)
        val s = see(a); assertEquals(listOf(PfKind.UNKNOWN), s.pieces.map { it.kind }); assertTrue(s.pieces[0].cells.size >= 9)
    }

    // ---- queue --------------------------------------------------------------------------------

    private fun queue(draw: PixelFlowPiecesPaint.() -> Unit): List<List<PfPlace>> {
        val a = paint(); a.draw(); val im = a.p.image(); val r = PixelFlowReader(); val l = r.findLayout(im)!!; val q = PfQueueSorter()
        val s = r.readPigs(im, l); val n = q.columns(im, l, s.columns.size)
        return q.sort(im, l, r.readPigs(im, l, n))
    }

    @Test fun locksAtTheFrontKeepTheirColumns() {
        val q = queue { lock(0, 3, 0); pig(1, 3, 0, 0x2f8f30, 10); lock(2, 3, 0); pig(0, 3, 1, 0xde7a38, 10); pig(1, 3, 1, 0x60d850, 20); lock(2, 3, 1) }
        assertEquals(listOf(listOf(PfStand.LOCK, PfStand.PIG), listOf(PfStand.PIG, PfStand.PIG), listOf(PfStand.LOCK, PfStand.LOCK)), q.map { c -> c.map { it.stand } })
        assertTrue(q[0][0].pig.hidden); assertTrue(!q[1][0].pig.hidden)
    }

    @Test fun yellowPigsAreNotLocks() {
        for (ammo in listOf(1, 10, 11, 8, 40)) assertEquals("$ammo", listOf(PfStand.PIG, PfStand.PIG), queue { pig(0, 2, 0, 0xf4db60, ammo); pig(1, 2, 0, 0xdec672, ammo) }.map { it[0].stand })
    }

    @Test fun hiddenFrozenAndPiped() {
        val q = queue { pig(0, 4, 0, 0xfbfdfc, 20); pigPipe(0, 4, 1, 8); frozen(1, 4, 0); pig(1, 4, 1, 0x4a8fe8, 20); pig(2, 4, 0, 0x3fd0ea, 20); hiddenPig(2, 4, 1); pig(3, 4, 0, 0x7d32ea, 30); hammer(3, 4, 1) }
        assertEquals(listOf(listOf(PfStand.PIG, PfStand.PIG_PIPE), listOf(PfStand.FROZEN, PfStand.PIG), listOf(PfStand.PIG, PfStand.HIDDEN), listOf(PfStand.PIG, PfStand.HAMMER)), q.map { c -> c.map { it.stand } })
        assertEquals(8, q[0][1].count)
    }

    @Test fun boosterButtonsAreNoPlaces() {
        val q = queue { for (c in 0..2) for (r in 0..1) pig(c, 3, r, colors[c + r], 20); boosters() }
        assertEquals(listOf(2, 2, 2), q.map { it.size }); assertTrue(q.flatten().all { it.stand == PfStand.PIG })
    }

    // ---- recordings and real screens ----------------------------------------------------------

    /** Pictures cut from recordings (cat) and the running game (real), kept outside the project: 720 px wide raw RGB. */
    private val dir = System.getenv("PF_PIECES")?.let(::File)
    private fun load(f: File): PfImage { val b = f.readBytes(); val w = 720; val h = b.size / 3 / w; return PfImage(IntArray(w * h) { -0x1000000 or (b[it * 3].toInt() and 255 shl 16) or (b[it * 3 + 1].toInt() and 255 shl 8) or (b[it * 3 + 2].toInt() and 255) }, w, h) }
    private fun recorded(name: String): Pair<PfImage, PfLayout> = load(File(dir, "cat/$name.rgb")) to PfLayout(360f, 1196f, 149.6f * .866f, File(dir, "cat/$name.txt").readText().trim().toInt(), 60)
    private fun kinds(name: String): Map<PfKind, Int> { val (im, l) = recorded(name); val r = PixelFlowReader(); val g = r.findGrid(im, l)!!; val raw = PfPieceFinder().mend(im, l, g, r.readCells(im, l, g)); return PfPieceFinder().find(im, l, g, raw, r.readBlocks(im, l, g, raw)).groupingBy { it.kind }.eachCount() }
    private fun stands(name: String): List<List<PfStand>> { val (im, l) = recorded(name); val r = PixelFlowReader(); val q = PfQueueSorter(); val n = q.columns(im, l, r.readPigs(im, l).columns.size); return q.sort(im, l, r.readPigs(im, l, n)).map { c -> c.map { it.stand } } }

    @Test fun recordedPieces() {
        assumeTrue(dir != null)
        for ((name, kind, count) in listOf(Triple("keys", PfKind.KEY, 4), Triple("gate", PfKind.GATE, 2), Triple("pipe", PfKind.PIPE, 4), Triple("cube", PfKind.HIDDEN_CUBE, 1), Triple("cube2", PfKind.HIDDEN_CUBE, 1),
            Triple("snake", PfKind.SNAKE, 1), Triple("wall", PfKind.WALL, 2), Triple("egg", PfKind.EGG, 8), Triple("ice", PfKind.ICE, 1), Triple("ice2", PfKind.ICE, 1), Triple("l260", PfKind.ICE, 1), Triple("wood", PfKind.WOOD, 1))) {
            val k = kinds(name); println("PF rec $name want $kind x$count got $k ${if (k[kind] == count) "ok" else "DIFFERENT"}")
        }
        for (name in listOf("lock", "pigpipe", "pigpipe2", "frozen", "frozen2", "l300", "conn")) println("PF rec $name ${stands(name)}")
    }

    /** Boards of the running game, all of ordinary levels: nothing special may be seen on them. */
    @Test fun realBoardsHaveNoPieces() {
        assumeTrue(dir != null)
        for (f in File(dir, "real").listFiles()!!.filter { it.extension == "rgb" }.sorted()) {
            val im = load(f); val r = PixelFlowReader(); val l = r.findLayout(im) ?: continue
            val s = r.readPigs(im, l); val q = PfQueueSorter(); assertEquals(f.name, s.columns.size, q.columns(im, l, s.columns.size))
            val stands = q.sort(im, l, s).flatten().map { it.stand }
            assertTrue("${f.name} $stands", stands.all { it == PfStand.PIG })
            val g = r.findGrid(im, l) ?: continue; val raw = PfPieceFinder().mend(im, l, g, r.readCells(im, l, g))
            assertEquals(f.name, emptyList<PfKind>(), PfPieceFinder().find(im, l, g, raw, r.readBlocks(im, l, g, raw)).map { it.kind })
        }
    }
}
