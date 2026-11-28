package com.ghosthand.app.agent

import com.ghosthand.app.game.DragPrior
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Finger -> held-piece mapping, in board pitches, relative to the touch-down point:
 *   anchor x (piece bbox centre) = down.x + liftX + gainX * (finger.x - down.x)
 *   anchor y (piece bbox bottom) = down.y + liftY + gainY * (finger.y - down.y)
 * Woodoku Blast moves the piece ~1.43x faster than the finger and lifts it so
 * its bottom edge sits ~0.9 cells above the touch. Clean held-piece
 * measurements refine it; it is persisted per (game, display size).
 */
class DragModel(private val prior: DragPrior, samples: List<FloatArray> = emptyList()) {
    private val samples = ArrayList<FloatArray>(samples)
    var liftX = prior.liftX; private set
    var liftY = prior.liftY; private set
    var gainX = prior.gainX; private set
    var gainY = prior.gainY; private set
    val sampleCount get() = samples.size

    init { fit() }

    fun predict(downX: Float, downY: Float, fingerX: Float, fingerY: Float, pitch: Float): Pair<Float, Float> =
        (downX + (liftX + gainX * (fingerX - downX) / pitch) * pitch) to
            (downY + (liftY + gainY * (fingerY - downY) / pitch) * pitch)

    fun fingerFor(downX: Float, downY: Float, targetX: Float, targetY: Float, pitch: Float): Pair<Float, Float> =
        (downX + ((targetX - downX) / pitch - liftX) / gainX * pitch) to
            (downY + ((targetY - downY) / pitch - liftY) / gainY * pitch)

    /** Adds a clean measurement: finger position and observed anchor, in pixels. */
    fun add(downX: Float, downY: Float, fingerX: Float, fingerY: Float, anchorX: Float, anchorY: Float, pitch: Float) {
        samples.add(floatArrayOf(
            (fingerX - downX) / pitch, (fingerY - downY) / pitch,
            (anchorX - downX) / pitch, (anchorY - downY) / pitch,
        ))
        while (samples.size > MAX_SAMPLES) samples.removeAt(0)
        fit()
    }

    /** A drop landed (dCols, dRows) cells past its target: the real lift is that much larger. */
    fun nudge(dCols: Float, dRows: Float) {
        liftX += dCols; liftY += dRows
        // keep subsequent fits consistent with the correction
        for (s in samples) { s[2] += dCols; s[3] += dRows }
    }

    private fun fit() {
        liftX = prior.liftX; liftY = prior.liftY; gainX = prior.gainX; gainY = prior.gainY
        if (samples.isEmpty()) return
        for (ax in 0..1) {
            val f = samples.map { it[ax] }
            val h = samples.map { it[2 + ax] }
            val spread = f.max() - f.min()
            var fitted = false
            if (samples.size >= 6 && spread > 2f) {
                val n = f.size
                val mf = f.average(); val mh = h.average()
                var sxy = 0.0; var sxx = 0.0
                for (i in 0 until n) { sxy += (f[i] - mf) * (h[i] - mh); sxx += (f[i] - mf) * (f[i] - mf) }
                if (sxx > 1e-6) {
                    val gn = sxy / sxx
                    if (gn in 1.0..2.2) {
                        val a = mh - gn * mf
                        if (ax == 0) { liftX = a.toFloat(); gainX = gn.toFloat() } else { liftY = a.toFloat(); gainY = gn.toFloat() }
                        fitted = true
                    }
                }
            }
            if (!fitted) {
                val g = if (ax == 0) gainX else gainY
                val med = h.indices.map { h[it] - g * f[it] }.sorted().let { it[it.size / 2] }
                if (ax == 0) liftX = med else liftY = med
            }
        }
    }

    fun toJson(): String = Json.encodeToString(Stored.serializer(), Stored(samples.map { it.toList() }))

    @Serializable
    private data class Stored(val samples: List<List<Float>>)

    companion object {
        const val MAX_SAMPLES = 80

        fun fromJson(prior: DragPrior, json: String?): DragModel {
            if (json.isNullOrBlank()) return DragModel(prior)
            return runCatching {
                val s = Json.decodeFromString(Stored.serializer(), json)
                DragModel(prior, s.samples.filter { it.size == 4 }.map { it.toFloatArray() })
            }.getOrElse { DragModel(prior) }
        }
    }
}
