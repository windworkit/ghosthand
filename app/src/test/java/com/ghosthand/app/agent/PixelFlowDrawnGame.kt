package com.ghosthand.app.agent

import com.ghosthand.app.solver.PfAction
import com.ghosthand.app.solver.PfPig
import com.ghosthand.app.solver.PfRules
import com.ghosthand.app.solver.PfState
import com.ghosthand.app.solver.PfTrack
import com.ghosthand.app.solver.PixelFlowLevels
import com.ghosthand.app.vision.OcrWord
import com.ghosthand.app.vision.PfImage
import com.ghosthand.app.vision.PixelFlowReader
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/** A real-time game drawn with the measured look of Pixel Flow, played from its pixels alone. */
class PixelFlowDrawnGame(
    seed: Int, private val size: Int = 18, private val lapMs: Long = 5050, private val hide: Int = 0,
    private val deadTaps: Int = 0, private val missedNumbers: Int = 0, links: Boolean = false, private val counter: Boolean = true, private val trace: Boolean = false,
    private val frameMs: Long = 130, private val wrongNumbers: Int = 0, twins: Boolean = false, private val flashes: Boolean = false, misses: Int = 0,
    /** Phone time charged per unit of PC time spent deciding; 0 thinks for free. */
    private val phone: Int = 0, hard: Int = 0,
) {
    private val r = Random(seed)
    private val base = PixelFlowLevels.make(seed, size, 4 + seed % 3, 4, hard = hard)
    private val colors = listOf(0xfbfdfc, 0xa62626, 0x3fd0ea, 0x7d32ea, 0xf0e6b0, 0x3c3c42, 0xde9338).shuffled(r)
    private val columns = if (twins) base.columns.map { col ->
        // Split big pigs into two alike, one behind the other, as real queues often have.
        col.flatMap { p -> if (p.ammo >= 20 && p.ammo % 20 == 0) List(2) { p.copy(ammo = p.ammo / 2) } else listOf(p) }
    } else if (!links) base.columns else base.columns.map { it.toMutableList() }.also { cs ->
        // Tie two pigs that stand side by side at the front.
        if (cs[0].isNotEmpty() && cs[1].isNotEmpty()) { cs[0][0] = cs[0][0].copy(link = 1); cs[1][0] = cs[1][0].copy(link = 1) }
    }
    private val w = 540; private val h = 1260
    private val u = .64f; private val cx = w / 2f; private val slotY = 770f
    private val cw = 540 * u / maxOf(base.track.cols, base.track.rows)
    private val ch = cw * .935f
    // The belt is one fixed loop around the whole board area, however small the picture is.
    private val left = ((318 * u - base.track.cols * cw / 2) / cw).toInt()
    private val above = ((350 * u - base.track.rows * ch / 2) / ch).toInt()
    private val below = ((345 * u - base.track.rows * ch / 2) / ch).toInt()
    private val track = PfTrack(base.track.cols + 2 * left, base.track.rows + above + below)
    private val board = ByteArray(track.cols * track.rows) { i ->
        val x = i % track.cols - left; val y = i / track.cols - above
        if (x in 0 until base.track.cols && y in 0 until base.track.rows) base.cells[y * base.track.cols + x] else PfTrack.EMPTY
    }
    private val blocks = base.blocks?.let { b -> com.ghosthand.app.solver.PfBlocks(b.members.map { m ->
        IntArray(m.size) { (m[it] / base.track.cols + above) * track.cols + m[it] % base.track.cols + left } }, board.size) }
    private val rules = PfRules(track, missPercent = misses)
    private val movedAt = LongArray(4) { -9999 }
    private var wobble = -1 to 0L
    private var s = PfState.of(board, columns, List(5) { null }, emptyList(), blocks, base.hits)
    val launches get() = launched
    private var launched = 0; var phantomTaps = 0; private set

    class End(val won: Boolean, val lost: Boolean, val stuck: Boolean, val seconds: Double, val why: String)

    private fun colX(c: Int) = cx + (c - 1.5f) * 150 * u
    private fun rowY(row: Int) = slotY + (116 + 152 * row) * u
    private fun hidden(c: Int, row: Int) = row > 0 && hide > 0 && ((s.used[c] + row) * 7 + c) % hide == 0

    private val back = IntArray(w * h) { 0x4d4d69 }.also { px ->
        fun rect(x0: Float, y0: Float, x1: Float, y1: Float, c: Int) = rect(px, x0, y0, x1, y1, c)
        rect(cx - 414 * u, slotY - 1125 * u, cx + 414 * u, slotY - 195 * u, 0x504f77)
        rect(cx - 330 * u, slotY - 1042 * u, cx + 330 * u, slotY - 264 * u, 0xf4ffff)
        rect(cx - 322 * u, slotY - 1034 * u, cx + 322 * u, slotY - 272 * u, 0x4d4d69)
        // Entrance pipe and exit stripes.
        rect(cx - 414 * u, slotY - 425 * u, cx - 330 * u, slotY - 318 * u, 0xe8ecf8)
        rect(cx - 414 * u, slotY - 275 * u, cx - 300 * u, slotY - 195 * u, 0x6a74b0)
        rect(cx - 400 * u, slotY - 196 * u, cx + 400 * u, slotY - 190 * u, 0xf4ffff)
        for (i in -2..2) rect(cx + (i * 149.6f - 61.5f) * u, slotY - 58 * u, cx + (i * 149.6f + 61.5f) * u, slotY + 58 * u, 0x33334f)
        rect(0f, h * .93f, w.toFloat(), h.toFloat(), 0x73afea)
    }

    private fun rect(px: IntArray, x0: Float, y0: Float, x1: Float, y1: Float, c: Int) {
        val a = x0.roundToInt().coerceIn(0, w); val b = x1.roundToInt().coerceIn(0, w)
        for (y in y0.roundToInt().coerceIn(0, h) until y1.roundToInt().coerceIn(0, h)) java.util.Arrays.fill(px, y * w + a, y * w + maxOf(a, b), c)
    }

    /** White digits with a dark edge, five dots high. */
    private fun number(px: IntArray, n: Int, x: Float, y: Float, height: Float) {
        val s = n.toString(); val d = height / 5; val wide = s.length * 4 * d - d
        for ((edge, color) in listOf(d * .55f to 0x101014, 0f to 0xffffff)) s.forEachIndexed { k, ch ->
            val rows = DIGITS[ch - '0']
            for (yy in 0 until 5) for (xx in 0 until 3) if (rows[yy * 3 + xx] == '1') {
                val a = x - wide / 2 + (k * 4 + xx) * d; val b = y - height / 2 + yy * d
                rect(px, a - edge, b - edge, a + d + edge, b + d + edge, color)
            }
        }
    }
    private val DIGITS = listOf("111101101101111", "010110010010111", "111001111100111", "111001111001111", "101101111001001", "111100111001111", "111100111101111", "111001001001001", "111101111101111", "111101111001111")

    private fun shade(c: Int, k: Float) = listOf(16, 8, 0).sumOf { ((c shr it and 255) * k).toInt() shl it }

    private fun draw(now: Long): PfImage {
        val px = back.copyOf()
        val cols = track.cols; val rows = track.rows
        val x0 = cx - cols * cw / 2; val y0 = slotY - 650 * u - base.track.rows * ch / 2 - above * ch
        for (y in 0 until rows) for (x in 0 until cols) {
            val c = s.cells[y * cols + x].toInt(); if (c < 0) continue
            val l = x0 + x * cw; val t = y0 + y * ch
            // The side face shows under the lowest cube of a run.
            if (y == rows - 1 || s.cells[(y + 1) * cols + x] < 0) rect(px, l, t + ch, l + cw, t + ch * 1.8f, shade(colors[c], .72f))
            rect(px, l, t, l + cw, t + ch, 0x1c1c22)
            rect(px, l + 1, t + 1, l + cw - 1, t + ch - (if (y == rows - 1 || s.cells[(y + 1) * cols + x] < 0) 0 else 1), colors[c])
        }
        blocks?.members?.forEachIndexed { b, m ->
            val c = s.cells[m[0]].toInt(); if (c < 0) return@forEachIndexed
            val x1 = m[0] % cols; val y1 = m[0] / cols; val x2 = m.last() % cols; val y2 = m.last() / cols
            val l = x0 + x1 * cw; val t = y0 + y1 * ch; val rr = x0 + (x2 + 1) * cw; val bt = y0 + (y2 + 1) * ch
            rect(px, l, t, rr, bt, 0x1c1c22); rect(px, l + 1, t + 1, rr - 1, bt - 1, colors[c])
            number(px, s.hits[b], (l + rr) / 2, (t + bt) / 2, minOf(rr - l, bt - t) * .62f)
        }
        fun pig(x: Float, y: Float, c: Int, front: Boolean, q: Boolean) {
            rect(px, x - 47 * u, y - 50 * u, x + 47 * u, y + 74 * u, 0x101018)
            rect(px, x - 43 * u, y - 46 * u, x + 43 * u, y + 70 * u, if (q) 0x5a48b8 else c)
            if (front || q) {
                rect(px, x - 30 * u, y - 15 * u, x + 30 * u, y + 15 * u, 0)
                for (k in if (q) listOf(0) else listOf(-1, 1)) rect(px, x + (k * 14 - 9) * u, y - 10 * u, x + (k * 14 + 9) * u, y + 10 * u, 0xffffff)
            }
        }
        val a = s.front(0); val b = s.front(1)
        if (a != null && b != null && a.link != 0 && a.link == b.link) rect(px, colX(0), rowY(0) - 4 * u, colX(1), rowY(0) + 24 * u, colors[a.color])
        for (c in 0..3) {
            val slide = (1 - (now - movedAt[c]) / 300f).coerceIn(0f, 1f) * 152 * u
            val shake = if (wobble.first == c && now - wobble.second < 300) 9 * u else 0f
            for (row in 0..2) {
                val p = columns[c].getOrNull(s.used[c] + row) ?: break
                pig(colX(c) + if (row == 0) shake else 0f, rowY(row) + slide, if (hidden(c, row)) 0x7069ca else colors[p.color], row == 0, hidden(c, row))
            }
        }
        for (f in s.flights) if (f.pos >= 0) { val (x, y) = beltXY(f.pos.coerceAtMost(track.length - 1)); pig(x, y, colors[f.color], true, false) }
        s.slots.forEachIndexed { i, p -> if (p != null) pig(cx + (i - 2) * 149.6f * u, slotY - 43 * u, colors[p.color], true, false) }
        return PfImage(px, w, h)
    }

    /** Null when the reader recovers the picture exactly. An empty margin row more or less is harmless. */
    fun gridCheck(): String? {
        val im = draw(1000); val reader = PixelFlowReader()
        val l = reader.findLayout(im) ?: return "no layout"
        val g = reader.findGrid(im, l) ?: return "no grid, real ${track.cols}x${track.rows}"
        if (abs(g.cols - track.cols) > 2 || abs(g.rows - track.rows) > 2) return "read ${g.cols}x${g.rows}, real ${track.cols}x${track.rows}"
        val cells = reader.readCells(im, l, g)
        fun shape(cols: Int, n: Int, full: (Int) -> Boolean): Set<Pair<Int, Int>> {
            val on = (0 until n).filter(full); if (on.isEmpty()) return emptySet()
            val x0 = on.minOf { it % cols }; val y0 = on.minOf { it / cols }
            return on.mapTo(HashSet()) { it % cols - x0 to it / cols - y0 }
        }
        val seen = shape(g.cols, cells.size) { cells[it] != PixelFlowReader.NONE }
        val real = shape(track.cols, board.size) { board[it] >= 0 }
        return if (seen == real) null else "${(seen - real).size} extra, ${(real - seen).size} missing"
    }

    /** Pig centre for a belt position, on the loop measured from real screenshots. */
    private fun beltXY(pos: Int): Pair<Float, Float> {
        val c = track.cols; val rr = track.rows; val k = 3
        val gx = cx - c * cw / 2; val gy = slotY - 650 * u - base.track.rows * ch / 2 - above * ch
        val l = cx - 368 * u; val rt = cx + 368 * u; val b = slotY - 274 * u; val t = slotY - 1090 * u
        fun mix(a: Float, z: Float, i: Int) = a + (z - a) * (i + 1) / (k + 1)
        var p = pos
        if (p < c) return gx + (p + .5f) * cw to b; p -= c
        if (p < k) return mix(gx + c * cw, rt, p) to mix(b, gy + rr * ch, p); p -= k
        if (p < rr) return rt to gy + (rr - p - .5f) * ch; p -= rr
        if (p < k) return mix(rt, gx + c * cw, p) to mix(gy, t, p); p -= k
        if (p < c) return gx + (c - p - .5f) * cw to t; p -= c
        if (p < k) return mix(gx, l, p) to mix(t, gy, p); p -= k
        if (p < rr) return l to gy + (p + .5f) * ch; p -= rr
        return l to mix(gy + rr * ch, b, p.coerceAtMost(k - 1))
    }

    private fun words(): List<OcrWord> {
        val out = ArrayList<OcrWord>()
        fun add(t: String, x: Float, y: Float) {
            val said = if (t.length == 2 && r.nextInt(100) < wrongNumbers) t.take(1) else t
            if (r.nextInt(100) >= missedNumbers) out += OcrWord(said, x / w, y / h, .05f, .02f)
        }
        for (c in 0..3) for (row in 0..1) columns[c].getOrNull(s.used[c] + row)?.let { if (!hidden(c, row)) add("${it.ammo}", colX(c), rowY(row)) }
        s.slots.forEachIndexed { i, p -> if (p != null) add("${p.ammo}", cx + (i - 2) * 149.6f * u, slotY - 43 * u) }
        if (counter) add("${5 - s.flights.size}/5", cx - 346 * u, slotY - 138 * u)
        return out
    }

    fun play(limitMs: Long = 100_000): End {
        val reader = PixelFlowReader(); var now = 1000L; var jobMs = 0L
        // Planning runs beside the player, but its result takes phone time to arrive.
        val table = PixelFlowTable(reader) { object : PfThinker {
            private var done: com.ghosthand.app.solver.PfPlan? = null; private var ready = 0L
            override val busy get() = done != null
            override fun start(job: () -> com.ghosthand.app.solver.PfPlan) { val t = System.nanoTime(); done = job(); val ms = (System.nanoTime() - t) / 1_000_000; jobMs += ms; ready = now + ms * phone }
            override fun take() = if (now >= ready) done.also { done = null } else null
        } }
        var ticks = 0L; var text: PfText? = null; var reading: Pair<PfText, Long>? = null; var say = ""
        var spent = 0L; var worst = 0L; var spentSum = 0L; var layoutless = 0; var boardAt = now
        fun end(won: Boolean = false, lost: Boolean = false, stuck: Boolean = false) = End(won, lost, stuck, now / 1000.0, "$say step avg ${spentSum / frames.coerceAtLeast(1)} worst $worst blind=$layoutless left=${s.remaining} belt=${s.flights.size} slots=${s.parked} replans=${table.brain?.replans} lap=${table.brain?.lap} ${table.brain?.holds} avgBelt=${"%.1f".format(beltSum / frames.coerceAtLeast(1))} ideal=${"%.0f".format(ideal())}s")
        while (now < limitMs) {
            now += maxOf(frameMs, spent); frames++; worst = maxOf(worst, spent); spentSum += spent; spent = 0; beltSum += s.flights.size
            val due = (now - 1000) * track.length / lapMs
            s = rules.advance(s, (due - ticks).toInt()); ticks = due
            if (s.lost) return end(lost = true)
            if (s.won) return end(won = true)
            val im = draw(now)
            // Every few seconds an effect hides the board for a moment.
            val l = if (flashes && now % 4300 < 800) null else reader.findLayout(im)
            if (l == null) { layoutless++; if (now - boardAt > PixelFlowTable.BLIND_MS) table.refused(now); continue }
            boardAt = now
            reading?.let { (t, at) -> if (now >= at) { text = t; reading = null } }
            val t0 = System.nanoTime()
            val o = table.step(im, l, now, text, 7)
            spent = ((System.nanoTime() - t0) / 1_000_000 - jobMs).coerceAtLeast(0) * phone; jobMs = 0
            when (o) {
                is PixelFlowTable.Out.Say -> say = o.text
                is PixelFlowTable.Out.Stuck -> return end(stuck = true)
                is PixelFlowTable.Out.Tap -> tap(o, now)
            }
            if (trace && (o !is PixelFlowTable.Out.Say || frames % 12 == 0)) println("PF t ${now / 1000.0} $o| real belt=${s.flights.map { "${it.color}:${it.ammo}@${it.pos}" }} slots=${s.slots.map { it?.let { p -> "${p.color}:${p.ammo}" } }} left=${s.remaining} ${table.brain?.trace()}".replace("Level 7: ", ""))
            if (reading == null && table.wantsText(now)) reading = PfText(words(), now) to now + 220
        }
        return end()
    }

    private var frames = 0; private var beltSum = 0.0
    /** Time of a plan made with the whole queue known. */
    private fun ideal() = com.ghosthand.app.solver.PfPlanner(rules, 6).plan(PfState.of(board, columns, List(5) { null }, emptyList(), blocks, base.hits), 120, 3000).ticks * lapMs / 1000.0 / track.length

    private fun tap(o: PixelFlowTable.Out.Tap, now: Long) {
        val x = o.x * w; val y = o.y * h
        val c = (0..3).firstOrNull { abs(x - colX(it)) < 40 * u && abs(y - rowY(0) - 22 * u) < 45 * u && s.front(it) != null }
        val i = (0..4).firstOrNull { abs(x - (cx + (it - 2) * 149.6f * u)) < 40 * u && abs(y - slotY) < 60 * u && s.slots[it] != null }
        check(c != null || i != null) { "tap hit nothing: ${o.text}" }
        val action = if (c != null) PfAction.Column(c) else PfAction.Slot(i!!)
        val group = rules.group(s, action)
        val next = rules.launch(s, action, false)
        if (next == null || r.nextInt(100) < deadTaps) { if (c != null) wobble = c to now; phantomTaps++; return }
        s = next; launched++
        group!!.filter { it >= 0 }.forEach { movedAt[it] = now }
    }
}
