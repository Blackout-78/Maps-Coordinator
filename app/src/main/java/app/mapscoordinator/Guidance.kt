package app.mapscoordinator

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Turn-by-turn guidance built from a Router.Path: maneuvers, lane hints and the lane-level route line.
 * Pure Kotlin, no Android.
 */
object Guidance {
    const val DEPART = 0
    const val STRAIGHT = 1
    const val SLIGHT_RIGHT = 2
    const val RIGHT = 3
    const val SHARP_RIGHT = 4
    const val UTURN = 5
    const val SHARP_LEFT = 6
    const val LEFT = 7
    const val SLIGHT_LEFT = 8
    const val KEEP_RIGHT = 9
    const val KEEP_LEFT = 10
    const val EXIT_RIGHT = 11
    const val EXIT_LEFT = 12
    const val MERGE = 13
    const val ARRIVE = 14

    /** Road widths in metres by type, same as the map drawing. */
    val ROAD_M = floatArrayOf(14f, 11f, 9f, 8f, 7f, 4f, 4f, 4f)

    class Maneuver(val idx: Int, val at: Double, val kind: Int, val text: String, val road: String?) {
        /** -1 left side, +1 right side, 0 straight on. */
        val side: Int get() = when (kind) {
            SLIGHT_RIGHT, RIGHT, SHARP_RIGHT, KEEP_RIGHT, EXIT_RIGHT -> 1
            SLIGHT_LEFT, LEFT, SHARP_LEFT, KEEP_LEFT, EXIT_LEFT, UTURN -> -1
            else -> 0
        }
    }

    /** Route ready to drive: points about every 20 m, with per-point lane offset in metres (+ = right of travel). */
    class Nav(
        val lat: IntArray, val lon: IntArray, val poly: Array<MapStore.Poly?>, val dist: DoubleArray, val time: DoubleArray,
        val maneuvers: List<Maneuver>, val offsetM: FloatArray, val via: String?
    ) {
        val size get() = lat.size
        val totalM get() = dist[size - 1]
        val totalS get() = time[size - 1]
        fun timeAt(d: Double): Double {
            var i = java.util.Arrays.binarySearch(dist, d)
            if (i >= 0) return time[i]
            i = -i - 1
            if (i <= 0) return 0.0
            if (i >= size) return totalS
            val f = (d - dist[i - 1]) / maxOf(1e-6, dist[i] - dist[i - 1])
            return time[i - 1] + (time[i] - time[i - 1]) * f
        }
        fun next(d: Double): Maneuver? = maneuvers.firstOrNull { it.at > d + 3 }
        fun polyAt(d: Double): MapStore.Poly? {
            var i = java.util.Arrays.binarySearch(dist, d)
            if (i < 0) i = -i - 2
            return poly[i.coerceIn(0, size - 2)]
        }
    }

    private fun bearing(aLat: Int, aLon: Int, bLat: Int, bLon: Int): Double {
        val dy = (bLat - aLat).toDouble()
        val dx = (bLon - aLon) * cos(Math.toRadians(aLat / 1e7))
        return Math.toDegrees(atan2(dx, dy))
    }

    private fun norm(a: Double): Double { var x = a; while (x > 180) x -= 360; while (x < -180) x += 360; return x }

    private fun roadName(p: MapStore.Poly?): String? = p?.name

