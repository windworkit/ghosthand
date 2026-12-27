package com.ghosthand.app.agent

import com.ghosthand.app.solver.PfAction
import com.ghosthand.app.solver.PfPig
import com.ghosthand.app.solver.PfRules
import com.ghosthand.app.solver.PfState
import com.ghosthand.app.solver.PfTrack
import com.ghosthand.app.solver.PixelFlowLevels
import com.ghosthand.app.solver.PfWeights
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Closed loop against a stand-in game with its own timing, seen only through screen-like views. */
class PixelFlowBrainTest {
    private class Result(val won: Boolean, val lost: Boolean, val stuck: Boolean, val seconds: Double, val launches: Int, val laps: Double)

    private fun play(seed: Int, lapMs: Long, hide: Int, readAmmo: Int, memory: PfMemory = PfMemory(), weights: PfWeights = PfWeights(), level: PixelFlowLevels.Level? = null, readHits: Int = 100): Result {
        val l = level ?: PixelFlowLevels.make(seed, 16, 4, 4)
        val cols = l.columns.size
        val rules = PfRules(l.track)
        var s = PfState.of(l.cells, l.columns, List(5) { null }, emptyList(), l.blocks, l.hits)
        val brain = PixelFlowBrain(l.track, memory.columns("$seed", cols), weights = weights, blocks = l.blocks.takeIf { readHits >= 0 })
        var now = 1000L; var ticksDone = 0L; var launches = 0
        /** Pigs seen to leave are confirmed a moment after their tap. */
        val tapped = ArrayList<Pair<Int, Long>>()
        val r = kotlin.random.Random(seed)
        fun end(won: Boolean = false, lost: Boolean = false, stuck: Boolean = false) =
            Result(won, lost, stuck, now / 1000.0, launches, now.toDouble() / lapMs)
        while (now < 150_000) {
            now += 130
            val due = (now - 1000) * l.track.length / lapMs
            s = rules.advance(s, (due - ticksDone).toInt()); ticksDone = due
            if (s.lost) return end(lost = true)
            if (s.won) return end(won = true)
            tapped.filter { now - it.second >= 200 }.forEach { brain.confirmed(it.first); tapped -= it }
            // Three rows show; every [hide]-th pig is a "?" until it reaches the front.
            val columns = l.columns.indices.map { c ->
                l.columns[c].drop(s.used[c]).take(3).mapIndexed { row, p ->
                    if (row > 0 && hide > 0 && ((s.used[c] + row) * 7 + c) % hide == 0) PfSight(null, null)
                    else PfSight(p.color, p.ammo.takeIf { row == 0 || r.nextInt(100) < readAmmo })
                }
            }
            val view = PfView(s.cells.copyOf(), columns, s.slots.map { p -> p?.let { PfSight(it.color, it.ammo) } }, now,
                hits = if (readHits < 0) PfState.NO_HITS else IntArray(s.hits.size) { if (r.nextInt(100) < readHits) s.hits[it] else 0 })
            brain.see(view)
            when (val m = brain.decide(view)) {
                is PfMove.Launch -> {
                    val n = rules.launch(s, m.action, false)
                    if (n == null) brain.rejected(now, m.id) else { s = n; tapped += m.id to now; launches++ }
                }
                PfMove.Stuck, PfMove.Help -> {
                    println("PF stuck seed $seed lap $lapMs at ${now / 1000}s left=${s.remaining} real belt=${s.flights.size} slots=${s.slots.map { it?.let { p -> "${p.color}:${p.ammo}" } }} fronts=${(0..3).map { c -> s.front(c)?.let { "${it.color}:${it.ammo}" } }} ${brain.trace()}")
                    return end(stuck = true)
                }
                is PfMove.Hold -> Unit
            }
        }
        return end()
    }

    private fun batch(name: String, seeds: IntRange, need: Double, run: (Int) -> Result) {
        val all = seeds.toList().parallelStream().map(run).toList()
        println("PF brain $name: won ${all.count { it.won }}/${all.size} lost ${all.count { it.lost }} stuck ${all.count { it.stuck }} " +
            "avg ${"%.0f".format(all.filter { it.won }.map { it.seconds }.average())}s = ${"%.1f".format(all.map { it.laps }.average())} laps, launches ${all.map { it.launches }.average().toInt()}")
        assertEquals("$name overflowed the slots", 0, all.count { it.lost })
        assertTrue("$name won too few", all.count { it.won } >= all.size * need)
    }

