package app.mapscoordinator

import java.util.PriorityQueue
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Offline road routing on the imported map cells (A* on travel time).
 * Cells are loaded only as the search reaches them. Times come from speed limits and road type: no live traffic.
 * Pure Kotlin: the cell loader is passed in, so this can be tested off the phone.
 */
class Router(private val load: (Int, Int) -> List<MapStore.Poly>, private val hasOnewayData: Boolean) {

    class Edge(val to: Long, val lenM: Float, val sec: Float, val poly: MapStore.Poly)

    /** A found route. Point k to k+1 runs on poly[k]. dist/time are running totals from the start. */
    class Path(
        val lat: IntArray, val lon: IntArray, val poly: Array<MapStore.Poly?>, val deg: IntArray,
        val dist: DoubleArray, val time: DoubleArray
    ) {
        val size get() = lat.size
        val totalM get() = dist[size - 1]
        val totalS get() = time[size - 1]
        /** The road name used for the longest stretch, for "via …". */
        fun via(): String? {
            val m = HashMap<String, Double>()
            for (k in 0 until size - 1) { val n = poly[k]?.name ?: continue; m[n] = (m[n] ?: 0.0) + (dist[k + 1] - dist[k]) }
            return m.maxByOrNull { it.value }?.key
        }
    }

    class NoRoute(msg: String) : Exception(msg)

    private val adj = HashMap<Long, ArrayList<Edge>>()
    private val deg = HashMap<Long, Int>()
    private val loaded = HashSet<Long>()
    var maxCells = 1600
    var maxSettled = 700_000

    companion object {
        const val START = Long.MIN_VALUE + 1
        const val GOAL = Long.MIN_VALUE + 2
        const val MAX_MPS = 31.3 // 70 mph, for the A* estimate

        fun key(lat: Int, lon: Int): Long = (lat.toLong() shl 32) or (lon.toLong() and 0xFFFFFFFFL)
        fun kLat(k: Long): Int = (k shr 32).toInt()
        fun kLon(k: Long): Int = k.toInt()

        fun drivable(p: MapStore.Poly): Boolean = p.type <= MapStore.T_DIRT && p.type != 6 && p.lat.size >= 2

        /** Speed limit in mph from the map, else a normal speed for the road type. */
        fun mph(p: MapStore.Poly): Int {
            if (p.speed in 5..90) return p.speed
            if (p.link) return 40
            return when (p.type) {
                MapStore.T_MOTORWAY -> 65
                MapStore.T_PRIMARY -> 45
                MapStore.T_SECONDARY -> 40
                MapStore.T_TERTIARY -> 35
                MapStore.T_LOCAL -> 25
                MapStore.T_SERVICE -> 12
                else -> 15
            }
        }

        fun metres(aLat: Int, aLon: Int, bLat: Int, bLon: Int): Double {
            val dy = (bLat - aLat) * 1e-7 * 110574.0
            val dx = (bLon - aLon) * 1e-7 * 111320.0 * cos(Math.toRadians((aLat + bLat) / 2e7))
            return sqrt(dx * dx + dy * dy)
        }
    }

    fun isOneway(p: MapStore.Poly): Boolean = p.oneway || (!hasOnewayData && p.type == MapStore.T_MOTORWAY)

    private fun cellOf(lat: Int, lon: Int): Long {
        val cy = Math.floorDiv(lat, MapStore.CELL_E7)
        val cx = Math.floorDiv(lon, MapStore.CELL_E7)
        return (cy.toLong() shl 32) or (cx.toLong() and 0xFFFFFFFFL)
    }

    private fun ensureCell(cy: Int, cx: Int) {
        val ck = (cy.toLong() shl 32) or (cx.toLong() and 0xFFFFFFFFL)
        if (!loaded.add(ck)) return
        if (loaded.size > maxCells) throw NoRoute("Route is too long for this phone. Try a closer destination.")
        for (p in load(cx, cy)) {
            if (!drivable(p)) continue
            val one = isOneway(p)
            val mps = mph(p) * 0.44704
            for (i in 0 until p.lat.size - 1) {
                val a = key(p.lat[i], p.lon[i]); val b = key(p.lat[i + 1], p.lon[i + 1])
                if (a == b) continue
                val len = metres(p.lat[i], p.lon[i], p.lat[i + 1], p.lon[i + 1]).toFloat()
                val sec = (len / mps).toFloat()
                adj.getOrPut(a) { ArrayList(3) }.add(Edge(b, len, sec, p))
                if (!one) adj.getOrPut(b) { ArrayList(3) }.add(Edge(a, len, sec, p))
                deg[a] = (deg[a] ?: 0) + 1
                deg[b] = (deg[b] ?: 0) + 1
            }
        }
    }