    /** Builds maneuvers on the router path, then densifies and adds lane offsets. leadM: move to the exit lane this far early. */
    fun build(r: Router.Path, oneway: (MapStore.Poly) -> Boolean, leadM: Double): Nav {
        val n = r.size
        val ms = ArrayList<Maneuver>()
        ms.add(Maneuver(0, 0.0, DEPART, "Head out on " + (roadName(r.poly[0]) ?: "the road"), roadName(r.poly[0])))
        // point index about 25 m before / after k, to read the turn angle without tiny kinks
        fun back(k: Int): Int { var j = k - 1; while (j > 0 && r.dist[k] - r.dist[j] < 25) j--; return maxOf(0, j) }
        fun fwd(k: Int): Int { var j = k + 1; while (j < n - 1 && r.dist[j] - r.dist[k] < 25) j++; return minOf(n - 1, j) }
        for (k in 1 until n - 1) {
            if (r.deg[k] < 3) continue
            val pin = r.poly[k - 1] ?: continue
            val pout = r.poly[k] ?: continue
            val b = back(k); val f = fwd(k)
            val turn = norm(bearing(r.lat[k], r.lon[k], r.lat[f], r.lon[f]) - bearing(r.lat[b], r.lon[b], r.lat[k], r.lon[k]))
            val inName = roadName(pin); val outName = roadName(pout)
            val nameChange = outName != null && outName != inName
            val a = abs(turn)
            val right = turn > 0
            var kind = -1
            var road = outName
            if (!pin.link && pout.link) {
                kind = if (pin.type == MapStore.T_MOTORWAY) (if (turn < -4) EXIT_LEFT else EXIT_RIGHT)
                       else if (a >= 35) (if (right) RIGHT else LEFT) else (if (right) KEEP_RIGHT else KEEP_LEFT)
                // name of the first real road after the ramp
                var j = k
                while (j < n - 1 && (r.poly[j]?.link == true)) j++
                road = roadName(r.poly[minOf(j, n - 2)]) ?: outName
            } else if (pin.link && !pout.link && pout.type == MapStore.T_MOTORWAY && a < 35) {
                kind = MERGE
            } else if (pin.link && pout.link) {
                if (a >= 12 && a < 60) kind = if (right) KEEP_RIGHT else KEEP_LEFT
                else if (a >= 60) kind = if (right) RIGHT else LEFT
            } else if (a >= 165) kind = UTURN
            else if (a >= 120) kind = if (right) SHARP_RIGHT else SHARP_LEFT
            else if (a >= 35) kind = if (right) RIGHT else LEFT
            else if (a >= 12 && (nameChange || pin.type == MapStore.T_MOTORWAY)) kind = if (right) SLIGHT_RIGHT else SLIGHT_LEFT
            else if (nameChange) kind = STRAIGHT
            if (kind < 0) continue
            val last = ms.last()
            if (r.dist[k] - last.at < 15 && last.kind != DEPART) continue
            ms.add(Maneuver(k, r.dist[k], kind, text(kind, road), road))
        }
        ms.add(Maneuver(n - 1, r.totalM, ARRIVE, "Arrive at destination", null))

        // densify to about every 20 m so the lane change curve is smooth
        val la = ArrayList<Int>(); val lo = ArrayList<Int>(); val pl = ArrayList<MapStore.Poly?>()
        val di = ArrayList<Double>(); val ti = ArrayList<Double>()
        val newIdx = IntArray(n)
        for (k in 0 until n) {
            newIdx[k] = la.size
            la.add(r.lat[k]); lo.add(r.lon[k]); pl.add(r.poly[k]); di.add(r.dist[k]); ti.add(r.time[k])
            if (k < n - 1) {
                val seg = r.dist[k + 1] - r.dist[k]
                val steps = (seg / 20.0).toInt()
                for (s in 1 until steps) {
                    val f = s.toDouble() / steps
                    la.add((r.lat[k] + (r.lat[k + 1] - r.lat[k]) * f).toInt())
                    lo.add((r.lon[k] + (r.lon[k + 1] - r.lon[k]) * f).toInt())
                    pl.add(r.poly[k])
                    di.add(r.dist[k] + seg * f)
                    ti.add(r.time[k] + (r.time[k + 1] - r.time[k]) * f)
                }
            }
        }
        val m = la.size
        val polyArr = pl.toTypedArray()
        val distArr = di.toDoubleArray()
        val mans = ms.map { Maneuver(newIdx[it.idx], it.at, it.kind, it.text, it.road) }

        // lane offset per point
        val off = FloatArray(m)
        var mi = 0
        for (k in 0 until m) {
            val p = polyArr[minOf(k, m - 2)]
            while (mi < mans.size && mans[mi].at <= distArr[k] + 1) mi++
            val nx = if (mi < mans.size) mans[mi] else null
            if (p == null) continue
            val def = laneOffset(p, oneway(p), 0)
            var o = def
            if (nx != null && nx.side != 0 && nx.kind != MERGE) {
                val remain = nx.at - distArr[k]
                val tgt = laneOffset(p, oneway(p), nx.side)
                // slide over between (lead + 200 m) and lead before the maneuver
                val w = smooth(((leadM + 200.0 - remain) / 200.0).coerceIn(0.0, 1.0))
                o = (def + (tgt - def) * w).toFloat()
            }
            off[k] = o
        }
        return Nav(la.toIntArray(), lo.toIntArray(), polyArr, distArr, ti.toDoubleArray(), mans, off, r.via())
    }

