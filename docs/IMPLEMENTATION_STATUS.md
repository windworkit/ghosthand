# GhostHand implementation status

Historical device-verified branches `claude/woodoku-oneshot` and `claude/woodoku-polish`
remain at the preserved checkpoint `8dbcee1d0c40e8389bd478fdcdf476f165866d82`.
Follow-up work is isolated on `feature/ad-and-level-automation`. The latter uses a draft PR
against the unchanged `claude/woodoku-polish` branch for CI access to its known-good signing cache.
Last updated 2026-11-29.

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

## Board palette changes and no-fit recovery

- **Empty-cell colour hints are revalidated on every frame.** The board geometry can stay identical
  while a later level changes its board palette. A remembered colour is now trusted only when at least
  eight current cell-centre samples still support it. If it no longer matches but a new flat/dark
  cluster has at least eight samples, the reader relearns the current colour before marking cells
  occupied. Small clusters are not promoted, to avoid mistaking a few special blocks for empty space.
- **No-fit diagnostics:** when the solver genuinely finds no placement, the pill and event log now
  include the number of cells read as empty and the empty-colour support count.
- Regression: a curtain occupying the top three rows plus four TNT blocks on the bottom row must still
  leave the middle rows placeable for the 3x3, 2x2 and T tray pieces, even when the previous level's
  empty-colour hint belongs to a different palette.
- **Automatic restart-style recovery:** if a readable board unexpectedly produces no legal move, the agent now resets cached geometry and palette, reads one fresh frame, and replans once before waiting. It sends no gesture from the stale analysis. A newly tapped level Continue also clears the previous level's vision cache before the next board is analysed.
- Regression: the balloon objective layout (12 balloon blocks, two orange blocks, and 50 empty cells) must admit the 2x3, 2x3-with-TNT, and 1x4 tray shapes; analyzer reset must clear both geometry and learned palette.


## Not verified / not done

- **Inner (unfolded) display:** dropped at the user's request (cover screen only). The code resizes on
  fold and keeps per-display drag models, but nothing was tested unfolded.
- **Ad dismissal:** the feature branch uses a dedicated advertisement state machine before
  gameplay solving or generic menu handling. It recognises known ad-SDK activity names or strong
  in-game ad markers (for example, split OCR text reading "Open" + "Store" or an Install CTA).
  Unknown activities and ordinary non-game screens are not treated as ads by default. Revive and
  extra-move offers are vetoed. For a positively identified fullscreen ad-SDK activity, GhostHand
  waits for a visible countdown to clear, tries one unambiguous close control, and if none exists
  uses **one Android Back fallback after 2.5 seconds**. It does not send Back on embedded ads or
  unknown/in-game screens. For embedded ads, only a unique accessibility/OCR/visual close target
  with CTA-proximity protection, separated observations, and fresh-frame confirmation can be tapped.
  OCR may be empty when a verified accessibility/visual close target exists. A later ad stage must
  have positive ad identity and stable changed visible content before its one-time close attempt.
  After dismissal, return is verified either by a stable full-size playable board with three crisp
  tray pieces or by a stable, visually confirmed Woodoku Blast level-completion Continue screen.
  An ad ending by itself follows the same return checks. Google Play foreground packages opened
  immediately after an ad tap trigger exactly one Back action to return to that ad. Redirects are
  counted by the tapped coordinate; after the third Google Play redirect at one coordinate, visual-only
  close inference is disabled there for the remainder of that ad. A visible OCR/accessibility X/Close
  label at the same location remains eligible. CTA labels including standalone Play, Play Now, Play Game,
  Install and Download are protected from close-target selection, including accessibility bounds.
  Standalone Play was removed from generic menu auto-taps; Play Level remains allowed. **These new
  protections have automated-test coverage only so far; live Fold 7 ad behaviour remains to be verified.**
  Existing captured frames include a playable mini-game with an Install/Open Store CTA; that content
  must remain untouched.
- **"Return home?" X tap:** the detector is tested on a real frame, but the agent has not hit the dialog
  live since the fix.
- **Playable ads** that draw grids are only classified as ads when positive ad language or a known
  ad-SDK activity is present. An ad-like screen without safe dismissal evidence remains untouched.
- **Automatic level progression:** the feature branch uses a dedicated Woodoku Blast completion
  classifier. It requires the miniature progress-board layout, the visible BLAST identity marker, a
  large green CTA detected from captured-frame pixels, and a CONTINUE OCR label whose centre lies inside
  that button. The normal gameplay locator is supplemented by a completion-only fallback: when the
  animated galaxy artwork breaks the lower horizontal board border, two long side rails and the top
  edge can still establish the miniature square. The green CTA must also be present before this extra
  edge scan runs. The same fallback is used again on the fresh pre-tap frame, not just on the initial
  observation. It does not require the WOODOKU word that the floating pill may cover, and it never uses
  tray recognition to classify completion art. Revive/extra-move, ad/store/purchase language, missing or
  obscured buttons, ambiguous labels and misaligned coordinates are blocked. Two separated observations
  plus a fresh pre-tap frame are required; the green button is tapped at most once. The agent then waits
  in an explicit transition state until a stable full-size board and all three crisp tray pieces appear,
  otherwise it stops with a diagnostic after 30 seconds. **The new obscured-border fallback has automated
  coverage; Fold 7 verification is still required.**
