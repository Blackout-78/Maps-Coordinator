# Test builds only (never committed to the app): lets the test robot import a map without the file picker.
p = 'app/src/main/java/app/mapscoordinator/MainActivity.kt'
s = open(p).read()
def rep(a, b):
    global s
    assert s.count(a) == 1, a
    s = s.replace(a, b)
rep('        bars()\n        requestLocation()\n', '        bars()\n        requestLocation()\n        intent.getStringExtra("testImport")?.let { startImport(Uri.fromFile(java.io.File(it))) }\n')
rep('        var name = "map"\n        var size = -1L\n', '        var name = "map"\n        var size = -1L\n        if (uri.scheme == "file") return Pair(uri.lastPathSegment!!, java.io.File(uri.path!!).length())\n')
open(p, 'w').write(s)
