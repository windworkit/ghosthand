package com.ghosthand.app.agent

import com.ghosthand.app.agent.PixelFlowGuide.Act
import com.ghosthand.app.vision.OcrWord
import com.ghosthand.app.vision.PfImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Whole ways from level to level on a pretend phone: a capture every 60 ms, words 300 ms late. */
class PixelFlowGuideTest {
    private fun w(t: String, x: Float = .5f, y: Float = .5f, width: Float = .2f) = OcrWord(t, x, y, width, .02f)
    private class Page(val im: PfImage, val words: List<OcrWord> = emptyList(), val ad: Boolean = false, val controls: List<PfControl> = emptyList(), val away: String? = null, val board: Boolean = false)

    /** Runs the same loop as the player. [page] gives what is on screen at a time; [react] hears every act. */
    private class Phone(val pill: PfRect? = PILL, val ocrMs: Long = 300) {
        val guide = PixelFlowGuide(); val acts = ArrayList<Pair<Long, Act>>()
        val taps get() = acts.filter { it.second is Act.Tap }.map { it.first to it.second as Act.Tap }
        val said get() = acts.mapNotNull { (it.second as? Act.Say)?.text }.distinct()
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

    // ---- painted screens ----------------------------------------------------------------------

    private class Canvas(color: Int) {
        val px = IntArray(W * H) { color }
        fun rect(x0: Int, y0: Int, x1: Int, y1: Int, c: Int) = apply { for (y in maxOf(0, y0) until minOf(H, y1)) for (x in maxOf(0, x0) until minOf(W, x1)) px[y * W + x] = c }
        fun disc(cx: Int, cy: Int, r: Int, c: Int) = apply { for (y in cy - r..cy + r) for (x in cx - r..cx + r) if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r && y in 0 until H && x in 0 until W) px[y * W + x] = c }
        fun cross(cx: Int, cy: Int, r: Int, c: Int, thick: Int = 2) = apply { for (i in -r..r) for (t in -thick..thick) for (s in listOf(1, -1)) px[(cy + i * s) * W + cx + i + t] = c }
        /** White letters: three bars. */
        fun label(cx: Int, cy: Int) = apply { for (i in -2..2) rect(cx + i * 22 - 6, cy - 18, cx + i * 22 + 6, cy + 18, WHITE) }
        val im get() = PfImage(px.copyOf(), W, H)
    }

    /** The card of the real game (loading.png in the captures): button 213..505 x 1080..1198 when it stands alone. */
    private fun card(buttonX: Int = 359, half: Int = 146, trophy: Boolean = true, adButton: Boolean = false, coin: Boolean = false) = Canvas(DARK).apply {
        rect(60, 600, 660, 1250, CARD)
        rect(buttonX - half, 1080, buttonX + half, 1198, GREEN); label(buttonX, 1139)
        if (coin) disc(buttonX + 90, 1139, 24, GOLD)
        if (trophy) rect(270, 330, 450, 560, GOLD)
        if (adButton) { rect(372, 1080, 604, 1198, GOLD); label(480, 1139) }
    }.im
    private val plain = Canvas(0x3C3F66).im
    private fun boardThen(ms: Long, page: (Long) -> Page): (Long) -> Page = { t -> if (t < ms) Page(plain, board = true) else page(t - ms) }

    // ---- winning ------------------------------------------------------------------------------

