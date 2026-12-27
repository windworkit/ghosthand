package com.ghosthand.app.agent

import com.ghosthand.app.solver.PfAction
import com.ghosthand.app.solver.PfBlocks
import com.ghosthand.app.solver.PfTrack
import com.ghosthand.app.vision.OcrWord
import com.ghosthand.app.vision.PfBelt
import com.ghosthand.app.vision.PfBlock
import com.ghosthand.app.vision.PfColor
import com.ghosthand.app.vision.PfGrid
import com.ghosthand.app.vision.PfImage
import com.ghosthand.app.vision.PfLayout
import com.ghosthand.app.vision.PfPalette
import com.ghosthand.app.vision.PfPiece
import com.ghosthand.app.vision.PfPieceFinder
import com.ghosthand.app.vision.PfKind
import com.ghosthand.app.vision.PfPlace
import com.ghosthand.app.vision.PfQueueSorter
import com.ghosthand.app.vision.PfStand
import com.ghosthand.app.vision.PfRider
import com.ghosthand.app.vision.PfScene
import com.ghosthand.app.vision.PfSeenPig
import com.ghosthand.app.vision.PixelFlowReader
import kotlin.math.abs

/** Words read from the capture taken at [at], in fractions of the whole frame. */
class PfText(val words: List<OcrWord>, val at: Long)

/** Turns captures of the board into taps. Free of Android, so tests can play whole games. */
class PixelFlowTable(private val reader: PixelFlowReader, private val thinker: () -> PfThinker = { PfBackThinker() }) {
    sealed interface Out {
        data class Say(val text: String) : Out
        /** Tap a pig. Call [refused] if the gesture could not be sent. */
        data class Tap(val x: Float, val y: Float, val text: String) : Out
        /** Nothing useful is left on this attempt. */
        data class Stuck(val x: Float, val y: Float) : Out
    }

    private class Level(
        val name: String, val grid: PfGrid, val palette: PfPalette, val brain: PixelFlowBrain,
        val columns: Int, var cells: ByteArray, val track: PfTrack,
        val blocks: PfBlocks?, val seen: List<PfTough>, val known: List<MutableList<PfSight?>>,
    ) {
        /** Special objects that only stand in the way, by cell. */
        var cover = arrayOfNulls<PfPiece>(cells.size)
        var pieces = emptyList<PfPiece>()
        /** Kept once although the last look missed them. */
        var ghosts = emptyList<PfPiece>()
        /** Kind of every queue place, by absolute position like [known]. */
        val stands = List(columns) { ArrayList<PfStand?>() }
        /** Places taken out of [known] because their lock or hammer left by itself: list, position. */
        val dropped = ArrayList<Pair<MutableList<PfSight?>, Int>>()
        /** Since when the front of a column cannot be made out. */
        val unclear = LongArray(columns)
        val alone = LongArray(columns)
        /** Objects that take hits but are not in [blocks] yet, and since when. */
        var newcomers = 0L
        val vanished = LongArray(cells.size)
        /** The player has been given the estimates for what shows no number. */
        var told = false

        private val nextId = ByteArray(cells.size) { PfTrack.EMPTY }
        private val nextAt = LongArray(cells.size)

        /**
         * Cubes leave at once, but only become something else when that look lasts: shots, flying
         * bits and pigs pass over the picture all the time. Returns how many empty places filled up.
         */
        fun settle(now: Long, look: (Int) -> Byte): Int {
            var grown = 0
            val out = cells.copyOf()
            for (i in out.indices) {
                val id = look(i)
                if (id == out[i] || id == PfTrack.EMPTY) { out[i] = id; nextAt[i] = 0; continue }
                if (nextAt[i] == 0L || nextId[i] != id) { nextId[i] = id; nextAt[i] = now; continue }
                if (now - nextAt[i] < (if (out[i] == PfTrack.EMPTY || id == PfTrack.BLOCK) 500 else 150)) continue
                if (out[i] == PfTrack.EMPTY) grown++
                out[i] = id; nextAt[i] = 0
            }
            cells = out
            return grown
        }
    }
    /** Something on the board that takes several hits. [cells] start with the one that goes last. */
    private class PfTough(val cells: IntArray, val rgb: Int, val hits: Int, val block: PfBlock?, val piece: PfPiece?)
    private class Candidate(val grid: PfGrid, val cells: IntArray, val at: Long)
    private class Sent(val x: Float, val y: Float, val at: Long, val patch: IntArray, val id: Int, val columns: Set<Int>)

