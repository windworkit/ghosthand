package com.ghosthand.app.vision

import com.ghosthand.app.game.GameProfile
import kotlin.math.abs

data class PixelRect(val left: Int, val top: Int, val right: Int, val bottom: Int)

class FrameAnalysis(
    val width: Int,
    val height: Int,
    val geometry: BoardGeometry?,
    val board: BoardRead?,
    val tray: TrayRead?,
    /** Null when this frame is a readable gameplay frame; otherwise why not. */
    val problem: String?,
) {
    val isGameplay get() = problem == null
    val pieces: List<TrayPiece> get() = tray?.pieces ?: emptyList()

    /** Board + tray signature used to decide that the screen has settled. */
    fun signature(): String = (board?.asText() ?: "-") + "|" + pieces.joinToString(";") { "${it.slot}:${it.shapeKey}" }
}

/**
 * Board/tray reading for one profile, with geometry cached per frame size and
 * re-validated on every frame (fold/unfold changes the frame size and forces a
 * fresh search).
 */
class GameFrameAnalyzer(val profile: GameProfile) {
    private var cached: BoardGeometry? = null
    private var cachedW = 0
    private var cachedH = 0
    var emptyHint: EmptyColour? = null
        private set

    val geometry: BoardGeometry? get() = cached

    fun reset() {
        cached = null; cachedW = 0; cachedH = 0; emptyHint = null
    }

    fun analyze(frame: Frame, exclude: PixelRect? = null): FrameAnalysis {
        val lum = frame.lumPlane()
        var g = cached
        if (g != null && (cachedW != frame.width || cachedH != frame.height || !BoardLocator.stillMatches(frame, g, lum))) {
            g = null
        }
        if (g == null) {
            g = BoardLocator.locate(frame, profile.boardSize, lum)
                ?: return FrameAnalysis(frame.width, frame.height, null, null, null, "no board found")
            if (cached == null || abs(cached!!.pitch - g.pitch) > 1f || abs(cached!!.x0 - g.x0) > 2f || abs(cached!!.y0 - g.y0) > 2f) {
                emptyHint = null
            }
            cached = g; cachedW = frame.width; cachedH = frame.height
        }
        val board = BoardCellReader.read(
            frame, g, profile.maxEmptyCellValue, emptyHint, lum,
            profile.obstacleColours, profile.obstacleColourTolerance,
        )
        if (emptyHint == null && board.emptySupport >= 8 && board.empty != null) emptyHint = board.empty
        val tray = TrayReader.read(frame, g, profile.trayScale, profile.traySlots, profile.maxPieceSize, profile.allowsDiagonalPieces)
        val problem = when {
            board.empty == null -> "no empty cells recognised"
            tray.pieces.isEmpty() -> "no tray pieces"
            tray.pieces.size > profile.traySlots -> "too many tray pieces (${tray.pieces.size})"
            tray.pieces.any { !it.crisp } -> "tray piece unclear"
            exclude != null && overlaps(exclude, g) -> "control pill covers the board"
            else -> null
        }
        return FrameAnalysis(frame.width, frame.height, g, board, tray, problem)
    }

    private fun overlaps(r: PixelRect, g: BoardGeometry): Boolean =
        r.right > g.x0 && r.left < g.right && r.bottom > g.y0 && r.top < g.bottom + g.pitch * 3.5f
}

/** Finds the floating piece while the finger is down. */
object HeldPieceLocator {
    data class Result(val cx: Float, val cy: Float, val count: Int)

    /**
     * Pixels that changed since [before] and match the piece colour, inside
     * [window] and above [limitY]. The window keeps banner ads (which animate and
     * can share the piece colour) out of the measurement.
     */
    fun locate(before: Frame, now: Frame, colour: Int, window: PixelRect, limitY: Int): Result? {
        if (before.width != now.width || before.height != now.height) return null
        val w = now.width
        val pr = (colour shr 16) and 0xFF; val pg = (colour shr 8) and 0xFF; val pb = colour and 0xFF
        val x0 = window.left.coerceIn(0, w); val x1 = window.right.coerceIn(0, w)
        val y0 = window.top.coerceIn(0, now.height); val y1 = minOf(window.bottom, limitY).coerceIn(0, now.height)
        var sx = 0L; var sy = 0L; var n = 0
        for (y in y0 until y1) {
            var i = y * w + x0
            for (x in x0 until x1) {
                val a = before.argb[i]; val b = now.argb[i]
                val d = abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) +
                    abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) + abs((a and 0xFF) - (b and 0xFF))
                if (d > 60) {
                    val c = abs(((b shr 16) and 0xFF) - pr) + abs(((b shr 8) and 0xFF) - pg) + abs((b and 0xFF) - pb)
                    if (c < 110) { sx += x; sy += y; n++ }
                }
                i++
            }
        }
        if (n < 300) return null
        return Result(sx.toFloat() / n, sy.toFloat() / n, n)
    }
}
