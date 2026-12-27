package com.ghosthand.app.agent

import com.ghosthand.app.BuildConfig
import com.ghosthand.app.vision.OcrWord
import kotlin.math.abs

object PixelFlow {
    const val PACKAGE = "com.loomgames.pixelflow"
    /** The side-by-side Pixel Flow app plays only this game. */
    val build get() = BuildConfig.APPLICATION_ID.endsWith(".pixelflow")
    /** Places an ad can throw the player into. */
    val adTargets = setOf("com.android.vending", "com.android.chrome", "com.sec.android.app.sbrowser", "com.sec.android.app.samsungapps",
        "org.mozilla.firefox", "com.microsoft.emmx", "com.opera.browser", "com.brave.browser")

    private val adClass = Regex("""(?i)adactivity|\.ads?\.|applovin|adunit|adview|ironsource|supersonic|mbridge|mintegral|bytedance|pangle|vungle|inmobi|chartboost|fyber|digitalturbine|moloco|bigo|audiencenetwork|liftoff|mraid|smaato|tapjoy|ogury|verve|hyprmx|interstitial|rewarded""")
    fun isAdWindow(className: String?) = className != null && adClass.containsMatchIn(className)
}

/** A labelled control found through Accessibility, in display fractions. */
data class PfControl(val label: String, val x: Float, val y: Float, val w: Float, val h: Float)

/**
 * Leaving an ad. The ad's own small close control in a corner is tapped as soon as it shows (user
 * rule for Pixel Flow, 2026-12-24); until then, Back. Nothing else on an ad is ever touched. An ad
 * that shows neither for [GIVE_UP_MS] is left by a fresh start of the game, and the owner is told.
 */
class PixelFlowAds {
    sealed interface Step {
        data object Back : Step
        /** No way out was found: the game has to be started afresh. */
        data object Restart : Step
        data class Close(val x: Float, val y: Float) : Step
        data class Wait(val why: String) : Step
    }

    private var since = 0L
    private var nextRestart = 0L
    private var lastSeen = 0L
    private var lastAct = 0L
    private var lastClose: Pair<Float, Float>? = null
    private var lastClosedAt = -CLOSE_EVERY_MS
    private var closedAt: Pair<Float, Float>? = null
    val active get() = since != 0L

    fun recently(now: Long) = lastSeen != 0L && now - lastSeen < 30_000

    fun step(now: Long, close: Pair<Float, Float>?): Step {
        if (since == 0L || now - lastSeen > 6_000) { since = now; nextRestart = now + GIVE_UP_MS; lastAct = 0; lastClose = null; closedAt = null }
        lastSeen = now
        val age = now - since
        // Two captures must agree, so a passing shape in the ad's video is not taken for a button.
        val before = lastClose
        lastClose = close
        if (close != null) {
            if (!near(before, close)) return Step.Wait("Ad: found close")
            // The end card's own X comes right after the video's, usually somewhere else.
            if (now - lastClosedAt >= CLOSE_EVERY_MS || !near(closedAt, close)) {
                lastClosedAt = now; lastAct = now; closedAt = close
                return Step.Close(close.first, close.second)
            }
        }
        if (age < FIRST_BACK_MS) return Step.Wait("Ad: starting")
        if (now >= nextRestart) { nextRestart = now + AGAIN_MS; return Step.Restart }
        if (age >= GIVE_UP_MS) return Step.Wait("Needs you: ad has no close button")
        if (now - lastAct >= BACK_EVERY_MS) { lastAct = now; return Step.Back }
        return Step.Wait("Ad: ${age / 1000}s")
    }

    fun ended() { since = 0L }

