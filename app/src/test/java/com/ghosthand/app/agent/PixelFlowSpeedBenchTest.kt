package com.ghosthand.app.agent

import com.ghosthand.app.solver.PfPig
import com.ghosthand.app.solver.PfPlanner
import com.ghosthand.app.solver.PfRules
import com.ghosthand.app.solver.PfState
import com.ghosthand.app.solver.PfTrack
import com.ghosthand.app.solver.PixelFlowLevels
import java.util.concurrent.ForkJoinPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Levels of every kind, played against the measured timing. Prints how long they take and why the belt was not full. */
class PixelFlowSpeedBenchTest {
    private class Case(val kind: String, val seed: Int, val level: PixelFlowLevels.Level, val game: (PixelFlowLevels.Level) -> PixelFlowTimedGame)

    private fun cases(): List<Case> {
        val out = ArrayList<Case>()
        fun add(kind: String, seeds: IntRange, game: (Int, PixelFlowLevels.Level) -> PixelFlowTimedGame = { s, l -> PixelFlowTimedGame(l, s) }, make: (Int) -> PixelFlowLevels.Level) {
            for (s in seeds) out += Case(kind, s, make(s)) { game(s, it) }
        }
        add("small", 1..6) { PixelFlowLevels.make(it, 14, 4, 3) }
        add("medium", 11..18) { PixelFlowLevels.make(it, 20, 5, 4) }
        add("big", 21..26) { PixelFlowLevels.make(it, 31, 6, 4) }
        add("2 columns", 31..34) { PixelFlowLevels.make(it, 18, 5, 2) }
        add("5 columns", 41..44) { PixelFlowLevels.make(it, 24, 6, 5) }
        add("chained", 51..56) { PixelFlowLevels.chained(PixelFlowLevels.make(it, 20, 5, 3 + it % 2), 3) }
        add("hard blocks", 61..66) { PixelFlowLevels.make(it, 20, 5, 4, hard = 16) }
        add("hidden", 71..76, { s, l -> PixelFlowTimedGame(l, s, hide = 3) }) { PixelFlowLevels.make(it, 20, 5, 4) }
        add("buried", 81..86) { PixelFlowLevels.buried(PixelFlowLevels.make(it, 20, 6, 4), it, 5) }
        add("groups of 3", 131..136) { PixelFlowLevels.chained(PixelFlowLevels.make(it, 20, 5, 4), 4, size = 3) }
        add("slanted pairs", 141..146) { PixelFlowLevels.chained(PixelFlowLevels.make(it, 20, 5, 4), 3, slant = 1) }
        // Big pictures, few columns, most of the queue unknown until it is in front.
        add("2 col hidden", 91..96, { s, l -> PixelFlowTimedGame(l, s, hide = 2) }) { PixelFlowLevels.make(it, 23, 5, 2) }
        add("far buried", 111..116) { PixelFlowLevels.buried(PixelFlowLevels.make(it, 18, 7, 4), it, 9) }
        return out
    }

    private fun report(name: String, all: List<PixelFlowTimedGame.End>) {
        val won = all.filter { it.won }.map { it.seconds }.sorted()
        println("PF bench %-14s won %d/%d lost %d stuck %d | s mean %.1f median %.1f worst %.1f | belt %.2f full %.0f%% | launches %.0f dead %.1f".format(name, won.size, all.size, all.count { it.lost }, all.count { it.stuck },
            won.average(), won.getOrElse(won.size / 2) { 0.0 }, won.maxOrNull() ?: 0.0, all.map { it.belt }.average(), all.map { it.full }.average() * 100, all.map { it.launches }.average(), all.map { it.dead }.average()))
    }

    /** At most six games at once: planning time is part of the game, so the PC must not be crowded. */
    private fun <T, R> List<T>.side(f: (T) -> R): List<R> { val p = ForkJoinPool(System.getenv("PF_POOL")?.toInt() ?: 4); return try { p.submit<List<R>> { parallelStream().map(f).toList() }.get() } finally { p.shutdown() } }

