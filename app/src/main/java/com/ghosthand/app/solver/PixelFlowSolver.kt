package com.ghosthand.app.solver

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Rules model and planner for Loom Games' Pixel Flow!.
 *
 * Pigs enter the belt at the bottom left and run counter-clockwise: right along the bottom, up the
 * right side, left along the top, down the left side. In every lane a pig passes, it shoots the
 * outermost cube if that cube has the pig's colour. One tick is the time of one lane of travel at
 * the usual speed. Once [PfRules.FEW] pigs or fewer are left in the whole level the belt runs twice
 * as fast, and pigs on it go round and round instead of parking.
 */
data class PfPig(
    val color: Int,
    val ammo: Int,
    /** Pigs sharing a non-zero link travel together. */
    val link: Int = 0,
)

/** A pig on the belt. [pos] is negative while it is still queuing at the entrance. */
data class PfFlight(val color: Int, val ammo: Int, val link: Int, val pos: Int)

sealed interface PfAction {
    data class Column(val index: Int) : PfAction
    data class Slot(val index: Int) : PfAction
    data object Wait : PfAction
}

/** Lane geometry of one board. [corner] is the travel, in lanes, between two sides. */
class PfTrack(val cols: Int, val rows: Int, val corner: Int = 3) {
    val length = 2 * (cols + rows) + 4 * corner
    private val sideAt = IntArray(length) { -1 }
    private val laneAt = IntArray(length)

    init {
        var p = 0
        fun side(id: Int, n: Int, lane: (Int) -> Int) {
            for (i in 0 until n) { sideAt[p] = id; laneAt[p] = lane(i); p++ }
            p += corner
        }
        side(0, cols) { it }
        side(1, rows) { rows - 1 - it }
        side(2, cols) { cols - 1 - it }
        side(3, rows) { it }
    }

    /** Index of the outermost occupied cell facing the belt at [pos], or -1. */
    fun target(cells: ByteArray, pos: Int): Int {
        if (pos !in 0 until length) return -1
        val lane = laneAt[pos]
        var i: Int; val step: Int; var n: Int
        when (sideAt[pos]) {
            0 -> { i = (rows - 1) * cols + lane; step = -cols; n = rows }
            1 -> { i = lane * cols + cols - 1; step = -1; n = cols }
            2 -> { i = lane; step = cols; n = rows }
            3 -> { i = lane * cols; step = 1; n = cols }
            else -> return -1
        }
        while (n-- > 0) { if (cells[i] != EMPTY) return i; i += step }
        return -1
    }

    /** [target] for every place along the belt. */
    fun fronts(cells: ByteArray) = IntArray(length) { target(cells, it) }

    /** Corrects [fronts] after cell [t] was cleared, which only the four lanes through it can see. */
    fun cleared(cells: ByteArray, fronts: IntArray, t: Int) {
        val r = t / cols; val c = t % cols
        fun look(p: Int) { if (fronts[p] == t) fronts[p] = target(cells, p) }
        look(c)
        look(cols + corner + rows - 1 - r)
        look(cols + rows + 2 * corner + cols - 1 - c)
        look(2 * cols + rows + 3 * corner + r)
    }

    companion object {
        const val EMPTY: Byte = -1
        /** Something solid that no pig colour matches (crate, ice, lock, unread cube). */
        const val BLOCK: Byte = -2
    }
}

/** The hard blocks of one level: which cells each covers. Their hits left are in [PfState.hits]. */
class PfBlocks(val members: List<IntArray>, size: Int) {
    val owner = ShortArray(size) { -1 }.also { o -> members.forEachIndexed { b, m -> for (i in m) o[i] = b.toShort() } }
}