    @Test fun theWinCardIsLeftWithinTwoCaptures() {
        val p = Phone(); var gone = false
        p.run(2_000, { if (it is Act.Tap) gone = true }, boardThen(300) { if (gone) Page(plain) else Page(card(), listOf(w("COMPLETED!"), w("Continue", y = .678f))) })
        val (at, tap) = p.taps.single()
        println("PF win card to tap: ${at - 1_300} ms")
        assertTrue("${at - 1_300}", at - 1_300 <= 60); assertEquals("Next", tap.name); assertEquals(.5f, tap.x, .01f); assertEquals(.678f, tap.y, .01f)
    }
    @Test fun besideTheAdRewardOnlyContinueIsTapped() {
        val p = Phone()
        p.run(3_000, page = boardThen(300) { Page(card(234, 114, adButton = true), listOf(w("LEVEL 31"), w("COMPLETED!"), w("REWARDS"), w("Continue 20 x2", .5f, .678f))) })
        assertTrue(p.taps.isNotEmpty()); assertTrue(p.taps.all { abs(it.second.x - 234f / W) < .01f })
    }
    @Test fun aWinCardFoundLateOrUnreadableIsLeftToo() {
        // No board seen before, and only scraps of its text: the bot was started here, or the letters were not made out.
        // "Continue80" is what the emulator really read before level 15, as one word between the two buttons.
        for (said in listOf(listOf(w("LEVEL 14", y = .35f), w("COMPLETED!", y = .375f), w("REWARDS", y = .45f), w("40", y = .58f), w("1520", .8f, .06f), w("Continue80", .5f, .67f)), listOf(w("Continue 80 x2", .5f, .678f)), listOf(w("LEVFL I2", y = .4f)), emptyList())) {
            val p = Phone(); p.run(1_500) { Page(card(234, 114, adButton = true), said) }
            assertTrue("$said", p.taps.isNotEmpty()); assertTrue(p.taps.all { abs(it.second.x - 234f / W) < .02f })
        }
    }
    @Test fun aGreenPriceIsNeverTapped() {
        val p = Phone()
        p.run(20_000, page = boardThen(300) { Page(card(coin = true), listOf(w("Out of space!", y = .4f), w("Continue", .45f, .678f), w("900", .6f, .678f))) })
        // The same without a coin, and without the trophy: words decide, and words say money.
        p.run(20_000, page = boardThen(300) { Page(card(trophy = false), listOf(w("Fail Offer", y = .4f), w("$6.99", .5f, .678f))) })
        assertTrue("${p.taps}", p.taps.isEmpty())
    }
    @Test fun aGrowingCardIsNotTappedInFlight() {
        val p = Phone()
        p.run(360, page = boardThen(60) { t -> Page(card(300 + (t / 60).toInt() * 15), emptyList()) })
        assertTrue(p.taps.isEmpty())
    }
    @Test fun aButtonThatDoesNothingIsReportedNotHammered() {
        val p = Phone()
        p.run(60_000, page = boardThen(60) { Page(card(), listOf(w("COMPLETED!"), w("Continue", y = .678f))) })
        assertTrue("Needs you: Next does nothing" in p.said); assertTrue("${p.taps.size}", p.taps.size in 8..20)
    }

    // ---- pages between ------------------------------------------------------------------------

