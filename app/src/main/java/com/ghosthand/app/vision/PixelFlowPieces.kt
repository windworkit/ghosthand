package com.ghosthand.app.vision

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What stands on the board besides cubes and hard blocks. */
enum class PfKind {
    KEY, GATE, PIPE, HIDDEN_CUBE, SNAKE, WALL, EGG, TRAY, ICE, WOOD, UNKNOWN;
    /** Shots of its own colour wear it down. Everything else only stands in the way. */
    val shootable get() = this == GATE || this == SNAKE || this == EGG
}

/**
 * One special object. [cells] are lattice indices; for a gate and a snake they run from the end
 * that goes last. [hits] is what it still takes: the printed number, or for gates, snakes and eggs
 * an estimate. 0 when nothing is known.
 */
class PfPiece(val kind: PfKind, val cells: IntArray, val rgb: Int, val hits: Int = 0)

/**
 * Finds the special objects of a board. Cubes have a dark seam on every side, so the crossings
 * between four cubes are dark crosses. Everything bigger than a cube covers crossings: gates,
 * snakes and walls are two cells wide and show a line of smooth crossings along their middle, ice
 * and wood a whole field of them. Colours only tell these apart, so they may be off by a fair bit.
 *
 * Keeps scratch buffers between calls: use one instance per thread.
 */
class PfPieceFinder {
    private val digits = PfDigits()

    /** [before] is what the last look at the same board gave: it settles doubtful cases. */
    fun find(im: PfImage, l: PfLayout, g: PfGrid, raw: IntArray, blocks: List<PfBlock>, before: List<PfPiece> = emptyList()): List<PfPiece> {
        val out = ArrayList<PfPiece>()
        val taken = BooleanArray(raw.size)
        for (b in blocks) for (r in b.r until b.r + b.h) for (c in b.c until b.c + b.w) taken[r * g.cols + c] = true
        fun add(p: PfPiece?) { if (p != null && p.cells.isNotEmpty() && p.cells.count { taken[it] } * 4 <= p.cells.size) { p.cells.forEach { taken[it] = true }; out += p } }

        hiddenCubes(im, g, raw, if (before.any { it.kind == PfKind.HIDDEN_CUBE }) 1 else 2)?.let(::add)
        val numbers = digits.scan(im, g.x0.toInt() - 2, g.y0.toInt() - 2, (g.x0 + g.cols * g.cw).toInt() + 2, (g.y0 + g.rows * g.ch).toInt() + 2, max(8f, g.ch * .42f), g.ch * 5f)
        for (n in numbers) {
            val c = ((n.x - g.x0) / g.cw).toInt(); val r = ((n.y - g.y0) / g.ch).toInt()
            if (c !in 0 until g.cols || r !in 0 until g.rows || taken[r * g.cols + c]) continue
            add(slab(im, g, raw, n) ?: pipe(im, g, n))
        }
        // Cracks and flying bits can hide a number for a while. The thing is there as long as it looks the same.
        for (p in before) if ((p.kind == PfKind.ICE || p.kind == PfKind.WOOD || p.kind == PfKind.PIPE) &&
            p.cells.count { raw[it] != NONE && PfColor.gap(raw[it], p.rgb) < 45 } * 10 >= p.cells.size * 6) add(p)
        keys(im, l, g).forEach(::add)
        val eggs = eggs(im, l, g, taken)
        eggs.forEach(::add)
        tray(raw, g, eggs)?.let(::add)
        smooth(im, l, g, raw, taken).forEach(::add)
        return out
    }

    /**
     * The reader takes the front face of a column's lowest cube away: a cell with no seam above it.
     * On anything smooth that goes on upwards, cell by cell, until the whole thing is gone. Puts
     * back all but the lowest of such a run, in place.
     */
    fun mend(im: PfImage, l: PfLayout, g: PfGrid, raw: IntArray): IntArray {
        val buf = IntArray(49)
        for (c in 0 until g.cols) {
            var r = 1
            while (r < g.rows) {
                if (raw[r * g.cols + c] != NONE || raw[(r - 1) * g.cols + c] == NONE) { r++; continue }
                var last = -1; val from = r
                while (r < g.rows && raw[r * g.cols + c] == NONE) {
                    var floor = 0
                    for (k in 0 until 49) { buf[k] = im.at(g.x(c) + (k % 7 - 3) * g.cw * .09f, g.y(r) + (k / 7 - 3) * g.ch * .09f); if (PfColor.gap(buf[k], l.floor) < 13) floor++ }
                    if (floor >= 26) break
                    if (last >= 0) raw[(r - 1) * g.cols + c] = last
                    last = PfColor.median(buf) and 0xffffff; r++
                }
                if (r == from) r++
            }
        }
        return raw
    }

