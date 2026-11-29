# Woodoku Blast facts (confirmed on a Galaxy Z Fold 7)

Everything here was measured on real frames captured with
`adb exec-out screencap -d <display>` and on drags injected with
`adb shell input motionevent`, between 2026-11-28 17:00 and 23:30, game version
1.33.01. The frames are in `app/src/test/resources/fixtures/woodoku/`. Each
fact names the fixture or session that shows it. Facts not yet seen on the inner
display are marked **cover only**.

## App

| Fact | Value | Evidence |
|---|---|---|
| Package | `com.tripledot.blockbash` (label "Woodoku Blast") | `pm list packages`, launcher activity |
| Game activity | `com.unity3d.player.UnityPlayerActivity` | `dumpsys window` |
| Interstitial ads | `com.google.android.gms.ads.AdActivity` **inside the game package** | `dumpsys window` during the Temu playable ad (`cover_ad_playable`) |
| Ad dismissal | `KEYCODE_BACK` closes it, but only after the ad's own timer: 1 press once, 7 presses about 4 s apart (26 s) another time | sessions s3, s7 |
| Banner ad | A banner sits at the top during play (y 100 to 230 on the cover) and animates. It can contain the held piece's colour. | `cover_held_clean` |

Consequence: the foreground gate must check the **activity**, not just the package.

## Board

| Fact | Value | Evidence |
|---|---|---|
| Size | **8 x 8** on every level seen (levels 115 and 116) | all gameplay fixtures |
| 3x3 box clears | **Do not exist** on an 8x8 board (8 is not a multiple of 3). Box clears stay supported in the solver for 9x9 profiles. | n/a |
| Cover geometry | frame inner edges x 18..1061, y 695..1738; cells x0 ≈ 27, y0 ≈ 704, pitch 128 px (1080x2520 frame) | `cover_l115_start` |
| Level 116 frame | thicker border (x 8..1071) but the same lattice (x0 ≈ 28, y0 ≈ 707, pitch 128) | `cover_apples_blue` |
| Empty cell colour | (29, 37, 83), flat; seams (25, 31, 72) | all |
| Board shading | none: every empty cell has the same colour (no checkerboard or 3x3 tint) | all |
| Theme | background changes per level (red for 115, blue for 116); the board colour did not | `cover_l115_*`, `cover_apples_blue` |

## Obstacles and objectives

* **Curtains**: 2x2 tiles with a gold frame and a counter (30, 60, 90, ...).
  Centre colour about (106, 70, 153) in the number-plate half and (85, 50, 175)
  in the fabric half.
  * They block placement.
  * A row or column that crosses a curtain **does not clear even when every
    cell is filled**: column 5 stayed full in session s3 (`cover_diagonal`).
  * The counter drops by the number of cleared cells (90 → 82 after one row,
    `cover_clear_before/after`). At 0 the curtain opens.
* **Butterflies** (level 115 goal: 12 blue + 12 yellow) appear as icons on
  normal blocks. Those blocks clear with their line, and the counter at the top
  drops by one each time. They are textured, so cell texture alone cannot
  separate them from curtains. The profile colour signature does
  (`cover_single_small`).
* **Apples** (level 116 goal: 10 red + 15 green) are icons on blocks. They also
  arrive inside tray pieces (`cover_apples_blue`, slot 2).
* **Apple gravity** (seen 2026-11-28, level 116, `tools/woodoku_ref/clear_burst.py`): after a line
  clear, apple blocks fall straight down through empty cells; an apple that reaches the bottom row is
  collected and disappears. Plain blocks do not fall. So the board after a clearing move can differ
  from the simple "place + clear" prediction outside the placed cells. The agent therefore accepts a
  drop when the piece left the tray and its own target cells are filled (or cleared).

## Tray

| Fact | Value | Evidence |
|---|---|---|
| Slots | 3, centred at x ≈ 200 / 540 / 880 (cover), y ≈ 1956 | all |
| Tray scale | tray cell pitch 51.3 px when the board pitch is 127.9: **0.401** | `cover_l115_start` |
| Diagonal pieces | **Yes**: a 2-cell piece with cells (0,0),(1,1) | `cover_diagonal` |
| Refill | the tray refills with 3 new pieces once all three are placed | `cover_clear_after` |
| Shadows | pieces cast a dark drop shadow (inflates bounding boxes on the blue theme unless filtered) | `cover_apples_blue` |
| Low contrast | the red Z piece is only ~115 RGB units from the red level background | `cover_red_on_red` |

## Dragging (cover display, adb `input motionevent`)

* Touching any cell of a tray piece picks it up. The piece is drawn at board
  scale above the finger.
* The mapping is linear, measured on 9 points (residual < 1 px). The anchor is
  the piece bbox centre (x) and bbox bottom (y):
  * `anchor_x = down_x + 0.02·p + 1.425·(finger_x − down_x)`
  * `anchor_y = down_y − 0.92·p + 1.449·(finger_y − down_y)` (p = 128 px)

  So the piece moves about **1.43x faster than the finger**, and its bottom edge
  sits about 0.9 cells above the touch. Bottom anchoring was confirmed when the
  5-tall piece rose 1.5 cells more than the 2-tall T.
* There is no glide: the piece follows the finger immediately.
* **Landing preview**: there is no separate ghost piece. When a drop would
  complete a line, every cell of that row or column turns the **piece colour**
  with a glow (`cover_held_highlight`). This doubles the piece-coloured pixel
  count. The aim loop treats any frame where it is above 1.25x as "highlight
  present" and trusts the drag model instead of the centroid.
* A drop on an invalid spot (overlap or off-board) returns the piece to the tray.
* 36 clean held-piece samples gave a residual sd of 0.09 cells (x) and 0.15
  cells (y). The closed loop converges in 1 or 2 corrections.

## Screens

| Screen | Text | Safe action |
|---|---|---|
| Main menu | "PLAY LEVEL 115", "PUZZLE COLLECTION" | tap PLAY LEVEL (`cover_menu`) |
| Level failed | "So Close!", "SHOW SOLUTION" (video icon), "RETRY" | tap RETRY, never SHOW SOLUTION (`cover_game_over`) |
| Level complete | logo, progress bar, "CONTINUE" | tap CONTINUE (`cover_level_complete`); the next level then starts directly |

## Inner display

Not captured yet. It is listed in the open items of `IMPLEMENTATION_STATUS.md`
until it is verified.
