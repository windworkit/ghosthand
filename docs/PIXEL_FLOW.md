# Pixel Flow! Smart Play

Plays Loom Games' `com.loomgames.pixelflow`. Build with `-PpixelFlowTest=true` (CI does this on `feature/pixel-flow`); it installs beside the main app as **GhostHand Pixel Flow**.

## Start

Install, enable the **GhostHand Pixel Flow** accessibility service, tap **Smart Play**, share the entire screen. Keep the Fold closed and in portrait.

## How it works

- `PixelFlowReader`: the five waiting slots are the ruler; every other position is a multiple of their spacing. It finds the cube lattice from its dark seams, then colours, pigs, bars between linked pigs and "?" pigs. Constants were measured from public screenshots of two screen shapes, not from the Fold.
- `PixelFlowSolver`: pigs run counter-clockwise from the bottom left and hit the outermost cube of their colour once per lane. Beam search over launch orders, shortest belt time first. Every pig on the belt keeps a free slot reserved; this is relaxed only when no other full solution exists.
- `PixelFlowBrain`: replaces the model with what the screen shows on every frame, learns lap time, and remembers queues so a retry knows the hidden pigs (until Smart Play stops).
- `PixelFlowPlayer`: launches, result screens and ads. It never spends coins, buys, uses boosters or picks a reward that needs an ad.
- Belt: `PixelFlowReader.readBelt` finds the pigs riding the belt in every capture. Their positions correct the model, time the belt and reveal launches whose tap seemed to fail.
- Usual limit: pigs on the belt + parked + about to launch stay within the five slots, using the highest count of the last 0.9 s from sight, model and the game's counter. A doubtful tap counts as launched.
- Juggling: when that rule leaves nothing to do, up to seven pigs may be out if a trial run of two laps shows a clear gain. A waiting pig is sent round again 2.2 s before one that lands would find no slot (`over`, `makeRoom`).
- Chains: bars are followed to pigs any number of rows back (`linkDeep`). A front pig whose partner is not at the front is "tied" and never sent. A pig that only wobbles when tapped is left alone after the second time until another column moves on.
- The layout is measured anew on every picture until a level starts: a board that is still fading in measures 1 % too narrow, which cuts off columns.
- Hard levels have purple buttons, super hard ones red; a covered board is told by the brightness of the pause button, not its colour.
- A page, dialog or offer goes by its red X (`PixelFlowPanel.close`), never by OK. Lessons outside the board are told by one lit thing and a white arrow (`spotlight`).
- An attempt is only given up after 20 s without any safe move, and after sending waiting pigs round twice more.
- Planning runs beside the player (`PixelFlowThinker`), so watching and launching never wait for it. A plan overtaken by a launch is thrown away.
- With the slots nearly full and no safe move that clears anything, a longer search also allows launches that need no slot because the pig runs dry on its lap.
- Hard tests (`PixelFlowBrainTest.hard*`) bury the useful colours and keep only levels proven winnable, so every loss is a mistake. `PF_HARD=1` plays all 72.
- The Pixel Flow build is not debuggable: Android runs debuggable apps without compiled code.
- Losses: `Downloads/GhostHand-PixelFlow-loss.zip` is written only when a level ends with cubes left.
- Report: `Downloads/GhostHand-PixelFlow-report.zip` on the phone holds the decision log and the last 60 captures. It stays on the phone unless the user sends it.
- End-to-end tests (`PixelFlowEndToEndTest`) draw a moving game and play it from pixels only. The belt is one fixed loop around the whole board area, however small the picture is.
- `PF_TRACE=<seed>` prints one drawn game launch by launch; `PF_TUNE=1` compares planner weights.
- Ads: the ad's own small corner close control is tapped as soon as two captures agree on it; until then, Back every 2.5 s, but never while a board is in sight. Without an X, the ">>" button in a top corner is pressed (`SkipIconFinder`); a button with the word Skip is not. An ad without any X for 90 seconds is left by starting the game afresh (`Act.Restart`), and so is a page of the game that answers to nothing, such as the lesson of the season pass, whose last step opens a purchase.
- Android sends a picture only when the screen changes. A still page or ad is looked at again every 250 ms (`AgentBus.repeat`).

## Verified, and not

Played on the real game (0.41.0) in the emulator `fold16`: levels 1 to 29 so far, including hard and super hard ones, the offer page, the gift lesson and the daily rewards. The planner and reader tests that need real screens take them from `PF_REAL`, `PF_SCREENS` and `PF_PIECES`; no pictures of the game are kept in the project.

Not seen yet: a real ad, no lives left, and the later pieces (keys, gates, pipes, ice, snakes and so on), which are built from public footage. A level that is stuck is deliberately ended and retried: at most three times, or six when each try showed pigs not seen before. This costs lives.

Unfamiliar screens are saved on the phone in `Android/data/com.ghosthand.app.pixelflow/files/pixelflow` (last 40).
`PF_FRAMES=<dir of .raw frames>` with `PixelFlowFrameDump` prints what the reader sees.