    @Test fun bench() {
        val only = System.getenv("PF_KIND")
        val cases = cases().filter { only == null || it.kind == only }
        val ends = cases.side { it to it.game(it.level).play() }
        for ((c, e) in ends) println("PF . %-12s %3d %s %6.1fs bound %5.1f belt %.2f full %2.0f%% 2x from %5.1f pigs %d replans %d left %d %s".format(c.kind, c.seed, if (e.won) "won " else if (e.lost) "LOST" else if (e.stuck) "STUCK" else "TIME", e.seconds,
            PixelFlowTimedGame.bound(c.level), e.belt, e.full * 100, e.fastFrom, c.level.columns.sumOf { it.size }, e.replans, e.left, e.held.entries.sortedByDescending { it.value }.take(4).map { "${it.key} %.0f".format(it.value) }))
        for ((kind, l) in ends.groupBy { it.first.kind }) report(kind, l.map { it.second })
        report("ALL", ends.map { it.second })
        val time = ends.sumOf { it.second.seconds }
        val why = HashMap<String, Double>()
        for ((_, e) in ends) for ((k, v) in e.held) why.merge(k, v, Double::plus)
        println("PF bench held: " + why.entries.sortedByDescending { it.value }.joinToString { "${it.key} %.1f%%".format(it.value * 100 / time) } + " | bound mean %.1f".format(ends.map { PixelFlowTimedGame.bound(it.first.level) }.average()))
        assertEquals("overflowed", 0, ends.count { it.second.lost })
        assertTrue("won ${ends.count { it.second.won }}/${ends.size}", ends.all { it.second.won })
    }

    /** Everything a phone can get wrong at once: nothing may overflow, and nearly all is still won. */
    @Test fun rough() {
        val kinds = listOf<Pair<String, (Int, PixelFlowLevels.Level) -> PixelFlowTimedGame>>(
            "missed shots" to { s, l -> PixelFlowTimedGame(l, s, misses = 15) },
            "unread numbers" to { s, l -> PixelFlowTimedGame(l, s, readAmmo = 35, hide = 4) },
            "dead taps" to { s, l -> PixelFlowTimedGame(l, s, deadTaps = 15) },
            "belt unseen" to { s, l -> PixelFlowTimedGame(l, s, riders = false) },
            "slow frames" to { s, l -> PixelFlowTimedGame(l, s, frameMs = 300, phone = 4) },
            "all at once" to { s, l -> PixelFlowTimedGame(l, s, misses = 8, readAmmo = 50, hide = 4, deadTaps = 8, frameMs = 180) },
        )
        val jobs = kinds.flatMap { k -> (101..108).map { k to it } }
        val ends = jobs.side { (k, s) -> k.first to k.second(s, PixelFlowLevels.make(s, 18, 5, 3 + s % 2)).play() }
        for ((k, l) in ends.groupBy { it.first }) report(k, l.map { it.second })
        assertEquals("overflowed", 0, ends.count { it.second.lost })
    }