    companion object {
        const val FIRST_BACK_MS = 800L
        const val BACK_EVERY_MS = 2_500L
        const val CLOSE_EVERY_MS = 1_000L
        const val GIVE_UP_MS = 90_000L
        /** Until the next fresh start, should the first not have worked. */
        const val AGAIN_MS = 300_000L

        private val labels = setOf("x", "×", "✕", "✖", "╳", "close", "close ad", "close advertisement", "close button")
        /** What an X without words is called for screen readers. */
        private val iconLabels = labels + setOf("dismiss", "interstitial close button")
        /** Only a close control. The ">>" is found by its shape ([SkipIconFinder]); a button that says Skip is not pressed (user rule). */
        private fun closes(label: String, names: Set<String>) = label.trim().lowercase() in names

        private fun near(a: Pair<Float, Float>?, b: Pair<Float, Float>) = a != null && abs(a.first - b.first) < .02f && abs(a.second - b.second) < .015f
        private fun corner(x: Float, y: Float) = (y < .13f || y > .87f) && (x < .24f || x > .76f)

        /** One control only. A button and the picture inside it report the same place and count once. */
        private fun only(at: List<Pair<Float, Float>>) = at.firstOrNull()?.takeIf { a -> at.all { abs(it.first - a.first) < .05f && abs(it.second - a.second) < .025f } }

        fun closeControl(controls: List<PfControl>): Pair<Float, Float>? =
            only(controls.filter { closes(it.label, iconLabels) && corner(it.x, it.y) && it.w <= .24f && it.h <= .10f }.map { it.x to it.y })

        fun closeText(lines: List<OcrWord>): Pair<Float, Float>? =
            only(lines.filter { closes(it.text, labels) && corner(it.x, it.y) && it.w < .2f && it.h < .06f }.map { it.x to it.y })
    }
}

/** The game's own screens between levels. Never spends coins, buys, or opts into an ad. */
object PixelFlowMenus {
    /** [sure] is false for a plain Continue/OK on a page nothing else is known about. */
    data class Tap(val name: String, val x: Float, val y: Float, val w: Float = .1f, val h: Float = .02f, val sure: Boolean = true)

    private val advert = Regex("""\b(install( now)?|download|sponsored|play now|skip (ad|video)|reward in|seconds? remaining)\b""")
    /** Said by ads, but by consent and sign-in pages as well. */
    private val perhapsAdvert = Regex("""\b(advertisement|google play|learn more|shop now|open app|get app)\b""")
    /** Said by a page that asks for consent, hardly ever by the small print of an ad. */
    private val asks = Regex("""we value your privacy|personal data|gdpr|manage (options|choices|preferences)|i agree|agree and|your (consent|age)|how old|date of birth|privacy (choices|settings)""")
    private val paid = Regex("""([x×]\s*\d|\d\s*[x×]|double|watch|\bads?\b|video|buy|refill|offer|price|\bunlock\b|purchase|bundle|[$€£¥]|\d[.,]\d\d\b|\b\d{3,}\b)""")
    /** The coins on the ad-reward button, or a price in coins. */
    private val number = Regex("""[+]?\d+""")
    private val won = Regex("""level (complete|completed|cleared|passed|won)|complete!|completed!?|victory|you win|well done|congrat|awesome|amazing|perfect|great job|fantastic""")
    private val lost = Regex("""out of (space|slots|room|moves)|no (more )?(space|slots|room)|not enough (space|room)|level (failed|lost)|you (failed|lost)|failed!?|try again|keep playing|play on|give up|lose a life|belt is full|slots? (is|are) full""")
    private val consent = Regex("""privacy|policy|terms of|consent|affirm|acknowledg|i agree|agree (to|and)|by (tapping|continuing|clicking|playing).{0,60}(agree|accept)|personal data|personali[sz]ed|gdpr|sign in|log ?in(?! *(daily|every ?day|each day|tomorrow|bonus|streak|rewards?))|password|payment|parental|your age|how old|date of birth""")
    private val noLives = Regex("""(out of|no more|no) lives|more lives|next life|refill (your )?(lives|hearts?)|full lives in|next hearts? time|(out of|no more) hearts""")
    private val offline = Regex("""no internet|internet connection|connection (lost|failed|error)|no connection|check your connection|you('re| are) offline""")
    private val known = Regex("""new feature|unlocked|rewards?\b|tap to (continue|claim)|claim|new booster|powerup""")
    private val tapOn = Regex("""^(tap|click|touch) (to|anywhere|the screen).*(continue|close|start|proceed|skip|begin)$""")
    /** Leaving something: OK would leave the level. */
    private val leaving = Regex("""return home|go home|(leave|quit|exit) (the )?(level|game)|(want|sure).{0,30}(leave|quit|exit)|exit game""")
    private val rating = Regex("""\brate\b|\brating|enjoying|\breview\b|notifications?\b|\bshare\b|invite""")
    private val offer = Regex("""[$€£¥]\s*\d|\d+[.,]\d\d\b|offer|bundle|\bsale\b|season pass|remove ads|no ads|starter pack|piggy bank|best value""")
    private val own = Regex("""new feature|add tray|(completed.*rewards)|(rewards.*completed)""")
    /** What an event says of itself: the challenge in a sentence, how far one is, how long it lasts. */
    private val goal = Regex("""\bbeat \w{1,3} lev|without (failing|losing)|\b(win|join|finish) the (challenge|quest|race|event)|players .{1,2} the\b""")
    private val progress = Regex("""(?<![\w/])[\do]{1,4} ?/ ?[\do]{1,4}(?![\w/])""")
    private val lasts = Regex("""\b\d{1,2} ?[dh] ?\d{1,2} ?[hm]\b""")
    private val contest = Regex("""\bplayers\b|\blevels\b|grand prize|leaderboard""")
    private val prize = Regex("""\b(claim|collect)\b""")
    private val clock = Regex("""\b(\d{1,2})\s*[:.]\s*(\d{2})\b|\b(\d{1,2})\s*m(in)?\b(?:\s*(\d{1,2})\s*s)?""")
    /** What GhostHand itself writes on its pill, should it ever turn up in a reading. */
    private val pill = Regex("""^\s*(level \d+\s*:|ad\s*:|pixel flow\W+\w|waiting for|open pixel|needs you|out of lives\s*:|screen restored|game closed)""")

