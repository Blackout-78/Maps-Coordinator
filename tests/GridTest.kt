import app.mapscoordinator.Mgrs
import kotlin.math.abs

// Expected numbers come from the independent Python "utm" and "mgrs" libraries.
var bad = 0
fun check(name: String, ok: Boolean, got: Any) { if (!ok) bad++; println((if (ok) "PASS " else "FAIL ") + name + " -> " + got) }

fun main() {
    val z = Mgrs.zoneOf(33.6396, -112.0654)
    check("zone Phoenix", z == 12, z)
    val (e, n) = Mgrs.toUtm(33.6396, -112.0654, z)
    check("UTM Phoenix", abs(e - 401196.84) < 0.5 && abs(n - 3722705.63) < 0.5, "$e $n")
    val back = Mgrs.fromUtm(z, true, e, n)!!
    check("round trip", abs(back.first - 33.6396) < 1e-6 && abs(back.second + 112.0654) < 1e-6, back)
    check("full grid", Mgrs.format(33.6396, -112.0654) == "12S VC 01196 22705", Mgrs.format(33.6396, -112.0654))
    check("short grid", Mgrs.short(33.6396, -112.0654) == "12S VC 011 227", Mgrs.short(33.6396, -112.0654))
    for ((mpp, want) in listOf(0.5 to 100, 1.2 to 100, 1.9 to 1000, 12.0 to 1000, 30.0 to 10000, 400.0 to 100000))
        check("step at $mpp", Mgrs.gridStep(mpp) == want, Mgrs.gridStep(mpp))
    check("1 km label", Mgrs.gridLabel(401000, 1000) == "01", Mgrs.gridLabel(401000, 1000))
    check("100 m label", Mgrs.gridLabel(401100, 100) == "011", Mgrs.gridLabel(401100, 100))
    check("10 km label", Mgrs.gridLabel(3720000, 10000) == "2", Mgrs.gridLabel(3720000, 10000))
    check("100 km label", Mgrs.gridLabel(3700000, 100000) == "", Mgrs.gridLabel(3700000, 100000))
    check("lat/lon text", Mgrs.latLon(33.6396, -112.0654) == "33.63960° N  112.06540° W", Mgrs.latLon(33.6396, -112.0654))
    println(if (bad == 0) "ALL PASS" else "$bad FAILED")
    if (bad != 0) kotlin.system.exitProcess(1)
}
