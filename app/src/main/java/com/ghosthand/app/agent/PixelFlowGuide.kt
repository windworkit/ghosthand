package com.ghosthand.app.agent

import com.ghosthand.app.BuildConfig
import com.ghosthand.app.vision.OcrWord
import com.ghosthand.app.vision.PfHole
import com.ghosthand.app.vision.PfImage
import com.ghosthand.app.vision.PixelFlowPanel
import com.ghosthand.app.vision.PixelFlowTutorial
import com.ghosthand.app.vision.SkipIconFinder
import kotlin.math.abs

/**
 * Finds the way from the last cube of one level to the first pig of the next. Free of Android, so
 * tests can walk it through whole evenings of screens.
 *
 * [frame] is asked about every capture and answers from pixels alone. Reading words takes far
 * longer, so [words] gets the text of an older capture whenever a reading is ready; whatever it
 * wants tapped is tapped only if that spot still looks the same in the present capture.
 */
internal class PixelFlowGuide {
    sealed interface Act {
        data class Tap(val name: String, val x: Float, val y: Float) : Act
        data object Back : Act
        data object Reopen : Act
        /** Start the game afresh: the way out of a page that answers to nothing. */
        data object Restart : Act
        data class Say(val text: String) : Act
    }

    /** One capture and what Android knows about it. */
    /** [board]: the slots of a board are in sight, so Back would leave a level that is running. */
    class View(val now: Long, val im: PfImage, val adWindow: Boolean = false, val pill: PfRect? = null, val board: Boolean = false, val controls: () -> List<PfControl> = { emptyList() })

    private val ads = PixelFlowAds()
    /** The words last read say the attempt was lost. */
    var lost = false; private set
    /** Nothing has been recognised for a while: worth keeping a picture. */
    var puzzled = false; private set

    private var boardAt = NEVER
    private var lossAt = NEVER
    /** When a price was last read anywhere on the screen. */
    private var pricedAt = NEVER
    /** When this last pressed something in the game. */
    private var pressedAt = NEVER
    private var lit: Pair<Float, Float>? = null
    private var adByWords = false
    private var adText: Pair<Float, Float>? = null
    private var ownSince = 0L
    private var staleAd = false
    /** Android still names an ad's window, but the ad is known to be over. */
    val adOver get() = staleAd
    /** When words were last read that speak of no ad, no consent and no price. */
    private var plainAt = NEVER
    private var pass = false
    private var plainLit: Pair<Float, Float>? = null
    private var adTextBefore: Pair<Float, Float>? = null
    private var boardUnderAd = false

    private var panel: PixelFlowPanel.Button? = null
    private var play: PixelFlowPanel.Button? = null
    private var lesson: Pair<Float, Float>? = null
    private var bannerAt = 0L
    /** Cubes pressed for this banner. */
    private val picked = ArrayList<Pair<Float, Float>>()
    private var nextPickAt = 0L
    private var nextLessonAt = 0L
    private var consentAt = NEVER
    /** The words of a "New Feature" page were read; its button fades in later and need not be read as well. */
    private var featureAt = NEVER
    private var livesAt = 0L
    /** When the page of an event was last read. */
    private var eventAt = NEVER
    /** Taps given to the hint over it. */
    private var hints = 0

    private class Wanted(val tap: PixelFlowMenus.Tap, val im: PfImage, val at: Long)
    private var wanted: Wanted? = null
    private var nextTapAt = 0L
    private var tapped: PixelFlowMenus.Tap? = null
    private var tries = 0

    private var unknownSince = 0L
    private var backs = 0

    /** The board is in sight. [adWindow]: although Android still names an ad's window. */
    fun board(now: Long, adWindow: Boolean = false) {
        boardAt = now; boardUnderAd = adWindow; staleAd = false
        ads.ended(); adByWords = false; adText = null; ownSince = 0
        featureAt = NEVER; wanted = null; panel = null; lesson = null; tapped = null; tries = 0
        lost = false; livesAt = 0; plainAt = NEVER; lossAt = NEVER; adTextBefore = null; settled()
        eventAt = NEVER; hints = 0
    }

    private fun settled() { unknownSince = 0; backs = 0; puzzled = false }