    private val finder = PfPieceFinder()
    private val sorter = PfQueueSorter()
    private val memory = PfMemory()
    /** Pigs remembered from all levels so far. */
    val learned get() = memory.size()
    private val palettes = LinkedHashMap<String, PfPalette>()
    private var level: Level? = null
    private var candidate: Candidate? = null
    /** Where the cubes of the last picture sat. A few leftover cubes are too little to measure again. */
    private var lastGrid: PfGrid? = null
    private val sent = ArrayList<Sent>()
    /** When each column comes to rest after its last launch. */
    private var restAt = LongArray(0)
    private var lastMoved = 0L
    private var stuckSince = 0L
    /** Belt places by the counter; the last reading holds while a pig covers it. */
    private var beltPlaces = 5
    /** Whether the boosters the player owns may be used on this level. */
    var mayHelp = false
    private var button: Pair<Float, Float>? = null
    private var helps = 0; private var helpAt = 0L; private var helpPlaces = 0
    /** Presses that added nothing. */
    private var vainHelps = 0

    /** Where to press for one more place on the belt; null if that is not allowed, not owned, or did nothing before. */
    private class Front(var rgb: Int) { val votes = HashMap<Int, Int>() }
    private val fronts = HashMap<Int, Front>()

    /** The pig in front glows up and down, and may pass for another colour at its brightest. It keeps the name it is given most. */
    private fun front(c: Int, rgb: Int, id: Int): Int {
        val f = fronts[c]?.takeIf { PfColor.gap(it.rgb, rgb) <= SAME_PIG } ?: Front(rgb).also { fronts[c] = it }
        f.rgb = rgb; f.votes.merge(id, 1, Int::plus)
        return f.votes.maxByOrNull { it.value }!!.key
    }

    private fun help(lv: Level, im: PfImage, l: PfLayout, now: Long): Pair<Float, Float>? {
        button = null
        if (!mayHelp || lv.brain.launchesMade == 0 || beltPlaces >= 9 || vainHelps >= 2) return null
        if (helpAt != 0L) {
            if (beltPlaces > helpPlaces) { helpAt = 0; vainHelps = 0 }
            else if (now - helpAt < 2_500) return null
            else { helpAt = 0; vainHelps++ }
        }
        return reader.tray(im, l).also { button = it }
    }

    /** Belt speed carries over from level to level. */
    private var lapMs = 5050L
    private val slotRgb = arrayOfNulls<Int>(5)
    private val slotSince = LongArray(5)

    val levelName get() = level?.name
    val playing get() = level != null
    val cubesLeft get() = level?.cells?.count { it != PfTrack.EMPTY } ?: 0
    val brain get() = level?.brain
    /** True once per level, right after it was recognised. */
    var started = false
        private set
    /** Number reading is only worth its time on a still queue. */
    fun wantsText(now: Long) = level != null && (unread || now - textAt > 700)
    /** Something in sight has no number yet. */
    private var unread = true
    private var textAt = 0L

    private var seenNow = ""
    /** One line on what was seen and what the player believes, for the report. */
    fun describe() = level?.let { "$seenNow | ${it.brain.trace()} holds=${it.brain.holds} names=${it.palette.describe()}" } ?: "no level"

    fun refused(now: Long) { sent.forEach { level?.brain?.rejected(now, it.id) }; sent.clear() }
    /** The last tap could not be sent. */
    fun unsent(now: Long) { sent.removeLastOrNull()?.let { level?.brain?.rejected(now, it.id) } }
    fun leave() { helps = 0; helpAt = 0; vainHelps = 0; button = null; level?.let { restore(it); lapMs = it.brain.lap; lastGrid = it.grid }; level = null; candidate = null; sent.clear() }

