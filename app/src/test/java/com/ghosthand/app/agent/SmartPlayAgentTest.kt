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

    private class FakeFrames(val clock: FakeClock, var frame: Frame, val limitMs: Long) : FrameSource {
        var seq = 0L
        override suspend fun frameAfter(afterMs: Long, timeoutMs: Long): CapturedFrame {
            clock.t = maxOf(clock.t + 20, afterMs)
            return CapturedFrame(frame, ++seq, clock.t)
        }
        override fun isActive() = clock.t < limitMs
    }

    private class FakeHands : Hands {
        val actions = mutableListOf<String>()
        var down = false
        override suspend fun tap(x: Float, y: Float): Boolean { actions += "tap"; return true }
        override suspend fun press(x: Float, y: Float): Boolean { actions += "press"; down = true; return true }
        override suspend fun moveTo(x: Float, y: Float, ms: Long): Boolean { actions += "move"; return down }
        override suspend fun release(): Boolean { actions += "release"; down = false; return true }
        override suspend fun back(): Boolean { actions += "back"; return true }
        override fun isAligned(frameWidth: Int, frameHeight: Int) = true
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
    ) = SmartPlayAgent(
        WoodokuBlastProfile, frames, hands,
        object : ForegroundSource { override fun current() = fg() },
        text, MapStore(), clock, log, status = status,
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
    fun adsOnlyGetBackPressesNeverTaps() = runBlocking {
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_ad_playable"), clock.t + 30_000)
        val log = Log()
        agent(clock, frames, hands, { ForegroundState(game, "com.google.android.gms.ads.AdActivity", 0) }, log = log).run()
        assertTrue(hands.actions.isNotEmpty())
        assertTrue("only back presses: ${hands.actions}", hands.actions.all { it == "back" })
        assertTrue("back is rate limited: ${hands.actions.size}", hands.actions.size in 5..10)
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