    /** Compares scoring weights; run on demand with PF_TUNE=1. */
    @Test fun tune() {
        org.junit.Assume.assumeTrue(System.getenv("PF_TUNE") != null)
        val sets = mapOf(
            "careful" to PfWeights(held = listOf(.0, .16, .64, 1.44, 2.56, 4.0)),
            "loose" to PfWeights(held = listOf(.0, .05, .2, .6, 1.6, 3.5)),
        )
        for ((name, w) in sets) {
            val all = (101..140).toList().parallelStream().map { play(it, 5000L + it % 3 * 2500, if (it % 2 == 0) 3 else 0, 100, weights = w) }.toList()
            println("PF tune $name: won ${all.count { it.won }}/${all.size} lost ${all.count { it.lost }} stuck ${all.count { it.stuck }} avg ${"%.1f".format(all.filter { it.won }.map { it.seconds }.average())}s worst ${"%.0f".format(all.maxOf { it.seconds })}s")
        }
    }

    /** Winnable levels with buried colours. A first try sees three rows; a retry remembers the queue. */
    private fun hard(name: String, seeds: IntRange, colors: Int, cols: Int, mix: Int, need: Double, needLater: Double) {
        // All of them take minutes: PF_HARD=1.
        val some = if (System.getenv("PF_HARD") != null) seeds.toList() else seeds.take(5)
        val levels = some.parallelStream().map { it to PixelFlowLevels.hard(it, 18, colors, cols, mix) }.toList().filter { it.second != null }
        val played = levels.parallelStream().map { (seed, l) ->
            val memory = PfMemory()
            val tries = ArrayList<Result>()
            while (tries.size < 3 && tries.none { it.won }) tries += play(seed, 7000, 0, 100, memory, level = l)
            seed to tries
        }.toList()
        val first = played.count { it.second[0].won }; val later = played.count { (_, t) -> t.any { it.won } }
        println("PF hard $name: ${levels.size}/${some.size} winnable, first try $first, within 3 tries $later, overflowed ${played.sumOf { (_, t) -> t.count { it.lost } }}, " +
            "avg ${"%.0f".format(played.filter { it.second[0].won }.map { it.second[0].seconds }.average())}s, lost seeds ${played.filter { !it.second[0].won }.map { it.first }}")
        assertTrue("$name first tries $first/${levels.size}", first >= levels.size * need)
        assertTrue("$name within three tries $later/${levels.size}", later >= levels.size * needLater)
    }
    /** First tries on the tightest levels under different caution; run on demand with PF_TUNE=1. */
    @Test fun tuneCaution() {
        org.junit.Assume.assumeTrue(System.getenv("PF_TUNE") != null)
        val levels = (listOf(21, 1, 5, 9, 13).map { it to PixelFlowLevels.hard(it, 18, 6, 4, 30)!! } + listOf(54, 33, 40).map { it to PixelFlowLevels.hard(it, 18, 8, 4, 40)!! })
        val sets = mapOf(
            "loose" to PfWeights(held = listOf(.0, .05, .2, .6, 1.6, 3.5)),
            "between" to PfWeights(held = listOf(.0, .1, .4, 1.0, 2.2, 4.0)),
            "careful" to PfWeights(held = listOf(.0, .16, .64, 1.44, 2.56, 4.0)),
            "late" to PfWeights(held = listOf(.0, .05, .2, .9, 3.0, 8.0)),
        )
        for ((name, w) in sets) {
            val all = levels.parallelStream().map { (seed, l) -> seed to play(seed, 7000, 0, 100, weights = w, level = l) }.toList()
            println("PF caution $name: won ${all.count { it.second.won }}/${all.size} avg ${"%.0f".format(all.filter { it.second.won }.map { it.second.seconds }.average())}s lost ${all.filter { !it.second.won }.map { it.first }}")
        }
    }

    /** The colours that open this picture lie so deep that five pigs out at a time never reach them. */
    @Test fun deepColorsAreDugOut() = hard("deep colours", 21..21, 6, 4, 30, .0, 1.0)

    @Test fun hardSixColors() = hard("6 colours, 4 columns", 1..24, 6, 4, 30, .9, 1.0)
    @Test fun hardEightColors() = hard("8 colours, 4 columns", 31..54, 8, 4, 40, .9, 1.0)
    @Test fun hardThreeColumns() = hard("7 colours, 3 columns", 61..84, 7, 3, 40, .9, 1.0)

    @Test fun plainLevels() = batch("plain", 1..16, 1.0) { play(it, 7000, 0, 100) }
    @Test fun slowerAndFasterBelts() = batch("timing", 1..16, 1.0) { play(it, if (it % 2 == 0) 5000 else 10500, 0, 100) }
    @Test fun hiddenPigsAndUnreadNumbers() = batch("hidden", 1..16, .85) { play(it, 6500, 3, 40) }

