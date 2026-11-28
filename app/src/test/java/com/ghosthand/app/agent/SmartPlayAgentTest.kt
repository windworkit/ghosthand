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
        // The frame never changes, so the held piece is never visible: each drop is
        // abandoned (piece returned to the tray) and counted as a failure.
        val clock = FakeClock()
        val hands = FakeHands()
        val frames = FakeFrames(clock, Fixtures.frame("cover_l115_start"), clock.t + 600_000)
        val log = Log()
        val reason = agent(clock, frames, hands, { ForegroundState(game, unity, 0) }, log = log).run()
        assertTrue(reason, reason.startsWith("5 drops failed in a row"))
        assertTrue(reason, reason.contains("held piece not visible"))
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
}
