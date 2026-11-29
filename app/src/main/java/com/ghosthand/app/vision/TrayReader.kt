package com.ghosthand.app.vision

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** A cell of a piece shape: x = column, y = row, both from the shape's top-left. */
data class PieceCell(val x: Int, val y: Int)

data class TrayPiece(
    val cells: List<PieceCell>,
    val w: Int,
    val h: Int,
    /** Tray bounding box in frame pixels (inclusive). */
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    /** Measured tray cell pitch in pixels. */
    val trayPitch: Float,
    val slot: Int,
    /** Mean colour of the piece faces (ARGB without alpha). */
    val colour: Int,
    /** True when every sampled cell was clearly inside or outside the piece. */
    val crisp: Boolean,
) {
    val shapeKey: String get() = "${w}x$h:" + cells.sortedWith(compareBy({ it.y }, { it.x })).joinToString(",") { "${it.x}${it.y}" }
    private val cellW get() = (right - left + 1f) / w
    private val cellH get() = (bottom - top + 1f) / h
    fun cellCenterX(c: PieceCell) = left + (c.x + 0.5f) * cellW
    fun cellCenterY(c: PieceCell) = top + (c.y + 0.5f) * cellH

    /** Touch point: the piece cell closest to the bounding-box centre (always on the piece). */
    fun grabPoint(): Pair<Float, Float> {
        val bx = (left + right) / 2f
        val by = (top + bottom) / 2f
        val c = cells.minByOrNull { (cellCenterX(it) - bx).let { d -> d * d } + (cellCenterY(it) - by).let { d -> d * d } }!!
        return cellCenterX(c) to cellCenterY(c)
    }
}

data class TrayRead(val pieces: List<TrayPiece>, val top: Int, val bottom: Int, val threshold: Float)

/**
 * Reads the pieces waiting below the board. Pieces are separated by empty
 * columns (so diagonal pieces whose cells only touch at corners stay one piece),
 * the tray pitch is anchored to board pitch x profile tray scale and refined
 * against the measured piece sizes, and the background threshold adapts to the
 * patterned tray background (a red piece on the red level background is only
 * ~115 RGB units away from it).
 */