    private fun smooth(x: Double): Double = x * x * (3 - 2 * x)

    /** Lanes going my way on this road. */
    fun myLanes(p: MapStore.Poly, oneway: Boolean): Int =
        if (oneway) maxOf(1, p.lanes) else maxOf(1, p.lanes / 2)

    /**
     * Centre of a lane in metres right of the drawn road centre line. side 0 = middle lane of my side,
     * +1 = rightmost, -1 = leftmost of my side. Matches how the map divides road width into lanes.
     */
    fun laneOffset(p: MapStore.Poly, oneway: Boolean, side: Int): Float {
        if (p.link) return 0f
        val roadM = ROAD_M[p.type.coerceIn(0, ROAD_M.size - 1)]
        val total = maxOf(1, p.lanes)
        val laneM = roadM / total
        if (oneway) {
            if (total < 2) return 0f
            val k = when (side) { 1 -> total - 1; -1 -> 0; else -> (total - 1) / 2 }
            return (k + 0.5f - total / 2f) * laneM
        }
        if (total < 2) return roadM / 4f
        val first = (total + 1) / 2          // index of my first (inner) lane when counted across the whole road
        val mine = total - first
        if (mine < 1) return roadM / 4f
        val k = when (side) { 1 -> total - 1; -1 -> first; else -> first + (mine - 1) / 2 }
        return (k + 0.5f - total / 2f) * laneM
    }

    fun text(kind: Int, road: String?): String {
        val r = road ?: "the road"
        return when (kind) {
            STRAIGHT -> "Continue onto $r"
            SLIGHT_RIGHT -> "Bear right onto $r"
            SLIGHT_LEFT -> "Bear left onto $r"
            RIGHT -> "Turn right onto $r"
            LEFT -> "Turn left onto $r"
            SHARP_RIGHT -> "Sharp right onto $r"
            SHARP_LEFT -> "Sharp left onto $r"
            UTURN -> "Make a U-turn"
            KEEP_RIGHT -> "Keep right toward $r"
            KEEP_LEFT -> "Keep left toward $r"
            EXIT_RIGHT -> "Take the exit on the right toward $r"
            EXIT_LEFT -> "Take the exit on the left toward $r"
            MERGE -> "Merge onto $r"
            ARRIVE -> "Arrive at destination"
            else -> "Head out on $r"
        }
    }

    fun glyph(kind: Int): String = when (kind) {
        SLIGHT_RIGHT, KEEP_RIGHT, EXIT_RIGHT -> "↗"
        SLIGHT_LEFT, KEEP_LEFT, EXIT_LEFT -> "↖"
        RIGHT -> "→"
        LEFT -> "←"
        SHARP_RIGHT -> "↘"
        SHARP_LEFT -> "↙"
        UTURN -> "↶"
        ARRIVE -> "●"
        MERGE -> "⇡"
        else -> "↑"
    }