    /** Null: pixels alone do not settle it, read the words. */
    fun frame(v: View): Act? {
        if (!v.adWindow) { staleAd = false; ownSince = 0; boardUnderAd = false }
        // A window with controls of its own is an ad after all, perhaps the next one.
        if (staleAd && foreign(v)) { staleAd = false; ownSince = 0 }
        val button = PixelFlowPanel.button(v.im)
        // The level was played under this same window name, so the card of its win is no ad either.
        val ownWin = boardUnderAd && button?.won == true && v.now - boardAt < WIN_MS
        if (v.adWindow && !staleAd && !ownWin || adByWords) return ad(v)
        val before = panel
        panel = button
        // The trophy card right after a board. Two captures agree, so it has stopped growing.
        if (button != null && button.won && v.now - boardAt < WIN_MS && v.now - consentAt > CONSENT_MS) {
            if (before != null && abs(before.x - button.x) < .01f && abs(before.y - button.y) < .006f)
                press(v.now, PixelFlowMenus.Tap("Next", button.x, button.y))?.let { return it }
            return null
        }
        if (button == null && v.now >= nextLessonAt) {
            val at = PixelFlowPanel.spotlight(v.im, v.pill.hole()); val was = lit
            lit = at
            if (at != null && was != null && abs(was.first - at.first) < .02f && abs(was.second - at.second) < .015f && !foreign(v)) {
                // Pixels alone cannot tell a lesson from a dark offer or ad; the words must have been read first.
                val read = plainLit
                if (mayLearn(v.now) && read != null && abs(read.first - at.first) < .02f && abs(read.second - at.second) < .015f && v.now - consentAt > CONSENT_MS) press(v.now, PixelFlowMenus.Tap("lesson", at.first, at.second))?.let { nextLessonAt = v.now + 1500; lit = null; return it }
            }
        }
        val map = if (button == null) PixelFlowPanel.play(v.im) else null
        val mapBefore = play
        play = map
        if (map != null && v.now - consentAt > CONSENT_MS) {
            if (mapBefore != null && abs(mapBefore.x - map.x) < .01f && abs(mapBefore.y - map.y) < .006f)
                press(v.now, PixelFlowMenus.Tap("Play", map.x, map.y))?.let { return it }
            return null
        }
        if (v.now - featureAt < FEATURE_MS && v.now >= nextTapAt) PixelFlowPanel.featureButton(v.im)?.let { b ->
            press(v.now, PixelFlowMenus.Tap("Next", b.x, b.y))?.let { return it }
        }
        // A lesson covers the board and waits for one certain thing. Never hold up the reading for one that will not keep still.
        // The words come first all the same: beside a lost level's page, the card of a sale is lit just like it.
        if (button == null && v.now >= nextLessonAt && mayLearn(v.now)) {
            val at = PixelFlowTutorial.target(v.im, v.pill.hole())
            val seen = lesson
            lesson = at
            if (at != null && seen != null && abs(seen.first - at.first) < .02f && abs(seen.second - at.second) < .015f && !foreign(v) && v.now - consentAt > CONSENT_MS) {
                press(v.now, PixelFlowMenus.Tap("lesson", at.first, at.second))?.let { nextLessonAt = v.now + 700; lesson = null; return it }
            }
        }
        return pressWanted(v)
    }

