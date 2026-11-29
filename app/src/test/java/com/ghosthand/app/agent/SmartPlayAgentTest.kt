package com.ghosthand.app.agent

import com.ghosthand.app.fixtures.Fixtures
import com.ghosthand.app.game.WoodokuBlastProfile
import com.ghosthand.app.vision.Frame
import com.ghosthand.app.vision.OcrWord
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Safety behaviour of the agent core with fake ports and real fixture frames. */
class SmartPlayAgentTest {
    private val game = WoodokuBlastProfile.packageName
    private val unity = "com.unity3d.player.UnityPlayerActivity"

    private class FakeClock : Clock {
        var t = 10_000L
        override fun now() = t
        override suspend fun sleep(ms: Long) { t += ms }
    }

    private class FakeFrames(val clock: FakeClock, var frame: Frame, var limitMs: Long) : FrameSource {
        var seq = 0L
        override suspend fun frameAfter(afterMs: Long, timeoutMs: Long): CapturedFrame {
            clock.t = maxOf(clock.t + 20, afterMs)
            return CapturedFrame(frame, ++seq, clock.t)
        }
        override fun isActive() = clock.t < limitMs
    }

    private class NullFramesAfterTap(
        private val clock: FakeClock,
        private val frame: Frame,
        private val limitMs: Long,
    ) : FrameSource {
        var blocked = false
        var seq = 0L
        override suspend fun frameAfter(afterMs: Long, timeoutMs: Long): CapturedFrame? {
            clock.t = maxOf(clock.t + if (blocked) timeoutMs else 20L, afterMs)
            if (blocked) return null
            return CapturedFrame(frame, ++seq, clock.t)
        }
        override fun isActive() = clock.t < limitMs
    }

    private class FakeHands : Hands {
        val actions = mutableListOf<String>()
        var down = false
        var onTap: (() -> Unit)? = null
        var onBack: (() -> Unit)? = null
        var tapResult: Boolean = true
        var aligned: Boolean = true
        val tapPoints = mutableListOf<Pair<Float, Float>>()
        override suspend fun tap(x: Float, y: Float): Boolean {
            actions += "tap"
            tapPoints += x to y
            if (tapResult) onTap?.invoke()
            return tapResult
        }
        override suspend fun press(x: Float, y: Float): Boolean { actions += "press"; down = true; return true }
        override suspend fun moveTo(x: Float, y: Float, ms: Long): Boolean { actions += "move"; return down }
        override suspend fun release(): Boolean { actions += "release"; down = false; return true }
        override suspend fun back(): Boolean { actions += "back"; onBack?.invoke(); return true }
        override fun isAligned(frameWidth: Int, frameHeight: Int) = aligned
    }

    private class MapStore : KeyValueStore {
        val m = HashMap<String, String>()
        override fun get(key: String) = m[key]
        override fun put(key: String, value: String) { m[key] = value }
    }

    private class Log : AgentLog {
        val lines = mutableListOf<String>()
        override fun event(ev: String, vararg kv: Pair<String, Any?>) { lines += AgentLog.format(ev, kv) }
    }

    private fun agent(
        clock: FakeClock, frames: FrameSource, hands: Hands, fg: () -> ForegroundState,
        text: TextReader? = null, log: Log = Log(), status: (String) -> Unit = {},
        accessibility: AccessibilityControlSource? = null, excluded: com.ghosthand.app.vision.PixelRect? = null,
    ) = SmartPlayAgent(
        WoodokuBlastProfile, frames, hands,
        object : ForegroundSource { override fun current() = fg() },
        text, MapStore(), clock, log, status = status,
        excludedRect = { excluded }, accessibilityControls = accessibility,
    )

    @Test
    fun neverActsWhileAnotherAppOrGhostHandIsInFront() = runBlocking {
        for (pkg in listOf("com.ghosthand.app", "com.sec.android.app.launcher")) {
            val clock = FakeClock()
            val hands = FakeHands()
            val frames = FakeFrames(clock, Fixtures.frame("cover_l115_start"), clock.t + 60_000)
            var lastStatus = ""
            val reason = agent(clock, frames, hands, { ForegroundState(pkg, "$pkg.MainActivity", 0) }, status = { lastStatus = it }).run()
            assertEquals("screen capture ended", reason)
            assertTrue("$pkg: no gesture expected, got ${hands.actions}", hands.actions.isEmpty())
            assertTrue(lastStatus, lastStatus.startsWith("Stopped") || lastStatus.contains("Waiting for Woodoku Blast"))
        }
    }

