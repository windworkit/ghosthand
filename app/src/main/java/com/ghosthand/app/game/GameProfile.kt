package com.ghosthand.app.game

/**
 * Everything the agent core needs to know about one block-puzzle game. Adding a
 * game means writing a new profile (plus real-frame fixtures), not editing the
 * agent, solver or vision code.
 */
interface GameProfile {
    /** Stable id used for persisted calibration and debug bundles. */
    val id: String
    val displayName: String

    /** Android package of the game; Smart Play only acts while it is in front. */
    val packageName: String

    /**
     * Activity class names that show actual gameplay/menus. Any other activity of
     * the same package (ad SDK screens) is treated as an ad.
     */
    val gameActivities: Set<String>

    /** Board edge length in cells (square boards). */
    val boardSize: Int

    val clearRules: ClearRules

    /** How obstacle tiles (multi-cell textured tiles such as curtains) behave. */
    val obstacleRule: ObstacleRule

    /** Tray layout: tray cell pitch relative to the board pitch, and slot count. */
    val trayScale: Float
    val traySlots: Int

    /** Pieces whose cells only touch at corners (diagonals) are legal. */
    val allowsDiagonalPieces: Boolean

    /** Largest piece edge the game deals (cells). */
    val maxPieceSize: Int

    /** Prior finger-to-piece mapping; refined on device and persisted. */
    val dragPrior: DragPrior

    /** Lower-case texts that may be tapped on non-gameplay screens, most preferred first. */
    val menuTapAllowlist: List<String>

    /** Lower-case texts that must never be tapped and that veto any tap near them. */
    val menuDenylist: List<String>

    /** Highest RGB channel an empty board cell may have (empty cells are dark here). */
    val maxEmptyCellValue: Int

    /**
     * Centre colours (0xRRGGBB) of obstacle tiles. A textured cell whose centre is
     * within [obstacleColourTolerance] (sum of RGB differences) of one of them, next
     * to another such cell, is an obstacle. Empty list: fall back to seam-based
     * multi-cell tile detection.
     */
    val obstacleColours: List<Int>
    val obstacleColourTolerance: Int

    /**
     * Lower-case phrases of the game's own leave/quit confirmation dialogs. Such a dialog is
     * closed with its close icon and never confirmed, even if it shows an allowed word ("ok").
     */
    val dismissDialogPhrases: List<String> get() = emptyList()

    /** Colour (0xRRGGBB) of that dialog's close icon; null = unknown (Smart Play then stops). */
    val dialogCloseColour: Int? get() = null

    /**
     * Lower-case words that make a whole screen untouchable (no menu tap anywhere on it), e.g. a
     * revive offer whose title is an allowed word ("Continue?"). The screen is left to time out.
     */
    val menuScreenVeto: List<String> get() = emptyList()
    /**
     * Required on-screen identity markers for a successful level-completion screen. Progression
     * buttons such as CONTINUE/NEXT are unsafe unless every configured marker is visible.
     */
    val levelCompleteIndicators: List<String> get() = emptyList()
}

data class ClearRules(
    val rows: Boolean = true,
    val columns: Boolean = true,
    /** Sudoku-style boxes (Woodoku classic 9x9 uses 3x3); 0 disables. */
    val boxSize: Int = 0,
)

enum class ObstacleRule {
    /** Obstacles block placement and a line through them never completes (curtains). */
    BLOCKS_LINES,

    /** Obstacles count as filled for line completion and are not removed by it. */
    COUNTS_AS_FILLED,
}

/**
 * Held piece anchor (bbox centre x, bbox bottom y) relative to the touch-down point,
 * in board pitches: anchor = down + lift + gain * (finger - down).
 */
data class DragPrior(val liftX: Float, val liftY: Float, val gainX: Float, val gainY: Float)
