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
