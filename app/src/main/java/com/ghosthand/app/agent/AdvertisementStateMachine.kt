package com.ghosthand.app.agent

import com.ghosthand.app.game.GameProfile
import com.ghosthand.app.vision.OcrWord

/**
 * Explicit advertisement lifecycle. Only positive evidence can move a screen out of IDLE.
 * This state machine never authorizes Android Back or any advertising CTA.
 */
enum class AdvertisementState {
    IDLE,
    AD_SUSPECTED,
    AD_CONFIRMED,
    AD_WAITING_FOR_COUNTDOWN,
    AD_WAITING_FOR_CLOSE_CONTROL,
    AD_CLOSE_CONTROL_CONFIRMED,
    AD_DISMISSAL_ATTEMPTED,
    AD_VERIFYING_DISMISSAL,
    AD_RETURNED_TO_GAME,
    AD_FAILED,
}

object AdvertisementClassifier {
    private val adMarkers = listOf(
        "open store", "open app", "install", "install now", "download", "download now",
        "google play", "app store", "sponsored", "advertisement", "learn more",
        "visit site", "visit website", "get the app", "get app", "get it on",
        "play now", "play game", "watch video", "watch a video",
    )

    private val closeLabels = setOf(
        "x", "×", "✕", "✖", "⨯", "⊗", "close", "close ad", "close advertisement",
        "dismiss", "skip", "skip ad", "skip >", "skip>",
    )

    private val protectedOfferMarkers = listOf(
        "revive", "second chance", "extra moves", "keep playing",
    )

    private val adCtaLabels = listOf(
        "install", "install now", "download", "download now", "open", "open store", "open app",
        "store", "learn more", "visit", "visit site", "visit website", "get", "get the app",
        "get app", "get it on", "play", "play now", "play game", "try", "try now", "watch",
        "watch video", "watch a video", "subscribe", "buy", "purchase", "shop",
    )

    /** Ad CTA labels are never valid close targets, even if the artwork resembles an X. */
    fun isAdCtaLabel(text: String): Boolean {
        val value = text.trim().lowercase().replace(Regex("""\s+"""), " ")
        if (MenuPolicy.containsWord(value, "play level")) return false
        return adCtaLabels.any { MenuPolicy.containsWord(value, it) }
    }

    /** Google Play foreground packages reached by accidentally activating an ad install CTA. */
    fun isGooglePlayStorePackage(packageName: String?): Boolean {
        val value = packageName?.trim()?.lowercase() ?: return false
        return value == "com.android.vending" || value == "com.google.android.finsky"
    }

    /** Recognise only well-known ad-SDK activity class names, not every non-game activity. */
    fun isKnownAdActivity(activity: String?): Boolean {
        val value = activity?.trim()?.lowercase().orEmpty()
        if (value.isEmpty()) return false
        val leaf = value.substringAfterLast('.')
        if (leaf in setOf(
                "adactivity",
                "interstitialadactivity",
                "rewardedadactivity",
                "applovinfullscreenactivity",
                "unityadsfullscreenactivity",
                "vungleactivity",
                "chartboostactivity",
                "adcolonyadviewactivity",
            )
        ) return true
        return (value.contains("applovin") && value.contains("fullscreen") && leaf.endsWith("activity")) ||
            (value.contains("unityads") && value.contains("fullscreen") && leaf.endsWith("activity")) ||
            (value.contains("vungle") && leaf.endsWith("activity")) ||
            (value.contains("chartboost") && leaf.endsWith("activity")) ||
            (value.contains("adcolony") && leaf.endsWith("activity"))
    }

    /** Phrase matching is performed on joined OCR text so "Open" + "Store" is recognised. */
    fun hasStrongAdMarker(lines: List<OcrWord>): Boolean {
        val joined = lines.joinToString(" ") { it.text.trim().lowercase() }
        return adMarkers.any { MenuPolicy.containsWord(joined, it) }
    }

    /** Revive/extra-move screens are game offers and must never enter ad dismissal. */
    fun hasProtectedOffer(lines: List<OcrWord>, profile: GameProfile): Boolean {
        if (MenuPolicy.hasProfileScreenVeto(lines, profile)) return true
        val joined = lines.joinToString(" ") { it.text.trim().lowercase() }
        return protectedOfferMarkers.any { MenuPolicy.containsWord(joined, it) }
    }

    /**
     * Numeric OCR is a countdown only when compact and close to a screen edge, or when explicitly
     * associated with "skip/close/ad/video". Board and level counters in the centre are ignored.
     */
    fun hasVisibleCountdown(lines: List<OcrWord>): Boolean {
        val joined = lines.joinToString(" ") { it.text.trim().lowercase() }
        if (Regex("""\b(skip|close|ad|video|ends?)\s+(in|after)\s+\d{1,2}(:\d{2})?\b""")
                .containsMatchIn(joined)
        ) return true

        return lines.any { line ->
            val token = line.text.trim()
            val numeric = token.matches(Regex("""\d{1,2}""")) ||
                token.matches(Regex("""\d{1,2}:\d{2}"""))
            val nearEdge = line.y <= 0.22f || line.y >= 0.82f
            numeric && nearEdge && line.w <= 0.12f && line.h <= 0.08f
        }
    }

