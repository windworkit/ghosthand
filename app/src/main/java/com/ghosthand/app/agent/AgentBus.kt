package com.ghosthand.app.agent

import android.graphics.Bitmap
import android.graphics.RectF
import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

object AgentBus {
    /** Last touch on GhostHand's own screen. */
    @Volatile var touchedAt = 0L
    val frame = MutableStateFlow<Bitmap?>(null)
    @Volatile var casterActive = false
        private set
    /** When the newest capture arrived, whether or not anybody looked at it. */
    @Volatile private var lastFrameAtElapsedMs: Long = 0L

    fun push(bitmap: Bitmap) {
        frame.value = bitmap
        lastFrameAtElapsedMs = SystemClock.elapsedRealtime()
        casterActive = true
    }

    /** elapsedRealtime() of the current frame; in the Pixel Flow build, when the frame being worked on was on screen. */
    val lastFrameAtMs: Long get() = if (PixelFlow.build) takenCapturedAt else lastFrameAtElapsedMs

    fun isFrameFresh(maxAgeMs: Long = 1_600L): Boolean {
        val capturedAt = lastFrameAtElapsedMs
        return casterActive &&
            capturedAt > 0L &&
            SystemClock.elapsedRealtime() - capturedAt <= maxAgeMs
    }

    fun clear() {
        frame.value = null
        lastFrameAtElapsedMs = 0L
        casterActive = false
        source = null
    }

    // ---- Pixel Flow: the loop fetches the newest capture instead of being sent every one -------

    class Shot(val bitmap: Bitmap, val capturedAt: Long)

    /** GhostHand's own controls, in fractions of the display. They are painted over in every frame. */
    class Pill(val buttons: RectF, val text: RectF)
    @Volatile var pill: Pill? = null

    @Volatile private var source: (() -> Shot?)? = null
    private val arrivals = MutableStateFlow(0L)
    @Volatile private var takenCapturedAt = 0L
    // Used by the decision loop only.
    private var taken = 0L
    private var takenAt = 0L

    /** Capture thread: a newer image is waiting; [take] turns it into a Bitmap. Costs next to nothing. */
    fun arrived(take: () -> Shot?) {
        source = take
        lastFrameAtElapsedMs = SystemClock.elapsedRealtime()
        casterActive = true
        arrivals.update { it + 1 }
    }

    /** Decision loop: the newest screen not seen yet, as soon as there is one; null after [timeoutMs] or without capture. */
    suspend fun awaitFrame(timeoutMs: Long = 100L): Bitmap? {
        // Faster than the belt (45 ms a step) by far, without heating the phone at 120 frames a second.
        val rest = takenAt + MIN_STEP_MS - SystemClock.elapsedRealtime()
        if (rest > 0) delay(rest)
        val n = withTimeoutOrNull(timeoutMs) { arrivals.first { it != taken } } ?: return null
        PixelFlowTiming.captured(n - taken)
        taken = n
        val start = SystemClock.elapsedRealtime()
        takenAt = start
        val shot = source?.invoke() ?: return null
        takenCapturedAt = shot.capturedAt
        PixelFlowTiming.taken(shot.capturedAt, start, SystemClock.elapsedRealtime())
        return shot.bitmap
    }

    /** Android sends a picture only when something changes, so the last one still shows the screen. */
    fun repeat(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (!casterActive || takenCapturedAt == 0L || now - takenAt < STILL_STEP_MS) return false
        takenAt = now; takenCapturedAt = now; lastFrameAtElapsedMs = now
        return true
    }

    private const val STILL_STEP_MS = 250L
    private const val MIN_STEP_MS = 16L
}
