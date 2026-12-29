package app.mapscoordinator

import android.content.res.Configuration
import android.graphics.Color

/** Day and night colors. Night follows the phone's dark theme setting; red stays in both. */
object Pal {
    var night = false
    fun isNight(c: Configuration) = (c.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    fun of(day: String, dark: String): Int = Color.parseColor(if (night) dark else day)

    val card get() = of("#FFFFFF", "#17171A")
    val ink get() = of("#111111", "#F2F2F2")
    /** Ring around round buttons. */
    val ring get() = of("#AAAAAA", "#4A4A50")
    /** Red for text and outlines: brighter at night so it can be read on black. */
    val redText get() = of("#9E1B1B", "#FF6B6B")
}
