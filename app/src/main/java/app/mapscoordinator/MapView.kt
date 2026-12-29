package app.mapscoordinator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.max

/** Night-style map. North is up, except while driving (heading up). Pan with one finger, zoom with two. */
class MapView(ctx: Context) : View(ctx) {

    companion object {
        /** Metres per pixel. The default shows a 0.25 mi scale bar; buildings and place names start at about 500 ft, numbers at 200 ft. */
        const val DEFAULT_MPP = 1.9
        const val PLACES_MPP = 1.2
        const val NUMBERS_MPP = 0.5
    }

    var centerLat = 33.4484
    var centerLon = -112.0740
    var mpp = DEFAULT_MPP // metres per pixel
    var follow = true
    var showStops = false
    var showTerrain = true
    var showContours = true
    var tilt = false
        set(t) { field = t; bmp = null; fbmp = null; mapDirty = true; invalidate() }
    /** Aerial photo background. Street names are then drawn upright on top of it. */
    var photo = false
        set(v) { field = v; bmp = null; fbmp = null; mapDirty = true; invalidate() }
    @Volatile private var namesOnTop = false   // read by the render thread
    var showGrid = true
        set(v) { field = v; invalidate() }
    var route: List<Route.Wp> = emptyList()
        set(r) { field = r; invalidate() }
    private val tiltPitch = 40f   // gentle enough that the ground reaches the top of the screen
    private val cam = android.graphics.Camera()
    private val tiltM = Matrix()
    private val terrainPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val contourLabels = ArrayList<FloatArray>()
    /** Text for the tilted view: kept as map points and drawn upright on the screen. b is the second end of a street. */
    private class Tag(val text: String, val house: Boolean, val aLat: Double, val aLon: Double, val bLat: Double, val bLon: Double)
    private var tags: List<Tag> = emptyList()
    private val newTags = ArrayList<Tag>()   // render thread only
    private val glyph = Path()
    private val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Pal.ink; typeface = Typeface.DEFAULT_BOLD }
    private val routePath = Path()
    init { Dem.use(ctx) }
    var showLanes = true

    // ---- driving (v0.6) ----
    /** Heading-up driving view: the map turns so travel is up the screen. */
    var navMode = false
    /** Degrees clockwise from north that point up the screen (only in navMode). */
    var heading = 0f
    var nav: Guidance.Nav? = null
    /** Distance already driven along nav; the line is drawn only ahead of this. */
    var navAlong = 0.0
    /** Route choices shown before driving. The selected one is blue. */
    var choices: List<Guidance.Nav> = emptyList()
    var choiceSel = 0
    var choiceTags = true
    /** Draw the driving line in the lane (false: on the road centre). */
    var navLanes = true
    var onLongPress: ((Double, Double) -> Unit)? = null
    private val navPath = Path()
    private val navPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val navFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
    private fun hd(): Float = if (navMode && !northUp) heading else 0f
    fun bearingUp(): Float = hd()
    @Volatile private var upX = 0f
    @Volatile private var upY = -1f
    private var bmpHeading = 0f
    fun redraw() { mapDirty = true; invalidate() }
    private val lanePathY = Path()
    private val lanePathW = Path()
    var hasMark = false
    var markLat = 0.0
    var markLon = 0.0
    fun setMark(lat: Double, lon: Double) { markLat = lat; markLon = lon; hasMark = true; invalidate() }
    fun clearMark() { hasMark = false; invalidate() }
    var hasFix = false
    var myLat = 0.0
    var myLon = 0.0
    var myBearing = -1f
    var myAccuracy = 0f
    var onUserPan: (() -> Unit)? = null
    /** Called after each frame so the compass and scale bar can follow. */
    var onView: (() -> Unit)? = null
    /** Driving with north held at the top (compass tapped). */
    var northUp = false
        set(v) { field = v; redraw() }
    var hasMaps = false
        set(v) { field = v; mapDirty = true; if (!v) bmp = null; invalidate() }
    private var interacting = false

    private val cache = object : LinkedHashMap<Long, List<MapStore.Poly>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<MapStore.Poly>>?): Boolean = size > 120
    }
    private val loading = HashSet<Long>()
    private val dcache = object : LinkedHashMap<Long, List<MapStore.Poly>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<MapStore.Poly>>?): Boolean = size > 48
    }
    private val dloading = HashSet<Long>()
    @Volatile private var overview: List<MapStore.Poly>? = null
    @Volatile private var ovLoading = false
    @Volatile private var rMpp = 4.0
    private var bmp: Bitmap? = null
    private var fbmp: Bitmap? = null
    private var fLat = 0.0
    private var fLon = 0.0
    private var fMpp = 1.0
    private val farFactor = 5.0
    private var bmpLat = 0.0
    private var bmpLon = 0.0
    private var bmpMpp = 1.0
    @Volatile private var rendering = false
    @Volatile private var mapDirty = true
    private val renderExec = Executors.newSingleThreadExecutor()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val gpsPath = Path()
    private val gpsFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dirtyRun = Runnable { mapDirty = true; invalidate() }
    private fun postDirty() { removeCallbacks(dirtyRun); postDelayed(dirtyRun, 150) }
    private val exec = Executors.newSingleThreadExecutor()

    private val bg = Pal.of("#EEEBE8", "#0B0B0D")
    private val red = Pal.of("#9E1B1B", "#D32F2F")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Pal.of("#444444", "#B0B0B5")
        textSize = 15f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
    }
    private val path = Path()

    private val casings = intArrayOf(
        Pal.of("#C24E6B", "#4A1F28"), Pal.of("#C97F2E", "#46311C"), Pal.of("#C2B544", "#3D3A1E"),
        Pal.of("#BBBBBB", "#26262A"), Pal.of("#BBBBBB", "#26262A"), Pal.of("#BBBBBB", "#26262A")
    )
    private val roadFill = intArrayOf(
        Pal.of("#E892A2", "#8A3A48"), Pal.of("#FFA648", "#7A5230"), Pal.of("#F6E85E", "#6B6430"),
        Pal.of("#FFFFFF", "#47474D"), Pal.of("#FFFFFF", "#47474D"), Pal.of("#FFFFFF", "#47474D")
    )
    private val widthM = floatArrayOf(14f, 11f, 9f, 8f, 7f, 4f)

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, sdx: Float, sdy: Float): Boolean {
            val cosLat = cos(Math.toRadians(centerLat))
            // screen drag -> map drag (the map may be turned while driving)
            val r = Math.toRadians(hd().toDouble())
            val dx = (sdx * Math.cos(r) - sdy * Math.sin(r)).toFloat()
            val dy = (sdx * Math.sin(r) + sdy * Math.cos(r)).toFloat()
            centerLon += dx * mpp / (111320.0 * cosLat)
            centerLat -= dy * mpp / 110574.0 * (if (tilt) 1.75 else 1.0)
            if (follow) { follow = false; onUserPan?.invoke() }
            invalidate()
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (navMode) return
            val pt = floatArrayOf(e.x, e.y)
            if (tilt) {
                val inv = Matrix()
                if (!tiltMatrix(width.toFloat(), height.toFloat()).invert(inv)) return
                inv.mapPoints(pt)
            }
            val lat = centerLat - (pt[1] - height / 2f) * mpp / 110574.0
            val lon = centerLon + (pt[0] - width / 2f) * mpp / (111320.0 * cos(Math.toRadians(centerLat)))
            onLongPress?.invoke(lat, lon)
        }
    })
    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            mpp = (mpp / d.scaleFactor).coerceIn(0.1, 600.0)
            invalidate()
            return true
        }
    })

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> interacting = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { interacting = false; invalidate() }
        }
        scaler.onTouchEvent(e)
        if (!scaler.isInProgress) gestures.onTouchEvent(e)
        return true
    }

    fun zoomBy(f: Double) {
        mpp = (mpp / f).coerceIn(0.1, 600.0)
        invalidate()
    }

    fun clearCache() {
        synchronized(cache) { cache.clear() }
        loading.clear()
        synchronized(dcache) { dcache.clear() }
        dloading.clear()
        overview = null
        ovLoading = false
        bmp = null
        mapDirty = true
        invalidate()
    }


    private fun getCell(cx: Int, cy: Int): List<MapStore.Poly>? {
        val key = (cy.toLong() shl 32) or (cx.toLong() and 0xFFFFFFFFL)
        synchronized(cache) {
            val c = cache[key]
            if (c != null) return c
            if (loading.add(key)) {
                val appCtx = context.applicationContext
                exec.execute {
                    val polys = try { MapStore.loadCell(appCtx, cx, cy) } catch (t: Throwable) {
                        synchronized(cache) { cache.clear() }
                        emptyList<MapStore.Poly>()
                    }
                    synchronized(cache) { cache[key] = polys; loading.remove(key) }
                    postDirty()
                }
            }
        }
        return null
    }

    private fun getDetail(cx: Int, cy: Int): List<MapStore.Poly>? {
        val key = (cy.toLong() shl 32) or (cx.toLong() and 0xFFFFFFFFL)
        synchronized(dcache) {
            val c = dcache[key]
            if (c != null) return c
            if (dloading.add(key)) {
                val appCtx = context.applicationContext
                exec.execute {
                    val polys = try { MapStore.loadDetail(appCtx, cx, cy) } catch (t: Throwable) {
                        synchronized(dcache) { dcache.clear() }
                        emptyList<MapStore.Poly>()
                    }
                    synchronized(dcache) { dcache[key] = polys; dloading.remove(key) }
                    postDirty()
                }
            }
        }
        return null
    }

    private fun getOverview(): List<MapStore.Poly>? {
        val o = overview
        if (o != null) return o
        if (!ovLoading) {
            ovLoading = true
            val appCtx = context.applicationContext
            exec.execute {
                val list = try {
                    if (!java.io.File(MapStore.dir(appCtx), "overview.t").exists() && MapStore.hasAny(appCtx)) MapStore.buildOverview(appCtx)
                    MapStore.loadOverview(appCtx)
                } catch (t: Throwable) { emptyList<MapStore.Poly>() }
                overview = list
                postDirty()
            }
        }
        return null
    }

    private fun drawOverview(c: Canvas) {
        val ov = getOverview()
        if (ov == null) {
            c.drawText("Preparing the zoomed-out view (one time)…", fw / 2, fh / 2, textPaint)
            return
        }
        if (ov.isEmpty()) {
            c.drawText("No major roads in this map", fw / 2, fh / 2, textPaint)
            return
        }
        val byType = Array(4) { ArrayList<MapStore.Poly>() }
        val places = ArrayList<MapStore.Poly>()
        for (p in ov) {
            if (!visible(p)) continue
            if (p.type <= 3) {
                if (p.type == 3 && rMpp > 60) continue
                if (p.type == 2 && rMpp > 160) continue
                byType[p.type].add(p)
            } else if (p.type == MapStore.T_PLACE) places.add(p)
        }
        val wd = floatArrayOf(3.5f, 2.6f, 2f, 1.4f)
        for (t in intArrayOf(3, 2, 1, 0)) {
            drawLines(c, byType[t], casings[t], wd[t] * dens + 2f, null)
            drawLines(c, byType[t], roadFill[t], wd[t] * dens, null)
        }
        placed.clear()
        drawPlaces(c, places)
    }

    // ---- labels ----
    private val dens = resources.displayMetrics.scaledDensity
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Pal.ink
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.LEFT
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Pal.of("#FFFFFF", "#0B0B0D")
        typeface = Typeface.DEFAULT_BOLD
        style = Paint.Style.STROKE
        strokeWidth = 4f
        strokeJoin = Paint.Join.ROUND
        textAlign = Paint.Align.LEFT
    }
    private val placed = ArrayList<RectF>()
    private val usedNames = ArrayList<Triple<String, Float, Float>>()
    private var fw = 0f
    private var fh = 0f
    private var fcLat = 0.0
    private var fcLon = 0.0
    private var fkx = 1.0
    private var vMinLat = 0
    private var vMaxLat = 0
    private var vMinLon = 0
    private var vMaxLon = 0

    private fun visible(p: MapStore.Poly): Boolean =
        p.maxLat >= vMinLat && p.minLat <= vMaxLat && p.maxLon >= vMinLon && p.minLon <= vMaxLon
    private var fky = 1.0

    private fun sx(lon: Int): Float = (fw / 2 + (lon - fcLon) * fkx).toFloat()
    private fun sy(lat: Int): Float = (fh / 2 - (lat - fcLat) * fky).toFloat()

    private fun free(r: RectF): Boolean {
        for (q in placed) if (RectF.intersects(q, r)) return false
        placed.add(r)
        return true
    }

    private fun setSize(sp: Float) {
        labelPaint.textSize = sp * dens
        haloPaint.textSize = sp * dens
    }

    private fun maxMppForName(t: Int): Double = when (t) {
        0, 1, 2 -> 25.0
        3 -> 15.0
        4 -> 8.0
        else -> 3.0
    }

    private fun drawStreetNames(c: Canvas, polys: List<MapStore.Poly>) {
        setSize(12f)
        val ts = labelPaint.textSize
        for (p in polys) {
            if (placed.size > 400) break
            val name = p.name ?: continue
            if (p.type > MapStore.T_TRAIL || rMpp > maxMppForName(p.type)) continue
            val n = p.lat.size
            if (n < 2) continue
            val tw = labelPaint.measureText(name)
            val px = FloatArray(n) { sx(p.lon[it]) }
            val py = FloatArray(n) { sy(p.lat[it]) }
            val spot = Labels.place(px, py, n, fw, fh, tw, ts) ?: continue
            var dup = false
            for (u in usedNames) if (u.first == name && hypot(u.second - spot.midX, u.third - spot.midY) < 260f) { dup = true; break }
            if (dup) continue
            if (!free(RectF(spot.left, spot.top, spot.right, spot.bottom))) continue
            usedNames.add(Triple(name, spot.midX, spot.midY))
            path.reset()
            path.moveTo(spot.xs[0], spot.ys[0])
            for (k in 1 until spot.n) path.lineTo(spot.xs[k], spot.ys[k])
            c.drawTextOnPath(name, path, spot.hOffset, ts * 0.35f, haloPaint)
            c.drawTextOnPath(name, path, spot.hOffset, ts * 0.35f, labelPaint)
        }
    }

    /** Remember what to write on the tilted view. Positions are lat/lon (times 1e7). */
    private fun collectTags(roads: List<MapStore.Poly>, detail: List<MapStore.Poly>, cLat: Double, cLon: Double, kx: Double, ky: Double, w: Float, h: Float) {
        for (p in roads) {
            val name = p.name ?: continue
            if (p.type > MapStore.T_TRAIL || rMpp > maxMppForName(p.type)) continue
            for (i in 1 until p.lat.size) {
                if (newTags.size >= 800) return
                val x = sx(p.lon[i - 1] / 2 + p.lon[i] / 2); val y = sy(p.lat[i - 1] / 2 + p.lat[i] / 2)   // halves: two Arizona longitudes overflow an Int
                if (x < 0 || x > w || y < 0 || y > h) continue
                if (hypot((p.lon[i] - p.lon[i - 1]) * kx, (p.lat[i] - p.lat[i - 1]) * ky) < 60.0) continue
                newTags.add(Tag(name, false, p.lat[i - 1].toDouble(), p.lon[i - 1].toDouble(), p.lat[i].toDouble(), p.lon[i].toDouble()))
            }
        }
        if (rMpp > NUMBERS_MPP) return
        for (p in detail) {
            if (newTags.size >= 2500) return
            val name = p.name ?: continue
            if (p.type != MapStore.T_HOUSE && p.type != MapStore.T_BUILD) continue
            val lat = p.lat.average(); val lon = p.lon.average()
            val x = (w / 2 + (lon - cLon) * kx).toFloat(); val y = (h / 2 - (lat - cLat) * ky).toFloat()
            if (x < 0 || x > w || y < 0 || y > h) continue
            newTags.add(Tag(name, true, lat, lon, lat, lon))
        }
    }

    /** Street names and house numbers, upright and full size on top of the tilted map. */
    private fun drawTags(c: Canvas, w: Float, h: Float, cLat: Double, cLon: Double, kx: Double, ky: Double) {
        val m = if (tilt) Matrix(tiltMatrix(w, h)) else Matrix()
        m.preRotate(-hd(), w / 2, h / 2)
        val turn = Matrix().apply { setRotate(-hd(), w / 2, h / 2) }
        val pt = FloatArray(4)
        // screen spots of both ends; false when off screen or behind the eye
        fun project(t: Tag): Boolean {
            pt[0] = (w / 2 + (t.aLon - cLon) * kx).toFloat(); pt[1] = (h / 2 - (t.aLat - cLat) * ky).toFloat()
            pt[2] = (w / 2 + (t.bLon - cLon) * kx).toFloat(); pt[3] = (h / 2 - (t.bLat - cLat) * ky).toFloat()
            val flat = pt.copyOf()
            turn.mapPoints(flat)
            if (flat[1] > h * 1.3f || flat[3] > h * 1.3f) return false
            m.mapPoints(pt)
            val x = (pt[0] + pt[2]) / 2; val y = (pt[1] + pt[3]) / 2
            return x > 0 && x < w && y > 0 && y < h
        }
        val used = ArrayList<RectF>()
        if (hasFix) {
            val me = floatArrayOf((w / 2 + (myLon * 1e7 - cLon) * kx).toFloat(), (h / 2 - (myLat * 1e7 - cLat) * ky).toFloat())
            m.mapPoints(me)
            used.add(RectF(me[0] - 20f * dens, me[1] - 20f * dens, me[0] + 20f * dens, me[1] + 20f * dens))
        }
        fun clear(r: RectF): Boolean {
            for (q in used) if (RectF.intersects(q, r)) return false
            used.add(r)
            return true
        }
        labelPaint.textAlign = Paint.Align.CENTER
        haloPaint.textAlign = Paint.Align.CENTER
        fun write(text: String, x: Float, y: Float) {
            c.drawText(text, x, y + labelPaint.textSize * 0.35f, haloPaint)
            c.drawText(text, x, y + labelPaint.textSize * 0.35f, labelPaint)
        }
        setSize(13f)
        val named = HashSet<String>()
        for (t in tags) {
            if (t.house || t.text in named || !project(t)) continue
            val x = (pt[0] + pt[2]) / 2; val y = (pt[1] + pt[3]) / 2
            var a = Math.toDegrees(kotlin.math.atan2((pt[3] - pt[1]).toDouble(), (pt[2] - pt[0]).toDouble())).toFloat()
            if (a > 90f) a -= 180f
            if (a < -90f) a += 180f
            val tw = labelPaint.measureText(t.text)
            val box = RectF(-tw / 2, -labelPaint.textSize / 2, tw / 2, labelPaint.textSize / 2)
            Matrix().apply { setRotate(a); postTranslate(x, y) }.mapRect(box)
            if (!clear(box)) continue
            named.add(t.text)
            c.save()
            c.rotate(a, x, y)
            write(t.text, x, y)
            c.restore()
        }
        setSize(11f)
        for (t in tags) {
            if (!t.house || !project(t)) continue
            val x = pt[0]; val y = pt[1]
            val tw = labelPaint.measureText(t.text)
            if (clear(RectF(x - tw / 2, y - labelPaint.textSize / 2, x + tw / 2, y + labelPaint.textSize / 2))) write(t.text, x, y)
        }
        labelPaint.textAlign = Paint.Align.LEFT
        haloPaint.textAlign = Paint.Align.LEFT
    }

    private fun poiColor(cat: Int): Int = when (cat) {
        1 -> Color.parseColor("#E8884A")
        2 -> Color.parseColor("#5AB0E8")
        3 -> Color.parseColor("#E8D24A")
        4 -> Color.parseColor("#A98AE8")
        5 -> Color.parseColor("#E85A7A")
        else -> Color.parseColor("#8AA0C0")
    }

    private fun drawBusinesses(c: Canvas, polys: List<MapStore.Poly>) {
        setSize(11f)
        val ts = labelPaint.textSize
        for (p in polys) {
            if (p.type != MapStore.T_POI) continue
            val x = sx(p.lon[0]); val y = sy(p.lat[0])
            if (x < -20 || x > fw + 20 || y < -20 || y > fh + 20) continue
            val name = p.name ?: continue
            val tw = labelPaint.measureText(name)
            val r = RectF(x - 6f * dens, y - ts, x + 10f * dens + tw, y + ts / 2)
            if (!free(r)) continue
            fillPaint.color = poiColor(p.lanes)
            c.drawCircle(x, y, 5f * dens, fillPaint)
            c.drawText(name, x + 8f * dens, y + ts * 0.35f, haloPaint)
            c.drawText(name, x + 8f * dens, y + ts * 0.35f, labelPaint)
        }
    }

    private fun drawHouseNumbers(c: Canvas, polys: List<MapStore.Poly>) {
        setSize(10f)
        val ts = labelPaint.textSize
        labelPaint.textAlign = Paint.Align.CENTER
        haloPaint.textAlign = Paint.Align.CENTER
        for (p in polys) {
            val name = p.name ?: continue
            if (p.type != MapStore.T_HOUSE && p.type != MapStore.T_BUILD) continue
            var ax = 0.0; var ay = 0.0
            for (i in p.lat.indices) { ax += sx(p.lon[i]); ay += sy(p.lat[i]) }
            val x = (ax / p.lat.size).toFloat(); val y = (ay / p.lat.size).toFloat()
            if (x < 0 || x > fw || y < 0 || y > fh) continue
            val tw = labelPaint.measureText(name)
            val r = RectF(x - tw / 2, y - ts / 2, x + tw / 2, y + ts / 2)
            if (!free(r)) continue
            c.drawText(name, x, y + ts * 0.35f, haloPaint)
            c.drawText(name, x, y + ts * 0.35f, labelPaint)
        }
        labelPaint.textAlign = Paint.Align.LEFT
        haloPaint.textAlign = Paint.Align.LEFT
    }

    private fun drawPlaces(c: Canvas, polys: List<MapStore.Poly>) {
        val maxMpp = doubleArrayOf(0.0, 700.0, 300.0, 120.0, 40.0, 25.0)
        val sizes = floatArrayOf(0f, 20f, 17f, 15f, 13f, 12f)
        labelPaint.textAlign = Paint.Align.CENTER
        haloPaint.textAlign = Paint.Align.CENTER
        for (p in polys.sortedBy { it.lanes }) {
            val rank = p.lanes
            val name = p.name ?: continue
            if (rank < 1 || rank > 5 || rMpp > maxMpp[rank]) continue
            setSize(sizes[rank])
            val x = sx(p.lon[0]); val y = sy(p.lat[0])
            if (x < 0 || x > fw || y < 0 || y > fh) continue
            val tw = labelPaint.measureText(name)
            val ts = labelPaint.textSize
            val r = RectF(x - tw / 2, y - ts, x + tw / 2, y + ts / 2)
            if (!free(r)) continue
            c.drawText(name, x, y, haloPaint)
            c.drawText(name, x, y, labelPaint)
        }
        labelPaint.textAlign = Paint.Align.LEFT
        haloPaint.textAlign = Paint.Align.LEFT
    }

    private fun renderMap(c: Canvas, bw: Float, bh: Float, cenLat: Double, cenLon: Double, m: Double, head: Float = 0f) {
        rMpp = m
        c.drawColor(bg)
        // Heading-up: draw in a frame turned by the heading. w,h become that frame's box around the bitmap.
        var w = bw; var h = bh
        val hr = Math.toRadians(head.toDouble())
        upX = Math.sin(hr).toFloat(); upY = -Math.cos(hr).toFloat()
        if (head != 0f) {
            val cs = abs(Math.cos(hr)).toFloat(); val sn = abs(Math.sin(hr)).toFloat()
            w = bw * cs + bh * sn; h = bw * sn + bh * cs
            c.save()
            c.rotate(-head, bw / 2, bh / 2)
            c.translate((bw - w) / 2, (bh - h) / 2)
        }
        renderMapInner(c, w, h, cenLat, cenLon)
        if (head != 0f) c.restore()
    }

    private fun renderMapInner(c: Canvas, w: Float, h: Float, cenLat: Double, cenLon: Double) {
        val cosLat = cos(Math.toRadians(cenLat))
        val cLat = cenLat * 1e7
        val cLon = cenLon * 1e7
        val kx = 1e-7 * 111320.0 * cosLat / rMpp
        val ky = 1e-7 * 110574.0 / rMpp
        fw = w; fh = h; fcLat = cLat; fcLon = cLon; fkx = kx; fky = ky
        placed.clear(); usedNames.clear();

        val halfLon = (w / 2 * rMpp) / (111320.0 * cosLat) * 1e7
        val halfLat = (h / 2 * rMpp) / 110574.0 * 1e7
        vMinLat = (cLat - halfLat - 2000).toInt(); vMaxLat = (cLat + halfLat + 2000).toInt()
        vMinLon = (cLon - halfLon - 2000).toInt(); vMaxLon = (cLon + halfLon + 2000).toInt()
        val cx0 = Math.floorDiv((cLon - halfLon).toLong(), MapStore.CELL_E7.toLong()).toInt()
        val cx1 = Math.floorDiv((cLon + halfLon).toLong(), MapStore.CELL_E7.toLong()).toInt()
        val cy0 = Math.floorDiv((cLat - halfLat).toLong(), MapStore.CELL_E7.toLong()).toInt()
        val cy1 = Math.floorDiv((cLat + halfLat).toLong(), MapStore.CELL_E7.toLong()).toInt()
        val tooWide = (cx1 - cx0 + 1).toLong() * (cy1 - cy0 + 1) > 100

        if (hasMaps && !tooWide) {
            val byType = Array(15) { ArrayList<MapStore.Poly>() }
            val bridges = ArrayList<MapStore.Poly>()
            for (cy in cy0..cy1) for (cx in cx0..cx1) {
                val polys = getCell(cx, cy) ?: continue
                for (p in polys) {
                    if (!visible(p)) continue
                    if (p.type == MapStore.T_TRAIL && rMpp > PLACES_MPP) continue
                    if (p.type == MapStore.T_SERVICE && rMpp > 12) continue
                    if (p.type == MapStore.T_LOCAL && rMpp > 25) continue
                    if (tilt && p.bridge && p.type <= MapStore.T_SERVICE) bridges.add(p) else byType[p.type].add(p)
                }
            }
            contourLabels.clear()
            if (rMpp < 120 && Dem.hasAny(context) && (showTerrain || showContours)) drawTerrain(c, w, h, cLat, cLon, kx, ky)
            drawLines(c, byType[MapStore.T_WATER], Pal.of("#AAD3DF", "#14303D"), maxOf(2f, (3f / rMpp).toFloat()), null, w, h, cLat, cLon, kx, ky)
            // detail layer: buildings, house numbers, businesses (only when zoomed in)
            val detail = ArrayList<MapStore.Poly>()
            if (rMpp <= PLACES_MPP) {
                for (cy in cy0..cy1) for (cx in cx0..cx1) {
                    val d = getDetail(cx, cy) ?: continue
                    for (q in d) if (visible(q)) detail.add(q)
                }
            }
            if (rMpp <= PLACES_MPP) {
                val blds = ArrayList<MapStore.Poly>()
                for (p in detail) if (p.type == MapStore.T_BUILD && p.lat.size >= 3) blds.add(p)
                // flat footprints in both views: no walls, no shadows
                fillPaint.color = Pal.of("#D9D4CF", "#1D1D21")
                paint.color = Pal.of("#B1AAA3", "#34343A")
                paint.strokeWidth = 1.5f
                var nb = 0
                path.reset()
                for (p in blds) {
                    for (i in p.lat.indices) if (i == 0) path.moveTo(sx(p.lon[i]), sy(p.lat[i])) else path.lineTo(sx(p.lon[i]), sy(p.lat[i]))
                    path.close()
                    if (++nb >= 250) {
                        c.drawPath(path, fillPaint)
                        c.drawPath(path, paint)
                        path.reset()
                        nb = 0
                    }
                }
                if (nb > 0) {
                    c.drawPath(path, fillPaint)
                    c.drawPath(path, paint)
                }
                path.reset()
            }
            val trailDash = DashPathEffect(floatArrayOf(14f, 10f), 0f)
            drawLines(c, byType[MapStore.T_TRAIL], Pal.of("#B88A5A", "#6B5238"), 3f, trailDash, w, h, cLat, cLon, kx, ky)
            // dirt roads: two-track look
            val dirtPx = maxOf(5f, (4f / rMpp).toFloat())
            drawLines(c, byType[MapStore.T_DIRT], Pal.of("#C8A96E", "#6B5A3A"), dirtPx + 2f, null, w, h, cLat, cLon, kx, ky)
            drawLines(c, byType[MapStore.T_DIRT], bg, dirtPx - 2f, null, w, h, cLat, cLon, kx, ky)
            // paved roads, small to big
            for (t in intArrayOf(5, 4, 3, 2, 1, 0)) {
                val px = maxOf(3f, (widthM[t] / rMpp).toFloat())
                drawLines(c, byType[t], casings[t], px + 3f, null, w, h, cLat, cLon, kx, ky)
                drawLines(c, byType[t], roadFill[t], px, null, w, h, cLat, cLon, kx, ky)
            }
            if (bridges.isNotEmpty()) drawBridges(c, bridges, w, h, cLat, cLon, kx, ky)
            // lane lines: yellow double centre line on even lane counts, white dashes between same-way lanes
            if (showLanes && rMpp < 3) {
                for (t in 0..4) drawLaneLines(c, byType[t], (widthM[t] / rMpp).toFloat(), w, h, cLat, cLon, kx, ky)
            }
            // lane turn arrows (only when lanes are wide enough to read)
            if (showLanes && rMpp < 0.9) drawArrows(c, detail)
            // stop signs
            if (showStops && rMpp < 5) {
                for (p in byType[MapStore.T_STOP]) {
                    val x = (w / 2 + (p.lon[0] - cLon) * kx).toFloat()
                    val y = (h / 2 - (p.lat[0] - cLat) * ky).toFloat()
                    fillPaint.color = Color.parseColor("#D93636")
                    c.drawCircle(x, y, 9f, fillPaint)
                    paint.pathEffect = null
                    paint.color = Color.WHITE
                    paint.strokeWidth = 2f
                    c.drawCircle(x, y, 9f, paint)
                }
            }

            // labels, most important first
            val roads = ArrayList<MapStore.Poly>()
            for (t in 0..8) roads.addAll(byType[t])
            roads.sortBy { it.type }
            if (namesOnTop) collectTags(roads, detail, cLat, cLon, kx, ky, w, h)
            else {
                // zoomed out: names only. Closer: buildings and place names. Closest: building numbers.
                drawStreetNames(c, roads)
                if (rMpp <= PLACES_MPP) drawBusinesses(c, detail)
                if (rMpp <= NUMBERS_MPP) drawHouseNumbers(c, detail)
            }
            drawPlaces(c, byType[MapStore.T_PLACE])
            drawContourLabels(c)
        } else if (hasMaps && tooWide) {
            drawOverview(c)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        bmp = null
        mapDirty = true
    }

    private fun requestRender() {
        if (rendering || width == 0 || height == 0) return
        rendering = true
        mapDirty = false
        val bw = (width * 1.6f).toInt()
        val bh = (height * (if (tilt) 2.4f else 1.6f)).toInt()
        val lat = centerLat
        val lon = centerLon
        val m = mpp
        val wantFar = tilt
        namesOnTop = tilt || photo
        val head = hd()
        renderExec.execute {
            var out: Bitmap? = null
            var far: Bitmap? = null
            var near: List<Tag> = emptyList()
            try {
                newTags.clear()
                out = Bitmap.createBitmap(bw, bh, Bitmap.Config.RGB_565)
                renderMap(Canvas(out), bw.toFloat(), bh.toFloat(), lat, lon, m, head)
                near = ArrayList(newTags)   // the far layer adds no text
                if (wantFar) {
                    // coarse layer behind the sharp one so the 3D view reaches toward the horizon
                    try {
                        val fw2 = (bw * 0.8f).toInt(); val fh2 = (bh * 1.2f).toInt()
                        far = Bitmap.createBitmap(fw2, fh2, Bitmap.Config.RGB_565)
                        renderMap(Canvas(far), fw2.toFloat(), fh2.toFloat(), lat, lon, m * farFactor, head)
                    } catch (t: Throwable) { far?.recycle(); far = null }
                }
            } catch (t: Throwable) {
                out = null
            }
            val result = out
            val farResult = far
            val tagResult = near
            val done = Runnable {
                val old = bmp
                val oldFar = fbmp
                if (result != null) {
                    bmp = result; bmpLat = lat; bmpLon = lon; bmpMpp = m; bmpHeading = head
                    tags = tagResult
                    fbmp = farResult; fLat = lat; fLon = lon; fMpp = m * farFactor
                    old?.recycle()
                    oldFar?.recycle()
                }
                rendering = false
                invalidate()
            }
            if (result != null) post(done) else postDelayed(done, 1500)
        }
    }

    private fun tiltMatrix(w: Float, h: Float): Matrix {
        cam.save()
        cam.setLocation(0f, 0f, -20f)
        cam.rotateX(tiltPitch)
        cam.getMatrix(tiltM)
        cam.restore()
        tiltM.preTranslate(-w / 2, -h * 0.62f)
        tiltM.postTranslate(w / 2, h * 0.62f)
        return tiltM
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(bg)
        val w = width.toFloat()
        val h = height.toFloat()
        if (tilt) { c.save(); c.concat(tiltMatrix(w, h)) }
        val turned = hd() != 0f
        if (turned) { c.save(); c.rotate(-hd(), w / 2, h / 2) }
        val cosLat = cos(Math.toRadians(centerLat))
        val cLat = centerLat * 1e7
        val cLon = centerLon * 1e7
        val kx = 1e-7 * 111320.0 * cosLat / mpp
        val ky = 1e-7 * 110574.0 / mpp

        if (hasMaps) {
            val b = bmp
            var needs = b == null || mapDirty
            val fb = fbmp
            if (tilt && fb != null) {
                val fs = (fMpp / mpp).toFloat()
                val fx = w / 2 + ((fLon - centerLon) * 111320.0 * cosLat / mpp).toFloat()
                val fy = h / 2 + ((centerLat - fLat) * 110574.0 / mpp).toFloat()
                c.save()
                c.translate(fx, fy)
                c.rotate(bmpHeading)
                c.scale(fs, fs)
                c.drawBitmap(fb, -fb.width / 2f, -fb.height / 2f, bmpPaint)
                c.restore()
            }
            if (b != null) {
                val s = (bmpMpp / mpp).toFloat()
                val cx = w / 2 + ((bmpLon - centerLon) * 111320.0 * cosLat / mpp).toFloat()
                val cy = h / 2 + ((centerLat - bmpLat) * 110574.0 / mpp).toFloat()
                val hw = b.width / 2f * s
                val hh = b.height / 2f * s
                c.save()
                c.translate(cx, cy)
                c.rotate(bmpHeading)
                c.scale(s, s)
                c.drawBitmap(b, -b.width / 2f, -b.height / 2f, bmpPaint)
                c.restore()
                if (!scaler.isInProgress) {
                    val mx = w * 0.05f
                    val my = h * 0.05f
                    if (navMode) {
                        // turned map: re-draw after moving a quarter screen or turning more than 10 degrees
                        if (hypot(cx - w / 2, cy - h / 2) > w * 0.22f) needs = true
                        var dh = abs(bmpHeading - hd()) % 360f
                        if (dh > 180f) dh = 360f - dh
                        if (dh > 10f) needs = true
                    } else {
                        if (bmpHeading != 0f) needs = true
                        if (cx - hw > -mx || cx + hw < w + mx || (!tilt && (cy - hh > -my || cy + hh < h + my))) needs = true
                    }
                    if (abs(s - 1f) > 0.002f) needs = true
                }
            }
            if (needs) requestRender()
        }

        if (photo && hasMaps) drawPhotos(c, w, h, cLat, cLon, kx, ky)
        if (showGrid && hasMaps) drawGrid(c, w, h, cLat, cLon, kx, ky)

        if (choices.isNotEmpty() && nav == null) {
            val grey = Color.parseColor("#8A8A8A")
            for (i in choices.indices) if (i != choiceSel) drawNavLine(c, choices[i], 0.0, grey, w, h, cLat, cLon, kx, ky, false)
            if (choiceSel in choices.indices) drawNavLine(c, choices[choiceSel], 0.0, red, w, h, cLat, cLon, kx, ky, false)
            if (choiceTags && choices.size > 1) for (i in choices.indices) drawTag(c, choices[i], i, w, h, cLat, cLon, kx, ky)
        }
        nav?.let { drawNavLine(c, it, navAlong, red, w, h, cLat, cLon, kx, ky, true) }

        if (route.isNotEmpty()) {
            routePath.reset()
            val pts = FloatArray(route.size * 2)
            for (i in route.indices) {
                pts[i * 2] = (w / 2 + (route[i].lon * 1e7 - cLon) * kx).toFloat()
                pts[i * 2 + 1] = (h / 2 - (route[i].lat * 1e7 - cLat) * ky).toFloat()
                if (i == 0) routePath.moveTo(pts[0], pts[1]) else routePath.lineTo(pts[i * 2], pts[i * 2 + 1])
            }
            if (route.size > 1) {
                paint.pathEffect = null
                paint.strokeWidth = 7f
                paint.color = Color.WHITE
                c.drawPath(routePath, paint)
                paint.strokeWidth = 4.5f
                paint.color = Color.parseColor("#37474F")
                c.drawPath(routePath, paint)
            }
            numPaint.textSize = 12f * dens
            for (i in route.indices) {
                val x = pts[i * 2]; val y = pts[i * 2 + 1]
                if (x < -40 || x > w + 40 || y < -40 || y > h + 40) continue
                gpsFill.color = Color.parseColor("#37474F")
                c.drawCircle(x, y, 16f * dens, gpsFill)
                gpsFill.color = Color.WHITE
                c.drawCircle(x, y, 13f * dens, gpsFill)
                val t = (i + 1).toString()
                val tw = numPaint.measureText(t)
                c.drawText(t, x - tw / 2, y + numPaint.textSize * 0.35f, numPaint)
            }
        }

        if (hasMark && nav == null && choices.isEmpty()) {
            val mx = (w / 2 + (markLon * 1e7 - cLon) * kx).toFloat()
            val my = (h / 2 - (markLat * 1e7 - cLat) * ky).toFloat()
            drawPin(c, mx, my)
        }

        if (hasFix) {
            val x = (w / 2 + (myLon * 1e7 - cLon) * kx).toFloat()
            val y = (h / 2 - (myLat * 1e7 - cLat) * ky).toFloat()
            val accPx = (myAccuracy / mpp).toFloat()
            if (accPx > 12f) {
                gpsFill.color = Color.argb(35, 158, 27, 27)
                c.drawCircle(x, y, accPx, gpsFill)
            }
            c.save()
            c.translate(x, y)
            if (myBearing >= 0f) c.rotate(myBearing)
            gpsFill.color = Color.WHITE
            gpsFill.setShadowLayer(3f * dens, 0f, dens, Color.argb(90, 0, 0, 0))
            c.drawCircle(0f, 0f, 17f * dens, gpsFill)
            gpsFill.clearShadowLayer()
            gpsPath.reset()
            gpsPath.moveTo(0f, -12f * dens)
            gpsPath.lineTo(9f * dens, 10f * dens)
            gpsPath.lineTo(0f, 5f * dens)
            gpsPath.lineTo(-9f * dens, 10f * dens)
            gpsPath.close()
            gpsFill.color = red
            c.drawPath(gpsPath, gpsFill)
            c.restore()
        }
        if (turned) c.restore()
        if (tilt) c.restore()
        if ((tilt || photo) && hasMaps) drawTags(c, w, h, cLat, cLon, kx, ky)
        onView?.invoke()
    }

    private val photoDst = RectF()

    /** The photo tiles over the map. Where the file has no picture, the map shows. */
    private fun drawPhotos(c: Canvas, w: Float, h: Float, cLat: Double, cLon: Double, kx: Double, ky: Double) {
        if (!Photos.ready) return
        // half-size of the area to cover, in map pixels: more when the map is turned or tilted
        val half = hypot(w, h) / 2
        val rx = if (tilt) half * 3 else if (hd() != 0f) half else w / 2
        val ry = if (tilt) half * 3 else if (hd() != 0f) half else h / 2
        var z = PhotoMath.zoom(mpp, centerLat, Photos.minZoom, Photos.maxZoom)
        var x0: Int; var x1: Int; var y0: Int; var y1: Int
        while (true) {
            x0 = PhotoMath.tileX((cLon - rx / kx) / 1e7, z); x1 = PhotoMath.tileX((cLon + rx / kx) / 1e7, z)
            y0 = PhotoMath.tileY((cLat + ry / ky) / 1e7, z); y1 = PhotoMath.tileY((cLat - ry / ky) / 1e7, z)
            if ((x1 - x0 + 1) * (y1 - y0 + 1) <= 120 || z <= Photos.minZoom) break
            z--
        }
        if ((x1 - x0 + 1) * (y1 - y0 + 1) > 400) return   // zoomed far past the photos: show the map
        for (x in x0..x1) for (y in y0..y1) {
            val tile = Photos.tile(z, x, y) { postInvalidate() } ?: continue
            photoDst.set(
                (w / 2 + (PhotoMath.lon(x, z) * 1e7 - cLon) * kx).toFloat(),
                (h / 2 - (PhotoMath.lat(y, z) * 1e7 - cLat) * ky).toFloat(),
                (w / 2 + (PhotoMath.lon(x + 1, z) * 1e7 - cLon) * kx).toFloat() + 0.7f,   // no hairline gaps
                (h / 2 - (PhotoMath.lat(y + 1, z) * 1e7 - cLat) * ky).toFloat() + 0.7f)
            c.drawBitmap(tile, null, photoDst, bmpPaint)
        }
    }

    /** Red military (MGRS) grid lines: 1 km squares, 100 m zoomed in, 10 and 100 km zoomed out. */
    private fun drawGrid(c: Canvas, w: Float, h: Float, cLat: Double, cLon: Double, kx: Double, ky: Double) {
        val step = Mgrs.gridStep(mpp)
        val zone = Mgrs.zoneOf(centerLat, centerLon)
        val north = centerLat >= 0
        val (ce, cn) = Mgrs.toUtm(centerLat, centerLon, zone)
        // far enough past the corners for a turned or tilted map
        val reach = hypot(w, h) * mpp * (if (tilt) 2.0 else 0.6)
        gridPaint.color = Color.argb(170, 158, 27, 27)
        if (Pal.night) gridPaint.color = Color.argb(170, 230, 80, 80)
        gridPaint.strokeWidth = 1.2f * dens
        gridText.textSize = 12f * dens
        gridText.color = if (Pal.night) Color.rgb(255, 120, 120) else Color.rgb(158, 27, 27)
        val labels = !tilt && hd() == 0f
        for (vertical in booleanArrayOf(true, false)) {
            val mid = if (vertical) ce else cn
            val other = if (vertical) cn else ce
            var v = Math.floor((mid - reach) / step).toLong() * step
            while (v <= mid + reach) {
                gridPath.reset()
                var px = 0f; var py = 0f; var has = false; var labelled = false
                for (i in 0..8) {
                    val o = other - reach + reach * i / 4
                    val ll = Mgrs.fromUtm(zone, north, if (vertical) v.toDouble() else o, if (vertical) o else v.toDouble()) ?: continue
                    val x = (w / 2 + (ll.second * 1e7 - cLon) * kx).toFloat()
                    val y = (h / 2 - (ll.first * 1e7 - cLat) * ky).toFloat()
                    if (has) gridPath.lineTo(x, y) else gridPath.moveTo(x, y)
                    if (labels && has && !labelled) {
                        // number each line once: vertical lines under the search bar, flat lines at the right edge
                        val at = if (vertical) 175f * dens else w - 4f * dens
                        val a = if (vertical) py else px
                        val b = if (vertical) y else x
                        if ((at - a) * (at - b) <= 0 && a != b) {
                            val f = (at - a) / (b - a)
                            val text = Mgrs.gridLabel(v, step)
                            val tx = if (vertical) px + (x - px) * f + 3f * dens else at - gridText.measureText(text)
                            val ty = if (vertical) at else py + (y - py) * f - 3f * dens
                            gridHalo.textSize = gridText.textSize
                            c.drawText(text, tx, ty, gridHalo)
                            c.drawText(text, tx, ty, gridText)
                            labelled = true
                        }
                    }
                    px = x; py = y; has = true
                }
                c.drawPath(gridPath, gridPaint)
                v += step
            }
        }
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val gridPath = Path()
    private val gridText = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
    private val gridHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD; style = Paint.Style.STROKE; strokeWidth = 6f
    }
        get() { field.color = Pal.of("#FFFFFF", "#0B0B0D"); return field }

    /** Red pin with its tip on the spot. It stays upright when the map is turned. */
    private fun drawPin(c: Canvas, x: Float, y: Float) {
        c.save()
        c.translate(x, y)
        c.rotate(hd())
        val d = dens
        gpsPath.reset()
        gpsPath.moveTo(0f, 0f)
        gpsPath.cubicTo(-22f * d, -28f * d, -10f * d, -44f * d, 0f, -44f * d)
        gpsPath.cubicTo(10f * d, -44f * d, 22f * d, -28f * d, 0f, 0f)
        gpsPath.close()
        gpsFill.color = red
        c.drawPath(gpsPath, gpsFill)
        gpsFill.color = Color.WHITE
        c.drawCircle(0f, -29f * d, 6f * d, gpsFill)
        c.restore()
    }

    /** White arrows along the trail, pointing the way to travel. */
    private fun drawChevrons(c: Canvas, xs: FloatArray, ys: FloatArray, size: Float) {
        val gap = 64f * dens
        var next = gap / 2
        var run = 0f
        var drawn = 0
        for (j in 1 until xs.size) {
            val dx = xs[j] - xs[j - 1]; val dy = ys[j] - ys[j - 1]
            val len = hypot(dx, dy)
            if (len < 0.01f) continue
            while (next <= run + len && drawn < 200) {
                val f = (next - run) / len
                val x = xs[j - 1] + dx * f; val y = ys[j - 1] + dy * f
                if (x > -size && y > -height && x < width + size && y < height + size) {
                    c.save()
                    c.translate(x, y)
                    c.rotate(Math.toDegrees(kotlin.math.atan2(dy, dx).toDouble()).toFloat())
                    gpsPath.reset()
                    gpsPath.moveTo(size, 0f); gpsPath.lineTo(-size, -size * 0.8f); gpsPath.lineTo(-size * 0.4f, 0f); gpsPath.lineTo(-size, size * 0.8f)
                    gpsPath.close()
                    gpsFill.color = Color.WHITE
                    c.drawPath(gpsPath, gpsFill)
                    c.restore()
                    drawn++
                }
                next += gap
            }
            run += len
        }
    }

    /**
     * Route line. In lanes=true mode it is drawn in the lane (offsetM per point) and about a lane wide,
     * so it slides over smoothly before an exit or turn.
     */
    private fun drawNavLine(c: Canvas, r: Guidance.Nav, along: Double, color: Int, w: Float, h: Float,
                            cLat: Double, cLon: Double, kx: Double, ky: Double, lanes: Boolean) {
        val n = r.size
        if (n < 2) return
        var i0 = java.util.Arrays.binarySearch(r.dist, along)
        if (i0 < 0) i0 = maxOf(0, -i0 - 2)
        val cnt = n - i0
        if (cnt < 2) return
        val xs = FloatArray(cnt); val ys = FloatArray(cnt)
        for (j in 0 until cnt) {
            xs[j] = (w / 2 + (r.lon[i0 + j] - cLon) * kx).toFloat()
            ys[j] = (h / 2 - (r.lat[i0 + j] - cLat) * ky).toFloat()
        }
        if (lanes && navLanes) {
            // shift each point right of travel by its lane offset
            val ox = FloatArray(cnt); val oy = FloatArray(cnt)
            for (j in 0 until cnt) {
                val a = maxOf(0, j - 1); val b = minOf(cnt - 1, j + 1)
                val dx = xs[b] - xs[a]; val dy = ys[b] - ys[a]
                val l = hypot(dx, dy)
                if (l < 0.01f) continue
                val px = (r.offsetM[i0 + j] / mpp).toFloat()
                ox[j] = -dy / l * px; oy[j] = dx / l * px
            }
            for (j in 0 until cnt) { xs[j] += ox[j]; ys[j] += oy[j] }
        }
        navPath.reset()
        navPath.moveTo(xs[0], ys[0])
        for (j in 1 until cnt) navPath.lineTo(xs[j], ys[j])
        val p0 = r.polyAt(along)
        val laneM = if (p0 != null) Guidance.ROAD_M[p0.type.coerceIn(0, 7)] / maxOf(1, p0.lanes) else 3.5f
        val core = if (lanes) (laneM * 0.55 / mpp).toFloat().coerceIn(6f * dens, 70f) else 7f * dens
        navPaint.color = Color.WHITE
        navPaint.strokeWidth = core + 4f * dens
        c.drawPath(navPath, navPaint)
        navPaint.color = color
        navPaint.strokeWidth = core
        c.drawPath(navPath, navPaint)
        if (color == red) drawChevrons(c, xs, ys, (core * 0.34f).coerceAtMost(9f * dens))
        val ex = xs[cnt - 1]; val ey = ys[cnt - 1]
        if (!lanes) {
            // start circle
            gpsFill.color = color; c.drawCircle(xs[0], ys[0], 11f * dens, gpsFill)
            gpsFill.color = Color.WHITE; c.drawCircle(xs[0], ys[0], 7f * dens, gpsFill)
        }
        if (color == red) drawPin(c, ex, ey)
    }

    /** Time tag on a route choice ("14 min · Fastest"). */
    private fun drawTag(c: Canvas, r: Guidance.Nav, i: Int, w: Float, h: Float, cLat: Double, cLon: Double, kx: Double, ky: Double) {
        if (r.size < 2) return
        var k = java.util.Arrays.binarySearch(r.dist, r.totalM * (0.3 + 0.18 * i))
        if (k < 0) k = (-k - 1).coerceIn(0, r.size - 1)
        val x = (w / 2 + (r.lon[k] - cLon) * kx).toFloat()
        val y = (h / 2 - (r.lat[k] - cLat) * ky).toFloat()
        val min = Math.max(1, Math.round(r.totalS / 60.0).toInt())
        val t = if (i == 0) "$min min · Fastest" else "$min min"
        tagPaint.textSize = 13f * dens
        val tw = tagPaint.measureText(t)
        val pad = 7f * dens
        val rect = RectF(x - tw / 2 - pad, y - tagPaint.textSize - pad, x + tw / 2 + pad, y + pad * 0.6f)
        navFill.color = if (i == choiceSel) red else Color.parseColor("#555555")
        c.drawRoundRect(rect, 8f * dens, 8f * dens, navFill)
        navPaint.color = Color.WHITE; navPaint.strokeWidth = 1.5f
        c.drawRoundRect(rect, 8f * dens, 8f * dens, navPaint)
        tagPaint.color = Color.WHITE
        c.drawText(t, x - tw / 2, y - pad * 0.4f, tagPaint)
    }

    private fun drawTerrain(c: Canvas, w: Float, h: Float, cLat: Double, cLon: Double, kx: Double, ky: Double) {
        val step = if (rMpp < 3) 8f else 6f
        val gw = (w / step).toInt() + 2
        val gh = (h / step).toInt() + 2
        val z = FloatArray(gw * gh)
        var any = false
        for (j in 0 until gh) {
            val lat = (cLat - (j * step - h / 2) / ky) / 1e7
            for (i in 0 until gw) {
                val e = Dem.elevation(lat, (cLon + (i * step - w / 2) / kx) / 1e7)
                z[j * gw + i] = e
                if (!e.isNaN()) any = true
            }
        }
        if (!any) return
        if (showTerrain) {
            val px = IntArray(gw * gh)
            Terrain.shade(z, gw, gh, step * rMpp, px)
            val bm = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
            bm.setPixels(px, 0, gw, 0, 0, gw, gh)
            c.drawBitmap(bm, null, RectF(-step / 2, -step / 2, gw * step - step / 2, gh * step - step / 2), terrainPaint)
            bm.recycle()
        }
        if (showContours) {
            val ft = FloatArray(z.size) { z[it] * 3.28084f }
            val interval = Terrain.fitInterval(ft, gw, gh, Terrain.intervalFeet(rMpp))
            val major = interval * 5
            val minor = Path(); val maj = Path()
            Terrain.contours(ft, gw, gh, interval) { x1, y1, x2, y2, lv ->
                val isMajor = Math.abs(lv % major) < 0.01f
                val p = if (isMajor) maj else minor
                p.moveTo(x1 * step, y1 * step); p.lineTo(x2 * step, y2 * step)
                if (isMajor && contourLabels.size < 60 && ((x1.toInt() * 31 + y1.toInt() * 17) % 47 == 0))
                    contourLabels.add(floatArrayOf(x1 * step, y1 * step, lv))
            }
            paint.pathEffect = null
            paint.strokeWidth = 1.3f
            paint.color = Color.argb(120, 150, 130, 90)
            c.drawPath(minor, paint)
            paint.strokeWidth = 2.2f
            paint.color = Color.argb(200, 190, 165, 105)
            c.drawPath(maj, paint)
        }
    }

    private fun drawContourLabels(c: Canvas) {
        if (contourLabels.isEmpty()) return
        setSize(9f)
        val ts = labelPaint.textSize
        for (l in contourLabels) {
            val t = String.format("%,d", l[2].toInt())
            val tw = labelPaint.measureText(t)
            val r = RectF(l[0] - tw / 2 - 3, l[1] - ts, l[0] + tw / 2 + 3, l[1] + ts / 2)
            if (!free(r)) continue
            c.drawText(t, l[0] - tw / 2, l[1] + ts * 0.35f, haloPaint)
            c.drawText(t, l[0] - tw / 2, l[1] + ts * 0.35f, labelPaint)
        }
    }

    private fun drawArrows(c: Canvas, polys: List<MapStore.Poly>) {
        paint.pathEffect = null
        for (p in polys) {
            if (p.type != MapStore.T_ARROW || p.lat.size < 2) continue
            val name = p.name ?: continue
            val ax = sx(p.lon[0]); val ay = sy(p.lat[0]); val bx = sx(p.lon[1]); val by = sy(p.lat[1])
            if (bx < -80 || bx > fw + 80 || by < -80 || by > fh + 80) continue
            val rt = if (p.speed in 0..5) p.speed else 4
            val lanes = if (p.lanes > 0) p.lanes else 1
            val laneW = (widthM[rt] / rMpp).toFloat() / lanes
            if (laneW < 10f) continue
            for (m in Arrows.layout(ax, ay, bx, by, name, p.lanes, laneW)) drawGlyph(c, m)
        }
    }

    private fun drawGlyph(c: Canvas, m: Arrows.Mark) {
        val s = m.size
        c.save()
        c.translate(m.x, m.y)
        c.rotate(m.angle)
        paint.color = Color.argb(225, 105, 105, 105)
        paint.strokeWidth = maxOf(2f, s * 0.14f)
        fillPaint.color = paint.color
        glyph.reset()
        when (m.kind) {
            Arrows.THROUGH, Arrows.SLIGHT_LEFT, Arrows.SLIGHT_RIGHT -> {
                if (m.kind == Arrows.SLIGHT_LEFT) c.rotate(-30f, 0f, s * 0.5f)
                if (m.kind == Arrows.SLIGHT_RIGHT) c.rotate(30f, 0f, s * 0.5f)
                c.drawLine(0f, s * 0.5f, 0f, -s * 0.25f, paint)
                glyph.moveTo(0f, -s * 0.58f); glyph.lineTo(-s * 0.27f, -s * 0.2f); glyph.lineTo(s * 0.27f, -s * 0.2f); glyph.close()
            }
            Arrows.LEFT, Arrows.RIGHT -> {
                val d = if (m.kind == Arrows.LEFT) -1f else 1f
                c.drawLine(0f, s * 0.5f, 0f, s * 0.05f, paint)
                c.drawLine(0f, s * 0.05f, d * s * 0.28f, s * 0.05f, paint)
                glyph.moveTo(d * s * 0.58f, s * 0.05f); glyph.lineTo(d * s * 0.22f, -s * 0.2f); glyph.lineTo(d * s * 0.22f, s * 0.3f); glyph.close()
            }
            else -> {}
        }
        c.drawPath(glyph, fillPaint)
        c.restore()
    }

    /** Bridges stand on pillars above the ground in the 3D view. */
    private fun drawBridges(c: Canvas, list: List<MapStore.Poly>, w: Float, h: Float, cLat: Double, cLon: Double, kx: Double, ky: Double) {
        val deck = (7.0 / rMpp * 1.9).toFloat().coerceIn(6f, 200f)
        // ground shadow
        for (t in 0..5) {
            val l = list.filter { it.type == t }
            if (l.isEmpty()) continue
            val px = maxOf(3f, (widthM[t] / rMpp).toFloat())
            drawLines(c, l, Color.argb(110, 0, 0, 0), px + 6f, null, w, h, cLat, cLon, kx, ky)
        }
        // pillars
        paint.pathEffect = null
        paint.color = Color.parseColor("#8C847B")
        paint.strokeWidth = maxOf(3f, (2.5 / rMpp).toFloat()).coerceAtMost(9f)
        for (p in list) {
            var acc = 0f
            var px0 = 0f; var py0 = 0f
            for (i in p.lat.indices) {
                val x = (w / 2 + (p.lon[i] - cLon) * kx).toFloat()
                val y = (h / 2 - (p.lat[i] - cLat) * ky).toFloat()
                if (i > 0) acc += Math.hypot((x - px0).toDouble(), (y - py0).toDouble()).toFloat()
                if (i == 0 || i == p.lat.size - 1 || acc > 60f) {
                    if (x > -50 && x < w + 50 && y > -50 && y < h + deck + 50) c.drawLine(x, y, x + upX * deck, y + upY * deck, paint)
                    acc = 0f
                }
                px0 = x; py0 = y
            }
        }
        // the raised deck
        for (t in intArrayOf(5, 4, 3, 2, 1, 0)) {
            val l = list.filter { it.type == t }
            if (l.isEmpty()) continue
            val px = maxOf(3f, (widthM[t] / rMpp).toFloat())
            drawLines(c, l, casings[t], px + 3f, null, w, h, cLat, cLon, kx, ky, deck)
            drawLines(c, l, roadFill[t], px, null, w, h, cLat, cLon, kx, ky, deck)
        }
    }

    private fun drawLaneLines(c: Canvas, list: List<MapStore.Poly>, roadPx: Float, w: Float, h: Float,
                              cLat: Double, cLon: Double, kx: Double, ky: Double) {
        if (list.isEmpty() || roadPx < 9f) return
        val dash = DashPathEffect(floatArrayOf(26f, 22f), 0f)
        lanePathY.reset(); lanePathW.reset()
        var any = false
        for (p in list) {
            val n = p.lat.size
            val lanes = p.lanes
            if (lanes < 2 || n < 2) continue
            val laneW = roadPx / lanes
            if (laneW < 4.5f) continue
            val xs = FloatArray(n); val ys = FloatArray(n)
            for (i in 0 until n) {
                xs[i] = (w / 2 + (p.lon[i] - cLon) * kx).toFloat()
                ys[i] = (h / 2 - (p.lat[i] - cLat) * ky).toFloat()
            }
            // unit normals per vertex (average of the two neighbouring segments)
            val nx = FloatArray(n); val ny = FloatArray(n)
            for (i in 0 until n) {
                var ax = 0f; var ay = 0f
                if (i > 0) { val dx = xs[i] - xs[i - 1]; val dy = ys[i] - ys[i - 1]; val l = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat(); if (l > 0f) { ax += -dy / l; ay += dx / l } }
                if (i < n - 1) { val dx = xs[i + 1] - xs[i]; val dy = ys[i + 1] - ys[i]; val l = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat(); if (l > 0f) { ax += -dy / l; ay += dx / l } }
                val l = Math.hypot(ax.toDouble(), ay.toDouble()).toFloat()
                if (l < 0.3f) { nx[i] = 0f; ny[i] = 0f } else { nx[i] = ax / l; ny[i] = ay / l }
            }
            val even = lanes % 2 == 0
            for (k in 1 until lanes) {
                val off = (k - lanes / 2.0).toFloat() * laneW
                val yellow = even && k == lanes / 2
                val offs = if (yellow) floatArrayOf(-2.6f, 2.6f) else floatArrayOf(off)
                for (o in offs) {
                    val pa = if (yellow) lanePathY else lanePathW
                    for (i in 0 until n) {
                        val x = xs[i] + nx[i] * o; val y = ys[i] + ny[i] * o
                        if (i == 0) pa.moveTo(x, y) else pa.lineTo(x, y)
                    }
                    any = true
                }
            }
        }
        if (!any) return
        val sw = (0.18 / rMpp).toFloat().coerceIn(2.2f, 5f)
        paint.strokeWidth = sw
        paint.pathEffect = null
        paint.color = Color.parseColor("#E0A800")
        c.drawPath(lanePathY, paint)
        paint.pathEffect = dash
        paint.color = Color.parseColor("#9A9A9A")
        c.drawPath(lanePathW, paint)
        paint.pathEffect = null
        lanePathY.reset(); lanePathW.reset()
    }

    private fun drawLines(c: Canvas, list: List<MapStore.Poly>, color: Int, width: Float, effect: DashPathEffect?,
                          w: Float = fw, h: Float = fh, cLat: Double = fcLat, cLon: Double = fcLon,
                          kx: Double = fkx, ky: Double = fky, dy: Float = 0f) {
        if (list.isEmpty()) return
        paint.color = color
        paint.strokeWidth = width
        paint.pathEffect = effect
        var inPath = 0
        path.reset()
        for (p in list) {
            for (i in p.lat.indices) {
                val x = (w / 2 + (p.lon[i] - cLon) * kx).toFloat() + upX * dy
                val y = (h / 2 - (p.lat[i] - cLat) * ky).toFloat() + upY * dy
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            if (++inPath >= 300) {
                c.drawPath(path, paint)
                path.reset()
                inPath = 0
            }
        }
        if (inPath > 0) c.drawPath(path, paint)
        paint.pathEffect = null
    }
}
