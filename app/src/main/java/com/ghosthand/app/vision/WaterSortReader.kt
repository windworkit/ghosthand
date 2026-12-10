package com.ghosthand.app.vision

import com.ghosthand.app.solver.WaterSortSolver.CAPACITY
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class WaterTube(val x: Float, val y: Float, val width: Float)

internal data class WaterBoard(
    val tubes: List<WaterTube>,
    val stacks: List<List<Int>>,
    val palette: List<Int>
) {
    fun matches(expected: List<List<Int>>, reference: WaterBoard): Boolean =
        tubes.size == reference.tubes.size && tubes.zip(reference.tubes).all { (a, b) ->
            abs(a.x - b.x) < b.width * 0.22f && abs(a.y - b.y) < b.width * 0.17f
        } && stacks.zip(expected).all { (actual, wanted) ->
            actual.size == wanted.size && actual.zip(wanted).all { (a, b) ->
                waterColorDistance(palette[a - 1], reference.palette[b - 1]) <= 29
            }
        }
}

/** Reads upright, visible four-layer tubes. All coordinates derive from the capture. */
internal object WaterSortReader {
    private data class Rail(val x: Int, val top: Int, val bottom: Int)
    private data class Outline(val left: Rail, val right: Rail, val score: Int, val rimY: Int? = null) {
        val x = (left.x + right.x) / 2
        val width = right.x - left.x
        val top = maxOf(left.top, right.top)
        val bottom = (left.bottom + right.bottom) / 2
    }
    private data class Band(val color: Int, val top: Int, val bottom: Int)
    private data class Fit(val error: Float, val stacks: List<List<Int>>)

    fun read(pixels: IntArray, width: Int, height: Int): WaterBoard? {
        if (width < 120 || height < width || pixels.size != width * height) return null
        val frame = Frame(pixels, width, height)
        val outlines = frame.outlines()
        if (outlines.size !in 2..26) return null
        val tubeWidth = outlines.map { it.width }.sorted()[outlines.size / 2]
        if (outlines.any { abs(it.width - tubeWidth) > tubeWidth * 0.35f }) return null

        val ordered = mutableListOf<Outline>()
        val fits = mutableListOf<List<Fit>>()
        val pending = outlines.sortedBy { it.bottom }.toMutableList()
        while (pending.isNotEmpty()) {
            val rowBottom = pending.first().bottom
            val row = pending.takeWhile { it.bottom - rowBottom <= tubeWidth * 0.32f }.sortedBy { it.x }
            pending.removeAll(row.toSet())
            if (row.zipWithNext().any { (a, b) -> b.x - a.x < tubeWidth * 1.10f }) return null
            val options = frame.fitRow(row, tubeWidth)
            if (options.isEmpty()) return null
            ordered += row
            fits += options
        }
        if (fits.size > 4) return null
        val valid = mutableListOf<Pair<Float, WaterBoard>>()
        fun assemble(row: Int, stacks: List<List<Int>>, error: Float) {
            if (row < fits.size) {
                for (fit in fits[row]) assemble(row + 1, stacks + fit.stacks, error + fit.error)
                return
            }
            val groups = groupColors(stacks) ?: return
            val tubes = ordered.map {
                WaterTube(it.x.toFloat() / width, (it.bottom - it.width * 0.8f) / height, it.width.toFloat() / width)
            }
            valid += error to WaterBoard(tubes, groups.first, groups.second)
        }
        assemble(0, emptyList(), 0f)
        val best = valid.minByOrNull { it.first } ?: return null
        if (valid.any { it.first < best.first + 0.055f && it.second.stacks != best.second.stacks }) return null
        return best.second
    }

    private fun groupColors(stacks: List<List<Int>>): Pair<List<List<Int>>, List<Int>>? {
        val colors = mutableListOf<MutableList<Int>>()
        val encoded = stacks.map { stack ->
            stack.map { color ->
                val nearest = colors.indices.minByOrNull { waterColorDistance(colors[it].first(), color) }
                if (nearest != null && waterColorDistance(colors[nearest].first(), color) <= 29) {
                    colors[nearest] += color
                    nearest + 1
                } else {
                    colors.add(mutableListOf(color))
                    colors.size
                }
            }
        }
        if (colors.isEmpty() || colors.size > 24 || colors.any { it.size != CAPACITY }) return null
        return encoded to colors.map { it.first() }
    }

