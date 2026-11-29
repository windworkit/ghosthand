"""Make one line-clearing move (GhostHand DRAG) and screencap a burst before/after, to study clears.
Usage: python clear_burst.py  -> out/burst_XX.png and a contact sheet out/burst_sheet.png"""
import os, subprocess, sys, time
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import player, solver, a11y_drag_test as t  # noqa: E402


def main():
    did = player.display_id()
    a, r = player.settle(did)
    pieces = [p["cells"] for p in r["pieces"]]
    best = None
    blocks = solver.board_to_bits(r["board"], value=1)
    for idx, pc in enumerate(r["_pcs"]):
        for row in range(8):
            for col in range(8):
                mask = 0; okk = True
                for x, y in pc["cells"]:
                    rr, cc = row + y, col + x
                    if rr > 7 or cc > 7 or r["board"][rr][cc]:
                        okk = False; break
                    mask |= 1 << (rr * 8 + cc)
                if not okk:
                    continue
                _, lines = solver.apply(blocks, mask)
                if lines and (best is None or lines > best[0]):
                    best = (lines, idx, row, col)
    if not best:
        print("no clearing move available"); return
    lines, idx, row, col = best
    pc = r["_pcs"][idx]; g = r["grid"]; p = g["pitch"]
    tx = g["x0"] + (col + pc["w"] / 2) * p
    ty = g["y0"] + (row + pc["h"]) * p
    dx, dy = player.grab_point(pc)
    fx = dx + ((tx - dx) / p - t.LIFT[0]) / t.GAIN[0] * p
    fy = dy + ((ty - dy) / p - t.LIFT[1]) / t.GAIN[1] * p
    print("move", pc["cells"], "at", (row, col), "lines", lines)
    shots = [a]
    t.broadcast("-a", "com.ghosthand.debug.DRAG", "--ef", "x1", str(dx), "--ef", "y1", str(dy),
                "--ef", "x2", str(fx), "--ef", "y2", str(fy), "--el", "move_ms", "400", "--el", "hold_ms", "250")
    t0 = time.time()
    while time.time() - t0 < 4.0:
        shots.append(player.capture(did))
    top, bot = int(g["y0"] - 20), int(g["y0"] + 8 * p + 20)
    tiles = [Image.fromarray(s).crop((0, top, s.shape[1], bot)).resize((216, int((bot - top) / 5))) for s in shots]
    cols = 6
    W, H = tiles[0].size
    sheet = Image.new("RGB", (W * cols, H * ((len(tiles) + cols - 1) // cols)), "white")
    for i, im in enumerate(tiles):
        sheet.paste(im, ((i % cols) * W, (i // cols) * H))
    out = os.path.join(player.OUT, "burst_sheet.png")
    sheet.save(out)
    for i, s in enumerate(shots):
        Image.fromarray(s).save(os.path.join(player.OUT, f"burst_{i:02d}.png"))
    print(len(shots), "frames ->", out)


if __name__ == "__main__":
    main()