    /** Which of the OSM turn:lanes lanes fit this maneuver. Empty if none. */
    fun lanesFor(turn: String, kind: Int): BooleanArray {
        val lanes = turn.split('|')
        val want: Set<Int> = when (kind) {
            RIGHT, SHARP_RIGHT -> setOf(Arrows.RIGHT)
            LEFT, SHARP_LEFT -> setOf(Arrows.LEFT)
            UTURN -> setOf(Arrows.REVERSE, Arrows.LEFT)
            SLIGHT_RIGHT, KEEP_RIGHT, EXIT_RIGHT -> setOf(Arrows.SLIGHT_RIGHT, Arrows.RIGHT)
            SLIGHT_LEFT, KEEP_LEFT, EXIT_LEFT -> setOf(Arrows.SLIGHT_LEFT, Arrows.LEFT)
            else -> setOf(Arrows.THROUGH)
        }
        val out = BooleanArray(lanes.size)
        for (i in lanes.indices) {
            val ks = Arrows.kinds(lanes[i])
            out[i] = if (ks.isEmpty()) (Arrows.THROUGH in want) else ks.any { it in want }
        }
        return out
    }

    /** Lane boxes when the map has no turn:lanes: rightmost lane for right moves, leftmost for left, all for straight. */
    fun lanesFallback(p: MapStore.Poly, oneway: Boolean, side: Int): BooleanArray {
        val l = myLanes(p, oneway)
        if (l < 2) return BooleanArray(0)
        return BooleanArray(l) { i -> when (side) { 1 -> i == l - 1; -1 -> i == 0; else -> true } }
    }

    /** "0.4 mi" / "500 ft". */
    fun distText(m: Double): String {
        val mi = m / 1609.344
        if (mi >= 0.1) return if (mi >= 10) String.format("%.0f mi", mi) else String.format("%.1f mi", mi)
        val ft = m * 3.28084
        return String.format("%d ft", (Math.round(ft / 50.0) * 50).coerceAtLeast(50))
    }

    /** Where on the route is this position? Searches near the last index. Returns index of segment start, distance along, metres off. */
    class Fix(val seg: Int, val along: Double, val offM: Double)

    fun locate(nav: Nav, lat: Double, lon: Double, hint: Int): Fix {
        val la = (lat * 1e7).toInt(); val lo = (lon * 1e7).toInt()
        val kx = 111320.0 * cos(Math.toRadians(lat)) * 1e-7
        val ky = 110574.0 * 1e-7
        var best = Fix(hint.coerceIn(0, nav.size - 2), nav.dist[hint.coerceIn(0, nav.size - 1)], Double.MAX_VALUE)
        val from = maxOf(0, hint - 10)
        val to = minOf(nav.size - 2, hint + 150)
        for (i in from..to) {
            val ax = (nav.lon[i] - lo) * kx; val ay = (nav.lat[i] - la) * ky
            val bx = (nav.lon[i + 1] - lo) * kx; val by = (nav.lat[i + 1] - la) * ky
            val dx = bx - ax; val dy = by - ay
            val l2 = dx * dx + dy * dy
            val t = if (l2 <= 0) 0.0 else (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0)
            val px = ax + dx * t; val py = ay + dy * t
            val d = sqrt(px * px + py * py)
            if (d < best.offM) best = Fix(i, nav.dist[i] + (nav.dist[i + 1] - nav.dist[i]) * t, d)
        }
        return best
    }

    /** Travel direction of the route at this segment, degrees clockwise from north. */
    fun routeBearing(nav: Nav, seg: Int): Float {
        val i = seg.coerceIn(0, nav.size - 2)
        var j = i + 1
        while (j < nav.size - 1 && nav.dist[j] - nav.dist[i] < 30) j++
        val b = bearing(nav.lat[i], nav.lon[i], nav.lat[j], nav.lon[j])
        return ((b + 360) % 360).toFloat()
    }
}
