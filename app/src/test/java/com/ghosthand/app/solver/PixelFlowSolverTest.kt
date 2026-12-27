package com.ghosthand.app.solver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PixelFlowSolverTest {
    private fun board(vararg rows: String) = ByteArray(rows.size * rows[0].length) {
        when (val c = rows[it / rows[0].length][it % rows[0].length]) { '.' -> -1; '#' -> -2; else -> (c - '0').toByte() }
    }
    private fun slots(vararg p: PfPig?) = List(5) { p.getOrNull(it) }

    @Test fun onePigTakesOnlyTheOutermostCubePerLane() {
        val track = PfTrack(3, 3); val rules = PfRules(track)
        val s = rules.launch(PfState.of(board("000", "010", "000"), listOf(listOf(PfPig(0, 20))), slots(), unseen = 9), PfAction.Column(0), true)!!
        val end = rules.drain(s)
        assertEquals(1, end.remaining)
        assertEquals(12, end.slots[0]!!.ammo)
    }

    @Test fun beltRunsCounterClockwiseFromTheBottomLeft() {
        val track = PfTrack(3, 2)
        val cells = board("012", "345")
        assertEquals(listOf(3, 4, 5), (0..2).map { track.target(cells, it) })
        assertEquals(listOf(5, 2), (6..7).map { track.target(cells, it) })
        assertEquals(listOf(2, 1, 0), (11..13).map { track.target(cells, it) })
        assertEquals(listOf(0, 3), (17..18).map { track.target(cells, it) })
    }

    @Test fun blocksStopShotsAndFullSlotsLose() {
        val track = PfTrack(1, 1); val rules = PfRules(track)
        val full = slots(PfPig(0, 1), PfPig(0, 1), PfPig(0, 1), PfPig(0, 1), PfPig(0, 1))
        val s = PfState.of(board("#"), listOf(listOf(PfPig(0, 5))), full)
        assertNull("no reserved slot", rules.launch(s, PfAction.Column(0), true))
        assertTrue(rules.drain(rules.launch(s, PfAction.Column(0), false)!!).lost)
    }

    @Test fun linkedPigsNeedBothFrontsAndTravelTogether() {
        val track = PfTrack(2, 2); val rules = PfRules(track)
        val a = PfPig(0, 1, 7); val b = PfPig(1, 3, 7)
        val hidden = PfState.of(board("01", "01"), listOf(listOf(a), listOf(PfPig(0, 1), b)), slots())
        assertNull(rules.launch(hidden, PfAction.Column(0), true))
        val ready = PfState.of(board("01", "01"), listOf(listOf(a), listOf(b)), slots())
        val s = rules.launch(ready, PfAction.Column(1), true)
        assertNotNull(s); assertEquals(2, s!!.flights.size)
    }

    @Test fun theLastFivePigsGoRoundTwiceAsFastAndNeverPark() {
        val track = PfTrack(3, 3); val rules = PfRules(track)
        val cells = board("111", "101", "111")
        val pig = listOf(PfFlight(0, 3, 0, 0))
        // Five others are still to come: the pig parks after one lap.
        val slow = PfState.of(cells, emptyList(), slots(), pig, unseen = 5)
        assertEquals(track.length / 2, rules.advance(slow, track.length / 2).flights[0].pos)
        assertEquals(1, rules.awaitReturn(slow).parked)
        // Four others: twice the speed, and it stays on the belt although every slot is free.
        val quick = PfState.of(cells, emptyList(), slots(), pig, unseen = 4)
        assertEquals(track.length - 2, rules.advance(quick, track.length / 2 - 1).flights[0].pos)
        val later = rules.advance(quick, track.length * 2)
        assertEquals(1, later.flights.size); assertEquals(0, later.parked)
        // The belt speeds up the moment the sixth-last pig is empty.
        val six = PfState.of(board("...", "...", "01."), emptyList(), slots(), listOf(PfFlight(0, 1, 0, 0), PfFlight(1, 9, 0, -5)), unseen = 4)
        assertEquals(false, six.fast); assertEquals(true, rules.advance(six, 1).fast)
        // Waiting for a pig that can hit nothing comes to an end.
        assertEquals(1, rules.drain(quick).flights.size)
    }

    @Test fun beltPlacesAndSlotsAreCountedApart() {
        val rules = PfRules(PfTrack(4, 4))
        val belt = List(5) { PfFlight(1, 9, 0, it * 2) }
        fun s(places: Int, pig: PfPig = PfPig(2, 5)) = PfState.of(ByteArray(16), listOf(listOf(pig)), slots(), belt, unseen = 9, places = places)
        assertNull("belt full", rules.launch(s(5), PfAction.Column(0), false))
        assertNotNull("a booster made room", rules.launch(s(6), PfAction.Column(0), false))
        assertNull("but there are still only five slots", rules.launch(s(6), PfAction.Column(0), true))
        assertNotNull("a pig sure to run dry needs none", rules.launch(s(6, PfPig(0, 5)), PfAction.Column(0), true))
    }

    @Test fun tiedPigsParkTogetherEvenWhenEmpty() {
        val track = PfTrack(3, 3); val rules = PfRules(track)
        // Pig 0 empties on the bottom side; its two partners find nothing.
        val s = PfState.of(board("222", "222", "012"), listOf(listOf(PfPig(0, 1, 7), PfPig(1, 9, 7), PfPig(3, 4, 7))), slots(), unseen = 9)
        val end = rules.drain(rules.launch(s, PfAction.Column(0), true)!!)
        assertEquals(listOf(0, 4, 8), end.slots.filterNotNull().map { it.ammo }.sorted())
        // They leave the slots as one and need a belt place each.
        val back = PfState(end.cells, end.columns, end.used, end.slots, List(3) { PfFlight(2, 9, 0, it * 2) }, end.remaining, unseen = 9)
        assertNull(rules.launch(back, PfAction.Slot(0), true))
        assertEquals(3, rules.launch(end, PfAction.Slot(0), true)!!.flights.size)
    }

    /** Level 16: all five slots taken by a pair and a group of three of which two are empty. */
    @Test fun aGroupGoesOutWithEverySlotTaken() {
        val rows = 20
        val cells = ByteArray(rows * 12) { i -> val c = i % 12; if (c == 11 && i / 12 in 1..17) 1 else if (c == 11) 5 else 6 }
        val rules = PfRules(PfTrack(12, rows))
        val start = PfState.of(cells, listOf(listOf(PfPig(5, 20), PfPig(6, 20))), slots(PfPig(0, 7, 1), PfPig(1, 16, 1), PfPig(2, 4, 2), PfPig(3, 0, 2), PfPig(4, 0, 2)), unseen = 6)
        val plan = PfPlanner(rules).plan(start, 60, 1000, allowRisk = false)
        val first = plan.actions.first()
        assertTrue("$first", first == PfAction.Slot(0) || first == PfAction.Slot(1))
        val end = rules.drain(rules.launch(start, first, true)!!)
        assertEquals(start.remaining - 16, end.remaining); assertEquals(5, end.parked)
    }

    private fun sweep(name: String, size: Int, colors: Int, cols: Int, seeds: IntRange, beam: Int) {
        val results = seeds.toList().parallelStream().map { seed ->
            val l = PixelFlowLevels.make(seed, size, colors, cols); val rules = PfRules(l.track)
            val start = PfState.of(l.cells, l.columns, slots())
            val t0 = System.nanoTime()
            val planner = PfPlanner(rules)
            val plan = planner.plan(start, beam, 8000)
            val ms = (System.nanoTime() - t0) / 1_000_000
            // Replay independently of the search.
            var s: PfState = start
            for (a in plan.actions) s = planner.follow(s, a, if (plan.reserved) 0 else PfRules.ANY)!!
            assertEquals(plan.solved, s.won)
            Triple(plan, ms, l.columns.sumOf { it.size }) to s.ticks.toDouble() / l.track.length
        }.toList()
        val ok = results.count { it.first.first.solved }
        println("PF $name: solved $ok/${results.size}, reserved ${results.count { it.first.first.reserved }}, " +
            "avg pigs ${results.map { it.first.third }.average().toInt()}, avg laps ${"%.1f".format(results.map { it.second }.average())}, " +
            "ms avg ${results.map { it.first.second }.average().toInt()} max ${results.maxOf { it.first.second }}")
        assertEquals("$name unsolved seeds", results.size, ok)
    }

    @Test fun solvesSmallLevels() = sweep("small", 14, 4, 3, 1..40, 120)
    @Test fun solvesMediumLevels() = sweep("medium", 22, 5, 4, 1..32, 120)
    @Test fun solvesLargeLevels() = sweep("large", 31, 6, 4, 1..20, 120)

    /** Compares scoring weights on large levels; run on demand with PF_TUNE=1. */
    @Test fun tuneLarge() {
        org.junit.Assume.assumeTrue(System.getenv("PF_TUNE") != null)
        val sets = mapOf(
            "careful" to PfWeights(held = listOf(.0, .16, .64, 1.44, 2.56, 4.0)),
            "loose" to PfWeights(held = listOf(.0, .05, .2, .6, 1.6, 3.5)),
            "between" to PfWeights(held = listOf(.0, .1, .4, 1.0, 2.2, 4.0)),
        )
        for ((name, w) in sets) {
            val all = (1..20).toList().parallelStream().map { seed ->
                val l = PixelFlowLevels.make(seed, 31, 6, 4); val t0 = System.nanoTime()
                val p = PfPlanner(PfRules(l.track), 6, w).plan(PfState.of(l.cells, l.columns, slots()), 120, 5000)
                Triple(p.solved, (System.nanoTime() - t0) / 1_000_000, p.ticks.toDouble() / l.track.length)
            }.toList()
            println("PF tune large $name: solved ${all.count { it.first }}/20, ms avg ${all.map { it.second }.average().toInt()}, laps ${"%.2f".format(all.filter { it.first }.map { it.third }.average())}")
        }
    }
}