    // ---- smooth crossings ---------------------------------------------------------------------

    /** No seam runs through the crossing at the upper left corner of cell ([c], [r]), [reach] of a cell out. */
    private fun open(im: PfImage, g: PfGrid, c: Int, r: Int, reach: Float): Boolean {
        val x = g.x0 + c * g.cw; val y = g.y0 + r * g.ch
        return !PfSeams.upright(im, x, y - reach * g.ch, g.cw) && !PfSeams.level(im, x - reach * g.cw, y, g.ch) &&
            !PfSeams.upright(im, x, y + reach * g.ch, g.cw) && !PfSeams.level(im, x + reach * g.cw, y, g.ch)
    }

    private fun smooth(im: PfImage, l: PfLayout, g: PfGrid, raw: IntArray, taken: BooleanArray): List<PfPiece> {
        val w = g.cols + 1
        val on = BooleanArray(w * (g.rows + 1)); val rgb = IntArray(on.size)
        fun solid(x: Float, y: Float) = PfColor.gap(im.at(x, y), l.floor) >= 13
        for (r in 1 until g.rows) for (c in 1 until g.cols) {
            val i = r * g.cols + c
            if (raw[i] == NONE || raw[i - 1] == NONE || raw[i - g.cols] == NONE || raw[i - g.cols - 1] == NONE) continue
            if (taken[i] || taken[i - 1] || taken[i - g.cols] || taken[i - g.cols - 1]) continue
            val x = g.x0 + c * g.cw; val y = g.y0 + r * g.ch
            if (!solid(x - .3f * g.cw, y - .3f * g.ch) || !solid(x + .3f * g.cw, y + .3f * g.ch) || !solid(x, y) || !open(im, g, c, r, .24f)) continue
            on[r * w + c] = true; rgb[r * w + c] = around(im, x, y, g.cw * .12f)
        }
        // Neighbouring smooth crossings belong together when their colours do. A gate has white stripes.
        fun joined(a: Int, b: Int) = PfColor.gap(rgb[a], rgb[b]) < 60 || white(rgb[a]) || white(rgb[b])
        bridge(on, rgb, w, g, raw, taken) { c, r -> around(im, g.x0 + c * g.cw, g.y0 + r * g.ch, g.cw * .12f) }
        val out = ArrayList<PfPiece>()
        val seen = BooleanArray(on.size)
        for (s in on.indices) if (on[s] && !seen[s]) {
            val group = ArrayList<Int>(); group += s; seen[s] = true
            var k = 0
            while (k < group.size) {
                val v = group[k++]
                for (d in intArrayOf(1, -1, w, -w)) { val t = v + d; if (t in on.indices && on[t] && !seen[t] && joined(v, t)) { seen[t] = true; group += t } }
            }
            // A lone smooth crossing can be a shot, which is white, or a glint; it has to be smooth all over.
            if (group.size <= 2 && !group.all { v -> !white(rgb[v]) && open(im, g, v % w, v / w, .42f) && open(im, g, v % w, v / w, .1f) }) continue
            out += name(im, g, group, rgb, w, raw)?.takeIf { PfColor.gap(it.rgb, l.floor) > 30 } ?: continue
        }
        return out
    }

