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
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    adb("shell", "wm", "dismiss-keyguard")
    adb("shell", "wm", "size", "720x1620")
    # Complete the OS navigation onboarding on this fresh emulator before
    # measuring play. No test-side input touches the board during Smart Play.
    adb("shell", "am", "start", "-W", "-n", "com.moonactive.jellybusters/.GameActivity")
    eventually(lambda: tap_visible_button("android", {"got it"}), "Android full-screen onboarding completed")
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    adb("logcat", "-c")
    print(adb("shell", "am", "start", "-W", "-n", ACTIVITY), flush=True)
    def bind_accessibility():
        current = adb("shell", "settings", "get", "secure", "enabled_accessibility_services")
        if SERVICE not in current:
            adb("shell", "settings", "put", "secure", "enabled_accessibility_services", SERVICE)
            adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
        return "AutoPlayerService" in adb("shell","dumpsys","activity","services",PACKAGE)
    eventually(bind_accessibility, "Android bound the accessibility service", seconds=90)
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
    def jelly_windows():
        log = adb("logcat", "-d", "-s", "GhostHand:I")
        return [line.split("Jelly window ")[-1] for line in log.splitlines() if "Jelly window " in line]

    def game_is_active():
        return jelly_windows()[-1:] == ["active"]

    eventually(game_is_active, "Smart Play identified the focused game behind the HUD")
    def moves():
        return adb("logcat", "-d", "-s", "JellyTestBoard:I").count("Accepted front-row tap")

    eventually(lambda: moves() >= 2, "Two real Android gestures reached the synthetic front row", seconds=90)
    for cycle in range(2):
        adb("shell", "cmd", "statusbar", "expand-notifications")
        eventually(lambda: jelly_windows()[-1:] == ["inactive"], "Smart Play paused under the notification shade")
        adb("shell", "cmd", "statusbar", "collapse")
        eventually(game_is_active, "Smart Play recovered when the shade closed")
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    eventually(lambda: jelly_windows()[-1:] == ["inactive"], "Smart Play paused on the launcher")
    adb("shell", "am", "start", "-n", "com.moonactive.jellybusters/.GameActivity")
    eventually(game_is_active, "Smart Play resumed on returning to the same target")
    before = moves()
    eventually(lambda: moves() >= before + 2, "Two more front-row moves arrived after returning", seconds=90)
    time.sleep(3)
    assert adb("shell", "pidof", PACKAGE), "GhostHand exited after opening the target"
    assert "FATAL EXCEPTION" not in adb("logcat", "-d", "-s", "AndroidRuntime:E")
except Exception:
    print(adb("logcat","-d","-s","JellyTestBoard:I","GhostHand:I","GhostHandCapture:I","GhostHandJelly:D"))
    print(adb("shell","dumpsys","accessibility")[:18000])
    print(adb("shell","dumpsys","window","visible")[:16000])
    print(adb("shell","uiautomator","dump","/sdcard/jelly-startup.xml"))
    print(adb("shell","cat","/sdcard/jelly-startup.xml")[:18000])
    raise
finally:
    print(adb("logcat", "-d", "-s", "AndroidRuntime:E", "GhostHandCapture:I", "GhostHand:I"))
