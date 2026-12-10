"""Exercise cold launch, accessibility binding, capture and overlay on a disposable emulator."""
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.ghosthand.app.jellytest"
ACTIVITY = PACKAGE + "/com.ghosthand.app.MainActivity"
SERVICE = PACKAGE + "/com.ghosthand.app.AutoPlayerService"

def adb(*args):
    return subprocess.check_output(["adb", *args], text=True, errors="replace").strip()

def eventually(check, label, seconds=45):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if check():
            print(label, flush=True)
            return
        time.sleep(1)
    raise RuntimeError(label + " timed out")

def tap_visible_button(package, labels):
    if "dumped" not in adb("shell", "uiautomator", "dump", "/sdcard/jelly-startup.xml"):
        return False
    root = ET.fromstring(adb("shell", "cat", "/sdcard/jelly-startup.xml"))
    for node in root.iter("node"):
        if node.get("package") == package and node.get("text", "").lower() in labels:
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.attrib["bounds"]))
            print("Tapping", node.get("text"), "in", package, flush=True)
            adb("shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2))
            return True
    return False

try:
    adb("logcat", "-c")
    print(adb("shell", "am", "start", "-W", "-n", ACTIVITY), flush=True)
    adb("shell", "settings", "put", "secure", "enabled_accessibility_services", SERVICE)
    adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
    eventually(lambda: "AutoPlayerService" in adb("shell","dumpsys","activity","services",PACKAGE),
               "Android bound the accessibility service")
    eventually(lambda: tap_visible_button(PACKAGE, {"smart play"}), "Cold launch rendered Smart Play")

    def start_capture():
        if "Screen capture started at" in adb("logcat", "-d", "-s", "GhostHandCapture:I"):
            return True
        if not tap_visible_button("com.android.systemui", {"start now","start recording","start sharing","share screen","share","start"}):
            tap_visible_button(PACKAGE, {"smart play"})
        return False
    eventually(start_capture, "Capture produced a virtual display", seconds=70)
    eventually(lambda: "GhostHand player controls" in adb("shell", "dumpsys", "window", "visible-apps")
               or "GhostHand player controls" in adb("shell", "dumpsys", "window", "visible"),
               "GhostHand HUD is visible")
    eventually(lambda: any("com.moonactive.jellybusters" in line and
                           ("mResumedActivity" in line or "topResumedActivity" in line)
                           for line in adb("shell", "dumpsys", "activity", "activities").splitlines()),
               "Target activity resumed while GhostHand is running")
    time.sleep(3)
    assert adb("shell", "pidof", PACKAGE), "GhostHand exited after opening the target"
    assert "FATAL EXCEPTION" not in adb("logcat", "-d", "-s", "AndroidRuntime:E")
except Exception:
    print(adb("shell","dumpsys","accessibility")[:18000])
    print(adb("shell","dumpsys","window","visible")[:16000])
    print(adb("shell","uiautomator","dump","/sdcard/jelly-startup.xml"))
    print(adb("shell","cat","/sdcard/jelly-startup.xml")[:18000])
    raise
finally:
    print(adb("logcat", "-d", "-s", "AndroidRuntime:E", "GhostHandCapture:I", "GhostHand:I"))