object TrayReader {
    fun read(frame: Frame, g: BoardGeometry, trayScale: Float, slots: Int, maxPieceSize: Int, allowDiagonal: Boolean): TrayRead {
        val p = g.pitch
        val w = frame.width
        val top = (g.y0 + g.n * p + p * 0.25f).toInt().coerceIn(0, frame.height - 1)
        val bottom = minOf(frame.height, (top + p * 3.2f).toInt())
        val rows = bottom - top
        if (rows < 8) return TrayRead(emptyList(), top, bottom, 0f)

        // background = per-channel median of the tray band
        val hr = IntArray(256); val hg = IntArray(256); val hb = IntArray(256)
        for (y in top until bottom) for (x in 0 until w) {
            val px = frame.argb[y * w + x]
            hr[(px shr 16) and 0xFF]++; hg[(px shr 8) and 0xFF]++; hb[px and 0xFF]++
        }
        val total = rows * w
        fun median(h: IntArray): Int { var s = 0; for (i in 0..255) { s += h[i]; if (s * 2 >= total) return i }; return 255 }
        val br = median(hr); val bg = median(hg); val bb = median(hb)
        val dist = IntArray(total)
        val hd = IntArray(766)
        for (y in top until bottom) for (x in 0 until w) {
            val px = frame.argb[y * w + x]
            val d = abs(((px shr 16) and 0xFF) - br) + abs(((px shr 8) and 0xFF) - bg) + abs((px and 0xFF) - bb)
            dist[(y - top) * w + x] = d
            hd[d]++
        }
        var acc = 0; var p75 = 0
        for (i in 0..765) { acc += hd[i]; if (acc * 4 >= total * 3) { p75 = i; break } }
        val thr = (p75 * 4f + 25f).coerceIn(45f, 120f)
        // Drop shadows are darker than the background with the same chromaticity;
        // they are not piece pixels (they inflated boxes on the blue theme).
        val bgLum = (br * 299 + bg * 587 + bb * 114) / 1000f
        val bgSum = maxOf(1, br + bg + bb).toFloat()
        val mask = BooleanArray(total) { i ->
            if (dist[i] <= thr) return@BooleanArray false
            val px = frame.argb[(i / w + top) * w + i % w]
            val r = (px shr 16) and 0xFF; val gg = (px shr 8) and 0xFF; val b = px and 0xFF
            val l = (r * 299 + gg * 587 + b * 114) / 1000f
            if (l >= bgLum * 0.85f) return@BooleanArray true
            val sum = maxOf(1, r + gg + b).toFloat()
            val chroma = abs(r / sum - br / bgSum) + abs(gg / sum - bg / bgSum) + abs(b / sum - bb / bgSum)
            chroma >= 0.12f
        }

        val cols = IntArray(w)
        for (y in 0 until rows) for (x in 0 until w) if (mask[y * w + x]) cols[x]++
        val segs = mutableListOf<IntArray>()
        var inSeg = false; var s = 0; var e = 0; var gap = 0
        for (x in 0 until w) {
            if (cols[x] > 2) {
                if (!inSeg) { s = x; inSeg = true }
                gap = 0; e = x
            } else if (inSeg) {
                gap++
                if (gap > p * 0.3f) { segs.add(intArrayOf(s, e)); inSeg = false }
            }
        }
        if (inSeg) segs.add(intArrayOf(s, e))

        data class Box(val l: Int, val t: Int, val r: Int, val b: Int)
        val boxes = mutableListOf<Box>()
        val nominal = p * trayScale
        for (sg in segs) {
            var t = -1; var b = -1
            for (y in 0 until rows) {
                var cnt = 0
                for (x in sg[0]..sg[1]) if (mask[y * w + x]) cnt++
                if (cnt > 2) { if (t < 0) t = y; b = y }
            }
            if (t < 0) continue
            val bx = Box(sg[0], t + top, sg[1], b + top)
            if (bx.r - bx.l + 1 < nominal * 0.5f || bx.b - bx.t + 1 < nominal * 0.5f) continue
            boxes.add(bx)
        }
        if (boxes.isEmpty()) return TrayRead(emptyList(), top, bottom, thr)

        val dims = boxes.flatMap { listOf(it.r - it.l + 1, it.b - it.t + 1) }
        var tp = nominal
        var bestErr = Float.MAX_VALUE
        var cand = nominal * 0.92f
        while (cand <= nominal * 1.08f) {
            var err = 0f
            for (d in dims) {
                val k = max(1, ((d + 0.05f * cand) / cand).roundToInt())
                err += abs(d - (k * cand - 0.05f * cand))
            }
            if (err < bestErr - 1e-4f) { bestErr = err; tp = cand }
            cand += 0.1f
        }

        val pieces = mutableListOf<TrayPiece>()
        for (bx in boxes) {
            val bw = bx.r - bx.l + 1
            val bh = bx.b - bx.t + 1
            val wc = max(1, ((bw + 0.05f * tp) / tp).roundToInt())
            val hc = max(1, ((bh + 0.05f * tp) / tp).roundToInt())
            if (wc > maxPieceSize || hc > maxPieceSize) continue
            val cw = bw.toFloat() / wc
            val ch = bh.toFloat() / hc
            val cells = mutableListOf<PieceCell>()
            var crisp = true
            var sr = 0L; var sgc = 0L; var sb = 0L; var nn = 0
            for (yy in 0 until hc) for (xx in 0 until wc) {
                val cx = (bx.l + (xx + 0.5f) * cw).toInt()
                val cy = (bx.t + (yy + 0.5f) * ch).toInt()
                fun fill(px: Int, py: Int, r: Int): Float {
                    var on = 0; var all = 0
                    for (y in py - r..py + r) for (x in px - r..px + r) {
                        if (y < top || y >= bottom || x < 0 || x >= w) continue
                        all++
                        if (mask[(y - top) * w + x]) on++
                    }
                    return if (all == 0) 0f else on.toFloat() / all
                }
                // Centre patch, or a ring on the cell's bevel when the centre holds an icon (star,
                // crate, apple) that can match the tray background. A real cell fills one of them.
                val centre = fill(cx, cy, 3)
                val ox = (cw * 0.3f).toInt(); val oy = (ch * 0.3f).toInt()
                val ring = listOf(-ox to -oy, 0 to -oy, ox to -oy, -ox to 0, ox to 0, -ox to oy, 0 to oy, ox to oy)
                    .map { (dx, dy) -> fill(cx + dx, cy + dy, 1) }.average().toFloat()
                val f = max(centre, ring)
                if (f in 0.3f..0.7f) crisp = false
                if (f > 0.5f) {
                    cells.add(PieceCell(xx, yy))
                    val px = frame.argb[cy * w + cx]
                    sr += (px shr 16) and 0xFF; sgc += (px shr 8) and 0xFF; sb += px and 0xFF; nn++
                }
            }
            if (cells.isEmpty() || !connected(cells, allowDiagonal)) continue
            val colour = if (nn == 0) 0 else (((sr / nn).toInt() shl 16) or ((sgc / nn).toInt() shl 8) or (sb / nn).toInt())
            val slotW = (g.frameRight - g.frameLeft).toFloat() / slots
            val slot = (((bx.l + bx.r) / 2f - g.frameLeft) / slotW).toInt().coerceIn(0, slots - 1)
            pieces.add(TrayPiece(cells, wc, hc, bx.l, bx.t, bx.r, bx.b, tp, slot, colour, crisp))
        }
        return TrayRead(pieces, top, bottom, thr)
    }

    fun connected(cells: List<PieceCell>, allowDiagonal: Boolean): Boolean {
        if (cells.isEmpty()) return false
        val set = cells.toHashSet()
        val seen = HashSet<PieceCell>()
        val stack = ArrayDeque<PieceCell>()
        stack.add(cells[0]); seen.add(cells[0])
        while (stack.isNotEmpty()) {
            val c = stack.removeLast()
            for (dy in -1..1) for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                if (!allowDiagonal && dx != 0 && dy != 0) continue
                val nb = PieceCell(c.x + dx, c.y + dy)
                if (nb in set && seen.add(nb)) stack.add(nb)
            }
        }
        return seen.size == set.size
    }
}
