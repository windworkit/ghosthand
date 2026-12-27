package com.ghosthand.app.vision

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Reads the game's numbers: white, heavy, rounded digits inside a dark outline, upright or tilted a
 * little. Every digit is one white patch with dark all around, so patches are cut out first and
 * then compared with small shade maps. Anything unclear gives null, never a guess.
 *
 * Keeps scratch buffers between calls: use one instance per thread.
 */
class PfDigits {
    /** A number and where it stands. [value] is null when it looks like a number but cannot be read; [digits] has -1 for each odd sign. */
    class Number(val value: Int?, val digits: List<Int>, val x0: Float, val y0: Float, val x1: Float, val y1: Float, val height: Float) {
        val x get() = (x0 + x1) / 2
        val y get() = (y0 + y1) / 2
    }

    /**
     * The number centred on ([cx], [cy]), its digits about [height] tall and all of it within
     * [maxWidth]. A number clearly off centre is refused too: part of it is probably hidden.
     */
    fun read(im: PfImage, cx: Float, cy: Float, height: Float, maxWidth: Float): Int? =
        find(im, cx, cy, height, maxWidth, .3f * height, .5f * height)?.value

    /** Like [read], but the number may stand up to [slackX], [slackY] pixels off the given centre. */
    fun find(im: PfImage, cx: Float, cy: Float, height: Float, maxWidth: Float, slackX: Float, slackY: Float): Number? {
        val rx = maxWidth / 2 + slackX + 2; val ry = height * .8f + slackY + 2
        return scan(im, (cx - rx).toInt(), (cy - ry).toInt(), (cx + rx).toInt() + 1, (cy + ry).toInt() + 1, height * .72f, height * 1.38f)
            .filter { abs(it.x - cx) <= slackX && abs(it.y - cy) <= slackY && it.x1 - it.x0 <= maxWidth * 1.08f }
            .minByOrNull { abs(it.x - cx) + abs(it.y - cy) }
    }

    // ---- patches ------------------------------------------------------------------------------

    /** [left], [right]: the soft edge beyond the whole pixels, in pixels. */
    private class Patch(val x0: Int, val y0: Int, val x1: Int, val y1: Int, val digit: Int, val left: Float, val right: Float) {
        val h get() = y1 - y0
        val cy get() = (y0 + y1) / 2f
    }

    private var white = IntArray(0)
    private var label = IntArray(0)
    private var stack = IntArray(0)
    private var fit = 0f
    private val shade = FloatArray(W * H)

