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
F = "district-of-columbia-latest.osm.pbf"
sh(f"am force-stop {PKG}")
adb("push", "/tmp/" + F, "/data/local/tmp/" + F)
sh(f"run-as {PKG} mkdir -p files")
print(sh(f"run-as {PKG} cp /data/local/tmp/{F} files/{F}"))
sh(f"am start -n {PKG}/.MainActivity --es testImport /data/user/0/{PKG}/files/{F}"); time.sleep(10)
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
shot("04a-zoom-default")
for i in range(2): tap("+", 2)
time.sleep(10); shot("04b-zoom-places")
tap("+", 2); time.sleep(10); shot("04c-zoom-numbers")
for i in range(3): tap("−", 2)
time.sleep(6)
tap("18S", 3, exact=False); shot("04d-tag-open")
tap("18S", 2, exact=False)
tap("Hide grid", 4); shot("04e-grid-off")
tap("Show grid", 4)
sh("input swipe 620 700 620 700 900"); time.sleep(4); shot("05-place-card")
if tap("Start route", 25): shot("06-route")
if tap("Start route", 4): shot("07-guide")
if tap("Start driving", 6):
    for i in range(6): adb("emu", "geo", "fix", f"{-77.0365 + i * 0.00004:.6f}", "38.8977"); time.sleep(1.5)
    time.sleep(5); shot("08-drive")
    tap("End route", 5)
tap("Show 3D", 8, tries=2); shot("09-map-3d")
for i in range(3): tap("+", 2)
time.sleep(12); shot("09b-3d-close")
for i in range(3): tap("−", 2)
tap("≡", 3); shot("10-menu")
tap("Open settings", 3); shot("11-settings")
tap("Close settings", 3)
tap("Search place or address", 3)
sh("input text '1600%sPennsylvania%sAve%sNW,%sWashington,%sDC%s20500'"); time.sleep(8); shot("12-search-address")
import struct
path = sh(f"run-as {PKG} find . -name search.idx").strip().splitlines()[0]
d = adb("exec-out", "run-as", PKG, "cat", path, out=True)
i, lines = 0, []
while i + 10 <= len(d):
    kind, n = d[i], d[i + 9]
    if kind == 3: lines.append(d[i + 10:i + 10 + n].decode(errors="ignore"))
    i += 10 + n
hits = [t for t in lines if "Pennsylvania Avenue Northwest" in t]
print("addresses", len(lines), "on Penn NW", len(hits), "with 1600:", [t for t in hits if t.startswith("1600")])
pick = next(t for t in hits if t.split(" ")[0].isdigit())
num = pick.split(" ")[0]
print("picked", pick)
def screen(tag): print(tag, [t for t, _, _ in nodes() if t][8:20])
for n, q in enumerate([f"{num}%sPennsylvania%sAve%sNW,%sWashington,%sDC%s20004", "Pennsylvania%sAve"]):
    sh(f"am force-stop {PKG}"); sh(f"am start -n {PKG}/.MainActivity"); time.sleep(8)   # empties the search box
    tap("Search place or address", 3)
    sh(f"input text '{q}'"); time.sleep(20); screen(f"v{n}:"); shot(f"13-search-{n}")
# dark mode: fresh start, then a live switch back to light
sh("cmd uimode night yes"); sh(f"am force-stop {PKG}"); sh(f"am start -n {PKG}/.MainActivity"); time.sleep(15); shot("20-dark-map")
tap("Show 3D", 10, tries=2); shot("21-dark-3d")
tap("≡", 3); shot("22-dark-menu")
tap("Open settings", 3); shot("23-dark-settings")
tap("Close settings", 3); tap("Search place or address", 3)
sh("input text 'Pennsylvania%sAve'"); time.sleep(15); shot("24-dark-search")
tap("Close search", 5)
sh("cmd uimode night no"); time.sleep(12); shot("25-switched-to-light")
# aerial photos: put the file in place, restart, and the photo view is on
adb("push", "/tmp/dc.mbtiles", "/data/local/tmp/dc.mbtiles")
adb("push", "/tmp/dc2.mbtiles", "/data/local/tmp/dc2.mbtiles")
sh(f"run-as {PKG} mkdir -p files/photos")
sh(f"am force-stop {PKG}")
print(sh(f"run-as {PKG} cp /data/local/tmp/dc.mbtiles files/photos/west.mbtiles"))
print(sh(f"run-as {PKG} cp /data/local/tmp/dc2.mbtiles files/photos/east.mbtiles"))
sh(f"am start -n {PKG}/.MainActivity"); time.sleep(10)
tap("◎", 12); shot("30-photo")
for i in range(2): tap("+", 2)
time.sleep(10); shot("31-photo-close")
tap("Show map", 8); shot("32-photo-off")
tap("Show photo", 8)
for i in range(2): tap("−", 2)
sh("input swipe 620 700 620 700 900"); time.sleep(4)
if tap("Start route", 25):
    tap("Start route", 4)
    if tap("Start driving", 6):
        for i in range(6): adb("emu", "geo", "fix", f"{-77.0365 + i * 0.00004:.6f}", "38.8977"); time.sleep(1.5)
        time.sleep(10); shot("33-photo-drive")
        tap("End route", 5)
tap("≡", 3); tap("Open settings", 3)
sh("input swipe 500 1800 500 500 300"); time.sleep(2); shot("34-settings-photos")
# the real import: delete, then pick both files in the file picker at once
for f, n in (("dc.mbtiles", "west"), ("dc2.mbtiles", "east")):
    adb("push", "/tmp/" + f, f"/sdcard/Download/{n}.mbtiles")
    sh(f"am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/{n}.mbtiles")
def down_to(text):
    for _ in range(8):
        if find(text): return True
        sh("input swipe 500 1800 500 700 300"); time.sleep(2)
    return False
down_to("Delete photos"); shot("34b-photo-settings")
tap("Delete photos", 3)
down_to("Import photo files")
if tap("Import photo files", 6):
    shot("35-picker")
    if not find("west.mbtiles"):
        tap("Show roots", 3); tap("Downloads", 4)
    p = find("west.mbtiles")
    if p:
        sh(f"input swipe {p[0]} {p[1]} {p[0]} {p[1]} 900"); time.sleep(2)
        tap("east.mbtiles", 2)
        shot("36-picked")
        if not (tap("SELECT", 8, tries=2) or tap("Select", 8, tries=2) or tap("Open", 8, tries=2)): print("MISSING select button")
        time.sleep(5); shot("37-imported")
        tap("≡", 3); tap("Open settings", 3)
        down_to("Delete photos"); shot("38-two-files")
    else:
        print("MISSING west.mbtiles in picker", [t for t, _, _ in nodes() if t][:30])
open("/tmp/out/crash.txt", "w").write(sh(f"logcat -d -b crash") or "no crashes\n")