    /**
     * A shot in flight, a glint or the dark line between two fence posts can break a line of smooth
     * crossings. Fills gaps of up to two between smooth crossings in one row or column when the
     * colour goes on through them; between separate things it does not, as each has a dark outline.
     */
    private fun bridge(on: BooleanArray, rgb: IntArray, w: Int, g: PfGrid, raw: IntArray, taken: BooleanArray, shade: (Int, Int) -> Int) {
        val add = ArrayList<Int>()
        fun free(v: Int): Boolean {
            val c = v % w; val r = v / w; if (c !in 1 until g.cols || r !in 1 until g.rows) return false
            val i = r * g.cols + c
            return intArrayOf(i, i - 1, i - g.cols, i - g.cols - 1).all { raw[it] != NONE && !taken[it] }
        }
        for (v in on.indices) if (on[v]) for (d in intArrayOf(1, w)) {
            if (v + d !in on.indices || on[v + d]) continue
            val end = (2..3).firstOrNull { v + it * d in on.indices && on[v + it * d] } ?: continue
            val gap = (1 until end).map { v + it * d }
            if (!gap.all(::free)) continue
            val shades = gap.map { shade(it % w, it / w) }
            if (end == 2 && wooden(rgb[v]) && wooden(rgb[v + 2 * d])) { add += gap; rgb[gap[0]] = rgb[v]; continue }
            // Part of a line on both sides, or it is just two odd spots near each other.
            if (!on.getOrElse(v - d) { false } && !on.getOrElse(v + (end + 1) * d) { false }) continue
            if (shades.all { PfColor.gap(it, rgb[v]) < 70 || PfColor.gap(it, rgb[v + end * d]) < 70 }) gap.forEachIndexed { k, t -> add += t; rgb[t] = shades[k] }
        }
        for (t in add) on[t] = true
    }

    private fun name(im: PfImage, g: PfGrid, group: List<Int>, rgb: IntArray, w: Int, raw: IntArray): PfPiece? {
        val inside = group.toHashSet()
        fun cellsOf(vs: List<Int>): IntArray {
            val set = LinkedHashSet<Int>()
            for (v in vs) { val i = v / w * g.cols + v % w; set += i; set += i - 1; set += i - g.cols; set += i - g.cols - 1 }
            return set.toIntArray()
        }
        val squares = group.count { it + 1 in inside && it + w in inside && it + w + 1 in inside }
        val plain = group.filter { !white(rgb[it]) }
        val body = PfColor.median(IntArray(plain.size.coerceAtLeast(1)) { rgb[plain.getOrElse(it) { group[0] }] }) and 0xffffff
        if (squares * 5 > group.size || group.size < 3) return PfPiece(PfKind.UNKNOWN, cellsOf(group), body)
        val even = plain.count { PfColor.gap(rgb[it], body) < 60 } * 4 >= plain.size * 3
        // From one end to the other: the two ends are the crossings with a single neighbour.
        val path = walk(group, inside, w)
        val straight = group.all { it % w == group[0] % w } || group.all { it / w == group[0] / w }
        val stripes = (1 until path.size).count { white(rgb[path[it]]) != white(rgb[path[it - 1]]) }
        val kind = when {
            straight && wooden(body) -> PfKind.WALL
            straight && even && stripes >= max(1, group.size / 4) && plain.size * 3 >= group.size -> PfKind.GATE
            path.size >= 5 && plain.size == group.size && even && !icy(body) && path.size * 5 >= group.size * 4 -> PfKind.SNAKE
            else -> PfKind.UNKNOWN
        }
        if (kind == PfKind.WALL) {
            // The dark line of a post on its last crossing hides that one: go on while the wood does.
            val d = if (group.all { it % w == group[0] % w }) g.cols else 1; val side = if (d == 1) g.cols else 1
            val cells = cellsOf(group).toMutableSet()
            for (s in intArrayOf(-1, 1)) { var i = if (s < 0) cells.min() else cells.max() - side; i += s * d
                if (i in raw.indices && i + side in raw.indices && wooden(raw[i]) && wooden(raw[i + side])) { cells += i; cells += i + side } }
            return PfPiece(kind, cells.toIntArray(), body)
        }
        if (!kind.shootable) return PfPiece(kind, cellsOf(group), body)
        // The head of a gate and the nest of a snake are wider than the rest; they go last.
        val cells = cellsOf(if (girth(im, g, path, w, path.size - 1) > girth(im, g, path, w, 0) + .06f) path.reversed() else path)
        return PfPiece(kind, cells, body, estimate(kind, cells.size))
    }