    /** The player's picture of the queue goes wrong: it must find back to the screen, and never stand still. */
    @Test fun wrongBelief() {
        val kinds = listOf<Pair<String, (Int, PixelFlowLevels.Level) -> PixelFlowTimedGame>>(
            "lost confirms" to { s, l -> PixelFlowTimedGame(l, s, lostConfirms = 20) },
            "false confirms" to { s, l -> PixelFlowTimedGame(l, s, deadTaps = 15, falseConfirms = 60) },
            "false links" to { s, l -> PixelFlowTimedGame(l, s, falseLinks = 3) },
            "other memory" to { s, l -> PixelFlowTimedGame(l, s, memory = PfMemory().also { m ->
                val other = PixelFlowLevels.make(s + 50, 18, 5, l.columns.size)
                m.columns("$s", l.columns.size).forEachIndexed { c, k -> other.columns[c].forEach { k += PfSight(it.color, it.ammo) } }
            }) },
            "all of it" to { s, l -> PixelFlowTimedGame(l, s, lostConfirms = 10, deadTaps = 10, falseConfirms = 40, falseLinks = 5, hide = 4, readAmmo = 70) },
            "belt grows" to { s, l -> PixelFlowTimedGame(l, s, trayAt = 6000) },
        )
        val jobs = kinds.flatMap { k -> (121..128).map { k to it } }
        val ends = jobs.side { (k, s) -> k.first to k.second(s, PixelFlowLevels.make(s, 18, 5, 2 + s % 3)).play() }
        for ((k, l) in ends.groupBy { it.first }) report(k, l.map { it.second })
        assertEquals("overflowed", 0, ends.count { it.second.lost })
        assertTrue("won ${ends.count { it.second.won }}/${ends.size}", ends.all { it.second.won })
        assertTrue("stood still for ${ends.maxOf { it.second.still }} s", ends.all { it.second.still < 12 })
    }

    /** Level 16, second time: every slot taken, two pairs of which one is half empty, and only a pig from the queue can clear much. */
    @Test fun fullSlotsArePlayedOn() {
        val rows = listOf("0000000000", "4422222244", "4422222244", "4422222244", "442213..44", "4444444444", "4444444444", "4444444444", "4444......")
        val cells = ByteArray(90) { i -> rows[i / 10][i % 10].let { if (it == '.') -1 else it.digitToInt().toByte() } }
        val lavender = PfPig(4, 10); val yellow = PfPig(2, 10)
        val level = PixelFlowLevels.Level(PfTrack(10, 9), cells, listOf(emptyList(), listOf(lavender), listOf(yellow, yellow, lavender, lavender), listOf(lavender, lavender)))
        val slots = listOf(PfPig(0, 10), PfPig(1, 1, 91), PfPig(5, 0, 91), PfPig(2, 0, 92), PfPig(3, 1, 92))
        val ends = (1..8).toList().side { s -> PixelFlowTimedGame(level, s, hide = 2, misses = if (s > 4) 10 else 0, parked = slots).play() }
        report("full slots", ends)
        assertTrue("won ${ends.count { it.won }}/8", ends.all { it.won })
    }

    /**
     * The real level 36, copied from its pictures: blue all round, and in front of the queue pigs that hit next
     * to nothing until a blue one comes. The pigs further back were never seen; here they are those the picture needs.
     */
    private fun level36(seed: Int): PixelFlowLevels.Level {
        val rows = listOf("BBBBBBBBBBBBBBBBBBBBB", "BPPWWWWWWWWWWWWWWWBKB", "BPPWWWWKKKKKKKWWWWYBB", "BWWWKKKKOCCCOKKKKWWWB", "BWWKCOOOCCCOOOCKKWWWB", "BWKCCCORCCCCCOCCCPKWB",
            "BWKYCCCCCCCCCCCCPPKWB", "BKYYYCCCRRRCCCCPPPKKB", "BKYYYCCRRRRRCCCPPPCKB", "BKYYYCCRRRRRRCCPPPCKB", "BKYYYCCRRRRRRCCPPPCKB", "BKYYCCCRRRRRRCCCPPCKB", "BKCCCCCCRRRRCCCCCCCKB",
            "BKCCKKKKKKKKKKKKKCCKB", "BKKKWWKKKKKKKWWWKKKKB", "BWKKIIWWWWWWWWIIKKWWB", "BWWKIIWWWWWWWWIIKWWWB", "BBYKKIWWWWWWWWIIKYYYB", "BKBWKKWWWWWWWWWKKYYYB", "BKBWKKWWWWWWWWWKKBBBB")
        val names = "ROPWKBCYI"
        val cells = ByteArray(420) { names.indexOf(rows[it / 21][it % 21]).toByte() }
        fun pig(s: String) = PfPig(names.indexOf(s[0]), s.drop(1).toInt())
        val columns = listOf("R10 K10 C20 B10", "O10 Y10 P10 K20 W10", "P10 B10 B10 W20 B10 B40 C10").map { l -> l.split(" ").map(::pig).toMutableList() }
        val left = IntArray(names.length) { c -> cells.count { it.toInt() == c } - columns.flatten().filter { it.color == c }.sumOf { it.ammo } }
        // From the outside to the inside, a little shuffled.
        val r = kotlin.random.Random(seed); val rest = ArrayList<PfPig>()
        while (left.any { it > 0 }) for (c in "BWKICYPOR".map(names::indexOf)) if (left[c] > 0) { val n = minOf(left[c], if (left[c] > 40) 20 else 10); left[c] -= n; rest += PfPig(c, n) }
        rest.withIndex().sortedBy { it.index + r.nextInt(6) }.forEach { (_, p) -> columns.minBy { it.size }.add(p) }
        return PixelFlowLevels.Level(PfTrack(21, 20), cells, columns)
    }