    /** Loads the cell of this point and its 8 neighbours (road pieces are split at cell borders). */
    private fun ensureAround(lat: Int, lon: Int) {
        val cy = Math.floorDiv(lat, MapStore.CELL_E7)
        val cx = Math.floorDiv(lon, MapStore.CELL_E7)
        for (y in cy - 1..cy + 1) for (x in cx - 1..cx + 1) ensureCell(y, x)
    }

    private val doneAround = HashSet<Long>()
    private fun touch(k: Long) {
        val c = cellOf(kLat(k), kLon(k))
        if (doneAround.add(c)) ensureAround(kLat(k), kLon(k))
    }

    /** Nearest point on a drivable road. */
    class Snap(val poly: MapStore.Poly, val seg: Int, val t: Double, val lat: Int, val lon: Int, val distM: Double)

    fun snap(lat: Int, lon: Int, maxM: Double = 400.0): Snap? {
        ensureAround(lat, lon)
        doneAround.add(cellOf(lat, lon))
        val cy = Math.floorDiv(lat, MapStore.CELL_E7)
        val cx = Math.floorDiv(lon, MapStore.CELL_E7)
        val kx = 111320.0 * cos(Math.toRadians(lat / 1e7)) * 1e-7
        val ky = 110574.0 * 1e-7
        var best: Snap? = null
        for (y in cy - 1..cy + 1) for (x in cx - 1..cx + 1) {
            for (p in load(x, y)) {
                if (!drivable(p) || p.type == MapStore.T_SERVICE && best != null && best.distM < 30) continue
                for (i in 0 until p.lat.size - 1) {
                    val ax = (p.lon[i] - lon) * kx; val ay = (p.lat[i] - lat) * ky
                    val bx = (p.lon[i + 1] - lon) * kx; val by = (p.lat[i + 1] - lat) * ky
                    val dx = bx - ax; val dy = by - ay
                    val l2 = dx * dx + dy * dy
                    val t = if (l2 <= 0) 0.0 else (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0)
                    val px = ax + dx * t; val py = ay + dy * t
                    val d = sqrt(px * px + py * py)
                    if (d <= maxM && (best == null || d < best.distM)) {
                        best = Snap(p, i, t, (p.lat[i] + (p.lat[i + 1] - p.lat[i]) * t).toInt(),
                            (p.lon[i] + (p.lon[i + 1] - p.lon[i]) * t).toInt(), d)
                    }
                }
            }
        }
        return best
    }

    private class Item(val k: Long, val f: Double) : Comparable<Item> {
        override fun compareTo(other: Item) = f.compareTo(other.f)
    }

    private fun edgeId(a: Long, b: Long): Long = a * 1_000_003L xor b

