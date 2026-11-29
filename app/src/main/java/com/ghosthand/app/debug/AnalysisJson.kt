package com.ghosthand.app.debug

import com.ghosthand.app.vision.FrameAnalysis

/**
 * JSON for an analysed frame, in the same shape as the fixture expectations in
 * app/src/test/resources/fixtures (geometry, cells as 0/1/2 rows, tray pieces).
 * Hand-rolled so it works in JVM tests without org.json.
 */
object AnalysisJson {
    fun encode(a: FrameAnalysis?, extra: Map<String, Any?> = emptyMap()): String {
        val m = LinkedHashMap<String, Any?>()
        if (a != null) {
            m["problem"] = a.problem
            a.geometry?.let { g ->
                m["board"] = linkedMapOf(
                    "n" to g.n, "x0" to g.x0, "y0" to g.y0, "pitch" to g.pitch,
                    "frame" to listOf(g.frameLeft, g.frameTop, g.frameRight, g.frameBottom),
                )
            }
            a.board?.let { b ->
                m["cells"] = (0 until b.n).map { r -> (0 until b.n).joinToString("") { c -> b[r, c].code.toString() } }
                m["empty_rgb"] = b.empty?.let { listOf(it.r, it.g, it.b) }
                m["empty_support"] = b.emptySupport
            }
            m["tray"] = a.pieces.map { p ->
                linkedMapOf(
                    "slot" to p.slot, "w" to p.w, "h" to p.h,
                    "cells" to p.cells.map { listOf(it.x, it.y) },
                    "bbox" to listOf(p.left, p.top, p.right, p.bottom),
                    "pitch" to p.trayPitch, "crisp" to p.crisp,
                )
            }
        }
        m.putAll(extra)
        return write(m)
    }

    fun write(v: Any?): String = when (v) {
        null -> "null"
        is String -> "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
        is Boolean -> v.toString()
        is Float -> if (v.isFinite()) "%.3f".format(java.util.Locale.US, v) else "null"
        is Double -> if (v.isFinite()) "%.3f".format(java.util.Locale.US, v) else "null"
        is Number -> v.toString()
        is Map<*, *> -> v.entries.joinToString(",", "{", "}") { (k, x) -> write(k.toString()) + ":" + write(x) }
        is Iterable<*> -> v.joinToString(",", "[", "]") { write(it) }
        is Array<*> -> v.joinToString(",", "[", "]") { write(it) }
        else -> write(v.toString())
    }
}
