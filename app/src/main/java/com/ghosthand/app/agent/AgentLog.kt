package com.ghosthand.app.agent

import com.ghosthand.app.vision.FrameAnalysis
import com.ghosthand.app.vision.Frame

/**
 * Structured decision log. Every line is "ev=<event> key=value ..." under the
 * logcat tag GhostHandAgent, so `adb logcat -s GhostHandAgent` reads as a
 * transcript of what the agent saw and did.
 */
interface AgentLog {
    fun event(ev: String, vararg kv: Pair<String, Any?>)

    companion object {
        const val TAG = "GhostHandAgent"

        fun format(ev: String, kv: Array<out Pair<String, Any?>>): String = buildString {
            append("ev=").append(ev)
            for ((k, v) in kv) {
                append(' ').append(k).append('=')
                val s = when (v) {
                    is Float -> "%.3f".format(v)
                    is Double -> "%.3f".format(v)
                    null -> "null"
                    else -> v.toString()
                }
                append(if (s.contains(' ')) "\"" + s.replace("\"", "'") + "\"" else s)
            }
        }
    }
}

/** Saves analysed frames for offline inspection (debug builds). */
interface FrameRecorder {
    fun record(tag: String, frame: Frame, analysis: FrameAnalysis?, extra: Map<String, Any?> = emptyMap())

    object None : FrameRecorder {
        override fun record(tag: String, frame: Frame, analysis: FrameAnalysis?, extra: Map<String, Any?>) {}
    }
}
