package com.ghosthand.app.agent

import com.ghosthand.app.solver.PfAction
import com.ghosthand.app.solver.PfBlocks
import com.ghosthand.app.solver.PfFlight
import com.ghosthand.app.solver.PfPig
import com.ghosthand.app.solver.PfPlanner
import com.ghosthand.app.solver.PfRules
import com.ghosthand.app.solver.PfState
import com.ghosthand.app.solver.PfTrack
import com.ghosthand.app.solver.PfWeights
import kotlin.math.abs

/** One visible pig. [color] is null for a hidden "?" pig, [ammo] while its number is unread. */
data class PfSight(val color: Int?, val ammo: Int?, val link: Int = 0)

data class PfView(
    val cells: ByteArray,
    /** Visible pigs per column, front first. */
    val columns: List<List<PfSight>>,
    val slots: List<PfSight?>,
    val now: Long,
    /** Pigs on the belt according to the game's own counter, as of [beltAt]. */
    val belt: Int? = null,
    val beltAt: Long = 0,
    /** Columns still sliding forward; nothing may be launched from them yet. */
    val sliding: Set<Int> = emptySet(),
    /** Pigs seen on the belt, or null when it could not be read. */
    val riders: List<PfRiderAt>? = null,
    /** Belt steps that are in plain view. */
    val beltSeen: BooleanArray = BooleanArray(0),
    /** Number printed on each hard block; 0 where it could not be read. */
    val hits: IntArray = PfState.NO_HITS,
    /** Places on the belt: the second number of the game's counter. A booster adds one. */
    val beltTotal: Int = 5,
    /** Columns whose front pig is chained to one that is not at the front yet, or out of sight: it cannot go. */
    val tied: Set<Int> = emptySet(),
    /** Boosters that add a place to the belt and may be used now. */
    val help: Int = 0,
)

class PfRiderAt(val pos: Int, val color: Int?, val ammo: Int? = null)

sealed interface PfMove {
    /** [group] pigs leave together. */
    data class Launch(val action: PfAction, val group: Int, val id: Int = 0) : PfMove
    data class Hold(val why: String) : PfMove
    /** No launch can clear another cube without overflowing the slots. */
    data object Stuck : PfMove
    /** Without help this try is as good as lost: one of the boosters at hand would add a place to the belt. */
    data object Help : PfMove
}

/** Queue order learned while playing. Levels are fixed, so a retry starts fully informed. */
class PfMemory {
    private val levels = LinkedHashMap<String, List<MutableList<PfSight?>>>()
    /** How many pigs are remembered in all. It grows when a lost level showed new ones. */
    fun size() = levels.values.sumOf { l -> l.sumOf { c -> c.count { it?.ammo != null } } }
    fun columns(key: String, count: Int): List<MutableList<PfSight?>> {
        val found = levels[key]
        if (found != null && found.size == count) return found
        return List(count) { ArrayList<PfSight?>() }.also {
            levels[key] = it
            if (levels.size > 40) levels.remove(levels.keys.first())
        }
    }
}

/**
 * Plays one level. The screen is always the truth: every view replaces the modelled cubes and
 * slots, and only what cannot be seen (ammo of pigs on the belt, their position) is modelled.
 */
