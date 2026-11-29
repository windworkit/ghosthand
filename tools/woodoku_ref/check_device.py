"""Run the app's own vision on a live screencap and compare it with the reference.

Usage: python check_device.py [n_frames]
Needs a debug build of GhostHand installed (DebugCommandReceiver).
"""
import json, os, subprocess, sys, time
import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import player, vision  # noqa: E402

REMOTE = "/sdcard/Android/data/com.ghosthand.app/files/in"
ENV = dict(os.environ, MSYS_NO_PATHCONV="1")


def adb(*args):
    return subprocess.run(["adb", *player.DEV, *args], capture_output=True, env=ENV)


def analyse_on_device(a, name):
    local = os.path.join(player.OUT, name)
    Image.fromarray(a).save(local)
    # the app must create files/in itself; a shell-created folder is unreadable to it
    adb("shell", "am", "broadcast", "-f", "32", "-a", "com.ghosthand.debug.FG", "-p", "com.ghosthand.app")
    adb("push", local, f"{REMOTE}/{name}")
    adb("logcat", "-c")
    adb("shell", "am", "broadcast", "-f", "32", "-a", "com.ghosthand.debug.ANALYZE", "--es", "name", name, "-p", "com.ghosthand.app")
    for _ in range(40):
        time.sleep(0.25)
        r = adb("shell", "cat", f"{REMOTE}/{name}.result.json")
        if r.returncode == 0 and r.stdout.strip().startswith(b"{"):
            adb("shell", "rm", f"{REMOTE}/{name}.result.json")
            return json.loads(r.stdout)
    return None


def main():
    n = int(sys.argv[1]) if len(sys.argv) > 1 else 1
    ok = 0
    for i in range(n):
        did = player.display_id()
        a = player.capture(did)
        dev = analyse_on_device(a, f"live_{i}.png")
        g = vision.find_grid(a)
        occ, _ = vision.read_board(a, g) if g else (None, None)
        pcs = vision.tray_pieces(a, g) if g else []
        ref_cells = ["".join(str(int(v)) for v in row) for row in occ] if occ is not None else None
        ref_tray = [[list(c) for c in p["cells"]] for p in pcs]
        if dev is None:
            print(i, "no device result"); continue
        dev_tray = [p["cells"] for p in sorted(dev.get("tray", []), key=lambda p: p["bbox"][0])]
        same = dev.get("cells") == ref_cells and dev_tray == ref_tray
        ok += same
        print(i, a.shape[1], "x", a.shape[0], "match" if same else "DIFF", "problem:", dev.get("problem"),
              "ms:", dev.get("analyze_ms"), "/", dev.get("solve_ms"), "plan:", dev.get("plan"))
        if not same:
            print("  device", dev.get("cells"), dev_tray)
            print("  ref   ", ref_cells, ref_tray)
        time.sleep(0.5)
    print(f"{ok}/{n} frames matched")


if __name__ == "__main__":
    main()