    /** All numbers in a part of the picture whose digits are [minH]..[maxH] pixels tall. */
    fun scan(im: PfImage, left: Int, top: Int, right: Int, bottom: Int, minH: Float, maxH: Float): List<Number> {
        val x0 = left.coerceIn(0, im.w); val x1 = right.coerceIn(x0, im.w); val y0 = top.coerceIn(0, im.h); val y1 = bottom.coerceIn(y0, im.h)
        val w = x1 - x0; val h = y1 - y0; val n = w * h
        if (w < 4 || h < 6) return emptyList()
        if (white.size < n) { white = IntArray(n); label = IntArray(n); stack = IntArray(n) }
        for (y in 0 until h) {
            val from = (y0 + y) * im.w + x0
            for (x in 0 until w) {
                val c = im.argb[from + x]
                val i = y * w + x
                white[i] = min(c shr 16 and 255, min(c shr 8 and 255, c and 255)); label[i] = 0
            }
        }
        val patches = ArrayList<Patch>()
        var id = 0
        for (i in 0 until n) if (white[i] > LIGHT && label[i] == 0) {
            id++
            var tail = 0; var head = 0
            stack[tail++] = i; label[i] = id
            var ax = w; var bx = 0; var ay = h; var by = 0
            while (head < tail) {
                val p = stack[head++]; val x = p % w; val y = p / w
                if (x < ax) ax = x; if (x > bx) bx = x; if (y < ay) ay = y; if (y > by) by = y
                if (x > 0 && label[p - 1] == 0 && white[p - 1] > LIGHT) { label[p - 1] = id; stack[tail++] = p - 1 }
                if (x < w - 1 && label[p + 1] == 0 && white[p + 1] > LIGHT) { label[p + 1] = id; stack[tail++] = p + 1 }
                if (y > 0 && label[p - w] == 0 && white[p - w] > LIGHT) { label[p - w] = id; stack[tail++] = p - w }
                if (y < h - 1 && label[p + w] == 0 && white[p + w] > LIGHT) { label[p + w] = id; stack[tail++] = p + w }
            }
            val pw = bx - ax + 1; val ph = by - ay + 1
            // Cut off by the edge of the search area: not wholly inside, so not the number asked for.
            if (ph < minH || ph > maxH || pw < ph * .28f || pw > ph * 1.25f || ax == 0 || ay == 0 || bx == w - 1 || by == h - 1) continue
            if (tail > pw * ph * .82f) continue
            // A patch of good shape may have a weak outline somewhere; one of poor shape may not.
            val ring = outlined(im, x0, y0, w, h, id, tail, ph)
            if (ring < .62f) continue
            val d = digit(w, h, id, ax, ay, pw, ph)
            if (ring < .86f && (d < 0 || fit > SURE)) continue
            var softL = 0; var softR = 0
            for (y in ay..by) {
                if (label[y * w + ax] == id) softL = max(softL, white[y * w + ax - 1])
                if (label[y * w + bx] == id) softR = max(softR, white[y * w + bx + 1])
            }
            patches += Patch(x0 + ax, y0 + ay, x0 + bx + 1, y0 + by + 1, d, min(softL, LIGHT) / 255f, min(softR, LIGHT) / 255f)
        }
        return numbers(im, patches)
    }

    /** Share of the patch's edge that meets something dark within the outline's width. */
    private fun outlined(im: PfImage, x0: Int, y0: Int, w: Int, h: Int, id: Int, n: Int, ph: Int): Float {
        val reach = max(2, (ph * .1f).roundToInt() + 1)
        var edge = 0; var dark = 0
        for (k in 0 until n) {
            val p = stack[k]; val x = p % w; val y = p / w
            for (d in 0..3) {
                val dx = DX[d]; val dy = DY[d]
                val nx = x + dx; val ny = y + dy
                if (nx !in 0 until w || ny !in 0 until h || label[ny * w + nx] == id) continue
                edge++
                for (s in 1..reach) if (PfColor.lum(im.at(x0 + x + dx * s, y0 + y + dy * s)) < DARK) { dark++; break }
            }
        }
        return if (edge == 0) 0f else dark.toFloat() / edge
    }

    /** The digit whose shade map fits the patch best, or -1. [fit] is how far off the best one was. */
    private fun digit(w: Int, h: Int, id: Int, ax: Int, ay: Int, pw: Int, ph: Int): Int {
        fun at(x: Int, y: Int): Float {
            if (x < 0 || y < 0 || x >= w || y >= h) return 0f
            val i = y * w + x
            // Light from a neighbouring digit must not leak in; the patch's own soft edge must stay.
            if (label[i] != id && (label[i] != 0 || !(x > 0 && label[i - 1] == id || x < w - 1 && label[i + 1] == id || y > 0 && label[i - w] == id || y < h - 1 && label[i + w] == id))) return 0f
            return ((white[i] - 50) / 180f).coerceIn(0f, 1f)
        }
        for (r in 0 until H) for (c in 0 until W) {
            val fx = ax + (c + .5f) * pw / W - .5f; val fy = ay + (r + .5f) * ph / H - .5f
            val ix = Math.floor(fx.toDouble()).toInt(); val iy = Math.floor(fy.toDouble()).toInt(); val tx = fx - ix; val ty = fy - iy
            shade[r * W + c] = (at(ix, iy) * (1 - tx) + at(ix + 1, iy) * tx) * (1 - ty) + (at(ix, iy + 1) * (1 - tx) + at(ix + 1, iy + 1) * tx) * ty
        }
        val slim = ln(pw.toFloat() / ph)
        var best = 9f; var second = 9f; var name = -1
        // Most numbers stand upright; the tilted shapes are only for those that fit badly.
        for (round in 0..1) {
            best = 9f; second = 9f; name = -1
            for (d in 0..9) {
                val shapes = SHAPES[d]
                var mine = if (round == 0) off(shapes[UPRIGHT], slim) else 9f
                if (round == 1) for (t in shapes) mine = min(mine, off(t, slim))
                if (mine < best) { second = best; best = mine; name = d } else if (mine < second) second = mine
            }
            if (best < .13f && second - best > .1f) break
        }
        fit = best
        return if (best < FIT && second - best > MARGIN) name else -1
    }