    private class Frame(val pixels: IntArray, val width: Int, val height: Int) {
        fun pixel(x: Int, y: Int) = pixels[y * width + x.coerceIn(0, width - 1)] and 0xffffff

        fun outlines(): List<Outline> {
            val rimOutlines = glassRims()
            if (rimOutlines.size >= 2) return rimOutlines
            val rails = mutableListOf<Rail>()
            val yMin = (height * 0.20f).toInt()
            val yMax = (height * 0.83f).toInt()
            val minLength = (width * 0.095f).toInt()
            for (x in 4 until width - 4) {
                var start = yMin
                var end = yMin - 10
                for (y in yMin..yMax) {
                    if (waterColorDistance(pixel(x - 2, y), pixel(x + 2, y)) >= 18) {
                        if (y - end > 4) {
                            if (end - start >= minLength) rails += Rail(x, start, end)
                            start = y
                        }
                        end = y
                    }
                }
                if (end - start >= minLength) rails += Rail(x, start, end)
            }

            val pairs = mutableListOf<Outline>()
            for ((index, left) in rails.withIndex()) {
                for (j in index + 1 until rails.size) {
                    val right = rails[j]
                    val span = right.x - left.x
                    if (span > width * 0.18f) break
                    if (span < width * 0.033f) continue
                    val top = maxOf(left.top, right.top)
                    val bottom = minOf(left.bottom, right.bottom)
                    val body = bottom - top
                    if (body < span * 1.6f || body > span * 6.0f ||
                        abs(left.bottom - right.bottom) > span * 0.22f ||
                        abs(left.top - right.top) > span * 0.75f
                    ) continue
                    // Upright tubes end in a short horizontal glass floor. Reject
                    // pairs that merely join opposite edges of unrelated objects.
                    val floor = ((bottom - span / 5)..minOf(yMax - 2, bottom + span / 3)).maxOfOrNull { y ->
                        (-2..2).sumOf { sample ->
                            val x = (left.x + right.x) / 2 + sample * span / 9
                            waterColorDistance(pixel(x, y - 2), pixel(x, y + 2)).coerceAtMost(75)
                        }
                    } ?: 0
                    if (floor < 74) continue
                    val score = body * 3 + floor - 3 * abs(left.top - right.top) -
                        8 * abs(left.bottom - right.bottom)
                    pairs += Outline(left, right, score)
                }
            }
            val selected = mutableListOf<Outline>()
            for (candidate in pairs.sortedByDescending { it.score }) {
                if (selected.any { prior ->
                        val overlap = minOf(prior.right.x, candidate.right.x) - maxOf(prior.left.x, candidate.left.x)
                        overlap > 0 && abs(prior.bottom - candidate.bottom) < maxOf(prior.width, candidate.width)
                    }) continue
                selected += candidate
            }
            return selected
        }