    /** [lines] and [single] are the lines and the words read in the capture [read]. */
    fun words(v: View, read: PfImage, lines: List<OcrWord>, single: List<OcrWord> = emptyList()): Act? {
        val seen = PixelFlowMenus.ownStatusRemoved(lines, v.pill, v.im.w, v.im.h)
        val words = PixelFlowMenus.ownStatusRemoved(single, v.pill, v.im.w, v.im.h)
        lost = false
        if (v.adWindow && !staleAd) {
            // Android does not always announce that an ad closed. A page only the game has, standing
            // still under a window without a single control of its own, settles it.
            if (!PixelFlowMenus.isOwn(seen) && PixelFlowPanel.play(v.im) == null || PixelFlowMenus.isAd(seen)) ownSince = 0
            else if (ownSince == 0L) ownSince = v.now
            staleAd = ownSince != 0L && v.now - ownSince >= STALE_AD_MS && !foreign(v)
            if (!staleAd && PixelFlowMenus.isConsentForm(seen)) { wanted = null; consentAt = v.now; return Act.Say("Needs you: consent screen") }
            if (!staleAd) { readX(seen); return adOnce(v) }
            ads.ended()
        }
        adByWords = PixelFlowMenus.isAd(seen)
        if (adByWords) { readX(seen); return adOnce(v) }

        val lives = PixelFlowMenus.isOutOfLives(seen)
        PixelFlowMenus.needsUser(seen)?.let { why ->
            wanted = null; settled()
            if (!lives) { consentAt = v.now; return Act.Say(why) }
            if (livesAt == 0L) livesAt = v.now + (PixelFlowMenus.livesWait(seen)?.times(1000L) ?: LIVES_MS)
            if (v.now < livesAt) return Act.Say(why)
            // The time is up: put the notice away and see whether Play works again.
            livesAt = 0
            return cross(v, read, "Close lives") ?: Act.Say(why)
        }
        // One reading that missed the word "privacy" must not press Continue on a consent page.
        if (v.now - consentAt < CONSENT_MS) return Act.Say("Needs you: consent screen")
        if (PixelFlowMenus.isLoading(seen)) { wanted = null; if (loadingTooLong(v.now)) return Act.Say("Needs you: game keeps loading"); return Act.Say("Pixel Flow: loading") }
        lost = PixelFlowMenus.isLoss(seen)
        if (lost) lossAt = v.now
        if (PixelFlowMenus.hasPrice(seen)) pricedAt = v.now
        pass = PixelFlowMenus.isPass(seen)
        plainAt = if (PixelFlowMenus.hasPrice(seen) || lost || pass || PixelFlowMenus.closes(seen) != null) NEVER else v.now
        // The words belong to what was lit when they were captured, not to a page that came after.
        plainLit = if (plainAt == v.now) PixelFlowPanel.spotlight(read, v.pill.hole()) else null
        featureAt = if (PixelFlowMenus.isFeature(seen) && !lost) v.now else NEVER

        val talk = PixelFlowMenus.eventTalk(seen)
        if (talk.isNotEmpty() && !foreign(v)) { eventAt = v.now; event(v, read, seen, talk)?.let { return it } }

        // A booster has been pressed and wants to know where to go. The words say what to pick; when they
        // cannot be made out, a front pig is what most of them want, and after that a cube.
        // The blue stand of an event's page can pass for the banner, also when the next reading misses its words.
        val banner = if (v.now - eventAt < EVENT_MS) null else PixelFlowTutorial.banner(v.im)
        if (banner == null) { bannerAt = 0; picked.clear() }
        else {
            if (bannerAt == 0L) bannerAt = v.now
            val waited = v.now - bannerAt
            val color = PixelFlowMenus.picksColor(seen) || !PixelFlowMenus.picksPig(seen) && waited > 6_000
            val at = when {
                color -> PixelFlowTutorial.cube(v.im, picked)
                PixelFlowMenus.picksPig(seen) || waited > 3_000 -> PixelFlowTutorial.pig(v.im, banner, v.pill.hole())
                else -> null
            } ?: return Act.Say("Pixel Flow: booster")
            if (v.now < nextPickAt) return null
            nextPickAt = v.now + 1_500
            // A press that did nothing is not repeated in the same place.
            if (color) { picked += at; if (picked.size > 6) picked.clear() }
            return press(v.now, PixelFlowMenus.Tap("Use booster", at.first, at.second))
        }
        val found = PixelFlowMenus.find(PixelFlowMenus.apart(seen, words))
            // "Continue" after a loss costs coins. Its title may be missing from one reading, its coins from another.
            ?.takeUnless { it.name == "Next" && !lost && v.now - lossAt < 8_000 || !it.sure && PixelFlowPanel.coins(read, it.x, it.y) }
            // The trophy card is known by sight as well, should its words not be made out, however long it has been standing there.
            ?: PixelFlowPanel.button(read)?.takeIf { it.won && !lost && PixelFlowMenus.closes(seen) == null }?.let { PixelFlowMenus.Tap("Next", it.x, it.y, it.w, it.h) }
        if (found != null && (found.sure || unknownSince != 0L && v.now - unknownSince >= UNSURE_MS)) {
            val before = wanted
            wanted = Wanted(found, read, v.now)
            // Read twice in the same place is as good as looking the same: buttons may pulse or glitter.
            if (before != null && before.tap.same(found) && v.now >= nextTapAt) return press(v.now, found)
            return pressWanted(v) ?: if (v.now < nextTapAt) null else Act.Say("Pixel Flow: ${found.name}?")
        }
        wanted = null
        PixelFlowMenus.closes(seen)?.let { name -> cross(v, read, name)?.let { return it } }
        return unknown(v, read)
    }

