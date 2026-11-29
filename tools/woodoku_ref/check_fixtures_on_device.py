"""Run every hand-checked fixture through the app's vision ON THE PHONE (debug ANALYZE broadcast).

Proves the Android build (BitmapFactory decode + Frame + analyzer) gives the same answers as the
JVM tests, without touching the phone's screen. Usage: python check_fixtures_on_device.py
"""
import glob, json, os, subprocess, sys, time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import player  # noqa: E402

FIX = os.path.join(HERE, "..", "..", "app", "src", "test", "resources", "fixtures", "woodoku")
REMOTE = "/sdcard/Android/data/com.ghosthand.app/files/in"
ENV = dict(os.environ, MSYS_NO_PATHCONV="1")


def adb(*args):
    return subprocess.run(["adb", *player.DEV, *args], capture_output=True, env=ENV)


def analyse(png):
    name = os.path.basename(png)
    adb("push", png, f"{REMOTE}/{name}")
    adb("shell", "rm", "-f", f"{REMOTE}/{name}.result.json")
    adb("shell", "am", "broadcast", "-f", "32", "-a", "com.ghosthand.debug.ANALYZE", "--es", "name", name,
        "-p", "com.ghosthand.app")
    for _ in range(40):
        time.sleep(0.25)
        r = adb("shell", "cat", f"{REMOTE}/{name}.result.json")
        if r.returncode == 0 and r.stdout.strip().startswith(b"{"):
            return json.loads(r.stdout)
    return None


def main():
    adb("shell", "am", "broadcast", "-f", "32", "-a", "com.ghosthand.debug.FG", "-p", "com.ghosthand.app")
    ok = total = 0
    for js in sorted(glob.glob(os.path.join(FIX, "*.json"))):
        exp = json.load(open(js))
        if exp.get("kind") != "gameplay" or "cells" not in exp:
            continue
        total += 1
        dev = analyse(js[:-5] + ".png")
        if dev is None:
            print(f"{exp['name']:28s} NO RESULT"); continue
        want_tray = sorted([sorted(map(tuple, p["cells"])) for p in exp.get("tray", [])])
        got_tray = sorted([sorted(map(tuple, p["cells"])) for p in dev.get("tray", [])])
        same = dev.get("cells") == exp["cells"] and want_tray == got_tray
        ok += same
        print(f"{exp['name']:28s} {'match' if same else 'DIFF'}  ms={dev.get('analyze_ms')}/{dev.get('solve_ms')}"
              f"  plan={'yes' if dev.get('plan') else 'no'}  problem={dev.get('problem')}")
        if not same:
            print("   want", exp["cells"], want_tray)
            print("   got ", dev.get("cells"), got_tray)
    print(f"{ok}/{total} gameplay fixtures match on device")


if __name__ == "__main__":
    main()