    /** Numbered blocks that take several hits. [read] is how often a number can be read, -1 for a player that knows nothing of them. */
    private fun blocky(seed: Int, read: Int) = play(seed, 5000, 0, 100, level = PixelFlowLevels.make(seed, 18, 5, 4, hard = 14), readHits = read)
    @Test fun hardBlocks() = batch("hard blocks", 201..216, 1.0) { blocky(it, 100) }
    @Test fun hardBlocksOftenUnread() = batch("hard blocks often unread", 201..216, .9) { blocky(it, 40) }
    @Test fun hardBlocksUnknown() = batch("hard blocks unknown to the player", 201..206, .0) { blocky(it, -1) }

    private val track = PfTrack(8, 8)
    private val picture = ByteArray(64) { (it % 2).toByte() }
    private fun column(vararg p: Pair<Int, Int?>) = p.map { PfSight(it.first, it.second) }

    /** A pig sent with an unread number runs out sooner than guessed. Once it is gone from the belt it may not hold anything up. */
    @Test fun emptyPigsLeaveTheCountAtOnce() {
        val brain = PixelFlowBrain(track, PfMemory().columns("ghost", 2))
        val queue = listOf(column(0 to null, 0 to 20, 1 to 20), column(1 to 20, 1 to 20, 0 to 20))
        var now = 1000L; var sent = 0
        fun view(riders: List<PfRiderAt>) = PfView(picture, queue, List(5) { null }, now, riders.size, now, riders = riders, beltSeen = BooleanArray(track.length) { true })
        // Two pigs go out, then both have vanished in the middle of their lap.
        while (sent < 2) {
            now += 100; assertTrue("never launched", now < 8000)
            val v = view(emptyList()); brain.see(v)
            (brain.decide(v) as? PfMove.Launch)?.let { brain.confirmed(it.id); sent++ }
        }
        repeat(8) { i -> now += 100; brain.see(view(listOf(PfRiderAt(5 + i, 0), PfRiderAt(2 + i, 1)))) }
        assertEquals(2, brain.onBelt)
        repeat(2) { now += 100; brain.see(view(emptyList())) }
        assertEquals("ghosts on the belt: ${brain.trace()}", 0, brain.onBelt)
    }

    /** As seen on level 9: the player still counts on pigs in a column that is long empty, and every tap there is refused. */
    @Test fun anEmptyColumnIsNotTappedForever() {
        val columns = PfMemory().columns("stale", 3)
        columns[0] += PfSight(0, 20); columns[0] += PfSight(1, 20)
        val brain = PixelFlowBrain(track, columns)
        val queue = listOf(emptyList(), listOf(PfSight(1, 20), PfSight(0, 20), PfSight(null, null)), listOf(PfSight(0, 10), PfSight(null, null)))
        val slots = listOf(PfSight(0, 3), PfSight(1, 1), null, null, null)
        var now = 1000L; var useless = 0
        while (true) {
            now += 150
            assertTrue("still nothing sent, ${brain.trace()}", now < 6000)
            val v = PfView(picture, queue, slots, now, 0, now, riders = emptyList(), beltSeen = BooleanArray(track.length) { true })
            brain.see(v)
            val m = brain.decide(v) as? PfMove.Launch ?: continue
            if (m.action != PfAction.Column(0)) break
            useless++; brain.rejected(now, m.id)
        }
        assertTrue("tapped the empty column $useless times", useless <= 1)
    }

    /** As seen on level 11: hidden pigs were counted in columns that stand empty, so a finished-looking queue was never planned for. */
    @Test fun hiddenPigsThatAreNotThereAreForgotten() {
        val columns = PfMemory().columns("ghost queue", 4)
        columns[0] += PfSight(0, 20); columns[0] += PfSight(null, null)
        columns[1] += PfSight(null, null)
        columns[2] += PfSight(null, null); columns[2] += PfSight(null, null)
        columns[3] += PfSight(1, null)
        val brain = PixelFlowBrain(track, columns)
        val queue = listOf(listOf(PfSight(0, 20), PfSight(null, null)), emptyList(), emptyList(), emptyList())
        var now = 1000L
        while (true) {
            now += 150
            assertTrue("still nothing sent, ${brain.trace()}", now < 3000)
            val v = PfView(picture, queue, listOf(PfSight(1, 5), PfSight(2, 11), null, null, null), now, 0, now, riders = emptyList(), beltSeen = BooleanArray(track.length) { true })
            brain.see(v)
            val m = brain.decide(v) as? PfMove.Launch ?: continue
            assertTrue("tapped an empty column", m.action !in (1..3).map { PfAction.Column(it) })
            repeat(4) { now += 150; brain.see(v.copy(now = now, beltAt = now)) }
            break
        }
        for (c in 1..3) assertEquals("column $c", columns[c].size, brain.taken(c))
    }