    fun step(im: PfImage, l: PfLayout, now: Long, text: PfText?, number: Int?): Out {
        started = false; if (number != null) told = number
        val lv = level
        if (lv == null) return begin(im, l, now, number)
        val raw = finder.mend(im, l, lv.grid, reader.readCells(im, l, lv.grid))
        look(lv, im, l, raw, now)
        if (level !== lv) return Out.Say("${lv.name}: something new on the board")
        val queueSeen = reader.readPigs(im, l, lv.columns)
        val places = early(sorter.sort(im, l, queueSeen), queueSeen, number.also { told = it ?: levelOf(lv.name) } ?: levelOf(lv.name))
        val scene = usable(queueSeen, places)
        // Name pig colours first; the cubes are matched against them.
        fun resting(c: Int) = now >= restAt[c] && sent.none { c in it.columns }
        val ids = scene.columns.mapIndexed { i, c ->
            // Dimmed pigs are only matched with known colours while no bright one of theirs may have been seen.
            c.map { if (it.hidden || !resting(i)) null else if (it.row > 0 && c[0].hidden) lv.palette.near(it.rgb) else lv.palette.pig(it.rgb).let { id -> if (it.row == 0) front(i, it.rgb, id) else id } }
        }
        scene.slots.forEachIndexed { i, p ->
            val was = slotRgb[i]
            if ((p == null) != (was == null) || p != null && PfColor.gap(was!!, p.rgb) > 24) slotSince[i] = now
            slotRgb[i] = p?.rgb
        }
        val slotIds = scene.slots.map { it?.let { p -> lv.palette.pig(p.rgb) } }
        // Cubes only ever disappear. A picture that grows, and stays so, is another level or a restart.
        // Every level starts with empty slots, so with pigs in them it is only a misreading.
        if (lv.settle(now) { cell(lv, raw, it, now) } > maxOf(14, raw.size / 40) && scene.slots.all { it == null }) {
            leave()
            return begin(im, l, now, number)
        }

        for (t in sent.toList()) {
            if (lv.brain.arrived(t.id) || change(t.patch, patch(im, t.x, t.y, l.u)) > 16) { t.columns.forEach { restAt[it] = now + SETTLE_MS; fronts.remove(it) }; lv.brain.confirmed(t.id); sent.remove(t); lastMoved = now }
            else if (now - t.at > 800) { lv.brain.rejected(now, t.id); sent.remove(t) }
        }
        // A hard block goes all at once, whatever its printed number does to the look of single cells.
        val read = arrayOfNulls<Int>(lv.seen.size)
        if (lv.blocks != null) {
            val printed = reader.readBlocks(im, l, lv.grid, raw).associateBy { it.r * lv.grid.cols + it.c }
            lv.seen.forEachIndexed { b, t -> read[b] = if (t.block != null) solid(lv, t, raw, printed) else shrinking(lv, t, raw) }
            brokenEggs(lv, raw)
        }
        lv.told = true
        val held = queue(lv, scene, places, now, ::resting)
        val links = Links(scene, lv.brain)
        val counter = reader.readCounter(im, l)
        val seenBelt = reader.readBelt(im, l, lv.grid, lv.track)?.let { b -> PfBelt(moving(b.riders, counter?.let { (free, total) -> total - free }, now), b.seen) }
        val view = PfView(
            lv.cells.copyOf(),
            scene.columns.mapIndexed { c, col ->
                if (!resting(c)) emptyList()
                else col.mapIndexed { r, p -> if (p.hidden) PfSight(null, null, links.of(c, r)) else PfSight(ids[c][r], (if (p.hidden) null else reader.readAmmo(im, l, p)) ?: text?.takeIf { it.at >= restAt[c] }?.let { number(it, p, im, l) }, links.of(c, r)) }
            },
            scene.slots.mapIndexed { i, p ->
                p?.let { PfSight(slotIds[i], reader.readAmmo(im, l, p) ?: text?.takeIf { t -> t.at >= slotSince[i] + 250 }?.let { t -> number(t, p, im, l) }, links.slot(i)) }
            },
            now,
            counter?.let { (free, total) -> total - free } ?: text?.let { belt(it, l, im) }, if (counter != null) now else text?.at ?: 0,
            restAt.indices.filterTo(HashSet()) { !resting(it) },
            seenBelt?.riders?.map { PfRiderAt(it.pos, lv.palette.near(it.rgb), reader.readAmmo(im, l, lv.grid, lv.track, it)) }, seenBelt?.seen ?: BooleanArray(0),
            IntArray(lv.seen.size) { b -> read[b] ?: 0 },
            counter?.second?.also { beltPlaces = it } ?: beltPlaces,
            held,
            if (help(lv, im, l, now) != null) 1 else 0,
        )
        // Walls stay when the picture is done; the player must not go on for them.
        if (view.cells.indices.all { view.cells[it] == PfTrack.EMPTY || lv.cover[it]?.kind == PfKind.WALL }) view.cells.fill(PfTrack.EMPTY)
        lv.brain.see(view)
        textAt = text?.at ?: 0
        unread = scene.columns.indices.any { c -> scene.columns[c].take(2).indices.any { r -> !scene.columns[c][r].hidden && !lv.brain.knows(c, r) } } || view.slots.any { it != null && it.ammo == null }
        fun say(s: PfSight?) = s?.let { "${it.color ?: "?"}:${it.ammo ?: "?"}${if (it.link != 0) "&" else ""}" } ?: "-"
        seenNow = "left=${lv.cells.count { it >= 0 }} blocks=${lv.cells.count { it == PfTrack.BLOCK }} belt=${view.riders?.map { "${it.color}@${it.pos}" } ?: "unread"} counter=${view.belt} " +
            "slots=${view.slots.map(::say)} queue=${view.columns.map { c -> c.map(::say) }}" +
            (if (lv.pieces.isEmpty()) "" else " pieces=${lv.pieces.groupBy { it.kind }.map { (k, p) -> "$k x${p.size}${p.map { it.hits }.filter { it > 0 }}" }}") +
            places.flatten().filter { it.stand != PfStand.PIG }.groupingBy { it.stand }.eachCount().let { if (it.isEmpty()) "" else " places=$it" }
        // Planning needs the front numbers. Most are already known from the rows behind.
        if (lv.brain.needsNumbers() && now - lastMoved < 700) return Out.Say("${lv.name}: reading pigs")
        return when (val m = lv.brain.decide(view)) {
            is PfMove.Hold -> { stuckSince = 0; Out.Say("${lv.name}: ${m.why}") }
            is PfMove.Launch -> {
                stuckSince = 0
                val a = m.action
                val pig = if (a is PfAction.Column) scene.columns.getOrNull(a.index)?.firstOrNull() else scene.slots.getOrNull((a as PfAction.Slot).index)
                if (pig == null || pig.hidden) { lv.brain.rejected(now, m.id); return Out.Say("${lv.name}: pig moved") }
                val x = pig.x; val y = pig.y + 22 * l.u
                sent += Sent(x, y, now, patch(im, x, y, l.u), m.id, lv.brain.launching(m.id))
                Out.Tap(x / im.w, y / im.h, "${lv.name}: " + if (a is PfAction.Column) "column ${a.index + 1}" else "slot ${(a as PfAction.Slot).index + 1}")
            }
            PfMove.Help -> {
                val at = button ?: return Out.Say("${lv.name}: no booster")
                helps++; helpAt = now; helpPlaces = beltPlaces; button = null
                Out.Tap(at.first / im.w, at.second / im.h, "${lv.name}: extra space")
            }
            PfMove.Stuck -> {
                if (stuckSince == 0L) stuckSince = now
                val pig = lv.brain.lastResort()?.let { scene.columns.getOrNull(it)?.firstOrNull() } ?: scene.slots.firstNotNullOfOrNull { it }
                if (pig == null || now - stuckSince < GIVE_UP_MS) Out.Say("${lv.name}: no safe move left")
                else { stuckSince = now - GIVE_UP_MS + 4000; Out.Stuck(pig.x / im.w, (pig.y + 22 * l.u) / im.h) }
            }
        }
    }