    /** The game draws everything itself and shows Android one full-screen "Game view" at most; labelled controls belong to an ad. */
    private fun foreign(v: View) = v.controls().any { it.w < .9f || it.h < .8f }

    private fun PfRect?.hole() = this?.let { PfHole(it.left, it.top, it.right, it.bottom) }

    /** A booster's question stands over the board, whose slots may still be in sight. */
    fun asks(im: PfImage) = PixelFlowTutorial.banner(im) != null

    /** Nothing has been made of the words for a while: worth reading them again, larger. */
    fun struggling(now: Long) = unknownSince != 0L && now - unknownSince > 2_500

    // ---- taps ---------------------------------------------------------------------------------

    private fun PixelFlowMenus.Tap.same(o: PixelFlowMenus.Tap) = name == o.name && abs(x - o.x) < .03f && abs(y - o.y) < .025f

    private fun pressWanted(v: View): Act? {
        val want = wanted ?: return null
        if (v.now - want.at > 1500 || v.now < nextTapAt || !unchanged(want.im, v.im, want.tap)) return null
        return press(v.now, want.tap)
    }

    /** Taps at most every [TAP_EVERY_MS]; something that does not react to [MAX_TRIES] taps is tried only now and then. */
    /**
     * Whether a lit thing may be tapped as a lesson's. Its page has just been read, and there was no price on it;
     * and it is not soon after a lost level, whose pages offer things for money, lit in the same way.
     */
    private fun mayLearn(now: Long) = now - plainAt < 4_000 && now - lossAt > LOSS_MS && now - pricedAt > PRICED_MS

    private fun press(now: Long, tap: PixelFlowMenus.Tap): Act? {
        if (now < nextTapAt) return null
        tries = if (tapped?.same(tap) == true) tries + 1 else 1
        tapped = tap; wanted = null
        if (tries > MAX_TRIES) {
            nextTapAt = now + 15_000; tries = MAX_TRIES - 1
            return Act.Say("Needs you: ${tap.name} does nothing")
        }
        nextTapAt = now + TAP_EVERY_MS; settled(); pressedAt = now
        return Act.Tap(tap.name, tap.x, tap.y)
    }

    /** The label's surroundings look the same in both captures. */
    private fun unchanged(a: PfImage, b: PfImage, t: PixelFlowMenus.Tap): Boolean {
        if (a.w != b.w || a.h != b.h) return false
        var same = 0; var all = 0
        for (i in -4..4) for (k in -3..3) {
            val x = (t.x + t.w * i / 7) * a.w; val y = (t.y + t.h * k / 4) * a.h
            val p = a.at(x, y); val q = b.at(x, y)
            all++
            if (maxOf(abs((p shr 16 and 255) - (q shr 16 and 255)), abs((p shr 8 and 255) - (q shr 8 and 255)), abs((p and 255) - (q and 255))) < 28) same++
        }
        return same * 10 >= all * 9
    }

    /** The X of one of the game's own dialogs, if it is still there. */
    private fun cross(v: View, read: PfImage, name: String): Act? {
        val (x, y) = PixelFlowPanel.close(read) ?: JellyMenus.cross(read.argb, read.w, read.h, true)?.let { it.x to it.y } ?: return null
        val tap = PixelFlowMenus.Tap(name, x, y, .03f, .012f)
        return if (unchanged(read, v.im, tap)) press(v.now, tap) else null
    }

    /**
     * The page of an event goes by its X. A hint may lie over it at first and dim it, X and all: that goes with
     * a tap on the page's own sentences, the next try on another one. None of its buttons is pressed meanwhile.
     * Null: neither helped, so it is treated like any other page.
     */
    private fun event(v: View, read: PfImage, seen: List<OcrWord>, talk: List<OcrWord>): Act? {
        wanted = null
        cross(v, read, "Close event")?.let { hints = 0; return it }
        // The clock of an unknown screen runs from the start, so Back and the fresh start come no later than otherwise.
        if (unknownSince == 0L) unknownSince = v.now
        if (PixelFlowTutorial.dark(read) && PixelFlowTutorial.dark(v.im)) {
            // With a button on it this may be a page that has no X at all.
            if (hints >= if (PixelFlowMenus.find(seen) == null) MAX_HINTS else 2) return null
            val places = talk.filter { v.pill.hole()?.has((it.x * v.im.w).toInt(), (it.y * v.im.h).toInt()) != true }
                .fold(emptyList<OcrWord>()) { l, t -> if (l.any { abs(it.y - t.y) < .05f }) l else l + t }
            if (places.isEmpty()) return null
            if (v.now >= nextTapAt) {
                val at = places[hints % places.size]
                hints++; nextTapAt = v.now + HINT_EVERY_MS; plainAt = NEVER
                return Act.Tap("Dismiss hint", at.x, at.y)
            }
        } else if (v.now - unknownSince > EVENT_X_MS) return null // the X should have shown long ago
        plainAt = NEVER
        return Act.Say("Pixel Flow: event page")
    }

