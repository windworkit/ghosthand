package com.ghosthand.app.agent

import com.ghosthand.app.game.GameProfile
import com.ghosthand.app.vision.BoardGeometry
import com.ghosthand.app.vision.BoardLocator
import com.ghosthand.app.vision.Frame
import com.ghosthand.app.vision.OcrWord
import com.ghosthand.app.vision.PixelRect
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Woodoku Blast's completion progress graphic resembles a playable 8x8 board. This classifier
 * uses miniature-board layout, the visible BLAST identity mark, the large green Continue CTA
 * pixels, and an OCR CONTINUE label inside the button. It never needs tray recognition.
 */
object LevelCompleteDetector {
    data class Target(val bounds: PixelRect) {
        val centerX: Float get() = (bounds.left + bounds.right) / 2f
        val centerY: Float get() = (bounds.top + bounds.bottom) / 2f
        fun signature(width: Int, height: Int): String =
            "${(bounds.left * 1000f / width).roundToInt()}:${(bounds.top * 1000f / height).roundToInt()}:" +
                "${(bounds.right * 1000f / width).roundToInt()}:${(bounds.bottom * 1000f / height).roundToInt()}"
        fun sameButton(other: Target, width: Int, height: Int): Boolean {
            val dx = (width * 0.02f).roundToInt()
            val dy = (height * 0.02f).roundToInt()
            return abs(bounds.left - other.bounds.left) <= dx &&
                abs(bounds.right - other.bounds.right) <= dx &&
                abs(bounds.top - other.bounds.top) <= dy &&
                abs(bounds.bottom - other.bounds.bottom) <= dy
        }
    }

    sealed class Assessment {
        data class Ready(val target: Target) : Assessment()
        data class Blocked(val reason: String) : Assessment()
        object NotCompletion : Assessment()
    }

    fun assess(
        frame: Frame,
        geometry: BoardGeometry?,
        lines: List<OcrWord>,
        profile: GameProfile,
        excludedRect: PixelRect? = null,
    ): Assessment {
        if (geometry == null || !isMiniatureProgressBoard(frame, geometry, profile.boardSize)) {
            return Assessment.NotCompletion
        }
        val joined = lines.joinToString(" ") { it.text.trim().lowercase() }
        if (!profile.levelCompleteIndicators.all { MenuPolicy.containsWord(joined, it) }) {
            return Assessment.NotCompletion
        }
        if (MenuPolicy.hasProfileScreenVeto(lines, profile) ||
            profile.menuDenylist.any { MenuPolicy.containsWord(joined, it) } ||
            AD_OR_MONETARY_VETO.any { MenuPolicy.containsWord(joined, it) }
        ) {
            return Assessment.Blocked("revive, advertisement, store, or purchase language is visible")
        }
        val button = findGreenContinueButton(frame)
            ?: return Assessment.Blocked("green Continue button is missing or obstructed")
        if (excludedRect != null && intersects(button, excludedRect)) {
            return Assessment.Blocked("GhostHand's floating control obstructs the Continue button")
        }
        val labels = lines.filter { line ->
            MenuPolicy.containsWord(line.text.lowercase().trim(), "continue") &&
                line.x * frame.width in button.left.toFloat()..button.right.toFloat() &&
                line.y * frame.height in button.top.toFloat()..button.bottom.toFloat()
        }
        if (labels.size != 1) {
            return Assessment.Blocked("CONTINUE is missing, ambiguous, or not inside the green button")
        }
        return Assessment.Ready(Target(button))
    }

    /**
     * Resolve a miniature progress graphic safely. Missing OCR or missing identity text is
     * Blocked, not NotCompletion: this image must never fall through into gameplay analysis.
     */
    fun assessMiniatureProgressGraphic(
        frame: Frame,
        geometry: BoardGeometry,
        lines: List<OcrWord>?,
        profile: GameProfile,
        excludedRect: PixelRect? = null,
    ): Assessment {
        if (!isMiniatureProgressBoard(frame, geometry, profile.boardSize)) return Assessment.NotCompletion
        if (lines == null) return Assessment.Blocked("OCR is unavailable; completion identity cannot be confirmed")
        return when (val result = assess(frame, geometry, lines, profile, excludedRect)) {
            Assessment.NotCompletion -> Assessment.Blocked("miniature progress graphic detected but completion identity is not confirmed")
            else -> result
        }
    }

