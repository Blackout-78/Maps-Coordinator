import re, subprocess, time, xml.etree.ElementTree as ET

def adb(*a, out=False):
    r = subprocess.run(["adb", *a], capture_output=True)
    return r.stdout if out else r.stdout.decode(errors="ignore")

def sh(c): return adb("shell", c)

def nodes():
    sh("rm -f /sdcard/u.xml; uiautomator dump /sdcard/u.xml")
    x = sh("cat /sdcard/u.xml")
    if "<hierarchy" not in x: return []
    res = []
    for n in ET.fromstring(x[x.index("<hierarchy"):]).iter("node"):
        a = list(map(int, re.findall(r"\d+", n.get("bounds"))))
        res.append((n.get("text") or n.get("content-desc") or "", (a[0] + a[2]) // 2, (a[1] + a[3]) // 2))
    return res

def find(text, exact=True):
    for t, x, y in nodes():
        if (t == text) if exact else (text in t): return x, y

def tap(text, wait=3, exact=True, tries=6):
    for _ in range(tries):
        p = find(text, exact)
        if p:
            sh(f"input tap {p[0]} {p[1]}"); time.sleep(wait); return True
        time.sleep(2)
    print("MISSING", text, "| on screen:", [t for t, _, _ in nodes() if t][:40])
    return False

def shot(name):
    open(f"/tmp/out/{name}.png", "wb").write(adb("exec-out", "screencap", "-p", out=True))
    print("shot", name)

PKG = "app.mapscoordinator"
print(adb("install", "-r", "app/build/outputs/apk/debug/app-debug.apk"))
adb("push", "/tmp/district-of-columbia-latest.osm.pbf", "/sdcard/Download/")
sh("am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/district-of-columbia-latest.osm.pbf")
sh(f"pm grant {PKG} android.permission.ACCESS_FINE_LOCATION")
sh(f"pm grant {PKG} android.permission.ACCESS_COARSE_LOCATION")
sh("settings put secure location_mode 3")
adb("emu", "geo", "fix", "-77.0365", "38.8977")
sh(f"am start -n {PKG}/.MainActivity"); time.sleep(8)
shot("01-first-start")
tap("Import file", 4)
shot("02-picker")
if not find("district-of-columbia", False):
    sh("input tap 70 180"); time.sleep(3); tap("Downloads", 3, tries=2)
p = find("district-of-columbia-latest.osm.pbf")
if p:
    sh(f"input tap {p[0]} {p[1] - 220}"); time.sleep(12)
if find("FILES IN DOWNLOADS"):
    tap("List view", 3); tap("district-of-columbia-latest.osm.pbf", 12)
for _ in range(90):
    if find("Open map"): break
    time.sleep(5)
shot("03-ready")
if not find("Open map"):
    open("/tmp/out/crash.txt", "w").write(sh("logcat -d -b crash") or "no crashes\n")
    raise SystemExit("import did not finish: " + str([t for t, _, _ in nodes() if t][:30]))
tap("Open map", 6)
for _ in range(3): adb("emu", "geo", "fix", "-77.0365", "38.8977"); time.sleep(2)
tap("◎", 8); shot("04-map")
sh("input swipe 620 700 620 700 900"); time.sleep(4); shot("05-place-card")
if tap("Start route", 25): shot("06-route")
if tap("Start route", 4): shot("07-guide")
if tap("Start driving", 6):
    for i in range(6): adb("emu", "geo", "fix", f"{-77.0365 + i * 0.00004:.6f}", "38.8977"); time.sleep(1.5)
    time.sleep(5); shot("08-drive")
    tap("End route", 5)
tap("Show 3D", 8, tries=2); shot("09-map-3d")
tap("≡", 3); shot("10-menu")
tap("Open settings", 3); shot("11-settings")
tap("Close settings", 3)
tap("Search place or address", 3)
sh("input text '1600%sPennsylvania%sAve%sNW,%sWashington,%sDC%s20500'"); time.sleep(8); shot("12-search-address")
open("/tmp/out/crash.txt", "w").write(sh(f"logcat -d -b crash") or "no crashes\n")