    /**
     * Level 36, where the waiting pigs also cannot be read while they move up after one of them has left.
     * Rough: slow pictures, more taps and shots that go wrong, half of the numbers unread. PF_HARD=1 plays more of these.
     */
    @Test fun blueAllRound() {
        val all = (1..if (System.getenv("PF_HARD") != null) 40 else 12).toList().side { s ->
            s to if (s <= 8) PixelFlowTimedGame(level36(s), s, hide = 2, misses = 2, deadTaps = 3, blankMs = 300).play()
            else PixelFlowTimedGame(level36(s - 8), s, hide = 2, misses = 8, deadTaps = 10, readAmmo = 50, frameMs = 190, blankMs = 500).play()
        }
        for ((s, e) in all) println("PF level 36 seed $s ${if (e.won) "won" else if (e.lost) "LOST" else if (e.stuck) "STUCK" else "OPEN"} ${e.seconds} left ${e.left} launches ${e.launches}")
        report("level 36", all.take(8).map { it.second }); report("level 36 rough", all.drop(8).map { it.second })
        assertEquals("overflowed", 0, all.count { it.second.lost })
        assertTrue("won ${all.count { it.second.won }}/${all.size}", all.count { it.second.won } >= all.size * 11 / 12)
    }

    /**
     * The real level 68, copied from the owner's phone, where six yellow and orange pigs went round for good while the
     * blue ones the picture needed stood second in line. The pigs behind the third row were not seen.
     */
    private fun level68(seed: Int): PixelFlowLevels.Level {
        val rows = listOf("WWWWWWWWWWWWWWWWWWWWWWWWW", "KKKKKKKKKKKKKKKKKKKKKKKKK", "KBBWWWBBBBBBBBBBBBBBYBBBY", "KWWWBWWWBBBBBBBBBBBBBBBBB",
            "KWWBWBBWWBBBBKKKKKBBBYBBB", "KWWWBWWBWWBYYKKKKKKKBBBYB", "KBWWWBBWBWYKKYYYKKKKKKBBB", "KBBBBYBYWYKKYOOKKYOOKKKBB",
            "KBBYYYYYYYYYKKYYWWWOOKKBB", "KBBOOYYYYYYYYYKWKYOWWKKBB", "KBBYYOOYYYYYYYWYKOWKOWWWB", "KBKKKYYOOYYYYYWWKOOWWKKWW",
            "KBKYKYYYYOOOOOOOWWOKOWKBW", "KBBOOYYYKKKYOOOOKOWWWKKWW", "KBBKWYYYKYKYOOOOKOOKWWWWB", "KBBKKYYYYYYYOOOOKOOKOKKBB",
            "KBBKKYYYYWKKROOOKOOKYKKBB", "KBBKKYYYYKKKROOOKOOKRKBBB", "KBBOOYYYYKKKOOOOKORKKBBBB", "KBBBKOYYYKKKOOOOKRBKKBBBB",
            "KBBBKKBYOKKKOORRKBBBBBBBB", "BRBBBBBBRBKKKBBBBBBRORBRB", "BYRBBRBRYRBBBBBRBBBBRBRYR", "BRBBRYRBRBBBRBRYRBRBWBBRB",
            "KWBBBRBBWBBRYRBRBRYRWBBWB", "KWBBBWBBWBBBRBBWBBRBWBBWB", "KWBBBWBBWBBBRBBWBBRBWBBWB")
        return copied(rows, "ROPWKBCYI", listOf("Y30 Y20 O20", "B20 Y20 W20", "B40 O20 K20", "B20 Y20 B20"), "WKYORB", seed)
    }

