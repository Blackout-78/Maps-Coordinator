package app.mapscoordinator

import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlin.math.tan

/** Web map tile arithmetic for the aerial photo file. */
object PhotoMath {
    fun tileX(lon: Double, z: Int): Int = floor((lon + 180.0) / 360.0 * (1 shl z)).toInt()
    fun tileY(lat: Double, z: Int): Int = floor((1.0 - asinh(tan(Math.toRadians(lat))) / PI) / 2.0 * (1 shl z)).toInt()
    fun lon(x: Int, z: Int): Double = x.toDouble() / (1 shl z) * 360.0 - 180.0
    fun lat(y: Int, z: Int): Double = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * y / (1 shl z)))))
    /** The photo level closest to the map's metres per screen pixel. */
    fun zoom(mpp: Double, lat: Double, min: Int, max: Int): Int =
        (ln(156543.03392 * cos(Math.toRadians(lat)) / mpp) / ln(2.0)).roundToInt().coerceIn(min, max)
    /** The photo file counts rows from the bottom. */
    fun tmsRow(y: Int, z: Int): Int = (1 shl z) - 1 - y
}
