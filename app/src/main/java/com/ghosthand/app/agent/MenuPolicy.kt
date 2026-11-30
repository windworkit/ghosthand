package com.ghosthand.app.agent

import com.ghosthand.app.game.GameProfile
import com.ghosthand.app.vision.OcrWord

/**
 * Decides whether a non-gameplay screen has a safe button to tap.
 *  - Only texts on the profile allowlist are ever tapped ("retry", "play level"...).
 *  - A line that contains a denied word ("show solution", "watch", "buy"...) is
 *    never tapped, even if it also contains an allowed word.
 *  - Money/install words anywhere on screen veto every tap on that screen.
 *  - Text inside the excluded rect (GhostHand's own pill) is ignored.
 */
object MenuPolicy {
    private val screenVeto = listOf("$", "€", "£", "buy", "purchase", "install", "subscribe", "price", "pay")
    private val CONTINUATION_BUTTONS = setOf("continue", "next", "tap to continue")

    data class Decision(val tap: OcrWord?, val reason: String)

    fun decide(
        lines: List<OcrWord>,
        profile: GameProfile,
        confirmedLevelCompletion: Boolean = false,
        excluded: ((OcrWord) -> Boolean)? = null,
    ): Decision {
        val visible = lines.filter { excluded?.invoke(it) != true }
        val lower = visible.map { it to it.text.lowercase().trim() }
        val veto = lower.firstOrNull { (_, t) -> (screenVeto + profile.menuScreenVeto).any { containsWord(t, it) } }
        if (veto != null) return Decision(null, "screen offers '${veto.first.text}'")
        for (allowed in profile.menuTapAllowlist) {
            val hit = lower.firstOrNull { (_, t) ->
                containsWord(t, allowed) && profile.menuDenylist.none { containsWord(t, it) }
            }
            if (hit != null) {
                val visuallyConfirmed = confirmedLevelCompletion && isLevelComplete(visible, profile)
                if (isContinuationButton(allowed) && !visuallyConfirmed) {
                    return Decision(null, "continuation button requires visual level-completion confirmation")
                }
                return Decision(hit.first, "tap '${hit.first.text}'")
            }
        }
        return Decision(null, if (visible.isEmpty()) "no text" else "no allowed button")
    }

    fun isContinuationButton(text: String): Boolean =
        text.lowercase().trim() in CONTINUATION_BUTTONS

    /** Revive/extra-move language vetoes every tap on the screen, not just that OCR line. */
    fun hasProfileScreenVeto(lines: List<OcrWord>, profile: GameProfile): Boolean =
        lines.any { line ->
            profile.menuScreenVeto.any { containsWord(line.text.lowercase().trim(), it) }
        }

    /** Textual CONTINUE/NEXT remains unsafe until a separate visual completion check confirms it. */
    fun hasUnconfirmedContinuation(
        lines: List<OcrWord>,
        profile: GameProfile,
        confirmedLevelCompletion: Boolean = false,
    ): Boolean {
        if (confirmedLevelCompletion && isLevelComplete(lines, profile)) return false
        return lines.any { line ->
            CONTINUATION_BUTTONS.any { phrase ->
                profile.menuTapAllowlist.any { it == phrase } &&
                    containsWord(line.text.lowercase().trim(), phrase)
            }
        }
    }

    /** A progression screen must carry every game-specific completion identity marker. */
    fun isLevelComplete(lines: List<OcrWord>, profile: GameProfile): Boolean {
        val markers = profile.levelCompleteIndicators
        if (markers.isEmpty()) return false
        val visible = lines.map { it.text.lowercase().trim() }

        // A completion logo is not sufficient if the same screen also offers a revive, video,
        // store, purchase or other denied action. False negatives safely wait; false positives tap.
        val dangerous = screenVeto + profile.menuScreenVeto + profile.menuDenylist
        if (dangerous.any { phrase -> visible.any { containsWord(it, phrase) } }) return false
        return markers.all { marker -> visible.any { containsWord(it, marker) } }
    }

    /** Phrase match on word boundaries ("ok" does not match "book"; "$" matches anywhere). */
    fun containsWord(text: String, phrase: String): Boolean {
        if (phrase.isEmpty()) return false
        if (!phrase.first().isLetterOrDigit()) return text.contains(phrase)
        var i = text.indexOf(phrase)
        while (i >= 0) {
            val before = if (i == 0) ' ' else text[i - 1]
            val end = i + phrase.length
            val after = if (end >= text.length) ' ' else text[end]
            if (!before.isLetterOrDigit() && !after.isLetterOrDigit()) return true
            i = text.indexOf(phrase, i + 1)
        }
        return false
    }
}
