"""Installs the APK on an emulator, visits every screen, switches to Persian, fails on a crash."""
import re, subprocess, sys, time
import xml.etree.ElementTree as ET

def adb(*args):
    return subprocess.run(["adb", *args], capture_output=True, text=True, timeout=120).stdout

def dump():
    for _ in range(6):
        adb("shell", "rm", "-f", "/sdcard/ui.xml")
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
        xml = adb("shell", "cat", "/sdcard/ui.xml")
        if "com.netfusion.app" in xml:
            return list(ET.fromstring(xml).iter("node"))
        time.sleep(3)
    fail("app is not on screen")

def fail(message):
    print("FAIL:", message)
    print(adb("logcat", "-d", "-b", "crash"))
    sys.exit(1)

def check(label):
    if not adb("shell", "pidof", "com.netfusion.app").strip():
        fail("process died at " + label)
    texts = [n.get("text") for n in dump() if n.get("text")]
    print(label, "|", " / ".join(texts))
    return texts

def tap(label):
    for n in dump():
        if label in (n.get("text"), n.get("content-desc")):
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
            adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
            time.sleep(3)
            return
    fail("cannot find " + label)

print(adb("install", "-r", sys.argv[1]))
adb("logcat", "-c")
adb("shell", "am", "start", "-W", "-n", "com.netfusion.app/.MainActivity")
time.sleep(12)
check("launch")
for tab in ["Connections", "Modes", "Statistics", "Settings"]:
    tap(tab)
    check(tab)
tap("فارسی")
check("persian settings")
for tab in ["داشبورد", "اتصال‌ها", "حالت‌ها", "آمار"]:
    tap(tab)
    check(tab)
if "com.netfusion.app" in adb("logcat", "-d", "-b", "crash"):
    fail("crash in log")
print("SMOKE TEST PASSED")
