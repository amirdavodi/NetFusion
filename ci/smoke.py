"""End to end on an emulator against a real server running on the CI host.

Signs in as administrator, activates a subscriber, signs in as that subscriber, turns the
VPN on, and checks on the server that traffic really crossed the tunnel.
"""
import json, re, ssl, subprocess, sys, time, urllib.request
import xml.etree.ElementTree as ET

APK, CODE, PASSWORD = sys.argv[1], sys.argv[2], sys.argv[3]
RELAY_CODE = CODE + "@10.0.2.2:9000/sg"  # same server, reached through ci/relay.py like the Cloudflare Worker
PKG = "com.netfusion.app"
TLS = ssl._create_unverified_context()  # test runner talking to its own throwaway server

def adb(*args):
    return subprocess.run(["adb", *args], capture_output=True, text=True, timeout=180).stdout

def fail(message):
    print("FAIL:", message)
    print(adb("logcat", "-d", "-b", "crash"))
    print("\n".join(l for l in adb("logcat", "-d").splitlines() if "netfusion" in l.lower())[-6000:])
    print(" / ".join(n.get("text") for n in dump(False) if n.get("text")))
    sys.exit(1)

def dump(strict=True):
    for _ in range(6):
        adb("shell", "rm", "-f", "/sdcard/ui.xml")
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
        xml = adb("shell", "cat", "/sdcard/ui.xml")
        if "<hierarchy" in xml:
            return list(ET.fromstring(xml[xml.index("<?xml"):]).iter("node"))
        time.sleep(3)
    if strict:
        fail("cannot read the screen")
    return []

def find(label, scroll=True):
    for direction in ([None] + ["down"] * 6 + ["up"] * 8 if scroll else [None]):
        if direction:
            a, b = ("1100", "600") if direction == "down" else ("600", "1100")
            adb("shell", "input", "swipe", "500", a, "500", b, "300")
            time.sleep(1.5)
        hits = [n for n in dump() if label in (n.get("text"), n.get("content-desc"))]
        if hits:
            return hits[-1]  # lowest on screen: the button, not a heading with the same words
    return None

def wait_for(label, seconds):
    """Polls the current screen without scrolling."""
    end = time.time() + seconds
    while time.time() < end:
        if any(label in (n.get("text"), n.get("content-desc")) for n in dump(False)):
            return True
        time.sleep(2)
    return False

def wait_for_prefix(prefix, seconds):
    end = time.time() + seconds
    while time.time() < end:
        if any((n.get("text") or "").startswith(prefix) for n in dump(False)):
            return True
        time.sleep(2)
    return False

def wait_contains(part, seconds):
    """Waits for text that contains [part], nudging the list so lines below the fold get a chance to show."""
    end = time.time() + seconds
    while time.time() < end:
        if any(part in (n.get("text") or "") for n in dump(False)):
            return True
        adb("shell", "input", "swipe", "500", "1100", "500", "800", "300")
        time.sleep(2)
    return False

