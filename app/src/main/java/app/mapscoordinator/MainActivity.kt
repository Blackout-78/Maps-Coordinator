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
        const val REQ_PHOTO = 4
        const val M2FT = 3.28084
        const val RELEASES_URL = "https://github.com/Blackout-78/Maps-Coordinator/releases"
        val BG get() = Pal.of("#F2EFE9", "#0B0B0D")
        val CARD get() = Pal.card
        val BORDER get() = Pal.of("#CCCCCC", "#34343A")
        val TEXT get() = Pal.ink
        val SUB get() = Pal.of("#444444", "#C4C4C9")
        val DIM get() = Pal.of("#666666", "#9A9AA0")
        val ACCENT = Color.parseColor("#9E1B1B")
        val DOWNLOAD_URL = "https://download.geofabrik.de/north-america/us.html"
        /** Launch symbols and their plain words, shown in the button guide. */
        val GUIDE = listOf("≡" to "Open menu", "➜" to "Plan route", "◎" to "Center map", "2D" to "Change view",
            "+" to "Zoom in", "−" to "Zoom out", "N" to "Face north")
    }

    private lateinit var map: MapView
    private lateinit var root: FrameLayout
    private lateinit var gridText: TextView
    private lateinit var infoText: TextView
    private lateinit var settingsView: View
    private lateinit var settingsStats: TextView
    private lateinit var progressView: TextView
    private lateinit var mapScreen: FrameLayout
    private lateinit var searchPill: View
    private lateinit var compass: CompassView
    private lateinit var scaleBar: ScaleView
    private lateinit var viewButton: Button
    private lateinit var gridPill: TextView
    private lateinit var magTag: TextView
    private lateinit var posTag: TextView
    private lateinit var gridButton: Button
    private lateinit var photoButton: Button
    private lateinit var photoTag: TextView
    private lateinit var photoStats: TextView
    private var posOpen = false
    private lateinit var menuView: View
    private lateinit var mapsView: LinearLayout
    private lateinit var mapsList: LinearLayout
    private lateinit var mapsSub: TextView
    private lateinit var mapsClose: Button
    private lateinit var guideView: LinearLayout
    private lateinit var routeStart: Button
    private lateinit var routeChips: LinearLayout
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

    private fun stamp(): String = "v${versionName()}"

    private fun card(): GradientDrawable = GradientDrawable().apply {
        setColor(CARD)
        setStroke(dp(1), BORDER)
        cornerRadius = dp(12).toFloat()
    }

    private fun button(label: String, primary: Boolean, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(if (primary) Color.WHITE else Pal.redText)
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        background = GradientDrawable().apply {
            setColor(if (primary) ACCENT else CARD)
            if (!primary) setStroke(dp(1), Pal.redText)
            cornerRadius = dp(8).toFloat()
        }
        stateListAnimator = null
        minHeight = dp(48)
        minimumHeight = dp(48)
        setPadding(dp(16), 0, dp(16), 0)
        setOnClickListener { onClick() }
    }

    /** White sheet that rises from the bottom, with a red line on top. */
    private fun sheet(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val white = GradientDrawable().apply {
            setColor(CARD)
            val r = dp(18).toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        background = white
        setPadding(dp(18), dp(14), dp(18), dp(16))
        isClickable = true
        visibility = View.GONE
    }

    /** Red title bar used by every full screen. */
    private fun header(title: String, sub: TextView? = null): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(ACCENT)
        setPadding(dp(20), dp(28), dp(20), dp(18))
        addView(label(title, 26f, Color.WHITE, true))
        if (sub != null) addView(sub)
    }

    /** Status bar matches the top of what is showing. */
    @Suppress("DEPRECATION")
    private fun bars() {
        val redTop = nav != null || listOf(settingsView, searchView, wpView, menuView, mapsView).any { it.visibility == View.VISIBLE }
        window.statusBarColor = if (redTop) ACCENT else BG
        val v = window.decorView
        v.systemUiVisibility = if (redTop || Pal.night) v.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            else v.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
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
        window.navigationBarColor = Color.BLACK
        Pal.night = Pal.isNight(resources.configuration)   // before any view is built

        root = FrameLayout(this)
        root.setBackgroundColor(BG)

        mapScreen = FrameLayout(this)
        map = MapView(this)
        map.onUserPan = { updateButtons() }
        mapScreen.addView(map, FrameLayout.LayoutParams(-1, -1))

        buildNavViews()
        map.onLongPress = { la, lo -> setDest(la, lo, "Dropped pin") }
        map.onView = {
            compass.bearingUp = map.bearingUp()
            scaleBar.mpp = map.mpp
            val want = if (map.tilt) "Show 2D" else "Show 3D"
            if (viewButton.text.toString() != want) viewButton.text = want
        }
        root.addView(mapScreen, FrameLayout.LayoutParams(-1, -1))

        buildMenu()
        root.addView(menuView, FrameLayout.LayoutParams(-1, -1))
        menuView.visibility = View.GONE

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

        buildMapList()
        root.addView(mapsView, FrameLayout.LayoutParams(-1, -1))
        mapsView.visibility = View.GONE

        // import progress overlay
        progressView = label("", 16f, TEXT, true).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(Pal.of("#F2F2EFE9", "#F20B0B0D"))
            visibility = View.GONE
            setOnClickListener { }
        }
        root.addView(progressView, FrameLayout.LayoutParams(-1, -1))

        setContentView(root)
        refreshMapState()
        refreshDemState()
        loadPhotos()
        if (!MapStore.hasAny(this)) showMapList(true) else openRegion(null)
        bars()
        requestLocation()
    }

    private fun roundButton(t: String, fill: Int, ink: Int, onClick: () -> Unit): Button = Button(this).apply {
        text = t
        setTextColor(ink)
        textSize = 22f
        isAllCaps = false
        stateListAnimator = null
        background = GradientDrawable().apply { setColor(fill); setStroke(dp(1), Pal.ring); cornerRadius = dp(26).toFloat() }
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(0, 0, 0, 0)
        setOnClickListener { onClick() }
    }

    private fun squareButton(t: String, onClick: () -> Unit): Button = roundButton(t, CARD, Pal.redText, onClick).apply {
        background = GradientDrawable().apply { setColor(CARD); setStroke(dp(1), Pal.ring); cornerRadius = dp(8).toFloat() }
    }

    /** Compass, menu, directions, scale bar, view, zoom and center: the same place on every map screen. */
    private fun buildControls(): FrameLayout {
        val box = FrameLayout(this)
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        photoTag = label("", 11f, TEXT, true).apply {
            background = rounded(CARD, 4); setPadding(dp(8), dp(2), dp(8), dp(2))
            visibility = View.GONE
        }
        left.addView(photoTag, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(6) })
        left.addView(label(stamp(), 11f, SUB).apply {
            background = rounded(CARD, 4); setPadding(dp(8), dp(2), dp(8), dp(2))
        }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(8) })
        val row = LinearLayout(this)
        row.addView(squareButton("≡") { showMenu(true) }, LinearLayout.LayoutParams(dp(52), dp(52)))
        row.addView(squareButton("➜") { planRoute() }, LinearLayout.LayoutParams(dp(52), dp(52)).apply { leftMargin = dp(8) })
        left.addView(row, LinearLayout.LayoutParams(-2, -2))   // default width would cut off the second button
        box.addView(left, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { leftMargin = dp(12) })

        scaleBar = ScaleView(this)
        box.addView(scaleBar, FrameLayout.LayoutParams(dp(92), dp(34), Gravity.BOTTOM or Gravity.START).apply { leftMargin = dp(130) })

        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        viewButton = roundButton("Show 3D", CARD, Pal.redText) {
            if (!map.tilt && map.mpp < 0.4) map.mpp = 0.4   // closer than this the 3D view is mostly empty ground
            map.tilt = !map.tilt
        }.apply { textSize = 13f; typeface = Typeface.DEFAULT_BOLD }
        val r1 = LinearLayout(this)
        r1.addView(viewButton, LinearLayout.LayoutParams(dp(86), dp(48)))
        r1.addView(roundButton("+", CARD, Pal.redText) { map.zoomBy(1.6) }, LinearLayout.LayoutParams(dp(52), dp(52)).apply { leftMargin = dp(8) })
        val r2 = LinearLayout(this)
        r2.addView(roundButton("◎", ACCENT, Color.WHITE) { recenter() }, LinearLayout.LayoutParams(dp(52), dp(52)))
        r2.addView(roundButton("−", CARD, Pal.redText) { map.zoomBy(1 / 1.6) }, LinearLayout.LayoutParams(dp(52), dp(52)).apply { leftMargin = dp(12) })
        right.addView(r1, LinearLayout.LayoutParams(-2, -2))
        right.addView(r2, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })
        box.addView(right, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { rightMargin = dp(12) })

        gridButton = roundButton("", CARD, Pal.redText) { setGrid(!map.showGrid) }.apply { textSize = 13f; typeface = Typeface.DEFAULT_BOLD }
        right.addView(gridButton, 0, LinearLayout.LayoutParams(dp(86), dp(40)).apply { bottomMargin = dp(10); rightMargin = dp(60) })
        setGrid(getSharedPreferences("display", Context.MODE_PRIVATE).getBoolean("grid", true))

        posTag = label("", 13f, Pal.redText, true).apply {
            background = GradientDrawable().apply { setColor(CARD); setStroke(dp(1), ACCENT); cornerRadius = dp(16).toFloat() }
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { posOpen = !posOpen; showPosition() }
        }
        showPosition()
        // just above the zoom buttons, in the middle; the open tag grows upward
        box.addView(posTag, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(178) })
        return box
    }

    private fun setPhoto(on: Boolean) {
        map.photo = on && Photos.ready
        photoButton.text = if (map.photo) "Show map" else "Show photo"
        photoTag.text = "Photo set ${Photos.year}"
        photoTag.visibility = if (map.photo && Photos.year.isNotEmpty()) View.VISIBLE else View.GONE
        if (Photos.ready) getSharedPreferences("display", Context.MODE_PRIVATE).edit().putBoolean("photo", on).apply()
    }

    private fun loadPhotos() {
        Photos.open(this)
        setPhoto(getSharedPreferences("display", Context.MODE_PRIVATE).getBoolean("photo", true))
        val all = Photos.files(this)
        val gb = all.sumOf { it.length() } / 1e9
        photoStats.text = if (Photos.ready) "Photo files on this phone: ${all.size} · ${"%.1f".format(gb)} GB" else "No photos added."
    }

    private fun pickPhoto() {
        Toast.makeText(this, "Pick the photo files (.mbtiles). Press and hold to pick several.", Toast.LENGTH_LONG).show()
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"; putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(i, REQ_PHOTO)
    }

    private fun startPhotoImport(uris: List<Uri>) {
        progressView.text = "Adding photos…"
        progressView.visibility = View.VISIBLE
        thread {
            var error: String? = null
            for ((n, uri) in uris.withIndex()) {
                runOnUiThread { progressView.text = "Adding photos… file ${n + 1} of ${uris.size}" }
                error = addPhotoFile(uri)
                if (error != null) break
            }
            runOnUiThread {
                progressView.visibility = View.GONE
                if (error != null) Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                else getSharedPreferences("display", Context.MODE_PRIVATE).edit().putBoolean("photo", true).apply()
                loadPhotos()
            }
        }
    }

    /** Copies one photo file into the app, under its own name so adding it again replaces it. Null when it worked. */
    private fun addPhotoFile(uri: Uri): String? {
        var name = "photos"
        var size = 0L
        contentResolver.query(uri, null, null, null, null)?.use {
            if (it.moveToFirst()) {
                val n = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                val z = it.getColumnIndex(android.provider.OpenableColumns.SIZE)
                if (n >= 0) name = it.getString(n) ?: name
                if (z >= 0) size = it.getLong(z)
            }
        }
        name = name.removeSuffix(".mbtiles").replace(Regex("[^A-Za-z0-9._-]"), "_") + ".mbtiles"
        val dir = Photos.folder(this)
        if (dir.usableSpace < size + 200_000_000L) return "Not enough free space for $name."
        val part = java.io.File(dir, "$name.part")
        return try {
            contentResolver.openInputStream(uri)!!.use { input -> part.outputStream().use { input.copyTo(it, 1 shl 16) } }
            if (!Photos.isPhotoFile(part)) "$name is not a photo file."
            else if (part.renameTo(java.io.File(dir, name))) null else "Could not save $name."
        } catch (e: Exception) {
            "Could not add $name. Check free space."
        } finally {
            part.delete()
        }
    }

    private fun setGrid(on: Boolean) {
        map.showGrid = on
        gridButton.text = if (on) "Hide grid" else "Show grid"
        getSharedPreferences("display", Context.MODE_PRIVATE).edit().putBoolean("grid", on).apply()
    }

    /** The position tag: the grid; tap it for latitude and longitude. Both follow the GPS. */
    private fun showPosition() {
        val l = lastLocation
        posTag.text = when {
            l == null -> "Waiting for GPS…"
            posOpen -> Mgrs.short(l.latitude, l.longitude) + "\n" + Mgrs.latLon(l.latitude, l.longitude)
            else -> Mgrs.short(l.latitude, l.longitude)
        }
    }

    private fun planRoute() {
        if (nav != null) { endNav(); map.setMark(destLat, destLon); findRoutes() }
        else if (choicesView.visibility != View.VISIBLE && guideView.visibility != View.VISIBLE) {
            if (destCard.visibility == View.VISIBLE) findRoutes() else showSearch(true)
        }
    }

    // ---- menu ----
    private fun buildMenu() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG); isClickable = true }
        col.addView(header("Menu"))
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)) }
        val pos = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = card(); setPadding(dp(14), dp(10), dp(14), dp(10)) }
        pos.addView(label("My position (MGRS)", 12f, DIM, true))
        gridText = label("Waiting for GPS…", 20f, TEXT, true).apply { setTypeface(Typeface.MONOSPACE, Typeface.BOLD) }
        pos.addView(gridText)
        infoText = label("Go outside for the first GPS lock.", 12f, SUB)
        pos.addView(infoText)
        body.addView(pos)
        for ((t, act) in listOf<Pair<String, () -> Unit>>(
            "Copy grid" to { copyGrid() },
            "Open saved points" to { showMenu(false); showWps(true) },
            "Open map list" to { showMenu(false); showMapList(true) },
            "Open settings" to { showMenu(false); showSettings(true) },
            "Close menu" to { showMenu(false) }
        )) body.addView(button(t, t != "Close menu", act), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        col.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        menuView = col
    }

    private fun showMenu(show: Boolean) {
        menuView.visibility = if (show) View.VISIBLE else View.GONE
        bars()
    }

    // ---- map list (first screen when no map is on the phone) ----
    private fun buildMapList() {
        mapsView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG); isClickable = true }
        mapsSub = label("First start: add at least one state", 14f, Color.WHITE)
        mapsView.addView(header("Choose your map", mapsSub))
        mapsList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(10)) }
        mapsView.addView(ScrollView(this).apply { addView(mapsList) }, LinearLayout.LayoutParams(-1, 0, 1f))
        val foot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(8), dp(14), dp(10)) }
        foot.addView(button("Open download page", true) { openWeb(DOWNLOAD_URL) })
        foot.addView(label("Download in your browser, then tap Import file", 13f, SUB).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) })
        mapsClose = button("Close map list", false) { showMapList(false) }
        foot.addView(mapsClose, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        foot.addView(label(stamp(), 11f, SUB).apply { setPadding(0, dp(8), 0, 0) })
        mapsView.addView(foot)
    }

    private fun showMapList(show: Boolean) {
        mapsView.visibility = if (show) View.VISIBLE else View.GONE
        if (show) refreshMapList()
        bars()
    }

    private fun refreshMapList() {
        val files = MapStore.regions(this)
        val any = files.isNotEmpty()
        mapsSub.text = if (any) "Add a state or open one" else "First start: add at least one state"
        mapsClose.visibility = if (any) View.VISIBLE else View.GONE
        mapsList.removeAllViews()
        val ready = LinkedHashMap<String, String>()   // card title -> file name
        for (f in files) ready[States.of(f) ?: f] = f
        for (name in (ready.keys.sorted() + States.ALL).distinct()) {   // added maps first
            val file = ready[name]
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = card()
                setPadding(dp(16), dp(12), dp(14), dp(12))
            }
            val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            words.addView(label(name, 17f, TEXT, true))
            words.addView(label(if (file != null) "Ready on this phone" else "Not added", 13f, DIM))
            row.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(
                if (file != null) button("Open map", true) { openRegion(file); showMapList(false) }
                else button("Import file", false) { pickFile() },
                LinearLayout.LayoutParams(dp(120), -2))
            mapsList.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
    }

    /** Puts a map on screen. null: the last one added. */
    private fun openRegion(file: String?) {
        val f = java.io.File(MapStore.dir(this), "regions.txt")
        if (!f.exists()) return
        val line = f.readLines().filter { it.isNotBlank() }.let { all -> all.lastOrNull { file == null || it.startsWith("$file|") } } ?: return
        val v = line.split('|')
        if (v.size < 5) return
        val box = v.subList(1, 5).map { it.toDoubleOrNull() ?: return }
        val l = lastLocation
        // Stay on my position when it is inside this map.
        if (l != null && l.latitude in box[0]..box[2] && l.longitude in box[1]..box[3]) { recenter(); return }
        if (file == null && map.hasFix) return
        map.centerLat = (box[0] + box[2]) / 2
        map.centerLon = (box[1] + box[3]) / 2
        map.follow = file == null
        map.mpp = if (file == null) MapView.DEFAULT_MPP else 8.0   // a file just picked: show the whole area
        map.redraw()
    }

    private fun openWeb(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, "No browser found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildSettings() {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(header("Settings"))
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        page.addView(col)

        fun section(t: String) = col.addView(label(t, 11f, DIM, true).apply { setPadding(0, dp(18), 0, dp(6)) })

        val vCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        vCard.addView(label("Maps Coordinator", 18f, TEXT, true))
        vCard.addView(label("Version ${versionName()} (build ${versionCode()})", 13f, DIM))
        col.addView(vCard)
        val gap = { LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) } }
        col.addView(button("Open map list", true) { showSettings(false); showMapList(true) }, gap())
        col.addView(button("Open GitHub Releases", true) { openWeb(RELEASES_URL) }, gap())
        col.addView(button("Close settings", true) { showSettings(false) }, gap())

        section("MAPS")
        val mapsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        settingsStats = label("", 14f, TEXT)
        mapsCard.addView(settingsStats)
        mapsCard.addView(label("Maps come from a file you choose. The app has no internet permission.", 12f, SUB).apply { setPadding(0, dp(4), 0, dp(8)) })
        mapsCard.addView(button("Delete all maps", false) {
            MapStore.clear(this)
            map.clearCache()
            refreshMapState()
            Toast.makeText(this, "Maps deleted", Toast.LENGTH_SHORT).show()
        })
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
        navToggle("Lane guidance", "Lane boxes under the turn banner, and the red line drawn in the lane you need.", "laneGuide")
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
        nCard.addView(label("How far before an exit or turn the red line slides into the lane you need.", 12f, SUB).apply { setPadding(0, dp(2), 0, dp(6)) })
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
        toggle("Lane lines", "Yellow centre line and grey dashes on roads with 2+ lanes, when zoomed in.", "lanes", true) { map.showLanes = it }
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

        section("AERIAL PHOTOS")
        val aCard = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = card(); setPadding(dp(14), dp(12), dp(14), dp(12)) }
        photoStats = label("No photos added.", 14f, TEXT, true)
        aCard.addView(photoStats)
        aCard.addView(label("Photos: USDA and USGS, The National Map.", 12f, SUB).apply { setPadding(0, dp(4), 0, dp(8)) })
        aCard.addView(button("Import photo files", true) { showSettings(false); pickPhoto() })
        aCard.addView(button("Delete photos", false) { Photos.close(); Photos.folder(this).deleteRecursively(); loadPhotos() },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        col.addView(aCard)

        section("CREDITS")
        val cCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        cCard.addView(label("Map data © OpenStreetMap contributors (ODbL).", 13f, TEXT))
        cCard.addView(label("Elevation: NASA SRTM.", 13f, TEXT))
        col.addView(cCard)


        val sv = ScrollView(this).apply {
            setBackgroundColor(BG)
            isClickable = true
            addView(page, ViewGroup.LayoutParams(-1, -2))
        }
        // version tag sits in its own strip bottom-left, so scrolling text never runs under it
        settingsView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            isClickable = true
            addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(label(stamp(), 11f, SUB).apply { setPadding(dp(16), dp(6), dp(16), dp(8)) })
        }
    }

    private fun buildSearch() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            isClickable = true
            setPadding(dp(16), dp(20), dp(16), dp(16))
        }
        col.addView(label("Search place or address", 22f, Pal.redText, true))
        col.addView(label("Name, address, coordinates or MGRS grid", 12f, DIM),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        searchBox = android.widget.EditText(this).apply {
            hint = "e.g. 100 Main St, coffee, 33.4484, -112.074"
            setHintTextColor(DIM)
            setTextColor(TEXT)
            textSize = 16f
            setSingleLine(true)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH or
                android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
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
        col.addView(button("Close search", false) { showSearch(false) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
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
        bars()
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
        bars()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (importing) return
        if (mapsView.visibility == View.VISIBLE) { if (MapStore.hasAny(this)) showMapList(false) else super.onBackPressed(); return }
        if (menuView.visibility == View.VISIBLE) { showMenu(false); return }
        if (wpView.visibility == View.VISIBLE) { showWps(false); return }
        if (searchView.visibility == View.VISIBLE) { showSearch(false); return }
        if (settingsView.visibility == View.VISIBLE) { showSettings(false); return }
        if (guideView.visibility == View.VISIBLE) { closeGuide(); return }
        if (nav != null) { endNav(); return }
        if (choicesView.visibility == View.VISIBLE) { closeChoices(); return }
        if (destCard.visibility == View.VISIBLE) { clearDest(); return }
        super.onBackPressed()
    }

    private fun refreshMapState() {
        // Quick check on the main thread; the slow folder scan runs in the background.
        val any = MapStore.hasAny(this)
        map.hasMaps = any
        if (mapsView.visibility == View.VISIBLE) refreshMapList()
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
            map.northUp = false
            if (map.mpp > MapView.DEFAULT_MPP) map.mpp = MapView.DEFAULT_MPP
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
            else {
                infoText.text = "Location permission is off. Turn it on in phone settings."
                Toast.makeText(this, infoText.text, Toast.LENGTH_LONG).show()
            }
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
        gridPill.text = "GRID " + gridText.text
        val gmf = GeomagneticField(l.latitude.toFloat(), l.longitude.toFloat(), l.altitude.toFloat(), System.currentTimeMillis())
        val dec = gmf.declination
        val decText = String.format("%.0f° %s", Math.abs(dec), if (dec >= 0) "E" else "W")
        compass.declination = dec
        magTag.text = "MN $decText"
        magTag.visibility = View.VISIBLE
        showPosition()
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

    /** Keeps the spot on the map when the screen is rebuilt for light/dark. */
    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putDoubleArray("view", doubleArrayOf(map.centerLat, map.centerLon, map.mpp))
        out.putBoolean("tilt", map.tilt)
        out.putBoolean("follow", map.follow)
    }

    override fun onRestoreInstanceState(saved: Bundle) {
        super.onRestoreInstanceState(saved)
        val v = saved.getDoubleArray("view") ?: return
        map.centerLat = v[0]; map.centerLon = v[1]; map.mpp = v[2]
        map.follow = saved.getBoolean("follow")
        map.tilt = saved.getBoolean("tilt")
    }

    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        restyleIfDue()
    }

    /** Rebuild in the new colors after the phone switches light/dark. Waits while that would lose a route or an import. */
    private fun restyleIfDue() {
        if (Pal.isNight(resources.configuration) != Pal.night && !importing && nav == null && choices.isEmpty()) recreate()
    }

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
        bars()
    }

    private fun miles(m: Double): String = String.format("%.1f mi (%.1f km)", m / 1609.344, m / 1000.0)
    private fun feet(m: Double): String = String.format("%,d ft", Math.round(m * M2FT))

    private fun buildWps() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            isClickable = true
            setPadding(dp(16), dp(20), dp(16), dp(16))
        }
        col.addView(label("Saved points", 22f, Pal.redText, true))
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
        bottom.addView(button("Close points", false) { showWps(false) }, lp)
        col.addView(bottom)
        wpView = col
    }

    private fun askWpName(lat: Double, lon: Double) {
        val et = android.widget.EditText(this).apply { setText("WP ${wps.size + 1}"); setSingleLine(true); setSelectAllOnFocus(true) }
        android.app.AlertDialog.Builder(this)
            .setTitle("Name this point")
            .setView(et)
            .setPositiveButton("Save point") { _, _ ->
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
            wpSummary.text = "No saved points yet. Add your position, or move the map to a spot and add the map centre."
        } else if (prof == null) {
            wpSummary.text = "1 point. Add another to draw a line between them."
        } else {
            val have = Dem.hasAny(this) && prof.elev.any { !it.isNaN() }
            wpSummary.text = "${wps.size} points · " + miles(prof.distM) +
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
            style = android.graphics.Paint.Style.STROKE; strokeWidth = dp(2).toFloat(); color = ACCENT
        }
        private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.argb(50, 158, 27, 27) }
        private val txt = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = DIM; textSize = dp(11).toFloat() }
        fun set(pr: Route.Profile?) { p = pr; invalidate() }
        override fun onDraw(c: android.graphics.Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val bg = GradientDrawable().apply { setColor(CARD); setStroke(dp(1), BORDER); cornerRadius = dp(12).toFloat() }
            bg.setBounds(0, 0, width, height); bg.draw(c)
            val pr = p
            if (pr == null || pr.elev.none { !it.isNaN() }) {
                c.drawText("Elevation profile appears here (2+ points and elevation)", dp(10).toFloat(), h / 2, txt)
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

    private lateinit var destCard: LinearLayout
    private lateinit var navLine: View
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
        // ---- top: turn banner, lane boxes, search pill, compass, grid, speed ----
        val top = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        navTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(ACCENT)
            setPadding(dp(22), dp(16), dp(16), dp(16))
            visibility = View.GONE
            isClickable = true
        }
        navGlyph = label("↑", 44f, Color.WHITE, true).apply { setPadding(0, 0, dp(18), 0) }
        navTop.addView(navGlyph)
        val tc = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        navDist = label("", 28f, Color.WHITE, true)
        navText = label("", 15f, Color.WHITE)
        tc.addView(navDist)
        tc.addView(navText)
        navTop.addView(tc, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(navTop, LinearLayout.LayoutParams(-1, -2))
        navLanes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; visibility = View.GONE }
        top.addView(navLanes, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { setColor(CARD); setStroke(dp(1), Pal.ring); cornerRadius = dp(26).toFloat() }
            setPadding(dp(12), dp(10), dp(12), dp(10))
            elevation = dp(3).toFloat()
            defaultFocusHighlightEnabled = false   // the system draws it as a square over the round bar
            setOnClickListener { showSearch(true) }
        }
        pill.addView(View(this).apply { background = rounded(ACCENT, 15) }, LinearLayout.LayoutParams(dp(30), dp(30)))
        pill.addView(label("Search place or address", 16f, DIM).apply { setPadding(dp(14), 0, 0, 0) })
        top.addView(pill, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(14), dp(14), dp(14), 0) })
        searchPill = pill

        val under = FrameLayout(this)
        val lcol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        compass = CompassView(this).apply { setOnClickListener { map.northUp = true } }
        lcol.addView(compass, LinearLayout.LayoutParams(dp(58), dp(58)))
        magTag = label("", 11f, TEXT, true).apply {
            background = rounded(CARD, 4); setPadding(dp(6), dp(2), dp(6), dp(2))
            visibility = View.GONE
        }
        lcol.addView(magTag, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        gridPill = label("GRID …", 13f, TEXT, true).apply {
            background = card()
            setPadding(dp(14), dp(8), dp(14), dp(8))
            visibility = View.GONE
            setOnClickListener { copyGrid() }
        }
        lcol.addView(gridPill, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })
        under.addView(lcol, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.TOP))

        speedSign = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END; visibility = View.GONE }
        speedLimit = label("", 22f, TEXT, true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(CARD); setStroke(dp(5), ACCENT); cornerRadius = dp(30).toFloat() }
        }
        speedSign.addView(speedLimit, LinearLayout.LayoutParams(dp(60), dp(60)))
        speedNow = label("", 13f, TEXT, true).apply { background = card(); setPadding(dp(10), dp(4), dp(10), dp(4)) }
        speedSign.addView(speedNow, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })
        navThen = label("", 13f, TEXT, true).apply { background = card(); setPadding(dp(10), dp(6), dp(10), dp(6)); visibility = View.GONE }
        speedSign.addView(navThen, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })
        val rcol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        photoButton = roundButton("Show photo", CARD, Pal.redText) {
            if (Photos.ready) setPhoto(!map.photo) else pickPhoto()
        }.apply { textSize = 13f; typeface = Typeface.DEFAULT_BOLD }
        rcol.addView(speedSign, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(10) })   // no margin while hidden
        rcol.addView(photoButton, LinearLayout.LayoutParams(dp(108), dp(42)))
        under.addView(rcol, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.TOP))
        top.addView(under, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(14), dp(12), dp(14), 0) })
        mapScreen.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // ---- bottom: map controls sit above whichever panel is open ----
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bottom.addView(buildControls(), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        // place card
        destCard = sheet().apply { setPadding(dp(18), 0, dp(18), dp(16)) }
        val handle = FrameLayout(this).apply { setOnClickListener { clearDest() } }
        handle.addView(View(this).apply { background = rounded(Color.parseColor("#BBBBBB"), 3) }, FrameLayout.LayoutParams(dp(48), dp(5), Gravity.CENTER))
        destCard.addView(handle, LinearLayout.LayoutParams(-1, dp(24)))
        destTitle = label("", 19f, TEXT, true)
        destSub = label("", 13f, SUB)
        destCard.addView(destTitle)
        destCard.addView(destSub)
        val dRow = LinearLayout(this)
        dRow.addView(button("Start route", true) { findRoutes() }, LinearLayout.LayoutParams(0, -2, 1f))
        dRow.addView(button("Save point", false) { askWpName(destLat, destLon) }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12) })
        destCard.addView(dRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        bottom.addView(destCard)

        // route card
        choicesView = sheet()
        choicesTitle = label("", 22f, Pal.redText, true)
        choicesView.addView(choicesTitle)
        choicesNote = label("", 13f, SUB)
        choicesView.addView(choicesNote)
        choicesList = LinearLayout(this)
        routeChips = choicesList
        choicesView.addView(choicesList, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        val rRow = LinearLayout(this)
        routeStart = button("Start route", true) { startRoute() }
        rRow.addView(routeStart, LinearLayout.LayoutParams(0, -2, 1f))
        rRow.addView(button("Clear route", false) { closeChoices(); clearDest() }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12) })
        choicesView.addView(rRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        bottom.addView(choicesView)

        // button guide, shown before driving starts
        guideView = sheet()
        guideView.addView(label("Button guide", 19f, Pal.redText, true))
        val cols = LinearLayout(this)
        for (part in GUIDE.chunked(4)) {
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            for ((sym, word) in part) {
                val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                row.addView(label(sym, 14f, Pal.redText, true).apply {
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply { setColor(CARD); setStroke(dp(1), Pal.ring); cornerRadius = dp(16).toFloat() }
                }, LinearLayout.LayoutParams(dp(32), dp(32)))
                row.addView(label(word, 15f, TEXT, true).apply { setPadding(dp(10), 0, 0, 0) })
                col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            }
            cols.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        }
        guideView.addView(cols)
        val gRow = LinearLayout(this)
        gRow.addView(button("Start driving", true) { guideView.visibility = View.GONE; startNav(choices[choiceSel]) }, LinearLayout.LayoutParams(0, -2, 1f))
        gRow.addView(button("Hide guide", false) {
            getSharedPreferences("display", Context.MODE_PRIVATE).edit().putBoolean("guideOff", true).apply()
            closeGuide()
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12) })
        guideView.addView(gRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        bottom.addView(guideView)

        // trip bar
        navBottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(CARD)
            setPadding(dp(22), dp(14), dp(18), dp(14))
            visibility = View.GONE
            isClickable = true
        }
        val bc = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        navMin = label("", 26f, Pal.redText, true)
        navSub = label("", 13f, SUB)
        bc.addView(navMin)
        bc.addView(navSub)
        navBottom.addView(bc, LinearLayout.LayoutParams(0, -2, 1f))
        navBottom.addView(button("End route", true) { endNav() })
        bottom.addView(View(this).apply { setBackgroundColor(ACCENT); visibility = View.GONE }, LinearLayout.LayoutParams(-1, dp(3)))
        navLine = bottom.getChildAt(bottom.childCount - 1)
        bottom.addView(navBottom)
        mapScreen.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
    }

    private fun startRoute() {
        if (choices.isEmpty()) return
        if (getSharedPreferences("display", Context.MODE_PRIVATE).getBoolean("guideOff", false)) startNav(choices[choiceSel])
        else { choicesView.visibility = View.GONE; guideView.visibility = View.VISIBLE }
    }

    private fun closeGuide() {
        guideView.visibility = View.GONE
        choicesView.visibility = View.VISIBLE
    }

    private fun setDest(lat: Double, lon: Double, name: String) {
        if (nav != null) return
        if (choicesView.visibility == View.VISIBLE || guideView.visibility == View.VISIBLE) closeChoices()
        destLat = lat; destLon = lon; destName = name
        map.setMark(lat, lon)
        destTitle.text = name
        val l = lastLocation
        val where = if (l != null) {
            val b = Math.toDegrees(Math.atan2((lon - l.longitude) * Math.cos(Math.toRadians(l.latitude)), lat - l.latitude))
            Guidance.distText(Route.distance(l.latitude, l.longitude, lat, lon)) + String.format(" · bearing %03.0f°", (b + 360) % 360) + "\n"
        } else ""
        destSub.text = where + "MGRS: " + Mgrs.format(lat, lon)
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
        choicesNote.text = "My location to $destName"
        routeStart.visibility = View.GONE
        guideView.visibility = View.GONE
        choices = emptyList()
        map.choices = emptyList()
        prevTilt = map.tilt
        choicesView.visibility = View.VISIBLE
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
        routeStart.visibility = View.VISIBLE
        map.choices = list
        map.choiceSel = 0
        fitChoices()
        map.tilt = map.mpp <= 20.0   // tilted preview for town-sized trips
        refreshChoiceCards()
    }

    private fun refreshChoiceCards() {
        val r = choices[choiceSel]
        fun minutes(n: Guidance.Nav) = Math.max(1, Math.round(n.totalS / 60.0).toInt())
        choicesTitle.text = "${minutes(r)} min · " + Guidance.distText(r.totalM)
        choicesNote.text = "My location to $destName" + (if (r.via != null) " · via ${r.via}" else "") +
            (if (!MapStore.hasRoutingData(this)) "\nRe-import your map once so one-way streets are used." else "")
        routeChips.removeAllViews()
        if (choices.size > 1) for (i in choices.indices) {
            val chip = button("${minutes(choices[i])} min", i == choiceSel) {
                choiceSel = i; map.choiceSel = i; map.invalidate(); refreshChoiceCards()
            }
            routeChips.addView(chip, LinearLayout.LayoutParams(0, dp(40), 1f).apply { if (i > 0) leftMargin = dp(8) })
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
        val visH = map.height * 0.34   // the card and buttons cover the bottom
        val mpp = Math.max(wM / (map.width * 0.75), hM / visH).coerceIn(1.0, 600.0)
        map.follow = false
        map.mpp = mpp
        map.centerLon = (c.toLong() + d) / 2e7
        map.centerLat = midLat - (map.height * 0.14 * mpp) / 110574.0
        map.redraw()
    }

    private fun closeChoices() {
        routeGen++
        choicesView.visibility = View.GONE
        guideView.visibility = View.GONE
        choices = emptyList()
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
        searchPill.visibility = View.GONE
        gridPill.visibility = View.VISIBLE
        posTag.visibility = View.GONE   // the drive screen has its own grid pill
        gridButton.visibility = View.GONE   // keep the route uncovered while driving
        navLine.visibility = View.VISIBLE
        map.northUp = false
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
        bars()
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
        navLanes.visibility = View.GONE
        navLanes.removeAllViews()
        navBottom.visibility = View.GONE
        navLine.visibility = View.GONE
        speedSign.visibility = View.GONE
        gridPill.visibility = View.GONE
        posTag.visibility = View.VISIBLE   // the drive screen has its own grid pill
        gridButton.visibility = View.VISIBLE   // keep the route uncovered while driving
        searchPill.visibility = View.VISIBLE
        map.northUp = false
        bars()
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        lastLocation?.let { map.centerLat = it.latitude; map.centerLon = it.longitude }
        map.redraw()
        restyleIfDue()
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
        navMin.text = "${Math.max(1, Math.round(leftS / 60.0).toInt())} min"
        navSub.text = Guidance.distText(r.totalM - along) + " · arrive " + android.text.format.DateFormat.getTimeFormat(this).format(eta)

        val p = r.polyAt(along)
        val limit = p?.speed ?: 0
        speedNow.text = String.format("%.0f mph", l.speed * 2.23694f)
        speedLimit.text = limit.toString()
        speedSign.visibility = View.VISIBLE
        speedLimit.visibility = if (limit in 5..90) View.VISIBLE else View.GONE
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
            val box = label(glyph, 18f, Color.WHITE, on).apply {
                gravity = Gravity.CENTER
                background = rounded(if (on) ACCENT else Color.parseColor("#444444"), 6)
            }
            navLanes.addView(box, LinearLayout.LayoutParams(dp(if (mk.size > 6) 40 else 56), dp(44)).apply { setMargins(dp(3), 0, dp(3), 0) })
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
        if (requestCode == REQ_PHOTO && resultCode == RESULT_OK) {
            val clip = data?.clipData
            val uris = if (clip != null) (0 until clip.itemCount).map { clip.getItemAt(it).uri } else listOfNotNull(data?.data)
            if (uris.isNotEmpty()) startPhotoImport(uris)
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