        // TapNation's standard glass skin has a bright blue-green rim over
        // narrow walls. The rim stays visible in empty and partially full tubes.
        private fun glassRims(): List<Outline> {
            data class Rim(val x: Int, val y: Int, val span: Int)
            val rims = mutableListOf<Rim>()
            val yMin = (height * 0.18f).toInt()
            val yMax = (height * 0.995f).toInt()
            fun isGlass(x: Int, y: Int): Boolean {
                val rgb = pixel(x, y)
                val r = rgb shr 16
                val g = (rgb shr 8) and 255
                val b = rgb and 255
                return g >= 155 && b >= 155 && g - r >= 11 && abs(g - b) <= 29
            }
            for (y in yMin..yMax) {
                var x = 3
                while (x < width - 3) {
                    if (!isGlass(x, y)) {
                        x++
                        continue
                    }
                    val left = x++
                    while (x < width - 3 && (isGlass(x, y) || isGlass(x + 1, y))) x++
                    val span = x - left
                    if (span !in (width * 0.034f).roundToInt()..(width * 0.18f).roundToInt()) continue
                    val center = (left + x) / 2
                    val contrast = (left until x).count {
                        !isGlass(it, y - 3) && waterColorDistance(pixel(it, y), pixel(it, y - 3)) >= 48
                    }
                    if (contrast < span * 0.50f || !isGlass(center, y + 1)) continue
                    val previous = rims.indexOfFirst { abs(it.y - y) <= 6 && abs(it.x - center) < span * 0.4f }
                    val rim = Rim(center, y, span)
                    if (previous == -1) rims += rim
                    else if (span > rims[previous].span) rims[previous] = rim
                }
            }
            val outlines = rims.mapNotNull { rim ->
                val (x, y, span) = rim
                val low = y + (span * 3.15f).roundToInt()
                val high = minOf(yMax - 2, y + (span * 5.8f).roundToInt())
                if (high <= low) return@mapNotNull null
                val floors = (low..high).mapNotNull { floor ->
                    var edge = 0
                    for (offset in -1..1) {
                        val sample = x + offset * span / 7
                        val below = pixel(sample, floor + 2)
                        if (waterColorDistance(below, pixel(x - span * 2 / 3, floor + 2)) > 35 &&
                            waterColorDistance(below, pixel(x + span * 2 / 3, floor + 2)) > 35
                        ) break
                        edge += waterColorDistance(pixel(sample, floor - 2), below)
                    }
                    if (edge < 95) null else floor to (edge - abs(floor - y - span * 4.35f) * 2)
                }.sortedByDescending { it.second }
                for ((floor, _) in floors) {
                    val first = y + span / 2
                    val last = floor - span / 3
                    fun wall(side: Int): Pair<Int, Int> {
                        val minimum = (span * 0.34f).roundToInt()
                        val maximum = (span * 0.76f).roundToInt()
                        return (maximum downTo minimum).map { magnitude ->
                            val xx = x + side * magnitude
                            xx to (first..last).sumOf { yy ->
                                waterColorDistance(pixel(xx - 2, yy), pixel(xx + 2, yy)).coerceAtMost(65)
                            }
                        }.maxBy { it.second }
                    }
                    val left = wall(-1)
                    val right = wall(1)
                    if (minOf(left.second, right.second) < (last - first + 1) * 23) continue
                    if ((floor - y).toFloat() / (right.first - left.first) !in 3.65f..5.6f) continue
                    val top = y + maxOf(4, span / 2)
                    return@mapNotNull Outline(Rail(left.first, top, floor), Rail(right.first, top, floor), span, y)
                }
                null
            }
            val unique = mutableListOf<Outline>()
            for (outline in outlines.sortedBy { it.top }) {
                if (unique.any { abs(it.x - outline.x) < outline.width * 0.6f &&
                        (abs(it.bottom - outline.bottom) < outline.width * 0.7f ||
                            abs(it.top - outline.top) < outline.width * 0.7f)
                    }) continue
                unique += outline
            }
            return unique
        }

        fun fitRow(row: List<Outline>, tubeWidth: Int): List<Fit> {
            if (row.all { it.rimY != null }) {
                val stacks = row.map { sampleGlass(it) ?: return emptyList() }
                return listOf(Fit(0f, stacks))
            }
            val bands = row.map { bands(it) ?: return emptyList() }
            if (bands.all { it.isEmpty() }) return listOf(Fit(0f, bands.map { emptyList() }))
            val fits = mutableMapOf<List<List<Int>>, Float>()
            // Empty tubes in a lower row are common. Fit the liquid-unit height
            // only from rows with visible water and use their glass floor as the anchor.
            val floor = bands.filter { it.isNotEmpty() }.map { it.last().bottom }.sorted().let { it[it.size / 2] }
            for (baseline in floor - 2..floor + 2) {
                for (quarter in (tubeWidth * 0.26f * 4).roundToInt()..(tubeWidth * 1.45f * 4).roundToInt()) {
                    val pitch = quarter / 4f
                    var error = 0f
                    var points = 0
                    val stacks = mutableListOf<List<Int>>()
                    for (tube in bands) {
                        if (tube.isNotEmpty() && abs(tube.last().bottom - baseline) > pitch * 0.33f) break
                        val stack = mutableListOf<Int>()
                        var units = 0
                        var fittedBands = 0
                        for (band in tube.asReversed()) {
                            val exact = (baseline - band.top) / pitch
                            val next = exact.roundToInt()
                            if (next !in units + 1..CAPACITY || abs(exact - next) > 0.26f) break
                            error += abs(exact - next)
                            points++
                            fittedBands++
                            repeat(next - units) { stack += band.color }
                            units = next
                        }
                        if (fittedBands != tube.size) break
                        stacks += stack
                    }
                    if (stacks.size == row.size && points > 0) {
                        val mean = error / points
                        if (mean < (fits[stacks] ?: Float.POSITIVE_INFINITY)) fits[stacks] = mean
                    }
                }
            }
            return fits.entries.sortedBy { it.value }.take(5).map { Fit(it.value, it.key) }
        }