    private var blindSince = 0L
    private var blindAt = 0L

    /** Without a readable picture, pigs still go one at a time while there is plenty of room. */
    private fun begin(im: PfImage, l: PfLayout, now: Long, number: Int?): Out {
        val out = open(im, l, now, number)
        if (level != null) { blindSince = 0L; return out }
        if (blindSince == 0L || now - blindAt > 6000 && now - blindSince > 12_000) blindSince = now
        if (now - blindSince < 4000 || now - blindAt < 1500 || reader.readCounter(im, l)?.let { it.first == it.second } != true) return out
        val scene = reader.readPigs(im, l).let { usable(it, early(sorter.sort(im, l, it), it, number)) }.let { s -> s.copy(columns = s.columns.map { c -> if (c.firstOrNull()?.hidden == true) emptyList() else c }) }
        val pig = scene.slots.firstNotNullOfOrNull { it } ?: scene.columns.mapNotNull { it.firstOrNull() }.minByOrNull { it.y }
            ?.takeIf { scene.slots.count { p -> p == null } >= 2 } ?: return out
        blindAt = now
        return Out.Tap(pig.x / im.w, (pig.y + 22 * l.u) / im.h, "Level: board unclear, one pig")
    }

    private fun open(im: PfImage, l: PfLayout, now: Long, number: Int?): Out {
        val wait = Out.Say("Pixel Flow: reading level")
        val measured = reader.findGrid(im, l)
        val known = lastGrid?.takeIf { measured == null || abs(it.cw - measured.cw) < it.cw * .012f }
        fun cubes(g: PfGrid) = reader.readCells(im, l, g).count { it != PixelFlowReader.NONE }
        val grid = when {
            known == null -> measured
            measured == null -> known.takeIf { cubes(it) in 1..it.cols * it.rows / 3 }
            else -> if (cubes(known) >= cubes(measured)) known else measured
        } ?: run { candidate = null; return wait }
        val cells = finder.mend(im, l, grid, reader.readCells(im, l, grid))
        val old = candidate
        val same = old != null && old.grid.cols == grid.cols && old.grid.rows == grid.rows && abs(old.grid.x0 - grid.x0) < 2 &&
            cells.indices.count { (cells[it] == PixelFlowReader.NONE) != (old.cells[it] == PixelFlowReader.NONE) } <= cells.size / 60
        if (!same) { candidate = Candidate(grid, cells, now); return wait }
        // Let the intro animation finish.
        if (now - old!!.at < 350) return wait
        val scene = reader.readPigs(im, l).let { s -> sorter.columns(im, l, s.columns.size).let { n -> if (n == s.columns.size) s else reader.readPigs(im, l, n) } }
        if (scene.columns.isEmpty() && scene.slots.all { it == null }) return wait
        val name = if (number != null) "Level $number" else "Level ?"
        val key = "$name ${grid.cols}x${grid.rows} ${scene.columns.size}"
        val palette = palettes.getOrPut(key) { PfPalette() }
        if (palettes.size > 40) palettes.remove(palettes.keys.first { it != key })
        val track = PfTrack(grid.cols, grid.rows)
        level = set(name, grid, palette, track, im, l, cells, memory.columns(key, scene.columns.size))
        reader.readCounter(im, l).let { beltPlaces = it?.second ?: 5 }
        candidate = null; sent.clear(); stuckSince = 0; restAt = LongArray(scene.columns.size); lastMoved = now; fronts.clear()
        slotRgb.fill(null); slotSince.fill(0)
        started = true
        return Out.Say("$name: found ${grid.cols}x${grid.rows}")
    }

