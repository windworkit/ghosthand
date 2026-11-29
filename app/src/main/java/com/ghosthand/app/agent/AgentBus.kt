package com.ghosthand.app.agent

import android.os.SystemClock
import com.ghosthand.app.vision.Frame
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Latest screen capture shared between ScreenCaster (producer) and the agent.
 *
 * MediaProjection only delivers an image when the screen content changes, so a
 * static screen produces no new frames. [frameAfter] therefore distinguishes
 * "nothing changed" (the latest frame is still the truth) from "a change is
 * pending" (an image arrived but was not copied yet) instead of starving.
 */
object AgentBus : FrameSource {
    @Volatile var latest: CapturedFrame? = null
        private set
    /** elapsedRealtime of the most recent image-available signal from the reader. */
    @Volatile var lastImageSignalMs = 0L
        private set
    @Volatile var casterActive = false
        private set
    private val seqFlow = MutableStateFlow(0L)
    private var seq = 0L

    /** How long the screen must be quiet before the latest frame counts as current. */
    private const val QUIET_MS = 220L

    fun onImageSignal() {
        lastImageSignalMs = SystemClock.elapsedRealtime()
    }

    @Synchronized
    fun publish(frame: Frame, capturedAtMs: Long) {
        seq++
        latest = CapturedFrame(frame, seq, capturedAtMs)
        casterActive = true
        seqFlow.value = seq
    }

    fun clear() {
        latest = null
        lastImageSignalMs = 0L
        casterActive = false
        seqFlow.value = 0L
    }

    override fun isActive(): Boolean = casterActive

    override suspend fun frameAfter(afterMs: Long, timeoutMs: Long): CapturedFrame? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            if (!casterActive) return null
            val f = latest
            val now = SystemClock.elapsedRealtime()
            if (f != null && f.capturedAtMs >= afterMs) return f
            // Screen static since afterMs: no image signal after the latest copy.
            if (f != null && now - maxOf(afterMs, f.capturedAtMs) >= QUIET_MS && lastImageSignalMs <= f.capturedAtMs) {
                return CapturedFrame(f.frame, f.seq, now)
            }
            if (now >= deadline) return f?.takeIf { now - it.capturedAtMs < 5_000 }
            val known = f?.seq ?: 0L
            withTimeoutOrNull(minOf(60L, deadline - now).coerceAtLeast(1L)) {
                seqFlow.first { it != known }
            } ?: delay(1)
        }
    }

    fun isFrameFresh(maxAgeMs: Long = 1_600L): Boolean {
        val f = latest ?: return false
        return casterActive && (SystemClock.elapsedRealtime() - f.capturedAtMs <= maxAgeMs ||
            lastImageSignalMs <= f.capturedAtMs)
    }
}