    @Test fun aGiftIsClaimedWithinASecond() {
        val p = Phone(); var gone = false
        val page = Page(card(trophy = false), listOf(w("Add Tray", y = .4f), w("Add extra tray to conveyor!", y = .45f), w("CLAIMI", y = .678f)))
        p.run(3_000, { if (it is Act.Tap) gone = true }, boardThen(300) { if (gone) Page(plain) else page })
        println("PF gift card to tap: ${p.taps.first().first - 1_300} ms (words take 300)")
        assertTrue(p.taps.single().first - 1_300 < 1_000)
    }
    @Test fun aNewFeatureWaitsForItsContinue() {
        // As on the real page before level 8: the button fades in 1.6 s after the words. Slow words must not matter then.
        val text = listOf(w("New Feature", y = .2f), w("Surprise Pig", y = .6f), w("unlocked!", y = .63f), w("Pig with hidden features!", y = .71f))
        val blue = Canvas(0x05478A).im; val button = Canvas(0x05478A).rect(225, 1330, 495, 1445, GOLD).label(360, 1387).im
        for (slow in listOf(300L, 900L)) {
            val p = Phone(ocrMs = slow); var gone = false
            p.run(5_000, { if (it is Act.Tap) gone = true }) { t -> if (gone) Page(plain) else if (t < 1_600) Page(blue, text) else Page(button, text + w("Continue", y = .826f)) }
            val (at, tap) = p.taps.single()
            println("PF New Feature button to tap: ${at - 2_600} ms, words $slow ms")
            assertTrue("$at", at - 2_600 in 0..120); assertEquals("Next", tap.name); assertEquals(.826f, tap.y, .01f); assertEquals(0, p.backs)
        }
        // The same button on a page that says something else.
        val q = Phone(); q.run(3_000) { Page(button, listOf(w("Special offer", y = .2f), w("$4.99", y = .826f))) }
        assertTrue(q.taps.isEmpty())
    }
    @Test fun loadingAndMapNeedNoHelp() {
        val p = Phone(); val map = Canvas(0x2060E0).rect(230, 1380, 490, 1500, GOLD).label(360, 1440).im
        p.run(5_000) { t -> if (t < 3_000) Page(plain, listOf(w("PIXEL"), w("FLOW"), w("Loading..", y = .93f))) else Page(map, listOf(w("MAX", .4f, .05f), w("18", y = .74f), w("Play", y = .857f))) }
        assertEquals("Play", p.taps.first().second.name); assertTrue(p.taps.first().first - 4_000 < 800); assertEquals(0, p.backs)
    }
    /** Blue from edge to edge, the golden path in pieces between the numbers, and the button. */
    private fun map(path: Boolean = true) = Canvas(0x1488FF).apply {
        if (path) { rect(354, 512, 367, 640, 0xFFCA00); rect(354, 815, 367, 880, 0xFFCA00) }
        rect(188, 1200, 532, 1350, 0xF9D160); label(360, 1270)
    }.im
    @Test fun fromTheLastCubeToTheNextLevelByWayOfTheMap() {
        // Level 10 to 11 on the real phone: card with both buttons, Loading, map, Loading, board. Words take 1.5 s here, as on the slow emulator.
        val p = Phone(ocrMs = 1_500); var stage = 0; var since = 0L; var t0 = 0L
        val map = map(); val both = card(234, 114, adButton = true)
        val loading = Page(plain, listOf(w("Loading.", y = .93f)))
        p.run(16_000, { if (it is Act.Tap) { stage++; since = t0 } }) { t ->
            t0 = t
            when {
                stage == 0 -> if (t < 300) Page(plain, board = true) else Page(both, listOf(w("LEVEL 10 COMPLETED!"), w("REWARDS"), w("Continue", .325f, .678f), w("80", .67f, .678f)))
                t - since < 3_000 -> loading
                stage == 1 -> Page(map, listOf(w("MAX", .4f, .04f), w("11", y = .6f), w("Play", y = .757f), w("Start", y = .965f)))
                else -> Page(plain, board = true)
            }
        }
        assertEquals(listOf("Next", "Play"), p.taps.map { it.second.name }); assertEquals(0, p.backs)
        assertEquals(234f / W, p.taps[0].second.x, .01f); assertEquals(1275f / H, p.taps[1].second.y, .01f)
        val next = p.taps[0].first - 1_300; val play = p.taps[1].first - p.taps[0].first - 3_000
        println("PF card to Continue $next ms, map to Play $play ms, with words taking 1500 ms")
        assertTrue("$next $play", next <= 60 && play <= 180)
    }
    @Test fun aYellowButtonWithoutTheMapIsNotPlay() {
        val p = Phone(); p.run(5_000) { Page(map(path = false), listOf(w("Watch", .4f, .757f), w("80", .55f, .757f))) }
        assertTrue(p.taps.isEmpty())
    }
    @Test fun theMapUnderAnEndedAdsNameIsTheMap() {
        val p = Phone(); p.run(5_000) { Page(map(), listOf(w("Play", y = .757f)), ad = true) }
        assertEquals("Play", p.taps.first().second.name); assertTrue(p.taps.first().first - 1_000 in 2_400..4_500)
    }
    @Test fun anotherPageUnderOldWordsIsNotTapped() {
        // The words are those of a page that went away while they were read.
        val p = Phone(); val page = card(trophy = false)
        p.run(600) { t -> if (t < 200) Page(page, listOf(w("Claim", y = .678f))) else Page(plain) }
        assertTrue(p.taps.isEmpty())
    }

