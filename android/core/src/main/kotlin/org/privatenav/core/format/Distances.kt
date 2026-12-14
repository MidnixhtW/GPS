package org.privatenav.core.format

import org.privatenav.core.settings.Units
import java.util.Locale
import kotlin.math.roundToInt

/** Short distance text in the user's units: "500 ft", "0.3 mi", "12 mi", "150 m", "1.2 km". */
object Distances {
    private const val M_PER_MI = 1609.344
    private const val FT_PER_M = 3.28084

    fun short(meters: Double, units: Units): String = when (units) {
        Units.MILES -> {
            val mi = meters / M_PER_MI
            when {
                mi < 0.1 -> "${roundTo(meters * FT_PER_M, 50)} ft"
                mi < 10 -> "${oneDecimal(mi)} mi"
                else -> "${mi.roundToInt()} mi"
            }
        }
        Units.KILOMETERS -> {
            val km = meters / 1000
            when {
                km < 1 -> "${roundTo(meters, 50)} m"
                km < 10 -> "${oneDecimal(km)} km"
                else -> "${km.roundToInt()} km"
            }
        }
    }

    /** Spoken-style text for labels: "500 feet", "0.3 miles", "150 meters", "1.2 kilometers". */
    fun long(meters: Double, units: Units): String {
        val s = short(meters, units)
        val (n, u) = s.split(' ')
        val one = n == "1"
        return "$n " + when (u) {
            "ft" -> if (one) "foot" else "feet"
            "mi" -> if (one) "mile" else "miles"
            "m" -> if (one) "meter" else "meters"
            else -> if (one) "kilometer" else "kilometers"
        }
    }

    private fun roundTo(v: Double, step: Int): Int = maxOf(step, ((v / step).roundToInt() * step))

    private fun oneDecimal(v: Double): String = String.format(Locale.US, "%.1f", v).removeSuffix(".0")
}
