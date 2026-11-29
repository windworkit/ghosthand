package com.ghosthand.app.agent

import com.ghosthand.app.game.WoodokuBlastProfile
import com.ghosthand.app.vision.OcrWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdvertisementAutomationTest {
    @Test
    fun onlyRecognisedAdSdkActivitiesAreStrongActivityEvidence() {
        assertTrue(AdvertisementClassifier.isKnownAdActivity("com.google.android.gms.ads.AdActivity"))
        assertTrue(AdvertisementClassifier.isKnownAdActivity("com.applovin.adview.AppLovinFullscreenActivity"))
        assertFalse(AdvertisementClassifier.isKnownAdActivity("com.tripledot.blockbash.SettingsActivity"))
        assertFalse(AdvertisementClassifier.isKnownAdActivity("com.unity3d.player.UnityPlayerActivity"))
    }

    @Test
    fun splitStoreCtaIsRecognisedButOrdinaryGameMenuIsNot() {
        assertTrue(AdvertisementClassifier.hasStrongAdMarker(listOf(
            OcrWord("Open", 0.5f, 0.7f, 0.08f, 0.02f),
            OcrWord("Store", 0.58f, 0.7f, 0.08f, 0.02f),
        )))
        assertFalse(AdvertisementClassifier.hasStrongAdMarker(listOf(
            OcrWord("PLAY LEVEL", 0.5f, 0.7f, 0.3f, 0.03f),
            OcrWord("RETRY", 0.5f, 0.8f, 0.2f, 0.03f),
        )))
    }

    @Test
    fun reviveAndExtraMoveOffersAreNotClassifiedAsAds() {
        assertTrue(AdvertisementClassifier.hasProtectedOffer(listOf(
            OcrWord("Continue?", 0.5f, 0.3f, 0.3f, 0.03f),
            OcrWord("REVIVE", 0.5f, 0.75f, 0.2f, 0.03f),
        ), WoodokuBlastProfile))
        assertTrue(AdvertisementClassifier.hasProtectedOffer(listOf(
            OcrWord("EXTRA MOVES", 0.5f, 0.4f, 0.3f, 0.03f),
        ), WoodokuBlastProfile))
    }

    @Test
    fun countdownDigitsMustBeSmallAndNearAnEdge() {
        assertTrue(AdvertisementClassifier.hasVisibleCountdown(listOf(
            OcrWord("X", 0.94f, 0.1f, 0.03f, 0.02f),
            OcrWord("5", 0.5f, 0.1f, 0.04f, 0.03f),
        )))
        assertFalse(AdvertisementClassifier.hasVisibleCountdown(listOf(
            OcrWord("5", 0.5f, 0.5f, 0.04f, 0.03f),
            OcrWord("117", 0.5f, 0.08f, 0.12f, 0.04f),
        )))
    }

    @Test
    fun adMustBeObservedTwiceBeforeItIsConfirmed() {
        val machine = AdvertisementStateMachine(confirmationMs = 600L)
        assertFalse(machine.observeEvidence("activity:AdActivity", "AdActivity|", 1_000L))
        assertEquals(AdvertisementState.AD_SUSPECTED, machine.state)
        assertFalse(machine.observeEvidence("activity:AdActivity", "AdActivity|", 1_500L))
        assertTrue(machine.observeEvidence("activity:AdActivity", "AdActivity|", 1_700L))
        assertEquals(AdvertisementState.AD_CONFIRMED, machine.state)
    }

    @Test
    fun disappearedOrChangedEvidenceCannotConfirmTheOriginalSuspectedScreen() {
        val machine = AdvertisementStateMachine(confirmationMs = 600L)
        assertFalse(machine.observeEvidence("embedded:Unity", "Unity|install", 1_000L))
        assertFalse(machine.observeEvidence(null, "Unity|", 1_700L))
        assertEquals(AdvertisementState.IDLE, machine.state)
        assertFalse(machine.observeEvidence("activity:AdActivity", "AdActivity|", 2_000L))
        assertFalse(machine.observeEvidence("embedded:Unity", "Unity|install", 2_700L))
        assertEquals(AdvertisementState.AD_SUSPECTED, machine.state)
    }

    @Test
    fun countdownBlocksCandidateAndAConfirmedTargetCanOnlyBeAttemptedOnce() {
        val machine = AdvertisementStateMachine(confirmationMs = 600L)
        machine.observeEvidence("activity:AdActivity", "AdActivity|", 1_000L)
        machine.observeEvidence("activity:AdActivity", "AdActivity|", 1_700L)
        machine.waitingForCountdown()
        assertEquals(AdvertisementState.AD_WAITING_FOR_COUNTDOWN, machine.state)
        machine.countdownCleared()
        assertFalse(machine.observeCloseCandidate("100:50", 2_000L))
        assertTrue(machine.observeCloseCandidate("100:50", 2_700L))
        assertEquals(AdvertisementState.AD_CLOSE_CONTROL_CONFIRMED, machine.state)
        assertTrue(machine.beginDismissal("100:50"))
        machine.beginVerification()
        assertEquals(AdvertisementState.AD_VERIFYING_DISMISSAL, machine.state)
        assertFalse(machine.beginDismissal("100:50"))
    }

    @Test
    fun anotherStageRequiresStableChangedSceneAndGetsItsOwnSingleAttempt() {
        val machine = AdvertisementStateMachine(confirmationMs = 600L)
        machine.observeEvidence("activity:AdActivity", "AdActivity|video", 1_000L)
        machine.observeEvidence("activity:AdActivity", "AdActivity|video", 1_700L)
        machine.observeCloseCandidate("100:50", 2_000L)
        machine.observeCloseCandidate("100:50", 2_700L)
        assertTrue(machine.beginDismissal("100:50"))
        machine.beginVerification()

        assertFalse(machine.observeNextStage("AdActivity|install open store", 3_000L))
        assertFalse(machine.observeNextStage("AdActivity|install open store", 3_500L))
        assertTrue(machine.observeNextStage("AdActivity|install open store", 3_700L))
        assertEquals(1, machine.stageIndex)
        assertEquals(AdvertisementState.AD_WAITING_FOR_CLOSE_CONTROL, machine.state)

        assertFalse(machine.observeCloseCandidate("100:50", 4_000L))
        assertTrue(machine.observeCloseCandidate("100:50", 4_700L))
        assertTrue(machine.beginDismissal("100:50"))
        machine.beginVerification()
        assertFalse(machine.beginDismissal("100:50"))
    }

    @Test
    fun googlePlayStorePackagesAreRecognisedWithoutTreatingOrdinaryAppsAsStores() {
        assertTrue(AdvertisementClassifier.isGooglePlayStorePackage("com.android.vending"))
        assertTrue(AdvertisementClassifier.isGooglePlayStorePackage("com.google.android.finsky"))
        assertFalse(AdvertisementClassifier.isGooglePlayStorePackage("com.chrome"))
        assertFalse(AdvertisementClassifier.isGooglePlayStorePackage("com.tripledot.blockbash"))
    }

    @Test
    fun playAdCtaIsProtectedButPlayLevelRemainsRecognisedAsGameMenuText() {
        assertTrue(AdvertisementClassifier.isAdCtaLabel("Play"))
        assertTrue(AdvertisementClassifier.isAdCtaLabel("PLAY NOW"))
        assertTrue(AdvertisementClassifier.isAdCtaLabel("Install"))
        assertFalse(AdvertisementClassifier.isAdCtaLabel("PLAY LEVEL 116"))
    }

    @Test
    fun thirdGooglePlayRedirectSuppressesOnlyInferredTargetUntilExplicitCloseAppears() {
        val machine = AdvertisementStateMachine(confirmationMs = 600L)
        val location = "92:12"
        machine.observeEvidence("activity:AdActivity", "AdActivity|", 1_000L)
        machine.observeEvidence("activity:AdActivity", "AdActivity|", 1_700L)

        fun attemptVisualTarget(at: Long) {
            machine.waitingForCloseControl()
            assertFalse(machine.observeCloseCandidate(location, at))
            assertTrue(machine.observeCloseCandidate(location, at + 700L))
            assertTrue(machine.beginDismissal(location))
            machine.beginVerification()
        }

        attemptVisualTarget(2_000L)
        assertEquals(1, machine.recordGooglePlayRedirect(location))
        assertFalse(machine.isInferredCloseLocationSuppressed(location))

        attemptVisualTarget(4_000L)
        assertEquals(2, machine.recordGooglePlayRedirect(location))
        assertFalse(machine.isInferredCloseLocationSuppressed(location))

        attemptVisualTarget(6_000L)
        assertEquals(3, machine.recordGooglePlayRedirect(location))
        assertTrue(machine.isInferredCloseLocationSuppressed(location))

        machine.waitingForCloseControl()
        assertFalse(machine.observeCloseCandidate(location, 8_000L))
        assertTrue(machine.observeCloseCandidate(location, 8_700L))
        assertFalse("visual-only re-tap is blocked after three Play Store redirects",
            machine.beginDismissal(location))
        assertTrue("an explicitly labelled X/Close at the same position is still allowed",
            machine.beginDismissal(location, explicitCloseLabel = true))
    }

    @Test
    fun timedOutAdFailsWithoutPermittingAnotherAction() {
        val machine = AdvertisementStateMachine(confirmationMs = 600L, timeoutMs = 2_000L)
        machine.observeEvidence("activity:AdActivity", "AdActivity|", 1_000L)
        assertTrue(machine.timedOut(3_000L))
        assertEquals(AdvertisementState.AD_FAILED, machine.state)
        assertTrue(machine.failureReason.contains("without verified gameplay"))
    }
}