class PfState(
    val cells: ByteArray,
    /** Known pigs per column, front first. */
    val columns: List<List<PfPig>>,
    /** Pigs taken from each column so far. */
    val used: IntArray,
    val slots: Array<PfPig?>,
    val flights: List<PfFlight>,
    val remaining: Int,
    val ticks: Int = 0,
    val lost: Boolean = false,
    /** Blocks that take several hits, and what each still takes. */
    val blocks: PfBlocks? = null,
    val hits: IntArray = NO_HITS,
    /** Pigs still to come whose colour is not known. */
    val unseen: Int = 0,
    /** Tick at which the next pig of each column has slid to the front. */
    val rest: IntArray = NO_HITS,
    /** Pigs that fit on the belt. A booster adds a place in the middle of a level; the slots stay as they are. */
    val places: Int = 5,
    /** Stands for the cells cleared since the state a search began with, so that [key] need not go through them all. */
    private val cut: Long = 0,
    private var seenFronts: IntArray? = null,
) {
    /** The outermost cell facing each place along the belt. Not to be changed. */
    fun fronts(track: PfTrack): IntArray = seenFronts ?: track.fronts(cells).also { seenFronts = it }
    /** What the next state starts from. */
    internal val cleared get() = cut

    /** Pigs still in the queue. */
    val queued: Int get() { var n = unseen; for (c in used.indices) n += columns[c].size - used[c]; return n }
    /** Pigs not yet used up, empty ones that wait for a partner included. */
    val pigsLeft get() = queued + parked + flights.size
    /** The belt runs twice as fast and nothing parks any more. */
    val fast get() = pigsLeft <= PfRules.FEW
    val parked get() = slots.count { it != null }
    fun front(c: Int) = columns[c].getOrNull(used[c])
    val won get() = remaining == 0 && !lost

    /** Tells positions apart that were reached from one and the same start. */
    fun key(): Long {
        var h = 1469598103934665603L
        fun mix(v: Int) { h = (h xor v.toLong()) * 1099511628211L }
        mix(cut.toInt()); mix((cut ushr 32).toInt())
        for (n in hits) mix(n + 5000)
        for (u in used) mix(u + 1000)
        // Which slot a pig sits in does not matter.
        var s = 0L
        for (p in slots) if (p != null) s += (p.color * 131L + p.ammo + 7) * 1000003L * (p.link + 1)
        mix(s.toInt()); mix((s ushr 32).toInt())
        for (f in flights) { mix(f.color); mix(f.ammo); mix(f.pos) }
        return h
    }

    companion object {
        val NO_HITS = IntArray(0)

        fun of(
            cells: ByteArray, columns: List<List<PfPig>>, slots: List<PfPig?>, flights: List<PfFlight> = emptyList(),
            blocks: PfBlocks? = null, hits: IntArray = NO_HITS, unseen: Int = 0, rest: IntArray = NO_HITS, places: Int = 5,
        ) = PfState(cells.copyOf(), columns, IntArray(columns.size), slots.toTypedArray(), flights, shotsNeeded(cells, blocks, hits), 0, false, blocks, hits, unseen, rest, places)

        /** Hits it takes to clear [cells]: one per cube, and a hard block's own number. */
        fun shotsNeeded(cells: ByteArray, blocks: PfBlocks?, hits: IntArray): Int {
            if (blocks == null) return cells.count { it >= 0 }
            var n = 0
            for (i in cells.indices) if (cells[i] >= 0 && blocks.owner[i] < 0) n++
            for (b in hits.indices) if (cells[blocks.members[b][0]] >= 0) n += hits[b]
            return n
        }
    }
}

