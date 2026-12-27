package com.ghosthand.app.solver

import kotlin.random.Random

/** Random picture levels whose queue is recorded from a winning playthrough, so each is solvable. */
object PixelFlowLevels {
    class Level(val track: PfTrack, val cells: ByteArray, val columns: List<List<PfPig>>, val blocks: PfBlocks? = null, val hits: IntArray = PfState.NO_HITS)

    /**
     * A level whose useful pigs are buried behind useless ones, so slots must be juggled. Only orders
     * that a thorough search with the whole queue in view can win are returned.
     */
    fun hard(seed: Int, size: Int, colors: Int, cols: Int, mix: Int = 9): Level? {
        val base = make(seed, size, colors, cols)
        val r = Random(seed * 31 + 7)
        for (attempt in 0 until 6) {
            val columns = base.columns.map { col ->
                // Move pigs up to [mix] places from where they were easy to play.
                col.withIndex().sortedBy { it.index + r.nextInt(mix - attempt.coerceAtMost(mix - 1)) }.map { it.value }
            }
            val start = PfState.of(base.cells, columns, List(5) { null })
            val plan = PfPlanner(PfRules(base.track)).plan(start, 300, 6000)
            if (plan.solved) return Level(base.track, base.cells, columns)
        }
        return null
    }

    fun make(seed: Int, size: Int, colors: Int, cols: Int, step: Int = 10, hard: Int = 0): Level {
        val r = Random(seed)
        val w = size; val h = size - r.nextInt(0, size / 4)
        val cells = ByteArray(w * h) { 0 }
        repeat(colors * 3) {
            val c = r.nextInt(colors).toByte(); val cx = r.nextInt(w); val cy = r.nextInt(h); val rad = r.nextInt(2, size / 3)
            for (y in 0 until h) for (x in 0 until w)
                if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= rad * rad) cells[y * w + x] = c
        }
        // Hard blocks: one colour, one to three cells a side, a number of hits.
        val members = ArrayList<IntArray>(); val taken = BooleanArray(w * h)
        repeat(hard * 6) {
            if (members.size >= hard) return@repeat
            val (bw, bh) = listOf(2 to 2, 2 to 2, 2 to 2, 1 to 2, 2 to 1, 3 to 3)[r.nextInt(6)]
            val bx = r.nextInt(w - bw + 1); val by = r.nextInt(h - bh + 1)
            val m = IntArray(bw * bh) { (by + it / bw) * w + bx + it % bw }
            if (m.any { taken[it] }) return@repeat
            m.forEach { taken[it] = true; cells[it] = cells[m[0]] }
            members += m
        }
        val blocks = members.takeIf { it.isNotEmpty() }?.let { PfBlocks(it, cells.size) }
        val hits = IntArray(members.size) { r.nextInt(2, 11) }
        val track = PfTrack(w, h)
        // Play with a free choice of colour; each pig's hits become its ammo.
        var s = PfState.of(cells, emptyList(), List(5) { null }, emptyList(), blocks, hits)
        val order = ArrayList<PfPig>()
        var parked: Pair<Int, Int>? = null // colour, pig index still owed hits
        while (s.remaining > 0) {
            val hits = (0 until colors).map { c ->
                s.remaining - lap(track, s, c, 999).remaining
            }
            val choice = parked?.first?.takeIf { hits[it] > 0 }
                ?: hits.indices.filter { hits[it] > 0 }.let { l -> if (r.nextInt(3) == 0) l.random(r) else l.maxBy { hits[it] } }
            val total = PfState.shotsNeeded(ByteArray(s.cells.size) { i -> if (s.cells[i].toInt() == choice) s.cells[i] else PfTrack.EMPTY }, blocks, s.hits)
            val want = minOf(total, maxOf(step, minOf(4, hits[choice] / step) * step))
            // This pig leaves with `want` ammo; whatever does not hit now is carried by relaunches.
            var ammo = want
            var guard = 0
            order += PfPig(choice, want)
            while (ammo > 0 && guard++ < 12) {
                val t = lap(track, s, choice, ammo)
                val hit = s.remaining - t.remaining
                s = t; ammo -= hit
                if (hit == 0) break
            }
            if (ammo > 0) {
                // Blocked: shrink the pig to what it really used.
                order[order.lastIndex] = PfPig(choice, want - ammo)
            }
            parked = null
        }
        // Deal in play order to a random column: the recorded order stays playable.
        val columns = List(cols) { ArrayList<PfPig>() }
        for (p in order.filter { it.ammo > 0 }) columns[r.nextInt(cols)] += p
        return Level(track, cells, columns, blocks, hits)
    }

    /** What one pig on an otherwise empty belt leaves standing after one lap. */
    private fun lap(track: PfTrack, s: PfState, color: Int, ammo: Int): PfState {
        val cells = s.cells.copyOf(); val hits = s.hits.copyOf(); var left = ammo
        for (pos in 0 until track.length) {
            if (left == 0) break
            val t = track.target(cells, pos)
            if (t < 0 || cells[t].toInt() != color) continue
            left--
            val b = s.blocks?.owner?.get(t)?.toInt() ?: -1
            if (b < 0) cells[t] = PfTrack.EMPTY
            else if (--hits[b] <= 0) for (m in s.blocks!!.members[b]) cells[m] = PfTrack.EMPTY
        }
        return PfState.of(cells, emptyList(), List(5) { null }, emptyList(), s.blocks, hits)
    }

    /** The same level with pigs moved up to [mix] places from where they were easy to play. Not checked for a solution. */
    fun buried(base: Level, seed: Int, mix: Int): Level {
        val r = Random(seed * 31 + 7)
        return Level(base.track, base.cells, base.columns.map { col -> col.withIndex().sortedBy { it.index + r.nextInt(mix) }.map { it.value } }, base.blocks, base.hits)
    }

    /**
     * The same level with every [every]-th row of [size] neighbouring columns chained, so that no two
     * chains cross. [slant] is how many rows further back the partner in the next column stands.
     */
    fun chained(base: Level, every: Int, size: Int = 2, slant: Int = 0): Level {
        val columns = base.columns.map { it.toMutableList() }
        var link = 0
        for (row in 0 until columns.maxOf { it.size } step every) {
            val c = (row / every) % (columns.size - size + 1)
            val at = (0 until size).map { c + it to row + it * slant }
            if (at.any { (col, r) -> columns[col].getOrNull(r) == null }) continue
            link++
            for ((col, r) in at) columns[col][r] = columns[col][r].copy(link = link)
        }
        return Level(base.track, base.cells, columns, base.blocks, base.hits)
    }
}
