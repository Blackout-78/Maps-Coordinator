import app.mapscoordinator.PhotoMath
import kotlin.math.abs

var bad = 0
fun check(name: String, ok: Boolean, got: Any) { if (!ok) bad++; println((if (ok) "PASS " else "FAIL ") + name + " -> " + got) }

fun main() {
    // Phoenix, zoom 16: tile 12367 / 26341 by the standard web-map formula
    check("tile x", PhotoMath.tileX(-112.0654, 16) == 12367, PhotoMath.tileX(-112.0654, 16))
    check("tile y", PhotoMath.tileY(33.6396, 16) == 26258, PhotoMath.tileY(33.6396, 16))
    check("left edge", PhotoMath.lon(12367, 16) <= -112.0654 && PhotoMath.lon(12368, 16) > -112.0654, PhotoMath.lon(12367, 16))
    check("top edge", PhotoMath.lat(26258, 16) >= 33.6396 && PhotoMath.lat(26259, 16) < 33.6396, PhotoMath.lat(26258, 16))
    check("zoom default view", PhotoMath.zoom(1.9, 33.5, 10, 16) == 16, PhotoMath.zoom(1.9, 33.5, 10, 16))
    check("zoom very close", PhotoMath.zoom(0.3, 33.5, 10, 16) == 16, PhotoMath.zoom(0.3, 33.5, 10, 16))
    check("zoom town", PhotoMath.zoom(16.0, 33.5, 10, 16) == 13, PhotoMath.zoom(16.0, 33.5, 10, 16))
    check("zoom far", PhotoMath.zoom(600.0, 33.5, 10, 16) == 10, PhotoMath.zoom(600.0, 33.5, 10, 16))
    check("database row is flipped", PhotoMath.tmsRow(26258, 16) == 39277, PhotoMath.tmsRow(26258, 16))
    println(if (bad == 0) "ALL PASS" else "$bad FAILED")
    if (bad != 0) kotlin.system.exitProcess(1)
}
