package com.ghosthand.app.agent

import com.ghosthand.app.game.WoodokuBlastProfile
import com.ghosthand.app.vision.OcrWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MenuPolicyAndDragModelTest {
    private fun w(t: String, y: Float = 0.5f) = OcrWord(t, 0.5f, y, 0.3f, 0.03f)
    private val profile = WoodokuBlastProfile

    @Test
    fun gameOverTapsRetryNotTheVideoSolution() {
        val d = MenuPolicy.decide(listOf(w("Super Hard Level"), w("So Close!"), w("LEVEL 115"), w("SHOW SOLUTION", 0.70f), w("RETRY", 0.78f)), profile)
        assertEquals("RETRY", d.tap?.text)
    }

    @Test
    fun mainMenuTapsPlayLevelNotPuzzleCollection() {
        val d = MenuPolicy.decide(listOf(w("Wonders of the Stars"), w("Super Hard Level"), w("PLAY LEVEL 116"), w("PUZZLE COLLECTION"), w("NEW")), profile)
        assertEquals("PLAY LEVEL 116", d.tap?.text)
    }

    @Test
    fun ambiguousStandalonePlayIsNotAutoTappedButPlayLevelStillIs() {
        assertNull("plain Play may be an advertisement CTA",
            MenuPolicy.decide(listOf(w("PLAY")), profile).tap)
        assertEquals("PLAY LEVEL 116",
            MenuPolicy.decide(listOf(w("PLAY LEVEL 116")), profile).tap?.text)
    }

    @Test
    fun continuationNeedsExplicitVisualConfirmation() {
        val lines = listOf(w("BLAST"), w("CONTINUE"))
        assertNull(MenuPolicy.decide(lines, profile).tap)
        assertEquals("CONTINUE", MenuPolicy.decide(lines, profile, confirmedLevelCompletion = true).tap?.text)
    }

    @Test
    fun bareContinueIsNotEnoughToAdvanceALevel() {
        val decision = MenuPolicy.decide(listOf(w("CONTINUE")), profile)
        assertNull(decision.tap)
        assertTrue(decision.reason.contains("visual level-completion confirmation"))
    }


    @Test
    fun completionIdentityCannotOverrideVideoOrMonetizedOptions() {
        assertNull(MenuPolicy.decide(
            listOf(w("WOODOKU"), w("BLAST"), w("CONTINUE"), w("WATCH VIDEO")), profile
        ).tap)
        assertNull(MenuPolicy.decide(
            listOf(w("WOODOKU"), w("BLAST"), w("CONTINUE"), w("BUY NOW")), profile
        ).tap)
    }

    @Test
    fun survivingBlastMarkerStillNeedsTheVisualCompletionGate() {
        assertNull(MenuPolicy.decide(listOf(w("WOODOKU"), w("CONTINUE")), profile,
            confirmedLevelCompletion = true).tap)
        assertNull(MenuPolicy.decide(listOf(w("BLAST"), w("CONTINUE")), profile).tap)
        assertEquals("CONTINUE", MenuPolicy.decide(
            listOf(w("BLAST"), w("CONTINUE")), profile, confirmedLevelCompletion = true
        ).tap?.text)
        assertTrue(MenuPolicy.hasUnconfirmedContinuation(listOf(w("BLAST"), w("CONTINUE")), profile))
    }

    @Test
    fun reviveVetoBlocksOtherAllowedWordsAcrossTheWholeScreen() {
        val lines = listOf(w("Continue?"), w("0"), w("REVIVE", 0.75f))
        assertTrue(MenuPolicy.hasProfileScreenVeto(lines, profile))
        assertNull(MenuPolicy.decide(lines, profile).tap)
    }

    @Test
    fun moneyOrInstallAnywhereVetoesEveryTap() {
        assertNull(MenuPolicy.decide(listOf(w("Complete for an instant reward!"), w("Temu"), w("Install")), profile).tap)
        assertNull(MenuPolicy.decide(listOf(w("Remove Ads"), w("$2.99"), w("CONTINUE")), profile).tap)
        assertNull(MenuPolicy.decide(listOf(w("Watch a video to revive"), w("No thanks")), profile).tap)
    }

    @Test
    fun deniedWordsNeverTappedEvenWithAllowedWord() {
        assertNull(MenuPolicy.decide(listOf(w("CONTINUE (watch ad)")), profile).tap)
    }

    @Test
    fun wordBoundaries() {
        assertTrue(MenuPolicy.containsWord("tap to continue", "continue"))
        assertTrue(!MenuPolicy.containsWord("book", "ok"))
        assertTrue(MenuPolicy.containsWord("ok!", "ok"))
        assertTrue(MenuPolicy.containsWord("only $1", "$"))
    }

    @Test
    fun pillTextIsIgnored() {
        val d = MenuPolicy.decide(listOf(w("Retrying (1/5)", 0.05f)), profile) { it.y < 0.1f }
        assertNull(d.tap)
    }

    @Test
    fun dragModelInvertsAndLearns() {
        val m = DragModel(profile.dragPrior)
        val p = 128f
        val (fx, fy) = m.fingerFor(540f, 1950f, 218f, 1216f, p)
        val (ax, ay) = m.predict(540f, 1950f, fx, fy, p)
        assertTrue(abs(ax - 218f) < 0.01f && abs(ay - 1216f) < 0.01f)
        // a phone with different gain/lift: learn it from clean samples
        val trueGain = 1.6f; val trueLift = -1.4f
        for (i in 0 until 12) {
            val fdx = (i % 4 - 2) * 1.3f; val fdy = -1f - i * 0.4f
            m.add(540f, 1950f, 540f + fdx * p, 1950f + fdy * p,
                540f + (0f + trueGain * fdx) * p, 1950f + (trueLift + trueGain * fdy) * p, p)
        }
        assertTrue("gainY ${m.gainY}", abs(m.gainY - trueGain) < 0.01f)
        assertTrue("liftY ${m.liftY}", abs(m.liftY - trueLift) < 0.01f)
        assertTrue("gainX ${m.gainX}", abs(m.gainX - trueGain) < 0.01f)
        val again = DragModel.fromJson(profile.dragPrior, m.toJson())
        assertTrue(abs(again.gainY - m.gainY) < 1e-4f && again.sampleCount == 12)
    }

    @Test
    fun dragModelNudgeAfterMisplacedDrop() {
        val m = DragModel(profile.dragPrior)
        val before = m.liftY
        m.nudge(0f, 1f) // landed one row below the target: the real lift is one row larger
        assertTrue(abs(m.liftY - (before + 1f)) < 1e-6f)
        val (_, fy) = m.fingerFor(540f, 1950f, 218f, 1216f, 128f)
        val (_, fy0) = DragModel(profile.dragPrior).fingerFor(540f, 1950f, 218f, 1216f, 128f)
        assertTrue("finger must go higher after a low landing", fy < fy0)
    }
}