    /**
     * Fastest route. penal: edges used by earlier routes cost more, which gives a different route.
     * cancel: checked now and then; return true to stop.
     */
    fun route(from: Snap, to: Snap, penal: Map<Long, Double> = emptyMap(), cancel: () -> Boolean = { false }): Path {
        // virtual edges from START onto the start road, and from the goal road into GOAL
        val startEdges = ArrayList<Edge>()
        run {
            val p = from.poly; val i = from.seg
            val len = metres(p.lat[i], p.lon[i], p.lat[i + 1], p.lon[i + 1])
            val mps = mph(p) * 0.44704
            val fwd = len * (1 - from.t); val back = len * from.t
            startEdges.add(Edge(key(p.lat[i + 1], p.lon[i + 1]), fwd.toFloat(), (fwd / mps).toFloat(), p))
            if (!isOneway(p)) startEdges.add(Edge(key(p.lat[i], p.lon[i]), back.toFloat(), (back / mps).toFloat(), p))
            if (p === to.poly && i == to.seg && (to.t >= from.t || !isOneway(p))) {
                val d = len * Math.abs(to.t - from.t)
                startEdges.add(Edge(GOAL, d.toFloat(), (d / mps).toFloat(), p))
            }
        }
        val goalIn = HashMap<Long, Edge>()
        run {
            val p = to.poly; val i = to.seg
            val len = metres(p.lat[i], p.lon[i], p.lat[i + 1], p.lon[i + 1])
            val mps = mph(p) * 0.44704
            goalIn[key(p.lat[i], p.lon[i])] = Edge(GOAL, (len * to.t).toFloat(), (len * to.t / mps).toFloat(), p)
            if (!isOneway(p)) goalIn[key(p.lat[i + 1], p.lon[i + 1])] = Edge(GOAL, (len * (1 - to.t)).toFloat(), (len * (1 - to.t) / mps).toFloat(), p)
        }
        val gLat = to.lat; val gLon = to.lon
        fun h(k: Long): Double = metres(kLat(k), kLon(k), gLat, gLon) / MAX_MPS

        val g = HashMap<Long, Double>()
        val prev = HashMap<Long, Long>()
        val prevEdge = HashMap<Long, Edge>()
        val closed = HashSet<Long>()
        val open = PriorityQueue<Item>()
        g[START] = 0.0
        open.add(Item(START, 0.0))
        var settled = 0
        while (open.isNotEmpty()) {
            val it = open.poll()!!
            val u = it.k
            if (!closed.add(u)) continue
            if (u == GOAL) break
            if (++settled > maxSettled) throw NoRoute("Route is too long for this phone. Try a closer destination.")
            if (settled % 5000 == 0 && cancel()) throw NoRoute("Cancelled")
            val gu = g[u] ?: continue
            val out: List<Edge> = if (u == START) startEdges else {
                touch(u)
                val base = adj[u] ?: emptyList()
                val ge = goalIn[u]
                if (ge != null) base + ge else base
            }
            for (e in out) {
                if (e.to in closed) continue
                var cost = e.sec.toDouble()
                if (penal.isNotEmpty()) { val f = penal[edgeId(u, e.to)]; if (f != null) cost *= f }
                val ng = gu + cost
                val old = g[e.to]
                if (old == null || ng < old) {
                    g[e.to] = ng
                    prev[e.to] = u
                    prevEdge[e.to] = e
                    open.add(Item(e.to, ng + (if (e.to == GOAL) 0.0 else h(e.to))))
                }
            }
        }
        if (GOAL !in closed) throw NoRoute("No road route found. The places may not be connected in your map.")

        // walk back GOAL -> START
        val keys = ArrayList<Long>()
        val edges = ArrayList<Edge>()
        var k = GOAL
        while (k != START) {
            edges.add(prevEdge[k]!!)
            keys.add(k)
            k = prev[k]!!
        }
        keys.add(START)
        keys.reverse(); edges.reverse()
        val n = keys.size
        val lat = IntArray(n); val lon = IntArray(n)
        val poly = arrayOfNulls<MapStore.Poly>(n)
        val dg = IntArray(n)
        val dist = DoubleArray(n); val time = DoubleArray(n)
        for (i in 0 until n) {
            val kk = keys[i]
            when (kk) {
                START -> { lat[i] = from.lat; lon[i] = from.lon; dg[i] = 1 }
                GOAL -> { lat[i] = to.lat; lon[i] = to.lon; dg[i] = 1 }
                else -> { lat[i] = kLat(kk); lon[i] = kLon(kk); dg[i] = deg[kk] ?: 2 }
            }
            if (i < n - 1) poly[i] = edges[i].poly
            if (i > 0) {
                val e = edges[i - 1]
                dist[i] = dist[i - 1] + e.lenM
                time[i] = time[i - 1] + e.sec
            }
        }
        val path = Path(lat, lon, poly, dg, dist, time)
        lastEdgeIds = LongArray(n - 1) { edgeId(keys[it], keys[it + 1]) }
        lastEdgeLens = FloatArray(n - 1) { edges[it].lenM }
        return path
    }

    var lastEdgeIds = LongArray(0); private set
    var lastEdgeLens = FloatArray(0); private set

    /** Up to 3 routes: the fastest, then others that differ by at least a quarter of their length. */
    fun routes(from: Snap, to: Snap, want: Int = 3, cancel: () -> Boolean = { false }): List<Path> {
        val out = ArrayList<Path>()
        val usedSets = ArrayList<HashSet<Long>>()
        val penal = HashMap<Long, Double>()
        val best = route(from, to, cancel = cancel)
        out.add(best)
        usedSets.add(lastEdgeIds.toHashSet())
        for (id in lastEdgeIds) penal[id] = 1.6
        var tries = 0
        while (out.size < want && tries < 3) {
            tries++
            val r = try { route(from, to, penal, cancel) } catch (e: NoRoute) { break }
            val ids = lastEdgeIds; val lens = lastEdgeLens
            for (id in ids) penal[id] = (penal[id] ?: 1.0) * 1.6
            if (r.totalS > best.totalS * 1.6) continue
            var ok = true
            for (s in usedSets) {
                var shared = 0.0; var total = 0.0
                for (j in ids.indices) { total += lens[j]; if (ids[j] in s) shared += lens[j] }
                if (total > 0 && shared / total > 0.75) { ok = false; break }
            }
            if (!ok) continue
            out.add(r)
            usedSets.add(ids.toHashSet())
        }
        return out.sortedBy { it.totalS }
    }
}