class PfRules(
    val track: PfTrack,
    /** Pigs enter the belt 4% of a lap apart. Those launched faster queue at the entrance. */
    val linkSpacing: Int = ceil(track.length * .04).toInt(),
    private val missPercent: Int = 0,
    /** Ticks from the tap until the pig is on the belt, and until the pig behind it is at the front. */
    private val landing: Int = 0, private val slide: Int = 0,
) {
    fun advance(s: PfState, ticks: Int): PfState = run(s, ticks, untilReturn = false)

    /** Runs until some pig leaves the belt, or until pigs that no longer park have gone round for nothing. */
    fun awaitReturn(s: PfState): PfState = run(s, track.length * 3, untilReturn = true)

    /** Runs until the belt is empty, or until the pigs left on it can hit nothing more. */
    fun drain(start: PfState): PfState {
        var s = start
        while (s.flights.isNotEmpty() && !s.lost) {
            val next = awaitReturn(s)
            if (next.flights.size == s.flights.size) return next
            s = next
        }
        return s
    }

    /** Pigs that come back within [ticks] and will want a slot; an empty one that is tied wants one as well. */
    fun landing(s: PfState, ticks: Int) = s.flights.count { (it.ammo > 0 || it.link != 0) && it.pos > track.length - ticks }

    /** The waiting pig (or tied group) that meets most of its own cubes right now, to send round once more. */
    fun again(s: PfState, may: (PfAction) -> Boolean = { true }): PfAction.Slot? = s.slots.indices.filter { s.slots[it] != null }.map { PfAction.Slot(it) }
        .filter { may(it) && launch(s, it, true) != null }.maxByOrNull { a ->
            group(s, a)!!.sumOf { r -> s.slots[-1 - r]!!.let { p -> if (p.ammo == 0) 0 else targets(s, p.color, 0, p.ammo) } }
        }

    /**
     * What [ticks] of juggling come to: with more pigs out than there are slots, a waiting one leaves
     * again whenever one that comes back within [margin] would find no room. Lost when even that is not enough.
     */
    fun juggle(start: PfState, ticks: Int, margin: Int): PfState {
        var s = start
        val end = start.ticks + ticks
        while (!s.lost && s.flights.isNotEmpty() && s.ticks < end) {
            if (!s.fast && s.flights.size < s.places && landing(s, margin) > s.slots.size - s.parked) {
                val next = again(s)?.let { launch(s, it, true) }
                if (next != null) { s = next; continue }
            }
            s = advance(s, 4)
        }
        return s
    }

    private fun run(s: PfState, ticks: Int, untilReturn: Boolean): PfState {
        if (s.lost || s.flights.isEmpty()) return s
        var cells = s.cells
        var fronts = s.fronts(track)
        var cut = s.cleared
        val slots = s.slots.copyOf()
        val n = s.flights.size
        val color = IntArray(n) { s.flights[it].color }
        val ammo = IntArray(n) { s.flights[it].ammo }
        val link = IntArray(n) { s.flights[it].link }
        val pos = IntArray(n) { s.flights[it].pos }
        val gone = BooleanArray(n)
        val owner = s.blocks?.owner
        val length = track.length
        val queued = s.queued
        var parked = s.parked
        var alive = n
        var hits = s.hits
        var remaining = s.remaining
        var lost = false
        var returned = false
        var done = 0
        var quiet = 0
        while (done < ticks && !lost && !(returned && untilReturn)) {
            done++
            val fast = queued + parked + alive <= FEW
            val before = remaining
            for (step in 0..if (fast) 1 else 0) for (i in 0 until n) {
                if (gone[i] || lost) continue
                if (ammo[i] > 0) {
                    val t = if (pos[i] in 0 until length) fronts[pos[i]] else -1
                    if (t >= 0 && cells[t].toInt() == color[i] && (missPercent == 0 || (pos[i] * 7919 + ammo[i] * 104729 + t * 31 + (s.ticks + done) / length * 17) % 100 >= missPercent)) {
                        ammo[i]--; remaining--
                        val b = owner?.get(t)?.toInt() ?: -1
                        if (b >= 0 && hits === s.hits) hits = hits.copyOf()
                        if (b < 0 || --hits[b] <= 0) {
                            if (cells === s.cells) { cells = cells.copyOf(); fronts = fronts.copyOf() }
                            if (b < 0) { cells[t] = PfTrack.EMPTY; track.cleared(cells, fronts, t); cut = cut xor scramble(t) }
                            else {
                                val all = s.blocks!!.members[b]
                                for (m in all) cells[m] = PfTrack.EMPTY
                                for (m in all) { track.cleared(cells, fronts, m); cut = cut xor scramble(m) }
                            }
                        }
                    }
                }
                pos[i]++
                if (ammo[i] == 0) {
                    // Tied pigs go together: an empty one keeps its place, and then a slot, until the last of them is empty.
                    if (link[i] == 0) { gone[i] = true; alive--; returned = true; continue }
                    if ((0 until n).all { gone[it] || link[it] != link[i] || ammo[it] == 0 } && slots.none { it != null && it.link == link[i] && it.ammo > 0 }) {
                        for (k in 0 until n) if (!gone[k] && link[k] == link[i]) { gone[k] = true; alive-- }
                        for (k in slots.indices) if (slots[k]?.link == link[i]) { slots[k] = null; parked-- }
                        returned = true; continue
                    }
                }
                if (pos[i] >= length) {
                    if (fast) { pos[i] -= length; continue }
                    val free = slots.indexOfFirst { it == null }
                    if (free < 0) { lost = true; break }
                    slots[free] = PfPig(color[i], ammo[i], link[i]); gone[i] = true; returned = true
                    alive--; parked++
                }
            }
            if (remaining == 0 && s.remaining > 0) break
            // Going round without a hit changes nothing, however often.
            if (!fast || remaining != before) quiet = 0 else if (++quiet > length / 2 + 1 && untilReturn) break
        }
        // A tied pig can park empty before its partner finishes; both then leave.
        for (i in slots.indices) {
            val p = slots[i] ?: continue
            if (p.ammo == 0 && (p.link == 0 || (0 until n).none { !gone[it] && link[it] == p.link } &&
                    slots.none { it != null && it.link == p.link && it.ammo > 0 })) slots[i] = null
        }
        val flights = ArrayList<PfFlight>(alive)
        for (i in 0 until n) if (!gone[i]) flights += PfFlight(color[i], ammo[i], link[i], pos[i])
        return PfState(cells, s.columns, s.used, slots, flights, remaining, s.ticks + done, lost, s.blocks, hits, s.unseen, s.rest, s.places, cut, fronts)
    }

    /** Slots move up when one before them empties, so a planned slot is found again by its [pig]. */
    fun find(s: PfState, a: PfAction, pig: PfPig?): PfAction? = when (a) {
        is PfAction.Slot -> if (pig == null) a.takeIf { s.slots[it.index] != null }
            else s.slots.indices.filter { s.slots[it]?.color == pig.color }.minByOrNull { abs(s.slots[it]!!.ammo - pig.ammo) * 10 + abs(it - a.index) }?.let { PfAction.Slot(it) }
        // Another colour in front than planned with: what was hidden there had been guessed wrong.
        is PfAction.Column -> a.takeIf { s.front(it.index).let { f -> f != null && (pig == null || f.color == pig.color) } }
        PfAction.Wait -> a
    }

    /** Pigs that leave together for [action], as (column or -1-slot) references. Null if blocked. */
    fun group(s: PfState, action: PfAction): List<Int>? {
        val (pig, ref) = when (action) {
            is PfAction.Column -> (s.columns.getOrNull(action.index)?.getOrNull(s.used[action.index]) ?: return null) to action.index
            is PfAction.Slot -> (s.slots.getOrNull(action.index) ?: return null) to -1 - action.index
            PfAction.Wait -> return null
        }
        if (pig.link == 0) return listOf(ref)
        val refs = arrayListOf(ref)
        for (i in s.slots.indices) if (s.slots[i]?.link == pig.link && -1 - i != ref) refs += -1 - i
        for (c in s.columns.indices) {
            val rest = s.columns[c].drop(s.used[c])
            val mine = rest.count { it.link == pig.link }
            if (mine == 0) continue
            // Partners must be at the front, or directly behind one another.
            if (rest.take(mine).any { it.link != pig.link }) return null
            repeat(mine - if (c == ref) 1 else 0) { refs += c }
        }
        if (s.flights.any { it.link == pig.link }) return null
        return refs
    }

    /**
     * Launch, or null when the belt has no room. With [reserve], every pig on the belt keeps a
     * waiting slot in hand, except those certain to run dry on this lap (see [certain]).
     */
    fun launch(s: PfState, action: PfAction, reserve: Boolean): PfState? = launch(s, action, if (reserve) 0 else ANY)

    /** Launch with at most [over] pigs more out there than there are slots. */
    fun launch(s: PfState, action: PfAction, over: Int): PfState? {
        if (s.lost) return null
        val refs = group(s, action) ?: return null
        if (s.flights.size + refs.size > s.places) return null
        val fromQueue = refs.count { it >= 0 }
        if (fromQueue > 0) {
            val short = s.flights.size + s.parked + fromQueue - s.slots.size - over
            if (short > SPARED || short > 0 && short > certain(s, refs)) return null
        }
        val used = s.used.copyOf(); val slots = s.slots.copyOf()
        val flights = ArrayList(s.flights)
        var entry = minOf(-landing, (flights.minOfOrNull { it.pos } ?: linkSpacing) - linkSpacing)
        var rest = s.rest
        for (r in refs) {
            val p = if (r >= 0) s.columns[r][used[r]++] else slots[-1 - r]!!.also { slots[-1 - r] = null }
            if (r >= 0 && slide > 0) { if (rest === s.rest) rest = IntArray(used.size) { s.rest.getOrElse(it) { 0 } }; rest[r] = s.ticks + slide }
            flights += PfFlight(p.color, p.ammo, p.link, entry)
            entry -= linkSpacing
        }
        return PfState(s.cells, s.columns, used, slots, flights, s.remaining, s.ticks, false, s.blocks, s.hits, s.unseen, rest, s.places, s.cleared, s.fronts(track))
    }

    /**
     * How many pigs on the belt and among [refs] cannot fail to empty themselves before their lap ends.
     * A cube that is outermost in some lane ahead stays so until a pig of its own colour takes it.
     * So a pig finds at least as many hits as there are such cubes, less what others of its colour may take.
     */
    fun certain(s: PfState, refs: List<Int>): Int {
        val going = refs.filter { it >= 0 }.map { c -> s.columns[c][s.used[c]] }.let { l -> if (l.any { it.link != 0 }) emptyList() else l }
        val all = s.flights + going.map { PfFlight(it.color, it.ammo, it.link, -1) }
        var n = 0
        for ((i, f) in all.withIndex()) {
            if (f.link != 0) continue
            var need = f.ammo
            for ((k, other) in all.withIndex()) if (k != i && other.color == f.color) need += other.ammo
            // One about to be sent must have some to spare, should a shot go missing.
            if (i >= s.flights.size) need += maxOf(2, f.ammo / 5)
            if (targets(s, f.color, maxOf(0, f.pos), need) >= need) n++
        }
        return n
    }

    private fun scramble(t: Int): Long { var x = (t + 1) * -7046029254386353131L; x = (x xor (x ushr 30)) * -4658895280553007687L; return x xor (x ushr 27) }

    /** Different cubes of [color] a pig meets from [from] to the end of its lap, counted up to [enough]. A hard block counts once. */
    private fun targets(s: PfState, color: Int, from: Int, enough: Int): Int {
        val fronts = s.fronts(track); var n = 0
        // One bit for each cube met, and one for each hard block after them.
        val met = LongArray((s.cells.size + s.hits.size) / 64 + 1)
        for (p in from until track.length) {
            val t = fronts[p]
            if (t < 0 || s.cells[t].toInt() != color) continue
            val b = s.blocks?.owner?.get(t)?.toInt() ?: -1
            val i = if (b < 0) t else s.cells.size + b
            if (met[i shr 6] ushr (i and 63) and 1L == 0L) { met[i shr 6] = met[i shr 6] or (1L shl (i and 63)); if (++n >= enough) break }
        }
        return n
    }

    companion object {
        /**
         * Pigs that may be out there beyond the number of slots, however certain. Should all of them
         * come back after all, there are still belt places to send waiting pigs round again.
         */
        const val SPARED = 2
        /** With this many pigs left the belt speeds up. There is a slot for each of them, so nothing can overflow either. */
        const val FEW = 5
        const val ANY = 99
    }
}

