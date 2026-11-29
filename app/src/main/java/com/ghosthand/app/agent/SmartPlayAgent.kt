package com.ghosthand.app.agent

import com.ghosthand.app.game.GameProfile
import com.ghosthand.app.solver.BoardBits
import com.ghosthand.app.solver.MoveSolver
import com.ghosthand.app.solver.Placement
import com.ghosthand.app.solver.Rules
import com.ghosthand.app.solver.Shape
import com.ghosthand.app.vision.FrameAnalysis
import com.ghosthand.app.vision.GameFrameAnalyzer
import com.ghosthand.app.vision.HeldPieceLocator
import com.ghosthand.app.vision.OcrWord
import com.ghosthand.app.vision.PixelRect
import com.ghosthand.app.vision.TrayPiece
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Smart Play for block-puzzle games described by a [GameProfile].
 *
 * Loop: gate on the foreground app -> capture a settled frame -> read board and
 * tray -> plan -> drag with closed-loop aim on the held piece -> verify the drop.
 * Every uncertain outcome is retried; only repeated failures (or unsafe states)
 * stop the agent, and the stop reason is reported.
 */
class SmartPlayAgent(
    private val profile: GameProfile,
    private val frames: FrameSource,
    private val hands: Hands,
    private val foreground: ForegroundSource,
    private val text: TextReader?,
    private val store: KeyValueStore,
    private val clock: Clock,
    private val log: AgentLog,
    private val recorder: FrameRecorder = FrameRecorder.None,
    private val status: (String) -> Unit = {},
    private val isPaused: () -> Boolean = { false },
    private val excludedRect: () -> PixelRect? = { null },
) {
    val analyzer = GameFrameAnalyzer(profile)
    private val rules = Rules(profile.clearRules, profile.obstacleRule)
    private val solver = MoveSolver(rules)

    var placements = 0; private set
    var consecutiveFailures = 0; private set
    var misplaced = 0; private set

    private var model: DragModel? = null
    private var modelKey = ""
    private var lastActionAt = 0L
    private var adSince = 0L
    private var lastBackAt = 0L
    private var otherSince = 0L
    private var lastMenuText = ""
    private var lastMenuTextAt = 0L
    private var lastFailure = ""

    sealed class Drop {
        object Released : Drop()
        data class NotReleased(val reason: String) : Drop()
        data class Aborted(val reason: String) : Drop()
    }

    enum class Verdict { OK, SURPRISE, MISPLACED, REJECTED, UNVERIFIED, PENDING, WRONG }

    suspend fun run(): String {
        log.event("start", "profile" to profile.id)
        while (true) {
            if (!frames.isActive()) return stop("screen capture ended")
            if (isPaused()) { status("Paused"); clock.sleep(300); continue }
            val fg = foreground.current()
            if (fg.packageName != profile.packageName) {
                adSince = 0L
                status("Waiting for ${profile.displayName} (front: ${shortName(fg)})")
                clock.sleep(500)
                continue
            }
            if (fg.activity != null && fg.activity !in profile.gameActivities) {
                handleAd(fg)
                continue
            }
            adSince = 0L
            val cf = frames.frameAfter(lastActionAt + 120, 3000)
            if (cf == null) { status("Waiting for screen frames"); continue }
            if (!hands.isAligned(cf.frame.width, cf.frame.height)) {
                status("Display changing - waiting")
                clock.sleep(500)
                continue
            }
            val a = analyzer.analyze(cf.frame, excludedRect())
            if (!a.isGameplay) {
                handleOtherScreen(cf, a)
                continue
            }
            otherSince = 0L
            val settled = waitStable(cf, a) ?: continue
            playOne(settled.first, settled.second)
            if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                return stop("$MAX_CONSECUTIVE_FAILURES drops failed in a row ($lastFailure)")
            }
        }
    }

    private fun stop(reason: String): String {
        log.event("stop", "reason" to reason, "placed" to placements)
        status("Stopped: $reason")
        return reason
    }

    private fun shortName(fg: ForegroundState): String =
        fg.packageName?.substringAfterLast('.')?.ifBlank { null } ?: "unknown"

    private fun foregroundOk(): Boolean {
        val fg = foreground.current()
        return fg.packageName == profile.packageName && (fg.activity == null || fg.activity in profile.gameActivities)
    }

    // ---------------------------------------------------------------- screens

    private suspend fun handleAd(fg: ForegroundState) {
        val now = clock.now()
        if (adSince == 0L) {
            adSince = now
            log.event("ad", "activity" to fg.activity)
        }
        // Never tap an ad. Back closes most interstitials once their timer allows it.
        if (now - adSince >= AD_FIRST_BACK_MS && now - lastBackAt >= AD_BACK_INTERVAL_MS) {
            lastBackAt = now
            val ok = hands.back()
            log.event("back", "why" to "ad", "ok" to ok, "after_ms" to (now - adSince))
        }
        status("Ad on screen - pressing Back (never tapping it)")
        clock.sleep(400)
    }

    private suspend fun handleOtherScreen(cf: CapturedFrame, a: FrameAnalysis) {
        val now = clock.now()
        if (otherSince == 0L) {
            otherSince = now
            log.event("screen", "kind" to "other", "why" to a.problem)
            recorder.record("other", cf.frame, a, mapOf("problem" to a.problem))
        }
        // A board without tray pieces is usually the refill/clear animation.
        if (a.geometry != null && now - otherSince < 2500) {
            status("Waiting: ${a.problem}")
            clock.sleep(250)
            return
        }
        val reader = text
        if (reader == null) { status("Not a game screen: ${a.problem}"); clock.sleep(800); return }
        val lines = reader.read(cf.frame)
        val ex = excludedRect()
        val decision = MenuPolicy.decide(lines, profile) { w -> ex != null && inside(w, cf, ex) }
        val joined = lines.joinToString("|") { it.text }
        if (decision.tap != null) {
            // Only tap a screen that shows the same text twice (not mid-transition).
            if (joined == lastMenuText && now - lastMenuTextAt >= 600) {
                if (!foregroundOk()) return
                val x = decision.tap.x * cf.frame.width
                val y = decision.tap.y * cf.frame.height
                val ok = hands.tap(x, y)
                log.event("menu_tap", "text" to decision.tap.text, "x" to x.toInt(), "y" to y.toInt(), "ok" to ok)
                recorder.record("menu", cf.frame, a, mapOf("tap" to decision.tap.text))
                status("Menu: tapped '${decision.tap.text}'")
                lastActionAt = clock.now()
                lastMenuText = ""
                otherSince = 0L
                clock.sleep(1200)
                return
            }
            if (joined != lastMenuText) { lastMenuText = joined; lastMenuTextAt = now }
            status("Menu: about to tap '${decision.tap.text}'")
            clock.sleep(350)
            return
        }
        lastMenuText = joined; lastMenuTextAt = now
        if (now - otherSince > UNKNOWN_BACK_AFTER_MS && now - lastBackAt > UNKNOWN_BACK_AFTER_MS) {
            lastBackAt = now
            val ok = if (foregroundOk()) hands.back() else false
            log.event("back", "why" to "unknown screen", "detail" to decision.reason, "ok" to ok)
        }
        status("Waiting on screen: ${decision.reason}")
        clock.sleep(700)
    }

    private fun inside(w: OcrWord, cf: CapturedFrame, r: PixelRect): Boolean {
        val x = w.x * cf.frame.width; val y = w.y * cf.frame.height
        return x >= r.left && x <= r.right && y >= r.top && y <= r.bottom
    }

    /** Two consecutive reads with the same board and tray, at least 150 ms apart. */
    private suspend fun waitStable(first: CapturedFrame, firstAnalysis: FrameAnalysis): Pair<CapturedFrame, FrameAnalysis>? {
        var prev = first to firstAnalysis
        val deadline = clock.now() + 3000
        while (clock.now() < deadline) {
            val next = frames.frameAfter(prev.first.capturedAtMs + 150, 2000) ?: return null
            val a = analyzer.analyze(next.frame, excludedRect())
            if (!a.isGameplay) return null
            if (a.signature() == prev.second.signature()) return next to a
            prev = next to a
        }
        status("Waiting for the board to settle")
        return null
    }

    // ---------------------------------------------------------------- playing

    private fun modelFor(w: Int, h: Int): DragModel {
        val key = "drag:${profile.id}:${w}x$h"
        if (key != modelKey || model == null) {
            model = DragModel.fromJson(profile.dragPrior, store.get(key))
            modelKey = key
        }
        return model!!
    }

    private suspend fun playOne(cf: CapturedFrame, a: FrameAnalysis) {
        val read = a.board!!
        val g = a.geometry!!
        val pieces = a.pieces
        val shapes = pieces.map { Shape(it.cells) }
        val board = BoardBits.fromCodes(read.n, read.codes())
        val t0 = clock.now()
        val plan = solver.solve(board, shapes)
        log.event(
            "read", "board" to read.asText(),
            "pieces" to pieces.joinToString(";") { "${it.slot}:${it.shapeKey}" },
            "plan" to plan.moves.joinToString(";") { "${it.piece}@${it.row},${it.col}" },
            "all" to plan.placedAll, "solve_ms" to (clock.now() - t0),
            "pitch" to g.pitch, "x0" to g.x0, "y0" to g.y0,
        )
        recorder.record("static", cf.frame, a, mapOf("plan" to plan.moves.map { listOf(it.piece, it.row, it.col) }))
        if (plan.moves.isEmpty()) {
            status("No piece fits - waiting for the game")
            clock.sleep(1500)
            return
        }
        val mv = plan.moves[0]
        val piece = pieces[mv.piece]
        val shape = shapes[mv.piece]
        status("Placing ${shape.w}x${shape.h} at r${mv.row} c${mv.col} (${placements} placed)")
        val drop = place(cf, a, piece, shape, mv)
        lastActionAt = clock.now()
        when (drop) {
            is Drop.Aborted -> {
                log.event("abort", "reason" to drop.reason)
                return
            }
            is Drop.NotReleased -> {
                fail(drop.reason)
                clock.sleep(400)
                return
            }
            Drop.Released -> Unit
        }
        val verdict = verify(a, board, piece, shape, mv)
        when (verdict) {
            Verdict.OK, Verdict.SURPRISE, Verdict.UNVERIFIED -> {
                placements++; consecutiveFailures = 0
                status("Playing - $placements placed")
            }
            Verdict.MISPLACED -> {
                placements++; misplaced++; consecutiveFailures = 0
                status("Playing - $placements placed (1 off-target)")
            }
            Verdict.PENDING -> status("Playing - $placements placed (re-reading)")
            Verdict.REJECTED -> fail("game rejected the drop")
            Verdict.WRONG -> fail("board changed unexpectedly")
        }
    }

    private fun fail(reason: String) {
        consecutiveFailures++
        lastFailure = reason
        log.event("fail", "reason" to reason, "consecutive" to consecutiveFailures)
        status("Retrying ($consecutiveFailures/$MAX_CONSECUTIVE_FAILURES): $reason")
    }

    private suspend fun place(cf: CapturedFrame, a: FrameAnalysis, piece: TrayPiece, shape: Shape, mv: Placement): Drop {
        val g = a.geometry!!
        val p = g.pitch
        val fw = cf.frame.width.toFloat(); val fh = cf.frame.height.toFloat()
        val m = modelFor(cf.frame.width, cf.frame.height)
        val tx = g.x0 + (mv.col + shape.w / 2f) * p
        val ty = g.y0 + (mv.row + shape.h) * p
        val (dx, dy) = piece.grabPoint()
        fun clampX(v: Float) = v.coerceIn(2f, fw - 3f)
        fun clampY(v: Float) = v.coerceIn(2f, fh - 3f)
        var (fx, fy) = m.fingerFor(dx, dy, tx, ty, p).let { clampX(it.first) to clampY(it.second) }
        val mx = shape.cells.map { it.x + 0.5f }.average().toFloat()
        val my = shape.cells.map { it.y + 0.5f }.average().toFloat()
        val expectedPx = shape.size * HELD_PIXEL_FILL * p * p

        if (!foregroundOk()) return Drop.Aborted("game not in front")
        if (!hands.press(dx, dy)) return Drop.NotReleased("touch-down was cancelled")
        var released = false
        var lastErr: Pair<Float, Float>? = null
        try {
            if (!hands.moveTo(fx, fy, moveMs(dx, dy, fx, fy, p))) return Drop.NotReleased("drag was cancelled")
            for (attempt in 0 until MAX_AIM_ATTEMPTS) {
                if (!foregroundOk()) return Drop.Aborted("game left the front mid-drag")
                val hf = frames.frameAfter(clock.now() + HELD_FRAME_LAG_MS, 1500)
                    ?: return Drop.NotReleased("no frame while holding")
                val (px, py) = m.predict(dx, dy, fx, fy, p)
                val win = PixelRect(
                    (px - shape.w * p / 2 - 1.5f * p).toInt(), (py - shape.h * p - 1.5f * p).toInt(),
                    (px + shape.w * p / 2 + 1.5f * p).toInt(), (py + 1.5f * p).toInt(),
                )
                val held = HeldPieceLocator.locate(cf.frame, hf.frame, piece.colour, win, (g.bottom + 0.2f * p).toInt())
                if (held == null) {
                    log.event("aim", "attempt" to attempt, "held" to "missing", "fx" to fx.toInt(), "fy" to fy.toInt())
                    recorder.record("held_missing", hf.frame, null, mapOf("finger" to listOf(fx, fy), "target" to listOf(tx, ty)))
                    return Drop.NotReleased("held piece not visible")
                }
                val ax = held.cx + (shape.w / 2f - mx) * p
                val ay = held.cy + (shape.h - my) * p
                val ratio = held.count / expectedPx
                // 0.8..1.25: whole piece visible, good enough to train the drag model.
                // 0.55..0.8: some edges blend into the theme (blue levels), centroid still fine to aim with.
                val clean = ratio in 0.8f..1.25f
                val usable = ratio in 0.55f..1.25f
                if (clean) m.add(dx, dy, fx, fy, ax, ay, p)
                val ex = (tx - ax) / p
                val ey = (ty - ay) / p
                log.event(
                    "aim", "attempt" to attempt, "err_c" to ex, "err_r" to ey, "ratio" to ratio, "clean" to clean,
                    "fx" to fx.toInt(), "fy" to fy.toInt(), "gain" to "%.3f/%.3f".format(m.gainX, m.gainY),
                    "lift" to "%.2f/%.2f".format(m.liftX, m.liftY), "n" to m.sampleCount,
                )
                recorder.record("held", hf.frame, null, mapOf(
                    "finger" to listOf(fx, fy), "target" to listOf(tx, ty), "anchor" to listOf(ax, ay),
                    "ratio" to ratio, "clean" to clean, "down" to listOf(dx, dy), "attempt" to attempt,
                ))
                if (usable) lastErr = ex to ey
                if (!usable) {
                    // A line-completion highlight recolours whole rows/columns in the
                    // piece colour, so the centroid is unusable: trust the model.
                    if (ratio > 1.25f && (attempt > 0 || m.sampleCount >= 6)) {
                        released = hands.release()
                        return if (released) Drop.Released else Drop.NotReleased("release was cancelled")
                    }
                    val f = m.fingerFor(dx, dy, tx, ty, p)
                    fx = clampX(f.first); fy = clampY(f.second)
                    if (!hands.moveTo(fx, fy, 120)) return Drop.NotReleased("drag was cancelled")
                    continue
                }
                // Partial pieces (an apple cell does not match the piece colour) bias the centroid,
                // so accept them at snap distance instead of chasing a biased point.
                val tol = if (clean) AIM_TOLERANCE else SNAP_TOLERANCE
                if (abs(ex) < tol && abs(ey) < tol) {
                    released = hands.release()
                    return if (released) Drop.Released else Drop.NotReleased("release was cancelled")
                }
                fx = clampX(fx + ex * p / m.gainX)
                fy = clampY(fy + ey * p / m.gainY)
                if (!hands.moveTo(fx, fy, 120)) return Drop.NotReleased("drag was cancelled")
            }
            // The game snaps a drop to the nearest cell, so under half a cell off still lands right.
            val e = lastErr
            if (e != null && abs(e.first) < SNAP_TOLERANCE && abs(e.second) < SNAP_TOLERANCE) {
                log.event("aim", "release" to "snap", "err_c" to e.first, "err_r" to e.second)
                released = hands.release()
                return if (released) Drop.Released else Drop.NotReleased("release was cancelled")
            }
            return Drop.NotReleased("aim did not converge")
        } finally {
            if (!released) {
                // Put the piece back: return to the tray and lift there.
                runCatching { hands.moveTo(dx, dy, 200) }
                runCatching { hands.release() }
            }
            store.put(modelKey, m.toJson())
        }
    }

    private fun moveMs(x1: Float, y1: Float, x2: Float, y2: Float, p: Float): Long =
        (250 + hypot(x2 - x1, y2 - y1) / p * 60).toLong().coerceIn(250, 700)

    /** Compare the settled board with the expected result of the move. */
    private suspend fun verify(before: FrameAnalysis, board: BoardBits, piece: TrayPiece, shape: Shape, mv: Placement): Verdict {
        clock.sleep(POST_DROP_MS)
        var prev: FrameAnalysis? = null
        var prevAt = clock.now() - 150
        val deadline = clock.now() + SETTLE_TIMEOUT_MS
        var after: FrameAnalysis? = null
        while (clock.now() < deadline) {
            if (!foregroundOk()) {
                log.event("verify", "result" to "unverified", "why" to "left game (ad or level end)")
                return Verdict.UNVERIFIED
            }
            val cf = frames.frameAfter(prevAt + 150, 1500) ?: break
            val a = analyzer.analyze(cf.frame, excludedRect())
            if (!a.isGameplay) {
                // a level-complete/game-over overlay or a refill in progress
                prev = null; prevAt = cf.capturedAtMs
                continue
            }
            if (prev != null && prev.signature() == a.signature()) { after = a; recorder.record("after", cf.frame, a, emptyMap()); break }
            prev = a; prevAt = cf.capturedAtMs
        }
        if (after == null) {
            log.event("verify", "result" to "unverified", "why" to "no settled gameplay frame")
            return Verdict.UNVERIFIED
        }
        val n = board.n
        val obsBefore = BooleanArray(n * n) { (board.obstacles[it / n] shr (it % n)) and 1 == 1 }
        val observed = after.board!!.codes()
        fun occ(codes: IntArray, i: Int) = codes[i] != 0
        fun matches(expected: IntArray) = (0 until n * n).all { obsBefore[it] || occ(expected, it) == occ(observed, it) }
        val beforeCodes = board.toCodes()
        val expected = BoardBits(n, rules.place(board, shape, mv.row, mv.col).blocks, board.obstacles).toCodes()
        // A refill (more pieces than before) means the last piece was used, even if the new
        // set happens to contain the same shape in the same slot.
        val refilled = after.pieces.size > before.pieces.size
        val stillThere = !refilled && after.pieces.any { it.slot == piece.slot && it.shapeKey == piece.shapeKey }
        val verdict = when {
            matches(expected) -> Verdict.OK
            matches(beforeCodes) && stillThere -> Verdict.REJECTED
            // board untouched but the piece is not back in its slot yet: neither
            // a placement nor a failure; the next read decides
            matches(beforeCodes) -> Verdict.PENDING
            // The piece left the tray and every target cell is filled or in a line the move clears:
            // it landed where aimed and the rest is game physics (e.g. apple blocks falling after a
            // clear). Don't search for a "shifted" landing; that would nudge the drag model wrongly.
            !stillThere && landedOnTarget(observed, expected, board, shape, mv) -> Verdict.SURPRISE
            else -> {
                var landed: Pair<Int, Int>? = null
                search@ for (dr in -3..3) for (dc in -3..3) {
                    if (dr == 0 && dc == 0) continue
                    if (!rules.fits(board, shape, mv.row + dr, mv.col + dc)) continue
                    val e = BoardBits(n, rules.place(board, shape, mv.row + dr, mv.col + dc).blocks, board.obstacles).toCodes()
                    if (matches(e)) { landed = dr to dc; break@search }
                }
                if (landed != null) {
                    // landed dr rows / dc columns past the target: the real lift is that much larger
                    model?.nudge(landed.second.toFloat(), landed.first.toFloat())
                    store.put(modelKey, model!!.toJson())
                    log.event("misplaced", "d_row" to landed.first, "d_col" to landed.second)
                    Verdict.MISPLACED
                } else if (!stillThere) {
                    Verdict.SURPRISE
                } else Verdict.WRONG
            }
        }
        val linesExpected = rules.place(board, shape, mv.row, mv.col).linesCleared
        log.event(
            "verify", "result" to verdict.name.lowercase(), "lines" to linesExpected,
            "after" to after.board!!.asText(), "tray" to after.pieces.size,
        )
        return verdict
    }

    private fun landedOnTarget(observed: IntArray, expected: IntArray, board: BoardBits, shape: Shape, mv: Placement): Boolean {
        val n = board.n
        for (cell in shape.cells) {
            val r = mv.row + cell.y; val c = mv.col + cell.x
            if (r !in 0 until n || c !in 0 until n) return false
            val i = r * n + c
            val clearedByMove = expected[i] == 0
            if (!clearedByMove && observed[i] == 0) return false
        }
        return shape.cells.isNotEmpty()
    }

    companion object {
        const val MAX_CONSECUTIVE_FAILURES = 5
        const val MAX_AIM_ATTEMPTS = 4
        const val AIM_TOLERANCE = 0.2f
        const val SNAP_TOLERANCE = 0.4f
        const val HELD_FRAME_LAG_MS = 90L
        const val POST_DROP_MS = 250L
        const val SETTLE_TIMEOUT_MS = 4500L
        const val AD_FIRST_BACK_MS = 2500L
        const val AD_BACK_INTERVAL_MS = 3500L
        const val UNKNOWN_BACK_AFTER_MS = 30_000L

        /** Fraction of a held cell's area that matches the piece colour (measured 0.71). */
        const val HELD_PIXEL_FILL = 0.71f
    }
}