    /** A level as it stands now, with everything on it that takes several hits. */
    private fun set(name: String, grid: PfGrid, palette: PfPalette, track: PfTrack, im: PfImage, l: PfLayout, cells: IntArray, known: List<MutableList<PfSight?>>): Level {
        val solid = reader.readBlocks(im, l, grid, cells)
        val pieces = early(finder.find(im, l, grid, cells, solid), levelOf(name))
        palette.learn(cells, pieces.filter { !it.kind.shootable }.flatMapTo(HashSet()) { it.cells.asList() })
        val seen = solid.map { b -> PfTough(IntArray(b.w * b.h) { (b.r + it / b.w) * grid.cols + b.c + it % b.w }, b.rgb, b.hits, b, null) } +
            pieces.filter { it.kind.shootable }.map { PfTough(it.cells, it.rgb, it.hits, null, it) }
        val blocks = seen.takeIf { it.isNotEmpty() }?.let { list -> PfBlocks(list.map { it.cells }, cells.size) }
        return Level(name, grid, palette, PixelFlowBrain(track, known, lapMs = lapMs, thinker = thinker(), blocks = blocks), known.size,
            ByteArray(cells.size) { if (cells[it] == PixelFlowReader.NONE) PfTrack.EMPTY else PfTrack.BLOCK }, track, blocks, seen, known).also { cover(it, pieces) }
    }

    // ---- special pieces -----------------------------------------------------------------------

    private var lookedAt = 0L

    private fun cover(lv: Level, pieces: List<PfPiece>) {
        lv.pieces = pieces
        val map = arrayOfNulls<PfPiece>(lv.cells.size)
        for (p in pieces) if (!p.kind.shootable) for (i in p.cells) map[i] = p
        lv.cover = map
    }

    /** Looks for special objects again: they open, melt, shrink and turn over while the level runs. */
    private fun look(lv: Level, im: PfImage, l: PfLayout, raw: IntArray, now: Long) {
        if (now - lookedAt in 0 until LOOK_MS) return
        lookedAt = now
        val solid = reader.readBlocks(im, l, lv.grid, raw)
        val pieces = early(finder.find(im, l, lv.grid, raw, solid, lv.pieces), told ?: levelOf(lv.name))
        // One look can miss a thing behind a shot or a pig. It is only gone when the next one misses it too.
        val found = pieces.flatMapTo(HashSet()) { it.cells.toList() }
        lv.ghosts = lv.pieces.filter { p -> !p.kind.shootable && p !in lv.ghosts && p.cells.none { it in found } && p.cells.any { raw[it] != PixelFlowReader.NONE } }
        cover(lv, pieces + lv.ghosts)
        // Ice, wood and question marks can uncover blocks, gates or eggs. The player has to be told
        // about those anew, which is best done while no pig is on its way.
        fun new(cells: IntArray) = cells.none { i -> lv.blocks != null && lv.blocks.owner[i] >= 0 }
        val more = solid.any { b -> b.hits > 0 && new(IntArray(b.w * b.h) { (b.r + it / b.w) * lv.grid.cols + b.c + it % b.w }) } || pieces.any { it.kind.shootable && new(it.cells) }
        if (!more) lv.newcomers = 0 else if (lv.newcomers == 0L) lv.newcomers = now
        if (more && now - lv.newcomers > (if (lv.brain.onBelt == 0) 600 else 9000) && sent.isEmpty()) renew(lv, im, l, raw, now)
    }

    private fun renew(lv: Level, im: PfImage, l: PfLayout, raw: IntArray, now: Long) {
        lapMs = lv.brain.lap
        // The pigs already used drop off the front; what is learned from here on still reaches the memory.
        val rest = lv.known.mapIndexed { c, list -> list.subList(minOf(lv.brain.taken(c), list.size), list.size) }
        val next = set(lv.name, lv.grid, lv.palette, lv.track, im, l, raw, rest)
        next.dropped += lv.dropped
        lv.stands.forEachIndexed { c, list -> next.stands[c] += list.drop(lv.brain.taken(c)) }
        next.cells = lv.cells
        level = next; lookedAt = now; lastMoved = now
    }