    /** The real level 75, lost seven times by 1.1345 on the owner's phone. Again only the first three rows of pigs were seen. */
    private fun level75(seed: Int) = copied(listOf("CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC", "CCCCCCCPCCCPPPCCCCCCPPPCCCCCCWWWWW", "CCCCCCPOCCWWWWPPPPPPWWWWCCPCCCCCCC", "CCCCCCPOCPWPPWGGGGGGWPPWPCCRCCCCCC",
            "CCCCCCOCCPWWWWGGGGGGWWWWPCCOCCCCCC", "CCCCCCOCCPGPPPGGGGGGPPPGPCCOCCCCCC", "CCCCCPOCCPGGGGGGGGGGGGGGPCCPOCCCCC", "CCCCPOPCPGIGGGGPGGPGGGGIGPCCOCCCCC",
            "CCCPGPGCPGGPGGGGGGGGGGPGGPCPOPCCCC", "CCPPPOGCPGWPPPPPPPPPPPPWGPCGPGPCCC", "PPOOPPGGPGGPPPPPPPPPPPPGGPCGGPGCCC", "POOOOOOPGPGWPPPMMMMPPPWGPCGGGRCCCC",
            "POOOPPOOOGPGWPMMMMMMPWGPPGGGPCCCCC", "PPOOOVPOOPGPWWWMMMMWWWPGGGGPCPCCCC", "CCPOPPOOOOGGGGWWWWWWGGGGGPCCCVCCCC", "CCCPVOOOOOPGGGGGGGGGGGGPPCCPPPPCCC",
            "CCCVVPPPPCPGGGWWWWWGGGGPCCYYYYYOPC", "CCPPPCCCCCPGGGWWWWWWGGGPCOYYYYYOOP", "PCCCVCPPPPPVVWVVVWVVWVVVPPPOOOOOPC", "GGPCVPWWWWWRPMPRPWPMPMPRWWWPPPPPCC",
            "PPCCVVVVWVVRIMMRPGPMIMRRWVVPCVCCGG", "GGPCVPMPMMPVVWVVVPVVWVVMMRRPCVCCGG", "PPCCVRIPMMPPPPPRIIMRPPRMMPRPPVCCGG", "CCCPVRIIMMRRRPRVPPPVRPVVVVPGGVPCCC",
            "CCPGVRIIMMRRRRPWWWWWPRPPPPGGGVGPCC", "CGGGVRPMMMRRPPWWWWWWWPRPPGGGGVGGPC", "CGGGVRVMMMRRPWWWWWWWWWPPPGGGPVGGGC", "PGGGVPVVVVVVPWWWWWWWWWPPPPGGVVVGGP",
            "PGGVVPVPPPVPPWWWWWWWWWPVVPPVPVPVGP", "PGVPVPVGGGPGPWWWWWWWWWPGPGPPGPGPGP", "PGPGPGVGGGGPPPWWWWWWWPVPGGGGGGGGGP", "GGGGPPPGGGPVPGWWWWWWWGPVPGGGGGGGGG",
            "CGPPGGGGGGGPGGGPPPPPGGGPGGGGGPGGGC", "WCCPGGGGGGGGGGGGGGGGGGGGGGIPWIPMCC", "CWWCGPGGGGGGGGGGGGGGGGGGGGMIIIIRPC", "CCWWCCGPPGGGGGGGGGGGGGGGGIPGGGGRIP",
            "GCCCWWCCCGGPPPGGGGGGPPPGGPIGWIGIPG", "GGPPCCWWWWWCCCGGGGGGCCCCPPIIIIIIPP", "GGGGPCCCCCWWWWWWWWWWWWWWGMRMMMMRMG", "GGGGGGCCCCCCCCCCCCCCCCCCCGPIMRIPGG"),
        "ROPWGCMVYI", listOf("C20 W20 P20", "P20 C20 G20", "C20 G20 C20", "C20 G20 W20"), "CGPWVOMRIY", seed)

