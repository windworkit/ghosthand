package com.ghosthand.app.agent

import com.ghosthand.app.vision.Frame
import com.ghosthand.app.vision.OcrWord
import kotlin.math.abs
import kotlin.math.max

/**
 * The only two things Smart Play may tap that are not a menu button:
 *  - a full-screen ad's own close control ("X", "×", "Close", "Skip") in a top corner, and
 *  - the close icon of the game's own "are you sure / return home?" dialog.
 * Nothing else on an ad is ever tapped (user rule, 2026-11-28).
 */
object CloseButtons {
    private val adCloseTexts = setOf("x", "×", "✕", "✖", "⨯", "⊗", "close", "close ad", "skip", "skip ad", "skip >", "skip>")

    /** Top band and corner width (fractions of the frame) where an ad's close control may sit. */
    const val CORNER_TOP = 0.12f
    const val CORNER_SIDE = 0.22f

    fun adClose(lines: List<OcrWord>): OcrWord? = lines.firstOrNull { w ->
        val t = w.text.lowercase().trim()
        t in adCloseTexts && w.y < CORNER_TOP && (w.x < CORNER_SIDE || w.x > 1f - CORNER_SIDE)
    }

    /**
     * The game dialog's close icon: a compact blob of [colour] on the title row, to the right
     * of [title]. Returns its centre in frame pixels, or null if there is no clear single icon.
     */
    fun dialogClose(frame: Frame, title: OcrWord, colour: Int, tolerance: Int = 30): Pair<Float, Float>? {
        val w = frame.width; val h = frame.height
        val cy = title.y * h
        val band = max(70f, title.h * h * 2.5f)
        val x0 = ((title.x + title.w / 2f) * w).toInt().coerceIn(0, w - 1)
        val y0 = (cy - band).toInt().coerceAtLeast(0)
        val y1 = (cy + band).toInt().coerceAtMost(h - 1)
        val cr = (colour shr 16) and 0xFF; val cg = (colour shr 8) and 0xFF; val cb = colour and 0xFF
        var n = 0; var sx = 0L; var sy = 0L
        var minX = w; var maxX = -1; var minY = h; var maxY = -1
        for (y in y0..y1) for (x in x0 until w) {
            val px = frame.argb[y * w + x]
            if (abs(((px shr 16) and 0xFF) - cr) > tolerance) continue
            if (abs(((px shr 8) and 0xFF) - cg) > tolerance) continue
            if (abs((px and 0xFF) - cb) > tolerance) continue
            n++; sx += x; sy += y
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
        }
        if (n < 150) return null
        val bw = maxX - minX + 1; val bh = maxY - minY + 1
        if (bw !in 25..220 || bh !in 25..220) return null
        if (bw > bh * 1.7f || bh > bw * 1.7f) return null
        return (sx.toFloat() / n) to (sy.toFloat() / n)
    }
}
