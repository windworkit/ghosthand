"""Place pieces through GhostHand's AccessibilityService gestures (debug DRAG broadcast).

Vision and planning run on the PC (reference reader); the drop itself is the
app's held-stroke gesture path (press -> continueStroke move -> release), aimed
open-loop with the drag model. Verifies each drop against the expected board.
Usage: python a11y_drag_test.py <moves>
"""
import json, os, subprocess, sys, time
import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import player, solver  # noqa: E402

ENV = dict(os.environ, MSYS_NO_PATHCONV="1")
# app prior (WoodokuBlastProfile.dragPrior), anchor = bbox centre x / bottom y
LIFT = (0.02, -0.92)
GAIN = (1.425, 1.449)


def broadcast(*args):
    return subprocess.run(["adb", *player.DEV, "shell", "am", "broadcast", "-f", "32", "-p", "com.ghosthand.app", *args],
                          capture_output=True, env=ENV).stdout.decode(errors="replace")


def main():
    moves = int(sys.argv[1]) if len(sys.argv) > 1 else 3
    did = player.display_id()
    ok = fails = 0
    for i in range(moves):
        a, r = player.settle(did)
        if r is None or not r["pieces"]:
            print("not gameplay"); break
        pieces = [p["cells"] for p in r["pieces"]]
        plan, _ = solver.solve(r["board"], pieces)
        if not plan:
            print("no move"); break
        idx, row, col = plan[0]
        pc = r["_pcs"][idx]; g = r["grid"]; p = g["pitch"]
        tx = g["x0"] + (col + pc["w"] / 2) * p
        ty = g["y0"] + (row + pc["h"]) * p
        dx, dy = player.grab_point(pc)
        fx = dx + ((tx - dx) / p - LIFT[0]) / GAIN[0] * p
        fy = dy + ((ty - dy) / p - LIFT[1]) / GAIN[1] * p
        blocks = solver.board_to_bits(r["board"], value=1)
        obs = solver.board_to_bits(r["board"], value=2)
        mask = 0
        for x, y in pc["cells"]:
            mask |= 1 << ((row + y) * 8 + (col + x))
        expect, lines = solver.apply(blocks, mask)
        subprocess.run(["adb", *player.DEV, "logcat", "-c"], env=ENV)
        broadcast("-a", "com.ghosthand.debug.DRAG", "--ef", "x1", str(dx), "--ef", "y1", str(dy),
                  "--ef", "x2", str(fx), "--ef", "y2", str(fy), "--el", "move_ms", "400", "--el", "hold_ms", "250")
        time.sleep(1.4)
        log = subprocess.run(["adb", *player.DEV, "logcat", "-d", "-s", "GhostHandDebug"], capture_output=True, env=ENV).stdout.decode()
        a2, r2 = player.settle(did)
        got = solver.board_to_bits(r2["board"]) if r2 else None
        nonobs = ~obs & ((1 << 64) - 1)
        good = got is not None and (got & nonobs) == (expect & nonobs)
        ok += good; fails += not good
        print(i, "piece", pc["cells"], "at", (row, col), "lines", lines, "OK" if good else "MISS",
              [l for l in log.splitlines() if "drag ok" in l][-1:])
        if not good and got is not None:
            d = (got ^ expect) & nonobs
            print("   extra", [(b // 8, b % 8) for b in range(64) if d >> b & 1 and got >> b & 1],
                  "missing", [(b // 8, b % 8) for b in range(64) if d >> b & 1 and expect >> b & 1])
            sh = lambda b: [''.join('#' if b >> (r*8+c) & 1 else '.' for c in range(8)) for r in range(8)]
            for row_b, row_e, row_g in zip(sh(blocks | mask), sh(expect), sh(got)):
                print("     ", row_b, " ", row_e, " ", row_g)
            time.sleep(3)
            _, r3 = player.settle(did)
            g3 = solver.board_to_bits(r3["board"]) if r3 else None
            print("   after 3s more:", "matches expect" if g3 is not None and (g3 & nonobs) == (expect & nonobs) else "still differs")
            from PIL import Image
            Image.fromarray(a2).save(os.path.join(player.OUT, f"miss_{i}.png"))
    print(f"{ok} ok, {fails} missed")


if __name__ == "__main__":
    main()
