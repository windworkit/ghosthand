package com.ghosthand.app.vision

/**
 * A captured screen image as plain ARGB ints, free of android.graphics so every
 * vision step runs in JVM unit tests on real screencaps.
 */
class Frame(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(width > 0 && height > 0) { "empty frame" }
        require(argb.size >= width * height) { "pixel buffer too small" }
    }

    fun pixel(x: Int, y: Int): Int = argb[y * width + x]
    fun r(x: Int, y: Int): Int = (argb[y * width + x] shr 16) and 0xFF
    fun g(x: Int, y: Int): Int = (argb[y * width + x] shr 8) and 0xFF
    fun b(x: Int, y: Int): Int = argb[y * width + x] and 0xFF

    /** Integer luminance 0..255 (Rec.601 weights). */
    fun lum(x: Int, y: Int): Int = lumOf(argb[y * width + x])

    fun contains(x: Int, y: Int) = x in 0 until width && y in 0 until height

    /** Luminance plane, computed once per frame by callers that need many lookups. */
    fun lumPlane(): IntArray {
        val out = IntArray(width * height)
        for (i in out.indices) out[i] = lumOf(argb[i])
        return out
    }

    /** Mean RGB and mean per-channel standard deviation over a rectangle (clipped). */
    fun regionStats(x0: Int, y0: Int, x1: Int, y1: Int): RegionStats {
        val ax = x0.coerceIn(0, width); val bx = x1.coerceIn(0, width)
        val ay = y0.coerceIn(0, height); val by = y1.coerceIn(0, height)
        var n = 0L
        var sr = 0L; var sg = 0L; var sb = 0L
        var qr = 0L; var qg = 0L; var qb = 0L
        for (y in ay until by) {
            var i = y * width + ax
            for (x in ax until bx) {
                val p = argb[i++]
                val r = (p shr 16) and 0xFF; val g = (p shr 8) and 0xFF; val b = p and 0xFF
                sr += r; sg += g; sb += b
                qr += r * r; qg += g * g; qb += b * b
                n++
            }
        }
        if (n == 0L) return RegionStats(0f, 0f, 0f, 0f, 0)
        val mr = sr.toDouble() / n; val mg = sg.toDouble() / n; val mb = sb.toDouble() / n
        val vr = (qr.toDouble() / n - mr * mr).coerceAtLeast(0.0)
        val vg = (qg.toDouble() / n - mg * mg).coerceAtLeast(0.0)
        val vb = (qb.toDouble() / n - mb * mb).coerceAtLeast(0.0)
        val sd = (Math.sqrt(vr) + Math.sqrt(vg) + Math.sqrt(vb)) / 3.0
        return RegionStats(mr.toFloat(), mg.toFloat(), mb.toFloat(), sd.toFloat(), n.toInt())
    }

    companion object {
        fun lumOf(p: Int): Int {
            val r = (p shr 16) and 0xFF; val g = (p shr 8) and 0xFF; val b = p and 0xFF
            return (r * 299 + g * 587 + b * 114) / 1000
        }

        fun rgbDistance(p: Int, r: Float, g: Float, b: Float): Float =
            Math.abs(((p shr 16) and 0xFF) - r) + Math.abs(((p shr 8) and 0xFF) - g) + Math.abs((p and 0xFF) - b)
    }
}

data class RegionStats(val r: Float, val g: Float, val b: Float, val sd: Float, val count: Int) {
    fun distance(o: RegionStats) = Math.abs(r - o.r) + Math.abs(g - o.g) + Math.abs(b - o.b)
    fun distance(rr: Float, gg: Float, bb: Float) = Math.abs(r - rr) + Math.abs(g - gg) + Math.abs(b - bb)
    val maxChannel: Float get() = maxOf(r, g, b)
}