    private fun off(t: Shape, slim: Float): Float {
        val a = abs(slim - t.slim); if (a > .4f) return 9f
        var s = 0f
        for (i in shade.indices) { val e = shade[i] - t.shade[i]; s += e * e }
        return sqrt(s / shade.size) + max(0f, a - .06f) * .35f
    }

    /** Joins patches that stand side by side into numbers. */
    private fun numbers(im: PfImage, patches: List<Patch>): List<Number> {
        val out = ArrayList<Number>()
        val left = patches.sortedBy { it.x0 }.toMutableList()
        while (left.isNotEmpty()) {
            val run = arrayListOf(left.removeAt(0))
            while (true) {
                val a = run.last()
                val b = left.firstOrNull { b ->
                    val gap = b.x0 - a.x1; val dx = (b.x0 + b.x1 - a.x0 - a.x1) / 2f
                    gap >= -a.h * .3f && gap <= a.h * .36f && abs(b.cy - a.cy) <= 1.5f + dx * .32f && b.h in (a.h * .78f).toInt()..(a.h * 1.28f).toInt() + 1
                } ?: break
                left -= b; run += b
            }
            val ok = run.size <= 3 && run.all { it.digit >= 0 } && (run.size == 1 || run[0].digit > 0) && !lopsided(im, run.first(), run.last())
            out += Number(if (ok) run.fold(0) { v, p -> v * 10 + p.digit } else null, run.map { it.digit }, run.first().x0 - run.first().left, run.minOf { it.y0 }.toFloat(),
                run.last().x1 + run.last().right, run.maxOf { it.y1 }.toFloat(), run.sumOf { it.h }.toFloat() / run.size)
        }
        return out
    }

    /**
     * True when something as white as a digit follows on one side only, just past the outline: a
     * digit that could not be told apart from its surroundings, so what was read is not all of it.
     * On a white body this says nothing.
     */
    private fun lopsided(im: PfImage, a: Patch, b: Patch): Boolean {
        fun pure(x: Float, y: Float): Boolean { val c = im.at(x, y); return min(c shr 16 and 255, min(c shr 8 and 255, c and 255)) > PURE }
        val mid = (a.x0 + b.x1) / 2f
        if (pure(mid, a.y0 - a.h * .32f) || pure(mid, a.y1 + a.h * .32f)) return false
        fun side(p: Patch, from: Float, dir: Int): Boolean {
            var rows = 0
            for (k in -2..2) {
                val y = p.cy + k * .16f * p.h
                if ((0..2).any { pure(from + dir * p.h * (.18f + it * .07f), y) }) rows++
            }
            return rows >= 3
        }
        return side(a, a.x0.toFloat(), -1) != side(b, b.x1.toFloat(), 1)
    }

    /** One digit at one tilt: its shades in a [W] x [H] box fitted around it, and ln(width / height). */
    private class Shape(val shade: FloatArray, val slim: Float)