    // ---- lessons ------------------------------------------------------------------------------

    private fun boosterLesson(cx: Int) = Canvas(0x08080D).disc(cx, 1585, 62, 0x40B4FF).disc(cx + 60, 1650, 26, 0xF39B6A)
    @Test fun aBoosterLessonIsFollowedBesideThePill() {
        for (cx in listOf(125, 620)) {
            val im = boosterLesson(cx).rect(PILL.left, PILL.top, PILL.right, PILL.bottom, 0x26251E).im
            val p = Phone(); p.run(600) { Page(im, listOf(w("Tap your", .15f, .87f), w("powerup!", .15f, .89f))) }
            val t = p.taps.first().second
            assertEquals("lesson", t.name); assertTrue("$cx ${t.x}", abs(t.x * W - cx) < 40)
            assertFalse("$cx on the pill", t.x * W >= PILL.left && t.x * W <= PILL.right && t.y * H >= PILL.top && t.y * H <= PILL.bottom)
            assertTrue(abs(t.y * H - 1585) < 62)
        }
    }
    @Test fun aDarkAdWithSomethingBrightIsNotALesson() {
        val p = Phone(); p.run(5_000) { Page(boosterLesson(620).im, listOf(w("Best game ever")), controls = listOf(PfControl("Get it", .86f, .94f, .3f, .06f))) }
        assertTrue("${p.taps}", p.taps.isEmpty())
        // Unity's own full-screen view is no such control.
        val q = Phone(); q.run(600) { Page(boosterLesson(620).im, controls = listOf(PfControl("Game view", .5f, .5f, 1f, 1f))) }
        assertEquals("lesson", q.taps.first().second.name)
    }
    /** Purple picture in a pink frame; under the banner two columns, purple and yellow in front, pink behind the yellow. */
    private fun banner() = Canvas(0x3C3F66).rect(150, 200, 570, 650, PINK).rect(180, 230, 540, 620, PURPLE).rect(36, 770, 684, 912, CARD).apply {
        for ((x, colors) in listOf(260 to listOf(PURPLE, YELLOW), 400 to listOf(YELLOW, PINK))) for ((r, c) in colors.withIndex()) rect(x - 46, 1040 + r * 123, x + 46, 1145 + r * 123, c)
    }.im
    @Test fun theHandTakesAPigFromTheOutsideOfThePicture() {
        val p = Phone(TOP); val lesson = boosterLesson(280).im; var step = 0
        val say = listOf(w("HAND", .3f, .47f), w("Pick any pig or item in the queue.", y = .5f))
        p.run(6_000, { if (it is Act.Tap) step++ }) { when (step) { 0 -> Page(lesson); 1 -> Page(banner(), say); else -> Page(plain, board = true) } }
        assertEquals(listOf("lesson", "Use booster"), p.taps.map { it.second.name })
        assertEquals("pink pig", 400f / W, p.taps[1].second.x, .02f); assertEquals((1092f + 123) / H, p.taps[1].second.y, .02f)
        assertTrue(p.taps[1].first - p.taps[0].first < 1_000)
        // The words cannot be read: a pig all the same, and only now and then.
        val q = Phone(TOP); q.run(8_000) { Page(banner(), listOf(w("HRND", .3f, .47f))) }
        assertTrue("${q.taps}", q.taps.size in 1..4 && q.taps[0].second.y > .6f && q.taps[0].first - 1_000 < 4_500)
        // "Select a color" wants a cube.
        val c = Phone(TOP); c.run(1_000) { Page(banner(), listOf(w("SUPER PIG", y = .47f), w("Select a color to shoot with super powers!", y = .5f))) }
        assertTrue(c.taps.first().second.let { it.x * W in 150f..570f && it.y * H in 200f..650f })
    }
    @Test fun aLessonAboutSomethingNewFollowsItsHand() {
        // A grey thing lit up in the middle, which no rule knows; the hand's finger lies on it.
        fun lesson(say: String) = Page(Canvas(0x08080D).rect(300, 700, 380, 780, 0xC0C0C0).rect(365, 765, 440, 850, 0xFEC68A).im, listOf(w(say, y = .35f)))
        val p = Phone(TOP); p.run(5_000) { lesson("Look at this!") }
        val t = p.taps.first().second
        assertEquals("lesson", t.name); assertTrue("${t.x * W} ${t.y * H}", t.x * W in 300f..380f && t.y * H in 700f..780f)
        assertTrue("one tap at a time", p.taps.zipWithNext().all { (a, b) -> b.first - a.first >= 1_500 })
        for (bad in listOf("Get it for $4.99", "Special offer")) { val q = Phone(TOP); q.run(6_000) { lesson(bad) }; assertTrue(q.taps.isEmpty()) }
    }
    @Test fun aBoosterWithAPriceIsNoLesson() {
        val p = Phone(TOP); p.run(7_000) { Page(boosterLesson(280).disc(255, 1600, 18, 0xFFC846).im, listOf(w("900", .37f, .95f))) }
        assertTrue("${p.taps}", p.taps.isEmpty())
    }
    @Test fun tapAnywherePagesGoOn() {
        for (t in listOf("Tap to continue", "Tap anywhere to continue", "TAP TO CLOSE", "Tap to start")) {
            val p = Phone(); p.run(1_000) { Page(plain, listOf(w("Shuffle", y = .3f), w(t, y = .8f))) }
            assertEquals(t, "Next", p.taps.firstOrNull()?.second?.name)
        }
        assertEquals(null, PixelFlowMenus.find(listOf(w("Tap to watch video and continue", y = .8f))))
    }
    @Test fun somethingRestlessInTheDarkDoesNotStopTheReading() {
        val p = Phone(); val text = listOf(w("Tap to Continue", y = .4f))
        p.run(3_000) { t -> Page(Canvas(0x08080D).rect(200 + (t / 60 % 5).toInt() * 40, 1100, 300 + (t / 60 % 5).toInt() * 40, 1220, 0xFF40A0).im, text) }
        assertEquals("Next", p.taps.first().second.name)
    }