    /** What the player is told about cell [i]. */
    private fun cell(lv: Level, raw: IntArray, i: Int, now: Long): Byte {
        val was = lv.cells[i]
        if (raw[i] == PixelFlowReader.NONE) {
            // A pixel pipe puts a new cube of its colour in the same place within a second.
            if (was >= 0 && lv.pieces.any { it.kind == PfKind.PIPE && it.hits != 0 && lv.palette.cube(it.rgb) == was }) {
                if (lv.vanished[i] == 0L) lv.vanished[i] = now
                if (now - lv.vanished[i] < REFILL_MS) return was
            }
            return PfTrack.EMPTY
        }
        lv.vanished[i] = 0
        val p = lv.cover[i] ?: return lv.palette.cube(raw[i])
        // An opened surprise cube has its own colour at once, before the next full look.
        if (p.kind == PfKind.HIDDEN_CUBE && PfColor.gap(raw[i], p.rgb) > 40) return lv.palette.cube(raw[i])
        return PfTrack.BLOCK
    }

    /** A hard block goes all at once, whatever its printed number does to the look of single cells. */
    private fun solid(lv: Level, t: PfTough, raw: IntArray, printed: Map<Int, PfBlock>): Int? {
        val color = lv.palette.cube(t.rgb)
        if (t.cells.count { raw[it] == PixelFlowReader.NONE } * 2 > t.cells.size) { t.cells.forEach { lv.cells[it] = PfTrack.EMPTY }; return null }
        t.cells.forEach { lv.cells[it] = color }
        return printed[t.cells[0]]?.takeIf { it.w == t.block!!.w && it.h == t.block.h }?.hits
    }

    /** Gates and snakes give up cells from their far end on; an egg goes whole, but its tray stays. */
    private fun shrinking(lv: Level, t: PfTough, raw: IntArray): Int? {
        val color = lv.palette.cube(t.rgb); val kind = t.piece!!.kind
        if (kind == PfKind.EGG) {
            val there = t.cells.count { raw[it] != PixelFlowReader.NONE && PfColor.distance(raw[it], t.rgb) < 30f }
            // Nothing on an egg can be counted, so its estimate is told once and the player counts down.
            if (there >= 2) { t.cells.forEach { lv.cells[it] = color }; return if (lv.told) null else t.hits }
            t.cells.forEach { lv.cells[it] = if (raw[it] == PixelFlowReader.NONE) PfTrack.EMPTY else PfTrack.BLOCK }
            return null
        }
        val left = t.cells.count { raw[it] != PixelFlowReader.NONE }
        t.cells.forEach { lv.cells[it] = if (raw[it] == PixelFlowReader.NONE) PfTrack.EMPTY else color }
        if (left <= 1) { t.cells.forEach { lv.cells[it] = PfTrack.EMPTY }; return null }
        // The player takes the first cell for the whole; should the wrong end go first, it stays until the end.
        lv.cells[t.cells[0]] = color
        return PfPieceFinder.estimate(kind, left)
    }

    /**
     * Eggs do not shield each other: a shot passes the place of a broken one and hits the next egg
     * of its tray. So that place takes the colour of the egg left behind it, or beside it.
     */
    private fun brokenEggs(lv: Level, raw: IntArray) {
        val eggs = lv.seen.filter { it.piece?.kind == PfKind.EGG }; val cols = lv.grid.cols
        val whole = eggs.filter { lv.cells[it.cells[0]] >= 0 }
        for (e in eggs) if (lv.cells[e.cells[0]] == PfTrack.BLOCK) {
            fun across(o: PfTough) = abs(o.cells[0] % cols - e.cells[0] % cols)
            fun down(o: PfTough) = abs(o.cells[0] / cols - e.cells[0] / cols)
            val next = whole.firstOrNull { across(it) <= 1 && down(it) <= 3 } ?: whole.firstOrNull { down(it) <= 1 && across(it) <= 3 } ?: continue
            e.cells.forEach { if (raw[it] != PixelFlowReader.NONE) lv.cells[it] = lv.cells[next.cells[0]] }
        }
    }

    /** The level's number, which may have been read only after the start. */
    private var told: Int? = null
    private fun levelOf(name: String) = name.substringAfter("Level ", "").toIntOrNull()

    /** The game brings its pieces in one by one. What is "seen" long before its first level is a misreading. */
    private fun early(pieces: List<PfPiece>, level: Int?) = if (level == null) pieces else pieces.filter { level >= when (it.kind) {
        PfKind.KEY -> 35; PfKind.GATE -> 50; PfKind.PIPE -> 65; PfKind.HIDDEN_CUBE -> 80; PfKind.SNAKE -> 95; PfKind.WALL -> 115
        PfKind.EGG, PfKind.TRAY -> 135; PfKind.ICE -> 190; PfKind.WOOD -> 220; PfKind.UNKNOWN -> 28
    } }