    /** Answers only after [ms] of game time. */
    private class SlowThinker(val ms: Long, val now: () -> Long) : PfThinker {
        private var done: com.ghosthand.app.solver.PfPlan? = null; private var ready = 0L
        override val busy get() = done != null
        override fun start(job: () -> com.ghosthand.app.solver.PfPlan) { done = job(); ready = now() + ms }
        override fun take() = if (now() >= ready) done.also { done = null } else null
    }

    /**
     * As seen on level 11: nothing in the slots or in front can hit, the belt is empty and three slots
     * are taken. The front pig hides the one that is needed, so it has to go, however slow the planning is.
     */
    @Test fun aHiddenPigIsFetchedWhenNothingElseFits() {
        for (ms in listOf(0L, 400L, 1300L)) {
            var now = 1000L
            val brain = PixelFlowBrain(track, PfMemory().columns("dead", 1), thinker = SlowThinker(ms) { now })
            val slots = listOf(PfSight(2, 11), PfSight(1, 5), PfSight(1, 8), null, null)
            val queue = listOf(listOf(PfSight(0, 20), PfSight(null, null)))
            while (true) {
                now += 150
                assertTrue("planning in $ms ms: nothing sent, ${brain.trace()} ${brain.holds}", now < 4000)
                val v = PfView(ByteArray(64) { if (it % 9 == 0) 4 else 3 }, queue, slots, now, 0, now, riders = emptyList(), beltSeen = BooleanArray(track.length) { true })
                brain.see(v)
                val m = brain.decide(v) as? PfMove.Launch ?: continue
                assertEquals(PfAction.Column(0), m.action); break
            }
        }
    }

    /** Whatever is wrong in its head, a player whose belt stands empty sends a pig that is in plain view. */
    @Test fun nothingMovingWakesThePlayer() {
        val brain = PixelFlowBrain(track, PfMemory().columns("chain", 2))
        // Two fronts that seem chained to pigs which are not ready.
        val queue = listOf(listOf(PfSight(0, 20, 7), PfSight(1, 20), PfSight(0, 20, 8)), listOf(PfSight(1, 20, 8), PfSight(0, 20), PfSight(1, 20, 7)))
        var now = 1000L; var sent = false
        while (!sent) {
            now += 150
            assertTrue("still nothing sent, ${brain.trace()}", now < 7000)
            val v = PfView(picture, queue, List(5) { null }, now, 0, now, riders = emptyList(), beltSeen = BooleanArray(track.length) { true })
            brain.see(v); sent = brain.decide(v) is PfMove.Launch
        }
    }

    /** As seen on level 22: a pig chained to one out of sight wobbles when tapped, as if it left, and stands there again. */
    @Test fun aWobblingPigIsLeftAlone() {
        val brain = PixelFlowBrain(track, PfMemory().columns("wobble", 2))
        val queue = listOf(listOf(PfSight(0, 20), PfSight(1, 20)), listOf(PfSight(1, 20), PfSight(0, 20)))
        var now = 1000L; val taps = IntArray(2); var tapped = -1; var until = 0L
        while (now < 14_000) {
            now += 50
            val v = PfView(picture, if (now < until) queue.mapIndexed { c, q -> if (c == tapped) q.drop(1) else q } else queue, List(5) { null }, now, 0, now, riders = emptyList(), beltSeen = BooleanArray(track.length) { true })
            brain.see(v)
            if (now < until) continue
            val m = brain.decide(v) as? PfMove.Launch ?: continue
            tapped = (m.action as PfAction.Column).index; taps[tapped]++
            brain.confirmed(m.id); until = now + 400
        }
        println("PF wobble taps ${taps.toList()}")
        // The same with a pig of its own kind behind it, where the queue looks right either way.
        val same = PixelFlowBrain(track, PfMemory().columns("wobble2", 1)); var n = 0; now = 1000L
        while (now < 14_000) {
            now += 50
            val v = PfView(picture, listOf(listOf(PfSight(0, 20), PfSight(0, 20), PfSight(null, null))), List(5) { null }, now, 0, now, riders = emptyList(), beltSeen = BooleanArray(track.length) { true })
            same.see(v); (same.decide(v) as? PfMove.Launch)?.let { n++; same.confirmed(it.id) }
        }
        println("PF wobble same colour $n")
        assertTrue("$n taps", n <= 5)
        assertTrue("${taps.toList()}", taps[0] in 1..4 && taps[1] in 1..4)
    }

