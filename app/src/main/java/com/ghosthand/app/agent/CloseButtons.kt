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
    private val adCloseTexts = setOf(
        "x", "×", "✕", "✖", "⨯", "⊗", "close", "close ad", "close advertisement",
        "dismiss", "skip", "skip ad", "skip >", "skip>"
    )

    data class AdCloseHit(val x: Float, val y: Float, val evidence: String)

    /** Top band and corner width (fractions of the frame) where an ad's close control may sit. */
    const val CORNER_TOP = 0.12f
    const val CORNER_SIDE = 0.22f

    fun adClose(lines: List<OcrWord>): OcrWord? = lines.filter { w ->
        val t = w.text.lowercase().trim()
        val inVerticalCorner = w.y < CORNER_TOP || w.y > 1f - CORNER_TOP
        // A large X/Close word in a corner may be ad artwork or branding, not a control.
        val compact = w.w in 0.004f..0.16f && w.h in 0.004f..0.06f
        t in adCloseTexts && compact && inVerticalCorner &&
            (w.x < CORNER_SIDE || w.x > 1f - CORNER_SIDE)
    }.singleOrNull()

    /**
     * Accept only one enabled, clickable, explicitly-labelled close control in a top corner.
     * Coordinates are converted from accessibility screen bounds into captured-frame pixels.
     */
    fun adCloseControl(
        candidates: List<AccessibilityControlCandidate>,
        frameWidth: Int,
        frameHeight: Int,
    ): AdCloseHit? {
        if (frameWidth <= 0 || frameHeight <= 0) return null
        val hits = candidates.mapNotNull { c ->
            if (!c.clickable || !c.enabled || c.screenWidth <= 0 || c.screenHeight <= 0) return@mapNotNull null
            val label = c.label.trim().lowercase().replace(Regex("\\s+"), " ")
            if (label !in adCloseTexts) return@mapNotNull null
            if (c.right <= c.left || c.bottom <= c.top) return@mapNotNull null
            val nw = (c.right - c.left).toFloat() / c.screenWidth
            val nh = (c.bottom - c.top).toFloat() / c.screenHeight
            if (nw > 0.22f || nh > 0.10f) return@mapNotNull null
            val nx = (c.left + c.right) / 2f / c.screenWidth
            val ny = (c.top + c.bottom) / 2f / c.screenHeight
            val inVerticalCorner = ny < CORNER_TOP || ny > 1f - CORNER_TOP
            if (!inVerticalCorner || !(nx < CORNER_SIDE || nx > 1f - CORNER_SIDE)) return@mapNotNull null
            AdCloseHit(nx * frameWidth, ny * frameHeight, "accessibility '$label'")
        }
        return hits.singleOrNull()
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
