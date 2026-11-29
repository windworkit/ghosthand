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

    data class Decision(val tap: OcrWord?, val reason: String)

    fun decide(lines: List<OcrWord>, profile: GameProfile, excluded: ((OcrWord) -> Boolean)? = null): Decision {
        val visible = lines.filter { excluded?.invoke(it) != true }
        val lower = visible.map { it to it.text.lowercase().trim() }
        val veto = lower.firstOrNull { (_, t) -> (screenVeto + profile.menuScreenVeto).any { containsWord(t, it) } }
        if (veto != null) return Decision(null, "screen offers '${veto.first.text}'")
        for (allowed in profile.menuTapAllowlist) {
            val hit = lower.firstOrNull { (_, t) ->
                containsWord(t, allowed) && profile.menuDenylist.none { containsWord(t, it) }
            }
            if (hit != null) return Decision(hit.first, "tap '${hit.first.text}'")
        }
        return Decision(null, if (visible.isEmpty()) "no text" else "no allowed button")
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