class PixelFlowBrain(
    private val track: PfTrack,
    private val known: List<MutableList<PfSight?>>,
    /** Time between two taps. Pigs launched faster than the belt takes them queue at its entrance. */
    private val gapMs: Long = 70,
    private var lapMs: Long = 5050,
    weights: PfWeights = PfWeights(),
    private val thinker: PfThinker = PfNowThinker(),
    private val blocks: PfBlocks? = null,
) {
    private class Air(var color: Int, var ammo: Int, val link: Int, val at: Long, var pos: Int, val sure: Boolean, val column: Int, val left: Int, var shots: Int = 0) {
        var firstAt = 0L; var firstPos = 0; var missed = 0; var lap = 0L; var inSight = false; var read = -1
        /** A partner with shots left has parked, so this one will too, empty or not. */
        var follows = false
    }
    private class Pending(val action: PfAction, val at: Long, val group: Int, val pigs: List<Triple<PfPig, Boolean, Int>>, val partners: List<Int>, val id: Int, val slots: Set<Int>) {
        /** Its pig has shown up on the belt. */
        var arrived = false
        fun from(column: Int) = pigs.count { it.third == column }
    }

    private fun ticksIn(ms: Long) = ((ms * track.length + lapMs / 2) / lapMs).toInt()
    /** A launched pig is on the belt after [LANDING_MS]; the one behind it can be tapped after about [SLIDE_MS]. */
    private val rules = PfRules(track, landing = ticksIn(LANDING_MS), slide = ticksIn(SLIDE_MS))
    private val planner = PfPlanner(rules, ticksIn(TAP_MS).coerceAtLeast(1), weights)
    private val taken = IntArray(known.size)
    /** The level has been played before, and more pigs are remembered than a board shows. */
    private val retry = known.any { it.size > 3 }
    private val air = ArrayList<Air>()
    private var cells = ByteArray(0)
    /** Hits each hard block still takes, as last read or worked out since. */
    private var hits = IntArray(blocks?.members?.size ?: 0)
    /** A block whose number was never read. Two hits per cell across is the usual size. */
    private fun guessHits(b: Int) = blocks!!.members[b].size.coerceAtLeast(2)
    private var lastSeen = 0L
    private var partTick = 0.0
    /** Grows when the game ignores quick taps. */
    private var extraGap = 0L
    private var smooth = 0
    private val laps = ArrayList<Long>()
    private var timed = false
    private var lastLaunch = 0L
    /** Taps on their way: the pigs count as launched, but nothing has been seen to move yet. */
    private val pending = ArrayList<Pending>()
    private var lastId = 0
    /** What to do next, and the pig each step sends. */
    private var plan = ArrayDeque<Pair<PfAction, PfPig?>>()
    private var planned = false
    /** Cubes cleared beyond (or short of) the model's forecast since the plan was made. */
    private var surprise = 0
    var replans = 0; private set
    val holds = HashMap<String, Int>()
    private var waitBelow = -1
    private var thoughtAt = 0L
    private var parkedBefore = 0
    private val blocked = HashMap<PfAction, Long>()
    private val misses = HashMap<PfAction, Int>()

    /** Pigs on the belt or on their way to it. */
    val onBelt get() = air.size + pending.sumOf { it.pigs.size }
    val lap get() = lapMs
    fun taken(column: Int) = taken[column]
    fun trace() = "air=${air.map { "${it.color}:${it.ammo}@${it.pos}" }} plan=${plan.take(5).map { (a, p) -> if (a is PfAction.Column) "C${a.index}" else if (a is PfAction.Slot) "S${a.index}(${p?.color})" else "w" }}${if (fast) " fast" else ""} known=${known.mapIndexed { c, l -> l.drop(taken[c]).take(4).map { "${it?.color}:${it?.ammo}" } }}"
    /** Queue columns the launch in progress takes pigs from. */
    fun launching(id: Int): Set<Int> = pending.firstOrNull { it.id == id }?.pigs?.mapNotNull { p -> p.third.takeIf { it >= 0 } }?.toSet() ?: emptySet()
    fun arrived(id: Int) = pending.any { it.id == id && it.arrived }
    /** The pig in [slot] has been told to go. Another pig there means the slots have already moved up. */
    private fun leaving(slot: Int, p: PfSight?) = pending.any { q -> slot in q.slots && leavesSlot(q, p) }
    private fun leavesSlot(q: Pending, p: PfSight?) = q.pigs.any { (pig, sure, column) -> column < 0 && (p?.color == null || p.color == pig.color && (!sure || p.ammo == null || p.ammo == pig.ammo)) }
    /** True while some front pig's number has never been read. */
    fun knows(column: Int, row: Int) = known[column].getOrNull(taken[column] + row)?.ammo != null
    /** Waiting for numbers only pays while nothing moves and nothing is known. A guess cannot lose anything, as every pig keeps a slot in hand. */
    fun needsNumbers() = onBelt == 0 && plan.isEmpty() && known.indices.mapNotNull { c -> known[c].getOrNull(taken[c]) }.let { l -> l.isNotEmpty() && l.all { it.ammo == null } }

    /** The player saw the tapped pig leave its place. */
    fun confirmed(id: Int = pending.firstOrNull()?.id ?: -1) {
        val p = pending.firstOrNull { it.id == id } ?: return
        pending.remove(p)
        misses.remove(p.action)
        if (++smooth % 10 == 0) extraGap = maxOf(0L, extraGap - 30)
        still(p.at)
        if (p.pigs.any { it.third >= 0 }) progressAt = p.at
        launched(p)
    }

    /** Where a pig tapped a while ago is by now, behind the [last] one on the belt. */
    private fun entry(p: Pending, last: Int?) = minOf(0, ticksIn(lastSeen - p.at - LANDING_MS), (last ?: rules.linkSpacing) - rules.linkSpacing)

    private fun launched(p: Pending) {
        left(p)
        if (p.action is PfAction.Column) {
            // Partners from other columns are counted by the player through [partnerColumns].
            taken[p.action.index]++
        }
        p.partners.forEach { taken[it]++ }
        var entry = entry(p, air.minOfOrNull { it.pos })
        for ((pig, sure, column) in p.pigs) {
            air += Air(pig.color, pig.ammo, pig.link, p.at, entry, sure, column, lowest())
            entry -= rules.linkSpacing
        }
    }

    /** A launch whose tap seemed to do nothing. It may have worked all the same. */
    private var doubt: Pending? = null
    private var strangeFor = 0

    /** The tap changed nothing. Try something else for a while. */
    fun rejected(now: Long, id: Int = pending.firstOrNull()?.id ?: -1) {
        val p = pending.firstOrNull { it.id == id } ?: return
        pending.remove(p); doubt = p
        parkedBefore += p.slots.size
        val n = (misses[p.action] ?: 0) + 1
        misses[p.action] = n
        extraGap = minOf(160L, extraGap + 60)
        blocked[p.action] = now + if (n < 2) 600L else minOf(20_000L, 3000L * n)
        plan.clear(); planned = false
    }

    val waitingForTap get() = pending.isNotEmpty()

    private fun still(now: Long) { movedAt = now }

    /** Cubes went, or a pig left the queue for good: what the watchdog tried before may work now. */
    private fun gotSomewhere() { nudged.clear(); exhausted = false; retries = 0; vainFrom = launches }
    /** The count of launches when play last got somewhere. */
    private var vainFrom = 0
    /** The watchdog has tried every pig since play last got somewhere. */
    private var exhausted = false

    /** When play last got somewhere: a few cubes cleared, or a pig out of the queue. */
    private var progressAt = 0L
    private var progressLeft = Int.MAX_VALUE
    /** When the picture last became smaller than ever before, and how much was left then. */
    private var clearedAt = 0L
    private var clearedLeft = Int.MAX_VALUE
    /** When there were last more pigs out than slots. */
    private var crowdedAt = 0L

    /** How often each number of rows was the most any column showed. */
    private val depths = IntArray(9)
    /** Frames in a row in which a resting column did not look as remembered. */
    private val disputed = IntArray(known.size)

    /** Whether the rows in sight can be the remembered pigs from [shift] places further on. */
    private fun agrees(c: Int, shown: List<PfSight>, shift: Int, ammo: Boolean) = shown.indices.all { row ->
        val a = shown[row]; val b = known[c].getOrNull(taken[c] + shift + row) ?: return@all true
        (a.color == null || b.color == null || a.color == b.color) && (!ammo || a.ammo == null || b.ammo == null || a.ammo == b.ammo)
    }

    /**
     * The queue is what the screen shows. If the pigs in sight are the remembered ones a few places on
     * or back, a launch was missed or counted twice; otherwise the memory is of another queue.
     */
    private fun align(c: Int, shown: List<PfSight>, trim: Boolean) {
        val left = known[c].size - taken[c]
        val shift = listOf(0, 1, -1, 2, -2, 3, 4).firstOrNull { d ->
            taken[c] + d >= 0 && d <= left && (!trim || left - d == shown.size) && agrees(c, shown, d, ammo = d != 0) &&
                (shown.isEmpty() || shown.indices.any { row -> shown[row].color != null && known[c].getOrNull(taken[c] + d + row)?.color == shown[row].color })
        }
        if (shift != null) {
            taken[c] += shift
            // The pig that stands here again is not on the belt either; or it would be taken back twice.
            repeat(-shift) { air.lastOrNull { it.column == c && it.firstAt == 0L && it.shots == 0 }?.let(air::remove) }
        }
        else while (known[c].size > taken[c]) known[c].removeAt(known[c].lastIndex)
        merge(c, shown)
    }

    private fun merge(c: Int, shown: List<PfSight>) = shown.forEachIndexed { row, s ->
        val i = taken[c] + row
        while (known[c].size <= i) known[c] += null
        val old = known[c][i]
        known[c][i] = PfSight(s.color ?: old?.color?.takeIf { old.ammo != null || row > 1 }, s.ammo ?: old?.ammo?.takeIf { s.color == null || s.color == old.color }, if (s.link != 0 || row == 0) s.link else old?.link ?: 0)
    }

    /**
     * A tapped pig that is chained to one further back only wobbles, which looks like a launch until it is
     * found standing there again. After the second time it is left alone until another column has moved on.
     */
    private val bounces = IntArray(known.size)
    private val bounceAt = IntArray(known.size) { -1 }
    /** Launches that have held for a while; another pig's wobble is no progress. */
    private val steady = IntArray(known.size)
    private val steadySince = LongArray(known.size)
    private var fewest = Int.MAX_VALUE
    private var fewestHits = Int.MAX_VALUE
    private var lower = 0
    private var bornAt = 0L
    private var doneAt = 0L
    private fun others(c: Int) = steady.sum() - steady[c]
    private fun tied(a: PfAction) = a is PfAction.Column && bounces[a.index] >= 2 && bounceAt[a.index] == others(a.index)

    fun see(raw: PfView) {
        val v = settle(raw)
        val before = taken.copyOf()
        look(v)
        tally(v.now)
        // One misread picture is no progress, and must not hide the real progress after it.
        val cubes = v.cells.count { it != PfTrack.EMPTY }; val shots = hits.sum()
        if (cubes >= fewest && shots >= fewestHits) lower = 0
        else if (++lower >= 3) { fewest = minOf(fewest, cubes); fewestHits = minOf(fewestHits, shots); lower = 0; gotSomewhere() }
        for (c in taken.indices) if (taken[c] == steady[c]) steadySince[c] = v.now else if (v.now - steadySince[c] > STEADY_MS) { if (taken[c] > steady[c]) gotSomewhere(); steady[c] = taken[c] }
        for (c in taken.indices) if (taken[c] < before[c]) {
            if (bounceAt[c] == others(c)) bounces[c]++ else { bounceAt[c] = others(c); bounces[c] = 1 }
            if (bounces[c] >= 2) blocked[PfAction.Column(c)] = v.now + TIED_MS
        }
    }

    /** The waiting pigs as last known for sure, those told to go but not seen leaving among them. */
    private var waiting: List<PfSight?> = emptyList()
    /** Since when the screen has shown fewer waiting pigs than there must be, and how it was read then. */
    private var shortSince = 0L
    private var settled: PfView? = null
    /** Slots whose pig cannot be seen just now, so that a tap there would miss it. */
    private var hazy: Set<Int> = emptySet()

    /**
     * A waiting pig leaves only when it is sent. Just after that the others move up, and for a moment
     * the slots read as empty or half empty: until they can be read again, what was there still stands.
     */
    private fun settle(v: PfView): PfView {
        val seen = v.slots.count { it != null }; val due = waiting.count { it != null }
        // Chained pigs do vanish by themselves, when the last of them runs dry.
        val short = seen < due && waiting.none { it != null && (it.link != 0 || it.ammo == 0) } && waiting.size == v.slots.size
        if (!short) shortSince = 0L else if (shortSince == 0L) shortSince = v.now
        val out = if (short && v.now - shortSince < BLINK_MS) {
            hazy = waiting.indices.filterTo(HashSet()) { i -> waiting[i] != null && v.slots[i].let { it == null || it.color == null || it.color != waiting[i]!!.color } }
            v.copy(slots = waiting)
        } else { hazy = emptySet(); shortSince = 0L; waiting = v.slots; v }
        settled = out
        return out
    }

    /** Those of [p] that waited are gone, and the others move up. */
    private fun left(p: Pending) {
        if (p.slots.isEmpty()) return
        val rest = waiting.toMutableList()
        for (i in p.slots) if (leavesSlot(p, rest.getOrNull(i))) rest[i] = null
        waiting = rest.filterNotNull().let { l -> List(waiting.size) { l.getOrNull(it) } }
    }

    private fun look(v: PfView) {
        // The player tells within a second whether a tap worked. If it never does, the tap counts as lost.
        pending.filter { v.now - it.at > 2500 }.forEach { rejected(v.now, it.id) }
        places = v.beltTotal
        v.columns.maxOfOrNull { it.size }?.let { if (it in 1..8) depths[it]++ }
        for (c in known.indices) {
            if (c in v.sliding || pending.any { it.from(c) > 0 }) continue
            val shown = v.columns.getOrNull(c) ?: continue
            // Fewer pigs in sight than elsewhere: this column has no more behind them.
            ended[c] = shown.size < (8 downTo 1).firstOrNull { depths[it] >= 3 }.let { it ?: 1 }
            disputed[c] = if (agrees(c, shown, 0, ammo = false) && !(ended[c] && known[c].size - taken[c] > shown.size)) 0 else disputed[c] + 1
            // One odd frame proves nothing.
            if (disputed[c] >= 3) { align(c, shown, trim = ended[c]); disputed[c] = 0; plan.clear(); planned = false }
            if (disputed[c] == 0) merge(c, shown)
        }
        if (movedAt == 0L || (v.belt ?: v.riders?.size ?: air.size) > 0 || v.riders?.isNotEmpty() == true || cells.size == v.cells.size && !cells.contentEquals(v.cells)) still(v.now)
        if (lastSeen == 0L) { hits = IntArray(hits.size) { b -> v.hits.getOrElse(b) { 0 }.takeIf { it > 0 } ?: guessHits(b) }; cells = v.cells.copyOf(); lastSeen = v.now; bornAt = v.now; parkedBefore = parkedIn(v); return }
        // Captures are only a step or two apart, so the part step must carry over or the belt drifts.
        val was = fast
        fast = air.size + pending.sumOf { it.pigs.size } + parkedIn(v) + queue() <= PfRules.FEW
        // Speeds measured across the change mean nothing.
        if (fast != was) for (a in air) a.firstAt = 0L
        val exact = (v.now - lastSeen) * track.length / lapMs.toDouble() * (if (fast) 2 else 1) + partTick
        val ticks = exact.toInt()
        if (ticks <= 0) return
        partTick = exact - ticks
        lastSeen = v.now
        if (air.isNotEmpty()) {
            // Predict, then charge any difference in cubes to the pigs of that colour.
            val before = PfState.of(cells, emptyList(), List(5) { null }, air.map { PfFlight(it.color, it.ammo, 0, it.pos) }, blocks, hits, SLOW)
            val after = rules.advance(before, ticks)
            val shot = HashMap<Int, Int>()
            for (i in cells.indices) if (cells[i] >= 0 && v.cells[i] == PfTrack.EMPTY && (blocks == null || blocks.owner[i] < 0)) shot.merge(cells[i].toInt(), 1, Int::plus)
            for (b in hits.indices) {
                val color = cells[blocks!!.members[b][0]].toInt()
                val now = newHits(b, v, after)
                if (color >= 0 && now < hits[b]) shot.merge(color, hits[b] - now, Int::plus)
            }
            val solo = air.map { a ->
                val alone = PfState.of(cells, emptyList(), List(5) { null }, listOf(PfFlight(a.color, a.ammo, 0, a.pos)), blocks, hits, SLOW)
                alone.remaining - rules.advance(alone, ticks).remaining
            }
            surprise += shot.values.sum() - (before.remaining - after.remaining)
            for ((color, n) in shot) {
                val mine = air.indices.filter { air[it].color == color }
                if (mine.isEmpty()) continue
                val weight = mine.sumOf { solo[it] + 1 }
                var left = n
                for ((k, i) in mine.withIndex()) {
                    val part = if (k == mine.lastIndex) left else minOf(left, n * (solo[i] + 1) / weight)
                    air[i].ammo -= part; air[i].shots += part; left -= part
                }
            }
            for (a in air) { a.pos += ticks; if (fast && a.pos >= track.length) a.pos -= track.length }
            hits = IntArray(hits.size) { newHits(it, v, after) }
        } else hits = IntArray(hits.size) { newHits(it, v, null) }
        cells = v.cells.copyOf()
        sync(v)

        // Pigs that ran dry leave; a tied one waits for its partner.
        // Where the belt can be seen, that also goes for one whose number was only guessed.
        val dry = air.filter { a -> (a.sure || v.riders != null && v.now - a.at > 600) && a.ammo <= 0 && !a.inSight && !a.follows && (a.link == 0 || air.none { it.link == a.link && it.ammo > 0 }) }
        air.removeAll(dry)
        // A pig last seen with shots left near the end may be on its way to a slot instead.
        if (dry.any { it.read !in 0..3 && it.pos > track.length * 8 / 10 }) unsureAt = v.now
        ghosts(v)
        val parked = parkedIn(v)
        val expectedSlots = parkedBefore
        if (parked > expectedSlots) {
            repeat(parked - expectedSlots) {
                val colors = v.slots.mapNotNull { it?.color }
                val home = air.filter { it.pos > track.length * 45 / 100 }.let { l -> l.filter { it.color in colors }.ifEmpty { l } }.maxByOrNull { it.pos }
                if (home != null) {
                    // All pigs move alike, so the first of a colour to leave is the first to land.
                    val lap = v.now - home.at
                    if (v.riders == null && !fast && lap in 2500..16000 && home.color in colors) {
                        laps += lap
                        if (laps.size > 9) laps.removeAt(0)
                        // One odd sample proves nothing; follow the largest group that agrees.
                        val group = laps.map { x -> laps.filter { abs(it - x) * 8 < x } }.maxByOrNull { it.size }!!
                        if (group.size >= 2) { lapMs = group.sorted()[group.size / 2]; timed = true }
                    }
                    air.remove(home)
                    if (home.link != 0 && home.ammo > 0) for (a in air) if (a.link == home.link) a.follows = true
                    // A lap without a hit while nothing else changed: this colour cannot reach anything
                    // until the picture does. Cubes cleared behind the pig may have opened a way.
                    if (home.shots == 0 && lowest() >= home.left) idle[home.color] = home.left
                }
            }
        }
        parkedBefore = parked
        if (v.riders == null) count(v)
        // Never seen parking: it either ran dry or the slot reading missed it.
        // Until the belt has been timed it may be far slower than assumed.
        air.removeAll { !it.inSight && it.pos > track.length * (if (timed) 14 else 23) / 10 + 8 }
        tally(v, parked)
    }

    /** A printed number only goes down. Where it is unreadable the forecast stands, but a block in sight takes a hit yet. */
    private fun newHits(b: Int, v: PfView, forecast: PfState?): Int {
        if (v.cells[blocks!!.members[b][0]] == PfTrack.EMPTY) return 0
        val read = v.hits.getOrElse(b) { 0 }
        if (read in 1..hits[b] || read > 0 && !sureHits.contains(b)) { sureHits += b; return read }
        return (forecast?.hits?.get(b) ?: hits[b]).coerceAtLeast(1)
    }
    private val sureHits = HashSet<Int>()

    /**
     * The counter shows fewer pigs than the model has: those not in sight are gone. One with shots
     * left near the end stays, as it leaves the belt a moment before it shows up in its slot.
     */
    private fun ghosts(v: PfView) {
        if (v.riders == null || v.belt == null || v.beltAt != v.now) return
        val gone = air.filter { !it.inSight && it.link == 0 && v.now - it.at > 600 && (it.ammo <= 0 || it.pos < track.length * 8 / 10) }.sortedBy { it.ammo }
        val drop = gone.take((air.size - v.belt).coerceAtLeast(0))
        air.removeAll(drop.toSet())
        // Never seen on a part of the belt that is in plain view: the tap only made it wobble.
        for (a in drop) if (!fast && a.firstAt == 0L && a.shots == 0 && a.ammo > 0 && v.beltSeen.getOrElse(a.pos) { false }) neverLeft(a)
    }

    private fun neverLeft(a: Air) { if (a.column >= 0 && taken[a.column] > 0) { taken[a.column]--; plan.clear(); planned = false } }

    /** Corrects the modelled belt with the pigs actually seen on it. */
    private fun sync(v: PfView) {
        air.forEach { it.inSight = false }
        val riders = v.riders ?: return
        val len = track.length
        val window = if (timed) maxOf(8, len * 15 / 100) else len * 35 / 100
        // On the fast belt pigs go round and round.
        fun apart(a: Int, b: Int) = abs(a - b).let { if (fast) minOf(it, abs(len - it)) else it }
        fun clash(a: Air, r: PfRiderAt) = r.color != null && a.color != UNKNOWN && a.color != r.color
        val pairs = air.flatMap { a -> riders.map { r -> Triple(a, r, apart(a.pos, r.pos) + if (clash(a, r)) 14 else 0) } }
            .filter { apart(it.first.pos, it.second.pos) <= window }.sortedBy { it.third }
        val used = HashSet<PfRiderAt>()
        for ((a, r) in pairs) {
            if (a.inSight || r in used) continue
            a.inSight = true; a.missed = 0; a.pos = r.pos; used += r
            if (a.color == UNKNOWN && r.color != null) a.color = r.color
            // Its own number is the truth, once two readings in a row make sense together.
            if (r.ammo != null) { if (a.read - r.ammo in 0..12) a.ammo = r.ammo; a.read = r.ammo }
            if (fast) continue
            if (a.firstAt == 0L) { a.firstAt = v.now; a.firstPos = r.pos }
            else if (v.now - a.firstAt >= 900 && r.pos - a.firstPos >= len / 8) a.lap = (v.now - a.firstAt) * len / (r.pos - a.firstPos)
        }
        val speeds = (laps + air.map { it.lap }).filter { it in 2000..25000 }.sorted()
        if (speeds.size >= 2) { lapMs = speeds[speeds.size / 2]; timed = true }
        // Expected in plain view but not there: it ran dry, or it never left the queue.
        for (a in air.toList()) if (!a.inSight && a.pos in v.beltSeen.indices && v.beltSeen[a.pos] && v.now - a.at > 900 && ++a.missed >= 3) {
            air.remove(a)
            if (a.lap > 0) { laps += a.lap; if (laps.size > 9) laps.removeAt(0) }
            if (!fast && a.firstAt == 0L && a.shots == 0) neverLeft(a)
        }
        val strangers = riders.filter { it !in used }
        val d = doubt
        if (d != null && v.now - d.at > 3000) doubt = null
        val fresh = strangers.filter { it.pos < len * 45 / 100 }
        fun fits(q: Pending) = fresh.any { r -> r.color == null || q.pigs.any { it.first.color == r.color } }
        when {
            strangers.isEmpty() -> strangeFor = 0
            pending.any { !it.arrived && v.now - it.at > 100 && fits(it) } -> {
                // The first pig tapped is the furthest along.
                pending.filter { !it.arrived && fits(it) }.take(fresh.size).forEach { it.arrived = true }
                strangeFor = 0
            }
            // The tap did work after all.
            pending.isEmpty() && doubt != null && fits(d!!) -> { doubt = null; blocked.remove(d.action); launched(d); plan.clear(); planned = false; strangeFor = 0 }
            ++strangeFor >= 3 -> {
                strangeFor = 0
                for (r in strangers) air += Air(r.color ?: UNKNOWN, r.ammo ?: typicalAmmo(), 0, v.now, r.pos, false, -1, -1).also { it.inSight = true }
                plan.clear(); planned = false
            }
        }
    }

    private val crowds = ArrayDeque<Pair<Long, Int>>()
    private var lastCounter = -1
    private var counterSince = 0L

    /** Pigs that need, or may need, a waiting slot. The highest count of the last moments stands. */
    private fun tally(v: PfView, parked: Int) {
        var belt = maxOf(air.size + pending.sumOf { it.pigs.size }, v.riders?.size ?: 0)
        doubt?.let { if (v.now - it.at < 2500) belt += it.pigs.count { p -> p.third >= 0 } }
        // The game's own counter may only raise the count, and only while it says so steadily.
        val told = v.belt
        if (told != null && v.beltAt > lastLaunch + 400) {
            if (told != lastCounter) { lastCounter = told; counterSince = v.beltAt }
            else if (v.beltAt > counterSince && v.now - counterSince < 6000) belt = maxOf(belt, told)
        } else lastCounter = -1
        // The counter agrees and no pig may be between belt and slot: what was counted a moment ago is over.
        if (told == belt && v.beltAt == v.now && v.now - unsureAt > 400) crowds.clear()
        crowds.addLast(v.now to parked + belt)
        while (crowds.size > 1 && v.now - crowds.first().first > 300) crowds.removeFirst()
    }

    /** True when every pig out there, and the ones about to go, can still find a slot. */
    private fun roomFor(refs: List<Int>, s: PfState): Boolean {
        val queue = refs.count { it >= 0 }
        val now = s.parked + s.flights.size
        val short = maxOf(now, crowds.maxOfOrNull { it.second } ?: 0) + queue - SLOTS
        if (queue == 0 || short <= 0) return true
        // Certain to run dry is only a pig whose number was read.
        val read = air.all { it.sure || it.read >= 0 } && pending.all { p -> p.pigs.all { it.second } } && refs.all { it < 0 || known[it].getOrNull(taken[it])?.ammo != null }
        return read && short <= PfRules.SPARED && short <= rules.certain(s, refs)
    }

    /** Waiting pigs, without those already told to go. */
    private fun parkedIn(v: PfView) = v.slots.indices.count { v.slots[it] != null && !leaving(it, v.slots[it]) }

    /** Pigs still in the queue: those known, and one more for each column whose end is out of sight. */
    private fun queue() = known.indices.sumOf { c -> (known[c].size - taken[c] - pending.sumOf { it.from(c) }).coerceAtLeast(0) + if (ended[c]) 0 else 1 }
    private val ended = BooleanArray(known.size)
    /** So few pigs are left that the belt runs twice as fast and nothing parks. */
    private var fast = false
    /** Places a booster has added: so many more pigs can be kept going round. */
    private val more get() = (places - 5).coerceAtLeast(0)
    private var places = 5
    /** When a pig last vanished that might be about to show up in a slot. */
    private var unsureAt = 0L

    private fun filled() = cells.count { it != PfTrack.EMPTY } + hits.sum()

    /**
     * The fewest cubes seen within the last lap. A pig passing close by can be taken for a few cubes more, once
     * every lap, and each time they went again that looked like progress: two pigs went round for minutes.
     */
    private fun lowest() = counts.minOfOrNull { it.second } ?: filled()
    private val counts = ArrayDeque<Pair<Long, Int>>()
    private fun tally(now: Long) {
        while (counts.isNotEmpty() && now - counts.first().first > maxOf(lapMs, STILL_MS) * 5 / 4) counts.removeFirst()
        counts += now to filled()
    }
    private var countedAt = 0L
    private var offBy = 0

    /** Trusts the game's counter once two readings disagree with the model in the same way. */
    private fun count(v: PfView) {
        val belt = v.belt ?: return
        if (v.beltAt <= countedAt || pending.isNotEmpty() || v.beltAt < lastLaunch + 700) return
        countedAt = v.beltAt
        val d = belt - air.size
        if (d == 0 || d != offBy) { offBy = d; return }
        offBy = 0
        repeat(-d) {
            val done = air.filter { it.ammo <= 2 || it.pos > track.length * 85 / 100 }.maxByOrNull { it.pos }
            val gone = done ?: air.last()
            air.remove(gone)
            // The newest pig never left: the tap only made it wobble.
            if (done == null && gone.shots == 0) neverLeft(gone)
        }
        repeat(d) { air += Air(UNKNOWN, 99, 0, v.beltAt, track.length / 3, false, -1, -1) }
    }

    private val idle = HashMap<Int, Int>()
    private var retries = 0

    private fun typicalAmmo() = known.flatten().mapNotNull { it?.ammo }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: 20

    /** Hits still needed per colour beyond the shots of all pigs whose colour is known. */
    private fun missing(v: PfView): HashMap<Int, Int> {
        val need = HashMap<Int, Int>()
        for (i in cells.indices) if (cells[i] >= 0 && (blocks == null || blocks.owner[i] < 0)) need.merge(cells[i].toInt(), 1, Int::plus)
        for (b in hits.indices) cells[blocks!!.members[b][0]].toInt().let { if (it >= 0) need.merge(it, hits[b], Int::plus) }
        val guess = typicalAmmo()
        fun has(color: Int?, ammo: Int?) { if (color != null && color in need) need[color] = need[color]!! - (ammo ?: guess) }
        for (a in air) has(a.color, a.ammo)
        for (p in pending) for ((pig, _, column) in p.pigs) if (column >= 0) has(pig.color, pig.ammo)
        for (p in v.slots) has(p?.color, p?.ammo)
        for (c in known.indices) for (i in taken[c] + pending.sumOf { it.from(c) } until known[c].size) known[c][i].let { has(it?.color, it?.ammo) }
        return need
    }
    /** The last state holds pigs whose colour is only worked out, so a plan that ends well there is not proven. */
    private var guessed = false

    private fun state(v: PfView): PfState {
        val guess = typicalAmmo()
        // The cubes no known pig is there for belong to the hidden ones.
        val missing = missing(v)
        guessed = false
        val chained = v.tied.mapNotNullTo(HashSet()) { c -> known.getOrNull(c)?.getOrNull(taken[c])?.link?.takeIf { it != 0 } }
        val columns = known.indices.map { c ->
            val list = ArrayList<PfPig>()
            if (c in v.tied) return@map list
            for (i in taken[c] + pending.sumOf { it.from(c) } until known[c].size) {
                val s = known[c][i] ?: break
                if (s.link in chained) break
                if (s.color == null) {
                    val color = missing.maxByOrNull { it.value }?.takeIf { it.value > 0 }?.key ?: break
                    val ammo = s.ammo ?: minOf(guess, missing[color]!!)
                    missing[color] = missing[color]!! - ammo; guessed = true
                    list += PfPig(color, ammo, s.link)
                } else list += PfPig(s.color, s.ammo ?: guess, s.link)
            }
            list
        }
        val unseen = queue() - columns.sumOf { it.size }
        val slots = v.slots.mapIndexed { i, s -> s?.takeIf { !leaving(i, s) }?.let { PfPig(it.color ?: UNKNOWN, it.ammo ?: 10, it.link) } }.toMutableList()
        // An empty pig in a slot belongs to a neighbour with shots left, or it would be gone.
        for (i in slots.indices) if (slots[i]?.ammo == 0 && slots[i]!!.link == 0) {
            val by = (listOf(i - 1, i + 1, i - 2, i + 2)).filter { slots.getOrNull(it)?.let { p -> p.ammo > 0 } == true }.let { l -> l.firstOrNull { slots[it]!!.link == 0 } ?: l.firstOrNull() }
            if (by == null) slots[i] = slots[i]!!.copy(ammo = 1)
            else { val id = slots[by]!!.link.takeIf { it != 0 } ?: (TIED + by); slots[by] = slots[by]!!.copy(link = id); slots[i] = slots[i]!!.copy(link = id) }
        }
        // Chains on the belt are numbered apart from those in the slots, whose numbers are given out anew all the time.
        fun flying(link: Int) = if (link == 0) 0 else link + FLYING
        val flights = air.mapTo(ArrayList()) { PfFlight(it.color, it.ammo.coerceAtLeast(if (it.sure && !it.follows) 0 else 1), flying(it.link), it.pos.coerceAtMost(track.length - 1)) }
        for (p in pending) {
            var entry = entry(p, flights.minOfOrNull { it.pos })
            for ((pig, _, _) in p.pigs) { flights += PfFlight(pig.color, pig.ammo, flying(pig.link), entry); entry -= rules.linkSpacing }
        }
        val rest = IntArray(known.size) { c -> if (c in v.sliding) ticksIn(SLIDE_MS) / 2 else 0 }
        return PfState.of(cells, columns, slots, flights, blocks, hits, unseen.coerceAtLeast(0), rest, places)
    }

    private var helpedAt = -HELP_MS
    private fun help(v: PfView): PfMove {
        if (clearedAt != 0L && v.now - clearedAt >= HELP_AFTER_MS) clearedAt = v.now - HELP_AFTER_MS
        helpedAt = v.now; vainFrom = launches; barrenNews = -1; thoughtNews = -1
        return PfMove.Help
    }

    fun decide(raw: PfView): PfMove = choose(settled?.takeIf { it.now == raw.now } ?: raw).also { if (it is PfMove.Hold) holds.merge(it.why + if (planned) "+" else "?", 1, Int::plus) }

    private fun choose(v: PfView): PfMove {
        if (pending.size >= MAX_PENDING) return PfMove.Hold("checking launch")
        if (v.now - lastLaunch < gapMs + extraGap) return PfMove.Hold("spacing")
        val s = state(v)
        // Pigs that were already on the belt when this began join the model after a few pictures.
        if (launches == 0 && v.now - bornAt < BORN_MS && maxOf(v.belt ?: 0, v.riders?.size ?: 0) > onBelt) return PfMove.Hold("reading the belt")
        // The table names the colours a moment after the board has come up; a pig sent before that goes blind.
        if (launches == 0 && v.now - bornAt < BORN_MS && s.cells.count { it == PfTrack.BLOCK } > s.remaining) return PfMove.Hold("reading the picture")
        if (s.remaining == 0 && s.cells.none { it == PfTrack.BLOCK }) {
            // A last cube may be taken for the floor. With pigs left and no end in sight, the watchdog sends one.
            if (doneAt == 0L) doneAt = v.now
            if (v.now - doneAt < DONE_MS || v.columns.all { it.isEmpty() } && v.slots.all { it == null }) return PfMove.Hold("clearing")
        } else doneAt = 0L
        // Every pig is out; the ones on the belt finish the picture by themselves.
        if (onBelt > 0 && s.slots.all { it == null } && s.columns.indices.all { s.front(it) == null } && v.columns.all { it.isEmpty() } && v.sliding.isEmpty()) return PfMove.Hold("finishing")
        // Every pig has been round again and again, and nothing came of it.
        if (onBelt == 0 && launches - vainFrom >= VAIN * if (blocks == null) 2 else 4) return if (v.help > 0 && v.now - helpedAt > HELP_MS) help(v) else PfMove.Stuck
        // On a retry, nothing is lost by finding the whole way before the first pig goes.
        val planning = retry && launches == 0 && onBelt == 0 && thinker.busy && v.now - bornAt < BORN_MS + 2 * RETRY_MS
        if (planning) movedAt = v.now else wake(v)?.let { return it }
        blocked.values.removeAll { it <= v.now }
        for (c in taken.indices) if (bounces[c] >= 2 && bounceAt[c] != others(c)) { bounces[c] = 0; blocked.remove(PfAction.Column(c)) }
        lastState = s
        val off = abs(surprise) > maxOf(8, s.remaining / 12)
        adopt()
        // A plan is worth another look after every launch, landing or newly read pig: an unfinished one
        // may now reach further, and a finished one is checked against the screen and bettered.
        val news = launches * 31 + s.parked * 7 + onBelt + 1000 * known.sumOf { c -> c.count { it?.color != null } + c.count { it?.ammo != null } }
        val stale = news != thoughtNews && (!planned || v.now - thoughtAt > POLISH_MS) || !planned && v.now - thoughtAt > RETHINK_MS
        if (!thinker.busy && !barren(news) && (stale || off || plan.isEmpty())) {
            think(s, v.now, news, false)
            adopt()
        }
        if (retry && launches == 0 && onBelt == 0 && thinker.busy && v.now - bornAt < BORN_MS + 2 * RETRY_MS) return PfMove.Hold("planning the retry")
        // More pigs out than slots, going round and round, and nothing falls: they would do so for ever.
        val fewest = filled(); val crowded = !s.fast && s.parked + s.flights.size > SLOTS
        if (crowded) crowdedAt = v.now
        // A count that is off for a moment does not start the clock anew.
        if (clearedAt == 0L || fewest < clearedLeft || v.now - crowdedAt > STILL_MS) { clearedAt = v.now; clearedLeft = fewest }
        val vain = if (crowded) v.now - clearedAt else 0L
        // Room gained by a booster is for new pigs: the ones going round have shown that they hit nothing.
        if (more > 0 && vain >= HELP_AFTER_MS && !(s.flights.size >= s.places)) gamble(s, v)?.let { return go(s, it, v) }
        // With every place on the belt taken no waiting pig can make room for the ones about to land.
        if (v.help > 0 && v.now - helpedAt > HELP_MS && (vain > HELP_AFTER_MS || crowded && (s.flights.size >= s.places && rules.landing(s, ticksIn(JUGGLE_MS)) > SLOTS - s.parked ||
                rules.juggle(s, track.length, ticksIn(JUGGLE_MS) + 4).lost))) return help(v)
        if (vain > END_MS) return if (v.help > 0 && v.now - helpedAt > HELP_MS) help(v) else PfMove.Stuck
        makeRoom(s, v)?.let { return it }
        if (vain > GAMBLE_MS) { gamble(s, v)?.let { return go(s, it, v) }; return PfMove.Hold("looking for a way out") }
        if (progressAt == 0L || lowest() < progressLeft - 2) { progressAt = v.now; progressLeft = lowest() }
        // More than before: the old count was wrong, which is no progress either.
        else progressLeft = maxOf(progressLeft, lowest())
        // Waiting pigs that go round for next to nothing: a new one has to come.
        if (v.now - progressAt > IDLE_MS) reveal(s, v)?.let { progressAt = v.now; return go(s, it, v) }
        // The last pigs go round until they are empty, so all that counts is to have them on the belt.
        if (s.fast) best(s, v) { _, _, _ -> true }?.let { return go(s, it, v) }
        var why: String? = null
        while (plan.isNotEmpty()) {
            val (a, pig) = plan.first()
            if (a == PfAction.Wait) {
                if (waitBelow < 0) waitBelow = onBelt
                if (onBelt > 0 && onBelt >= waitBelow) { why = "belt busy"; break }
                plan.removeFirst(); waitBelow = -1
                continue
            }
            val real = rules.find(s, a, pig)
            // This pig has just been round for nothing.
            if (real is PfAction.Slot && isIdle(s, real)) { plan.removeFirst(); continue }
            if (real == null || real in blocked) { plan.clear(); if (onBelt == 0) barrenNews = news; break }
            val next = rules.launch(s, real, !daring)
            if (next == null || daring && rules.drain(next).lost) {
                if (onBelt > 0) why = "belt busy" else { plan.clear(); barrenNews = news }
                break
            }
            if (moving(s, real, v)) {
                // Two launches in a row can change places while the first one's pig is still sliding.
                val i = plan.indices.drop(1).takeWhile { plan[it].first != PfAction.Wait }.firstOrNull { plan[it].first != a }
                val other = i?.let { rules.find(s, plan[it].first, plan[it].second) }
                if (other != null && other !in blocked && rules.launch(s, other, !daring) != null && !moving(s, other, v) && ready(s, other)) {
                    val swapped = ArrayDeque(plan); swapped.addFirst(swapped.removeAt(i))
                    if (!planned || planner.replay(s, swapped, !daring).solved) { plan = swapped; plan.removeFirst(); return go(s, other, v) }
                }
                why = "queue moving"; break
            }
            if (!ready(s, real)) { why = "no free slot"; break }
            plan.removeFirst()
            return go(s, real, v)
        }
        // While a plan is missing or only covers the pigs in sight, a pig that hits enough need not wait for it.
        if (!planned && s.flights.size < s.places) {
            val now = rules.drain(s)
            best(s, v) { a, pigs, end ->
                val gain = now.remaining - end.remaining
                if (a is PfAction.Slot) gain >= if (s.places - s.flights.size > 1) 1 else 3
                // From the queue it must not cost a slot that is dear.
                else gain >= minOf(4, pigs.sumOf { it.ammo }) && end.parked <= maxOf(now.parked, 2)
            }?.let { a -> plan.indexOfFirst { it.first == a }.let { if (it >= 0) plan.removeAt(it) }; return go(s, a, v) }
        }
        // Nothing in sight helps, and the pigs on the belt will not change that: what comes next has to be
        // shown sooner or later, so not only after they are back. Three slots stay free for it.
        if (!planned && plan.isEmpty() && !thinker.busy && onBelt > 0 && s.flights.size < s.places)
            reveal(s, v)?.takeIf { a -> veiled((a as PfAction.Column).index) && rules.drain(rules.launch(s, a, true)!!).parked <= 2 }?.let { return go(s, it, v) }
        // Still nothing. Waiting pigs can be kept going round, so a few more may be out than there are slots.
        if (bold && !planned && plan.isEmpty() && !thinker.busy) over(s, v)?.let { return go(s, it, v) }
        if (why != null) return PfMove.Hold(why)
        // With the belt empty every moment counts: soon a good move now is better than the best one later.
        if (thinker.busy && (onBelt > 0 || v.now - askedAt < if (rescuing) RESCUE_MS + 500 else PATIENCE_MS)) return PfMove.Hold("thinking")
        if (onBelt > 0) return PfMove.Hold("belt busy")
        if (v.sliding.isNotEmpty()) return PfMove.Hold("queue moving")
        val options = options(s).filter { rules.find(s, it, null) != null && rules.group(s, it) != null && !moving(s, it, v) }
        val safe = options.mapNotNull { a -> rules.launch(s, a, true)?.let { a to rules.drain(it) } }
            .filter { (a, e) -> !e.lost && !(a is PfAction.Slot && isIdle(s, a)) }
        fun worth(x: Pair<PfAction, PfState>) = (s.remaining - x.second.remaining) * 2 - x.second.parked * 3 + if (x.first is PfAction.Column) 1 else 0
        // First a move that clears something and leaves room; a pig that only shows the next one costs a slot.
        val best = safe.filter { (_, e) -> e.remaining < s.remaining && e.parked <= SLOTS - 1 }.maxByOrNull(::worth)
        if (best != null) return if (ready(s, best.first)) go(s, best.first, v) else PfMove.Hold("no free slot")
        reveal(s, v)?.let { return go(s, it, v) }
        // Slots are nearly full. Search again, now also with pigs that need no slot because they run dry.
        if (rescuedAt != news) {
            rescuedAt = news
            think(s, v.now, news, true)
            return PfMove.Hold("looking for a way out")
        }
        val last = safe.filter { (a, e) -> e.remaining < s.remaining || a is PfAction.Column || a is PfAction.Slot }.maxByOrNull(::worth)
        // Every waiting pig has been round twice and more, and nothing came of it.
        if (last != null && launches - vainFrom < VAIN) return if (ready(s, last.first)) go(s, last.first, v) else PfMove.Hold("no free slot")
        if (blocked.isNotEmpty()) return PfMove.Hold("retrying a pig")
        // Another round costs a waiting pig nothing, so try that twice before calling it over.
        if (idle.isNotEmpty() && s.slots.any { it != null }) {
            if (retries++ < 2) { idle.clear(); return PfMove.Hold("trying waiting pigs again") }
        }
        // No pig is left to send. One the model lost sight of may still be going round.
        if (s.slots.all { it == null } && s.columns.indices.all { s.front(it) == null }) return PfMove.Hold("finishing")
        return if (v.help > 0 && v.now - helpedAt > HELP_MS) help(v) else PfMove.Stuck
    }

    /** A pig of this launch has not reached the front yet, or is not where it was thought to be. */
    private fun moving(s: PfState, a: PfAction, v: PfView) = rules.group(s, a).let { it == null || it.any {
        it in v.sliding || it < 0 && -1 - it in hazy || it >= 0 && (pending.any { p -> p.from(it) > 0 } || disputed[it] > 0 || v.columns.getOrNull(it).isNullOrEmpty())
    } }
    private fun ready(s: PfState, a: PfAction) = daring || roomFor(rules.group(s, a)!!, s)
    private fun hazy(a: PfAction) = a is PfAction.Slot && a.index in hazy
    private fun options(s: PfState) = (s.slots.indices.map { PfAction.Slot(it) } + s.columns.indices.map { PfAction.Column(it) }).filter { it !in blocked }

    /**
     * The queue pig to send when nothing in sight gets on. It shows the next one at once, which may
     * fit; one slot must stay free after it is back. A pig with a hidden one behind it goes first.
     */
    private fun reveal(s: PfState, v: PfView): PfAction? = options(s).filter { it is PfAction.Column && !moving(s, it, v) }.mapNotNull { a ->
        val end = rules.drain(rules.launch(s, a, true) ?: return@mapNotNull null)
        if (end.lost || end.parked >= SLOTS || !ready(s, a)) null else a to end
    }.minByOrNull { (a, e) ->
        val c = (a as PfAction.Column).index
        e.parked * 1000 + (if (veiled(c)) 0 else 500) + e.remaining.coerceAtMost(499)
    }?.first

    /**
     * A queue pig to send although not every pig out there then has a slot: it, or one close behind it, opens up
     * the picture. The others are kept going round until that is done, which is tried out first, with time to spare.
     */
    private fun over(s: PfState, v: PfView): PfAction? {
        val out = s.parked + s.flights.size
        if (out < 3 || out >= SLOTS + MOST + more || s.flights.size >= s.places) return null
        // The screen counts more pigs than the model knows of: then this is no time to be bold.
        if ((crowds.maxOfOrNull { it.second } ?: 0) > out) return null
        // Two laps show whether it opens anything; what goes round anyway does not count for it.
        val laps = track.length * 2; val margin = ticksIn(JUGGLE_MS) + 4
        val base = if (s.flights.isEmpty()) s.remaining else rules.juggle(s, laps, margin).let { if (it.lost) s.remaining else it.remaining }
        val open = options(s).filter { it is PfAction.Column && !moving(s, it, v) }
        var best: PfAction? = null; var most = Int.MIN_VALUE
        for (a in open) {
            val c = (a as PfAction.Column).index
            var t = s
            for (deep in 0 until DEEP) {
                val refs = rules.group(t, a) ?: break
                if (refs.any { r -> r >= 0 && known[r].getOrNull(taken[r] + t.used[r] + pending.sumOf { it.from(r) })?.let { it.color != null && it.ammo != null } != true }) break
                if (t.parked + t.flights.size + refs.count { it >= 0 } > SLOTS + MOST + more) break
                t = rules.launch(t, a, false) ?: break
                val end = rules.juggle(t, laps, margin)
                if (end.lost) break
                val gain = base - end.remaining; val left = end.parked + end.flights.size
                val worth = gain - 6 * left - 3 * deep
                if (gain >= 6 && (left <= SLOTS + 1 || gain >= 15) && worth > most) { most = worth; best = a }
                // The next one goes as soon as there is a place on the belt.
                t = rules.juggle(t, ticksIn(SLIDE_MS + LANDING_MS), margin)
                val by = t.ticks + track.length
                while (!t.lost && t.flights.size >= t.places && t.ticks < by) t = rules.juggle(t, 4, margin)
                if (t.lost || t.flights.size >= t.places || t.front(c) == null) break
            }
        }
        if (best != null) return best
        // Nothing known helps. One more pig from the queue shows another, and leaves the last places to the one that opens it all.
        if (out < SLOTS || out > SLOTS + 1 + more || s.remaining - base > 2) return null
        return open.filter { veiled((it as PfAction.Column).index) }.mapNotNull { a ->
            if (out + (rules.group(s, a) ?: return@mapNotNull null).count { it >= 0 } > SLOTS + MORE + more) return@mapNotNull null
            val end = rules.juggle(rules.launch(s, a, false) ?: return@mapNotNull null, laps, margin)
            if (end.lost) null else a to end.remaining * 10 + end.parked + end.flights.size
        }.minByOrNull { it.second }?.first
    }

    /**
     * The pigs out there hit nothing any more, and there are too many of them to stop. All that is left is to
     * bring out the queue as far as the belt has places: the column whose first, second or third pig clears
     * something, or else one that shows a new pig, as long as a place is left for that one.
     */
    private fun gamble(s: PfState, v: PfView): PfAction? {
        val room = SLOTS + LAST + more - s.parked - s.flights.size
        if (s.flights.size >= s.places || room <= 0) return null
        val laps = track.length * 2; val margin = ticksIn(JUGGLE_MS) + 4
        val base = rules.juggle(s, laps, margin).remaining
        return options(s).filter { it is PfAction.Column && !moving(s, it, v) }.mapNotNull { a ->
            val c = (a as PfAction.Column).index
            var t = s; var most = 0
            for (deep in 0 until room) {
                t = rules.launch(t, a, false) ?: break
                val end = rules.juggle(t, laps, margin)
                // Giving up is a loss as well, so a way that may end in one is only a little worse.
                most = maxOf(most, (base - end.remaining) * 10 - 15 * deep - if (end.lost) 40 else 0)
                t = rules.juggle(t, ticksIn(SLIDE_MS + LANDING_MS), margin)
                val by = t.ticks + track.length
                while (!t.lost && t.flights.size >= t.places && t.ticks < by) t = rules.juggle(t, 4, margin)
                if (t.lost || t.flights.size >= t.places || t.front(c) == null) break
            }
            if (most > 0) a to most else if (room > 1 && veiled(c)) a to 0 else null
        }.maxByOrNull { it.second }?.first
    }

    /** The pig behind the front one of column [c] has not been shown yet. */
    private fun veiled(c: Int) = known[c].getOrNull(taken[c] + 1)?.color == null && (known[c].size - taken[c] > 1 || !ended[c])

    /** The launch that clears most of those that can go right now, keep every pig a slot, and are [wanted]. */
    private fun best(s: PfState, v: PfView, wanted: (PfAction, List<PfFlight>, PfState) -> Boolean): PfAction? =
        options(s).filter { !(it is PfAction.Slot && isIdle(s, it)) }.mapNotNull { a ->
            val next = rules.launch(s, a, true) ?: return@mapNotNull null
            if (moving(s, a, v) || !roomFor(rules.group(s, a)!!, s)) return@mapNotNull null
            val end = rules.drain(next)
            if (end.lost || !wanted(a, next.flights.drop(s.flights.size), end)) null else a to end
        }.minByOrNull { (_, e) -> e.remaining * 10 + e.parked }?.first

    /**
     * The safety net below the rule that every pig has a slot in hand: should a wrong count or a
     * trusted plan still leave pigs about to land with no slot, a waiting pig goes round again.
     */
    private fun makeRoom(s: PfState, v: PfView): PfMove? {
        if (s.fast || s.parked + s.flights.size <= SLOTS || s.flights.size >= s.places) return null
        // A plan that counts on this frees the slot itself. Otherwise there must be time for a second and a third try.
        val margin = ticksIn(if (daring && plan.isNotEmpty() || !bold) MAKE_ROOM_MS else JUGGLE_MS)
        if (rules.landing(s, margin) <= SLOTS - s.parked) return null
        if (bold) { val again = rules.again(s) { it !in blocked && !hazy(it) } ?: rules.again(s) { !hazy(it) } ?: return null; plan.clear(); planned = false; return go(s, again, v) }
        val a = s.slots.indices.map { PfAction.Slot(it) }.filter { !hazy(it) && rules.launch(s, it, false) != null }.minByOrNull { rules.drain(rules.launch(s, it, false)!!).let { e -> e.remaining + if (e.lost) 10_000 else 0 } } ?: return null
        plan.clear(); planned = false
        return go(s, a, v)
    }

    /**
     * The watchdog. Nothing on the screen has moved for a while although pigs are waiting: the belief
     * is wrong somewhere, so it is dropped, and the best pig in plain view goes. Chains may be
     * misread too, and are left out of it.
     */
    private fun wake(v: PfView): PfMove? {
        if (v.now - movedAt < STILL_MS || exhausted) return null
        movedAt = v.now
        air.clear(); pending.clear(); crowds.clear(); blocked.keys.retainAll(::tied); idle.clear(); doubt = null
        plan.clear(); planned = false; daring = false; waitBelow = -1; barrenNews = -1; thoughtNews = -1; rescuedAt = -1
        for (c in known.indices) if (c !in v.sliding) v.columns.getOrNull(c)?.let { align(c, it, trim = true) }
        parkedBefore = parkedIn(v)
        val full = state(v.copy(tied = emptySet())) // a chain may be misread as well
        val s = PfState.of(full.cells, full.columns.map { l -> l.map { it.copy(link = 0) } }, full.slots.map { it?.copy(link = 0) }, emptyList(), full.blocks, full.hits, full.unseen, places = full.places)
        val a = options(s).filter { it !in nudged && !(it is PfAction.Column && moving(s, it, v)) }.mapNotNull { a -> rules.launch(s, a, true)?.let { a to rules.drain(it) } }
            .minByOrNull { (a, e) -> e.remaining * 10 + e.parked * 5 - if (a is PfAction.Column) 1 else 0 }?.first
        if (a == null) { exhausted = true; return null }
        nudged += a
        return go(s, a, v)
    }

    /** The queue pig to send when no safe move is left: the one that clears most on its way. */
    fun lastResort(): Int? = lastState?.let { s ->
        s.columns.indices.mapNotNull { c -> rules.launch(s, PfAction.Column(c), false)?.let { c to rules.drain(it) } }
            .maxByOrNull { (_, e) -> (s.remaining - e.remaining) - if (e.lost) 10_000 else 0 }?.first
    }

    private var lastState: PfState? = null
    private var launches = 0
    val launchesMade get() = launches
    private var thoughtNews = -1
    /** Launches made since the search under way was started. */
    private val since = ArrayList<Pair<PfAction, PfPig>>()
    private var barrenNews = -1
    /** When the search under way was started, whether it is the long one for a way out, and whether every pig in it is known. */
    private var askedAt = 0L
    private var rescuing = false
    private var sure = true
    private var rescuedAt = -1
    /** The plan in use may launch with every slot spoken for, trusting pigs to run dry. */
    private var daring = false
    /** When the screen last showed a pig on the belt, a cube going, or a pig leaving its place. */
    private var movedAt = 0L
    /** What the watchdog has tried since then. */
    private val nudged = HashSet<PfAction>()

    private fun barren(news: Int) = news == barrenNews

    private fun think(s: PfState, now: Long, news: Int, rescue: Boolean) {
        val first = replans++ == 0
        surprise = 0; thoughtAt = now; askedAt = now; since.clear(); rescuing = rescue; sure = !guessed
        // The first launch should not wait for the best plan; look again right after it.
        thoughtNews = if (first) -1 else news
        val old = if (planned) plan.toList() else null; val reserved = !daring
        thinker.start {
            val p = when {
                rescue -> planner.plan(s, 220, RESCUE_MS, allowRisk = true)
                first && retry -> planner.plan(s, 300, RETRY_MS, allowRisk = false)
                first -> planner.plan(s, 60, 250, allowRisk = false)
                else -> planner.plan(s, 160, 400, allowRisk = false)
            }
            // Never trade a finished plan that still holds for a slower one.
            old?.let { planner.replay(s, it, reserved) }?.takeIf { it.solved && (!p.solved || it.ticks <= p.ticks) } ?: p
        }
    }

    /** Takes over a finished search. Launches made meanwhile are fine as long as the new plan begins with them. */
    private fun adopt() {
        val p = thinker.take() ?: return
        // The answer is as new as this moment, however long the search took.
        thoughtAt = lastSeen; rescuing = false
        val steps = ArrayDeque(p.actions.mapIndexed { i, a -> a to p.pigs.getOrNull(i) })
        for ((a, pig) in since) {
            while (steps.firstOrNull()?.first == PfAction.Wait) steps.removeFirst()
            val (b, planned) = steps.removeFirstOrNull() ?: break
            if (if (a is PfAction.Slot) b !is PfAction.Slot || planned?.color != pig.color else a != b) { thoughtNews = -1; return }
        }
        plan = steps; planned = p.solved && sure; daring = !p.reserved; waitBelow = -1
        if (p.actions.isEmpty()) barrenNews = thoughtNews
    }

    /** This pig has been round for nothing and the picture is still the same. In a chain that goes for all with shots left. */
    private fun isIdle(s: PfState, a: PfAction.Slot): Boolean {
        val pig = s.slots[a.index] ?: return false
        return (if (pig.link == 0) listOf(pig) else s.slots.filterNotNull().filter { it.link == pig.link && it.ammo > 0 }).all { p -> idle[p.color]?.let { lowest() >= it } == true }
    }

    private fun go(s: PfState, a: PfAction, v: PfView): PfMove {
        val refs = rules.group(s, a)!!
        val seen = HashMap<Int, Int>()
        val pigs = refs.map { r ->
            if (r < 0) Triple(s.slots[-1 - r]!!, v.slots[-1 - r]?.ammo != null, -1)
            else { val k = seen.merge(r, 1, Int::plus)!! - 1; Triple(s.columns[r][k], known[r][taken[r] + k]?.ammo != null, r) }
        }
        parkedBefore -= refs.count { it < 0 }
        if (thinker.busy) since += a to pigs[0].first
        pending += Pending(a, v.now, refs.size, pigs, refs.drop(1).filter { it >= 0 }, ++lastId, refs.filter { it < 0 }.map { -1 - it }.toSet())
        lastLaunch = v.now; launches++
        return PfMove.Launch(a, refs.size, lastId)
    }

    internal companion object {
        const val UNKNOWN = 100; const val RETHINK_MS = 1000L; const val POLISH_MS = 700L; const val MAKE_ROOM_MS = 900L; const val JUGGLE_MS = 2200L; const val TIED_MS = 15_000L; const val STEADY_MS = 1500L; const val VAIN = 15; const val RETRY_MS = 4000L; const val BORN_MS = 1500L; const val DONE_MS = 8000L;
        /** Pigs that may be out beyond the five slots while waiting ones are kept going round. */
        const val MORE = 2
        /** The same for one that is known to open up the picture, and how many pigs of a column are looked at for it. */
        const val MOST = 3; const val DEEP = 4
        /** The same once nothing else is left; and for how long the pigs may go round for nothing before that, and before giving up. */
        const val LAST = 4; const val GAMBLE_MS = 20_000L; const val END_MS = 45_000L
        /** Off only to measure what it is worth. */
        @Volatile var bold = true
        /** Slots read emptier than they can be are not believed for this long. */
        const val BLINK_MS = 800L
        const val STILL_MS = 3000L; const val IDLE_MS = 6000L
        /** Help is asked for when nothing has fallen for this long, and not again before it had time to show. */
        const val HELP_AFTER_MS = 8_000L; const val HELP_MS = 4_000L
        const val RESCUE_MS = 2000L; const val PATIENCE_MS = 700L; const val MAX_PENDING = 5; const val SLOTS = 5
        const val LANDING_MS = 200L; const val SLIDE_MS = 300L; const val TAP_MS = 120L
        /** Pigs elsewhere, so that a forecast of the belt alone does not take it for the fast one. */
        const val SLOW = 9
        const val TIED = 8000; const val FLYING = 10_000
    }
}