        private fun sampleGlass(tube: Outline): List<Int>? {
            val body = tube.bottom - checkNotNull(tube.rimY)
            val stacks = mutableListOf<Int>()
            var seenEmpty = false
            for (layer in 0 until CAPACITY) {
                val sampleY = tube.bottom - (body * (0.125f + layer * 0.207f)).roundToInt()
                val inset = maxOf(2, tube.width / 9)
                val sampleYs = listOf(sampleY - body / 32, sampleY, sampleY + body / 32)
                val inside = sampleYs.flatMap { yy ->
                    listOf(pixel(tube.x - inset, yy), pixel(tube.x, yy), pixel(tube.x + inset, yy))
                }
                val liquid = medianColor(inside)
                val outside = (tube.width * 0.72f).roundToInt()
                val surroundings = sampleYs.flatMap { yy ->
                    listOf(pixel(tube.x - outside, yy), pixel(tube.x + outside, yy))
                }
                val background = medianColor(surroundings)
                val channels = listOf(liquid shr 16, (liquid shr 8) and 255, liquid and 255)
                val darkGlass = channels.max() < 93 && channels.max() - channels.min() < 24 &&
                    maxOf(background shr 16, (background shr 8) and 255, background and 255) < 83
                if (darkGlass || waterColorDistance(liquid, background) < 28) {
                    seenEmpty = true
                } else {
                    if (seenEmpty || inside.count { waterColorDistance(it, liquid) <= 35 } < 7) return null
                    stacks += liquid
                }
            }
            return stacks
        }

        private fun bands(tube: Outline): List<Band>? {
            val start = maxOf(1, tube.top - tube.width / 8)
            val end = minOf(height - 2, tube.bottom + tube.width / 5)
            val samples = (start..end).map { y ->
                val center = (tube.x - tube.width / 7..tube.x + tube.width / 7)
                    .map { pixel(it, y) }.let(::medianColor)
                val shoulder = maxOf(3, tube.width / 7)
                val bgLeft = pixel(tube.left.x - shoulder, y)
                val bgRight = pixel(tube.right.x + shoulder, y)
                if (minOf(waterColorDistance(center, bgLeft), waterColorDistance(center, bgRight)) < 26) null
                else center
            }
            val runs = mutableListOf<Band>()
            var index = 0
            while (index < samples.size) {
                val color = samples[index]
                if (color == null) {
                    index++
                    continue
                }
                val first = index++
                while (index < samples.size &&
                    (samples[index]?.let { waterColorDistance(it, color) <= 32 } == true ||
                        (index + 1 < samples.size &&
                            samples[index + 1]?.let { waterColorDistance(it, color) <= 27 } == true))
                ) index++
                if (index - first >= maxOf(3, (tube.width * 0.17f).roundToInt())) {
                    val median = medianColor(samples.subList(first, index).filterNotNull())
                    runs += Band(median, start + first, start + index)
                }
            }
            if (runs.isEmpty()) return emptyList()
            val liquid = runs.filter { it.bottom <= tube.bottom + tube.width * 0.18f }
            if (liquid.isEmpty() || abs(liquid.last().bottom - tube.bottom) > tube.width * 0.43f ||
                liquid.size > CAPACITY || liquid.zipWithNext().any { (a, b) ->
                    b.top - a.bottom > maxOf(2, tube.width / 9)
                }
            ) return null
            return liquid
        }
    }

    private fun medianColor(colors: List<Int>): Int =
        listOf(16, 8, 0).fold(0) { rgb, shift ->
            rgb or (colors.map { (it shr shift) and 255 }.sorted()[colors.size / 2] shl shift)
        }
}

private fun waterColorDistance(a: Int, b: Int): Int {
    val dr = abs(((a shr 16) and 255) - ((b shr 16) and 255))
    val dg = abs(((a shr 8) and 255) - ((b shr 8) and 255))
    val db = abs((a and 255) - (b and 255))
    return (maxOf(dr, dg, db) + (dr + dg + db) / 3) / 2
}