/** [pigs] names the pig each action sends, as slots move up when one before them empties. */
data class PfPlan(val actions: List<PfAction>, val solved: Boolean, val reserved: Boolean, val ticks: Int, val left: Int, val pigs: List<PfPig?> = emptyList())

/**
 * How positions reached at the same time are compared, in laps. [held] is the cost of having n
 * waiting slots in use: cheap up to two, steep from the third. [due] is how far cubes count as gone
 * that pigs on the belt are about to hit. [pace] is what a cube is worth where a plan ends
 * unfinished: about the time play takes per cube, or it would wait a lap for a handful of them.
 * [reveal] is the worth of moving on to the pigs that cannot be seen yet.
 */
class PfWeights(
    val cube: Double = 1 / 12.0, val held: List<Double> = listOf(.0, .05, .2, .9, 3.0, 8.0), val useless: Double = .012,
    val open: Double = .05, val due: Double = .4, val pace: Double = 1 / 60.0, val reveal: Double = .05,
)

/** The tick each position was first reached at; [Int.MAX_VALUE] for one not reached yet. A plain hash map takes a third of the search's time. */
private class Times {
    private var keys = LongArray(1 shl 12); private var at = IntArray(1 shl 12) { Int.MAX_VALUE }; private var n = 0
    private fun place(k: Long): Int {
        val mask = keys.size - 1
        var i = ((k * -7046029254386353131L) ushr 32).toInt() and mask
        while (at[i] != Int.MAX_VALUE && keys[i] != k) i = i + 1 and mask
        return i
    }
    operator fun get(k: Long) = at[place(k)]
    operator fun set(k: Long, tick: Int) {
        val i = place(k)
        if (at[i] == Int.MAX_VALUE) { keys[i] = k; n++ }
        at[i] = tick
        if (n * 2 > keys.size) {
            val ks = keys; val ts = at
            keys = LongArray(ks.size * 4); at = IntArray(ks.size * 4) { Int.MAX_VALUE }
            for (j in ks.indices) if (ts[j] != Int.MAX_VALUE) { val to = place(ks[j]); keys[to] = ks[j]; at[to] = ts[j] }
        }
    }
}