    private fun walk(group: List<Int>, inside: Set<Int>, w: Int): List<Int> {
        fun next(v: Int) = intArrayOf(v + 1, v - 1, v + w, v - w).filter { it in inside }
        val out = LinkedHashSet<Int>()
        var v: Int? = group.minByOrNull { next(it).size }
        while (v != null) { out += v; v = next(v).firstOrNull { it !in out } }
        return out.toList()
    }

    /** Width across the path near one of its ends, in cells: how far its colour reaches to both sides. */
    private fun girth(im: PfImage, g: PfGrid, path: List<Int>, w: Int, at: Int): Float {
        val v = path[at]; val n = path[if (at == 0) 1 else at - 1]
        val x = g.x0 + v % w * g.cw; val y = g.y0 + v / w * g.ch
        val dx = if (v / w == n / w) 0f else g.cw; val dy = if (dx == 0f) g.ch else 0f
        val mid = PfColor.lum(im.at(x, y))
        fun reach(s: Int): Float { var t = .3f; while (t < 1.2f && PfColor.lum(im.at(x + s * dx * t, y + s * dy * t)) > mid * .6f) t += .04f; return t }
        return reach(1) + reach(-1)
    }

    // ---- one-cell question marks --------------------------------------------------------------

    /** All surprise cubes as one piece: grey-violet cells with a pale "?" on them. */
    private fun hiddenCubes(im: PfImage, g: PfGrid, raw: IntArray, least: Int): PfPiece? {
        val sure = BooleanArray(raw.size)
        for (i in raw.indices) if (raw[i] != NONE && slate(raw[i])) sure[i] = question(im, g.x0 + i % g.cols * g.cw, g.y0 + i / g.cols * g.ch, g.cw, g.ch)
        if (sure.count { it } < least) return null
        val shades = raw.indices.filter { sure[it] }.map { raw[it] }.toIntArray()
        val rgb = PfColor.median(shades) and 0xffffff
        // One whose sign is covered by a shot still has the shade of the ones beside it.
        val cells = raw.indices.filter { i ->
            sure[i] || raw[i] != NONE && slate(raw[i]) && PfColor.gap(raw[i], rgb) < 26 && listOf(i - 1, i + 1, i - g.cols, i + g.cols).count { it in raw.indices && sure[it] } >= 2
        }
        return PfPiece(PfKind.HIDDEN_CUBE, cells.toIntArray(), rgb)
    }

    private fun question(im: PfImage, x: Float, y: Float, w: Float, h: Float): Boolean {
        for (dy in -1..1) for (dx in -1..1) {
            fun lum(p: Int) = PfColor.lum(im.at(x + (p % 12 + dx + .5f) / 12 * w, y + (p / 12 + dy + .5f) / 12 * h))
            var back = 0
            for (p in BACK) back += lum(p)
            back /= BACK.size
            var ink = 0; var hit = 0
            for (p in INK) { val v = lum(p); ink += v; if (v > back + 12) hit++ }
            if (ink / INK.size > back + 22 && hit * 5 >= INK.size * 4 && BACK.count { lum(it) < back + 14 } * 5 >= BACK.size * 4) return true
        }
        return false
    }

    // ---- numbered objects ---------------------------------------------------------------------

