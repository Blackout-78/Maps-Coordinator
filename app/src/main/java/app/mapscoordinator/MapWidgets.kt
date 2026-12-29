package app.mapscoordinator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.View

/** A real compass: the red needle is true north (map north), the thin grey one is where a magnetic compass points. */
class CompassView(ctx: Context) : View(ctx) {
    var bearingUp = 0f
        set(v) { if (field != v) { field = v; invalidate() } }
    /** Degrees magnetic north is east of true north; null until there is a GPS fix. */
    var declination: Float? = null
        set(v) { if (field != v) { field = v; invalidate() } }
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val needle = Path()

    override fun onDraw(c: Canvas) {
        val x = width / 2f; val y = height / 2f
        val r = width / 2f - 2 * d
        p.style = Paint.Style.FILL; p.color = Pal.card
        c.drawCircle(x, y, r, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2 * d; p.color = Pal.ring
        c.drawCircle(x, y, r, p)
        c.save()
        c.rotate(-bearingUp, x, y)
        p.style = Paint.Style.FILL
        needle.reset(); needle.moveTo(x, y - r * 0.5f); needle.lineTo(x - r * 0.24f, y); needle.lineTo(x + r * 0.24f, y); needle.close()
        p.color = Color.parseColor("#9E1B1B"); c.drawPath(needle, p)
        needle.reset(); needle.moveTo(x, y + r * 0.72f); needle.lineTo(x - r * 0.24f, y); needle.lineTo(x + r * 0.24f, y); needle.close()
        p.color = Color.parseColor("#999999"); c.drawPath(needle, p)
        declination?.let {
            c.save(); c.rotate(it, x, y)
            p.style = Paint.Style.STROKE; p.strokeWidth = 2 * d; p.color = Color.parseColor("#777777")
            c.drawLine(x, y, x, y - r * 0.52f, p)   // stops short of the TN letters
            c.restore()
        }
        p.style = Paint.Style.FILL
        p.color = Pal.redText; p.textSize = 10 * d; p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = Paint.Align.CENTER
        c.drawText("TN", x, y - r * 0.56f, p)
        c.restore()
    }
}

/** Scale bar in feet or miles for the current zoom. */
class ScaleView(ctx: Context) : View(ctx) {
    var mpp = 4.0
        set(v) { if (field != v) { field = v; invalidate() } }
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
    private val feet = intArrayOf(20, 50, 100, 200, 500, 1000, 2000)
    private val miles = doubleArrayOf(0.5, 1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0, 200.0, 500.0)

    override fun onDraw(c: Canvas) {
        val max = width - 4 * d
        var label = "20 ft"; var metres = 20 / 3.28084
        for (f in feet) if (f / 3.28084 / mpp <= max) { label = "$f ft"; metres = f / 3.28084 }
        for (m in miles) if (m * 1609.344 / mpp <= max) {
            label = (if (m < 1) "0.5" else m.toInt().toString()) + " mi"; metres = m * 1609.344
        }
        val w = (metres / mpp).toFloat().coerceAtMost(max)
        val x = width / 2f; val y = height - 6 * d
        p.textSize = 12 * d
        p.style = Paint.Style.STROKE; p.strokeWidth = 3 * d; p.color = Pal.of("#FFFFFF", "#0B0B0D")
        c.drawText(label, x, y - 9 * d, p)
        p.style = Paint.Style.FILL; p.color = Pal.ink
        c.drawText(label, x, y - 9 * d, p)
        p.strokeWidth = 2 * d
        c.drawLine(x - w / 2, y, x + w / 2, y, p)
        c.drawLine(x - w / 2, y - 6 * d, x - w / 2, y + d, p)
        c.drawLine(x + w / 2, y - 6 * d, x + w / 2, y + d, p)
    }
}