    // ---- losing, lives, consent, offers -------------------------------------------------------

    private val popup = Canvas(DARK).rect(60, 500, 660, 1250, CARD).cross(610, 540, 17, WHITE, 3).im
    @Test fun aLostLevelIsGivenUpAtOnceAndForFree() {
        val p = Phone()
        p.run(1_000) { Page(popup, listOf(w("Out of space!", y = .35f), w("Keep playing", y = .6f), w("900", .65f, .6f))) }
        assertTrue(p.guide.lost); assertEquals("Close loss", p.taps.first().second.name); assertEquals(610f / W, p.taps.first().second.x, .01f)
        val q = Phone(); q.run(1_000) { Page(popup, listOf(w("Level failed", y = .35f), w("Watch", .4f, .6f), w("Try again", y = .7f))) }
        assertEquals("Retry", q.taps.first().second.name)
    }
    @Test fun dialogsAndOffersGoByTheirX() {
        for (words in listOf(listOf(w("Return home?"), w("OK", y = .7f)), listOf(w("Starter Pack"), w("$4.99", y = .7f)), listOf(w("Rate us"), w("OK", y = .7f)))) {
            val p = Phone(); p.run(1_000) { Page(popup, words) }
            assertTrue("$words ${p.taps}", p.taps.isNotEmpty() && p.taps.all { it.second.x > .8f && it.second.y < .4f })
        }
    }
    @Test fun consentIsNeverPressedEvenWhenMisread() {
        val p = Phone()
        val full = listOf(w("you must affirm that you have reviewed our Privacy Policy", y = .5f), w("Continue", y = .678f)); val poor = full.takeLast(1)
        p.run(120_000) { t -> Page(card(trophy = false), if (t / 1000 % 3 == 0L) full else poor) }
        assertTrue(p.taps.isEmpty()); assertEquals(0, p.backs); assertTrue("Needs you: consent screen" in p.said)
    }
    @Test fun withoutLivesItWaitsAndThenGoesOn() {
        val p = Phone(); val words = listOf(w("Out of lives!", y = .4f), w("Next life in 0:20", y = .45f), w("Refill", y = .7f), w("900", .6f, .7f))
        p.run(18_000) { Page(popup, words) }
        assertTrue(p.taps.isEmpty()); assertEquals(0, p.backs); assertTrue("Out of lives: waiting 0:20" in p.said)
        p.run(6_000) { Page(popup, words) }
        assertTrue(p.taps.isNotEmpty() && p.taps.all { it.second.name == "Close lives" && it.second.x > .8f })
    }

