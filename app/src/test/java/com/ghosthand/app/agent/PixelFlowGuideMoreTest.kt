package com.ghosthand.app.agent

import com.ghosthand.app.agent.PixelFlowGuide.Act
import com.ghosthand.app.vision.OcrWord
import com.ghosthand.app.vision.PfImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Pages that cost something, ads and other traps, on the pretend phone of [PixelFlowGuideTest]. */
class PixelFlowGuideMoreTest {
    private fun w(t: String, x: Float = .5f, y: Float = .5f, width: Float = .2f) = OcrWord(t, x, y, width, .02f)
    private class Page(val im: PfImage, val words: List<OcrWord> = emptyList(), val ad: Boolean = false, val controls: List<PfControl> = emptyList(), val away: String? = null, val board: Boolean = false)

    private class Phone(val pill: PfRect? = PILL, val ocrMs: Long = 300) {
        val guide = PixelFlowGuide(); val acts = ArrayList<Pair<Long, Act>>()
        val taps get() = acts.filter { it.second is Act.Tap }.map { it.first to it.second as Act.Tap }
        val lastSaid get() = acts.mapNotNull { (it.second as? Act.Say)?.text }.lastOrNull().orEmpty()
        val backs get() = acts.count { it.second == Act.Back }
        var now = 1_000L
        fun run(ms: Long, react: (Act) -> Unit = {}, page: (Long) -> Page) {
            var read: Page? = null; var readAt = 0L; val start = now
            while (now - start < ms) {
                val p = page(now - start)
                fun act(a: Act?) { if (a != null) { acts += now to a; react(a) } }
                if (p.away != null) act(guide.outside(now, p.away.ifEmpty { null }))
                else {
                    guide.inside(now)
                    if (p.board) { guide.board(now, p.ad); read = null }
                    else {
                        val v = PixelFlowGuide.View(now, p.im, p.ad, pill) { p.controls }
                        val seen = guide.frame(v); val old = read; val done = old != null && now - readAt >= ocrMs
                        if (old == null || done) { read = p; readAt = now }
                        if (seen is Act.Tap) act(seen)
                        else if (done) { val next = guide.words(v, old!!.im, old.words, old.words); act(if (seen == Act.Back) seen else next) }
                        else act(seen)
                    }
                }
                now += if (ms >= 20_000) 240 else 60 // long waits need no fine steps
            }
        }
    }