    /** Five parked pigs with nothing to shoot at: they are tried, and then the attempt ends instead of going round for ever. */
    @Test fun aDeadPositionEnds() {
        val brain = PixelFlowBrain(track, PfMemory().columns("dead", 1))
        val slots = arrayOfNulls<PfSight>(5).also { it.fill(PfSight(5, 10)) }; val belt = ArrayList<Long>()
        var now = 1000L; var stuck = 0L
        while (now < 120_000 && stuck < 20_000) {
            now += 50
            while (belt.isNotEmpty() && now - belt[0] > 5000) { belt.removeAt(0); slots[slots.indexOfFirst { it == null }] = PfSight(5, 10) }
            val riders = belt.map { PfRiderAt(((now - it) * track.length / 5000).toInt().coerceAtMost(track.length - 1), 5, 10) }
            val v = PfView(picture, listOf(emptyList()), slots.toList(), now, belt.size, now, riders = riders, beltSeen = BooleanArray(track.length) { true })
            brain.see(v)
            when (val m = brain.decide(v)) {
                is PfMove.Launch -> { stuck = 0; slots[(m.action as PfAction.Slot).index] = null; belt += now; brain.confirmed(m.id) }
                is PfMove.Hold -> stuck = 0
                PfMove.Stuck, PfMove.Help -> stuck += 50
            }
        }
        println("PF dead position given up at $now")
        assertTrue("still going round after ${now / 1000} s, ${brain.trace()}", stuck >= 20_000)
    }

    /** Level 22 again, now with the chain recognised: the pig is not sent at all, not even to see what is behind it. */
    @Test fun aTiedPigIsNotSent() {
        val brain = PixelFlowBrain(track, PfMemory().columns("tied", 2))
        val queue = listOf(listOf(PfSight(0, 20), PfSight(1, 20)), listOf(PfSight(5, 20), PfSight(0, 20)))
        var now = 1000L
        while (now < 9000) {
            now += 50
            val v = PfView(picture, queue, List(5) { null }, now, 0, now, riders = emptyList(), beltSeen = BooleanArray(track.length) { true }, tied = setOf(0))
            brain.see(v)
            val m = brain.decide(v) as? PfMove.Launch ?: continue
            org.junit.Assert.assertEquals(PfAction.Column(1), m.action); return
        }
        org.junit.Assert.fail("nothing sent")
    }

    @Test fun retriesUseWhatEarlierAttemptsShowed() {
        val memory = PfMemory()
        val first = play(5, 6500, 2, 40, memory)
        val second = play(5, 6500, 2, 40, memory)
        println("PF brain retry: ${first.won} ${first.seconds}s then ${second.won} ${second.seconds}s")
        assertTrue(second.won)
    }

    /** A planner whose answers take game time to arrive, as on the phone. */
    private class LateThinker(val now: () -> Long, val takes: Long) : PfThinker {
        private var done: com.ghosthand.app.solver.PfPlan? = null; private var ready = 0L
        override val busy get() = done != null
        override fun start(job: () -> com.ghosthand.app.solver.PfPlan) { done = job(); ready = now() + takes }
        override fun take() = if (now() >= ready) done.also { done = null } else null
    }

    /** What the real level 9 showed: rows that are not there while a column runs out, then the truth, for good. */
    @Test fun queueBeliefFollowsTheScreen() {
        val track = com.ghosthand.app.solver.PfTrack(8, 8)
        val cells = ByteArray(64) { 5 }
        val brain = PixelFlowBrain(track, PfMemory().columns("x", 2))
        var now = 1000L
        fun show(a: List<PfSight>, frames: Int = 1): PfView {
            var v: PfView? = null
            repeat(frames) { now += 130; v = PfView(cells, listOf(a, listOf(PfSight(4, 20), PfSight(null, null))), List(5) { null }, now); brain.see(v!!) }
            return v!!
        }
        val v = show(listOf(PfSight(5, 10), PfSight(0, null), PfSight(0, null)), 3)
        show(listOf(PfSight(5, 10)), 8)
        println("PF belief with one pig on screen: ${brain.trace()}")
        assertTrue("ghosts behind the front pig: ${brain.trace()}", "known=[[5:10], [4:20, null:null]]" in brain.trace())
        assertTrue(v.columns[0].size == 3)
        show(emptyList(), 8)
        assertTrue("ghosts in an empty column: ${brain.trace()}", "known=[[], " in brain.trace())
        // The picture comes back after an effect hid it: so does the belief.
        show(listOf(PfSight(5, 10), PfSight(2, 20)), 2)
        assertTrue(brain.trace(), "known=[[5:10, 2:20], " in brain.trace())
    }

