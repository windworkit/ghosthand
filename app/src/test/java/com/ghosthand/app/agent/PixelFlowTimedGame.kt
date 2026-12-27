package com.ghosthand.app.agent

import com.ghosthand.app.solver.PfAction
import com.ghosthand.app.solver.PfPig
import com.ghosthand.app.solver.PfPlan
import com.ghosthand.app.solver.PfTrack
import com.ghosthand.app.solver.PfWeights
import com.ghosthand.app.solver.PixelFlowLevels
import kotlin.random.Random

/**
 * The game as measured on recordings, written apart from the player's own rules model so that a
 * mistake in one does not hide in the other. Time runs in 10 ms steps.
 */
class PixelFlowTimedGame(
    private val level: PixelFlowLevels.Level, private val seed: Int,
    /** Every so many pigs is a "?" until it is in front; 0 for none. */
    private val hide: Int = 0,
    /** Chance in percent that a number is read, that a shot is missed, that a tap does nothing. */
    private val readAmmo: Int = 100, private val misses: Int = 0, private val deadTaps: Int = 0,
    /** Chance in percent that a launch goes unnoticed, and that a tap without effect is taken for a launch. */
    private val lostConfirms: Int = 0, private val falseConfirms: Int = 0,
    /** Neighbours that look chained but are not: one row in so many, 0 for none. */
    private val falseLinks: Int = 0,
    /** When a booster adds a place to the belt, in ms; 0 for never. */
    private val trayAt: Long = 0,
    /** Whether the pigs on the belt can be seen. */
    private val riders: Boolean = true,
    private val frameMs: Int = 110,
    /** How many times slower than this PC the phone thinks. */
    private val phone: Int = 2,
    private val memory: PfMemory = PfMemory(),
    private val trace: Boolean = false,
    private val weights: PfWeights = PfWeights(),
    /** Pigs that wait in the slots from the start. */
    parked: List<PfPig?> = emptyList(),
    /** For how long no waiting pig can be read after one of them has left, while the others move up. */
    private val blankMs: Int = 0,
    /** Boosters the player may use, each a place more on the belt. */
    private var trays: Int = 0,
) {
    private class Rider(val color: Int, var ammo: Int, val link: Int, val lands: Long) { var at = -1.0; var step = -1; var out = false }
    class End(val won: Boolean, val lost: Boolean, val stuck: Boolean, val seconds: Double, val belt: Double, val full: Double, val held: Map<String, Double>, val launches: Int, val dead: Int, val left: Int, val fastFrom: Double, val replans: Int,
        /** The longest time the belt stood empty, in seconds. */
        val still: Double)

    private val track = level.track
    private val r = Random(seed)
    /** What is still standing, and what is still in sight: a cube vanishes a moment after the shot. */
    private val cells = level.cells.copyOf()
    private val sight = level.cells.copyOf()
    private val fading = ArrayDeque<Pair<Long, IntArray>>()
    private val hits = level.hits.copyOf()
    private val shownHits = level.hits.copyOf()
    private val fadingHits = ArrayDeque<Pair<Long, Int>>()
    private val used = IntArray(level.columns.size)
    private val readyAt = LongArray(level.columns.size)
    private val slots = Array(5) { parked.getOrNull(it) }
    /** When the pig in each slot can be seen there, and when the slots next close up. */
    private val shownAt = LongArray(5)
    private var closeAt = 0L
    private var blankAt = 0L
    private val belt = ArrayList<Rider>()
    private var now = 1000L
    private var lost = false
    private var fastAt = 0L

    private val places get() = (if (trayAt in 1..now) 6 else 5) + added
    private var added = 0; private var addAt = 0L
    private fun pigsLeft() = level.columns.indices.sumOf { level.columns[it].size - used[it] } + slots.count { it != null } + belt.size

    private fun tick() {
        now += STEP
        while (fading.isNotEmpty() && fading.first().first <= now) fading.removeFirst().second.forEach { sight[it] = cells[it] }
        while (fadingHits.isNotEmpty() && fadingHits.first().first <= now) shownHits[fadingHits.removeFirst().second]--
        if (closeAt in 1..now) {
            closeAt = 0
            val rest = slots.indices.filter { slots[it] != null }.map { slots[it] to shownAt[it] }
            for (i in slots.indices) { slots[i] = rest.getOrNull(i)?.first; shownAt[i] = rest.getOrNull(i)?.second ?: 0 }
        }
        if (fastAt == 0L && pigsLeft() <= 5) fastAt = now
        val speed = track.length * STEP / LAP_MS * if (fastAt > 0) 2 else 1
        val space = track.length * .04
        for (p in belt.toList()) {
            if (p.out) continue
            if (p.at < 0) {
                // The entrance lets a pig in once the one before, and any pig coming round, is far enough away.
                val first = belt.first { it.at < 0 } === p
                if (!first || now < p.lands || belt.any { it.at >= 0 && (it.at < space || track.length - it.at < space && fastAt > 0) }) continue
                p.at = 0.0
            } else p.at += speed
            while (p.step < p.at.toInt() && !p.out) { p.step++; if (p.step < track.length) shoot(p) }
            if (p.ammo == 0 && partners(p).none { it.ammo > 0 } && slots.none { it != null && it.link != 0 && it.link == p.link && it.ammo > 0 }) {
                (partners(p) + p).forEach { it.out = true }
                for (i in slots.indices) if (p.link != 0 && slots[i]?.link == p.link) slots[i] = null
                continue
            }
            if (p.at >= track.length) {
                if (fastAt > 0) { p.at -= track.length; p.step = -1; continue }
                val free = slots.indexOfFirst { it == null }
                if (free < 0) { lost = true; return }
                slots[free] = PfPig(p.color, p.ammo, p.link); shownAt[free] = now + 200; p.out = true
            }
        }
        belt.removeAll { it.out }
    }

    private fun partners(p: Rider) = belt.filter { it !== p && !it.out && p.link != 0 && it.link == p.link }

    private fun shoot(p: Rider) {
        if (p.ammo == 0) return
        val t = track.target(cells, p.step)
        if (t < 0 || cells[t].toInt() != p.color || r.nextInt(100) < misses) return
        p.ammo--
        val b = level.blocks?.owner?.get(t)?.toInt() ?: -1
        val gone = now + 300
        if (b < 0) { cells[t] = PfTrack.EMPTY; fading += gone to intArrayOf(t) }
        else {
            fadingHits += gone to b
            if (--hits[b] == 0) { val m = level.blocks!!.members[b]; m.forEach { cells[it] = PfTrack.EMPTY }; fading += gone to m }
        }
    }

    /** Sends the pig, or does nothing where the game would do nothing. */
    private fun tap(a: PfAction): Boolean {
        val refs = ArrayList<Pair<Int, Int>>() // column or -1, slot
        val pig = when (a) {
            is PfAction.Column -> { if (now < readyAt[a.index]) return false; level.columns[a.index].getOrNull(used[a.index]) ?: return false }
            is PfAction.Slot -> slots[a.index] ?: return false
            PfAction.Wait -> return false
        }
        if (pig.link == 0) refs += if (a is PfAction.Column) a.index to -1 else -1 to (a as PfAction.Slot).index
        else {
            if (belt.any { it.link == pig.link }) return false
            for (i in slots.indices) if (slots[i]?.link == pig.link) refs += -1 to i
            for (c in level.columns.indices) {
                val rest = level.columns[c].drop(used[c]); val n = rest.count { it.link == pig.link }
                if (rest.take(n).any { it.link != pig.link }) return false
                repeat(n) { refs += c to -1 }
            }
        }
        if (belt.size + refs.size > places || r.nextInt(100) < deadTaps) return false
        for ((c, i) in refs) {
            val p = if (c >= 0) { readyAt[c] = now + 270; level.columns[c][used[c]++] } else slots[i]!!.also { slots[i] = null; closeAt = now + 150; blankAt = now + 80 }
            belt += Rider(p.color, p.ammo, p.link, now + if (c >= 0) 230 else 180)
        }
        return true
    }

    private inner class Thinker : PfThinker {
        private var done: PfPlan? = null; private var ready = 0L
        override val busy get() = done != null
        override fun start(job: () -> PfPlan) { val t = System.nanoTime(); done = job(); ready = now + (System.nanoTime() - t) / 1_000_000 * phone }
        override fun take() = if (now >= ready) done.also { done = null } else null
    }

    fun play(limitMs: Long = 400_000): End {
        val cols = level.columns.size
        val brain = PixelFlowBrain(track, memory.columns("$seed", cols), weights = weights, thinker = Thinker(), blocks = level.blocks)
        val held = HashMap<String, Double>()
        var beltSum = 0.0; var full = 0; var still = 0L; var movedAt = now; var steps = 0; var launches = 0; var dead = 0
        /** Taps under way: id, when, whether it worked, its columns. */
        class Sent(val id: Int, val at: Long, val works: Boolean, val columns: Set<Int>, val odd: Boolean)
        val sent = ArrayList<Sent>(); val restAt = LongArray(cols)
        fun end(won: Boolean = false, stuck: Boolean = false) = End(won, lost, stuck, (now - 1000) / 1000.0, beltSum / steps.coerceAtLeast(1), full.toDouble() / steps.coerceAtLeast(1), held, launches, dead, cells.count { it >= 0 }, if (fastAt > 0) (fastAt - 1000) / 1000.0 else -1.0, brain.replans, still / 1000.0)
        while (now < limitMs) {
            repeat((frameMs + r.nextInt(-20, 21)) / STEP) {
                tick(); steps++; if (belt.isNotEmpty()) movedAt = now; still = maxOf(still, now - movedAt); beltSum += belt.size; if (belt.size >= places) full++
                if (lost) return end()
                if (cells.none { it >= 0 }) return end(won = true)
            }
            // As the table does it: a tap counts once the pig is seen to move, and its column rests a little.
            for (t in sent.toList()) {
                if (t.works != t.odd && now - t.at >= 70) { t.columns.forEach { restAt[it] = now + 260 }; brain.confirmed(t.id); sent.remove(t) }
                else if (now - t.at > 800) { brain.rejected(now, t.id); sent.remove(t) }
            }
            fun resting(c: Int) = now >= restAt[c] && sent.none { c in it.columns }
            fun link(c: Int, row: Int): Int {
                val at = used[c] + row; val real = level.columns[c].getOrNull(at)?.link ?: 0
                if (real != 0 || falseLinks == 0) return real
                val pair = c / 2; val other = pair * 2 + 1 - c % 2
                return if (other < cols && used[c] == used[other] && (at + pair) % falseLinks == 0) 5000 + at * 10 + pair else 0
            }
            val columns = level.columns.indices.map { c ->
                if (!resting(c)) emptyList() else level.columns[c].drop(used[c]).take(3).mapIndexed { row, p ->
                    if (row > 0 && hide > 0 && ((used[c] + row) * 7 + c) % hide == 0) PfSight(null, null, link(c, row))
                    else PfSight(p.color, p.ammo.takeIf { r.nextInt(100) < readAmmo }, link(c, row))
                }
            }
            // The rod between two waiting pigs only shows where they stand side by side, and says nothing of who else belongs to them.
            fun slotLink(i: Int): Int {
                val link = slots[i]?.link ?: 0
                return if (link == 0) 0 else if (slots.getOrNull(i - 1)?.link == link) slotLink(i - 1) else if (slots.getOrNull(i + 1)?.link == link) 900 + i else 0
            }
            val seen = belt.filter { it.at >= 0 }
            val view = PfView(sight.copyOf(), columns, slots.mapIndexed { i, p -> p?.takeIf { now >= shownAt[i] && now !in blankAt until blankAt + blankMs }?.let { PfSight(it.color, it.ammo.takeIf { r.nextInt(100) < readAmmo }, slotLink(i)) } }, now,
                belt.size, now, restAt.indices.filterTo(HashSet()) { !resting(it) },
                if (riders) seen.map { PfRiderAt(it.at.toInt().coerceAtMost(track.length - 1), it.color, it.ammo.takeIf { r.nextInt(100) < readAmmo / 2 }) } else null,
                if (riders) BooleanArray(track.length) { true } else BooleanArray(0), IntArray(shownHits.size) { b -> shownHits[b].takeIf { r.nextInt(100) < readAmmo } ?: 0 }, places, help = if (addAt == 0L) trays else 0)
            if (addAt in 1..now) { added++; addAt = 0L }
            brain.see(view)
            val m = brain.decide(view)
            if (trace) println("PF t ${now / 1000.0} $m belt=${belt.map { "${it.color}:${it.ammo}@${it.at.toInt()}" }} slots=${slots.map { it?.let { p -> "${p.color}:${p.ammo}" } }} left=${cells.count { it >= 0 }} pigs=${pigsLeft()} ${brain.trace()}")
            when (m) {
                is PfMove.Launch -> {
                    val works = tap(m.action)
                    if (works) launches++ else dead++
                    sent += Sent(m.id, now, works, brain.launching(m.id), r.nextInt(100) < if (works) lostConfirms else falseConfirms)
                }
                is PfMove.Hold -> held.merge(if (belt.size >= places) "(belt full)" else m.why, frameMs / 1000.0, Double::plus)
                PfMove.Help -> { trays--; addAt = now + 400 }
                PfMove.Stuck -> return end(stuck = true)
            }
        }
        return end()
    }

    companion object {
        const val STEP = 10
        const val LAP_MS = 5050.0

        /**
         * No play can be quicker: a pig fires at most once per lane, five pigs fit on the belt, and
         * the belt only doubles its speed for the last five pigs. Corners and lanes with nothing to
         * hit are left out, so real play always stays above this.
         */
        fun bound(l: PixelFlowLevels.Level): Double {
            val ammo = l.columns.flatten().map { it.ammo }.sortedDescending()
            val last = ammo.take(5).sum()
            return ((ammo.sum() - last) / 5.0 + last / 10.0) * LAP_MS / 1000 / l.track.length
        }
    }
}