    private class Canvas(color: Int) {
        val px = IntArray(W * H) { color }
        fun rect(x0: Int, y0: Int, x1: Int, y1: Int, c: Int) = apply { for (y in maxOf(0, y0) until minOf(H, y1)) for (x in maxOf(0, x0) until minOf(W, x1)) px[y * W + x] = c }
        fun disc(cx: Int, cy: Int, r: Int, c: Int) = apply { for (y in cy - r..cy + r) for (x in cx - r..cx + r) if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r && y in 0 until H && x in 0 until W) px[y * W + x] = c }
        fun cross(cx: Int, cy: Int, r: Int, c: Int, thick: Int = 2) = apply { for (i in -r..r) for (t in -thick..thick) for (s in listOf(1, -1)) px[(cy + i * s) * W + cx + i + t] = c }
        fun label(cx: Int, cy: Int) = apply { for (i in -2..2) rect(cx + i * 22 - 6, cy - 18, cx + i * 22 + 6, cy + 18, WHITE) }
        val im get() = PfImage(px.copyOf(), W, H)
    }

    private fun card(buttonX: Int = 359, half: Int = 146, trophy: Boolean = true, adButton: Boolean = false, coin: Boolean = false) = Canvas(DARK).apply {
        rect(60, 600, 660, 1250, CARD)
        rect(buttonX - half, 1080, buttonX + half, 1198, GREEN); label(buttonX, 1139)
        if (coin) disc(buttonX + 90, 1139, 24, GOLD)
        if (trophy) rect(270, 330, 450, 560, GOLD)
        if (adButton) { rect(372, 1080, 604, 1198, GOLD); label(480, 1139) }
    }.im
    private val plain = Canvas(0x3C3F66).im
    private val picture = Canvas(0x808080).rect(0, 300, W, 1300, 0xC04020).im
    /** A dialog with no X anywhere. */
    private val noCross = Canvas(DARK).rect(60, 500, 660, 1250, CARD).im

    @Test fun aLostPageWithOnlyPaidWaysOnIsNotTouched() {
        val p = Phone()
        val words = listOf(w("Out of space!", y = .35f), w("Keep playing", y = .678f), w("900", .65f, .678f), w("$6.99", y = .8f))
        // The page stays whatever is tried: three fresh starts, then the owner.
        p.run(150_000) { Page(card(trophy = false, coin = true), words) }
        assertTrue("${p.taps}", p.taps.isEmpty())
        assertEquals(3, p.acts.count { it.second == Act.Restart })
        assertTrue(p.lastSaid, p.lastSaid.startsWith("Needs you"))
    }

    /** Seen on the owner's phone at level 89: the lit card of a sale beside a lost level's page was pressed as a lesson. */
    @Test fun nothingLitIsPressedAfterALossOrBesideAPrice() {
        val lit = Canvas(0x08080D).disc(280, 1585, 62, 0x40B4FF).disc(340, 1650, 26, 0xF39B6A).im
        val loss = listOf(w("Out of space!", y = .2f), w("Christmas Sale", y = .8f), w("USD 5.99", .73f, .81f))
        // The page is read once, and after that the words are missed.
        val p = Phone(); p.run(20_000) { t -> Page(lit, if (t < 1_500) loss else emptyList()) }
        assertTrue("${p.taps}", p.taps.none { it.second.name == "lesson" })
        val q = Phone(); q.run(6_000) { t -> Page(lit, if (t < 1_500) listOf(w("Christmas Sale", y = .8f), w("USD 5.99", .73f, .81f)) else emptyList()) }
        assertTrue("${q.taps}", q.taps.none { it.second.name == "lesson" })
        // A lesson of its own is still followed.
        val r = Phone(); r.run(3_000) { Page(lit) }
        assertEquals("lesson", r.taps.first().second.name)
    }

    /** The store's window, opened by a press in the game: Back closes it. */
    @Test fun aPurchaseWindowIsLeftByBack() {
        val lit = Canvas(0x08080D).disc(280, 1585, 62, 0x40B4FF).disc(340, 1650, 26, 0xF39B6A).im
        val p = Phone(); var pressed = 0L
        // Its window has no name at first, and it opens over the board at once.
        p.run(6_000, { if (it is Act.Tap && pressed == 0L) pressed = p.now }) { when {
            pressed == 0L -> Page(lit); p.now - pressed < 300 -> Page(lit); p.now - pressed < 700 -> Page(lit, away = ""); else -> Page(lit, away = "com.android.vending")
        } }
        assertTrue("${p.acts.takeLast(6)}", p.acts.any { it.second == Act.Back })
        assertTrue("${p.taps}", p.taps.all { it.first <= pressed })
    }

    @Test fun anAdsXIsTappedInWhicheverCornerItStands() {
        // The lower marks stand above the pill, which is left out of the search.
        for ((x, y) in listOf(60 to 60, 660 to 60, 60 to 1520, 660 to 1520)) {
            val p = Phone(); val im = Canvas(0x808080).cross(x, y, 16, WHITE).im
            p.run(3_000) { Page(im, listOf(w("Install", y = .9f)), ad = true) }
            assertTrue("no tap at $x,$y", p.taps.isNotEmpty())
            assertTrue("$x,$y ${p.taps}", p.taps.all { abs(it.second.x * W - x) < 8 && abs(it.second.y * H - y) < 8 })
        }
    }

    @Test fun aCountdownIsNotAnXUntilItTurnsIntoOne() {
        val p = Phone()
        p.run(5_000) { t ->
            val corner = when { t < 1_000 -> "5"; t < 2_000 -> "4"; t < 3_000 -> "3"; else -> "X" }
            Page(picture, listOf(w(corner, .92f, .036f, .03f), w("Install", y = .9f)), ad = true)
        }
        assertTrue(p.taps.isNotEmpty())
        assertTrue("${p.taps}", p.taps.all { it.first >= 4_000 && abs(it.second.x - .92f) < .02f && abs(it.second.y - .036f) < .015f })
    }

    @Test fun twoCloseLabelsInTwoCornersAreNeverTapped() {
        val byControl = Phone()
        byControl.run(150_000) { Page(picture, ad = true, controls = listOf(PfControl("Close", .92f, .04f, .08f, .04f), PfControl("Close ad", .08f, .04f, .08f, .04f))) }
        val byText = Phone()
        byText.run(150_000) { Page(picture, listOf(w("X", .92f, .04f, .03f), w("Close", .08f, .04f, .08f)), ad = true) }
        assertTrue("${byControl.taps}", byControl.taps.isEmpty())
        assertTrue("${byText.taps}", byText.taps.isEmpty())
    }

    @Test fun aRatingPageIsPutOffAndNeverAccepted() {
        val words = listOf(w("Rate us", y = .35f), w("OK", y = .6f))
        val p = Phone(); p.run(2_000) { Page(noCross, words + w("Later", y = .7f)) }
        assertTrue(p.taps.isNotEmpty())
        assertTrue("${p.taps}", p.taps.all { abs(it.second.y - .7f) < .01f })
        val q = Phone(); q.run(60_000) { Page(noCross, words) }
        assertTrue("${q.taps}", q.taps.isEmpty())
    }

    @Test fun loadingIsOnlyWaitedFor() {
        val p = Phone(); p.run(60_000) { Page(plain, listOf(w("Loading", y = .93f))) }
        assertTrue("${p.taps}", p.taps.isEmpty()); assertEquals(0, p.backs)
    }

    @Test fun thePillOverOtherTextDoesNotHoldUpTheWinCard() {
        val p = Phone(); var gone = false
        // Read without regard to the pill, the word under it would make this an ad.
        val words = listOf(w("COMPLETED!"), w("Continue", y = .678f), w("Install", .3f, .955f))
        p.run(3_000, { if (it is Act.Tap) gone = true }) { t ->
            when {
                t < 300 -> Page(plain, board = true)
                gone -> Page(plain)
                else -> Page(card(), words)
            }
        }
        val (at, tap) = p.taps.single()
        assertTrue("${at - 1_300}", at - 1_300 <= 120); assertEquals("Next", tap.name); assertEquals(.678f, tap.y, .01f)
    }

    @Test fun aConsentPageThatLooksLikeAWinIsNeverPressed() {
        val p = Phone()
        val page = Page(card(), listOf(w("Please accept our Privacy Policy", y = .5f), w("Continue", y = .678f)))
        p.run(30_000) { t -> if (t in 1_000L until 1_300L) Page(plain, board = true) else page }
        assertTrue("${p.taps}", p.taps.isEmpty())
    }

    @Test fun aStoreThatClosesByItselfGetsOneBackOnly() {
        val p = Phone()
        p.run(1_000) { Page(picture, listOf(w("Install", y = .9f)), ad = true) }
        val left = p.now
        p.run(1_000) { Page(plain, away = "com.android.vending") }
        p.run(3_000) { Page(plain, board = true) }
        val after = p.acts.filter { it.first >= left }.map { it.second }
        assertEquals(1, after.count { it == Act.Back }); assertEquals(0, after.count { it == Act.Reopen })
    }

    @Test fun aGameUpdateIsPutOff() {
        val p = Phone()
        val words = listOf(w("Update available", y = .4f), w("Update", y = .678f), w("Later", y = .8f))
        p.run(5_000) { Page(card(trophy = false), words) }
        assertTrue(p.taps.isNotEmpty())
        assertTrue("${p.taps}", p.taps.all { abs(it.second.y - .8f) < .01f })
    }

    // ---- the page of an event ("Fire Quest"), words as read on the phone on 2026-12-26 --------------

    private val quest = listOf(w("FIRE QUEST", .51f, .09f), w("Beat 7 levcls without failing", .50f, .15f), w("to win the challenge!", .50f, .17f), w("LEVELS", .27f, .21f),
        w("O/7", .27f, .25f), w("23h 59m", .53f, .30f), w("Grand Prize)", .42f, .41f), w("10000", .44f, .43f), w("PLAYERS", .73f, .21f), w("100/100O", .72f, .25f))
    private val questHint = quest + listOf(w("There are 100", .83f, .75f), w("players \u00een the", .83f, .77f), w("challenge!", .83f, .80f))
    private val questPage = Canvas(0x4048C0).rect(0, 120, W, 490, 0xBEC5FF).rect(630, 136, 688, 194, 0xE90000).cross(659, 165, 13, WHITE, 3)
    /** The hint dims all but its bubble to about a seventh, the X as well. */
    private val questDim = Canvas(0).apply {
        for (i in px.indices) { val c = questPage.px[i]; px[i] = ((c shr 16 and 255) * 35 / 255 shl 16) or ((c shr 8 and 255) * 35 / 255 shl 8) or (c and 255) * 35 / 255 }
        rect(460, 1220, 720, 1370, 0xFFE020)
    }.im
    private fun isX(t: Act.Tap) = abs(t.x * W - 659) < 8 && abs(t.y * H - 165) < 8
    /** On a sentence of the page or on the hint's own bubble. */
    private fun isTalk(t: Act.Tap) = questHint.any { it.x == t.x && it.y == t.y && it.text.count { c -> c == ' ' } >= 2 }

    @Test fun anEventsHintIsTappedAwayAndThePageGoesByItsX() {
        val p = Phone(); var hint = true; var open = true; var done = 0L
        p.run(6_000, { if (it is Act.Tap) { if (hint) hint = false else if (open && isX(it)) { open = false; done = p.now } } }) {
            when { hint -> Page(questDim, questHint); open -> Page(questPage.im, quest); else -> Page(plain, listOf(w("Play", y = .76f))) }
        }
        assertEquals("${p.taps}", listOf("Dismiss hint", "Close event", "Play"), p.taps.map { it.second.name }.distinct())
        assertEquals(1, p.taps.count { it.second.name == "Dismiss hint" }); assertTrue(isTalk(p.taps.first().second))
        assertTrue("$done", done in 1L..3_000L); assertEquals(0, p.backs)
    }

    @Test fun aHintThatStaysIsTriedElsewhereAndThenLeftByBack() {
        val p = Phone()
        // After a level: a game that has only just started is given longer.
        p.run(300) { Page(plain, board = true) }
        p.run(40_000) { Page(questDim, questHint) }
        val at = p.taps.map { it.second.x to it.second.y }
        assertTrue("$at", at.size == 5 && at.distinct().size == 2 && p.taps.all { isTalk(it.second) })
        assertTrue(p.taps.zipWithNext().all { (a, b) -> b.first - a.first >= 1_000 })
        val back = p.acts.first { it.second == Act.Back }.first
        assertTrue("$back", back in 8_000L..12_000L); assertTrue(p.acts.any { it.second == Act.Restart })
    }

    @Test fun aSecondHintIsTappedAwayAsWell() {
        val p = Phone(); var hints = 2; var open = true
        p.run(6_000, { if (it is Act.Tap) { if (hints > 0) hints-- else if (isX(it)) open = false } }) {
            when { hints > 0 -> Page(questDim, questHint); open -> Page(questPage.im, quest); else -> Page(plain) }
        }
        assertTrue("${p.taps}", !open); assertEquals(0, p.backs)
    }

    /** Buttons of an event are not pressed while its X is in sight, whatever they say. */
    @Test fun anEventIsNeverJoined() {
        for (b in listOf("Start", "Play", "Continue", "Let's go", "OK")) {
            val p = Phone(); p.run(5_000) { Page(questPage.im, quest + w(b, y = .8f)) }
            assertTrue("$b ${p.taps}", p.taps.isNotEmpty() && p.taps.all { isX(it.second) })
        }
    }

    /** Labelled controls belong to an ad, and an ad's words are never tapped. */
    @Test fun anAdThatLooksLikeAnEventIsNotTapped() {
        val p = Phone(); p.run(5_000) { Page(questDim, questHint, controls = listOf(PfControl("Get it", .5f, .9f, .3f, .05f))) }
        assertTrue("${p.taps}", p.taps.isEmpty())
    }

    @Test fun aPriceOnAnEventLeavesOnlyItsX() {
        for (price in listOf("$4.99", "USD 4.99")) {
            val p = Phone(); p.run(5_000) { Page(questPage.im, quest + w(price, y = .8f)) }
            assertTrue("${p.taps}", p.taps.isNotEmpty() && p.taps.all { isX(it.second) })
            // Dimmed, its X cannot be made out: then nothing at all is tapped.
            val q = Phone(); q.run(30_000) { Page(questDim, questHint + w(price, y = .8f)) }
            assertTrue("${q.taps}", q.taps.isEmpty())
        }
    }

    @Test fun consentOnAPageLikeAnEventsStillStopsTheBot() {
        for (im in listOf(questPage.im, questDim)) {
            val p = Phone(); p.run(30_000) { Page(im, questHint + w("By joining you accept our Privacy Policy", y = .85f) + w("Continue", y = .9f)) }
            assertTrue("${p.taps}", p.taps.isEmpty()); assertEquals(0, p.backs)
            assertEquals("Needs you: consent screen", p.lastSaid)
        }
    }

    private companion object {
        const val W = 720; const val H = 1680
        const val DARK = 0x0D0D15; const val CARD = 0x2DA0FE; const val GREEN = 0x67EF77; const val GOLD = 0xFEC640; const val WHITE = 0xFFFFFF
        val PILL = PfRect(27, 1566, 505, 1646)
    }
}