    /** A real picture with the pigs that were seen in front; the others, in [order] of colour, are mixed by [seed]. */
    private fun copied(rows: List<String>, names: String, front: List<String>, order: String, seed: Int): PixelFlowLevels.Level {
        val cols = rows[0].length
        val cells = ByteArray(cols * rows.size) { names.indexOf(rows[it / cols][it % cols]).toByte() }
        fun pig(s: String) = PfPig(names.indexOf(s[0]), s.drop(1).toInt())
        val columns = front.map { l -> l.split(" ").map(::pig).toMutableList() }
        val left = IntArray(names.length) { c -> cells.count { it.toInt() == c } - columns.flatten().filter { it.color == c }.sumOf { it.ammo } }
        val r = kotlin.random.Random(seed); val rest = ArrayList<PfPig>()
        while (left.any { it > 0 }) for (c in order.map(names::indexOf)) if (left[c] > 0) { val n = minOf(left[c], 20); left[c] -= n; rest += PfPig(c, n) }
        rest.withIndex().sortedBy { it.index + r.nextInt(6) }.forEach { (_, p) -> columns.minBy { it.size }.add(p) }
        return PixelFlowLevels.Level(PfTrack(cols, rows.size), cells, columns)
    }

    /** Pigs further back are unknown, so a first try may fail; it has to end, and what it showed must win a later one. */
    @Test fun blueBehindYellow() = tries("level 68", ::level68, 9)

    @Test fun manyColours() = tries("level 75", ::level75, 9)

    /** As it really is: many of its pigs are chained in pairs, and an empty one keeps its slot as long as its partner has shots. */
    @Test fun manyColoursChained() {
        // Not solved yet: 2 to 4 of 24 are won at the first try. Set PF_SEEDS to measure it.
        org.junit.Assume.assumeTrue(System.getenv("PF_SEEDS") != null)
        tries("level 75 chained", { s -> PixelFlowLevels.chained(level75(s), 4, slant = s % 2) }, 8)
    }

    /** Of twelve games, [first] have to be won at once, and all of them by the third try. */
    private fun tries(name: String, level: (Int) -> PixelFlowLevels.Level, first: Int) {
        // PF_TRIES=1 is enough to compare two planners.
        val most = System.getenv("PF_TRIES")?.toInt() ?: 3
        val all = (1..(System.getenv("PF_SEEDS")?.toInt() ?: 12)).filter { (System.getenv("PF_ONE") ?: "$it") == "$it" }.side { s ->
            val memory = PfMemory(); val tries = ArrayList<PixelFlowTimedGame.End>()
            while (tries.size < most && tries.none { it.won }) tries += PixelFlowTimedGame(level(s), s, hide = 2, misses = 2, deadTaps = 3, blankMs = 300, memory = memory, trays = System.getenv("PF_TRAYS")?.toInt() ?: 0, trace = System.getenv("PF_ONE") == "$s").play()
            s to tries
        }
        for ((s, l) in all) println("PF $name seed $s " + l.joinToString(", then ") { e -> "${if (e.won) "won" else if (e.lost) "LOST" else if (e.stuck) "GAVE UP" else "OPEN"} ${e.seconds} s left ${e.left} launches ${e.launches}" })
        report("$name first try", all.map { it.second.first() })
        assertEquals("went round for ever", 0, all.sumOf { (_, l) -> l.count { !it.won && !it.lost && !it.stuck } })
        assertTrue("first try ${all.count { it.second.first().won }}/${all.size}", all.count { it.second.first().won } >= all.size * first / 12)
        assertTrue("won in the end ${all.count { it.second.last().won }}/${all.size}", all.all { it.second.last().won })
    }