/** Beam search over launch orders, minimising the time to the last cube. [gap] is the time between two taps. */
class PfPlanner(private val rules: PfRules, private val gap: Int = 6, private val weights: PfWeights = PfWeights(), private val threads: Int = THREADS) {
    private class Node(val s: PfState, val prev: Node?, val action: PfAction?, val f: Double) { val key = s.key() }

    fun plan(start: PfState, beam: Int = 160, budgetMs: Long = 1500, allowRisk: Boolean = true): PfPlan {
        val until = System.nanoTime() + budgetMs * 1_000_000
        val safe = widen(start, beam, 0, if (allowRisk) until - budgetMs * 400_000 else until)
        if (safe.solved || !allowRisk) return safe
        // Some boards need a launch with every slot taken. Trust the model only then.
        val risky = widen(start, beam, PfRules.ANY, until)
        return if (risky.solved || safe.actions.isEmpty() && start.flights.isEmpty()) risky else safe
    }

    /** A narrow search finds a usable plan at once; wider ones better it for as long as there is time. */
    private fun widen(start: PfState, beam: Int, over: Int, until: Long): PfPlan {
        var best: PfPlan? = null
        var width = minOf(beam, 10)
        while (true) {
            val p = search(start, width, over, until)
            val whole = System.nanoTime() < until
            if (best == null || p.solved && (!best.solved || p.ticks < best.ticks) || whole && !p.solved && !best.solved) best = p
            if (!whole || width >= beam) return best
            width = minOf(beam, width * 3)
        }
    }

