package com.ghosthand.app.agent

import com.ghosthand.app.fixtures.Fixtures
import com.ghosthand.app.game.WoodokuBlastProfile
import com.ghosthand.app.vision.Frame
import com.ghosthand.app.vision.GameFrameAnalyzer
import com.ghosthand.app.vision.OcrWord
import com.ghosthand.app.vision.PixelRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LevelCompleteDetectorTest {
    private val profile = WoodokuBlastProfile
    private val pill = PixelRect(40, 120, 720, 360)
    private fun frame() = Fixtures.frame("cover_level_complete")
    private fun geometry(f: Frame = frame()) = GameFrameAnalyzer(profile).analyze(f, pill).geometry
    private fun lines(vararg items: Pair<String, Pair<Float, Float>>) =
        items.map { (text, pos) -> OcrWord(text, pos.first, pos.second, 0.30f, 0.03f) }
    private fun completeLines() = lines("BLAST" to (0.50f to 0.16f), "CONTINUE" to (0.50f to 0.76f))

    @Test
    fun realCompletionFixtureWithPillOverLogoNeedsOnlyVisibleBlastAndGreenButton() {
        val f = frame()
        val analysis = GameFrameAnalyzer(profile).analyze(f, pill)
        assertTrue("miniature progress grid should be found", analysis.geometry != null)
        assertFalse("decorative grid must not be playable", analysis.isGameplay)
        val result = LevelCompleteDetector.assess(f, analysis.geometry, completeLines(), profile, pill)
        assertTrue("expected real completion fixture to qualify; got $result", result is LevelCompleteDetector.Assessment.Ready)
        val target = (result as LevelCompleteDetector.Assessment.Ready).target
        assertEquals(f.width * 0.5f, target.centerX, f.width * 0.035f)
        assertEquals(f.height * 0.76f, target.centerY, f.height * 0.035f)
    }

    @Test
    fun miniatureBoardWithUnavailableOrMissingIdentityOcrIsBlockedFromGameplay() {
        val f = frame()
        val g = geometry()!!
        assertTrue(LevelCompleteDetector.isMiniatureProgressBoard(f, g, profile.boardSize))
        val unavailable = LevelCompleteDetector.assessMiniatureProgressGraphic(f, g, null, profile, pill)
        assertTrue("unavailable OCR must still block the decorative board", unavailable is LevelCompleteDetector.Assessment.Blocked)
        val missedIdentity = LevelCompleteDetector.assessMiniatureProgressGraphic(
            f, g, lines("CONTINUE" to (0.5f to 0.76f)), profile, pill
        )
        assertTrue("Continue without logo identity must stay blocked", missedIdentity is LevelCompleteDetector.Assessment.Blocked)
    }

    @Test
    fun missingContinueLabelIsBlocked() {
        val f = frame()
        val result = LevelCompleteDetector.assess(f, geometry(), lines("BLAST" to (0.5f to 0.16f)), profile, pill)
        assertTrue(result is LevelCompleteDetector.Assessment.Blocked)
    }

    @Test
    fun greenButtonPixelsMissingIsBlocked() {
        val original = frame()
        val pixels = original.argb.copyOf()
        val y0 = (original.height * 0.68f).toInt()
        val y1 = (original.height * 0.87f).toInt()
        val x0 = (original.width * 0.08f).toInt()
        val x1 = (original.width * 0.92f).toInt()
        for (y in y0 until y1) for (x in x0 until x1) {
            val i = y * original.width + x
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            if (g >= 100 && g - r >= 10 && g - b >= 25) pixels[i] = 0xFF101050.toInt()
        }
        val hidden = Frame(original.width, original.height, pixels)
        val result = LevelCompleteDetector.assess(hidden, geometry(original), completeLines(), profile, pill)
        assertTrue("missing green CTA must block; got $result", result is LevelCompleteDetector.Assessment.Blocked)
    }

    @Test
    fun buttonObstructedByFloatingPillIsBlocked() {
        val f = frame()
        val ready = LevelCompleteDetector.assess(f, geometry(), completeLines(), profile, pill)
            as LevelCompleteDetector.Assessment.Ready
        val result = LevelCompleteDetector.assess(f, geometry(), completeLines(), profile, ready.target.bounds)
        assertTrue(result is LevelCompleteDetector.Assessment.Blocked)
    }

    @Test
    fun continueWithoutGameIdentityIsNotCompletion() {
        val f = frame()
        val result = LevelCompleteDetector.assess(f, geometry(), lines("CONTINUE" to (0.5f to 0.76f)), profile, pill)
        assertTrue(result is LevelCompleteDetector.Assessment.NotCompletion)
    }

    @Test
    fun reviveAndExtraMoveOffersVetoCompletion() {
        val f = frame()
        for (offer in listOf("REVIVE", "EXTRA MOVES", "SECOND CHANCE", "KEEP PLAYING")) {
            val result = LevelCompleteDetector.assess(f, geometry(),
                completeLines() + OcrWord(offer, 0.5f, 0.52f, 0.35f, 0.03f), profile, pill)
            assertTrue("$offer must block, got $result", result is LevelCompleteDetector.Assessment.Blocked)
        }
    }

    @Test
    fun videoInstallAndStoreCtasVetoCompletion() {
        val f = frame()
        for (cta in listOf("INSTALL", "WATCH VIDEO", "OPEN STORE", "DOWNLOAD", "BUY NOW")) {
            val result = LevelCompleteDetector.assess(f, geometry(),
                completeLines() + OcrWord(cta, 0.5f, 0.54f, 0.35f, 0.03f), profile, pill)
            assertTrue("$cta must block, got $result", result is LevelCompleteDetector.Assessment.Blocked)
        }
    }

    @Test
    fun galaxyArtworkMayHideLowerBorderButContinueStillQualifiesThroughDedicatedFallback() {
        val f = Fixtures.obscuredCompletionBoard()
        val generic = GameFrameAnalyzer(profile).analyze(f, null)
        assertTrue("the standard gameplay locator should reproduce the missing-bottom-edge case",
            generic.geometry == null)

        val recovered = LevelCompleteDetector.locateMiniatureProgressBoard(f, profile.boardSize)
        assertTrue("two side rails and the top edge should recover the miniature board", recovered != null)
        assertTrue(LevelCompleteDetector.isMiniatureProgressBoard(f, recovered!!, profile.boardSize))

        val result = LevelCompleteDetector.assessMiniatureProgressGraphic(
            f, recovered,
            lines("BLAST" to (0.50f to 0.16f), "CONTINUE" to (0.50f to 0.76f)),
            profile, pill,
        )
        assertTrue("green CTA and its in-button Continue label should qualify; got $result",
            result is LevelCompleteDetector.Assessment.Ready)
    }

    @Test
    fun dedicatedCompletionFallbackDoesNotTreatTheFullSizeGameplayBoardAsMiniature() {
        val f = Fixtures.frame("cover_l115_start")
        assertTrue(
            "full-size gameplay must not be classified as a miniature completion board",
            LevelCompleteDetector.locateMiniatureProgressBoard(f, profile.boardSize) == null
        )
    }

    @Test
    fun ordinaryFullSizeGameplayIsNotCompletionEvenWithContinueText() {
        val f = Fixtures.frame("cover_l115_start")
        val analysis = GameFrameAnalyzer(profile).analyze(f)
        val result = LevelCompleteDetector.assess(f, analysis.geometry, completeLines(), profile, null)
        assertTrue(result is LevelCompleteDetector.Assessment.NotCompletion)
    }

    @Test
    fun continueTextOutsideGreenButtonIsBlocked() {
        val f = frame()
        val result = LevelCompleteDetector.assess(f, geometry(),
            lines("BLAST" to (0.5f to 0.16f), "CONTINUE" to (0.5f to 0.58f)), profile, pill)
        assertTrue(result is LevelCompleteDetector.Assessment.Blocked)
    }
}