    /** Ice or wood around the number [n]: a filled rectangle of one of those two materials. */
    private fun slab(im: PfImage, g: PfGrid, raw: IntArray, n: PfDigits.Number): PfPiece? {
        for (kind in listOf(PfKind.ICE, PfKind.WOOD)) {
            fun like(i: Int) = raw[i] != NONE && if (kind == PfKind.ICE) icy(raw[i]) else planks(raw[i])
            val c0 = ((n.x0 - g.x0) / g.cw).toInt() - 1; val c1 = ((n.x1 - g.x0) / g.cw).toInt() + 1
            val r0 = ((n.y0 - g.y0) / g.ch).toInt() - 1; val r1 = ((n.y1 - g.y0) / g.ch).toInt() + 1
            if (c0 < 0 || r0 < 0 || c1 >= g.cols || r1 >= g.rows) continue
            // The number covers its own cells, so start from the ring around it.
            val seen = BooleanArray(raw.size); val list = ArrayList<Int>()
            for (r in r0..r1) for (c in c0..c1) { val i = r * g.cols + c; if (like(i)) { seen[i] = true; list += i } }
            if (list.size * 3 < (r1 - r0 + 1) * (c1 - c0 + 1)) continue
            var k = 0
            while (k < list.size) {
                val i = list[k++]; val c = i % g.cols
                for (t in intArrayOf(if (c > 0) i - 1 else -1, if (c < g.cols - 1) i + 1 else -1, i - g.cols, i + g.cols)) if (t in raw.indices && !seen[t] && like(t)) { seen[t] = true; list += t }
            }
            // Cubes of a like shade may touch it: keep the rows and columns that are mostly filled.
            val rows = (0 until g.rows).filter { r -> r in r0..r1 || (c0..c1).count { seen[r * g.cols + it] } * 4 >= (c1 - c0 + 1) * 3 }
            val top = run { var r = r0; while (r - 1 in rows) r--; r }; val low = run { var r = r1; while (r + 1 in rows) r++; r }
            fun full(c: Int) = (top..low).count { seen[it * g.cols + c] } * 4 >= (low - top + 1) * 3
            var a = c0; while (a > 0 && full(a - 1)) a--
            var b = c1; while (b < g.cols - 1 && full(b + 1)) b++
            val cells = (top..low).flatMap { r -> (a..b).map { r * g.cols + it } }
            if (cells.size < 9 || cells.count { seen[it] } * 3 < cells.size * 2) continue
            if (kind == PfKind.ICE && !seamless(im, g, a, b, top, low)) continue
            return PfPiece(kind, cells.toIntArray(), PfColor.median(list.map { raw[it] }.toIntArray()) and 0xffffff, n.value ?: 0)
        }
        return null
    }

    /** Pale cyan cubes have dark seams; a slab of ice has only faint ones. */
    private fun seamless(im: PfImage, g: PfGrid, a: Int, b: Int, top: Int, low: Int): Boolean {
        var all = 0; var free = 0
        for (r in top + 1..low) for (c in a + 1..b) { all++; if (open(im, g, c, r, .24f)) free++ }
        return free * 2 > all
    }

    /** A 3 x 3 tile with a round nub in its upper half and the number below that. */
    private fun pipe(im: PfImage, g: PfGrid, n: PfDigits.Number): PfPiece? {
        val c = ((n.x - g.x0) / g.cw - 1.5f).roundToInt(); val r = ((n.y - g.y0) / g.ch - 2.1f).roundToInt()
        if (c < 0 || r < 0 || c + 3 > g.cols || r + 3 > g.rows || abs((n.x - g.x0) / g.cw - 1.5f - c) > .3f) return null
        val mx = g.x0 + (c + 1.5f) * g.cw; val my = n.y - 1.55f * g.ch
        val body = PfColor.median(intArrayOf(around(im, mx - 1.25f * g.cw, my + .5f * g.ch, 1f), around(im, mx + 1.25f * g.cw, my + .5f * g.ch, 1f), around(im, mx, my - .3f * g.ch, 1f))) and 0xffffff
        fun same(x: Float, y: Float) = PfColor.distance(im.at(x, y), body) < 30f
        if (listOf(-1.25f to .5f, 1.25f to .5f, -1.25f to 1.2f, 1.25f to 1.2f, 0f to -.3f, .3f to .25f, -.3f to .25f).count { (a, b) -> same(mx + a * g.cw, my + b * g.ch) } < 6) return null
        // The outline of the nub, met on the way out from its middle to either side.
        val floor = PfColor.lum(body) * 7 / 10
        fun rim(s: Int): Boolean { var t = .5f; while (t < 1.15f) { if (PfColor.lum(im.at(mx + s * t * g.cw, my)) < floor) return true; t += .04f }; return false }
        if (!rim(1) || !rim(-1)) return null
        return PfPiece(PfKind.PIPE, square(g, c, r, 3, 3), body, n.value ?: 0)
    }

    // ---- shapes -------------------------------------------------------------------------------