    /**
     * Completion-screen fallback for the animated galaxy progress board. Its artwork can cover
     * the lower horizontal frame edge, which makes the general gameplay BoardLocator reject the
     * square entirely. The two long side rails plus the top edge still give a reliable square:
     * require all three edges, a centred miniature-board footprint, and the normal CTA/OCR gates
     * in [assess] before any tap is authorised.
     */
    fun locateMiniatureProgressBoard(frame: Frame, boardSize: Int): BoardGeometry? {
        val w = frame.width
        val h = frame.height
        if (w <= 0 || h <= 0 || boardSize <= 0) return null

        // This is deliberately a completion-only fallback: avoid the edge scan entirely on
        // gameplay frames and ordinary menus that do not contain the large green Continue CTA.
        if (findGreenContinueButton(frame) == null) return null

        val lum = frame.lumPlane()
        val verticalRuns = BoardLocator.verticalEdgeRuns(lum, w, h)
        val horizontalRuns = BoardLocator.horizontalEdgeRuns(lum, w, h)
        val leftStart = (w * 0.10f).roundToInt().coerceIn(1, w - 2)
        val leftEnd = (w * 0.35f).roundToInt().coerceIn(leftStart + 1, w - 1)
        val rightStart = (w * 0.65f).roundToInt().coerceIn(1, w - 2)
        val rightEnd = (w * 0.90f).roundToInt().coerceIn(rightStart + 1, w - 1)
        val topStart = (h * 0.28f).roundToInt().coerceIn(1, h - 3)
        val topEnd = (h * 0.44f).roundToInt().coerceIn(topStart + 1, h - 2)
        val minRun = (w * 0.48f * 0.62f).roundToInt()
        val leftCandidates = (leftStart until leftEnd).filter { verticalRuns[it - 1] >= minRun }
        val rightCandidates = (rightStart until rightEnd).filter { verticalRuns[it - 1] >= minRun }
        val topCandidates = (topStart until topEnd).filter { horizontalRuns[it] >= minRun }

        var best: BoardGeometry? = null
        var bestScore = 0f
        for (left in leftCandidates) {
            val leftRun = verticalRuns[left - 1]
            for (right in rightCandidates) {
                val side = right - left
                val widthRatio = side.toFloat() / w
                val centreX = (left + right) / 2f / w
                if (widthRatio !in 0.48f..0.76f || centreX !in 0.42f..0.58f) continue
                if (leftRun < side * 0.62f || verticalRuns[right - 1] < side * 0.62f) continue
                if (side.toFloat() / h !in 0.20f..0.35f) continue

                for (edgeY in topCandidates) {
                    val top = edgeY + 1
                    val actualBottom = top + side
                    if (actualBottom >= h ||
                        actualBottom.toFloat() / h !in 0.50f..0.69f ||
                        horizontalRuns[edgeY] < side * 0.62f
                    ) continue

                    // Verify the top edge spans this candidate board, not some unrelated full-width UI.
                    var topSupport = 0
                    for (x in left until right) {
                        if (kotlin.math.abs(lum[(edgeY + 2) * w + x] - lum[edgeY * w + x]) > EDGE_THRESHOLD) {
                            topSupport++
                        }
                    }
                    if (topSupport < side * 0.62f) continue

                    // Side rails must actually run through the predicted square, including the
                    // lower region where the horizontal border may be obscured by the galaxy art.
                    var leftSupport = 0
                    var rightSupport = 0
                    for (y in top until actualBottom) {
                        if (kotlin.math.abs(lum[y * w + left + 1] - lum[y * w + left - 1]) > EDGE_THRESHOLD) leftSupport++
                        if (kotlin.math.abs(lum[y * w + right + 1] - lum[y * w + right - 1]) > EDGE_THRESHOLD) rightSupport++
                    }
                    if (leftSupport < side * 0.62f || rightSupport < side * 0.62f) continue

                    val score = minOf(topSupport, leftSupport, rightSupport).toFloat() / side
                    if (score <= bestScore) continue
                    val pitch = side.toFloat() / boardSize
                    bestScore = score
                    best = BoardGeometry(
                        x0 = left.toFloat(),
                        y0 = top.toFloat(),
                        pitch = pitch,
                        n = boardSize,
                        frameLeft = left,
                        frameTop = top,
                        frameRight = right,
                        frameBottom = actualBottom,
                        score = score,
                    )
                }
            }
        }
        return best
    }