    /** Where following [steps] from [start] leads; the plan ends early where a step cannot be done. */
    fun replay(start: PfState, steps: List<Pair<PfAction, PfPig?>>, reserved: Boolean): PfPlan {
        var s = start; val done = ArrayList<Pair<PfAction, PfPig?>>()
        for ((a, pig) in steps) {
            if (s.won) break
            val real = rules.find(s, a, pig) ?: break
            val next = follow(s, real, if (reserved) 0 else PfRules.ANY)
            if (next == null || next.lost) break
            done += real to pig; s = next
        }
        return PfPlan(done.map { it.first }, s.won, reserved, s.ticks - start.ticks, s.remaining, done.map { it.second })
    }

    /** One step of a plan, as the search counts it. Null if it cannot be done. */
    fun follow(s: PfState, a: PfAction, over: Int): PfState? {
        if (a == PfAction.Wait) return if (s.flights.isEmpty()) null else rules.awaitReturn(s)
        // A pig still sliding to the front cannot be tapped yet.
        val rest = if (a is PfAction.Column) s.rest.getOrElse(a.index) { 0 } - s.ticks else 0
        val ready = if (rest > 0) rules.advance(s, rest) else s
        return rules.launch(ready, a, over)?.let { rules.advance(it, gap) }
    }

