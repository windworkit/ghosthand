package com.ghosthand.app.agent

import com.ghosthand.app.vision.Frame
import com.ghosthand.app.vision.OcrWord

/** A captured frame and when it was captured (elapsedRealtime ms). */
class CapturedFrame(val frame: Frame, val seq: Long, val capturedAtMs: Long)

interface FrameSource {
    /**
     * A frame that shows the screen as it is at or after [afterMs]. When the
     * screen has not changed since the latest capture (static menus never
     * produce new images), the latest capture is returned once nothing new has
     * arrived for a short quiet period instead of starving the agent.
     */
    suspend fun frameAfter(afterMs: Long, timeoutMs: Long): CapturedFrame?
    fun isActive(): Boolean
}

/**
 * Touch output in frame pixel coordinates; the implementation maps them to the
 * display. A held finger stays down between [press] and [release].
 */
interface Hands {
    suspend fun tap(x: Float, y: Float): Boolean
    suspend fun press(x: Float, y: Float): Boolean
    suspend fun moveTo(x: Float, y: Float, ms: Long): Boolean
    suspend fun release(): Boolean
    suspend fun back(): Boolean

    /** False when the frame and the display that receives gestures disagree (fold mid-change). */
    fun isAligned(frameWidth: Int, frameHeight: Int): Boolean
}

data class ForegroundState(val packageName: String?, val activity: String?, val sinceMs: Long)

interface ForegroundSource {
    fun current(): ForegroundState
}

interface TextReader {
    suspend fun read(frame: Frame): List<OcrWord>
}

interface Clock {
    fun now(): Long
    suspend fun sleep(ms: Long)
}

/** Persists small JSON blobs (drag calibration) per key. */
interface KeyValueStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
}
/** A visible, enabled Android accessibility control; bounds are in active-display pixels. */
data class AccessibilityControlCandidate(
    val label: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val screenWidth: Int,
    val screenHeight: Int,
    val clickable: Boolean,
    val enabled: Boolean,
)

/** Reads controls from the currently focused application window, never from GhostHand overlays. */
interface AccessibilityControlSource {
    fun candidates(): List<AccessibilityControlCandidate>
}