    fun isCloseLabel(text: String): Boolean =
        text.trim().lowercase().replace(Regex("""\s+"""), " ") in closeLabels

    /** Stable stage identity excludes changing countdown digits and the close control label. */
    fun sceneSignature(activity: String?, lines: List<OcrWord>): String {
        val meaningful = lines.map { it.text.trim().lowercase().replace(Regex("""\s+"""), " ") }
            .filter { it.isNotEmpty() }
            .filterNot { isCloseLabel(it) }
            .filterNot { it.matches(Regex("""\d{1,2}(:\d{2})?""")) }
            .distinct()
            .sorted()
        return (activity?.lowercase().orEmpty()) + "|" + meaningful.joinToString("~")
    }

    fun isAdCallToAction(text: String): Boolean {
        val value = text.trim().lowercase()
        return adMarkers.any { MenuPolicy.containsWord(value, it) }
    }
}

/**
 * Tracks positive ad evidence, a stable close target, one attempt per stage, and verified
 * multi-stage transitions. The caller owns screenshots and foreground/gameplay verification.
 */
class AdvertisementStateMachine(
    private val confirmationMs: Long = 650L,
    private val timeoutMs: Long = 150_000L,
) {
    var state: AdvertisementState = AdvertisementState.IDLE
        private set
    var failureReason: String = ""
        private set
    var stageIndex: Int = 0
        private set

    private var sessionStartedAt = 0L
    private var evidenceKey = ""
    private var evidenceSince = 0L
    private var stageSignature = ""
    private var pendingStageSignature = ""
    private var pendingStageSince = 0L
    private var candidateKey = ""
    private var candidateSince = 0L
    private val attemptedTargets = mutableSetOf<String>()
    /** Number of accidental Google Play launches caused by an inferred close point this ad. */
    private val googlePlayRedirectsByLocation = mutableMapOf<String, Int>()

    val hasPendingCloseCandidate: Boolean
        get() = candidateKey.isNotBlank()

    val isActive: Boolean
        get() = state != AdvertisementState.IDLE &&
            state != AdvertisementState.AD_RETURNED_TO_GAME &&
            state != AdvertisementState.AD_FAILED

    /** Requires the same positive evidence over a minimum observation interval. */
    fun observeEvidence(key: String?, scene: String, now: Long): Boolean {
        if (state == AdvertisementState.AD_FAILED) return false
        if (state == AdvertisementState.IDLE || state == AdvertisementState.AD_RETURNED_TO_GAME) {
            if (key.isNullOrBlank()) return false
            state = AdvertisementState.AD_SUSPECTED
            sessionStartedAt = now
            evidenceKey = key
            evidenceSince = now
            stageSignature = scene
            stageIndex = 0
            failureReason = ""
            return false
        }
        if (state != AdvertisementState.AD_SUSPECTED) return true
        if (key.isNullOrBlank()) {
            reset()
            return false
        }
        if (key != evidenceKey) {
            evidenceKey = key
            evidenceSince = now
            stageSignature = scene
            return false
        }
        if (now - evidenceSince < confirmationMs) return false
        state = AdvertisementState.AD_CONFIRMED
        stageSignature = scene
        return true
    }

    fun timedOut(now: Long): Boolean {
        if (!isActive || now - sessionStartedAt < timeoutMs) return false
        fail("advertisement remained open for " + (timeoutMs / 1000) +
            "s without verified gameplay resuming")
        return true
    }

    fun waitingForCountdown() {
        if (!isActive) return
        state = AdvertisementState.AD_WAITING_FOR_COUNTDOWN
        clearCandidate()
    }

    fun countdownCleared() {
        if (state == AdvertisementState.AD_WAITING_FOR_COUNTDOWN) {
            state = AdvertisementState.AD_WAITING_FOR_CLOSE_CONTROL
        }
    }

    fun waitingForCloseControl() {
        if (state == AdvertisementState.AD_CONFIRMED ||
            state == AdvertisementState.AD_WAITING_FOR_CLOSE_CONTROL ||
            state == AdvertisementState.AD_CLOSE_CONTROL_CONFIRMED
        ) {
            state = AdvertisementState.AD_WAITING_FOR_CLOSE_CONTROL
        }
    }

    /** A close target must be found at the same location on separated observations. */
    fun observeCloseCandidate(key: String, now: Long): Boolean {
        if (state != AdvertisementState.AD_CONFIRMED &&
            state != AdvertisementState.AD_WAITING_FOR_CLOSE_CONTROL
        ) return false
        if (key != candidateKey) {
            candidateKey = key
            candidateSince = now
            state = AdvertisementState.AD_WAITING_FOR_CLOSE_CONTROL
            return false
        }
        if (now - candidateSince < confirmationMs) return false
        state = AdvertisementState.AD_CLOSE_CONTROL_CONFIRMED
        return true
    }

    fun clearCloseCandidate() {
        clearCandidate()
        if (state == AdvertisementState.AD_CLOSE_CONTROL_CONFIRMED) {
            state = AdvertisementState.AD_WAITING_FOR_CLOSE_CONTROL
        }
    }

    /** A visual-only target is suppressed after the third Google Play redirect at this location. */
    fun isInferredCloseLocationSuppressed(targetKey: String): Boolean =
        (googlePlayRedirectsByLocation[targetKey] ?: 0) > 2

    /**
     * Google Play was opened immediately after this ad tap. Return to the ad's close-control
     * search, count the failed point for this ad session, and make the same point retryable until
     * it has caused more than two redirects. Other positions remain eligible.
     */
    fun recordGooglePlayRedirect(targetKey: String): Int {
        if (state != AdvertisementState.AD_VERIFYING_DISMISSAL &&
            state != AdvertisementState.AD_DISMISSAL_ATTEMPTED
        ) return 0
        val count = (googlePlayRedirectsByLocation[targetKey] ?: 0) + 1
        googlePlayRedirectsByLocation[targetKey] = count
        attemptedTargets.remove(stageIndex.toString() + ":" + targetKey)
        clearCandidate()
        pendingStageSignature = ""
        pendingStageSince = 0L
        state = AdvertisementState.AD_WAITING_FOR_CLOSE_CONTROL
        return count
    }

    /** Atomically reserves exactly one dismissal gesture for this stage and target. */
    fun beginDismissal(targetKey: String, explicitCloseLabel: Boolean = false): Boolean {
        if (state != AdvertisementState.AD_CLOSE_CONTROL_CONFIRMED) return false
        if (isInferredCloseLocationSuppressed(targetKey) && !explicitCloseLabel) return false
        val scopedKey = stageIndex.toString() + ":" + targetKey
        if (!attemptedTargets.add(scopedKey)) return false
        state = AdvertisementState.AD_DISMISSAL_ATTEMPTED
        return true
    }

    /**
     * Reserve one fallback action (for example Android Back) for a confirmed SDK ad stage.
     * It is allowed only after the close-control search found no candidate.
     */
    fun beginFallbackDismissal(actionKey: String): Boolean {
        if (state != AdvertisementState.AD_WAITING_FOR_CLOSE_CONTROL ||
            candidateKey.isNotBlank() || actionKey.isBlank()
        ) return false
        val scopedKey = stageIndex.toString() + ":fallback:" + actionKey
        if (!attemptedTargets.add(scopedKey)) return false
        state = AdvertisementState.AD_DISMISSAL_ATTEMPTED
        return true
    }

    fun beginVerification() {
        if (state == AdvertisementState.AD_DISMISSAL_ATTEMPTED) {
            state = AdvertisementState.AD_VERIFYING_DISMISSAL
        }
    }

    /** A later stage must have different visible content stable for the confirmation interval. */
    fun observeNextStage(signature: String, now: Long): Boolean {
        if (state != AdvertisementState.AD_VERIFYING_DISMISSAL ||
            signature.isBlank() || signature == stageSignature
        ) {
            pendingStageSignature = ""
            pendingStageSince = 0L
            return false
        }
        if (signature != pendingStageSignature) {
            pendingStageSignature = signature
            pendingStageSince = now
            return false
        }
        if (now - pendingStageSince < confirmationMs) return false
        stageIndex++
        stageSignature = signature
        pendingStageSignature = ""
        pendingStageSince = 0L
        clearCandidate()
        state = AdvertisementState.AD_WAITING_FOR_CLOSE_CONTROL
        return true
    }

    fun markReturnedToGame() {
        if (isActive) state = AdvertisementState.AD_RETURNED_TO_GAME
    }

    fun resetAfterGame() {
        if (state == AdvertisementState.AD_RETURNED_TO_GAME) reset()
    }

    fun fail(reason: String) {
        failureReason = reason
        state = AdvertisementState.AD_FAILED
        clearCandidate()
    }

    fun reset() {
        state = AdvertisementState.IDLE
        failureReason = ""
        stageIndex = 0
        sessionStartedAt = 0L
        evidenceKey = ""
        evidenceSince = 0L
        stageSignature = ""
        pendingStageSignature = ""
        pendingStageSince = 0L
        candidateKey = ""
        candidateSince = 0L
        attemptedTargets.clear()
        googlePlayRedirectsByLocation.clear()
    }

    private fun clearCandidate() {
        candidateKey = ""
        candidateSince = 0L
    }
}