    /** The cost of [s] beyond the time it took and the cubes left. */
    private fun burden(s: PfState, outer: IntArray): Double {
        var f = 0.0
        val held = (s.parked + s.flights.size * .3).coerceAtMost(4.999)
        val n = held.toInt()
        // The last pigs never need a slot again.
        if (!s.fast) f += weights.held[n] + (weights.held[n + 1] - weights.held[n]) * (held - n)
        for (p in s.slots) if (p != null) f += (p.ammo - outer[p.color + 2]).coerceIn(0, 20) * weights.useless
        for (c in s.columns.indices) s.front(c)?.let { if (outer[it.color + 2] > 0) f -= weights.open }
        return f
    }

    private fun score(s: PfState): Double {
        val length = rules.track.length
        // What each pig passing now would meet first, lane by lane.
        val outer = IntArray(130); val facing = IntArray(length)
        look(s, outer, facing)
        var due = 0
        for (f in s.flights) {
            var n = 0; var p = maxOf(0, f.pos)
            while (p < length && n < f.ammo) if (facing[p++] == f.color) n++
            due += n
        }
        return s.ticks + length * ((s.remaining - due * weights.due) * weights.cube + burden(s, outer))
    }

    /** Judges a plan that ends at [s] by where its pigs settle. The belt need not run empty before play goes on, so that time is free. */
    private fun outcome(s: PfState): Double {
        val end = rules.drain(s)
        if (end.lost) return Double.MAX_VALUE
        val outer = IntArray(130); look(end, outer, IntArray(rules.track.length))
        return s.ticks + rules.track.length * (end.remaining * weights.pace + burden(end, outer) - if (s.unseen > 0) s.used.sum() * weights.reveal else 0.0)
    }

    private fun look(s: PfState, outer: IntArray, facing: IntArray) {
        var last = -1; val fronts = s.fronts(rules.track)
        for (p in facing.indices) {
            val t = fronts[p]
            facing[p] = if (t >= 0) s.cells[t].toInt() else PfTrack.EMPTY.toInt()
            if (t >= 0 && t != last) outer[facing[p] + 2]++
            last = t
        }
    }

    /** Every position one step on from [node]. */
    private fun grow(node: Node, over: Int): List<Node> {
        val out = ArrayList<Node>(8); val slots = node.s.slots
        fun add(a: PfAction) {
            val s = follow(node.s, a, over) ?: return
            if (!s.lost) out += Node(s, node, a, if (s.won) 0.0 else score(s))
        }
        for (i in node.s.slots.indices) {
            val p = slots[i] ?: continue
            // Two pigs alike lead to the same.
            if ((0 until i).none { slots[it] == p }) add(PfAction.Slot(i))
        }
        for (c in node.s.columns.indices) if (node.s.front(c) != null) add(PfAction.Column(c))
        if (node.s.flights.isNotEmpty()) add(PfAction.Wait)
        return out
    }

