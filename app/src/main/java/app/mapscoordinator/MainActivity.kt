package app.mapscoordinator

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.GeomagneticField
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

class MainActivity : Activity(), LocationListener {

    companion object {
        const val REQ_PERM = 1
        const val REQ_PICK = 2
        const val REQ_DEM = 3
        const val M2FT = 3.28084
        const val RELEASES_URL = "https://github.com/Blackout-78/Maps-Coordinator/releases"
        val NAVY = Color.parseColor("#0E1424")
        val CARD = Color.parseColor("#141B30")
        val BORDER = Color.parseColor("#2A3558")
        val TEXT = Color.parseColor("#EAF0FF")
        val SUB = Color.parseColor("#C5D0EA")
        val DIM = Color.parseColor("#9AA6C4")
        val ACCENT = Color.parseColor("#4DA3FF")
        val AMBER = Color.parseColor("#F2B632")
    }

    private lateinit var map: MapView
    private lateinit var root: FrameLayout
    private lateinit var gridText: TextView
    private lateinit var infoText: TextView
    private lateinit var emptyText: TextView
    private lateinit var settingsView: View
    private lateinit var settingsStats: TextView
    private lateinit var progressView: TextView
    private lateinit var mapScreen: FrameLayout
    private lateinit var topCard: View
    private lateinit var bottomBar: View
    private var lastLocation: Location? = null
    private var importing = false
    private lateinit var searchView: LinearLayout
    private lateinit var searchBox: android.widget.EditText
    private lateinit var searchList: LinearLayout
    private lateinit var searchNote: TextView
    private var searchGen = 0
    private lateinit var wpView: LinearLayout
    private lateinit var wpSummary: TextView
    private lateinit var wpProfile: ProfileView
    private lateinit var wpList: LinearLayout
    private lateinit var demStats: TextView
    private val wps = ArrayList<Route.Wp>()
    private val searchRun = Runnable { runSearch() }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (e: Exception) { "?" }

    @Suppress("DEPRECATION")
    private fun versionCode(): Long = try {
        val pi = packageManager.getPackageInfo(packageName, 0)
        if (android.os.Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
    } catch (e: Exception) { 0L }

    private fun stamp(): String = "v${versionName()} · build ${versionCode()} · Night"

    private fun card(): GradientDrawable = GradientDrawable().apply {
        setColor(CARD)
        setStroke(dp(1), BORDER)
        cornerRadius = dp(16).toFloat()
    }

    private fun pill(bg: Int, stroke: Boolean): GradientDrawable = GradientDrawable().apply {
        setColor(bg)
        cornerRadius = dp(22).toFloat()
        if (stroke) setStroke(dp(1), Color.parseColor("#3A4772"))
    }

    private fun button(label: String, primary: Boolean, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(if (primary) NAVY else TEXT)
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        background = pill(if (primary) ACCENT else Color.TRANSPARENT, !primary)
        minHeight = dp(44)
        minimumHeight = dp(44)
        setPadding(dp(16), 0, dp(16), 0)
        setOnClickListener { onClick() }
    }

    private fun label(t: String, size: Float, color: Int, bold: Boolean = false): TextView = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun installCrashLog() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val rt = Runtime.getRuntime()
                val sw = java.io.StringWriter()
                e.printStackTrace(java.io.PrintWriter(sw))
                java.io.File(filesDir, "crash.txt").writeText(
                    "v${versionName()} build ${versionCode()}\n${java.util.Date()}\nthread ${t.name}\n" +
                    "heap used ${(rt.totalMemory() - rt.freeMemory()) / 1048576} MB of max ${rt.maxMemory() / 1048576} MB\n" +
                    sw.toString().take(6000))
            } catch (x: Throwable) { }
            prev?.uncaughtException(t, e)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installCrashLog()
        super.onCreate(savedInstanceState)
        window.statusBarColor = NAVY
        window.navigationBarColor = NAVY

        root = FrameLayout(this)
        root.setBackgroundColor(NAVY)

        mapScreen = FrameLayout(this)
        map = MapView(this)
        map.onUserPan = { updateButtons() }
        mapScreen.addView(map, FrameLayout.LayoutParams(-1, -1))

        // top info card
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        top.addView(label("MGRS · MY POSITION · WGS 84", 11f, DIM, true))
        gridText = label("Waiting for GPS…", 22f, TEXT, true).apply { typeface = Typeface.MONOSPACE; setTypeface(typeface, Typeface.BOLD) }
        top.addView(gridText)
        infoText = label("Go outside for the first GPS lock.", 12f, SUB)
        top.addView(infoText)
        val topLp = FrameLayout.LayoutParams(-1, -2)
        topLp.setMargins(dp(12), dp(12), dp(12), 0)
        mapScreen.addView(top, topLp)
        topCard = top