    // ---- ads ----------------------------------------------------------------------------------

    /** The X read as text; it counts once two readings have found it in the same place. */
    private fun readX(seen: List<OcrWord>) {
        val at = PixelFlowAds.closeText(seen); val was = adTextBefore
        adTextBefore = at
        adText = at?.takeIf { was != null && abs(was.first - at.first) < .02f && abs(was.second - at.second) < .015f }
    }

    /** [frame] may have judged this very capture already; a second look would count as the capture that agrees. */
    private fun adOnce(v: View): Act? = if (adSeenAt == v.now) null else ad(v)
    private var adSeenAt = NEVER

    private fun ad(v: View): Act {
        adSeenAt = v.now; wanted = null; panel = null; settled()
        val close = PixelFlowAds.closeControl(v.controls()) ?: CloseIconFinder.find(v.im, v.pill)?.let { it.x / v.im.w to it.y / v.im.h } ?: adText
        // The owner's rule: only the X, and the ">>" that skips the rest of a video.
        val skip = if (close == null) SkipIconFinder.find(v.im, v.pill.hole()) else null
        // Perhaps no ad at all any more (see [words]): Back would leave the level.
        if (close == null && skip == null && ownSince != 0L) return Act.Say("Ad: checking")
        return when (val s = ads.step(v.now, close ?: skip)) {
            PixelFlowAds.Step.Back -> if (v.board) Act.Say("Ad: checking") else Act.Back
            PixelFlowAds.Step.Restart -> if (restarts.count { v.now - it < 900_000 } < 3) { restarts += v.now; Act.Restart } else Act.Say("Needs you: ad has no close button")
            is PixelFlowAds.Step.Close -> { adText = null; Act.Tap(if (skip != null) "Ad: skip" else "Ad: close", s.x, s.y) }
            is PixelFlowAds.Step.Wait -> Act.Say(s.why)
        }
    }

    // ---- unknown screens ----------------------------------------------------------------------

    private fun loadingTooLong(now: Long): Boolean { if (unknownSince == 0L) unknownSince = now; return now - unknownSince > START_MS }

    /** Step by step, and never a tap on anything but an X: wait, the X, an ad's X, Back twice, the owner. */
    private fun unknown(v: View, read: PfImage): Act {
        if (unknownSince == 0L) unknownSince = v.now
        val age = v.now - unknownSince
        puzzled = age > 5_000
        // A lesson about something not seen before: what its hand points at. The words have shown no price, offer or ad.
        if (age >= 2_000 && plainAt == v.now && mayLearn(v.now) && !foreign(v) && v.now >= nextLessonAt) PixelFlowTutorial.hand(read)?.let { (x, y) ->
            val tap = PixelFlowMenus.Tap("lesson", x, y, .06f, .02f)
            if (unchanged(read, v.im, tap)) { nextLessonAt = v.now + 1_500; press(v.now, tap)?.let { return it } }
        }
        if (age >= 1_800) cross(v, read, "Close popup")?.let { return it }
        if (age >= 3_000) CloseIconFinder.find(read, v.pill)?.let {
            val tap = PixelFlowMenus.Tap("Close", it.x / read.w, it.y / read.h, .03f, .012f)
            if (unchanged(read, v.im, tap)) press(v.now, tap)?.let { a -> return a }
        }
        // The game takes its time to start; its first pictures say nothing that could be read.
        // A lost level's page has been read, so that is no slow start.
        val starting = v.board || !lost && boardAt < freshAt && v.now - freshAt < START_MS
        if (!starting && age >= 8_000 && backs == 0 || !starting && age >= 20_000 && backs == 1) { backs++; return Act.Back }
        // A page of the game's own that wants something bought or read before it lets go. A fresh start gets past it.
        if ((!starting && age >= 26_000 || pass && !v.board && age >= 7_000) && !v.adWindow && !foreign(v) && v.now - consentAt > 60_000 && restarts.count { v.now - it < 900_000 } < 3) {
            restarts += v.now; settled()
            return Act.Restart
        }
        return Act.Say(if (!starting && age >= 45_000) "Needs you: unknown screen" else "Pixel Flow: waiting for screen")
    }