- **Long sessions:** a single live run of 51. Not yet seen: uninterrupted sessions across multiple
  completed levels and ads, curtains (BLOCKS_LINES) across many levels, or balloon/other new mechanics.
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
    - Never Back while a board is visible; a miniature completion graphic is classified separately
      before generic board/tray handling, including when OCR is missing or ambiguous.
    - The game's quit dialog is closed with its X, never OK.
    - Level progression: mini-board geometry + BLAST identity + green button pixels + in-button
      CONTINUE OCR, stable confirmation, one tap, and stable full-size playable-level verification.
      Generic menu policy never taps Continue on text evidence alone.
    - Ads: positive activity/OCR classification, explicit lifecycle, countdown veto, CTA-protected
      accessibility/OCR/visual close target, fresh-frame confirmation, and one attempt per stage.
      A Google Play redirect after a tap gets one Back and a per-location three-strike guard; only an
      explicit OCR/accessibility X/Close can override a suppressed inferred point. Fullscreen SDK
      Back fallback remains scoped to confirmed SDK activities. Standalone Play is not an automatic
      generic menu tap; Play Level remains on the allowlist. Unknown screens receive no input.
    - Menus: OCR allow/deny lists, ignoring the banner strip and GhostHand's own pill.
  - Hard stop after 5 consecutive failures or an unhandleable screen, with the reason shown on the pill.
- `agent/CloseButtons.kt`, `agent/MenuPolicy.kt`, `agent/DragModel.kt`.
- Debug: `DebugRecorder` (PNG/JSON/overlay per decision), `src/debug/.../DebugCommandReceiver.kt`
  (`ANALYZE`/`DRAG`/`TAP`/`FG`/`BUNDLE`; broadcasts need `-f 32` right after an install), logcat tag
  `GhostHandAgent`.

## Tests

Automated tests cover the existing Fold 7 screenshot fixtures and gameplay pipeline plus completion
fixture classification with the upper logo obscured by the floating pill, green-button pixel bounds,
missing/obstructed/ambiguous Continue controls, revive/extra-move and ad/store CTA vetoes, a single
Continue attempt, failed-tap diagnostics, unavailable OCR, misaligned display coordinates before and
after tapping, missing screenshot frames, transition timeouts, and full-size next-level verification.
Board/solver regression coverage also verifies that a stale empty-colour hint is discarded when
the TNT/curtain layout presents a new dominant empty-cell cluster, while the curtain and TNT blocks
remain occupied and legal placements are found. Ad automation tests cover known SDK versus ordinary
activities, split ad CTA recognition, protected offers, countdown interpretation, suspected/confirmed
state transitions, one close attempt per stage,
multi-stage confirmation, the one-shot fullscreen SDK Back fallback, accessibility-only close
detection with empty OCR, Google Play redirect recovery, per-location three-strike suppression with
explicit X/Close override, Play/Install CTA rejection including accessibility labels, automatic
ad-to-game return, ad-to-level-completion return, and timeout. Completion tests also cover the animated
galaxy layout with its lower board edge obscured, verify that the completion-only side-rail/top-edge
fallback still identifies the green Continue button, and reject full-size gameplay as a miniature
completion graphic. An agent regression verifies that this layout receives exactly one Continue tap
and does not fall through to the generic safe-menu wait. Menu-policy tests verify that standalone Play
is not auto-tapped while Play Level remains allowed.

The previous `testDebugUnitTest` suite and `assembleDebug` passed in [PR Actions run #314](https://github.com/windworkit/ghosthand/actions/runs/46234146908) on code commit `c91bea8ba324ec0f42d075bb1af97921ce6bc4bb` (44 Gradle tasks; `BUILD SUCCESSFUL`). The workflow verified the APK and restored keystore against SHA-256 `a4b7aea203ab53a7f2c97eacf78a08cab279b863bce7ac5eb693de44eaf04343`. The replacement ad lifecycle has not yet been built by CI or verified on the Fold 7.

## CI signing

The workflow explicitly passes `-PdebugKeystore=$HOME/.android/debug.keystore`. The
known-good install identity is SHA-256
`a4b7aea203ab53a7f2c97eacf78a08cab279b863bce7ac5eb693de44eaf04343` (build #264, run
[46218905647](https://github.com/windworkit/ghosthand/actions/runs/46218905647) on
`claude/woodoku-polish`). Action caches are branch-scoped: the other preserved branch's build #263 used
a different certificate, and direct-push build #296 on the feature branch also restored a different key
(`a4cd59f7…db3f`). That APK must not be installed over the known-good copy. The workflow now checks
both the APK and keystore fingerprints against the #264 identity and refuses to upload a mismatch.
A draft PR targeting the unchanged `claude/woodoku-polish` branch is used to make CI restore that
branch's key; only its artifact is eligible for in-place update testing.