    // ---- ads ----------------------------------------------------------------------------------

    private val picture = Canvas(0x808080).rect(0, 300, W, 1300, 0xC04020).im
    @Test fun anAdInItsOwnWindowIsLeftByItsLateX() {
        val p = Phone(); val x = Canvas(0x808080).cross(660, 60, 16, WHITE).im
        p.run(7_000) { t -> if (t < 5_000) Page(picture, listOf(w("5", .92f, .036f), w("Install", y = .9f)), ad = true) else Page(x, listOf(w("Install", y = .9f)), ad = true) }
        val (at, tap) = p.taps.first()
        println("PF ad X to tap: ${at - 6_000} ms")
        assertTrue("${at - 6_000}", at - 6_000 in 0..120); assertEquals(660f / W, tap.x, .01f); assertTrue(p.backs in 1..3)
        assertTrue(p.taps.all { abs(it.second.x - 660f / W) < .02f })
    }
    @Test fun anAdOverTheGameIsKnownByItsWords() {
        val p = Phone(); val left = Canvas(0x404040).cross(50, 60, 16, WHITE).im
        p.run(4_000) { Page(left, listOf(w("Learn more", y = .9f))) }
        assertTrue(p.taps.isNotEmpty() && p.taps.all { it.second.name == "Ad: close" && it.second.x < .1f })
    }
    @Test fun faintAndTinyMarksAreFoundAndLettersAreNot() {
        fun at(im: PfImage) = CloseIconFinder.find(im)?.let { it.x.toInt() }
        assertEquals("faint", 660, at(Canvas(0x909090).cross(660, 60, 16, 0xB8B8B8).im)!!, 2)
        assertEquals("tiny", 660, at(Canvas(0x202020).cross(660, 60, 8, WHITE, 1).im)!!, 2)
        val busy = Canvas(0x808080).apply { for (i in 0..40) rect(540 + i * 37 % 180, i * 53 % 218, 540 + i * 37 % 180 + 30, i * 53 % 218 + 24, listOf(0x305070, 0xB0A060, 0x702030)[i % 3]) }
        assertEquals("on a picture", 660, at(busy.cross(660, 60, 16, WHITE).im)!!, 2)
        assertEquals("a letter in a word", null, at(Canvas(0x202020).cross(660, 60, 8, WHITE, 1).rect(640, 52, 648, 68, WHITE).rect(672, 52, 680, 68, WHITE).im))
        assertEquals("two marks", null, at(Canvas(0x202020).cross(660, 60, 16, WHITE).cross(50, 60, 16, WHITE).im))
        assertEquals("pill excluded", null, CloseIconFinder.find(Canvas(0x202020).cross(100, 1600, 16, WHITE).im, PILL))
    }
    private fun assertEquals(what: String, a: Int, b: Int, within: Int) = assertTrue("$what $b", abs(a - b) <= within)
    @Test fun theSkipArrowsOfAnAdArePressedButTheXComesFirst() {
        fun arrows(im: PfImage) = im.also { for (tip in intArrayOf(662, 675)) for (i in 0..9) for (s in intArrayOf(-1, 1)) for (t in 0..2) it.argb[(66 + s * i) * it.w + tip - i - t] = -1 }
        val p = Phone(); p.run(6_000) { Page(arrows(Canvas(0x202020).im), ad = true) }
        assertTrue("${p.acts.take(9)}", p.taps.isNotEmpty() && p.taps.all { it.second.name == "Ad: skip" && it.second.x in .9f..(.95f) && it.second.y in .03f..(.05f) })
        val q = Phone(); q.run(6_000) { Page(arrows(Canvas(0x202020).cross(50, 60, 16, WHITE).im), ad = true) }
        assertTrue("${q.taps}", q.taps.isNotEmpty() && q.taps.all { it.second.name == "Ad: close" && it.second.x < .2f })
    }
    @Test fun nothingInAnAdButItsXIsEverTapped() {
        val p = Phone()
        val words = listOf(w("LEVEL 5 COMPLETED"), w("Continue", y = .678f), w("Play", y = .8f), w("Install", y = .9f), w("Claim", y = .7f), w("OK", y = .75f), w("Skip", .5f, .95f))
        p.run(200_000) { Page(card(), words, ad = true, controls = listOf(PfControl("Install", .5f, .9f, .4f, .05f))) }
        assertTrue("${p.taps}", p.taps.isEmpty()); assertTrue("Needs you: ad has no close button" in p.said)
    }
    @Test fun anAdThatEndedUnannouncedDoesNotHoldTheGame() {
        // Android still names the ad's window; the page is the game's own.
        val p = Phone()
        p.run(6_000) { Page(card(), listOf(w("LEVEL 7 COMPLETED!"), w("REWARDS"), w("Continue", y = .678f)), ad = true) }
        assertEquals("Next", p.taps.first().second.name); assertTrue(p.taps.first().first - 1_000 in 2_400..4_500)
        // Played on under that name: the next win needs no such wait.
        val q = Phone()
        q.run(2_000) { t -> if (t < 300) Page(plain, board = true, ad = true) else Page(card(), emptyList(), ad = true) }
        assertTrue(q.taps.first().first - 1_300 <= 60)
    }
    @Test fun aSecondAdUnderTheSameNameIsAnAdAgain() {
        val p = Phone(); val own = Page(card(), listOf(w("LEVEL 7 COMPLETED!"), w("REWARDS"), w("Continue", y = .678f)), ad = true)
        p.run(5_000) { own }
        val before = p.taps.size; assertTrue(before > 0)
        p.run(5_000) { Page(card(trophy = false), listOf(w("Continue", y = .678f)), ad = true, controls = listOf(PfControl("Get it", .5f, .9f, .4f, .05f))) }
        assertEquals(before, p.taps.size)
    }