    fun isMiniatureProgressBoard(frame: Frame, geometry: BoardGeometry, boardSize: Int): Boolean {
        if (geometry.n != boardSize || frame.width <= 0 || frame.height <= 0) return false
        val width = boardSize * geometry.pitch / frame.width
        val height = boardSize * geometry.pitch / frame.height
        val centreX = (geometry.x0 + geometry.right) / 2f / frame.width
        val top = geometry.y0 / frame.height
        val bottom = geometry.bottom / frame.height
        val pitchHeight = geometry.pitch / frame.height
        return width in 0.48f..0.76f &&
            height in 0.20f..0.35f &&
            centreX in 0.42f..0.58f &&
            top in 0.28f..0.44f &&
            bottom in 0.50f..0.69f &&
            pitchHeight in 0.020f..0.045f
    }

    /** Return the unique large lower-middle green button in captured-frame pixels. */
    private fun findGreenContinueButton(frame: Frame): PixelRect? {
        val w = frame.width
        val h = frame.height
        val x0 = (w * 0.08f).roundToInt().coerceIn(0, w)
        val x1 = (w * 0.92f).roundToInt().coerceIn(0, w)
        val y0 = (h * 0.68f).roundToInt().coerceIn(0, h)
        val y1 = (h * 0.87f).roundToInt().coerceIn(0, h)
        if (x1 <= x0 || y1 <= y0) return null
        val rowThreshold = (w * 0.32f).roundToInt()
        val activeRows = BooleanArray(y1 - y0) { offset ->
            var count = 0
            val row = (y0 + offset) * w
            for (x in x0 until x1) if (isButtonGreen(frame.argb[row + x])) count++
            count >= rowThreshold
        }
        val runs = mutableListOf<IntRange>()
        var start = -1
        var last = -1
        for (offset in activeRows.indices) {
            if (activeRows[offset]) {
                if (start < 0) start = y0 + offset
                last = y0 + offset
            } else if (start >= 0 && y0 + offset - last > 3) {
                runs += start..last
                start = -1
            }
        }
        if (start >= 0) runs += start..last

        val candidates = runs.mapNotNull { run ->
            val top = run.first
            val bottom = run.last + 1
            val boxHeight = bottom - top
            if (boxHeight < h * 0.035f || boxHeight > h * 0.11f) return@mapNotNull null
            val minColumnHits = maxOf(2, (boxHeight * 0.25f).roundToInt())
            var left = -1
            var right = -1
            var greenPixels = 0
            for (x in x0 until x1) {
                var hits = 0
                for (y in top until bottom) if (isButtonGreen(frame.argb[y * w + x])) {
                    hits++
                    greenPixels++
                }
                if (hits >= minColumnHits) {
                    if (left < 0) left = x
                    right = x + 1
                }
            }
            if (left < 0 || right <= left) return@mapNotNull null
            val boxWidth = right - left
            val widthRatio = boxWidth.toFloat() / w
            val heightRatio = boxHeight.toFloat() / h
            val centreX = (left + right) / 2f / w
            val centreY = (top + bottom) / 2f / h
            val aspect = boxWidth.toFloat() / boxHeight
            val fill = greenPixels.toFloat() / (boxWidth * boxHeight)
            if (widthRatio !in 0.45f..0.76f ||
                heightRatio !in 0.035f..0.11f ||
                centreX !in 0.42f..0.58f ||
                centreY !in 0.70f..0.85f ||
                aspect !in 2.5f..10f ||
                fill < 0.25f
            ) return@mapNotNull null
            PixelRect(left, top, right, bottom)
        }
        return candidates.singleOrNull()
    }

    private fun isButtonGreen(pixel: Int): Boolean {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return g >= 100 && g - r >= 10 && g - b >= 25
    }

    private fun intersects(a: PixelRect, b: PixelRect): Boolean =
        a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top

    private const val EDGE_THRESHOLD = 12

    private val AD_OR_MONETARY_VETO = listOf(
        "install", "open store", "open app", "watch video", "watch a video", "video",
        "download", "google play", "app store", "sponsored", "buy now", "purchase",
        "subscribe", "get it", "get it on", "play now",
    )
}
