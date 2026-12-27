package com.ghosthand.app.vision

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/** Drawn skip buttons with smooth edges, as a phone shows them. */
class SkipIconFinderTest {
    private val w = 720; private val h = 1680
    private class Ink(val color: Int, val alpha: Float, val inside: (Float, Float) -> Boolean)

    private fun draw(ground: (Int, Int) -> Int, x: Int, y: Int, inks: List<Ink>) = PfImage(IntArray(w * h) { i ->
        var c = ground(i % w, i / w)
        if (abs(i % w - x) < 150 && abs(i / w - y) < 40) for (k in inks) {
            var n = 0
            for (a in 0..3) for (b in 0..3) if (k.inside(i % w - x + (a + .5f) / 4, i / w - y + (b + .5f) / 4)) n++
            val s = k.alpha * n / 16
            if (n > 0) c = listOf(16, 8, 0).fold(-0x1000000) { o, d -> val p = c shr d and 255; val q = k.color shr d and 255; o or ((p + (q - p) * s).toInt() shl d) }
        }
        c
    }, w, h)

    private fun disc(r: Float, color: Int, alpha: Float) = Ink(color, alpha) { a, b -> hypot(a, b) < r }
    /** A solid triangle from [from] to its tip at [tip]. */
    private fun play(from: Float, tip: Float, half: Float, color: Int) = Ink(color, 1f) { a, b -> a in from..tip && abs(b) <= half * (tip - a) / (tip - from) }
    private fun bar(from: Float, to: Float, half: Float, color: Int) = Ink(color, 1f) { a, b -> a in from..to && abs(b) <= half }
    private fun twice(r: Float, long: Float, c: Int) = listOf(play(-long, 0f, r, c), play(0f, long, r, c))
    private fun next(r: Float, long: Float, c: Int, gap: Float = 0f) = listOf(play(-long * .6f, long * .4f, r, c), bar(long * .4f + gap, long * .4f + gap + r * .4f, r, c))

    private val white = -1; private val black = -0x1000000
    private val grounds = mapOf<String, (Int, Int) -> Int>(
        "black" to { _, _ -> black }, "white" to { _, _ -> white },
        "half" to { _, y -> if (y < 70) white else black },
        "video" to { x, y -> -0x1000000 or ((x * 7 / 5 + y) % 200 shl 16) or ((x + y * 3) / 2 % 180 shl 8) or (y * 2 % 220) })

    private fun check(name: String, im: PfImage, x: Int, y: Int) {
        val at = SkipIconFinder.find(im, null)
        assertNotNull("$name not found", at)
        assertTrue("$name at ${at!!.first * w}, ${at.second * h}", abs(at.first * w - x) < 26 && abs(at.second * h - y) < 10)
    }

    @Test fun solidSkipSymbolsAreFound() {
        val missed = ArrayList<String>()
        for ((g, ground) in grounds) for (r in listOf(7f, 9f, 11f, 13f)) for (k in listOf(1.1f, 1.4f, 1.7f)) for (x in listOf(670, 50)) {
            val back = disc(r * 2.8f, 0x333333, .8f); val pale = disc(r * 2.8f, 0xf0f0f0, 1f)
            for ((name, inks) in mapOf("twice" to listOf(back) + twice(r, r * k, white), "next" to listOf(back) + next(r, r * k, white),
                "next apart" to listOf(back) + next(r, r * k, white, 2f), "dark" to listOf(pale) + twice(r, r * k, 0x202020)))
                runCatching { check("$name on $g r=$r k=$k x=$x", draw(ground, x, 70, inks), x, 70) }.onFailure { missed += it.message ?: "$it" }
        }
        assertTrue("${missed.size} missed:\n" + missed.take(30).joinToString("\n"), missed.isEmpty())
    }

    @Test fun otherSymbolsAreLeftAlone() {
        val r = 10f; val back = disc(28f, 0x333333, 1f)
        val letters = (0..7).map { i -> bar(26f + i * 12, 29f + i * 12, 9f, white) }
        val others = mapOf(
            "play" to listOf(back, play(-8f, 8f, r, white)),
            "pause" to listOf(back, bar(-8f, -3f, r, white), bar(3f, 8f, r, white)),
            "stop" to listOf(back, bar(-8f, 8f, 8f, white)),
            "store link" to next(8f, 11f, white) + letters,
            "play and words" to listOf(play(-8f, 8f, r, white)) + letters,
            "back" to listOf(back, Ink(white, 1f) { a, b -> a in -8f..8f && abs(b) <= r * (a + 8) / 16 }))
        for ((g, ground) in grounds) for ((name, inks) in others) for (x in listOf(660, 50)) {
            if (x > 600 && ("words" in name || "store" in name)) continue
            assertNull("$name on $g at $x", SkipIconFinder.find(draw(ground, x, 70, inks), null))
        }
    }
}