    internal companion object {
        const val W = 12; const val H = 16
        /** Place of the untilted shape in each list of [SHAPES]. */
        const val UPRIGHT = 4
        /** Darkest colour channel of a digit's face, and brightest outline. */
        const val LIGHT = 170; const val DARK = 92
        /** Darkest channel of what is taken for a further digit. */
        const val PURE = 215
        const val FIT = .23f; const val SURE = .2f; const val MARGIN = .06f
        val DX = intArrayOf(1, -1, 0, 0); val DY = intArrayOf(0, 0, 1, -1)

        /** Shades 0-9 of each digit, row by row, and its width / height. Averaged from many sizes. */
        val MAPS = listOf(
        "000378874000007999999700069999999960299999999992599982189995899930029998999900009999999900008999999900008999999900009999899920029998599982289996199999999992069999999970007999999800000489985000" to 0.83f,
        "588888888885899999999997899999999997699999999997011148999997000028999997000018999998000018999997000018999998000018999998000018999997000018999997000018999997000018999997000018999997000006899985" to 0.48f,
        "035788886300799999999960899999999994699999999996054113899997000000699996000000899993000005999970000049999820000399999300003999982000049999820000499999977776899999999998899999999998488888888884" to 0.65f,
        "037899998500399999999960499999999993199999999994023213899993000000799970000357999710003999999400001999999950000234899995000000299999032001599999599888999998899999999994899999999950146889875200" to 0.64f,
        "000027888710000069999910000399999910000799999920004998799920008995599920059982499920189940499920699830599930899955799974899999999997499999999998056667999974000002999930000001899920000000688600" to 0.80f,
        "168888888861289999999982289999999981289998777760289982000000289983100000289999987400289999999960045668999994000001799997000000599998000000699998476557999996799999999982799999999730367888753000" to 0.61f,
        "000378999720004899999940028999999920079999657600299983000000699960000000899975555300899999999960899998899994999961159996899930028998699960039997499995479995069999999991028999999930001478875200" to 0.73f,
        "789999999985899999999999999999999999688888999996011113799993000002899980000005999960000017999930000039999810000069999500000189999300000699998100000899996000003999993000007999971000006888730000" to 0.66f,
        "003799998400038999999940079997799980089972279991099970069980079984379950039998899920028999999940069997799982499972279996699950059997799961059997699996589996299999999983048999999840002578875200" to 0.76f,
        "002689985000049999999710299999999980699996799994899940089997999900059999899940049999699997699999199999999999027999999998000123279996000000189992025334899991069999999930089999999500048999973000" to 0.72f,
        )

        private val SHAPES: List<List<Shape>> = MAPS.map { (text, wide) ->
            val flat = FloatArray(W * H) { (text[it] - '0') / 9f }
            (-16..16 step 4).map { if (it == 0) Shape(flat, ln(wide)) else tilt(flat, wide, it) }
        }

        private fun tilt(flat: FloatArray, wide: Float, degrees: Int): Shape {
            // Box units: the upright digit is wide x 1 around the origin.
            val s = sin(degrees * PI / 180).toFloat(); val c = cos(degrees * PI / 180).toFloat()
            fun flatAt(u: Float, v: Float): Float {
                val fx = (u / wide + .5f) * W - .5f; val fy = (v + .5f) * H - .5f
                val ix = Math.floor(fx.toDouble()).toInt(); val iy = Math.floor(fy.toDouble()).toInt(); val tx = fx - ix; val ty = fy - iy
                fun p(x: Int, y: Int) = if (x < 0 || y < 0 || x >= W || y >= H) 0f else flat[y * W + x]
                return (p(ix, iy) * (1 - tx) + p(ix + 1, iy) * tx) * (1 - ty) + (p(ix, iy + 1) * (1 - tx) + p(ix + 1, iy + 1) * tx) * ty
            }
            fun turned(x: Float, y: Float) = flatAt(x * c + y * s, -x * s + y * c)
            var x0 = 1f; var x1 = -1f; var y0 = 1f; var y1 = -1f
            for (i in -38..38) for (j in -38..38) if (turned(i / 50f, j / 50f) > .5f) { x0 = min(x0, i / 50f - .01f); x1 = max(x1, i / 50f + .01f); y0 = min(y0, j / 50f - .01f); y1 = max(y1, j / 50f + .01f) }
            val w = x1 - x0; val h = y1 - y0
            return Shape(FloatArray(W * H) { turned(x0 + (it % W + .5f) * w / W, y0 + (it / W + .5f) * h / H) }, ln(w / h))
        }
    }
}
