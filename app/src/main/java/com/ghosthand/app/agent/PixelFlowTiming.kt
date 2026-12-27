package com.ghosthand.app.agent

/**
 * Where the time between a change on screen and the end of a tap goes: one line a second, average/worst in ms.
 * The loop and the tap lane both report here, hence the lock; it is only ever held for a few additions.
 */
object PixelFlowTiming {
    private class Span {
        private var n = 0; private var sum = 0L; private var worst = 0L
        fun add(ms: Long) { n++; sum += ms; if (ms > worst) worst = ms }
        fun clear() { n = 0; sum = 0; worst = 0 }
        override fun toString() = if (n == 0) "-" else "${(sum + n / 2) / n}/$worst"
    }

    private val age = Span(); private val copy = Span(); private val step = Span()
    private val look = Span(); private val tap = Span()
    private val all = listOf(age, copy, step, look, tap)
    private var captured = 0L; private var used = 0; private var taps = 0; private var lost = 0
    private var since = 0L

    /** Images Android delivered since the last look; the loop skips all but the newest. */
    @Synchronized fun captured(images: Long) { captured += images }

    /** A frame shown at [shownAt] was fetched from [start] to [end]. */
    @Synchronized fun taken(shownAt: Long, start: Long, end: Long) { used++; age.add(start - shownAt); copy.add(end - start) }

    @Synchronized fun step(ms: Long) = step.add(ms)

    /** The finger goes down for something seen at [shownAt]; 0 for the later taps of a burst, which wait on purpose. */
    @Synchronized fun down(shownAt: Long, now: Long) { taps++; if (shownAt > 0) look.add(now - shownAt) }

    @Synchronized fun up(ms: Long, done: Boolean) { tap.add(ms); if (!done) lost++ }

    /** The line for the second that just ended, else null. */
    @Synchronized fun line(now: Long): String? {
        if (since == 0L) since = now
        val span = now - since
        if (span < 1000) return null
        val text = "TIME ${span}ms captured=$captured used=$used age=$age copy=$copy step=$step seen-to-down=$look down-to-up=$tap taps=$taps lost=$lost"
        all.forEach { it.clear() }
        captured = 0; used = 0; taps = 0; lost = 0; since = now
        return text
    }
}