        // empty-state hint
        emptyText = label("No map yet.\nTap Import map and pick a .osm.pbf file from your phone.", 15f, SUB).apply {
            gravity = Gravity.CENTER
        }
        val emptyLp = FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)
        mapScreen.addView(emptyText, emptyLp)

        // zoom buttons
        val zoom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        zoom.addView(roundButton("+") { map.zoomBy(1.6) })
        zoom.addView(roundButton("−") { map.zoomBy(1 / 1.6) })
        zoom.addView(roundButton("3D") { map.tilt = !map.tilt }.apply { textSize = 14f })
        zoom.addView(roundButton("★") { showWps(true) }.apply { textSize = 18f })
        val zoomLp = FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL)
        zoomLp.setMargins(0, 0, dp(12), 0)
        mapScreen.addView(zoom, zoomLp)

        // bottom bar
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = card()
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        val recenter = button("Recenter", true) { recenter() }
        val copy = button("Copy grid", false) { copyGrid() }
        val find = button("Search", false) { showSearch(true) }
        val settings = button("Settings", false) { showSettings(true) }
        for (b in listOf(recenter, copy, find, settings)) { b.setPadding(dp(2), 0, dp(2), 0); b.textSize = 12.5f; b.isSingleLine = true }
        val bl = LinearLayout.LayoutParams(0, -2, 1f)
        bl.setMargins(dp(3), 0, dp(3), 0)
        bottom.addView(recenter, bl)
        bottom.addView(copy, bl)
        bottom.addView(find, bl)
        bottom.addView(settings, bl)
        val bottomLp = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        bottomLp.setMargins(dp(12), 0, dp(12), dp(26))
        mapScreen.addView(bottom, bottomLp)
        bottomBar = bottom

        buildNavViews()
        map.onLongPress = { la, lo -> setDest(la, lo, "Dropped pin") }

        mapScreen.addView(stampView(), stampLp())
        root.addView(mapScreen, FrameLayout.LayoutParams(-1, -1))

        buildSettings()
        root.addView(settingsView, FrameLayout.LayoutParams(-1, -1))
        settingsView.visibility = View.GONE

        buildSearch()
        root.addView(searchView, FrameLayout.LayoutParams(-1, -1))
        searchView.visibility = View.GONE

        loadWps()
        buildWps()
        root.addView(wpView, FrameLayout.LayoutParams(-1, -1))
        wpView.visibility = View.GONE

        // import progress overlay
        progressView = label("", 16f, TEXT, true).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#E60E1424"))
            visibility = View.GONE
            setOnClickListener { }
        }
        root.addView(progressView, FrameLayout.LayoutParams(-1, -1))

        setContentView(root)
        refreshMapState()
        refreshDemState()
        requestLocation()
    }

    private fun roundButton(t: String, onClick: () -> Unit): Button = Button(this).apply {
        text = t
        setTextColor(TEXT)
        textSize = 20f
        background = GradientDrawable().apply { setColor(CARD); setStroke(dp(1), BORDER); cornerRadius = dp(22).toFloat() }
        val lp = LinearLayout.LayoutParams(dp(44), dp(44))
        lp.setMargins(0, dp(5), 0, dp(5))
        layoutParams = lp
        setPadding(0, 0, 0, 0)
        setOnClickListener { onClick() }
    }

    private fun stampView(): TextView = label(stamp(), 10f, DIM)
    private fun stampLp(): FrameLayout.LayoutParams {
        val lp = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START)
        lp.setMargins(dp(12), 0, 0, dp(7))
        return lp
    }

    private fun buildSettings() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(40))
        }
        col.addView(label("Settings", 26f, TEXT, true))
        col.addView(label("Maps, version and updates", 13f, SUB))

        fun section(t: String) = col.addView(label(t, 11f, DIM, true).apply { setPadding(0, dp(18), 0, dp(6)) })

        section("MAPS")
        val mapsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        settingsStats = label("", 14f, TEXT)
        mapsCard.addView(settingsStats)
        mapsCard.addView(label("Maps come from a file you choose. The app has no internet permission.", 12f, SUB).apply { setPadding(0, dp(4), 0, dp(8)) })
        mapsCard.addView(button("Import map file", true) { pickFile() })
        mapsCard.addView(button("Delete all maps", false) {
            MapStore.clear(this)
            map.clearCache()
            refreshMapState()
            Toast.makeText(this, "Maps deleted", Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        col.addView(mapsCard)

        section("NAVIGATION")
        val nCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val navPrefs = getSharedPreferences("display", Context.MODE_PRIVATE)
        fun navToggle(title: String, note: String, key: String) {
            val b = button("$title: " + (if (navPrefs.getBoolean(key, true)) "On" else "Off"), false) { }
            b.setOnClickListener {
                val now = !navPrefs.getBoolean(key, true)
                navPrefs.edit().putBoolean(key, now).apply()
                b.text = "$title: " + (if (now) "On" else "Off")
            }
            nCard.addView(b, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            nCard.addView(label(note, 12f, SUB).apply { setPadding(0, dp(2), 0, dp(6)) })
        }
        navToggle("3D drive view", "Tilted map that turns with you while driving. Off: flat map, still heading up.", "drive3d")
        navToggle("Lane guidance", "Lane boxes in the turn card, and the blue line drawn in the lane you need.", "laneGuide")
        val leads = intArrayOf(402, 805, 1609)
        val leadNames = arrayOf("0.25 mi", "0.5 mi", "1 mi")
        fun leadIdx() = leads.indexOf(navPrefs.getInt("lead", 805)).coerceAtLeast(0)
        val leadBtn = button("Move to exit lane early: " + leadNames[leadIdx()], false) { }
        leadBtn.setOnClickListener {
            val ni = (leadIdx() + 1) % leads.size
            navPrefs.edit().putInt("lead", leads[ni]).apply()
            leadBtn.text = "Move to exit lane early: " + leadNames[ni]
        }
        nCard.addView(leadBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        nCard.addView(label("How far before an exit or turn the blue line slides into the lane you need.", 12f, SUB).apply { setPadding(0, dp(2), 0, dp(6)) })
        val tagsOn = navPrefs.getBoolean("routeTags", true)
        map.choiceTags = tagsOn
        val tagBtn = button("Show other route times: " + (if (tagsOn) "On" else "Off"), false) { }
        tagBtn.setOnClickListener {
            val now = !navPrefs.getBoolean("routeTags", true)
            navPrefs.edit().putBoolean("routeTags", now).apply()
            map.choiceTags = now
            tagBtn.text = "Show other route times: " + (if (now) "On" else "Off")
            map.invalidate()
        }
        nCard.addView(tagBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        nCard.addView(label("Time tags on each route choice on the map.", 12f, SUB).apply { setPadding(0, dp(2), 0, dp(6)) })
        nCard.addView(label("Live traffic: Not used · offline app", 14f, TEXT, true).apply { setPadding(0, dp(6), 0, 0) })
        nCard.addView(label("Route times come from speed limits and road type in your map file.", 12f, SUB))
        col.addView(nCard)

        section("MAP DISPLAY")
        val dCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val prefs = getSharedPreferences("display", Context.MODE_PRIVATE)
        fun toggle(title: String, note: String, key: String, def: Boolean, apply: (Boolean) -> Unit) {
            val st = prefs.getBoolean(key, def)
            apply(st)
            val b = button("$title: " + (if (st) "On" else "Off"), false) { }
            b.setOnClickListener {
                val now = !prefs.getBoolean(key, def)
                prefs.edit().putBoolean(key, now).apply()
                apply(now)
                b.text = "$title: " + (if (now) "On" else "Off")
                map.redraw()
            }
            dCard.addView(b, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            dCard.addView(label(note, 12f, SUB).apply { setPadding(0, dp(2), 0, dp(6)) })
        }
        toggle("Lane lines", "Yellow centre line and white dashes on roads with 2+ lanes, when zoomed in.", "lanes", true) { map.showLanes = it }
        toggle("Hill shading", "Shaded relief from elevation files. Needs imported elevation.", "terrain", true) { map.showTerrain = it }
        toggle("Contour lines", "Elevation lines in feet with labels. Needs imported elevation.", "contours", true) { map.showContours = it }
        toggle("Stop sign dots", "Red dots on stop signs. Off by default.", "stops", false) { map.showStops = it }
        col.addView(dCard)

        val crashFile = java.io.File(filesDir, "crash.txt")
        if (crashFile.exists()) {
            section("LAST CRASH")
            val xCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = card()
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            val crashText = try { crashFile.readText() } catch (e: Exception) { "" }
            xCard.addView(label(crashText.take(900), 10f, SUB).apply { typeface = Typeface.MONOSPACE })
            xCard.addView(button("Copy crash text", true) {
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("crash", crashText))
                Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            xCard.addView(button("Clear crash text", false) {
                crashFile.delete()
                Toast.makeText(this, "Cleared. Reopen Settings.", Toast.LENGTH_SHORT).show()
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            col.addView(xCard)
        }

        section("VERSION")
        val vCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        vCard.addView(label("v${versionName()} · build ${versionCode()} · Night", 14f, TEXT, true))
        vCard.addView(button("Open GitHub Releases", true) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_URL)))
            } catch (e: Exception) {
                Toast.makeText(this, "No browser found", Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        vCard.addView(label("Updates install only through GitHub. The app itself stays offline.", 12f, SUB).apply { setPadding(0, dp(6), 0, 0) })
        col.addView(vCard)

        section("ELEVATION")
        val eCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        demStats = label("", 14f, TEXT)
        eCard.addView(demStats)
        eCard.addView(label("Elevation comes from SRTM .hgt tiles (name like N33W112.hgt or N33W112.hgt.gz). Pick one or many at once.", 12f, SUB).apply { setPadding(0, dp(4), 0, dp(8)) })
        eCard.addView(button("Import elevation file(s)", true) { pickDem() })
        eCard.addView(button("Delete elevation", false) {
            Dem.clear(this)
            map.redraw()
            refreshDemState()
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        col.addView(eCard)

        section("CREDITS")
        val cCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        cCard.addView(label("Map data © OpenStreetMap contributors (ODbL).", 13f, TEXT))
        cCard.addView(label("Elevation: NASA SRTM.", 13f, TEXT))
        col.addView(cCard)

        col.addView(button("Back to map", false) { showSettings(false) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
        col.addView(label(stamp(), 10f, DIM).apply { setPadding(0, dp(14), 0, 0) })

        val sv = ScrollView(this).apply {
            setBackgroundColor(NAVY)
            addView(col, ViewGroup.LayoutParams(-1, -2))
        }
        settingsView = sv
    }

    private fun buildSearch() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(NAVY)
            setPadding(dp(16), dp(40), dp(16), dp(16))
        }
        col.addView(label("Search", 22f, TEXT, true))
        col.addView(label("Address, place, street, coordinates or MGRS grid", 12f, DIM),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        searchBox = android.widget.EditText(this).apply {
            hint = "e.g. 100 Main St, coffee, 33.4484 -112.074"
            setHintTextColor(DIM)
            setTextColor(TEXT)
            textSize = 16f
            setSingleLine(true)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            background = GradientDrawable().apply { setColor(CARD); setStroke(dp(1), BORDER); cornerRadius = dp(12).toFloat() }
            setPadding(dp(14), dp(10), dp(14), dp(10))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) { removeCallbacks(searchRun); postDelayed(searchRun, 350) }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        col.addView(searchBox, LinearLayout.LayoutParams(-1, -2))
        searchNote = label("", 12f, DIM)
        col.addView(searchNote, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        searchList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sc = ScrollView(this)
        sc.addView(searchList, ViewGroup.LayoutParams(-1, -2))
        col.addView(sc, LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(button("Back to map", false) { showSearch(false) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        searchView = col
    }

    private fun showSearch(show: Boolean) {
        searchView.visibility = if (show) View.VISIBLE else View.GONE
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        if (show) {
            searchBox.requestFocus()
            imm.showSoftInput(searchBox, 0)
            searchNote.text = if (Search.hasIndex(this)) "" else "No search index yet. Re-import your map once to build it. Coordinates and MGRS work now."
        } else {
            imm.hideSoftInputFromWindow(searchBox.windowToken, 0)
        }
    }

    private fun addResult(title: String, sub: String, lat: Double, lon: Double) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener { goTo(lat, lon); setDest(lat, lon, title) }
        }
        row.addView(label(title, 15f, TEXT, true))
        row.addView(label(sub, 11f, DIM))
        searchList.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }

    private fun goTo(lat: Double, lon: Double) {
        map.follow = false
        map.centerLat = lat
        map.centerLon = lon
        if (map.mpp > 4.0 || map.mpp < 1.0) map.mpp = 2.0
        map.setMark(lat, lon)
        showSearch(false)
        showWps(false)
    }

    private fun runSearch() {
        val q = searchBox.text.toString().trim()
        val gen = ++searchGen
        searchList.removeAllViews()
        if (q.isEmpty()) { searchNote.text = ""; return }
        val c = Search.parseCoords(q)
        if (c != null) {
            addResult("Go to " + String.format("%.5f, %.5f", c.first, c.second), Mgrs.format(c.first, c.second), c.first, c.second)
        }
        if (!Search.hasIndex(this)) return
        searchNote.text = "Searching…"
        val cl = map.centerLat
        val cn = map.centerLon
        Thread {
            val hits = Search.run(this, q, cl, cn, { gen != searchGen })
            runOnUiThread {
                if (gen != searchGen) return@runOnUiThread
                searchNote.text = if (hits.isEmpty() && c == null) "No matches." else ""
                for (h in hits) {
                    val kindName = when (h.kind) { 1 -> "Place"; 2 -> "Business"; 3 -> "Address"; else -> "Street" }
                    val dist = if (h.km < 10) String.format("%.1f km", h.km) else String.format("%.0f km", h.km)
                    addResult(h.text, "$kindName · $dist from map centre · " + Mgrs.format(h.lat, h.lon), h.lat, h.lon)
                }
            }
        }.start()
    }

    private fun showSettings(show: Boolean) {
        settingsView.visibility = if (show) View.VISIBLE else View.GONE
        if (show) refreshMapState()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (importing) return
        if (nav != null) { endNav(); return }
        if (choicesView.visibility == View.VISIBLE) { closeChoices(); return }
        if (destCard.visibility == View.VISIBLE) { clearDest(); return }
        if (wpView.visibility == View.VISIBLE) showWps(false)
        else if (searchView.visibility == View.VISIBLE) showSearch(false)
        else if (settingsView.visibility == View.VISIBLE) showSettings(false) else super.onBackPressed()
    }

    private fun refreshMapState() {
        // Quick check on the main thread; the slow folder scan runs in the background.
        val any = MapStore.hasAny(this)
        map.hasMaps = any
        emptyText.visibility = if (any) View.GONE else View.VISIBLE
        map.invalidate()
        if (!any) {
            settingsStats.text = "No maps installed."
            return
        }
        settingsStats.text = "Counting maps…"
        Thread {
            val cells = MapStore.cellCount(this)
            val mb = MapStore.sizeBytes(this) / (1024 * 1024)
            val regions = MapStore.regions(this)
            runOnUiThread {
                settingsStats.text = "${regions.size} map file(s) imported · $cells cells · $mb MB\n" + regions.joinToString(", ")
            }
        }.start()
    }

    private fun updateButtons() { /* reserved for follow state */ }

    private fun recenter() {
        val l = lastLocation
        if (l != null) {
            map.centerLat = l.latitude
            map.centerLon = l.longitude
            map.follow = true
            map.clearMark()
        } else {
            Toast.makeText(this, "No GPS fix yet", Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyGrid() {
        val l = lastLocation
        if (l == null) {
            Toast.makeText(this, "No GPS fix yet", Toast.LENGTH_SHORT).show()
            return
        }
        val g = Mgrs.format(l.latitude, l.longitude)
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("MGRS", g))
        Toast.makeText(this, "Copied $g", Toast.LENGTH_SHORT).show()
    }

    // ---- location (Android's own GPS, no Google services) ----
    private fun requestLocation() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_PERM)
        } else startLocation()
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERM) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) startLocation()
            else infoText.text = "Location permission is off. Turn it on in phone settings."
        }
    }

    private var started = false
    private fun startLocation() {
        if (started) return
        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this)
            started = true
        } catch (e: SecurityException) {
            infoText.text = "Location permission is off."
        } catch (e: Exception) {
            infoText.text = "GPS is not available."
        }
    }

    override fun onLocationChanged(l: Location) {
        lastLocation = l
        map.hasFix = true
        map.myLat = l.latitude
        map.myLon = l.longitude
        map.myAccuracy = l.accuracy
        map.myBearing = if (l.hasBearing() && l.hasSpeed() && l.speed > 0.5f) l.bearing else -1f
        if (nav != null) updateNav(l)
        else if (map.follow) {
            map.centerLat = l.latitude
            map.centerLon = l.longitude
        }
        gridText.text = Mgrs.format(l.latitude, l.longitude)
        val gmf = GeomagneticField(l.latitude.toFloat(), l.longitude.toFloat(), l.altitude.toFloat(), System.currentTimeMillis())
        val dec = gmf.declination
        val decText = String.format("%.0f° %s", Math.abs(dec), if (dec >= 0) "E" else "W")
        val mph = l.speed * 2.23694f
        val ft = l.altitude * 3.28084
        val hdg = if (l.hasBearing() && l.speed > 0.5f) String.format("%03.0f°", l.bearing) else "---"
        infoText.text = String.format("Elev %,.0f ft · Heading %s · ±%.0f m · %.0f mph · declination %s", ft, hdg, l.accuracy, mph, decText)
        map.invalidate()
    }

    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    override fun onDestroy() {
        super.onDestroy()
        try {
            (getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(this)
        } catch (e: Exception) { }
    }

    // ---- elevation import ----
    private fun pickDem() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(i, REQ_DEM)
    }

    private fun refreshDemState() {
        thread {
            val n = Dem.tileCount(this)
            val mb = Dem.sizeBytes(this) / (1024 * 1024)
            runOnUiThread { demStats.text = if (n == 0) "No elevation installed." else "$n elevation tile(s) · $mb MB" }
        }
    }

    private fun startDemImport(uris: List<Uri>) {
        if (importing) return
        importing = true
        showSettings(false)
        progressView.visibility = View.VISIBLE
        thread {
            var ok = 0
            val errors = ArrayList<String>()
            for ((k, u) in uris.withIndex()) {
                val (name, _) = fileInfo(u)
                runOnUiThread { progressView.text = "Importing elevation ${k + 1} of ${uris.size}\n$name\nKeep the app open." }
                try {
                    val s = contentResolver.openInputStream(u) ?: throw Dem.DemException("Could not open $name")
                    s.use { Dem.importTile(applicationContext, name, it) }
                    ok++
                } catch (e: Dem.DemException) {
                    errors.add(e.message ?: "Failed")
                } catch (e: Exception) {
                    errors.add("$name: " + (e.message ?: e.javaClass.simpleName))
                }
            }
            runOnUiThread {
                importing = false
                progressView.visibility = View.GONE
                map.redraw()
                refreshDemState()
                val msg = "Imported $ok tile(s)" + (if (errors.isNotEmpty()) ". " + errors.first() else "")
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    // ---- waypoints ----
    private fun loadWps() {
        try {
            val f = java.io.File(filesDir, "waypoints.txt")
            if (f.exists()) wps.addAll(Route.decode(f.readText()))
        } catch (e: Exception) { }
        map.route = ArrayList(wps)
    }

    private fun saveWps() {
        try { java.io.File(filesDir, "waypoints.txt").writeText(Route.encode(wps)) } catch (e: Exception) { }
        map.route = ArrayList(wps)
    }

    private fun showWps(show: Boolean) {
        wpView.visibility = if (show) View.VISIBLE else View.GONE
        if (show) refreshWps()
    }

    private fun miles(m: Double): String = String.format("%.1f mi (%.1f km)", m / 1609.344, m / 1000.0)
    private fun feet(m: Double): String = String.format("%,d ft", Math.round(m * M2FT))

    private fun buildWps() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(NAVY)
            setPadding(dp(16), dp(40), dp(16), dp(16))
        }
        col.addView(label("Waypoints", 22f, TEXT, true))
        wpSummary = label("", 13f, SUB)
        col.addView(wpSummary, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        wpProfile = ProfileView(this)
        col.addView(wpProfile, LinearLayout.LayoutParams(-1, dp(110)))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val lp = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), dp(8), dp(3), dp(4)) }
        row.addView(button("Add my position", true) {
            val l = lastLocation
            if (l == null) Toast.makeText(this, "No GPS fix yet", Toast.LENGTH_SHORT).show() else askWpName(l.latitude, l.longitude)
        }, lp)
        row.addView(button("Add map centre", false) { askWpName(map.centerLat, map.centerLon) }, lp)
        col.addView(row)
        wpList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sc = ScrollView(this)
        sc.addView(wpList, ViewGroup.LayoutParams(-1, -2))
        col.addView(sc, LinearLayout.LayoutParams(-1, 0, 1f))
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bottom.addView(button("Clear all", false) { wps.clear(); saveWps(); refreshWps() }, lp)
        bottom.addView(button("Back to map", false) { showWps(false) }, lp)
        col.addView(bottom)
        wpView = col
    }

    private fun askWpName(lat: Double, lon: Double) {
        val et = android.widget.EditText(this).apply { setText("WP ${wps.size + 1}"); setSingleLine(true); setSelectAllOnFocus(true) }
        android.app.AlertDialog.Builder(this)
            .setTitle("Waypoint name")
            .setView(et)
            .setPositiveButton("Add") { _, _ ->
                val n = et.text.toString().trim().ifEmpty { "WP ${wps.size + 1}" }
                wps.add(Route.Wp(n, lat, lon))
                saveWps()
                refreshWps()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun refreshWps() {
        wpList.removeAllViews()
        val legs = Route.legs(wps)
        val prof = Route.profile(wps, { la, lo -> Dem.elevation(la, lo) })
        wpProfile.set(prof)
        if (wps.isEmpty()) {
            wpSummary.text = "No waypoints yet. Add your position, or move the map to a spot and add the map centre."
        } else if (prof == null) {
            wpSummary.text = "1 waypoint. Add another to draw a route."
        } else {
            val have = Dem.hasAny(this) && prof.elev.any { !it.isNaN() }
            wpSummary.text = "${wps.size} waypoints · " + miles(prof.distM) +
                (if (have) " · up ${feet(prof.upM)} · down ${feet(prof.downM)}" else " · import elevation for climb")
        }
        for ((i, w) in wps.withIndex()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = card()
                setPadding(dp(14), dp(8), dp(8), dp(8))
                setOnClickListener { goTo(w.lat, w.lon) }
            }
            val txt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            txt.addView(label("${i + 1}  ${w.name}", 15f, TEXT, true))
            val e = Dem.elevation(w.lat, w.lon)
            val sub = (if (i > 0) "leg " + miles(legs[i - 1]) + " · " else "") +
                (if (!e.isNaN()) feet(e.toDouble()) + " · " else "") + Mgrs.format(w.lat, w.lon)
            txt.addView(label(sub, 11f, DIM))
            row.addView(txt, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(button("Delete", false) { wps.removeAt(i); saveWps(); refreshWps() }.apply { minHeight = dp(36); minimumHeight = dp(36); setPadding(dp(10), 0, dp(10), 0) })
            wpList.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }
    }

    /** Elevation profile along the waypoint route. */
    inner class ProfileView(ctx: android.content.Context) : View(ctx) {
        private var p: Route.Profile? = null
        private val line = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE; strokeWidth = dp(2).toFloat(); color = AMBER
        }
        private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.argb(50, 242, 182, 50) }
        private val txt = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = DIM; textSize = dp(11).toFloat() }
        fun set(pr: Route.Profile?) { p = pr; invalidate() }
        override fun onDraw(c: android.graphics.Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val bg = GradientDrawable().apply { setColor(CARD); setStroke(dp(1), BORDER); cornerRadius = dp(12).toFloat() }
            bg.setBounds(0, 0, width, height); bg.draw(c)
            val pr = p
            if (pr == null || pr.elev.none { !it.isNaN() }) {
                c.drawText("Elevation profile appears here (2+ waypoints and elevation imported)", dp(10).toFloat(), h / 2, txt)
                return
            }
            val padL = dp(10).toFloat(); val padR = dp(10).toFloat(); val padT = dp(18).toFloat(); val padB = dp(8).toFloat()
            val span = Math.max(1f, pr.maxM - pr.minM)
            val total = Math.max(1f, pr.dist[pr.dist.size - 1])
            val path = android.graphics.Path(); var open = false; var lastX = padL
            for (i in pr.elev.indices) {
                val e = pr.elev[i]
                if (e.isNaN()) { open = false; continue }
                val x = padL + pr.dist[i] / total * (w - padL - padR)
                val y = h - padB - (e - pr.minM) / span * (h - padT - padB)
                if (!open) { path.moveTo(x, y); open = true } else path.lineTo(x, y)
                lastX = x
            }
            val area = android.graphics.Path(path)
            area.lineTo(lastX, h - padB); area.lineTo(padL, h - padB); area.close()
            c.drawPath(area, fill)
            c.drawPath(path, line)
            c.drawText(String.format("%,d ft", Math.round(pr.maxM * M2FT)), padL, padT - dp(5), txt)
            c.drawText(String.format("%,d ft", Math.round(pr.minM * M2FT)), padL, h - padB - dp(2), txt)
        }
    }

    // ---- import ----

    // ================= Driving: destination, route choices, turn-by-turn (v0.6) =================

    private val GREEN = Color.parseColor("#6FE3A0")
    private val RED = Color.parseColor("#C93B3B")
    private val SEL = Color.parseColor("#1E4FA3")

    private lateinit var destCard: LinearLayout
    private lateinit var destTitle: TextView
    private lateinit var destSub: TextView
    private lateinit var choicesView: LinearLayout
    private lateinit var choicesList: LinearLayout
    private lateinit var choicesTitle: TextView
    private lateinit var choicesNote: TextView
    private lateinit var navTop: LinearLayout
    private lateinit var navGlyph: TextView
    private lateinit var navDist: TextView
    private lateinit var navText: TextView
    private lateinit var navLanes: LinearLayout
    private lateinit var navThen: TextView
    private lateinit var navBottom: LinearLayout
    private lateinit var navEta: TextView
    private lateinit var navMin: TextView
    private lateinit var navSub: TextView
    private lateinit var speedSign: LinearLayout
    private lateinit var speedLimit: TextView
    private lateinit var speedNow: TextView

    private var destLat = 0.0
    private var destLon = 0.0
    private var destName = ""
    private var choices: List<Guidance.Nav> = emptyList()
    private var choiceSel = 0
    private var nav: Guidance.Nav? = null
    private var navRouter: Router? = null
    private var navSeg = 0
    private var offCount = 0
    private var routeGen = 0
    private var rerouting = false
    private var prevTilt = false
    private var laneFor = -1
    private var lastMan: Guidance.Maneuver? = null

    private fun leadM(): Double = getSharedPreferences("display", Context.MODE_PRIVATE).getInt("lead", 805).toDouble()
    private fun navPref(k: String): Boolean = getSharedPreferences("display", Context.MODE_PRIVATE).getBoolean(k, true)

    private fun rounded(bg: Int, r: Int): GradientDrawable = GradientDrawable().apply { setColor(bg); cornerRadius = dp(r).toFloat() }

    private fun buildNavViews() {
        // destination card
        destCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(14), dp(10), dp(14), dp(10))
            visibility = View.GONE
        }
        destTitle = label("", 16f, TEXT, true)
        destSub = label("", 12f, SUB)
        destCard.addView(destTitle)
        destCard.addView(destSub)
        val dRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val bl = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), dp(8), dp(3), 0) }
        dRow.addView(button("Routes", true) { findRoutes() }, bl)
        dRow.addView(button("Close", false) { clearDest() }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), dp(8), dp(3), 0) })
        destCard.addView(dRow)
        mapScreen.addView(destCard, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(12), 0, dp(12), dp(96)) })

        // route choices sheet
        choicesView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(CARD); setStroke(dp(1), BORDER)
                cornerRadii = floatArrayOf(dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat(), 0f, 0f, 0f, 0f)
            }
            setPadding(dp(16), dp(16), dp(16), dp(30))
            visibility = View.GONE
            isClickable = true
        }
        choicesTitle = label("Routes", 18f, TEXT, true)
        choicesView.addView(choicesTitle)
        choicesList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        choicesView.addView(choicesList)
        choicesNote = label("Times come from speed limits and road type in your offline map. No live traffic.", 12f, DIM).apply { setPadding(0, dp(8), 0, dp(4)) }
        choicesView.addView(choicesNote)
        choicesView.addView(button("Cancel", false) { closeChoices() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        mapScreen.addView(choicesView, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        // turn banner
        navTop = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(14), dp(12), dp(14), dp(12))
            visibility = View.GONE
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        navGlyph = label("↑", 40f, ACCENT, true).apply { setPadding(0, 0, dp(12), 0) }
        row.addView(navGlyph)
        val tc = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        navDist = label("", 28f, TEXT, true)
        navText = label("", 15f, SUB)
        tc.addView(navDist)
        tc.addView(navText)
        row.addView(tc, LinearLayout.LayoutParams(0, -2, 1f))
        navTop.addView(row)
        navLanes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
        navTop.addView(navLanes)
        mapScreen.addView(navTop, FrameLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(12), dp(12), 0) })
        navThen = label("", 13f, SUB).apply {
            background = card()
            setPadding(dp(10), dp(6), dp(10), dp(6))
            visibility = View.GONE
        }
        mapScreen.addView(navThen, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.TOP).apply { setMargins(0, dp(190), dp(12), 0) })

        // speed limit sign + my speed
        speedSign = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            visibility = View.GONE
        }
        val signBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply { setColor(Color.WHITE); setStroke(dp(2), NAVY); cornerRadius = dp(8).toFloat() }
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        signBox.addView(label("SPEED\nLIMIT", 9f, NAVY, true).apply { gravity = Gravity.CENTER })
        speedLimit = label("", 24f, NAVY, true).apply { gravity = Gravity.CENTER }
        signBox.addView(speedLimit)
        speedSign.addView(signBox, LinearLayout.LayoutParams(dp(58), -2))
        speedNow = label("", 13f, TEXT).apply { background = card(); setPadding(dp(10), dp(4), dp(10), dp(4)) }
        speedSign.addView(speedNow, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })
        mapScreen.addView(speedSign, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.BOTTOM).apply { setMargins(dp(14), 0, 0, dp(130)) })

        // bottom: arrival, time left, End
        navBottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = card()
            setPadding(dp(16), dp(10), dp(12), dp(10))
            visibility = View.GONE
        }
        val bc = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val tr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        navEta = label("", 24f, GREEN, true)
        navMin = label("", 24f, TEXT, true).apply { setPadding(dp(14), 0, 0, 0) }
        tr.addView(navEta); tr.addView(navMin)
        bc.addView(tr)
        navSub = label("", 12f, DIM)
        bc.addView(navSub)
        navBottom.addView(bc, LinearLayout.LayoutParams(0, -2, 1f))
        navBottom.addView(Button(this).apply {
            text = "Routes"; isAllCaps = false; setTextColor(TEXT); textSize = 14f
            background = pill(Color.TRANSPARENT, true); minHeight = dp(44); minimumHeight = dp(44); setPadding(dp(14), 0, dp(14), 0)
            setOnClickListener { endNav(); map.setMark(destLat, destLon); findRoutes() }
        }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) })
        val end = Button(this).apply {
            text = "End"; isAllCaps = false; setTextColor(Color.WHITE); textSize = 14f; typeface = Typeface.DEFAULT_BOLD
            background = rounded(RED, 12); minHeight = dp(44); minimumHeight = dp(44); setPadding(dp(18), 0, dp(18), 0)
            setOnClickListener { endNav() }
        }
        navBottom.addView(end)
        mapScreen.addView(navBottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(12), 0, dp(12), dp(26)) })
    }

    private fun setDest(lat: Double, lon: Double, name: String) {
        if (nav != null) return
        destLat = lat; destLon = lon; destName = name
        map.setMark(lat, lon)
        destTitle.text = name
        val l = lastLocation
        destSub.text = (if (l != null) Guidance.distText(Route.distance(l.latitude, l.longitude, lat, lon)) + " away · " else "") + Mgrs.format(lat, lon)
        destCard.visibility = View.VISIBLE
    }

    private fun clearDest() {
        destCard.visibility = View.GONE
        map.clearMark()
    }

    private fun newRouter(): Router = Router({ cx, cy -> MapStore.loadCell(this, cx, cy) }, MapStore.hasRoutingData(this))

    private fun findRoutes() {
        val l = lastLocation
        if (l == null) { Toast.makeText(this, "Need a GPS fix first", Toast.LENGTH_SHORT).show(); return }
        if (!map.hasMaps) { Toast.makeText(this, "Import a map first", Toast.LENGTH_SHORT).show(); return }
        val gen = ++routeGen
        destCard.visibility = View.GONE
        choicesList.removeAllViews()
        choicesTitle.text = "Finding routes…"
        choicesNote.text = "Times come from speed limits and road type in your offline map. No live traffic."
        choicesView.visibility = View.VISIBLE
        bottomBar.visibility = View.GONE
        val fLat = l.latitude; val fLon = l.longitude
        val tLat = destLat; val tLon = destLon
        val lead = leadM()
        thread {
            var err: String? = null
            var out: List<Guidance.Nav> = emptyList()
            val r = newRouter()
            try {
                val a = r.snap((fLat * 1e7).toInt(), (fLon * 1e7).toInt()) ?: throw Router.NoRoute("No road near your position.")
                val b = r.snap((tLat * 1e7).toInt(), (tLon * 1e7).toInt()) ?: throw Router.NoRoute("No road near the destination.")
                out = r.routes(a, b, 3) { gen != routeGen }.map { Guidance.build(it, { p -> r.isOneway(p) }, lead) }
            } catch (e: Router.NoRoute) {
                err = e.message
            } catch (e: OutOfMemoryError) {
                err = "Route is too long for this phone. Try a closer destination."
            } catch (e: Exception) {
                err = "Routing failed: ${e.message}"
            }
            runOnUiThread {
                if (gen != routeGen) return@runOnUiThread
                if (err != null || out.isEmpty()) {
                    choicesTitle.text = err ?: "No route found."
                    return@runOnUiThread
                }
                navRouter = r
                showChoices(out)
            }
        }
    }

    private fun showChoices(list: List<Guidance.Nav>) {
        choices = list
        choiceSel = 0
        choicesTitle.text = if (list.size == 1) "1 route" else "${list.size} routes"
        if (!MapStore.hasRoutingData(this)) choicesNote.text = "Times come from speed limits and road type in your offline map. No live traffic.\nRe-import your map once so one-way streets are used."
        prevTilt = map.tilt
        map.tilt = false
        map.choices = list
        map.choiceSel = 0
        fitChoices()
        refreshChoiceCards()
    }

    private fun refreshChoiceCards() {
        choicesList.removeAllViews()
        for (i in choices.indices) {
            val r = choices[i]
            val sel = i == choiceSel
            val cardRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    setColor(if (sel) Color.parseColor("#13284D") else Color.parseColor("#141F35"))
                    setStroke(dp(if (sel) 2 else 1), if (sel) ACCENT else BORDER)
                    cornerRadius = dp(14).toFloat()
                }
                setPadding(dp(14), dp(10), dp(12), dp(10))
                setOnClickListener { choiceSel = i; map.choiceSel = i; map.invalidate(); refreshChoiceCards() }
            }
            val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val min = Math.max(1, Math.round(r.totalS / 60.0).toInt())
            c.addView(label(if (i == 0) "$min min  · Fastest" else "$min min", 18f, TEXT, true))
            val turns = r.maneuvers.count { it.kind != Guidance.DEPART && it.kind != Guidance.ARRIVE }
            c.addView(label(Guidance.distText(r.totalM) + (if (r.via != null) " · via ${r.via}" else "") + " · $turns turns", 13f, SUB))
            cardRow.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
            if (sel) {
                cardRow.addView(button("Go", true) { startNav(r) })
            }
            choicesList.addView(cardRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
    }

    private fun fitChoices() {
        var a = Int.MAX_VALUE; var b = Int.MIN_VALUE; var c = Int.MAX_VALUE; var d = Int.MIN_VALUE
        for (r in choices) for (i in 0 until r.size) {
            if (r.lat[i] < a) a = r.lat[i]; if (r.lat[i] > b) b = r.lat[i]
            if (r.lon[i] < c) c = r.lon[i]; if (r.lon[i] > d) d = r.lon[i]
        }
        if (a > b) return
        val midLat = (a.toLong() + b) / 2e7
        val hM = (b - a) * 1e-7 * 110574.0
        val wM = (d - c) * 1e-7 * 111320.0 * Math.cos(Math.toRadians(midLat))
        val visH = map.height * 0.5   // top half: the sheet covers the bottom
        val mpp = Math.max(wM / (map.width * 0.8), hM / (visH * 0.8)).coerceIn(1.0, 600.0)
        map.follow = false
        map.mpp = mpp
        map.centerLon = (c.toLong() + d) / 2e7
        // put the routes in the upper half of the screen
        map.centerLat = midLat - (map.height * 0.22 * mpp) / 110574.0
        map.redraw()
    }

    private fun closeChoices() {
        routeGen++
        choicesView.visibility = View.GONE
        bottomBar.visibility = View.VISIBLE
        map.choices = emptyList()
        map.tilt = prevTilt
        map.redraw()
        if (nav == null) destCard.visibility = View.VISIBLE
    }

    private fun startNav(r: Guidance.Nav) {
        nav = r
        navSeg = 0; offCount = 0; laneFor = -1; lastMan = null
        choicesView.visibility = View.GONE
        destCard.visibility = View.GONE
        topCard.visibility = View.GONE
        bottomBar.visibility = View.GONE
        navTop.visibility = View.VISIBLE
        navBottom.visibility = View.VISIBLE
        map.choices = emptyList()
        map.nav = r
        map.navAlong = 0.0
        map.navMode = true
        map.tilt = navPref("drive3d")
        map.navLanes = navPref("laneGuide")
        map.follow = true
        if (map.mpp > 3.0 || map.mpp < 0.8) map.mpp = 1.6
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        lastLocation?.let { updateNav(it) }
        map.redraw()
    }

    private fun endNav() {
        nav = null
        routeGen++
        map.nav = null
        map.navMode = false
        map.heading = 0f
        map.tilt = prevTilt
        map.clearMark()
        navTop.visibility = View.GONE
        navThen.visibility = View.GONE
        navBottom.visibility = View.GONE
        speedSign.visibility = View.GONE
        topCard.visibility = View.VISIBLE
        bottomBar.visibility = View.VISIBLE
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        lastLocation?.let { map.centerLat = it.latitude; map.centerLon = it.longitude }
        map.redraw()
    }

    private fun turnTo(cur: Float, want: Float, f: Float): Float {
        var d = (want - cur) % 360f
        if (d > 180f) d -= 360f
        if (d < -180f) d += 360f
        return ((cur + d * f) % 360f + 360f) % 360f
    }

    private fun updateNav(l: Location) {
        val r = nav ?: return
        val fix = Guidance.locate(r, l.latitude, l.longitude, navSeg)
        if (fix.offM > 45 && l.accuracy < 40) offCount++ else offCount = 0
        if (offCount >= 3 && !rerouting) { reroute(l); offCount = 0 }
        navSeg = fix.seg
        val along = fix.along
        map.navAlong = along

        // heading: GPS when moving, else the road direction
        val want = if (l.hasBearing() && l.hasSpeed() && l.speed > 2f) l.bearing else Guidance.routeBearing(r, navSeg)
        map.heading = if (map.heading == 0f) want else turnTo(map.heading, want, 0.5f)
        if (map.follow) {
            // keep the car low on the screen: centre the view a little ahead of it
            val ahead = map.height * 0.2 * map.mpp
            val hr = Math.toRadians(map.heading.toDouble())
            map.centerLat = l.latitude + ahead * Math.cos(hr) / 110574.0
            map.centerLon = l.longitude + ahead * Math.sin(hr) / (111320.0 * Math.cos(Math.toRadians(l.latitude)))
        }

        if (r.totalM - along < 25) {
            Toast.makeText(this, "You have arrived", Toast.LENGTH_LONG).show()
            endNav()
            return
        }

        val m = r.next(along)
        if (m != null) {
            val d = m.at - along
            navGlyph.text = Guidance.glyph(m.kind)
            navDist.text = Guidance.distText(d)
            navText.text = m.text
            if (laneFor != m.idx) { laneFor = m.idx; if (navPref("laneGuide")) showLanes(r, m) else navLanes.removeAllViews() }
            navLanes.visibility = if (navLanes.childCount > 0 && d < 3000) View.VISIBLE else View.GONE
            val i = r.maneuvers.indexOf(m)
            val m2 = if (i >= 0 && i + 1 < r.maneuvers.size) r.maneuvers[i + 1] else null
            if (m2 != null && m2.at - m.at < 400 && m2.kind != Guidance.ARRIVE) {
                navThen.text = "Then " + Guidance.glyph(m2.kind) + " " + (m2.road ?: "")
                navThen.visibility = View.VISIBLE
            } else navThen.visibility = View.GONE
        }

        val leftS = r.totalS - r.timeAt(along)
        val eta = java.util.Date(System.currentTimeMillis() + (leftS * 1000).toLong())
        navEta.text = android.text.format.DateFormat.getTimeFormat(this).format(eta)
        navMin.text = "${Math.max(1, Math.round(leftS / 60.0).toInt())} min"
        navSub.text = "arrival · " + Guidance.distText(r.totalM - along) + " · " + Mgrs.format(l.latitude, l.longitude)

        val p = r.polyAt(along)
        val limit = p?.speed ?: 0
        speedNow.text = String.format("%.0f mph", l.speed * 2.23694f)
        speedLimit.text = limit.toString()
        speedSign.visibility = View.VISIBLE
        (speedLimit.parent as View).visibility = if (limit in 5..90) View.VISIBLE else View.GONE
        map.invalidate()
    }

    /** Lane boxes: OSM turn:lanes at the maneuver when the map has them, else rightmost/leftmost lane. */
    private fun showLanes(r: Guidance.Nav, m: Guidance.Maneuver) {
        navLanes.removeAllViews()
        if (m.kind == Guidance.ARRIVE || m.kind == Guidance.DEPART) return
        val k = m.idx
        val pLat = r.lat[k]; val pLon = r.lon[k]
        val inPoly = r.poly[maxOf(0, k - 1)] ?: return
        val oneway = navRouter?.isOneway(inPoly) ?: inPoly.oneway
        var marks: BooleanArray? = null
        var turns: List<String>? = null
        try {
            val cx = Math.floorDiv(pLon, MapStore.CELL_E7); val cy = Math.floorDiv(pLat, MapStore.CELL_E7)
            val b0 = k - 1
            val inB = if (b0 >= 0) Math.atan2((pLon - r.lon[b0]) * Math.cos(Math.toRadians(pLat / 1e7)), (pLat - r.lat[b0]).toDouble()) else 0.0
            for (q in MapStore.loadDetail(this, cx, cy)) {
                if (q.type != MapStore.T_ARROW || q.lat.size < 2) continue
                val t = q.name ?: continue
                if (Router.metres(q.lat[1], q.lon[1], pLat, pLon) > 40) continue
                val ab = Math.atan2((q.lon[1] - q.lon[0]) * Math.cos(Math.toRadians(pLat / 1e7)), (q.lat[1] - q.lat[0]).toDouble())
                var dd = Math.abs(ab - inB) % (2 * Math.PI)
                if (dd > Math.PI) dd = 2 * Math.PI - dd
                if (dd > Math.PI / 4) continue
                marks = Guidance.lanesFor(t, m.kind)
                turns = t.split('|')
                break
            }
        } catch (e: Exception) { }
        val mk = marks ?: Guidance.lanesFallback(inPoly, oneway, m.side)
        if (mk.isEmpty() || mk.none { it }) return
        for (i in mk.indices) {
            val on = mk[i]
            val glyph = turns?.getOrNull(i)?.let { tok ->
                val ks = Arrows.kinds(tok)
                when {
                    ks.contains(Arrows.LEFT) -> "←"; ks.contains(Arrows.RIGHT) -> "→"
                    ks.contains(Arrows.SLIGHT_LEFT) -> "↖"; ks.contains(Arrows.SLIGHT_RIGHT) -> "↗"
                    else -> "↑"
                }
            } ?: if (on) Guidance.glyph(if (m.side == 0) Guidance.STRAIGHT else m.kind) else "↑"
            val box = label(glyph, 18f, if (on) Color.WHITE else Color.parseColor("#5C6B85"), on).apply {
                gravity = Gravity.CENTER
                background = rounded(if (on) SEL else Color.parseColor("#172238"), 8)
            }
            navLanes.addView(box, LinearLayout.LayoutParams(0, dp(36), 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
    }

    private fun reroute(l: Location) {
        val rt = navRouter ?: newRouter()
        rerouting = true
        val gen = ++routeGen
        Toast.makeText(this, "Rerouting…", Toast.LENGTH_SHORT).show()
        val fLat = l.latitude; val fLon = l.longitude
        val tLat = destLat; val tLon = destLon
        val lead = leadM()
        thread {
            var out: Guidance.Nav? = null
            try {
                val a = rt.snap((fLat * 1e7).toInt(), (fLon * 1e7).toInt())
                val b = rt.snap((tLat * 1e7).toInt(), (tLon * 1e7).toInt())
                if (a != null && b != null) out = Guidance.build(rt.route(a, b) { gen != routeGen }, { p -> rt.isOneway(p) }, lead)
            } catch (e: Throwable) { }
            runOnUiThread {
                rerouting = false
                if (gen != routeGen || nav == null || out == null) return@runOnUiThread
                nav = out; map.nav = out; navSeg = 0; laneFor = -1
                map.invalidate()
            }
        }
    }

    private fun pickFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(i, REQ_PICK)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            startImport(uri)
        }
        if (requestCode == REQ_DEM && resultCode == RESULT_OK) {
            val uris = ArrayList<Uri>()
            val cd = data?.clipData
            if (cd != null) for (i in 0 until cd.itemCount) uris.add(cd.getItemAt(i).uri)
            else data?.data?.let { uris.add(it) }
            if (uris.isNotEmpty()) startDemImport(uris)
        }
    }

    private fun fileInfo(uri: Uri): Pair<String, Long> {
        var name = "map"
        var size = -1L
        val c: Cursor? = contentResolver.query(uri, null, null, null, null)
        c?.use {
            if (it.moveToFirst()) {
                val ni = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val si = it.getColumnIndex(OpenableColumns.SIZE)
                if (ni >= 0) name = it.getString(ni) ?: name
                if (si >= 0 && !it.isNull(si)) size = it.getLong(si)
            }
        }
        return Pair(name, size)
    }

    private fun startImport(uri: Uri) {
        if (importing) return
        importing = true
        val (name, size) = fileInfo(uri)
        showSettings(false)
        progressView.text = "Importing $name…\nThis can take several minutes for a big file.\nKeep the app open."
        progressView.visibility = View.VISIBLE
        thread {
            var message = ""
            var result: PbfImporter.Result? = null
            try {
                val imp = PbfImporter(applicationContext) { msg ->
                    runOnUiThread { progressView.text = "Importing $name\n$msg\nKeep the app open." }
                }
                val stream = contentResolver.openInputStream(uri) ?: throw PbfImporter.ImportException("Could not open the file.")
                result = stream.use { imp.import(it, name, size) }
                message = "Imported ${result.ways} roads and trails"
            } catch (e: PbfImporter.ImportException) {
                message = e.message ?: "Import failed"
            } catch (e: OutOfMemoryError) {
                message = "Ran out of memory. Try a smaller region."
            } catch (e: Exception) {
                message = "Import failed: " + (e.message ?: e.javaClass.simpleName)
            }
            runOnUiThread {
                importing = false
                progressView.visibility = View.GONE
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                map.clearCache()
                refreshMapState()
                val r = result
                if (r != null) {
                    map.centerLat = r.centerLat
                    map.centerLon = r.centerLon
                    map.follow = false
                    map.mpp = 8.0
                    map.invalidate()
                }
            }
        }
    }
}