    // ---- outside the game ---------------------------------------------------------------------

    private var leftAt = 0L
    private var step = 0
    private var stepAt = 0L
    private var insideAt = NEVER
    /** Since when the game has been in front without a break. */
    private var freshAt = NEVER

    /** The game is in front. */
    fun inside(now: Long) {
        // After a pause or a trip elsewhere the clock of an unknown screen starts again.
        if (now - insideAt > 3_000) { freshAt = now; settled(); wanted = null; lesson = null; panel = null; play = null; hints = 0 }
        insideAt = now; leftAt = 0; step = 0; elsewhere = false
    }

    /**
     * An ad can open the store or a browser: Back, Back again, then the game itself. Only when the
     * game was in front just before and no level was being played; the owner's own apps are left alone.
     */
    fun outside(now: Long, foreground: String?, touchedAt: Long = 0L): Act {
        if (leftAt == 0L) { leftAt = now; step = 0; fromAd = now - insideAt < 5_000 && (ads.recently(now) || insideAt - boardAt > 3_000) }
        // For a moment its window has no name, so this is looked at again.
        if (foreground == STORE && now - insideAt < 10_000 && insideAt - pressedAt < 4_000) fromAd = true
        if (foreground == null) {
            // Some ad windows show Android nothing at all. Back closes those, and a pulled-down shade.
            if (!fromAd || now - leftAt < 8_000) return Act.Say("Waiting for game focus")
            if (step == 0) { step = 1; return Act.Back }
            return Act.Say("Needs you: game not in front")
        }
        // A crash of the game uncovers GhostHand, from where it was started. Nobody touches it, so go on playing.
        if (foreground != BuildConfig.APPLICATION_ID) elsewhere = true
        if (foreground == BuildConfig.APPLICATION_ID && !elsewhere && now - insideAt < 60_000 && now - maxOf(leftAt, touchedAt) > CRASH_MS && now - stepAt > CRASH_MS && crashes.count { now - it < 600_000 } < 4) {
            crashes += now; stepAt = now
            return Act.Reopen
        }
        // The game often ends itself on a fresh start instead of coming back.
        val restart = restarts.lastOrNull() ?: NEVER
        val home = foreground == BuildConfig.APPLICATION_ID || "launcher" in foreground
        if (home && now - restart < 40_000 && insideAt < restart + 10_000 && touchedAt < restart && now - maxOf(leftAt, stepAt) > 2_500) { stepAt = now; return Act.Reopen }
        if (foreground !in PixelFlow.adTargets || !fromAd) return Act.Say("Open Pixel Flow")
        if (step != 0 && now - stepAt < 1_500) return Act.Say("Ad: returning to game")
        stepAt = now; step++
        return when {
            step <= 2 -> Act.Back
            step <= 5 -> Act.Reopen
            else -> Act.Say("Needs you: open Pixel Flow")
        }
    }
    private var fromAd = false
    /** Some other app has been in front since the game was: the owner is busy with something else. */
    private var elsewhere = false
    private val crashes = ArrayList<Long>()
    private val restarts = ArrayList<Long>()

    companion object {
        private const val NEVER = -1_000_000L
        const val TAP_EVERY_MS = 450L
        const val MAX_TRIES = 8
        const val STALE_AD_MS = 2_500L
        private const val WIN_MS = 20_000L
        private const val UNSURE_MS = 1_500L
        private const val FEATURE_MS = 5_000L
        /** Its window comes up when something with a price was pressed; one Back closes it, and nothing is bought. */
        private const val STORE = "com.android.vending"
        private const val LOSS_MS = 60_000L; private const val PRICED_MS = 10_000L
        private const val CONSENT_MS = 6_000L
        private const val EVENT_MS = 4_000L
        private const val EVENT_X_MS = 2_500L
        private const val HINT_EVERY_MS = 1_000L
        private const val MAX_HINTS = 5
        private const val START_MS = 120_000L
        private const val CRASH_MS = 5_000L
        private const val LIVES_MS = 600_000L
    }
}
