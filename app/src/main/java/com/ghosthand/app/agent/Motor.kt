package com.ghosthand.app.agent

import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.atomic.AtomicLongArray

/**
 * Taps on their way, one after another. The tap lane writes, the player may look at any time
 * without waiting. A tap that is [State.LOST] may still have reached the game: look at the screen.
 */
class TapBurst(val points: List<Pair<Float, Float>>) {
    enum class State { WAITING, DOWN, DONE, LOST, NOT_SENT }

    private val states = AtomicIntegerArray(points.size)
    private val downs = AtomicLongArray(points.size)
    private val end = CompletableDeferred<Unit>()

    fun state(i: Int) = State.entries[states.get(i)]
    /** elapsedRealtime() when the tap was handed to Android, 0 before. */
    fun downAt(i: Int) = downs.get(i)
    val finished get() = end.isCompleted
    /** Waits for the last tap; true for each one Android carried out in full. */
    suspend fun await(): List<Boolean> { end.await(); return points.indices.map { state(it) == State.DONE } }

    internal fun down(i: Int, now: Long) { downs.set(i, now); states.set(i, State.DOWN.ordinal) }
    internal fun up(i: Int, done: Boolean) = states.set(i, (if (done) State.DONE else State.LOST).ordinal)
    /** Whatever has not been sent by now never will be. */
    internal fun finish() {
        for (i in points.indices) {
            states.compareAndSet(i, State.WAITING.ordinal, State.NOT_SENT.ordinal)
            states.compareAndSet(i, State.DOWN.ordinal, State.LOST.ordinal)
        }
        end.complete(Unit)
    }
}

interface Motor {
    suspend fun tap(x: Float, y: Float)
    suspend fun tapGame(x: Float, y: Float, game: String): Boolean = false

    /**
     * Pixel Flow build: starts tapping [points] in order, [gapMs] from finger down to finger down, and
     * returns at once, so the caller can go on watching. Every tap is checked again (game in front, not
     * paused, no new window) just before it is sent; the rest is dropped when a check fails.
     * Null when nothing was sent, also while an earlier burst is running: a second gesture would cancel it.
     */
    fun launchTaps(points: List<Pair<Float, Float>>, game: String, gapMs: Long = 70L): TapBurst? = null
    /** True while a tap is on its way, so [launchTaps] would refuse. */
    val tapping: Boolean get() = false

    suspend fun tapExact(x: Float, y: Float): Boolean = false
    suspend fun drag(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean
    suspend fun idle(ms: Long)

    /**
     * Press at the start, travel to the end and keep the finger DOWN, so the
     * caller can look at where the game draws the floating piece and correct
     * the aim before letting go. Coordinates are normalized (0..1). Returns
     * false when unsupported or Android cancelled the gesture.
     */
    suspend fun dragAndHold(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean = false

    /** Slide the held finger to a new normalized point without lifting. */
    suspend fun moveHeld(x: Float, y: Float, ms: Long): Boolean = false

    /** Lift the held finger where it is (the drop). */
    suspend fun releaseHeld(): Boolean = false

    /**
     * True only when the captured frame has the same aspect ratio as the
     * physical display that receives AccessibilityService gestures. This
     * catches app-window crops/letterboxing and stale fold-panel captures
     * before a bad coordinate transform can send pieces off the board.
     */
    fun isFrameAligned(frameWidth: Int, frameHeight: Int): Boolean = true

    /** Android's Back. */
    fun back(): Boolean = false
    /** Bring an installed game to the front again. */
    fun reopen(game: String) {}
    fun restart(game: String) {}
    /** True while the game's foreground window belongs to an ad SDK. */
    fun adWindow(): Boolean = false
    /** Short labelled controls in the foreground app window. */
    fun controls(): List<PfControl> = emptyList()
    /** GhostHand's own pill, in pixels of a frame of this size. */
    fun overlay(frameWidth: Int, frameHeight: Int): PfRect? = null

    /** False when capture has stopped or the latest frame is stale. */
    fun isFrameFresh(): Boolean = true
}