    /** Golden keys, two cells wide and two tall: a ring with a dark hole above a shaft with a foot to the right. */
    private fun keys(im: PfImage, l: PfLayout, g: PfGrid): List<PfPiece> {
        val out = ArrayList<PfPiece>()
        for (r in 0 until g.rows - 1) for (c in 0 until g.cols - 1) {
            val x = g.x0 + (c + 1) * g.cw; var y = g.y0 + (r + .46f) * g.ch
            if (!golden(im.at(x - .5f * g.cw, y)) || !golden(im.at(x + .5f * g.cw, y))) continue
            for (d in floatArrayOf(0f, .15f, -.15f)) {
                y = g.y0 + (r + .46f + d) * g.ch
                fun at(a: Float, b: Float) = im.at(x + a * g.cw, y + b * g.ch)
                val ring = RING.count { (a, b) -> golden(at(a, b)) }
                val hole = min(PfColor.lum(at(0f, 0f)), PfColor.lum(at(0f, -.08f)))
                val gold = PfColor.lum(at(-.5f, 0f))
                val shaft = floatArrayOf(.85f, 1f, 1.15f).count { golden(at(.02f, it)) || golden(at(-.08f, it)) }
                val beside = listOf(-.62f to .95f, -.62f to 1.15f, .8f to .85f).count { (a, b) -> !golden(at(a, b)) }
                if (ring >= 7 && hole < gold * 3 / 4 && shaft >= 2 && beside == 3) { out += PfPiece(PfKind.KEY, square(g, c, r, 2, 2), at(-.5f, 0f) and 0xffffff); break }
            }
        }
        return out
    }

    /**
     * Eggs are two cells wide and two tall: an oval of one colour whose corners show something
     * else: the pale tray, or its dark edge. One alone is not believed.
     */
    private fun eggs(im: PfImage, l: PfLayout, g: PfGrid, taken: BooleanArray): List<PfPiece> {
        class Egg(val c: Int, val r: Int, val x: Float, val y: Float, val rgb: Int, val score: Int)
        val found = ArrayList<Egg>()
        for (r in 1 until g.rows) for (c in 1 until g.cols) {
            if (taken[r * g.cols + c]) continue
            var best: Egg? = null
            for (dy in -1..1) for (dx in -1..1) {
                val x = g.x0 + (c + dx * .2f) * g.cw; val y = g.y0 + (r + dy * .2f) * g.ch
                val mid = im.at(x, y)
                if (PfColor.chroma(mid) < 60) continue
                fun at(p: FloatArray) = im.at(x + p[0] * g.cw, y + p[1] * g.ch)
                val corners = IntArray(4) { at(CORNERS[it]) }
                if (corners.none(::lavender) || corners.count { lavender(it) || PfColor.lum(it) < 95 } < 3 || corners.any { PfColor.gap(it, mid) < 40 }) continue
                // Cubes of one colour show their seams, or a neighbour, somewhere inside the oval.
                var same = 0
                for ((k, p) in OVAL.withIndex()) { if (PfColor.gap(at(p), mid) < 50) same++; if (k - same > 2) break }
                if (same < OVAL.size - 2) continue
                if (best == null || same > best.score) best = Egg(c, r, x, y, mid and 0xffffff, same)
            }
            if (best != null && found.none { abs(it.x - best.x) < g.cw && abs(it.y - best.y) < g.ch }) found += best
        }
        return found.filter { e -> found.any { it !== e && abs(it.x - e.x) < 2.5f * g.cw && abs(it.y - e.y) < 2.5f * g.ch } }
            .map { PfPiece(PfKind.EGG, square(g, it.c - 1, it.r - 1, 2, 2), it.rgb, EGG_HITS) }
    }

    /** The pale tray around the eggs, and the places of broken ones. */
    private fun tray(raw: IntArray, g: PfGrid, eggs: List<PfPiece>): PfPiece? {
        if (eggs.isEmpty()) return null
        val own = eggs.flatMap { it.cells.toList() }.toHashSet()
        val out = LinkedHashSet<Int>(); val next = ArrayDeque(own)
        while (next.isNotEmpty()) {
            val i = next.removeFirst(); val c = i % g.cols
            for (t in intArrayOf(if (c > 0) i - 1 else -1, if (c < g.cols - 1) i + 1 else -1, i - g.cols, i + g.cols))
                if (t in raw.indices && t !in own && t !in out && raw[t] != NONE && lavender(raw[t])) { out += t; next += t }
        }
        return PfPiece(PfKind.TRAY, out.toIntArray(), 0xc8c8f0)
    }