    /**
     * The real level 9 at 22:22: column 1 empty but believed to hold two pigs, slots 6:3 and 5:1, belt empty,
     * plans arriving 1.2 s after they were asked for. The player stood still for four minutes.
     */
    @Test fun neverStandsStillOverAGhost() {
        val track = com.ghosthand.app.solver.PfTrack(10, 10)
        // The parked colours are walled in. The ghost's colour 0 lies open almost everywhere, colour 4 in one place.
        val cells = ByteArray(100) { i -> val x = i % 10; val y = i / 10; if (x in 3..6 && y in 3..6) (if (y < 5) 6 else 5) else if (y > 6 && x < 5) 4 else 0 }
        var now = 1000L
        val memory = PfMemory().columns("x", 3)
        val brain = PixelFlowBrain(track, memory, thinker = LateThinker({ now }, 1200))
        val slots = listOf(PfSight(6, 3), PfSight(5, 1), null, null, null)
        fun view(first: List<PfSight>) = PfView(cells, listOf(first, listOf(PfSight(4, 20), PfSight(0, 20), PfSight(null, null)), listOf(PfSight(2, 10), PfSight(null, null))), slots, now)
        repeat(3) { now += 400; brain.see(view(listOf(PfSight(0, null), PfSight(0, null)))) }
        val from = now; var ghosts = 0; var sent = 0L
        while (now - from < 20_000 && sent == 0L) {
            now += 400
            val v = view(emptyList()); brain.see(v)
            val m = brain.decide(v)
            // The table finds no pig there and says so, as it did in the log ("pig moved").
            if (m is PfMove.Launch) { if (m.action == PfAction.Column(0)) { ghosts++; brain.rejected(now, m.id) } else sent = now - from }
        }
        println("PF ghost column: first real pig after $sent ms, taps on the ghost $ghosts, ${brain.holds}")
        assertEquals("taps on a column that is empty", 0, ghosts)
        assertTrue("no pig sent for 3 s", sent in 1..3000)
    }

    /** The real level 11: the plan keeps opening with a parked pig that is known to hit nothing. */
    @Test fun neverThinksForeverAboutAnIdlePig() {
        val bad = ArrayList<String>()
        for (takes in listOf(300L, 1200L, 2500L)) {
            val track = com.ghosthand.app.solver.PfTrack(10, 10)
            // Green 1 is walled in by 3; the only open cubes of the front pig's colour 4 are few.
            val cells = ByteArray(100) { i -> val x = i % 10; val y = i / 10; if (x in 3..6 && y in 3..6) 1 else if (y == 9 && x < 2) 4 else 3 }
            val columns = listOf(listOf(PfPig(4, 20), PfPig(3, 20), PfPig(3, 20), PfPig(3, 20), PfPig(3, 20)))
            val rules = PfRules(track)
            var s = PfState.of(cells, columns, listOf(PfPig(1, 8), PfPig(1, 5), null, null, null), emptyList())
            var now = 1000L; var ticks = 0L; var tapAt = 0L; var good = now; var worst = 0L; var left = s.remaining
            val brain = PixelFlowBrain(track, PfMemory().columns("x", 1), thinker = LateThinker({ now }, takes))
            while (now < 60_000 && !s.won && !s.lost && s.front(0) != null) {
                now += 400
                val due = (now - 1000) * track.length / 5050
                s = rules.advance(s, (due - ticks).toInt()); ticks = due
                if (tapAt > 0 && now - tapAt >= 200) { brain.confirmed(); tapAt = 0 }
                val v = PfView(s.cells.copyOf(), listOf(columns[0].drop(s.used[0]).take(3).mapIndexed { r, p -> if (r == 0) PfSight(p.color, p.ammo) else PfSight(null, null) }),
                    s.slots.map { p -> p?.let { PfSight(it.color, it.ammo) } }, now, sliding = if (tapAt > 0) setOf(0) else emptySet())
                brain.see(v)
                if (s.remaining < left) { left = s.remaining; good = now }
                val m = brain.decide(v)
                if (m is PfMove.Launch) { val n = rules.launch(s, m.action, false); if (n == null) brain.rejected(now) else { if (m.action is PfAction.Column) good = now; s = n; tapAt = now } }
                worst = maxOf(worst, now - good)
            }
            println("PF idle parked pigs, plans after $takes ms: longest time without a hit or a new pig $worst ms, left ${s.remaining}, lost=${s.lost}, ${brain.holds}")
            if (s.lost || worst > 4000) bad += "$worst ms without progress, lost=${s.lost}"
        }
        assertTrue("$bad", bad.isEmpty())
    }