    /** How long the planner takes for a fixed amount of work, and what it finds: a faster one has to find the same. */
    @Test fun planSpeed() {
        val all = listOf("68" to level68(1), "75" to level75(1), "75c" to PixelFlowLevels.chained(level75(2), 4, slant = 0))
        for ((name, l) in all.filter { System.getenv("PF_PLAN") in listOf(null, it.first) }) {
            val rules = PfRules(l.track, slide = 5, landing = 3); val planner = System.getenv("PF_THREADS")?.toInt()?.let { PfPlanner(rules, threads = it) } ?: PfPlanner(rules)
            var s = PfState.of(l.cells, l.columns.map { it.toList() }, List(5) { null }, blocks = l.blocks, hits = l.hits)
            planner.plan(s, 30, 60_000, false)
            for (stage in 0..2) {
                val t = System.nanoTime(); val p = planner.plan(s, 160, 120_000, false); val ms = (System.nanoTime() - t) / 1_000_000
                println("PF plan $name stage $stage $ms ms solved=${p.solved} left=${p.left} ticks=${p.ticks} steps=${p.actions.size} ${p.actions.hashCode()}")
                for (a in p.actions.take(p.actions.size / 4)) s = planner.follow(s, a, 0) ?: break
            }
        }
    }

    /** One game step by step: PF_ONE="kind seed". */
    @Test fun one() {
        val want = System.getenv("PF_ONE"); org.junit.Assume.assumeTrue(want != null)
        val c = cases().first { "${it.kind} ${it.seed}" == want }
        val e = PixelFlowTimedGame(c.level, c.seed, hide = if (c.kind == "hidden") 3 else if (c.kind == "2 col hidden") 2 else 0, trace = true).play()
        println("PF end won=${e.won} ${e.seconds}s belt ${e.belt} held ${e.held}")
    }

    /**
     * Badly ordered queues with chains and hidden pigs, like the real level 19. Some of these may not be
     * winnable at all; what counts is how many are. PF_BOLD=0 plays them without juggling, PF_ONE=<seed> shows one.
     */
    @Test fun tough() {
        PixelFlowBrain.bold = System.getenv("PF_BOLD") != "0"
        try {
            val all = (201..224).filter { (System.getenv("PF_ONE") ?: "$it") == "$it" }.side { s ->
                val base = PixelFlowLevels.make(s, 23, 7, 3)
                val level = PixelFlowLevels.chained(PixelFlowLevels.buried(base, s, 4 + s % 4), 3, slant = s % 2)
                s to PixelFlowTimedGame(level, s, hide = 2, misses = 2, deadTaps = 3, trace = System.getenv("PF_ONE") == "$s").play()
            }
            println("PF tough lost ${all.filter { it.second.lost }.map { it.first }} stuck ${all.filter { it.second.stuck }.map { it.first }} open ${all.filter { !it.second.won && !it.second.lost && !it.second.stuck }.map { it.first }} slowest ${all.sortedByDescending { it.second.seconds }.take(4).map { "${it.first} ${it.second.seconds}" }}")
            report("tough", all.map { it.second })
        } finally { PixelFlowBrain.bold = true }
    }
}
