package com.ghosthand.app.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun batch(name: String, seeds: IntRange, need: Double, make: (Int) -> PixelFlowDrawnGame) {
    val all = seeds.toList().parallelStream().map { seed ->
        val g = make(seed)
        val t0 = System.nanoTime()
        val e = runCatching { g.play() }.getOrElse { PixelFlowDrawnGame.End(false, false, false, 0.0, "$it ${it.stackTrace.take(3)}") }
        println("PF . $name $seed wall ${(System.nanoTime() - t0) / 1000000}ms game ${e.seconds}s won=${e.won} ${e.why}")
        Triple(seed, g, e)
    }.toList()
    val won = all.count { it.third.won }
    println("PF drawn $name: won $won/${all.size} lost ${all.count { it.third.lost }} stuck ${all.count { it.third.stuck }} avg ${"%.0f".format(all.filter { it.third.won }.map { it.third.seconds }.average())}s launches ${all.map { it.second.launches }.average().toInt()} dead ${all.sumOf { it.second.phantomTaps }}")
    all.filter { !it.third.won }.forEach { println("PF   seed ${it.first} at ${it.third.seconds}s lost=${it.third.lost} stuck=${it.third.stuck}: ${it.third.why}") }
    assertEquals("$name overflowed", 0, all.count { it.third.lost })
    assertTrue("$name won $won/${all.size}", won >= all.size * need)
}

/** Whole levels from pixels. Separate classes so they run side by side. */
class PixelFlowDrawnPlainTest { @Test fun plain() = batch("plain", 1..4, 1.0) { PixelFlowDrawnGame(it) } }
class PixelFlowDrawnHiddenTest { @Test fun hidden() = batch("hidden", 11..14, .85) { PixelFlowDrawnGame(it, hide = 3, missedNumbers = 15) } }
class PixelFlowDrawnDeadTapTest { @Test fun deadTaps() = batch("dead taps, other belt speeds", 21..24, 1.0) { PixelFlowDrawnGame(it, deadTaps = 12, lapMs = 5000L + (it - 21) * 1700) } }
class PixelFlowDrawnLinkTest { @Test fun linked() = batch("linked, no counter", 31..34, .85) { PixelFlowDrawnGame(it, links = true, counter = false) } }
/** One traced game: PF_TRACE=seed. */
class PixelFlowTraceTest { @Test fun trace() {
    val seed = System.getenv("PF_TRACE")?.toIntOrNull(); org.junit.Assume.assumeTrue(seed != null)
    println("PF end " + PixelFlowDrawnGame(seed!!, trace = true).play().let { "${it.seconds} ${it.won} ${it.why}" })
} }
/** The grid must match the drawn board exactly, or every belt position is off. */
class PixelFlowDrawnGridTest { @Test fun grid() {
    val wrong = (1..60).toList().parallelStream().map { seed -> PixelFlowDrawnGame(seed, 10 + seed % 20).gridCheck()?.let { "$seed: $it" } }.toList().filterNotNull()
    wrong.take(12).forEach { println("PF grid $it") }
    println("PF drawn grid: wrong ${wrong.size}/60")
    assertEquals(0, wrong.size)
} }
/** A slow phone misses the queue sliding forward, and two alike pigs in a row hide a launch completely. */
class PixelFlowDrawnTwinsTest { @Test fun twins() = batch("twins on a slow phone", 41..46, 1.0) { PixelFlowDrawnGame(it, twins = true, frameMs = 420, counter = false) } }
class PixelFlowDrawnMisreadTest { @Test fun misread() = batch("misread numbers", 51..56, .8) { PixelFlowDrawnGame(it, wrongNumbers = 25, counter = false, frameMs = 250) } }
class PixelFlowDrawnFlashTest { @Test fun flashes() = batch("board hidden now and then", 61..66, 1.0) { PixelFlowDrawnGame(it, flashes = true, twins = true, wrongNumbers = 15, counter = false, frameMs = 250) } }
/** Real pigs may let a cube pass. The plan then meets pigs that come back with ammo left. */
class PixelFlowDrawnMissTest { @Test fun someMisses() = batch("a fifth of shots missed", 71..76, .8) { PixelFlowDrawnGame(it, misses = 20) } }
class PixelFlowDrawnManyMissTest { @Test fun manyMisses() = batch("half of shots missed", 81..86, .6) { PixelFlowDrawnGame(it, misses = 50) } }
/** Speed as a phone would see it: thinking costs game time too. */
class PixelFlowSpeedTest { @Test fun speed() = batch("phone speed", 101..108, 1.0) { PixelFlowDrawnGame(it, phone = 3, frameMs = 60, twins = it % 2 == 0, hide = if (it % 3 == 0) 3 else 0) } }