    private fun square(g: PfGrid, c: Int, r: Int, w: Int, h: Int) = IntArray(w * h) { (r + it / w) * g.cols + c + it % w }

    private fun around(im: PfImage, x: Float, y: Float, d: Float) =
        PfColor.median(intArrayOf(im.at(x, y), im.at(x - d, y), im.at(x + d, y), im.at(x, y - d), im.at(x, y + d))) and 0xffffff

    companion object {
        private const val NONE = PixelFlowReader.NONE
        /** Shots per egg at level 140, the only level it was seen on. */
        const val EGG_HITS = 10

        /**
         * What a gate or snake covering [cells] cells still takes. Gates gave way half a cell of
         * length per shot, and are two cells wide. The one snake measured lost 1.7 cells of length.
         */
        fun estimate(kind: PfKind, cells: Int) = when (kind) { PfKind.GATE -> cells; PfKind.SNAKE -> cells * 3 / 10; else -> EGG_HITS }.coerceAtLeast(1)

        internal fun white(c: Int) = PfColor.lum(c) > 205 && PfColor.chroma(c) < 40
        internal fun golden(c: Int): Boolean { val r = PfColor.r(c); val g = PfColor.g(c); val b = PfColor.b(c); return r > 140 && r - b > 45 && g - b > 28 && r - g in 0..75 }
        /** Ice takes the colour of a clear sky; cyan cubes have hardly any red. */
        internal fun icy(c: Int): Boolean { val r = PfColor.r(c); val g = PfColor.g(c); val b = PfColor.b(c); return r in 118..222 && g > 195 && b > 200 && min(g, b) - r > 14 }
        internal fun planks(c: Int): Boolean { val r = PfColor.r(c); val g = PfColor.g(c); val b = PfColor.b(c); return r in 110..215 && r - g in 25..85 && g - b in 18..80 && r - b in 60..140 }
        internal fun wooden(c: Int): Boolean { val r = PfColor.r(c); val g = PfColor.g(c); val b = PfColor.b(c); return r in 120..240 && r - g in 18..72 && g - b in 14..80 }
        internal fun slate(c: Int): Boolean { val r = PfColor.r(c); val g = PfColor.g(c); val b = PfColor.b(c); return abs(r - g) <= 18 && b - r in 18..95 && PfColor.lum(c) in 80..190 }
        internal fun lavender(c: Int): Boolean { val r = PfColor.r(c); val g = PfColor.g(c); val b = PfColor.b(c); return abs(r - g) <= 22 && b - r in 10..75 && PfColor.lum(c) in 136..226 }

        private fun spots(vararg p: Pair<Int, Int>) = IntArray(p.size) { p[it].first * 12 + p[it].second }
        /** The question mark on a 12 x 12 raster of its cube, and places beside it. */
        private val INK = spots(2 to 3, 2 to 4, 2 to 5, 2 to 6, 3 to 3, 3 to 6, 3 to 7, 4 to 6, 4 to 7, 5 to 6, 6 to 5, 6 to 4, 7 to 4, 8 to 4, 9 to 4)
        private val BACK = spots(6 to 1, 6 to 2, 7 to 1, 7 to 2, 8 to 1, 8 to 2, 9 to 1, 9 to 2, 8 to 7, 8 to 8, 9 to 7, 9 to 8, 10 to 7, 7 to 8)
        private val RING = listOf(-.5f to 0f, .5f to 0f, 0f to -.55f, 0f to .5f, -.36f to -.38f, .36f to -.38f, -.36f to .36f, .36f to .36f)
        private val OVAL = listOf(0f to .5f, 0f to -.5f, .4f to 0f, -.4f to 0f, .25f to .3f, -.25f to .3f, .25f to -.3f, -.25f to -.3f, 0f to .25f, 0f to -.25f, .2f to 0f, -.2f to 0f, .5f to .15f, -.5f to .15f).map { floatArrayOf(it.first, it.second) }
        private val CORNERS = listOf(-.88f to -.96f, .88f to -.96f, -.88f to .96f, .88f to .96f).map { floatArrayOf(it.first, it.second) }
    }
}
