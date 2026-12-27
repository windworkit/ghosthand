package com.ghosthand.app.agent

import android.graphics.Bitmap
import android.os.SystemClock
import com.ghosthand.app.vision.Ocr
import com.ghosthand.app.vision.OcrResult
import com.ghosthand.app.vision.OcrWord
import com.ghosthand.app.vision.PfImage
import com.ghosthand.app.vision.PfLayout
import com.ghosthand.app.vision.PixelFlowPanel
import com.ghosthand.app.vision.PixelFlowReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/** Plays Pixel Flow! level after level: board, result screens and ads. */
internal class PixelFlowPlayer(
    private val ocr: Ocr,
    private val motor: Motor,
    private val scope: CoroutineScope,
    private val record: (String, Bitmap) -> Unit,
    private val show: (String) -> Unit,
) {
    private var tickAt = 0L
    private fun status(text: String) { PixelFlowLog.add(SystemClock.elapsedRealtime(), text); show(text) }

    private val reader = PixelFlowReader()
    private val guide = PixelFlowGuide()
    private val table = PixelFlowTable(reader)
    private var boardAt = 0L
    private var describedAt = 0L
    private var textJob: Deferred<PfText>? = null
    private var text: PfText? = null
    /** The number at the top, as read for the board now opening; [levelJob] is reading it. */
    private var levelNumber: Int? = null
    private var levelJob: Deferred<Int?>? = null
    private var levelAskedAt = 0L
    /** The number of the level last begun, and what the next one should be: known before it can be read. */
    private var playedNumber: Int? = null
    private var expected: Int? = null
    private val losses = HashMap<String, Int>()
    /** Tries lost in a row at one level. Its name is no help: the number is not always read at once. */
    private var lostTries = 0
    private var lostNumber: Int? = null
    private var lossCounted = false
    private var learned = 0
    private var endingSaved = false
    private var playedName: String? = null

    private var screenJob: Deferred<OcrResult>? = null
    /** The capture [screenJob] is reading. */
    private var screenSeen: PfImage? = null
    private var puzzleSaved = false
    private var asksSaved = false
    private var larger = false
    private var boardUnderAd = 0L
    private var adShots = 0
    private var adSince = 0L

    fun interrupt() { table.refused(SystemClock.elapsedRealtime()) }

    /** Since when a board has been in sight without a level on it. */
    private var openingAt = 0L
    private var layoutAt = 0L
    private var boardInSight = false

    suspend fun step(frame: Bitmap, foreground: String?) {
        val now = SystemClock.elapsedRealtime()
        if (foreground != PixelFlow.PACKAGE) { interrupt(); act(guide.outside(now, foreground, AgentBus.touchedAt)); return }
        guide.inside(now)
        val w = frame.width; val h = frame.height
        if (h <= w) { status("Pixel Flow: use portrait"); return }
        if (now - tickAt > 1000) { tickAt = now; record("tick", frame) }
        val pixels = IntArray(w * h).also { frame.getPixels(it, 0, w, 0, 0, w, h) }
        val im = PfImage(pixels, w, h)
        var layout = reader.findLayout(im, !table.playing)
        boardInSight = layout != null
        if (layout != null && motor.adWindow()) {
            // Android may not announce that an ad closed. A board that stays up settles it.
            if (boardUnderAd == 0L) boardUnderAd = if (guide.adOver) now - 2500 else now
            if (now - boardUnderAd < 2500) layout = null
        } else boardUnderAd = 0
        // Under a booster's banner the board stands elsewhere and nothing may be launched.
        if (layout != null && (PixelFlowPanel.covered(im) || !table.playing && guide.asks(im))) layout = null
        if (layout == null) { if (now - layoutAt > 1_500) openingAt = 0L; between(im, frame, now); return }
        layoutAt = now
        // A page can look like a board. A real one opens within a moment; what does not is looked at as a page too.
        if (table.playing) openingAt = 0L else if (openingAt == 0L) openingAt = now
        val doubtful = openingAt != 0L && now - openingAt > OPENING_MS
        if (!doubtful) {
            guide.board(now, motor.adWindow()); screenJob = null; screenSeen = null; puzzleSaved = false
            boardAt = now
        }
        play(im, frame, layout, AgentBus.lastFrameAtMs)
        if (doubtful && !table.playing) between(im, frame, now)
    }

    // ---- the board ----------------------------------------------------------------------------

    private suspend fun play(im: PfImage, frame: Bitmap, l: PfLayout, now: Long) {
        textJob?.let { if (it.isCompleted) { text = runCatching { it.await() }.getOrNull() ?: text; textJob = null } }
        levelJob?.let { if (it.isCompleted) { levelNumber = it.await(); levelJob = null; if (table.playing) playedNumber = levelNumber ?: playedNumber } }
        if (!table.playing && levelNumber == null) {
            if (levelJob == null) { levelJob = scope.async { readLevel(frame) }; if (levelAskedAt == 0L) levelAskedAt = now }
            // Only right after the bot's start is there nothing to go by; then the reading is worth a moment.
            if (expected == null && now - levelAskedAt < 1500) { status("Pixel Flow: reading level"); return }
        }
        val number = levelNumber ?: expected
        // The owner's wish: a level is tried without boosters until it was lost twice.
        table.mayHelp = lostTries >= HELP_AFTER
        when (val o = table.step(im, l, now, text, number)) {
            is PixelFlowTable.Out.Say -> status(o.text)
            is PixelFlowTable.Out.Tap ->
            {
                PixelFlowLog.add(now, "TAP ${o.text} | ${table.describe()}")
                if (motor.isFrameFresh() && motor.tapGame(o.x, o.y, PixelFlow.PACKAGE)) status(o.text) else table.unsent(now)
            }
            is PixelFlowTable.Out.Stuck -> {
                // End the attempt, so the retry can use what was learned.
                val name = table.levelName ?: ""
                if ((losses[name] ?: 0) >= MAX_LOSSES) status("$name: stuck, needs you")
                else { record("stuck", frame); status("$name: no safe move, ending attempt"); motor.tapGame(o.x, o.y, PixelFlow.PACKAGE) }
            }
        }
        if (now - describedAt > 1000) { describedAt = now; PixelFlowLog.add(now, table.describe()) }
        if (table.started) {
            lossCounted = false; endingSaved = false; text = null; textJob = null; playedName = table.levelName; levelNumber = null
            playedNumber = number; expected = number; levelAskedAt = 0
            if (number != null) { if (lostNumber != null && lostNumber != number) lostTries = 0; lostNumber = number }
            PixelFlowLog.add(now, "START ${table.levelName} $l")
            android.util.Log.i(TAG, "start ${table.levelName} layout=$l")
            record("level", frame)
        }
        if (textJob == null && table.wantsText(now)) {
            val y0 = (l.slotY - 170 * l.u).toInt().coerceIn(0, frame.height - 2)
            val y1 = (l.slotY + 480 * l.u).toInt().coerceIn(y0 + 1, frame.height)
            val pill = motor.overlay(frame.width, frame.height)
            textJob = scope.async {
                val crop = Bitmap.createBitmap(frame, 0, y0, frame.width, y1 - y0)
                val k = (y1 - y0).toFloat() / frame.height
                val words = ocr.recognize(crop).words.map { it.copy(y = y0.toFloat() / frame.height + it.y * k, h = it.h * k) }
                PfText(PixelFlowMenus.ownStatusRemoved(words, pill, frame.width, frame.height), now)
            }
        }
    }

    /** The level's name stands at the top; reading only that strip is several times faster than the whole screen. */
    private suspend fun readLevel(frame: Bitmap): Int? {
        val strip = Bitmap.createBitmap(frame, 0, 0, frame.width, frame.height * 14 / 100)
        val pill = motor.overlay(frame.width, frame.height)
        val lines = ocr.recognize(strip).lines.map { it.copy(y = it.y * strip.height / frame.height, h = it.h * strip.height / frame.height) }
        return PixelFlowMenus.level(PixelFlowMenus.ownStatusRemoved(lines, pill, frame.width, frame.height))
    }

    // ---- result screens, popups, ads -----------------------------------------------------------

    private suspend fun between(im: PfImage, frame: Bitmap, now: Long) {
        // A passing effect can hide the board for a moment; the launch in progress still counts.
        if (now - boardAt > PixelFlowTable.BLIND_MS) table.refused(now)
        val v = PixelFlowGuide.View(now, im, motor.adWindow(), motor.overlay(im.w, im.h), boardInSight, motor::controls)
        // The board went away with cubes left: keep what led to it, whatever the next screen says.
        if (table.playing && table.cubesLeft > 0 && !endingSaved && now - boardAt > 1500 && !v.adWindow) { endingSaved = true; record("loss", frame) }

        val seen = guide.frame(v)
        // An ad that keeps its way out to itself is kept to look at: a picture after 7, 15 and 31 seconds.
        if (!v.adWindow) { adSince = 0L; adShots = 0 } else if (adSince == 0L) adSince = now
        else if (adShots < 3 && now - adSince > (8_000L shl adShots) - 1_000) { adShots++; record("ad", frame) }
        val job = screenJob
        val read = screenSeen
        val done = job != null && job.isCompleted
        if (job == null || done) {
            screenSeen = im
            // The outlined letters are read better when larger: every other try while nothing makes sense.
            larger = !larger && guide.struggling(now)
            val zoom = larger
            screenJob = scope.async { if (zoom) readLarger(frame) else ocr.recognize(frame) }
        }
        // Pixels were enough. The words of an older screen must not add a second tap to that.
        if (seen is PixelFlowGuide.Act.Tap) { act(seen); return }
        if (done && read != null) {
            val text = job!!.await()
            val next = guide.words(v, read, text.lines, text.words)
            if (guide.lost && !lossCounted) {
                lossCounted = true
                playedName?.let {
                    // A try that showed pigs not seen before makes the next one better, so it counts as less.
                    losses.merge(it, if (table.learned > learned) 1 else 2, Int::plus)
                }
                lostTries++
                learned = table.learned; record("loss", frame)
            }
            // What made it stop has to be seen afterwards, or a page taken for a consent form stays a riddle.
            val asks = (next as? PixelFlowGuide.Act.Say)?.text?.startsWith("Needs you: consent") == true
            if (asks != asksSaved) { asksSaved = asks; if (asks) {
                record("unknown", frame)
                val said = text.lines.joinToString(" | ") { it.text }
                PixelFlowLog.add(now, "consent screen: $said"); android.util.Log.i(TAG, "consent screen: $said")
            } }
            if (guide.puzzled != puzzleSaved) { puzzleSaved = guide.puzzled; if (puzzleSaved) {
                record("unknown", frame)
                val said = text.lines.joinToString(" | ") { "${it.text}@%.2f,%.2f".format(it.x, it.y) }
                PixelFlowLog.add(now, "unknown screen: $said"); android.util.Log.i(TAG, "unknown screen: $said")
            } }
            // An ad is judged on every capture; its Back has just been given if one was due.
            act(if (seen is PixelFlowGuide.Act.Back) seen else next)
        } else act(seen)
    }

    /** The part where cards, banners and buttons stand, enlarged; places are given for the whole screen. */
    private suspend fun readLarger(frame: Bitmap): OcrResult {
        val y0 = frame.height * 3 / 10; val rows = frame.height * 13 / 20
        val part = Bitmap.createBitmap(frame, 0, y0, frame.width, rows)
        val big = Bitmap.createScaledBitmap(part, frame.width * 3 / 2, rows * 3 / 2, true)
        val r = ocr.recognize(big)
        fun back(l: List<OcrWord>) = l.map { it.copy(y = (y0 + it.y * rows) / frame.height, h = it.h * rows / frame.height) }
        return OcrResult(back(r.words), back(r.lines))
    }

    private suspend fun act(a: PixelFlowGuide.Act?) {
        when (a) {
            null -> {}
            is PixelFlowGuide.Act.Say -> status(a.text)
            PixelFlowGuide.Act.Back -> { status("Pixel Flow: back"); motor.back() }
            PixelFlowGuide.Act.Restart -> { status("Pixel Flow: starting the game afresh"); motor.restart(PixelFlow.PACKAGE) }
            PixelFlowGuide.Act.Reopen -> { status("Pixel Flow: back to the game"); motor.reopen(PixelFlow.PACKAGE) }
            is PixelFlowGuide.Act.Tap -> if (motor.tapGame(a.x, a.y, PixelFlow.PACKAGE)) {
                status(if (a.name.startsWith("Ad:")) a.name else "Pixel Flow: ${a.name}")
                PixelFlowLog.add(SystemClock.elapsedRealtime(), "pressed ${a.name} at %.3f %.3f".format(a.x, a.y))
                // A lesson goes on with the same level; any other page means the level is over.
                if (a.name !in STAYS && !a.name.startsWith("Ad:")) {
                    if (a.name == "Next") playedName?.let { losses.remove(it) }.also { lostTries = 0; lostNumber = null }
                    if (table.playing) expected = playedNumber?.let { if (a.name == "Next") it + 1 else it }
                    table.leave(); levelNumber = null; levelJob = null; levelAskedAt = 0
                }
            }
        }
    }

    companion object {
        private const val TAG = "GhostHandPixelFlow"
        private const val OPENING_MS = 2_000L
        /** Three tries that taught nothing, or six that did. */
        private const val MAX_LOSSES = 6
        private const val HELP_AFTER = 2
        private val STAYS = setOf("lesson", "Use booster", "Close dialog")
    }
}