    /** The real level 11 after a restart: no pig in sight can hit anything, but a "?" waits behind the front one. */
    @Test fun showsTheHiddenPigWhenNothingElseHelps() {
        val bad = ArrayList<String>()
        for (takes in listOf(300L, 1200L, 2500L)) {
            val track = com.ghosthand.app.solver.PfTrack(10, 10)
            // Red 3 covers everything; the pigs for it are still hidden.
            val cells = ByteArray(100) { i -> val x = i % 10; val y = i / 10; if (x in 3..6 && y in 3..6) (if (y < 5) 1 else 0) else 3 }
            val columns = listOf(listOf(PfPig(0, 20), PfPig(3, 84)))
            val rules = PfRules(track)
            var s = PfState.of(cells, columns, listOf(PfPig(2, 11), PfPig(1, 5), PfPig(1, 8), null, null), emptyList())
            var now = 1000L; var ticks = 0L; var tapAt = 0L; var first = 0L
            val brain = PixelFlowBrain(track, PfMemory().columns("x", 1), thinker = LateThinker({ now }, takes))
            while (now < 40_000 && s.remaining > 0 && !s.lost) {
                now += 400
                val due = (now - 1000) * track.length / 5050
                s = rules.advance(s, (due - ticks).toInt()); ticks = due
                if (tapAt > 0 && now - tapAt >= 200) { brain.confirmed(); tapAt = 0 }
                val v = PfView(s.cells.copyOf(), listOf(columns[0].drop(s.used[0]).mapIndexed { r, p -> if (r == 0) PfSight(p.color, p.ammo) else PfSight(null, null) }),
                    s.slots.map { p -> p?.let { PfSight(it.color, it.ammo) } }, now, sliding = if (tapAt > 0) setOf(0) else emptySet())
                brain.see(v)
                val m = brain.decide(v)
                if (m is PfMove.Launch) { val n = rules.launch(s, m.action, false); if (n == null) brain.rejected(now) else { if (m.action is PfAction.Column && first == 0L) first = now - 1000; s = n; tapAt = now } }
            }
            println("PF hidden pig, plans after $takes ms: front pig sent after $first ms, left ${s.remaining} at ${now / 1000}s, lost=${s.lost}, ${brain.holds}")
            if (s.lost || first !in 1..4000 || s.remaining > 0) bad += "plans after $takes ms: front pig after $first ms, left ${s.remaining}, lost=${s.lost}"
        }
        assertTrue("$bad", bad.isEmpty())
    }

