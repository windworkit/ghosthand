package com.ghosthand.app.game

/**
 * Woodoku Blast (Tripledot) as observed on a Galaxy Z Fold 7, see
 * docs/WOODOKU_BLAST_FACTS.md for the frames each number comes from.
 */
object WoodokuBlastProfile : GameProfile {
    override val id = "woodoku_blast"
    override val displayName = "Woodoku Blast"
    override val packageName = "com.tripledot.blockbash"
    override val gameActivities = setOf("com.unity3d.player.UnityPlayerActivity")

    // 8x8 on every level seen so far; no 3x3 boxes exist on an 8x8 board.
    override val boardSize = 8
    override val clearRules = ClearRules(rows = true, columns = true, boxSize = 0)

    // Curtain tiles (2x2, counter on top) cover cells; a full row/column that
    // crosses a curtain does not clear (observed: column 5 stayed full).
    override val obstacleRule = ObstacleRule.BLOCKS_LINES

    // Tray cells are 51.3 px when board cells are 127.9 px on the cover display.
    override val trayScale = 0.401f
    override val traySlots = 3
    override val allowsDiagonalPieces = true
    override val maxPieceSize = 5

    // Fit over 36 clean held-piece samples on the cover display (residual sd
    // 0.09 / 0.15 cells). The agent keeps refining it per display size.
    override val dragPrior = DragPrior(liftX = 0.02f, liftY = -0.92f, gainX = 1.425f, gainY = 1.449f)

    override val menuTapAllowlist = listOf(
        "retry", "play level", "play", "continue", "next", "tap to continue", "start", "ok", "got it",
    )

    override val menuDenylist = listOf(
        "show solution", "watch", "video", "revive", "buy", "purchase", "shop", "store", "install",
        "get", "free", "remove ads", "no ads", "offer", "deal", "coins", "$", "€", "£", "subscribe",
        "trial", "vip", "premium", "rate", "review", "download",
    )

    override val maxEmptyCellValue = 150

    // Curtain cells (centre 50%): number-plate half ~(106,70,153), fabric half
    // ~(85,50,175), measured on 6 fixtures; butterfly/apple blocks are >150 away.
    override val obstacleColours = listOf(0x6A4699, 0x5532AF)
    override val obstacleColourTolerance = 35

    // Back during a level opens "ARE YOU SURE? / Return home? [OK]" with a light-blue X
    // (111,206,255) at the right of the title (fixture cover_return_home_dialog).
    override val dismissDialogPhrases = listOf("return home", "are you sure", "quit", "give up", "exit level")
    override val dialogCloseColour = 0x6FCEFF

    // "Continue? [countdown] REVIVE" (live run 10): the title is an allowed word, so the whole
    // screen is vetoed; it times out to "So Close! / RETRY".
    override val menuScreenVeto = listOf("revive", "second chance", "extra moves", "keep playing")
    // The level-complete fixture shows the Woodoku Blast mark, progress display and CONTINUE.
    // Both logo words must be present before the generic progression button can be tapped.
    override val levelCompleteIndicators = listOf("woodoku", "blast")
}

object GameRegistry {
    val profiles: List<GameProfile> = listOf(WoodokuBlastProfile)
    val default: GameProfile get() = WoodokuBlastProfile
    fun forPackage(pkg: String?): GameProfile? = profiles.firstOrNull { it.packageName == pkg }
}
