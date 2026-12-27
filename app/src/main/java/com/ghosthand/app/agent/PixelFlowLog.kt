package com.ghosthand.app.agent

/** The last few minutes of decisions, for the report the user can send. */
object PixelFlowLog {
    private val lines = ArrayDeque<String>()
    private var last = ""

    @Synchronized fun add(now: Long, text: String) {
        if (text == last) return
        last = text
        lines.addLast("${now / 1000}.${"%03d".format(now % 1000)} $text")
        while (lines.size > 3000) lines.removeFirst()
    }

    // Joined outside the lock, so writing the report never holds up play.
    fun text() = synchronized(this) { lines.toList() }.joinToString("\n")
}
