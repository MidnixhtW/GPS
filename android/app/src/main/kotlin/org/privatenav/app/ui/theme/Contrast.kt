package org.privatenav.app.ui.theme

import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** WCAG 2.x contrast math on sRGB colors. */
object Contrast {
    /** [fg] painted over an opaque [bg] (alpha compositing in sRGB, as the screen does). */
    fun over(fg: Color, bg: Color): Color {
        val a = fg.alpha
        return Color(
            red = fg.red * a + bg.red * (1 - a),
            green = fg.green * a + bg.green * (1 - a),
            blue = fg.blue * a + bg.blue * (1 - a),
        )
    }

    fun luminance(c: Color): Double {
        fun ch(v: Float): Double = v.toDouble().let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * ch(c.red) + 0.7152 * ch(c.green) + 0.0722 * ch(c.blue)
    }

    /** Contrast ratio of [fg] (composited over [bg] if translucent) against [bg]. */
    fun ratio(fg: Color, bg: Color): Double {
        val l1 = luminance(over(fg, bg))
        val l2 = luminance(bg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}