    private fun early(places: List<List<PfPlace>>, scene: PfScene, level: Int?): List<List<PfPlace>> {
        if (level == null || level >= 280) return places
        fun known(s: PfStand) = level >= when (s) { PfStand.LOCK -> 35; PfStand.PIG_PIPE -> 165; PfStand.HAMMER -> 220; PfStand.FROZEN -> 280; else -> 0 }
        return places.mapIndexed { c, col ->
            val out = ArrayList<PfPlace>()
            for ((row, p) in col.withIndex()) {
                if (known(p.stand)) { out += p; continue }
                val pig = scene.columns[c].getOrNull(row) ?: break
                out += PfPlace(if (pig.hidden) PfStand.HIDDEN else PfStand.PIG, pig, 0)
            }
            out
        }
    }

    /** Pigs as the reader saw them, with everything that cannot be used marked as hidden. */
    private fun usable(scene: PfScene, places: List<List<PfPlace>>): PfScene = scene.copy(columns = places.map { col ->
        col.flatMap { p -> if (p.stand == PfStand.PIG_PIPE) List(p.count.coerceIn(1, 40)) { p.pig } else listOf(p.pig) }
    })

    /**
     * Keeps the player's list of queue places in step where the queue moves without a tap: a lock
     * opened by a key and a hammer at the front leave by themselves. What the list says about a pig
     * that is frozen now is held back until it is free. Returns the columns whose front pig is tied
     * to one that cannot go yet.
     */
    private fun queue(lv: Level, scene: PfScene, places: List<List<PfPlace>>, now: Long, resting: (Int) -> Boolean): Set<Int> {
        for (c in places.indices) {
            val col = places[c]; val front = col.firstOrNull() ?: continue
            if (!resting(c)) { lv.alone[c] = 0; continue }
            val known = lv.known[c]; val stands = lv.stands[c]; val at = lv.brain.taken(c)
            while (stands.size < at + col.size) stands += null
            val was = stands[at]
            val left = was?.leavesAlone == true && front.stand != PfStand.UNKNOWN &&
                (front.stand != was || stands.getOrNull(at + 1) == was && col.size > 1 && col[1].stand != was && col[1].stand != PfStand.UNKNOWN)
            if (left) {
                // Not on one odd picture: a key or a parked pig may just fly past.
                if (lv.alone[c] == 0L) { lv.alone[c] = now; continue }
                if (now - lv.alone[c] < 150) continue
                stands.removeAt(at)
                if (at < known.size) { known.removeAt(at); lv.dropped += known to at }
                lastMoved = now
            }
            lv.alone[c] = 0
            // A glint or something flying past; what is known of the pig there stays for a moment.
            if (front.stand != PfStand.UNKNOWN) lv.unclear[c] = 0 else if (lv.unclear[c] == 0L) lv.unclear[c] = now
            if (front.stand == PfStand.UNKNOWN && now - lv.unclear[c] < 600) continue
            while (stands.size < at + col.size) stands += null
            var i = at
            for (p in col) {
                if (i < stands.size) stands[i] = p.stand else stands += p.stand
                if (p.stand != PfStand.PIG && p.stand != PfStand.HIDDEN && known.getOrNull(i)?.color != null) known[i] = null
                i++
                if (p.stand == PfStand.PIG_PIPE) break
            }
        }
        val held = HashSet<Int>()
        for (c in scene.columns.indices) scene.columns[c].firstOrNull()?.let { p ->
            if (p.hidden) return@let
            // A partner out of sight, behind the boosters or under something flying past, is still a partner.
            fun stuck(col: Int, row: Int) = scene.columns.getOrNull(col)?.let { it.isNotEmpty() && it.getOrNull(row)?.hidden != false } == true
            // One odd picture is no chain.
            if (!p.linkDeep) deepSince.remove(c)
            val deep = p.linkDeep && now - deepSince.getOrPut(c) { now } >= 120
            val tied = deep || p.linkRight && stuck(c + 1, 0) || c > 0 && scene.columns[c - 1].firstOrNull()?.linkRight == true && stuck(c - 1, 0) ||
                p.linkDownRight && stuck(c + 1, 1) || p.linkDownLeft && stuck(c - 1, 1) ||
                p.linkFarRight && stuck(c + 1, 2) || p.linkFarLeft && stuck(c - 1, 2)
            if (tied) held += c
        }
        return held
    }

    private val stood = HashMap<Int, Long>()
    /** Since when a chain that leads far back has been seen at the front of a column. */
    private val deepSince = HashMap<Int, Long>()

