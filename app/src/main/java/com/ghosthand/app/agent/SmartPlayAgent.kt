package com.ghosthand.app.agent

import com.ghosthand.app.game.GameProfile
import com.ghosthand.app.solver.BoardBits
import com.ghosthand.app.solver.MoveSolver
import com.ghosthand.app.solver.Placement
import com.ghosthand.app.solver.Rules
import com.ghosthand.app.solver.Shape
import com.ghosthand.app.vision.Frame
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
    private val accessibilityControls: AccessibilityControlSource? = null,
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
    private var adCloseSeen = ""
    /** A close location is attempted at most once per ad session. */
    private val adCloseAttempted = mutableSetOf<String>()
    private enum class LevelProgressionState { IDLE, CONFIRMING_COMPLETION, BLOCKED_COMPLETION, WAITING_FOR_NEXT_LEVEL }
    private var levelProgressionState = LevelProgressionState.IDLE
    private var completionCandidateSignature = ""
    private var completionCandidateSince = 0L
    private var blockedCompletionSince = 0L
    private var blockedCompletionReason = ""
    private var levelTransitionStartedAt = 0L
    /** Move (slot:shape:row:col) the game rejected last time; its retry drops open-loop on the prior. */
    private var lastRejected = ""
    /** Set when an ad close tap opened another app; cleared when gameplay resumes. */
    private var adCloseBanned = false
    private var boardSince = 0L
    private var lastAdRecordAt = 0L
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
                handleAd(fg)?.let { return stop(it) }
                continue
            }
            adSince = 0L
            val cf = frames.frameAfter(lastActionAt + 120, 3000)
            if (cf == null) {
                val now = clock.now()
                when (levelProgressionState) {
                    LevelProgressionState.WAITING_FOR_NEXT_LEVEL ->
                        if (now - levelTransitionStartedAt >= LEVEL_START_TIMEOUT_MS) {
                            return stop("screen frames stopped before the next playable level was recognised")
                        }
                    LevelProgressionState.CONFIRMING_COMPLETION ->
                        if (now - completionCandidateSince >= COMPLETION_BLOCK_TIMEOUT_MS) {
                            return stop("screen frames stopped while confirming the completion Continue button")
                        }
                    LevelProgressionState.BLOCKED_COMPLETION ->
                        if (blockedCompletionSince != 0L &&
                            now - blockedCompletionSince >= COMPLETION_BLOCK_TIMEOUT_MS
                        ) {
                            return stop("screen frames stopped while the completion overlay remained unsafe: $blockedCompletionReason")
                        }
                    LevelProgressionState.IDLE -> Unit
                }
                status("Waiting for screen frames")
                continue
            }
            val a = analyzer.analyze(cf.frame, excludedRect())

            // Never return to board analysis after Continue until a stable, full-size playable level
            // (including all three crisp tray pieces) has actually appeared.
            if (levelProgressionState == LevelProgressionState.WAITING_FOR_NEXT_LEVEL) {
                if (!hands.isAligned(cf.frame.width, cf.frame.height)) {
                    if (clock.now() - levelTransitionStartedAt >= LEVEL_START_TIMEOUT_MS) {
                        return stop("display alignment did not stabilise while verifying the next playable level")
                    }
                    status("Continue tapped once - waiting for display alignment before verifying the next level")
                    clock.sleep(450)
                    continue
                }
                if (isPlayableNextLevel(a, cf.frame)) {
                    val settled = waitStable(cf, a)
                    if (settled != null && isPlayableNextLevel(settled.second, settled.first.frame)) {
                        val waited = clock.now() - levelTransitionStartedAt
                        levelProgressionState = LevelProgressionState.IDLE
                        levelTransitionStartedAt = 0L
                        blockedCompletionSince = 0L
                        blockedCompletionReason = ""
                        otherSince = 0L
                        boardSince = 0L
                        log.event("level_transition_verified", "waited_ms" to waited,
                            "board_width_ratio" to ((settled.second.geometry!!.n * settled.second.geometry!!.pitch) / settled.first.frame.width),
                            "tray_pieces" to settled.second.pieces.size)
                        status("Next level loaded - resuming Smart Play")
                        adCloseBanned = false
                        adCloseAttempted.clear()
                        adCloseSeen = ""
                        playOne(settled.first, settled.second)
                        if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                            return stop("$MAX_CONSECUTIVE_FAILURES drops failed in a row ($lastFailure)")
                        }
                        continue
                    }
                }
                if (clock.now() - levelTransitionStartedAt >= LEVEL_START_TIMEOUT_MS) {
                    return stop("next playable level was not recognised within 30 seconds after Continue")
                }
                status("Continue tapped once - waiting for the next playable level")
                clock.sleep(450)
                continue
            }

            // A decorative mini-board is never allowed into Smart Play, even when OCR is unavailable.
            val geometry = a.geometry
            val miniatureProgressGraphic = geometry != null &&
                LevelCompleteDetector.isMiniatureProgressBoard(cf.frame, geometry, profile.boardSize)
            if (miniatureProgressGraphic) {
                val assessment = LevelCompleteDetector.assessMiniatureProgressGraphic(
                    cf.frame, geometry!!, if (text == null) null else readVisibleText(cf),
                    profile, excludedRect()
                )
                when (assessment) {
                    is LevelCompleteDetector.Assessment.Ready -> {
                        val failure = considerLevelCompletion(cf, assessment.target)
                        if (failure != null) return stop(failure)
                    }
                    is LevelCompleteDetector.Assessment.Blocked -> {
                        val failure = deferUnsafeCompletion(
                            assessment.reason,
                            "Waiting: miniature completion graphic is not safe to activate (${assessment.reason})"
                        )
                        if (failure != null) return stop(failure)
                        clock.sleep(450)
                    }
                    LevelCompleteDetector.Assessment.NotCompletion ->
                        error("miniature graphic must be classified before gameplay")
                }
                continue
            } else if (levelProgressionState != LevelProgressionState.IDLE) {
                levelProgressionState = LevelProgressionState.IDLE
                completionCandidateSignature = ""
                completionCandidateSince = 0L
                blockedCompletionSince = 0L
                blockedCompletionReason = ""
            }

            // Preserve the generic coordinate safety gate for ordinary gameplay and other menus,
            // but only after giving miniature completion art its own bounded diagnostic path.
            if (!hands.isAligned(cf.frame.width, cf.frame.height)) {
                status("Display changing - waiting")
                clock.sleep(500)
                continue
            }

            if (!a.isGameplay) {
                handleOtherScreen(cf, a)?.let { return stop(it) }
                continue
            }
            otherSince = 0L
            boardSince = 0L
            val settled = waitStable(cf, a) ?: continue
            adCloseBanned = false
            adCloseAttempted.clear()
            adCloseSeen = ""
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

    private suspend fun handleAd(fg: ForegroundState): String? {
        val now = clock.now()
        if (adSince == 0L) {
            adSince = now
            adCloseSeen = ""
            adCloseAttempted.clear()
            log.event("ad", "activity" to fg.activity)
        }
        val waited = now - adSince
        if (waited >= AD_STOP_MS) return "ad would not close after ${waited / 1000}s"
        // Back closes most interstitials once their timer allows it.
        if (waited >= AD_FIRST_BACK_MS && now - lastBackAt >= AD_BACK_INTERVAL_MS) {
            lastBackAt = now
            val ok = hands.back()
            log.event("back", "why" to "ad", "ok" to ok, "after_ms" to waited)
        }
        if (waited >= AD_CLOSE_X_AFTER_MS) {
            frames.frameAfter(now, 1500)?.let { if (tryAdClose(it)) return null }
        }
        status("Ad on screen - Back, then only its close (X) button")
        clock.sleep(400)
        return null
    }

    /** Taps only a positively identified top-corner close control, after two matching looks. */
    private suspend fun tryAdClose(cf: CapturedFrame): Boolean {
        if (adCloseBanned || !hands.isAligned(cf.frame.width, cf.frame.height)) return false
        val ex = excludedRect()
        val control = runCatching {
            accessibilityControls?.candidates().orEmpty().let {
                CloseButtons.adCloseControl(it, cf.frame.width, cf.frame.height)
            }
        }.getOrNull()
        // Close controls live inside the top band that is ignored for ordinary game-menu OCR.
        // Keep the top-corner text here; the strict exact-label/corner test and countdown veto apply.
        val visibleWords = text?.let { reader ->
            reader.read(cf.frame).filter { w -> ex == null || !inside(w, cf, ex) }
        }.orEmpty()
        // A visible countdown means a close glyph/word may still be disabled. Never infer that
        // its timer has expired from elapsed wall time; wait until the countdown disappears.
        if (hasVisibleAdCountdown(visibleWords)) {
            adCloseSeen = ""
            status("Ad timer visible - waiting for its legitimate close control")
            return false
        }
        val word = CloseButtons.adClose(visibleWords)
        val (x, y, what) = when {
            control != null -> Triple(control.x, control.y, control.evidence)
            word != null -> Triple(word.x * cf.frame.width, word.y * cf.frame.height, "text '${word.text}'")
            else -> CloseIconFinder.find(cf.frame, ex)?.let { Triple(it.x, it.y, "icon ${it.kind} ${it.size}px") }
                ?: run { adCloseSeen = ""; return false }
        }

        // Same spot in two consecutive looks, and never retry that spot within this ad session.
        val key = "${(x / 10).toInt()},${(y / 10).toInt()}"
        if (key in adCloseAttempted) { adCloseSeen = ""; return false }
        if (key != adCloseSeen) {
            adCloseSeen = key
            recorder.record("ad_close_candidate", cf.frame, null, mapOf("tap" to listOf(x, y), "what" to what))
            return false
        }
        val before = foreground.current()
        if (before.packageName != profile.packageName) { adCloseSeen = ""; return false }
        val ok = hands.tap(x, y)
        adCloseAttempted += key
        adCloseSeen = ""
        lastActionAt = clock.now()
        log.event("ad_close", "what" to what, "x" to x.toInt(), "y" to y.toInt(), "ok" to ok)
        recorder.record("ad_close", cf.frame, null, mapOf("tap" to listOf(x, y), "what" to what))
        if (!ok) return false

        clock.sleep(1500)
        // If the alleged close opened an external app/store, return once and ban all further taps.
        val afterForeground = foreground.current()
        if (afterForeground.packageName != profile.packageName) {
            val back = hands.back()
            adCloseBanned = true
            log.event("ad_close_opened_app", "pkg" to afterForeground.packageName, "back" to back)
            clock.sleep(800)
            return false
        }
        if (afterForeground.activity != null && afterForeground.activity !in profile.gameActivities) {
            log.event("ad_close_not_dismissed", "activity" to afterForeground.activity)
            return false
        }

        val after = frames.frameAfter(clock.now(), 3000) ?: return false
        if (!isRecognizedGameSurface(after)) {
            log.event("ad_close_not_verified", "activity" to afterForeground.activity)
            return false
        }
        log.event("ad_close_verified", "what" to what)
        return true
    }

    /** A close tap is successful only when a stable, recognisable game screen has returned. */
    private suspend fun isRecognizedGameSurface(cf: CapturedFrame): Boolean {
        if (!foregroundOk()) return false
        val analysis = analyzer.analyze(cf.frame, excludedRect())
        val visible = readVisibleText(cf)
        if (hasAdCallToAction(visible)) return false
        if (analysis.isGameplay) {
            val settled = waitStable(cf, analysis) ?: return false
            if (!foregroundOk()) return false
            return !hasAdCallToAction(readVisibleText(settled.first))
        }

        val values = visible.map { it.text.lowercase().trim() }
        val mainMenu = values.any { MenuPolicy.containsWord(it, "play level") }
        val gameOver = values.any { MenuPolicy.containsWord(it, "so close") } &&
            values.any { MenuPolicy.containsWord(it, "retry") }
        val levelComplete = MenuPolicy.isLevelComplete(visible, profile) &&
            values.any { MenuPolicy.containsWord(it, "continue") }
        if (!mainMenu && !gameOver && !levelComplete) return false

        val next = frames.frameAfter(cf.capturedAtMs + 200, 1500) ?: return false
        if (!foregroundOk()) return false
        val nextVisible = readVisibleText(next)
        if (hasAdCallToAction(nextVisible)) return false
        return visible.joinToString("|") { it.text.lowercase().trim() } ==
            nextVisible.joinToString("|") { it.text.lowercase().trim() }
    }

    private suspend fun readVisibleText(cf: CapturedFrame): List<OcrWord> {
        val ex = excludedRect()
        return text?.read(cf.frame)?.filter { w ->
            (ex == null || !inside(w, cf, ex)) && w.y >= TOP_BANNER_FRAC
        }.orEmpty()
    }

    private fun deferUnsafeCompletion(reason: String, statusText: String): String? {
        if (blockedCompletionSince == 0L) blockedCompletionSince = clock.now()
        levelProgressionState = LevelProgressionState.BLOCKED_COMPLETION
        blockedCompletionReason = reason
        completionCandidateSignature = ""
        status(statusText)
        return if (clock.now() - blockedCompletionSince >= COMPLETION_BLOCK_TIMEOUT_MS) {
            "completion overlay remained unsafe: $blockedCompletionReason"
        } else {
            null
        }
    }

    /** Require two separated observations and a fresh final frame before the one permitted tap. */
    private suspend fun considerLevelCompletion(cf: CapturedFrame, target: LevelCompleteDetector.Target): String? {
        val now = clock.now()
        if (blockedCompletionSince != 0L && now - blockedCompletionSince >= COMPLETION_BLOCK_TIMEOUT_MS) {
            return "completion overlay remained unsafe: $blockedCompletionReason"
        }
        val signature = target.signature(cf.frame.width, cf.frame.height)
        if (levelProgressionState != LevelProgressionState.CONFIRMING_COMPLETION ||
            signature != completionCandidateSignature
        ) {
            levelProgressionState = LevelProgressionState.CONFIRMING_COMPLETION
            completionCandidateSignature = signature
            completionCandidateSince = now
            status("Confirming Woodoku Blast level completion")
            clock.sleep(COMPLETION_CONFIRM_INTERVAL_MS)
            return null
        }
        if (now - completionCandidateSince < COMPLETION_CONFIRM_INTERVAL_MS) {
            status("Confirming Woodoku Blast level completion")
            clock.sleep(250)
            return null
        }

        val fresh = frames.frameAfter(cf.capturedAtMs + 150, 2000)
            ?: return "could not obtain a fresh frame to verify the Continue button"
        if (!hands.isAligned(fresh.frame.width, fresh.frame.height)) {
            return deferUnsafeCompletion(
                "display and captured-frame coordinates are not aligned",
                "Waiting: completion button coordinates are not aligned"
            )
        }
        val freshAnalysis = analyzer.analyze(fresh.frame, excludedRect())
        val freshAssessment = freshAnalysis.geometry?.let { geometry ->
            LevelCompleteDetector.assess(fresh.frame, geometry, readVisibleText(fresh), profile, excludedRect())
        } ?: LevelCompleteDetector.Assessment.NotCompletion
        val freshTarget = (freshAssessment as? LevelCompleteDetector.Assessment.Ready)?.target
        if (freshTarget == null || !target.sameButton(freshTarget, fresh.frame.width, fresh.frame.height)) {
            val reason = when (freshAssessment) {
                is LevelCompleteDetector.Assessment.Blocked -> freshAssessment.reason
                else -> "the same green Continue button was not visible in the fresh frame"
            }
            return deferUnsafeCompletion(reason, "Waiting: Continue button changed or disappeared before tapping")
        }
        if (!foregroundOk()) {
            return deferUnsafeCompletion(
                "Woodoku Blast is no longer the foreground activity",
                "Waiting: Woodoku Blast is not in the foreground"
            )
        }

        // Enter the transition lock before dispatch so a failed or ignored gesture cannot be retried.
        levelProgressionState = LevelProgressionState.WAITING_FOR_NEXT_LEVEL
        levelTransitionStartedAt = clock.now()
        blockedCompletionSince = 0L
        blockedCompletionReason = ""
        completionCandidateSignature = ""
        val x = freshTarget.centerX
        val y = freshTarget.centerY
        val tapAccepted = hands.tap(x, y)
        lastActionAt = clock.now()
        log.event("level_continue_tap", "x" to x.toInt(), "y" to y.toInt(),
            "target" to "green_continue", "ok" to tapAccepted)
        recorder.record("level_continue_tap", fresh.frame, freshAnalysis,
            mapOf("tap" to listOf(x, y), "target" to "green_continue"))
        if (!tapAccepted) {
            return "Android did not accept the single level-completion Continue tap; no retry was sent"
        }
        status("Continue tapped once - verifying next playable level")
        clock.sleep(800)
        return null
    }

    private fun isPlayableNextLevel(a: FrameAnalysis, frame: Frame): Boolean {
        val geometry = a.geometry ?: return false
        if (!a.isGameplay || a.board == null || a.tray == null) return false
        if (geometry.n != profile.boardSize || a.pieces.size != profile.traySlots ||
            a.pieces.any { !it.crisp }
        ) return false
        val boardWidthRatio = geometry.n * geometry.pitch / frame.width
        val boardCentreX = (geometry.x0 + geometry.right) / 2f / frame.width
        return boardWidthRatio in 0.80f..1.05f && boardCentreX in 0.42f..0.58f
    }

    private fun hasAdCallToAction(lines: List<OcrWord>): Boolean {
        // OCR may split a two-word CTA into separate boxes ("Open" + "Store"), so match the
        // combined visible text rather than requiring an exact phrase inside one OCR box.
        val joined = lines.joinToString(" ") { it.text.lowercase().trim() }
        return AD_WORDS.any { MenuPolicy.containsWord(joined, it) }
    }

    private fun hasVisibleAdCountdown(lines: List<OcrWord>): Boolean =
        lines.any { line ->
            val value = line.text.trim().lowercase()
            value.matches(Regex("\\d{1,2}")) ||
                value.matches(Regex("\\d{1,2}:\\d{2}")) ||
                value.matches(Regex("in\\s+\\d{1,2}"))
        }

    private suspend fun handleOtherScreen(cf: CapturedFrame, a: FrameAnalysis): String? {
        val now = clock.now()
        if (otherSince == 0L) {
            otherSince = now
            log.event("screen", "kind" to "other", "why" to a.problem)
            recorder.record("other", cf.frame, a, mapOf("problem" to a.problem))
        }
        val waited = now - otherSince
        // Board visible but not playable right now (refill/clear animation, a piece the tray
        // reader can't make out). Never press Back here: in-game it opens "Return home?".
        if (a.geometry != null && waited > AD_WORDS_CHECK_MS && text != null && looksLikeAd(cf)) {
            log.event("screen", "kind" to "ad_with_grid", "why" to a.problem)
            return handleNoBoardScreen(cf, a, now, waited)
        }
        if (a.geometry == null) boardSince = 0L else if (boardSince == 0L) boardSince = now
        if (a.geometry != null) {
            // time with a board on screen, not since the non-game screen began (an ad before a
            // splash screen must not use up the board's patience)
            if (now - boardSince > BOARD_UNREADABLE_STOP_MS) {
                recorder.record("unreadable", cf.frame, a, mapOf("problem" to a.problem))
                return "can't read this board (${a.problem})"
            }
            status("Waiting: ${a.problem}")
            clock.sleep(250)
            return null
        }
        return handleNoBoardScreen(cf, a, now, waited)
    }

    private var adWordsCheckedAt = 0L
    private var adWordsResult = false

    /** Ad words on screen (OCR at most every 3 s). */
    private suspend fun looksLikeAd(cf: CapturedFrame): Boolean {
        val now = clock.now()
        if (now - adWordsCheckedAt < 3000) return adWordsResult
        adWordsCheckedAt = now
        val ex = excludedRect()
        val words = text!!.read(cf.frame).filter { (ex == null || !inside(it, cf, ex)) && it.y >= TOP_BANNER_FRAC }
        adWordsResult = hasAdCallToAction(words)
        return adWordsResult
    }

    private suspend fun handleNoBoardScreen(cf: CapturedFrame, a: FrameAnalysis, now: Long, waited: Long): String? {
        if (now - lastAdRecordAt > 10_000) { lastAdRecordAt = now; recorder.record("ad_wait", cf.frame, a, mapOf("waited_ms" to waited)) }
        if (waited >= SCREEN_STUCK_STOP_MS) return "stuck on a screen it can't handle (${a.problem})"
        val reader = text
        if (reader == null) { status("Not a game screen: ${a.problem}"); clock.sleep(800); return null }
        val ex = excludedRect()
        val all = reader.read(cf.frame).filter { w -> ex == null || !inside(w, cf, ex) }
        // The banner ad strip at the top shows prices/brands; it must not veto or offer taps.
        val lines = all.filter { it.y >= TOP_BANNER_FRAC }
        val joined = lines.joinToString("|") { it.text }
        val lowerAll = lines.map { it to it.text.lowercase() }
        val adTextVisible = hasAdCallToAction(lines)

        // The game's own leave/quit dialog: close it with its icon, never confirm it.
        val dlgTitle = lowerAll.firstOrNull { (_, t) -> profile.dismissDialogPhrases.any { MenuPolicy.containsWord(t, it) } }?.first
        if (dlgTitle != null) {
            val colour = profile.dialogCloseColour ?: return "a quit dialog is open and this game has no known close button"
            val xy = CloseButtons.dialogClose(cf.frame, dlgTitle, colour)
            if (xy == null) {
                if (waited > DIALOG_STOP_MS) return "can't find the close button of '${dlgTitle.text}'"
                status("Dialog '${dlgTitle.text}' - looking for its close button")
                clock.sleep(400)
                return null
            }
            if (joined == lastMenuText && now - lastMenuTextAt >= 600 && foregroundOk()) {
                val ok = hands.tap(xy.first, xy.second)
                log.event("dialog_close", "title" to dlgTitle.text, "x" to xy.first.toInt(), "y" to xy.second.toInt(), "ok" to ok)
                recorder.record("dialog_close", cf.frame, a, mapOf("tap" to listOf(xy.first, xy.second)))
                status("Closed dialog '${dlgTitle.text}'")
                lastActionAt = clock.now(); lastMenuText = ""; otherSince = 0L
                clock.sleep(1000)
                return null
            }
            if (joined != lastMenuText) { lastMenuText = joined; lastMenuTextAt = now }
            status("Dialog '${dlgTitle.text}' - closing it")
            clock.sleep(350)
            return null
        }

        val decision = MenuPolicy.decide(lines, profile)
        if (!adTextVisible && (
                MenuPolicy.hasProfileScreenVeto(lines, profile) ||
                    MenuPolicy.hasUnconfirmedContinuation(lines, profile)
            )
        ) {
            status("Waiting: screen is not confirmed as a safe menu")
            clock.sleep(600)
            return null
        }
        // Explicit ad CTAs make the entire screen non-interactive, even if OCR also sees
        // a word that happens to be on the game's menu allowlist.
        if (decision.tap != null && levelProgressionState == LevelProgressionState.IDLE && !adTextVisible) {
            // Only tap a screen that shows the same text twice (not mid-transition).
            if (joined == lastMenuText && now - lastMenuTextAt >= 600) {
                if (!foregroundOk()) return null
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
                return null
            }
            if (joined != lastMenuText) { lastMenuText = joined; lastMenuTextAt = now }
            status("Menu: about to tap '${decision.tap.text}'")
            clock.sleep(350)
            return null
        }
        lastMenuText = joined; lastMenuTextAt = now
        // Screen dimmed with nothing to read (e.g. the phone dimming before sleep): just wait.
        if (a.problem == "screen dimmed by a dialog" && lines.isEmpty()) {
            status("Screen dimmed - waiting")
            clock.sleep(700)
            return null
        }
        // No board and nothing we may tap: most often an ad drawn inside the game's own window.
        // Back first; after a while its own corner close control (user rule), nothing else.
        if (waited >= OTHER_FIRST_BACK_MS && now - lastBackAt >= OTHER_BACK_INTERVAL_MS) {
            lastBackAt = now
            val ok = if (foregroundOk()) hands.back() else false
            log.event("back", "why" to "unknown screen", "detail" to decision.reason, "ok" to ok)
        }
        if (waited >= AD_CLOSE_X_AFTER_MS && tryAdClose(cf)) { otherSince = 0L; return null }
        status("Not a game screen (${decision.reason}) - Back, then only an ad's close button")
        clock.sleep(600)
        return null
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
        // v2: v1 models were corrupted on device by line-tinted "clean" reads and a whole-cell nudge.
        val key = "drag2:${profile.id}:${w}x$h"
        if (key != modelKey || model == null) {
            model = if (LEARN_DRAG_MODEL) DragModel.fromJson(profile.dragPrior, store.get(key)) else DragModel(profile.dragPrior)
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
        val moveKey = "${piece.slot}:${piece.shapeKey}:${mv.row}:${mv.col}"
        val drop = place(cf, a, piece, shape, mv, board, openLoop = moveKey == lastRejected)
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
            Verdict.REJECTED -> { lastRejected = moveKey; fail("game rejected the drop") }
            Verdict.WRONG -> fail("board changed unexpectedly")
        }
    }

    private fun fail(reason: String) {
        consecutiveFailures++
        lastFailure = reason
        log.event("fail", "reason" to reason, "consecutive" to consecutiveFailures)
        status("Retrying ($consecutiveFailures/$MAX_CONSECUTIVE_FAILURES): $reason")
    }

    private suspend fun place(cf: CapturedFrame, a: FrameAnalysis, piece: TrayPiece, shape: Shape, mv: Placement, board: BoardBits, openLoop: Boolean = false): Drop {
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
        var lastErrFinger: Pair<Float, Float>? = null
        var bestRatio = 0f
        // Lines this move completes (pre-clear board), for the game's line-highlight preview.
        val n = board.n
        val full = (1 shl n) - 1
        val after = board.blocks.copyOf().also { b -> for (i in 0 until shape.h) b[mv.row + i] = b[mv.row + i] or (shape.rows[i] shl mv.col) }
        var hlRows = 0
        for (r in 0 until n) if (after[r] == full) hlRows = hlRows or (1 shl r)
        var hlCols = full
        for (r in 0 until n) hlCols = hlCols and after[r]
        val pieceCells = shape.cells.map { (mv.row + it.y) * n + mv.col + it.x }.toSet()
        try {
            if (!hands.moveTo(fx, fy, moveMs(dx, dy, fx, fy, p))) return Drop.NotReleased("drag was cancelled")
            if (openLoop) {
                // Closed-loop aim got this exact move rejected: drop on the calibrated prior.
                clock.sleep(HELD_FRAME_LAG_MS)
                log.event("aim", "release" to "open_loop", "why" to "retry after rejection")
                released = hands.release()
                return if (released) Drop.Released else Drop.NotReleased("release was cancelled")
            }
            for (attempt in 0 until MAX_AIM_ATTEMPTS) {
                if (!foregroundOk()) return Drop.Aborted("game left the front mid-drag")
                val hf = frames.frameAfter(clock.now() + HELD_FRAME_LAG_MS, 1500)
                    ?: return Drop.NotReleased("no frame while holding")
                val (px, py) = m.predict(dx, dy, fx, fy, p)
                val win = PixelRect(
                    (px - shape.w * p / 2 - 1.5f * p).toInt(), (py - shape.h * p - 1.5f * p).toInt(),
                    (px + shape.w * p / 2 + 1.5f * p).toInt(), (py + 1.5f * p).toInt(),
                )
                val held = HeldPieceLocator.locate(cf.frame, hf.frame, piece.colour, win, (g.bottom + 0.6f * p).toInt())
                if (held == null) {
                    // Colour search found nothing (mixed-colour piece): the finger is where the
                    // calibrated prior puts the target, so drop there (live run 9).
                    log.event("aim", "attempt" to attempt, "held" to "missing", "release" to "model", "fx" to fx.toInt(), "fy" to fy.toInt())
                    recorder.record("held_missing", hf.frame, null, mapOf("finger" to listOf(fx, fy), "target" to listOf(tx, ty)))
                    released = hands.release()
                    return if (released) Drop.Released else Drop.NotReleased("release was cancelled")
                }
                // A highlighted line means the piece hovers where it completes the planned lines;
                // the highlight also pollutes the centroid, so trust it and drop now.
                if ((hlRows != 0 || hlCols != 0) &&
                    HeldPieceLocator.lineHighlight(cf.frame, hf.frame, piece.colour, g, hlRows, hlCols, pieceCells)
                ) {
                    log.event("aim", "attempt" to attempt, "release" to "highlight", "rows" to hlRows, "cols" to hlCols)
                    recorder.record("held_highlight", hf.frame, null, mapOf("finger" to listOf(fx, fy), "target" to listOf(tx, ty)))
                    released = hands.release()
                    return if (released) Drop.Released else Drop.NotReleased("release was cancelled")
                }
                val ax = held.cx + (shape.w / 2f - mx) * p
                val ay = held.cy + (shape.h - my) * p
                val ratio = held.count / expectedPx
                // 0.8..1.25: whole piece visible, good enough to train the drag model.
                // 0.3..0.8: part of the piece does not match its average colour (apple / star /
                // crate cells, mixed-colour pieces); the centroid is biased but fine at snap distance.
                // A read far below this drag's best (piece cut off at the screen edge / window)
                // is a truncated view, not a mixed-colour piece: don't steer or release on it.
                val truncated = bestRatio > 0f && ratio < 0.7f * bestRatio
                if (ratio <= 1.25f) bestRatio = maxOf(bestRatio, ratio)
                val clean = ratio in 0.8f..1.25f && !truncated
                // Only a clean read is trusted to steer. Live runs 2-5 showed partial reads (apple,
                // star, crate cells, mixed pieces) latch onto board blocks and swing by a cell.
                val usable = clean
                if (clean && LEARN_DRAG_MODEL) m.add(dx, dy, fx, fy, ax, ay, p)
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
                if (usable) { lastErr = ex to ey; lastErrFinger = fx to fy }
                if (truncated) {
                    log.event("aim", "attempt" to attempt, "skip" to "truncated", "ratio" to ratio, "best" to bestRatio)
                    clock.sleep(60)
                    continue
                }
                if (!usable) {
                    // Not measurable (mixed colours, line tint, partly hidden). The finger is where
                    // the model (sd ~0.1/0.15 cells), or earlier clean corrections, put the target.
                    log.event("aim", "release" to "model", "ratio" to ratio, "n" to m.sampleCount)
                    released = hands.release()
                    return if (released) Drop.Released else Drop.NotReleased("release was cancelled")
                }
                // Partial pieces (an apple cell does not match the piece colour) bias the centroid,
                // so accept them at snap distance instead of chasing a biased point.
                // A "clean" read claiming the piece is far off contradicts the calibrated prior
                // (18/18 open-loop drops landed on the phone): it is a bad read, drop on the prior.
                if (abs(ex) > MAX_TRUSTED_ERR || abs(ey) > MAX_TRUSTED_ERR) {
                    log.event("aim", "release" to "prior", "why" to "implausible read", "err_c" to ex, "err_r" to ey)
                    released = hands.release()
                    return if (released) Drop.Released else Drop.NotReleased("release was cancelled")
                }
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
                // Release where that read was taken, not after corrections we could not verify
                // (live run 7: a bottom-row correction pushed the piece off the board).
                val lf = lastErrFinger
                if (lf != null && (lf.first != fx || lf.second != fy)) {
                    fx = lf.first; fy = lf.second
                    if (!hands.moveTo(fx, fy, 120)) return Drop.NotReleased("drag was cancelled")
                    clock.sleep(80)
                }
                log.event("aim", "release" to "snap", "err_c" to e.first, "err_r" to e.second)
                released = hands.release()
                return if (released) Drop.Released else Drop.NotReleased("release was cancelled")
            }
            if (e == null && m.sampleCount >= 6) {
                log.event("aim", "release" to "model", "why" to "no usable read", "n" to m.sampleCount)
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
            if (LEARN_DRAG_MODEL) store.put(modelKey, m.toJson())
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
                    if (LEARN_DRAG_MODEL) {
                        model?.nudge(landed.second.toFloat(), landed.first.toFloat())
                        store.put(modelKey, model!!.toJson())
                    }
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
        const val MAX_TRUSTED_ERR = 0.6f
        /**
         * Off: on-device learning made aim worse in live runs 4-6 (tinted reads, one bad nudge moved
         * liftX by a full cell), while the profile prior landed 18/18 open-loop drops on the Fold.
         */
        const val LEARN_DRAG_MODEL = false
        const val HELD_FRAME_LAG_MS = 90L
        const val POST_DROP_MS = 250L
        const val SETTLE_TIMEOUT_MS = 4500L
        const val AD_FIRST_BACK_MS = 2500L
        const val AD_BACK_INTERVAL_MS = 3500L
        const val OTHER_FIRST_BACK_MS = 3_000L
        const val OTHER_BACK_INTERVAL_MS = 5_000L
        const val AD_CLOSE_X_AFTER_MS = 20_000L
        const val AD_STOP_MS = 150_000L
        const val SCREEN_STUCK_STOP_MS = 150_000L
        const val BOARD_UNREADABLE_STOP_MS = 45_000L
        const val DIALOG_STOP_MS = 10_000L
        const val LEVEL_START_TIMEOUT_MS = 30_000L
        const val COMPLETION_CONFIRM_INTERVAL_MS = 650L
        const val COMPLETION_BLOCK_TIMEOUT_MS = 15_000L
        const val AD_WORDS_CHECK_MS = 8_000L
        val AD_WORDS = listOf(
            "open store", "open app", "install", "install now", "download", "play now",
            "get it", "get it on", "google play", "app store", "sponsored", "buy now",
            "purchase", "shop now", "subscribe", "watch video", "watch a video",
        )
        /** OCR words above this fraction of the height are the banner-ad strip. */
        const val TOP_BANNER_FRAC = 0.09f

        /** Fraction of a held cell's area that matches the piece colour (measured 0.71). */
        const val HELD_PIXEL_FILL = 0.71f
    }
}