    /** The words of the screen without GhostHand's own status, by place and, in case the pill just moved, by wording. */
    fun ownStatusRemoved(lines: List<OcrWord>, pillAt: PfRect?, w: Int, h: Int) = lines.filterNot { l ->
        pill.containsMatchIn(l.text.lowercase()) || pillAt != null && l.x * w >= pillAt.left && l.x * w <= pillAt.right && l.y * h >= pillAt.top && l.y * h <= pillAt.bottom
    }

    fun isAd(lines: List<OcrWord>) = text(lines).let { advert.containsMatchIn(it) || perhapsAdvert.containsMatchIn(it) && !consent.containsMatchIn(it) }
    /** A consent form, even where Android calls its window an ad's. */
    fun isConsentForm(lines: List<OcrWord>) = text(lines).let { asks.containsMatchIn(it) && !advert.containsMatchIn(it) }
    /** The page of a season pass. While its lesson runs, only a locked prize of the paid pass answers, not even its X. */
    fun isPass(lines: List<OcrWord>) = text(lines).let { Regex("""\bactivat(e|ing)\b""").containsMatchIn(it) && Regex("""\bpass\b""").containsMatchIn(it) }
    fun hasPrice(lines: List<OcrWord>) = Regex("""[$€£¥]|\busd\b|\d[.,]\d\d\b""").containsMatchIn(text(lines))
    fun isLoss(lines: List<OcrWord>) = text(lines).let { lost.containsMatchIn(it) && !offline.containsMatchIn(it) && !leaving.containsMatchIn(it) }
    fun isLoading(lines: List<OcrWord>) = (lines.any { Regex("""loading\W*\w?\W*""").matches(clean(it.text)) } || isStart(lines)) && find(lines) == null
    /** The first pictures of the game: its maker's name, then its own, and nothing else. */
    private fun isStart(lines: List<OcrWord>) = lines.filter { !pill.containsMatchIn(clean(it.text)) }.let { l -> l.isNotEmpty() && l.all { Regex("""loom( games)?|pixel( flow)?|flow""").matches(clean(it.text)) } }
    fun isOffline(lines: List<OcrWord>) = offline.containsMatchIn(text(lines))
    /** Screens only this game has; an ad window on record is then an ad that ended without a word. */
    fun isOwn(lines: List<OcrWord>) = text(lines).let { own.containsMatchIn(it) || leaving.containsMatchIn(it) }
    fun isFeature(lines: List<OcrWord>) = text(lines).let { "new feature" in it && "unlocked" in it }
    fun picksColor(lines: List<OcrWord>) = Regex("""(select|choose|pick|tap) (a|any|one|the) (colou?r|cube|pixel|block)""").containsMatchIn(text(lines))
    fun picksPig(lines: List<OcrWord>) = Regex("""(select|choose|pick|tap) (a|any|one|the) (pig|piggy|shooter|item)\b""").containsMatchIn(text(lines))

