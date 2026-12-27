package com.ghosthand.app.agent

import com.ghosthand.app.vision.OcrWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PixelFlowScreensTest {
    private fun w(t: String, x: Float = .5f, y: Float = .5f) = OcrWord(t, x, y, .1f, .02f)

    @Test fun winTakesThePlainRewardNotTheAdOne() {
        val m = PixelFlowMenus.find(listOf(w("Level Complete!", y = .2f), w("Claim", .3f, .8f), w("Claim", .7f, .8f), w("x2", .75f, .79f)))!!
        assertEquals("Next", m.name); assertEquals(.3f, m.x)
    }
    @Test fun lossNeverPaysToContinue() {
        val m = PixelFlowMenus.find(listOf(w("Out of space!", y = .3f), w("Continue", y = .6f), w("900", .6f, .6f), w("Give up", y = .75f)))!!
        assertEquals("Give up", m.name)
        assertNull(PixelFlowMenus.find(listOf(w("Out of space!", y = .3f), w("Keep playing", y = .6f), w("900", .6f, .6f))))
    }
    /** A dialog goes by its X. OK is not pressed on any page, whatever else it says. */
    @Test fun okIsNeverPressed() {
        for (t in listOf("Quit this level?", "Restart level?", "Your reward", "New feature unlocked", "Something happened", "Well done!"))
            assertNull(t, PixelFlowMenus.find(listOf(w(t, y = .4f), w("OK", y = .7f), w("Okay", y = .75f))))
    }

    @Test fun aConsentPageIsNoAd() {
        val page = listOf(w("We value your privacy", y = .3f), w("Learn more", y = .5f), w("Accept", y = .8f))
        org.junit.Assert.assertFalse(PixelFlowMenus.isAd(page)); assertEquals("Needs you: consent screen", PixelFlowMenus.needsUser(page))
        org.junit.Assert.assertTrue(PixelFlowMenus.isConsentForm(page))
        org.junit.Assert.assertTrue(PixelFlowMenus.isAd(listOf(w("Install now", y = .9f), w("Privacy policy", y = .95f))))
    }

    /** After level 22: "Log in daily" is about rewards. A page that wants a log-in still stops the bot. */
    @Test fun dailyRewardsAreNoConsentPage() {
        val page = listOf(w("Daily Rewards", y = .15f), w("Log in daily and", y = .36f), w("collect your rewards.", y = .38f), w("Collect more to unlock", y = .82f), w("Tap to Continue", y = .91f))
        assertNull(PixelFlowMenus.needsUser(page)); assertNotNull(PixelFlowMenus.find(page))
        for (t in listOf("Log in to save your progress", "Login with Facebook", "Log in", "Privacy Policy. Log in daily"))
            assertEquals(t, "Needs you: consent screen", PixelFlowMenus.needsUser(listOf(w(t, y = .4f), w("Continue", y = .8f))))
    }

    @Test fun offersLivesAndConsentAreLeftAlone() {
        assertNull(PixelFlowMenus.find(listOf(w("Special offer", y = .3f), w("$4.99", y = .8f), w("Claim", .55f, .8f))))
        assertEquals("Out of lives: waiting", PixelFlowMenus.needsUser(listOf(w("More lives"), w("Refill"))))
        assertNull(PixelFlowMenus.find(listOf(w("We value your privacy"), w("OK", y = .8f))))
    }
    @Test fun homeStartsTheLevel() {
        assertEquals("Play", PixelFlowMenus.find(listOf(w("Shop", .1f, .95f), w("Level 146", .5f, .8f)))!!.name)
        assertEquals(146, PixelFlowMenus.level(listOf(w("Level 146", .5f, .05f))))
    }
    @Test fun theMapsStartTabIsNotPlay() {
        val map = listOf(w("MAX", .4f, .04f), w("LEVEL 61", .84f, .41f), w("11", y = .61f), w("Play", y = .757f), w("Start", y = .965f))
        assertEquals(.757f, PixelFlowMenus.find(map)!!.y)
        assertNull(PixelFlowMenus.find(map.filterNot { it.text == "Play" }))
    }
    @Test fun adWindowsAreToldFromTheGame() {
        for (c in listOf("com.google.android.gms.ads.AdActivity", "com.applovin.adview.AppLovinFullscreenActivity",
            "com.unity3d.services.ads.adunit.AdUnitActivity", "com.ironsource.sdk.controller.ControllerActivity",
            "com.bytedance.sdk.openadsdk.activity.TTFullScreenVideoActivity")) assertTrue(c, PixelFlow.isAdWindow(c))
        for (c in listOf("com.unity3d.player.UnityPlayerActivity", "com.unity3d.player.UnityPlayerGameActivity", null)) assertFalse("$c", PixelFlow.isAdWindow(c))
    }
    @Test fun closeIsTappedAsSoonAsItIsSteady() {
        val ads = PixelFlowAds(); val x = .95f to .04f
        // No close control for five seconds: Back only. Then it appears.
        val steps = (0L..12_000L step 200).map { it to ads.step(1000 + it, x.takeIf { _ -> it >= 5_000 }) }
        assertTrue(steps.filter { it.first < 5_000 }.none { it.second is PixelFlowAds.Step.Close })
        assertTrue(steps.count { it.first < 5_000 && it.second == PixelFlowAds.Step.Back } in 1..2)
        val taps = steps.filter { it.second is PixelFlowAds.Step.Close }.map { it.first }
        assertEquals(5_200L, taps.first())
        assertTrue(taps.zipWithNext().all { (a, b) -> b - a >= PixelFlowAds.CLOSE_EVERY_MS })
    }
    @Test fun aMovingShapeIsNotAClose() {
        val ads = PixelFlowAds()
        val steps = (0..30).map { ads.step(1000L + it * 200, (if (it % 2 == 0) .95f else .85f) to .04f) }
        assertTrue(steps.none { it is PixelFlowAds.Step.Close })
    }
    @Test fun onlyASmallLabelledCornerControlCloses() {
        fun c(l: String, x: Float, y: Float, w: Float = .08f) = PfControl(l, x, y, w, .04f)
        assertEquals(.94f to .05f, PixelFlowAds.closeControl(listOf(c("Close", .94f, .05f), c("Install", .5f, .9f))))
        assertNull(PixelFlowAds.closeControl(listOf(c("Install", .94f, .05f))))
        assertNull(PixelFlowAds.closeControl(listOf(c("Close", .5f, .5f))))
        assertNull(PixelFlowAds.closeControl(listOf(c("Close", .5f, .05f, .9f))))
        assertNull("two candidates are ambiguous", PixelFlowAds.closeControl(listOf(c("Close", .94f, .05f), c("X", .05f, .05f))))
    }
    @Test fun aButtonAndThePictureInsideItAreOneCloseControl() {
        // Either side of a rounding step, as a parent and its child report them.
        assertEquals(.939f to .05f, PixelFlowAds.closeControl(listOf(PfControl("Close", .939f, .05f, .08f, .04f), PfControl("X", .941f, .051f, .04f, .02f))))
    }
    @Test fun anXCountsOnlyInACornerAndSkipNever() {
        for (t in listOf("X", "Close", "✕")) {
            assertEquals(t, .9f to .05f, PixelFlowAds.closeText(listOf(w(t, .9f, .05f))))
            assertEquals(t, .08f to .05f, PixelFlowAds.closeText(listOf(w(t, .08f, .05f))))
            assertNull(t, PixelFlowAds.closeText(listOf(w(t, .5f, .05f)))); assertNull(t, PixelFlowAds.closeText(listOf(w(t, .9f, .5f))))
        }
        for (t in listOf("Skip", "Skip Ad >", ">>", "»", "Dismiss", "5", "Skip in 5", "Install", ">", "Reward in 10s", "Play")) assertNull(t, PixelFlowAds.closeText(listOf(w(t, .9f, .05f))))
    }
    @Test fun theFirstStartsPrivacyPageIsTheOwners() {
        // Read off the emulator's first start; also with the one telling line missing.
        val page = listOf(w("To use Pixel Flow you must affirm that"), w("you have reviewed and acknowledged"), w("our Privacy Policy."), w("Please press 'Continue' if you choose"), w("to start using our app."), w("Continue", y = .7f))
        assertEquals("Needs you: consent screen", PixelFlowMenus.needsUser(page)); assertNull(PixelFlowMenus.find(page))
        assertNull(PixelFlowMenus.find(page.filterNot { "Privacy" in it.text })); assertNull(PixelFlowMenus.find(page.filterNot { "affirm" in it.text }))
        assertFalse("a lone Continue is not trusted at once", PixelFlowMenus.find(page.takeLast(1))!!.sure)
    }
    @Test fun outOfLivesSaysHowLong() {
        assertEquals("Out of lives: waiting 12:34", PixelFlowMenus.needsUser(listOf(w("Out of lives!"), w("Next life in 12:34"), w("Refill"), w("900", .7f))))
        assertEquals("Out of lives: waiting 4:05", PixelFlowMenus.needsUser(listOf(w("More Lives"), w("4m 5s"))))
    }
    @Test fun ownDialogsNeverGetAnOk() {
        for (q in listOf("Return home?", "Quit level?", "Are you sure you want to quit?", "Leave game?")) {
            val page = listOf(w(q, y = .4f), w("You will lose a life", y = .45f), w("OK", y = .6f), w("Yes", y = .6f), w("Quit", y = .65f))
            assertNull(q, PixelFlowMenus.find(page)); assertEquals(q, "Close dialog", PixelFlowMenus.closes(page))
        }
        val rate = listOf(w("Enjoying Pixel Flow? Rate us", y = .4f), w("OK", y = .6f), w("Continue", y = .7f))
        assertNull(PixelFlowMenus.find(rate)); assertEquals("Close dialog", PixelFlowMenus.closes(rate))
    }
    @Test fun offersGoByTheirX() {
        for (page in listOf(listOf(w("Starter Pack", y = .3f), w("$6.99", y = .7f)), listOf(w("Special Offer", y = .3f), w("Continue", y = .7f)),
            listOf(w("Season Pass", y = .3f), w("4,99 €", y = .7f), w("Claim", y = .4f)))) {
            assertNull("$page", PixelFlowMenus.find(page)); assertEquals("Close offer", PixelFlowMenus.closes(page))
        }
        // A badge on the map does not turn the map into an offer.
        assertEquals("Play", PixelFlowMenus.find(listOf(w("Special offer", .1f, .3f), w("17", y = .6f), w("Play", y = .85f)))!!.name)
    }
    @Test fun theAdRewardIsNeverTheAnswer() {
        val card = listOf(w("LEVEL 31", y = .4f), w("COMPLETED!", y = .43f), w("REWARDS", y = .5f), w("10", y = .6f))
        // The two buttons apart, and read as one line.
        assertEquals(.325f, PixelFlowMenus.find(card + w("Continue", .325f, .8f) + w("20", .64f, .8f) + w("x2", .75f, .79f))!!.x)
        val m = PixelFlowMenus.find(PixelFlowMenus.apart(card + w("Continue 20 x2", .5f, .8f).copy(w = .67f), listOf(w("LEVEL", y = .4f), w("COMPLETED!", y = .43f), w("Continue", .325f, .8f), w("20", .64f, .8f), w("x2", .75f, .79f))))!!
        assertEquals(.325f, m.x)
        assertNull(PixelFlowMenus.find(card + w("Claim", .64f, .8f) + w("80", .7f, .8f)))
        assertNull(PixelFlowMenus.find(card + w("Claim 80", .64f, .8f)))
    }
    @Test fun giftsAreClaimedAndMisreadLettersForgiven() {
        for (t in listOf("CLAIM!", "CLAIMI", "CLAlM!", "Claim")) {
            val m = PixelFlowMenus.find(listOf(w("Add Tray", y = .45f), w("Add extra tray to conveyor!", y = .5f), w(t, y = .62f)))
            assertEquals(t, "Next", m?.name); assertTrue(m!!.sure)
        }
        assertEquals("Next", PixelFlowMenus.find(listOf(w("New Feature", y = .2f), w("Locks and Keys"), w("unlocked!", y = .55f), w("Contlnue", y = .9f)))!!.name)
        assertNull(PixelFlowMenus.find(listOf(w("Add Tray", y = .45f), w("CLAIM!", y = .62f), w("Watch", .6f, .62f))))
        assertNull(PixelFlowMenus.find(listOf(w("Add Tray", y = .45f), w("CLAIM!", y = .62f), w("90", .6f, .62f))))
        assertNull(PixelFlowMenus.find(listOf(w("Add Tray", y = .45f), w("Unlock", y = .62f))))
    }
    @Test fun anEventIsKnownByWhatItSaysAndNotByItsTitle() {
        val counts = listOf(w("LEVELS", .27f, .21f), w("0/7", .27f, .25f), w("23h 59m", .53f, .3f), w("PLAYERS", .73f, .21f), w("100/100", .72f, .25f))
        for (goal in listOf("Beat 7 levels without failing", "Beat 10 levels", "Be fast to win the race!")) {
            val page = counts + w("SOME TITLE", y = .09f) + w(goal, y = .15f)
            assertEquals(listOf(goal), PixelFlowMenus.eventTalk(page).map { it.text }); assertNull(PixelFlowMenus.find(page)); assertNull(PixelFlowMenus.needsUser(page))
        }
        val quest = counts + w("Beat 7 levels without failing", y = .15f)
        // The map shows such counters beside its badges, and other pages have a price, a prize or a question.
        assertTrue(PixelFlowMenus.eventTalk(counts + w("Play", y = .76f)).isEmpty())
        assertTrue(PixelFlowMenus.eventTalk(listOf(w("Beat 7 levels without failing"))).isEmpty())
        for (t in listOf("$1.99", "Claim", "COMPLETED!", "Privacy Policy", "Out of space!", "Install", "Return home?")) assertTrue(t, PixelFlowMenus.eventTalk(quest + w(t, y = .7f)).isEmpty())
    }
    @Test fun aLostConnectionIsNotALostLevel() {
        val page = listOf(w("No internet connection", y = .4f), w("Try again", y = .6f))
        assertFalse(PixelFlowMenus.isLoss(page)); assertEquals("Reconnect", PixelFlowMenus.find(page)!!.name)
    }
    @Test fun thePillIsNeverPartOfTheScreen() {
        for (t in listOf("Level 7: reading pigs", "Ad: close", "Pixel Flow: waiting for scre", "Needs you: consent screen", "Out of lives: waiting 4:05", "Waiting for game focus", "Open Pixel Flow"))
            assertTrue(t, PixelFlowMenus.ownStatusRemoved(listOf(w(t)), null, 720, 1680).isEmpty())
        // By place, whatever it says; the game's own words stay.
        val pill = PfRect(20, 1550, 520, 1650)
        assertEquals(listOf("Level 7", "Continue"), PixelFlowMenus.ownStatusRemoved(listOf(w("Level 7", y = .05f), w("consent", .3f, .95f), w("Continue", y = .8f)), pill, 720, 1680).map { it.text })
        assertNull(PixelFlowMenus.level(listOf(w("Level 7: thinking")))); assertEquals(7, PixelFlowMenus.level(listOf(w("Level 7"))))
    }
    /** The page as it stands in the game: no button on it is pressed, and the clock is read. */
    @Test fun noHeartsLeftMeansWaiting() {
        val page = listOf(w("Refill Your Hearts!", .45f, .33f), w("0", .5f, .44f), w("Next heart time:", .5f, .51f), w("13:32", .52f, .555f), w("Get", .3f, .64f), w("+1", .43f, .64f), w("Refill Now!", .69f, .62f), w("900", .65f, .66f))
        assertTrue(PixelFlowMenus.isOutOfLives(page)); assertEquals(13 * 60 + 32, PixelFlowMenus.livesWait(page))
        assertEquals("Out of lives: waiting 13:32", PixelFlowMenus.needsUser(page)); assertNull(PixelFlowMenus.find(page))
    }
    @Test fun anAdWithoutAWayOutIsLeftToTheOwner() {
        val ads = PixelFlowAds()
        val steps = (0L..180_000L step 500).map { it to ads.step(1000 + it, null) }
        // One fresh start of the game, which leaves the ad behind; if even that does not help, the owner.
        val end = steps.filter { it.first >= PixelFlowAds.GIVE_UP_MS }.map { it.second }
        assertEquals(PixelFlowAds.Step.Restart, end.first())
        assertTrue(end.drop(1).all { it == PixelFlowAds.Step.Wait("Needs you: ad has no close button") })
        assertEquals("still taken when it does come", true, listOf(ads.step(182_000, .9f to .05f), ads.step(182_100, .9f to .05f)).last() is PixelFlowAds.Step.Close)
    }
    @Test fun theEndCardsOwnXDoesNotWait() {
        val ads = PixelFlowAds()
        ads.step(1000, .95f to .04f); assertTrue(ads.step(1060, .95f to .04f) is PixelFlowAds.Step.Close)
        assertFalse("same X again only after a second", ads.step(1120, .95f to .04f) is PixelFlowAds.Step.Close)
        ads.step(1300, .06f to .04f); assertEquals(PixelFlowAds.Step.Close(.06f, .04f), ads.step(1360, .06f to .04f))
    }
    @Test fun numbersSurviveCommonMisreadings() {
        assertEquals(40, PixelFlowTable.digits("4O")); assertEquals(15, PixelFlowTable.digits("lS"))
        assertNull(PixelFlowTable.digits("5/5")); assertNull(PixelFlowTable.digits("?"))
    }
}