    // ---- outside and unknown ------------------------------------------------------------------

    @Test fun aStoreOpenedByAnAdIsLeftForTheGame() {
        val p = Phone()
        p.run(1_000) { Page(picture, listOf(w("Install", y = .9f)), ad = true) }
        p.run(12_000) { Page(plain, away = "com.android.vending") }
        val out = p.acts.filter { it.first >= 2_000 && it.second !is Act.Say }.map { it.second }
        assertEquals(listOf(Act.Back, Act.Back, Act.Reopen, Act.Reopen, Act.Reopen), out); assertEquals("Needs you: open Pixel Flow", p.said.last())
    }
    /** The real game crashed on level 19 and left GhostHand's own screen standing there. */
    @Test fun aCrashedGameIsOpenedAgain() {
        val g = PixelFlowGuide(); g.inside(0)
        val own = com.ghosthand.app.BuildConfig.APPLICATION_ID
        assertEquals(1, (100L..9_000L step 100).count { g.outside(it, own) == Act.Reopen })
        val h = PixelFlowGuide(); h.inside(0)
        assertEquals("someone is using GhostHand", 0, (100L..9_000L step 100).count { h.outside(it, own, it - it % 2_000) == Act.Reopen })
    }
    @Test fun theOwnersOwnAppsAreLeftAlone() {
        val p = Phone()
        p.run(1_000) { Page(plain, board = true) }
        for (app in listOf("com.android.vending", "com.whatsapp", "com.android.launcher")) p.run(10_000) { Page(plain, away = app) }
        val q = Phone(); q.run(20_000) { Page(plain, away = "") }
        assertTrue((p.acts + q.acts).all { it.second is Act.Say })
    }
    /** Its lesson only answers to a prize of the paid pass, which must not be touched. */
    @Test fun aPassLessonIsLeftByAFreshStart() {
        val p = Phone(); p.run(1_000) { Page(plain, board = true) }
        p.run(12_000) { Page(plain, listOf(w("Activating the Pixel Pass will"), w("give you access to unique rewards!"))) }
        assertTrue(p.taps.isEmpty()); assertEquals(1, p.acts.count { it.second == PixelFlowGuide.Act.Restart })
        assertTrue(p.acts.first { it.second == PixelFlowGuide.Act.Restart }.first < 10_500)
    }
    @Test fun anUnknownScreenGetsNoBlindTapAndAnEnd() {
        val p = Phone(); p.run(1_000) { Page(plain, board = true) }; p.run(160_000) { Page(plain, listOf(w("Lorem ipsum"))) }
        // Three fresh starts of the game at most, each after Back twice, then the owner.
        assertEquals(3, p.acts.count { it.second == PixelFlowGuide.Act.Restart })
        assertTrue(p.taps.isEmpty()); assertEquals(8, p.backs); assertEquals("Needs you: unknown screen", p.said.last()); assertTrue(p.guide.puzzled)
        val first = p.acts.first { it.second == Act.Back }.first - 2_000; assertTrue("$first", first in 8_000..9_000)
        // With an X it goes by the X.
        val q = Phone(); q.run(4_000) { Page(popup, listOf(w("Lorem ipsum"))) }
        assertTrue(q.taps.first().second.name == "Close popup" && q.taps.first().first - 1_000 < 2_800)
    }
    /** The maker's name can stand there for a minute on a busy device; a fresh start would only begin it anew. */
    @Test fun aSlowStartIsLeftAlone() {
        val p = Phone(); p.run(100_000) { Page(plain, listOf(w("loom"))) }
        assertTrue("${p.acts.take(5)}", p.taps.isEmpty() && p.backs == 0 && p.acts.none { it.second == PixelFlowGuide.Act.Restart }); assertEquals("Pixel Flow: loading", p.said.last())
    }
    @Test fun aPauseDoesNotCountAsWaiting() {
        val p = Phone(); p.run(3_000) { Page(plain) }; p.now += 600_000; p.run(3_000) { Page(plain) }
        assertEquals(0, p.backs)
    }

    private companion object {
        const val W = 720; const val H = 1680
        const val DARK = 0x0D0D15; const val CARD = 0x2DA0FE; const val GREEN = 0x67EF77; const val GOLD = 0xFEC640; const val WHITE = 0xFFFFFF
        /** Where the pill stands in the captures. */
        val PILL = PfRect(27, 1566, 505, 1646)
        /** Where it stands since, between the pause button and the level's name. */
        val TOP = PfRect(125, 45, 345, 135)
        const val PINK = 0xFF50B0; const val PURPLE = 0x9040F0; const val YELLOW = 0xFFD020
    }
}