    /**
     * An event's page ("Fire Quest"): the lines of its sentences, or nothing when it is not surely one. They are
     * plain text and no buttons, so a tap there does no harm. A price or a prize to take makes it another page.
     */
    fun eventTalk(lines: List<OcrWord>): List<OcrWord> {
        val all = text(lines)
        if (!goal.containsMatchIn(all) || listOf(progress, lasts, contest).count { it.containsMatchIn(all) } < 2) return emptyList()
        if (needsUser(lines) != null || isAd(lines) || isLoss(lines) || isPass(lines) || closes(lines) != null || hasPrice(lines)) return emptyList()
        if (won.containsMatchIn(all) || prize.containsMatchIn(all)) return emptyList()
        return lines.filter { goal.containsMatchIn(clean(it.text)) && it.x in .15f..(.85f) && it.y in .1f..(.9f) }.sortedBy { it.y }
    }

    fun needsUser(lines: List<OcrWord>): String? = text(lines).let {
        when {
            consent.containsMatchIn(it) -> "Needs you: consent screen"
            noLives.containsMatchIn(it) -> "Out of lives: waiting" + (livesWait(lines)?.let { s -> " %d:%02d".format(s / 60, s % 60) } ?: "")
            else -> null
        }
    }
    fun isOutOfLives(lines: List<OcrWord>) = text(lines).let { noLives.containsMatchIn(it) && !consent.containsMatchIn(it) }
    /** Seconds until the next life, if the screen says so. */
    fun livesWait(lines: List<OcrWord>): Int? = clock.find(text(lines))?.groupValues?.let { g ->
        if (g[1].isNotEmpty()) g[1].toInt() * 60 + g[2].toInt() else g[3].toInt() * 60 + (g[5].toIntOrNull() ?: 0)
    }

    private fun clean(s: String) = s.trim().lowercase().replace('’', '\'').replace(Regex("""\s+"""), " ").trim('!', '.', '>', '<', ' ')
    private fun text(lines: List<OcrWord>) = lines.joinToString(" ") { clean(it.text) }