    @Test
    fun confirmedFullscreenSdkAdUsesOneSafeBackFallbackWhenNoCloseControlExists() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_ad_playable"), clock.t + 30_000)
        val log = Log()
        agent(clock, frames, hands, { ForegroundState(game, "com.google.android.gms.ads.AdActivity", 0) }, log = log).run()
        assertEquals("a confirmed SDK ad may receive one Back fallback", 1, hands.actions.count { it == "back" })
        assertTrue("Back fallback must never tap an ad CTA: ${hands.actions}", hands.actions.none { it == "tap" })
        assertTrue("ad must be positively confirmed", log.lines.any { it.startsWith("ev=ad_confirmed") })
        assertTrue("the one-shot SDK fallback must be logged", log.lines.any { it.startsWith("ev=ad_sdk_back_fallback") })
    }


    @Test
    fun externalAdSdkActivityIsHandledWithoutBackOrRepeatedDismissal() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_ad_playable"), clock.t + 45_000)
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = listOf(
                OcrWord("X", 0.94f, 0.05f, 0.03f, 0.02f),
                OcrWord("Advertisement", 0.5f, 0.14f, 0.3f, 0.03f),
            )
        }
        val log = Log()
        agent(
            clock, frames, hands,
            { ForegroundState("com.google.android.gms", "com.google.android.gms.ads.AdActivity", 0) },
            text = ocr, log = log,
        ).run()
        assertEquals("only one confirmed close attempt is permitted", 1, hands.actions.count { it == "tap" })
        assertTrue("ad dismissal must never use Back: ${hands.actions}", hands.actions.none { it == "back" })
        assertTrue("ad stage must be confirmed", log.lines.any { it.startsWith("ev=ad_confirmed") })
        assertTrue("one close attempt must be logged", log.lines.any { it.startsWith("ev=ad_dismissal_attempt") })
    }

    @Test
    fun googlePlayInstallRedirectGetsOneBackAndReturnsToTheSameAd() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_ad_playable"), clock.t + 45_000)
        val ad = ForegroundState("com.google.android.gms", "com.google.android.gms.ads.AdActivity", 0)
        val store = ForegroundState("com.android.vending", "com.google.android.finsky.activities.MainActivity", 0)
        var current = ad
        var taps = 0
        hands.onTap = {
            taps++
            if (taps == 1) current = store
        }
        hands.onBack = { current = ad }
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = listOf(
                OcrWord("X", 0.94f, 0.05f, 0.03f, 0.02f),
                OcrWord("Advertisement", 0.5f, 0.14f, 0.3f, 0.03f),
            )
        }
        val log = Log()
        agent(clock, frames, hands, { current }, text = ocr, log = log).run()

        assertEquals("Google Play must be dismissed with a single Back action", 1, hands.actions.count { it == "back" })
        assertTrue("agent should return to the same ad and continue its close check", taps >= 2)
        assertTrue("Play Store bounce must be recorded", log.lines.any {
            it.startsWith("ev=ad_google_play_redirect_back") && it.contains("redirect_count=1")
        })
        assertTrue("it must not stop merely because Google Play opened", log.lines.none {
            it.contains("foreground left Woodoku Blast") || it.contains("foreground application changed")
        })
    }

    @Test
    fun adThatEndsByItselfMustVerifyGameReturnBeforeConsideringAnyCornerControl() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val gameplay = Fixtures.frame("cover_l115_start")
        val frames = FakeFrames(clock, Fixtures.frame("cover_ad_playable"), clock.t + 18_000)
        val ad = ForegroundState(game, "com.google.android.gms.ads.AdActivity", 0)
        val gameState = ForegroundState(game, unity, 0)
        var current = ad
        var foregroundReads = 0
        val foreground = {
            foregroundReads++
            if (foregroundReads >= 4) {
                current = gameState
                frames.frame = gameplay
            }
            current
        }
        val close = AccessibilityControlCandidate(
            label = "Close", left = 990, top = 100, right = 1030, bottom = 140,
            screenWidth = 1080, screenHeight = 2520, clickable = true, enabled = true,
        )
        val controls = object : AccessibilityControlSource {
            override fun candidates() = if (current == gameState) listOf(close) else emptyList()
        }
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = if (current == gameState) {
                listOf(OcrWord("LEVEL 117", 0.5f, 0.14f, 0.2f, 0.03f))
            } else {
                listOf(OcrWord("Advertisement", 0.5f, 0.14f, 0.3f, 0.03f))
            }
        }
        val log = Log()
        agent(clock, frames, hands, foreground, text = ocr, log = log, accessibility = controls).run()
        assertTrue("the ad should have been confirmed", log.lines.any { it.startsWith("ev=ad_confirmed") })
        assertTrue("game return should be verified without a close tap", log.lines.any { it.startsWith("ev=ad_returned_without_close") })
        assertTrue("a game-owned corner X must never be tapped as an ad close: ${hands.actions}", hands.actions.none { it == "tap" })
        assertTrue("no Back fallback is allowed: ${hands.actions}", hands.actions.none { it == "back" })
    }

    @Test
    fun completionScreenWithGalaxyArtworkStillDetectsAndTapsContinueExactlyOnce() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val complete = Fixtures.obscuredCompletionBoard()
        val frames = FakeFrames(clock, complete, clock.t + 36_000)
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = listOf(
                OcrWord("BLAST", 0.5f, 0.16f, 0.3f, 0.03f),
                OcrWord("CONTINUE", 0.5f, 0.76f, 0.3f, 0.03f),
            )
        }
        val log = Log()
        val statuses = mutableListOf<String>()
        val reason = agent(
            clock, frames, hands, { ForegroundState(game, unity, 0) },
            text = ocr, log = log, status = { statuses += it },
        ).run()

        assertEquals("the green Continue CTA must be tapped once", 1, hands.actions.count { it == "tap" })
        assertTrue("Continue detection should be logged: ${log.lines}",
            log.lines.any { it.startsWith("ev=level_continue_tap") })
        assertTrue("this layout must not fall into the generic safe-menu wait: ${statuses}",
            statuses.none { it.contains("not confirmed as a safe menu") })
        assertTrue("the agent should keep the one-tap transition lock",
            reason.contains("next playable level was not recognised") || log.lines.any {
                it.startsWith("ev=level_continue_tap")
            })
    }

    @Test
    fun adReturningToLevelCompletionOverlayResumesContinueAutomation() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val adFrame = Fixtures.frame("cover_ad_playable")
        val completion = Fixtures.frame("cover_level_complete")
        val gameplay = Fixtures.frame("cover_l115_start")
        val frames = FakeFrames(clock, adFrame, clock.t + 90_000)
        val adState = ForegroundState(game, "com.google.android.gms.ads.AdActivity", 0)
        val gameState = ForegroundState(game, unity, 0)
        var current = adState
        hands.onBack = {
            current = gameState
            frames.frame = completion
        }
        hands.onTap = {
            frames.frame = gameplay
            frames.limitMs = clock.t + 45_000
        }
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) =
                if (current == adState) {
                    listOf(OcrWord("Advertisement", 0.5f, 0.14f, 0.3f, 0.03f))
                } else {
                    listOf(
                        OcrWord("BLAST", 0.5f, 0.16f, 0.3f, 0.03f),
                        OcrWord("CONTINUE", 0.5f, 0.76f, 0.3f, 0.03f),
                    )
                }
        }
        val log = Log()
        agent(clock, frames, hands, { current }, text = ocr, log = log).run()
        assertEquals("one SDK Back dismissal is expected", 1, hands.actions.count { it == "back" })
        assertEquals("the level Continue button must then be tapped once", 1, hands.actions.count { it == "tap" })
        assertTrue("return to the completion screen must be verified", log.lines.any { it.startsWith("ev=ad_returned_to_completion") })
        assertTrue("Continue handling must resume", log.lines.any { it.startsWith("ev=level_continue_tap") })
        assertTrue("next playable level must be verified", log.lines.any { it.startsWith("ev=level_transition_verified") })
    }

    @Test
    fun reviveOfferNeverTapsContinueOrSendsBack() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_level_complete"), clock.t + 26_000)
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = listOf(
                OcrWord("Continue?", 0.5f, 0.30f, 0.3f, 0.03f),
                OcrWord("0", 0.5f, 0.45f, 0.05f, 0.04f),
                OcrWord("REVIVE", 0.5f, 0.75f, 0.2f, 0.03f),
            )
        }
        agent(clock, frames, hands, { ForegroundState(game, unity, 0) }, text = ocr).run()
        assertTrue("revive offer must not be tapped: ${hands.actions}", hands.actions.none { it == "tap" })
        assertTrue("revive offer must not trigger Back: ${hands.actions}", hands.actions.none { it == "back" })
    }

    @Test
    fun ambiguousContinueWithoutCompletionIdentityWaitsSafely() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_level_complete"), clock.t + 18_000)
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = listOf(
                OcrWord("CONTINUE", 0.5f, 0.70f, 0.3f, 0.03f),
            )
        }
        agent(clock, frames, hands, { ForegroundState(game, unity, 0) }, text = ocr).run()
        assertTrue("ambiguous Continue must not be tapped: ${hands.actions}", hands.actions.none { it == "tap" })
        assertTrue("ambiguous Continue must not trigger Back: ${hands.actions}", hands.actions.none { it == "back" })
    }

    @Test
    fun realCompletionFixtureWithFloatingPillObscuringWoodokuTapsGreenContinueOnceAndVerifiesNextLevel() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val complete = Fixtures.frame("cover_level_complete")
        val gameplay = Fixtures.frame("cover_l115_start")
        val pill = com.ghosthand.app.vision.PixelRect(40, 120, 720, 360)
        val analysis = com.ghosthand.app.vision.GameFrameAnalyzer(WoodokuBlastProfile).analyze(complete, pill)
        assertTrue("completion graphic should be a non-playable miniature board", analysis.geometry != null && !analysis.isGameplay)
        val frames = FakeFrames(clock, complete, clock.t + 80_000)
        hands.onTap = {
            frames.frame = gameplay
            frames.limitMs = clock.t + 22_000
        }
        // WOODOKU is absent because the floating pill covers that part of the logo.
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = listOf(
                OcrWord("BLAST", 0.5f, 0.16f, 0.3f, 0.03f),
                OcrWord("CONTINUE", 0.5f, 0.76f, 0.3f, 0.03f),
            )
        }
        val log = Log()
        val reason = agent(clock, frames, hands, { ForegroundState(game, unity, 0) },
            text = ocr, log = log, excluded = pill).run()
        assertEquals("Continue should be tapped exactly once; events=${log.lines}", 1, hands.actions.count { it == "tap" })
        assertEquals(1, hands.tapPoints.size)
        assertEquals(complete.width * 0.5f, hands.tapPoints.single().first, complete.width * 0.035f)
        assertEquals(complete.height * 0.76f, hands.tapPoints.single().second, complete.height * 0.035f)
        assertTrue(log.lines.any { it.startsWith("ev=level_continue_tap") })
        assertTrue("next playable level must be verified; reason=$reason events=${log.lines}",
            log.lines.any { it.startsWith("ev=level_transition_verified") })
    }

    @Test
    fun failedContinueTapStopsImmediatelyAndIsNeverRetried() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands().apply { tapResult = false }
        val frames = FakeFrames(clock, Fixtures.frame("cover_level_complete"), clock.t + 60_000)
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = listOf(
                OcrWord("BLAST", 0.5f, 0.16f, 0.3f, 0.03f),
                OcrWord("CONTINUE", 0.5f, 0.76f, 0.3f, 0.03f),
            )
        }
        val reason = agent(clock, frames, hands, { ForegroundState(game, unity, 0) }, text = ocr).run()
        assertTrue(reason, reason.contains("did not accept the single"))
        assertEquals(1, hands.actions.count { it == "tap" })
        assertTrue(hands.actions.none { it == "back" || it == "press" })
    }

    @Test
    fun misalignedDisplayOnCompletionStopsAfterUnsafeTimeoutWithoutTappingOrBackingOut() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands().apply { aligned = false }
        val frames = FakeFrames(clock, Fixtures.frame("cover_level_complete"), clock.t + 80_000)
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = listOf(
                OcrWord("BLAST", 0.5f, 0.16f, 0.3f, 0.03f),
                OcrWord("CONTINUE", 0.5f, 0.76f, 0.3f, 0.03f),
            )
        }
        val reason = agent(clock, frames, hands, { ForegroundState(game, unity, 0) }, text = ocr).run()
        assertTrue(reason, reason.contains("completion overlay remained unsafe"))
        assertTrue("misaligned coordinates must never be tapped", hands.actions.none { it == "tap" })
        assertTrue("no Back/press fallback is permitted", hands.actions.none { it == "back" || it == "press" })
    }

    @Test
    fun playableLookingNextBoardDoesNotResumeSmartPlayUntilDisplayAlignmentIsRestored() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val complete = Fixtures.frame("cover_level_complete")
        val gameplay = Fixtures.frame("cover_l115_start")
        val frames = FakeFrames(clock, complete, clock.t + 80_000)
        hands.onTap = {
            frames.frame = gameplay
            frames.limitMs = clock.t + 60_000
            hands.aligned = false
        }
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = listOf(
                OcrWord("BLAST", 0.5f, 0.16f, 0.3f, 0.03f),
                OcrWord("CONTINUE", 0.5f, 0.76f, 0.3f, 0.03f),
            )
        }
        val log = Log()
        val reason = agent(clock, frames, hands, { ForegroundState(game, unity, 0) }, text = ocr, log = log).run()
        assertTrue(reason, reason.contains("display alignment did not stabilise"))
        assertEquals(1, hands.actions.count { it == "tap" })
        assertTrue("solver must not start on an unaligned board", hands.actions.none { it == "drag" })
        assertTrue("no fallback menu action is permitted", hands.actions.none { it == "back" || it == "press" })
        assertTrue("next level must not be verified before alignment", log.lines.none { it.startsWith("ev=level_transition_verified") })
    }

    @Test
    fun missingFramesAfterContinueStillTriggerTransitionTimeoutWithoutRetapping() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = NullFramesAfterTap(clock, Fixtures.frame("cover_level_complete"), clock.t + 80_000)
        hands.onTap = { frames.blocked = true }
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = listOf(
                OcrWord("BLAST", 0.5f, 0.16f, 0.3f, 0.03f),
                OcrWord("CONTINUE", 0.5f, 0.76f, 0.3f, 0.03f),
            )
        }
        val reason = agent(clock, frames, hands, { ForegroundState(game, unity, 0) }, text = ocr).run()
        assertTrue(reason, reason.contains("screen frames stopped before the next playable level"))
        assertEquals("Continue must only be tapped once", 1, hands.actions.count { it == "tap" })
        assertTrue(hands.actions.none { it == "back" || it == "press" })
    }

    @Test
    fun buttonRemainingVisibleAfterTapNeverGetsRetappedAndTransitionTimesOut() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_level_complete"), clock.t + 90_000)
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = listOf(
                OcrWord("BLAST", 0.5f, 0.16f, 0.3f, 0.03f),
                OcrWord("CONTINUE", 0.5f, 0.76f, 0.3f, 0.03f),
            )
        }
        val reason = agent(clock, frames, hands, { ForegroundState(game, unity, 0) }, text = ocr).run()
        assertTrue(reason, reason.contains("next playable level was not recognised"))
        assertEquals("stale visible button must not be tapped again", 1, hands.actions.count { it == "tap" })
        assertTrue(hands.actions.none { it == "back" || it == "press" })
    }

    @Test
    fun accessibilityCloseIsAttemptedOnlyOnceWhenAdRemainsOpen() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_ad_playable"), clock.t + 45_000)
        val close = AccessibilityControlCandidate(
            label = "Close", left = 990, top = 100, right = 1030, bottom = 140,
            screenWidth = 1080, screenHeight = 2520, clickable = true, enabled = true,
        )
        val source = object : AccessibilityControlSource {
            override fun candidates() = listOf(close)
        }
        val ocr = object : TextReader {
            // The Android accessibility tree still exposes the real Close button even though
            // the ad's pixels/OCR are unreadable.
            override suspend fun read(frame: Frame) = emptyList<OcrWord>()
        }
        agent(
            clock, frames, hands,
            { ForegroundState(game, "com.google.android.gms.ads.AdActivity", 0) },
            text = ocr,
            accessibility = source,
        ).run()
        assertEquals("accessibility-only close must be attempted once", 1, hands.actions.count { it == "tap" })
        assertTrue(hands.actions.none { it == "press" })
    }



    @Test
    fun splitOpenStoreAdCtaBlocksOtherwiseAllowedMenuTap() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_ad_in_game_interstitial"), clock.t + 9_000)
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = listOf(
                OcrWord("PLAY LEVEL", 0.5f, 0.70f, 0.3f, 0.03f),
                OcrWord("Open", 0.50f, 0.72f, 0.08f, 0.02f),
                OcrWord("Store", 0.58f, 0.72f, 0.08f, 0.02f),
            )
        }
        agent(clock, frames, hands, { ForegroundState(game, unity, 0) }, text = ocr).run()
        assertTrue("embedded ad must receive no touch input: ${hands.actions}", hands.actions.isEmpty())
    }

    @Test
    fun visibleAdCountdownPreventsCloseTapEvenAfterMinimumWait() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_ad_playable"), clock.t + 35_000)
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = listOf(
                OcrWord("X", 0.94f, 0.10f, 0.03f, 0.02f),
                OcrWord("5", 0.50f, 0.10f, 0.04f, 0.03f),
                OcrWord("Install", 0.50f, 0.78f, 0.25f, 0.04f),
            )
        }
        agent(
            clock, frames, hands,
            { ForegroundState(game, "com.google.android.gms.ads.AdActivity", 0) },
            text = ocr,
        ).run()
        assertTrue("must wait while a countdown is visible: ${hands.actions}", hands.actions.none { it == "tap" })
    }

    @Test
    fun accessibilityAdCallToActionIsNeverTapped() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_ad_playable"), clock.t + 35_000)
        val install = AccessibilityControlCandidate(
            label = "Install", left = 400, top = 1800, right = 680, bottom = 1900,
            screenWidth = 1080, screenHeight = 2520, clickable = true, enabled = true,
        )
        val source = object : AccessibilityControlSource {
            override fun candidates() = listOf(install)
        }
        agent(
            clock, frames, hands,
            { ForegroundState(game, "com.google.android.gms.ads.AdActivity", 0) },
            accessibility = source,
        ).run()
        assertTrue("Install CTA must never be tapped: ${hands.actions}", hands.actions.none { it == "tap" })
        assertTrue("playable ad must not be interacted with: ${hands.actions}", hands.actions.none { it == "press" || it == "move" })
    }

    @Test
    fun playAdButtonAtTheTopCornerIsNeverUsedAsAnInferredCloseTarget() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_ad_playable"), clock.t + 35_000)
        val play = AccessibilityControlCandidate(
            label = "Play", left = 990, top = 100, right = 1030, bottom = 140,
            screenWidth = 1080, screenHeight = 2520, clickable = true, enabled = true,
        )
        val source = object : AccessibilityControlSource {
            override fun candidates() = listOf(play)
        }
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = listOf(
                OcrWord("Advertisement", 0.5f, 0.14f, 0.3f, 0.03f),
                OcrWord("Play", 0.94f, 0.05f, 0.07f, 0.025f),
            )
        }
        agent(
            clock, frames, hands,
            { ForegroundState("com.google.android.gms", "com.google.android.gms.ads.AdActivity", 0) },
            text = ocr, accessibility = source,
        ).run()
        assertTrue("Play CTA must never be tapped as an ad close: ${hands.actions}", hands.actions.none { it == "tap" })
        assertTrue("the ad may be safely backed out of, but never clicked", hands.actions.none { it == "press" || it == "move" })
    }

    @Test
    fun playableLookingBoardWithInstallOverlayNeverReachesMoveSolver() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_l115_start"), clock.t + 12_000)
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = listOf(
                OcrWord("Install", 0.5f, 0.78f, 0.2f, 0.03f),
            )
        }
        val log = Log()
        agent(clock, frames, hands, { ForegroundState(game, unity, 0) }, text = ocr, log = log).run()
        assertTrue("ad-like overlay must block all gameplay gestures: ${hands.actions}", hands.actions.isEmpty())
        assertTrue("embedded ad should be confirmed before the solver is entered", log.lines.any { it.startsWith("ev=ad_confirmed") })
        assertTrue("solver must not emit a read event", log.lines.none { it.startsWith("ev=read") })
    }

    @Test
    fun unknownInGameActivityNeverGetsDismissedWithBack() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_menu"), clock.t + 6_000)
        agent(
            clock, frames, hands,
            { ForegroundState(game, "com.tripledot.blockbash.SettingsActivity", 0) },
        ).run()
        assertTrue("unknown activity must be wait-only: ${hands.actions}", hands.actions.isEmpty())
    }

    @Test
    fun repeatedFailuresStopWithAReasonAndAlwaysLiftTheFinger() = runBlocking {
        // The frame never changes: the held piece is never visible, so each drop is released on
        // the calibrated prior, and the unchanged board makes every drop a rejection.
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_l115_start"), clock.t + 600_000)
        val log = Log()
        val reason = agent(clock, frames, hands, { ForegroundState(game, unity, 0) }, log = log).run()
        assertTrue(reason, reason.startsWith("5 drops failed in a row"))
        assertTrue(reason, reason.contains("game rejected the drop"))
        assertEquals(5, hands.actions.count { it == "press" })
        assertEquals(5, hands.actions.count { it == "release" })
        assertTrue("finger left down", !hands.down)
        assertTrue(log.lines.any { it.startsWith("ev=read") && it.contains("board=00222200/") })
    }

    @Test
    fun leavingTheGameMidDragReleasesImmediatelyAndStopsActing() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_l115_start"), clock.t + 60_000)
        val reason = agent(clock, frames, hands, {
            if (hands.actions.contains("press")) ForegroundState("com.other.app", "com.other.app.Main", 0)
            else ForegroundState(game, unity, 0)
        }).run()
        assertEquals("screen capture ended", reason)
        assertEquals(1, hands.actions.count { it == "press" })
        assertTrue(hands.actions.last() == "release")
        assertTrue(!hands.down)
    }

    @Test
    fun gameOverScreenTapsRetryOnceStable() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_game_over"), clock.t + 20_000)
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = listOf(
                OcrWord("So Close!", 0.5f, 0.3f, 0.4f, 0.04f),
                OcrWord("SHOW SOLUTION", 0.55f, 0.70f, 0.4f, 0.03f),
                OcrWord("RETRY", 0.55f, 0.77f, 0.2f, 0.03f),
            )
        }
        val log = Log()
        agent(clock, frames, hands, { ForegroundState(game, unity, 0) }, text = ocr, log = log).run()
        assertTrue("expected taps, got ${hands.actions}", hands.actions.count { it == "tap" } >= 1)
        assertTrue(hands.actions.none { it == "press" })
        assertTrue(log.lines.filter { it.startsWith("ev=menu_tap") }.all { it.contains("text=RETRY") })
    }

    @Test
    fun returnHomeDialogIsClosedWithItsXNeverOk() = runBlocking {
        val clock = FakeClock()
        val taps = mutableListOf<Pair<Float, Float>>()
        val hands = object : Hands {
            override suspend fun tap(x: Float, y: Float): Boolean { taps += x to y; return true }
            override suspend fun press(x: Float, y: Float) = true
            override suspend fun moveTo(x: Float, y: Float, ms: Long) = true
            override suspend fun release() = true
            override suspend fun back(): Boolean { error("must not press Back on the dialog") }
            override fun isAligned(frameWidth: Int, frameHeight: Int) = true
        }
        val frames = FakeFrames(clock, Fixtures.frame("cover_return_home_dialog"), clock.t + 6_000)
        val ocr = object : TextReader {
            override suspend fun read(frame: Frame) = listOf(
                OcrWord("ARE YOU SURE?", 0.502f, 0.467f, 0.30f, 0.016f),
                OcrWord("Return home?", 0.5f, 0.52f, 0.25f, 0.014f),
                OcrWord("OK", 0.55f, 0.6f, 0.05f, 0.015f),
            )
        }
        agent(clock, frames, hands, { ForegroundState(game, unity, 0) }, text = ocr).run()
        assertTrue("expected a tap", taps.isNotEmpty())
        for ((x, y) in taps) {
            assertEquals(890f, x, 30f)
            assertEquals(1180f, y, 30f)
        }
    }

    @Test
    fun unreadableBoardNeverPressesBackAndStopsWithReason() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        // real level-117 frame with the tray painted over: board visible, nothing playable
        val src = Fixtures.frame("cover_l117_tnt_stars")
        val px = src.argb.copyOf()
        val bg = src.argb[1850 * src.width + 20]
        for (y in 1800 until 2150) for (x in 0 until src.width) px[y * src.width + x] = bg
        val blank = Frame(src.width, src.height, px)
        val a = com.ghosthand.app.vision.GameFrameAnalyzer(WoodokuBlastProfile).analyze(blank)
        assertTrue("board must be found", a.geometry != null)
        assertTrue("must not be playable", !a.isGameplay)
        val frames = FakeFrames(clock, blank, clock.t + 120_000)
        val reason = agent(clock, frames, hands, { ForegroundState(game, unity, 0) }).run()
        assertTrue(hands.actions.none { it == "back" })
        assertTrue(reason, reason.contains("can't read"))
    }
}
