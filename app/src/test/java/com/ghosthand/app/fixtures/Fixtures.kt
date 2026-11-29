package com.ghosthand.app.fixtures

import com.ghosthand.app.vision.Frame
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int

/** Real Woodoku Blast screencaps (Galaxy Z Fold 7) with hand-checked expectations. */
object Fixtures {
    private const val DIR = "fixtures/woodoku"

    fun frame(name: String): Frame {
        val url = javaClass.classLoader!!.getResource("$DIR/$name.png") ?: error("missing fixture $name.png")
        return url.openStream().use { PngDecoder.decode(it) }
    }

    /**
     * Synthetic completion image matching the live galaxy-board layout. The lower horizontal
     * board border is broken into short fragments by the animation, reproducing the exact reason
     * the general four-edge gameplay locator can miss this Continue screen.
     */
    fun obscuredCompletionBoard(): Frame {
        val w = 658
        val h = 1536
        val pixels = IntArray(w * h) { 0xFF202050.toInt() }
        fun rect(left: Int, top: Int, right: Int, bottom: Int, colour: Int) {
            for (y in top.coerceIn(0, h) until bottom.coerceIn(0, h)) {
                for (x in left.coerceIn(0, w) until right.coerceIn(0, w)) {
                    pixels[y * w + x] = colour
                }
            }
        }
        val left = 130
        val right = 527
        val top = 508
        val bottom = 905
        val rail = 0xFF8080FF.toInt()
        val grid = 0xFF343A91.toInt()
        rect(left, top, right, top + 6, rail)
        rect(left, top, left + 6, bottom, rail)
        rect(right - 6, top, right, bottom, rail)
        // The animated galaxy image interrupts most of the bottom edge.
        rect(left, bottom - 5, left + 70, bottom, rail)
        rect(right - 70, bottom - 5, right, bottom, rail)
        // The upper grid is visible; the lower half is intentionally artwork, not a normal board.
        for (i in 1 until 8) {
            val x = left + (i * (right - left) / 8)
            rect(x, top + 6, x + 2, 744, grid)
            val y = top + (i * (bottom - top) / 8)
            if (y < 744) rect(left + 6, y, right - 6, y + 2, grid)
        }
        // A large, unambiguous green Continue CTA in the lower-middle.
        rect(131, 1122, 527, 1218, 0xFF16C82A.toInt())
        return Frame(w, h, pixels)
    }

    fun expected(name: String): JsonObject {
        val url = javaClass.classLoader!!.getResource("$DIR/$name.json") ?: error("missing fixture $name.json")
        return Json.parseToJsonElement(url.readText()).jsonObject
    }

    fun names(): List<String> {
        val url = javaClass.classLoader!!.getResource(DIR) ?: error("fixture dir missing")
        return java.io.File(url.toURI()).listFiles()!!.filter { it.extension == "json" }.map { it.nameWithoutExtension }.sorted()
    }

    fun kind(e: JsonObject) = e["kind"]!!.jsonPrimitive.content

    fun cells(e: JsonObject): List<String> = e["cells"]!!.jsonArray.map { it.jsonPrimitive.content }

    fun tray(e: JsonObject): List<List<Pair<Int, Int>>> = e["tray"]!!.jsonArray.map { piece ->
        piece.jsonObject["cells"]!!.jsonArray.map { c -> c.jsonArray[0].jsonPrimitive.int to c.jsonArray[1].jsonPrimitive.int }
    }

    fun num(o: JsonElement?, key: String): Float = o!!.jsonObject[key]!!.jsonPrimitive.float
    fun pair(a: JsonElement?): Pair<Float, Float> = (a as JsonArray).let { it[0].jsonPrimitive.float to it[1].jsonPrimitive.float }
}
