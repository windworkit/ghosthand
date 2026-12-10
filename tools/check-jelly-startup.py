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

def tap_smart_play():
    if "dumped" not in adb("shell", "uiautomator", "dump", "/sdcard/jelly-startup.xml"):
        return False
    root = ET.fromstring(adb("shell", "cat", "/sdcard/jelly-startup.xml"))
    for node in root.iter("node"):
        if node.get("text", "").upper() == "SMART PLAY":
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.attrib["bounds"]))
            adb("shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2))
            return True
    return False

try:
    adb("logcat", "-c")
    adb("shell", "settings", "put", "secure", "enabled_accessibility_services", SERVICE)
    adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
    adb("shell", "appops", "set", PACKAGE, "PROJECT_MEDIA", "allow")
    print(adb("shell", "am", "start", "-W", "-n", ACTIVITY), flush=True)
    eventually(tap_smart_play, "Cold launch rendered Smart Play")
    eventually(lambda: "Screen capture started at" in adb("logcat", "-d", "-s", "GhostHandCapture:I"),
               "Capture produced a virtual display")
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
finally:
    print(adb("logcat", "-d", "-s", "AndroidRuntime:E", "GhostHandCapture:I", "GhostHand:I"))