def center(n):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
    return str((x1 + x2) // 2), str((y1 + y2) // 2)

def tap(label, wait=3):
    n = find(label)
    if n is None:
        fail("cannot find " + label)
    adb("shell", "input", "tap", *center(n))
    time.sleep(wait)

def keyboard_shown():
    return "mInputShown=true" in adb("shell", "dumpsys", "input_method")

def fill(label, value):
    tap(label, 1)
    adb("shell", "input", "keyevent", "123")                    # cursor to the end
    adb("shell", "input", "keyevent", *(["67"] * 90))           # clear whatever was there
    adb("shell", "input", "text", "'" + value + "'")
    time.sleep(1)
    if keyboard_shown():
        adb("shell", "input", "keyevent", "4")                  # BACK closes only the keyboard
        time.sleep(1)

def show(step):
    if not adb("shell", "pidof", PKG).strip():
        fail("process died at " + step)
    print(step, "|", " / ".join(n.get("text") for n in dump() if n.get("text")))

def server(path, token="", body=None):
    req = urllib.request.Request("https://127.0.0.1:8443" + path, data=json.dumps(body).encode() if body else None,
                                 headers={"Authorization": "Bearer " + token})
    return json.load(urllib.request.urlopen(req, context=TLS, timeout=10))

adb("shell", "wm", "size", "720x1600")
adb("shell", "wm", "density", "260")
print(adb("install", "-r", "-g", APK))
adb("logcat", "-c")
adb("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity")
time.sleep(12)
show("launch")

# Administrator: sign in and activate a subscriber.
tap("Account and subscription")
fill("Server code", CODE)
fill("Username", "boss")
fill("Password", PASSWORD)
tap("Sign in", 8)
if not wait_for("Admin panel", 40):
    fail("admin panel did not open")
show("admin")
if not wait_for_prefix("Server monitor", 40):
    fail("monitor panel did not appear")
tap("Users", 2)                                   # the subscription form lives on the Users tab
fill("Username", "buyer1")
fill("Password (new user or reset)", PASSWORD)
tap("Activate / renew", 8)
boss = server("/api/login", body={"username": "boss", "password": PASSWORD})["token"]
users = {u["username"]: u for u in server("/api/admin/overview", boss)["users"]}
if not users.get("buyer1", {}).get("active"):
    fail("subscription was not activated: %s" % users)
print("subscriber activated on server")
status = server("/api/admin/status", boss)
if not status.get("version") or status.get("memTotal", 0) <= 0:
    fail("status endpoint is empty: %s" % status)
print("status ok: version %s, memTotal %s, history %d" % (status["version"], status["memTotal"], len(status["history"])))

# Subscriber: sign in and connect.
tap("Sign out", 3)
fill("Username", "buyer1")
fill("Password", PASSWORD)
tap("Sign in", 8)
show("subscriber")
tap("Back")
tap("power", 3)
for label in ("OK", "Allow", "ALLOW"):
    n = next((x for x in dump() if x.get("text") == label), None)
    if n is not None:
        adb("shell", "input", "tap", *center(n))
        break
time.sleep(20)
if not wait_for("NetFusion is ON", 40):
    fail("tunnel did not connect")
show("connected")

sessions = server("/api/admin/overview", boss)["sessions"]
print("server sees", sessions)
if not sessions:
    fail("no session on the server")
print(adb("shell", "ping", "-c", "3", "8.8.8.8"))

# Real traffic through the tunnel.
tap("Connections")
tap("Test through NetFusion", 30)
show("tunnel speed test")
paths = server("/api/admin/overview", boss)["sessions"][0]["paths"]
up, down = sum(p["up"] for p in paths), sum(p["down"] for p in paths)
print("paths", paths)
if down < 2_000_000 or up < 500_000:
    fail("traffic did not cross the tunnel: up=%d down=%d" % (up, down))
print("TUNNEL CARRIED up=%d down=%d over %d path(s)" % (up, down, sum(1 for p in paths if p["down"] > 100_000)))

tap("Dashboard")
tap("power", 5)
if not wait_for("Tap to connect", 20):
    fail("did not disconnect")
# Same again over TCP (for networks that block UDP).
tap("Settings")
tap("Use TCP instead of UDP (for networks that block UDP; a little slower)", 2)
tap("Dashboard")
tap("power", 3)
if not wait_for("NetFusion is ON", 60):
    fail("TCP tunnel did not connect")
tap("Connections")
tap("Test through NetFusion", 30)
paths = server("/api/admin/overview", boss)["sessions"][0]["paths"]
up, down = sum(p["up"] for p in paths), sum(p["down"] for p in paths)
print("tcp paths", paths)
if down < 2_000_000 or up < 500_000:
    fail("traffic did not cross the TCP tunnel: up=%d down=%d" % (up, down))
if "tcp link authenticated" not in open("/tmp/nfserver.log").read():
    fail("the server never saw a TCP link")
print("TCP TUNNEL CARRIED up=%d down=%d" % (up, down))
tap("Dashboard")
tap("power", 5)
if not wait_for("Tap to connect", 20):
    fail("did not disconnect after the TCP test")
# And through the relay (the Cloudflare path): sign-in, the session call and the tunnel all go over WebSocket + end-to-end TLS.
tap("Dashboard")
tap("Account and subscription")
tap("Sign out", 3)
fill("Server code", RELAY_CODE)
fill("Username", "buyer1")
fill("Password", PASSWORD)
tap("Sign in", 15)
if not wait_for("Refresh", 40):
    fail("sign-in through the relay did not work")
show("relay sign-in")
tap("Back")
tap("power", 3)
if not wait_for("NetFusion is ON", 60):
    fail("relay tunnel did not connect")
tap("Connections")
tap("Test through NetFusion", 30)
paths = server("/api/admin/overview", boss)["sessions"][0]["paths"]
up, down = sum(p["up"] for p in paths), sum(p["down"] for p in paths)
print("relay paths", paths)
if down < 2_000_000 or up < 500_000:
    fail("traffic did not cross the relay tunnel: up=%d down=%d" % (up, down))
log = open("/tmp/relay.log").read()
if "websocket open" not in log:
    fail("the relay never saw a connection: " + log)
print("RELAY TUNNEL CARRIED up=%d down=%d" % (up, down))
tap("Dashboard")
tap("power", 5)
if not wait_for("Tap to connect", 20):
    fail("did not disconnect after the relay test")
# The route test measures uploads to the relay (here the stand-in relay reached by ordinary DNS).
tap("Settings")
tap("Find the best Cloudflare route", 25)
if not wait_contains("tested routes passed", 60):
    fail("the Cloudflare route test did not finish")
show("route test")
for tab in ["Modes", "Statistics", "Settings"]:
    tap(tab)
    show(tab)
tap("فارسی")
tap("داشبورد")
show("persian dashboard")
if PKG in adb("logcat", "-d", "-b", "crash"):
    fail("crash in log")
print("END TO END TEST PASSED")