    /** The outlined letters are misread now and then ("CLAIMI", "Contlnue"): one wrong letter in a long word is let pass. */
    private fun says(text: String, name: String): Boolean {
        val t = clean(text)
        if (t == name) return true
        if (name.length < 5 || abs(t.length - name.length) > 1 || t.any { it.isDigit() && it != '1' && it != '0' }) return false
        var row = IntArray(name.length + 1) { it }
        for (i in 1..t.length) {
            val next = IntArray(name.length + 1).also { it[0] = i }
            for (j in 1..name.length) next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (t[i - 1] == name[j - 1]) 0 else 1)
            row = next
        }
        return row[name.length] <= 1
    }

    /**
     * The text reader sometimes joins two buttons side by side into one line ("Continue 80 x2"). Every
     * single word that stands clear of its neighbours is therefore offered as a line of its own.
     */
    fun apart(lines: List<OcrWord>, words: List<OcrWord>): List<OcrWord> {
        fun near(a: OcrWord, b: OcrWord) = abs(a.y - b.y) < .02f && abs(a.x - b.x) - (a.w + b.w) / 2 < .05f
        val alone = words.filter { w -> words.none { it !== w && near(w, it) } }
        // A joined line gives way to its parts, so that its price does not count against both buttons.
        fun inside(w: OcrWord, l: OcrWord) = abs(w.y - l.y) < .02f && abs(w.x - l.x) <= l.w / 2
        val joined = lines.filter { l -> val parts = words.filter { inside(it, l) }; parts.size > 1 && parts.any { p -> p in alone } }
        return lines - joined.toSet() + words.filter { w -> joined.any { inside(w, it) } }
    }

    /** The button to press, or null: nothing known, or only things that cost something (see [closes]). */
    fun find(lines: List<OcrWord>): Tap? {
        val all = text(lines)
        if (needsUser(lines) != null || leaving.containsMatchIn(all)) return null
        val isLost = isLoss(lines); val isWon = !isLost && won.containsMatchIn(all)
        fun buttons(vararg names: String) = lines.filter { l ->
            names.any { says(l.text, it) } && l.x in .12f..(.88f) && l.y in .2f..(.97f) &&
                // A price or a "watch" label on the same button makes it a different button.
                lines.none { o -> o !== l && abs(o.y - l.y) < .035f && abs(o.x - l.x) < .2f && clean(o.text).let { paid.containsMatchIn(it) || number.matches(it) } }
        }.maxByOrNull { it.y }
        // Only gifts say Claim, even with a letter misread; Continue also stands on consent pages.
        fun tap(name: String, w: OcrWord?, sure: Boolean = true) = w?.let { Tap(name, it.x, it.y, it.w, it.h, sure || says(it.text, "claim")) }
        if (isOffline(lines)) return tap("Reconnect", buttons("retry", "try again", "reconnect"))
        if (isLost) return tap("Retry", buttons("try again", "retry", "restart", "replay"))
            ?: tap("Give up", buttons("give up", "no thanks", "no, thanks", "quit", "lose a life", "end level"))
        tap("Decline", buttons("no thanks", "no, thanks", "not now", "later", "maybe later", "remind me later", "lose it"))?.let { return it }
        if (!isWon && rating.containsMatchIn(all)) return null
        // "Start" is also the name of the map's own tab at the very bottom.
        val play = tap("Play", buttons("play") ?: buttons("start")?.takeIf { it.y < .9f } ?: lines.filter { clean(it.text).matches(Regex("""(play )?level \d+""")) && it.y > .5f && it.x in .25f..(.75f) }.maxByOrNull { it.y })
        // The map may carry a small offer badge; a page that is an offer has no Play button.
        if (!isWon && offer.containsMatchIn(all)) return play?.takeUnless { Regex("""[$€£¥]|\d[.,]\d\d\b""").containsMatchIn(all) }
        val sure = isWon || known.containsMatchIn(all)
        tap("Next", buttons("next", "next level", "continue", "tap to continue", "tap to claim", "claim", "collect", "got it", "let's go", "lets go"), sure)?.let { return it }
        tap("Next", lines.filter { tapOn.containsMatchIn(clean(it.text)) && !paid.containsMatchIn(clean(it.text)) && it.y in .2f..(.97f) }.maxByOrNull { it.y })?.let { return it }
        // The map's Play button, or one that names the level. OK is never pressed: a dialog goes by its X (user rule).
        return play ?: tap("Next", buttons("great", "awesome"), sure)
    }

    /** Why this dialog has to go by its X, or null. */
    fun closes(lines: List<OcrWord>): String? = text(lines).let {
        when {
            needsUser(lines) != null -> null
            leaving.containsMatchIn(it) || rating.containsMatchIn(it) -> "Close dialog"
            isLoss(lines) -> "Close loss"
            offer.containsMatchIn(it) -> "Close offer"
            else -> null
        }
    }

    fun level(lines: List<OcrWord>): Int? = lines.firstNotNullOfOrNull {
        Regex("""^level\s*(\d{1,5})$""").find(clean(it.text))?.groupValues?.get(1)?.toIntOrNull()
    }
}