    /** The real level 11, 22:40: a parked pig hits one cube a lap, round after round, while the pig at the front could clear a row. */
    /**
     * Level 104: two pigs whose cubes are behind something the player does not see went round for minutes. Each time
     * one came home a few cubes too many were read for a moment.
     */
    @Test fun aFlickerIsNoProgress() {
        val track = com.ghosthand.app.solver.PfTrack(12, 12)
        fun at(x: Int, y: Int) = y * 12 + x
        // Colours 4 and 1 lie open for all the player knows, but nothing hits them. Colour 3 is inside colour 0.
        val world = ByteArray(144) { i -> val x = i % 12; val y = i / 12; if (x == 11 && y in 3..8 || y == 0 && x in 3..8) -2 else if (x in 3..8 && y in 3..8) { if (x in 5..6 && y in 5..6) 3 else 0 } else -1 }
        val columns = listOf(listOf(PfPig(3, 20), PfPig(0, 40)), listOf(PfPig(3, 20), PfPig(0, 40)))
        val rules = PfRules(track)
        var s = PfState.of(world, columns, listOf(PfPig(4, 12), PfPig(1, 9), null, null, null), emptyList())
        var now = 1000L; var ticks = 0L; var tapAt = 0L; var good = now; var worst = 0L; var homeAt = -9999L; var parked = 2; var homes = 0
        // With so much of the queue hidden there the planner knew nothing better than to wait.
        val clueless = object : PfThinker {
            private var at = -1L
            override val busy get() = at >= 0
            override fun start(job: () -> com.ghosthand.app.solver.PfPlan) { at = now }
            override fun take() = if (at >= 0 && now - at >= 400) com.ghosthand.app.solver.PfPlan(emptyList(), false, true, 0, s.remaining).also { at = -1 } else null
        }
        val brain = PixelFlowBrain(track, PfMemory().columns("x", 2), thinker = clueless)
        while (now < 60_000 && s.remaining > 0 && !s.lost && s.front(0) != null && s.front(1) != null) {
            now += 200
            val due = (now - 1000) * track.length / 5050
            s = rules.advance(s, (due - ticks).toInt()); ticks = due
            if (s.parked > parked) { homeAt = now; homes++ }
            parked = s.parked
            if (tapAt > 0 && now - tapAt >= 200) { brain.confirmed(); tapAt = 0 }
            val seen = s.cells.copyOf()
            for (y in 3..8) if (seen[at(11, y)].toInt() == -2) seen[at(11, y)] = 4
            for (x in 3..8) if (seen[at(x, 0)].toInt() == -2) seen[at(x, 0)] = 1
            if (now - homeAt < 500) for (x in 0..1 + homes * 7 % 5) seen[at(x, 11)] = 0
            val v = PfView(seen, columns.indices.map { c -> columns[c].drop(s.used[c]).mapIndexed { r, p -> if (r == 0) PfSight(p.color, p.ammo) else PfSight(null, null) } },
                s.slots.map { p -> p?.let { PfSight(it.color, it.ammo) } }, now, sliding = if (tapAt > 0) setOf(0, 1) else emptySet())
            brain.see(v)
            val m = brain.decide(v)
            if (m is PfMove.Launch) {
                val n = rules.launch(s, m.action, false)
                if (n == null) brain.rejected(now) else { if (m.action is PfAction.Column) good = now; s = n; parked = s.parked; tapAt = now }
            }
            worst = maxOf(worst, now - good)
        }
        println("PF flicker: longest time without a new pig $worst ms, left ${s.remaining} at ${now / 1000}s, lost=${s.lost}, ${brain.holds}")
        assertTrue("overflowed", !s.lost)
        assertTrue("$worst ms without a new pig", worst <= 13_000)
    }

    @Test fun oneHitALapIsNoProgress() {
        val track = com.ghosthand.app.solver.PfTrack(10, 10)
        // Colour 4 stands in a shaft that is open only at the top; colour 0 is the whole bottom row.
        val cells = ByteArray(100) { i -> val x = i % 10; val y = i / 10; if (y == 9) 0 else if (x == 5) 4 else if (x in 2..3 && y in 3..6) 1 else 3 }
        val columns = listOf(listOf(PfPig(0, 20), PfPig(3, 40), PfPig(3, 40)))
        val rules = PfRules(track)
        var s = PfState.of(cells, columns, listOf(PfPig(4, 11), PfPig(1, 5), PfPig(1, 8), null, null), emptyList())
        var now = 1000L; var ticks = 0L; var tapAt = 0L; var good = now; var worst = 0L; var left = s.remaining
        val brain = PixelFlowBrain(track, PfMemory().columns("x", 1), thinker = LateThinker({ now }, 400))
        while (now < 40_000 && s.remaining > 0 && !s.lost && s.front(0) != null) {
            now += 200
            val due = (now - 1000) * track.length / 5050
            s = rules.advance(s, (due - ticks).toInt()); ticks = due
            if (tapAt > 0 && now - tapAt >= 200) { brain.confirmed(); tapAt = 0 }
            val v = PfView(s.cells.copyOf(), listOf(columns[0].drop(s.used[0]).mapIndexed { r, p -> if (r == 0) PfSight(p.color, p.ammo) else PfSight(null, null) }),
                s.slots.map { p -> p?.let { PfSight(it.color, it.ammo) } }, now, sliding = if (tapAt > 0) setOf(0) else emptySet())
            brain.see(v)
            if (s.remaining <= left - 3) { left = s.remaining; good = now }
            val m = brain.decide(v)
            if (m is PfMove.Launch) { val n = rules.launch(s, m.action, false); if (n == null) brain.rejected(now) else { if (m.action is PfAction.Column) { good = now; left = s.remaining }; s = n; tapAt = now } }
            worst = maxOf(worst, now - good)
        }
        println("PF one hit a lap: longest time without three hits or a new pig $worst ms, left ${s.remaining} at ${now / 1000}s, lost=${s.lost}, ${brain.holds}")
        assertTrue("overflowed", !s.lost)
        assertTrue("$worst ms without real progress", worst <= 4000)
    }
}
