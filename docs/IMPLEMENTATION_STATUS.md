# GhostHand implementation status

Branch `claude/woodoku-oneshot` (also fast-forwarded onto `claude/woodoku-polish` so CI signs with the
stable key). Last updated 2026-11-28.

## Verified on the device (Galaxy Z Fold 7, cover display, Woodoku Blast 1.33.01)

**Live Smart Play run 8 (GhostHand versionCode 258):** 51–53 consecutive placements in about 2.5 minutes on
levels 117–118, with no human input after the start: 0 rejected drops, 0 misplaced, 0 failures, and 20
line-clearing moves. The run then reached a *playable ad* ("Drag to move" mini-game, "Open Store") that
Back does not close and that shows no corner close text, so by design it stops there with the reason
shown instead of touching the ad. At the 44-placement mark the verdicts were: 36 exact; 8 "surprise" (the piece
left the tray and its cells were filled, and the rest of the board changed because of apple/star physics);
1 unverified (level transition). Drops: 13 on the calibrated drag model, 7 on the game's line-highlight
preview, 1 snap, 1 prior.

How we got there (each run's stop reason was shown on the pill, and each one became a fix plus a test):

| Run | Build | Placed | Stopped because | Fix |
|---|---|---|---|---|
| 1 | 245 | 0 | Woodoku not detected after returning from Recents | also poll the focused window |
| 2 | 245 | 19 | ad inside the game window, then level-117 tray "unclear", then Back opened "Return home?" | ring sampling, dim/dialog detection, dialog X, no Back on board, ad close-X (user approved) |
| 3 | 248 | 0 | mixed star/crate piece read as 53% | (superseded) |
| 4 | 250 | 5 | row-highlight tint polluted the centroid, so the piece was pushed off the edge | drop on highlight, ignore truncated reads |
| 5 | 252 | 7 | partial colour reads latched onto board blocks | steer on clean reads only |
| 6 | 254 | 2 | on-device learning had drifted liftX by +1 cell | freeze the model at the calibrated prior |
| 7 | 256 | 26 | bottom-row correction pushed the piece off the board | wider window, release at the last verified spot, open-loop retry |
| 8 | 258 | **53** | an ad's grid read as an unreadable board (stopped by design, never tapped) | user chose: close ads via their close icon |
| 9 | 258 | 17 | splash after a long video ad hit the unreadable-board timer early; 2 "held piece not visible" | board timer counts from the board; held-missing drops on the prior; corner close-icon detector (build 261) |

Also verified on the device:
- The app's vision on the phone (debug `ANALYZE` broadcast) matches all 13 hand-checked gameplay fixtures
  (`tools/woodoku_ref/check_fixtures_on_device.py`).
- GhostHand's accessibility held-stroke drags, open-loop on the profile prior: 16 of 18 landed on level 118
  (`a11y_drag_test.py`). Planning for that test ran on the PC.
- Game over → RETRY, two in-game video ads (closed by Back), level transitions.
- CI APKs update the installed app in place (stable signing key, see below).

## Not verified / not done

- **Inner (unfolded) display:** dropped at the user's request (cover screen only). The code resizes on
  fold and keeps per-display drag models, but nothing was tested unfolded.
- **Ad close tap:** implemented (build 261) but not yet seen live. After Back has failed for 20 s it taps
  either a close control with text ("X", "Close", "Skip") in a top corner, or a close icon found by
  `CloseIconFinder` (one bare or circled ✕ in a top corner, seen twice at the same spot). If the tap opens
  another app, it presses Back and never taps that ad again. Tests cover drawn icons and look-alikes, and
  it finds nothing on 28 real frames, 4 of them in-game ads. The real ads captured so far showed no close
  icon (timed video, or a playable ad before its timer ran out).
- **"Return home?" X tap:** the detector is tested on a real frame, but the agent has not hit the dialog
  live since the fix.
- **Playable ads** that draw grids are now treated as ads once ad words are seen for 8 s. Their close
  icon hasn't been observed yet; frames are recorded every 10 s while waiting, to collect ground truth.
- **Long sessions:** a single run of 51. Not yet seen: curtains (BLOCKS_LINES) across many levels,
  balloon/other new mechanics, or a level-complete reward screen with a "Continue"-style button.
- **On-device drag learning** (`LEARN_DRAG_MODEL`) is off. It made aim worse in runs 4–6. The prior holds
  about 0.1/0.15 cells on the cover display. Re-enabling it needs outlier rejection and no samples from
  line-completing moves.
- Other games: only the `GameProfile` seam exists (`WoodokuBlastProfile`). No second profile yet.

## Pipeline (current)

- `vision/`: `Frame` (pure ARGB, testable), `BoardLocator`, `BoardCellReader`, `TrayReader` (centre or
  bevel-ring sampling), `GameFrameAnalyzer` (adds "screen dimmed by a dialog"), `HeldPieceLocator`
  (centroid plus `lineHighlight`).
- `solver/MoveSolver.kt`: bitmask search, row/col/box clears, obstacle rules.
- `agent/SmartPlayAgent.kt`:
  - Foreground gate (window events plus focused-window poll).
  - Closed-loop aim on clean reads only, otherwise the calibrated prior. Line highlight releases at once.
  - Drop verification tolerates apple gravity and tray refills.
  - Non-gameplay handling:
    - Never Back while a board is visible.
    - The game's quit dialog is closed with its X, never OK.
    - Ads: Back, then only the ad's corner close control.
    - Menus: OCR allow/deny lists, ignoring the banner strip and GhostHand's own pill.
  - Hard stop after 5 consecutive failures or an unhandleable screen, with the reason shown on the pill.
- `agent/CloseButtons.kt`, `agent/MenuPolicy.kt`, `agent/DragModel.kt`.
- Debug: `DebugRecorder` (PNG/JSON/overlay per decision), `src/debug/.../DebugCommandReceiver.kt`
  (`ANALYZE`/`DRAG`/`TAP`/`FG`/`BUNDLE`; broadcasts need `-f 32` right after an install), logcat tag
  `GhostHandAgent`.

## Tests

68 JVM tests (`gradlew testDebugUnitTest`, all passing) on 24 real Fold screencaps, including level 117
TNT/star/crate boards, the return-home dialog, an in-game interstitial, and right-edge
highlight/pushed-off held frames. Agent safety tests run with fake ports: dialog closed via X and never OK,
no Back on an unreadable board, ads never tapped except a corner close. Synthetic tests are not evidence
of on-device behaviour; the device evidence is the section above.

## CI signing

AGP had been ignoring the cached `~/.android/debug.keystore`. Every CI APK got a fresh key, so no CI build
could update the previous one. The workflow now passes `-PdebugKeystore=` and prints the APK certificate
(SHA-256 `a4b7aea2…4343`). Actions caches are branch-scoped: device builds come from pushes to
`claude/woodoku-polish`.