    /** The belt never stops: what stands still on it while the counter shows fewer pigs is no pig. */
    internal fun moving(riders: List<PfRider>, count: Int?, now: Long): List<PfRider> {
        stood.keys.retainAll(riders.mapTo(HashSet()) { it.pos })
        for (r in riders) stood.getOrPut(r.pos) { now }
        return if (count == null || riders.size <= count) riders else riders.filter { now - stood.getValue(it.pos) < STILL_MS }
    }

    /** Puts the places of opened locks back, so that the next attempt starts with the right order. */
    private fun restore(lv: Level) { for ((list, at) in lv.dropped.asReversed()) if (at <= list.size) list.add(at, null) }

    private fun number(t: PfText, p: PfSeenPig, im: PfImage, l: PfLayout): Int? =
        t.words.filter { abs(it.x * im.w - p.x) < 40 * l.u && abs(it.y * im.h - p.y) < 34 * l.u }
            .minByOrNull { abs(it.x * im.w - p.x) }?.let { digits(it.text) }

    /** Pigs on the belt, from the "free/total" counter beside its entrance. */
    private fun belt(t: PfText, l: PfLayout, im: PfImage): Int? = t.words.firstNotNullOfOrNull { o ->
        val x = o.x * im.w - l.cx; val y = o.y * im.h - l.slotY
        if (x > -270 * l.u || y !in -175 * l.u..-95 * l.u) return@firstNotNullOfOrNull null
        val m = COUNTER.matchEntire(o.text.trim().replace('S', '5').replace('O', '0')) ?: return@firstNotNullOfOrNull null
        (m.groupValues[2].toInt() - m.groupValues[1].toInt()).takeIf { it >= 0 }
    }

    /** Gives pigs joined by a bar one shared, position-independent number. */
    private class Links(private val scene: PfScene, private val brain: PixelFlowBrain) {
        private val parent = HashMap<Int, Int>()
        private fun find(a: Int): Int = parent[a]?.takeIf { it != a }?.let { find(it) } ?: a
        private fun join(a: Int, b: Int) { parent.getOrPut(a) { a }; parent.getOrPut(b) { b }; parent[find(a)] = find(b) }
        init {
            scene.columns.forEachIndexed { c, list -> list.forEachIndexed { r, p ->
                val me = id(c, r)
                if (p.linkRight && scene.columns[c + 1].size > r) join(me, id(c + 1, r))
                if (p.linkDownRight && scene.columns[c + 1].size > r + 1) join(me, id(c + 1, r + 1))
                if (p.linkDownLeft && scene.columns[c - 1].size > r + 1) join(me, id(c - 1, r + 1))
                if (p.linkFarRight && scene.columns[c + 1].size > r + 2) join(me, id(c + 1, r + 2))
                if (p.linkFarLeft && scene.columns[c - 1].size > r + 2) join(me, id(c - 1, r + 2))
            } }
            scene.slots.forEachIndexed { i, p -> if (p?.linkRight == true && scene.slots[i + 1] != null) join(900 + i, 901 + i) }
        }
        // Absolute queue positions keep the number stable while the queue advances.
        private fun id(c: Int, r: Int) = c * 100 + brain.taken(c) + r + 1
        fun of(c: Int, r: Int) = id(c, r).let { if (it in parent) find(it) else 0 }
        fun slot(i: Int) = (900 + i).let { if (it in parent) find(it) else 0 }
    }

    private fun patch(im: PfImage, x: Float, y: Float, u: Float) = IntArray(81) { im.at(x + (it % 9 - 4) * 9 * u, y + (it / 9 - 4) * 11 * u) }
    private fun change(a: IntArray, b: IntArray) = a.indices.sumOf { PfColor.gap(a[it], b[it]) } / a.size

    companion object {
        /** One pig changes less than this from picture to picture, whatever it does. */
        private const val SAME_PIG = 40
        const val SETTLE_MS = 260L
        private const val STILL_MS = 1000L
        /** Time between two looks for special objects. */
        const val LOOK_MS = 240L
        const val REFILL_MS = 1200L
        /** How long the board may be hidden before a launch in progress is written off. */
        const val BLIND_MS = 2500L
        /** Only a position without any safe move for this long is given up. */
        const val GIVE_UP_MS = 20_000L
        private val COUNTER = Regex("""([0-9])\s*[/1lI|]\s*([1-9])""")
        fun digits(text: String): Int? = text.trim().map {
            when (it) { 'O', 'o', 'D', 'Q' -> '0'; 'l', 'I', 'i', '|' -> '1'; 'S', 's' -> '5'; 'B' -> '8'; 'Z', 'z' -> '2'; else -> it }
        }.joinToString("").takeIf { it.length in 1..3 && it.all(Char::isDigit) }?.toInt()?.takeIf { it in 0..300 }
    }
}