    /** [work] on each of [all], shared with whatever helpers are free. */
    private fun side(all: List<Node>, work: (Node) -> List<Node>): List<List<Node>> {
        if (threads < 2 || all.size < 3) return all.map(work)
        val out = arrayOfNulls<List<Node>>(all.size); val turn = AtomicInteger(); val left = CountDownLatch(all.size)
        val failed = AtomicReference<Throwable>()
        val job = Runnable {
            while (true) {
                val i = turn.getAndIncrement(); if (i >= all.size) break
                try { out[i] = work(all[i]) } catch (e: Throwable) { failed.set(e) } finally { left.countDown() }
            }
        }
        repeat(minOf(threads, all.size) - 1) { helpers.execute(job) }
        job.run()
        left.await()
        failed.get()?.let { throw it }
        return out.map { it!! }
    }

    /** Goes through time a few ticks at a stretch and takes only the [width] best positions of each stretch further. */
    private fun search(start: PfState, width: Int, over: Int, until: Long): PfPlan {
        val stretches = ArrayList<ArrayList<Node>?>()
        fun put(n: Node) {
            val at = (n.s.ticks - start.ticks) / STRETCH
            while (stretches.size <= at) stretches += null
            (stretches[at] ?: ArrayList<Node>().also { stretches[at] = it }) += n
        }
        // The earliest time each position was reached.
        val seen = Times()
        val root = Node(start, null, null, score(start))
        put(root); seen[root.key] = start.ticks
        var best = root
        var bestOutcome = Double.MAX_VALUE
        var won: Node? = null
        var at = 0
        while (at < stretches.size && System.nanoTime() < until) {
            val nodes = stretches[at]
            if (nodes == null) { at++; continue }
            // Steps shorter than a stretch land here again and get their own turn.
            stretches[at] = null
            nodes.sortBy { it.f }
            fun stale(n: Node) = won.let { it != null && n.s.ticks >= it.s.ticks } || seen[n.key] < n.s.ticks
            var kept = 0; var next = 0
            // What follows from each position is worked out side by side and taken in one by one, in the same
            // order as ever, so the plan does not depend on how many threads there are.
            while (kept < width && next < nodes.size) {
                val batch = ArrayList<Node>()
                while (batch.size < minOf(width - kept, BATCH) && next < nodes.size) nodes[next++].let { if (!stale(it)) batch += it }
                val grown = side(batch) { grow(it, over) }
                for ((i, node) in batch.withIndex()) {
                    if (stale(node)) continue
                    kept++
                    if (won == null && kept <= 4) outcome(node.s).let { if (it < bestOutcome) { bestOutcome = it; best = node } }
                    for (n in grown[i]) {
                        if (n.s.won) { if (won.let { it == null || n.s.ticks < it.s.ticks }) won = n; continue }
                        if (n.s.ticks < seen[n.key]) { seen[n.key] = n.s.ticks; put(n) }
                    }
                }
            }
        }
        val end = won ?: best
        val actions = ArrayList<PfAction>(); val pigs = ArrayList<PfPig?>()
        var n: Node = end
        while (true) {
            val before = n.prev ?: break; val a = n.action!!
            actions += a
            pigs += when (a) { is PfAction.Slot -> before.s.slots[a.index]; is PfAction.Column -> before.s.front(a.index); PfAction.Wait -> null }
            n = before
        }
        return PfPlan(actions.asReversed(), won != null, over == 0, end.s.ticks - start.ticks, end.s.remaining, pigs.asReversed())
    }

    companion object {
        private const val STRETCH = 3
        private const val BATCH = 48
        /** The game and the reading of the screen need their cores too. */
        val THREADS = ((Runtime.getRuntime().availableProcessors() - 2) / 2).coerceIn(1, 3)
        private val helpers by lazy { Executors.newCachedThreadPool { r -> Thread(r, "pixelflow-help").apply { isDaemon = true } } }
    }
}
