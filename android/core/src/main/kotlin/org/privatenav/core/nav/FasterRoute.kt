package org.privatenav.core.nav

import kotlin.math.roundToInt

object FasterRoute {
    const val MIN_SAVING_S = 180.0

    /** Offer when it saves ≥ 3 min, or when it avoids a closure on the current route (any saving). */
    fun evaluate(currentRemainingS: Double, candidateS: Double, currentClosures: Int, candidateClosures: Int, currentCrashes: Int): Pair<Int, FasterReason>? {
        val saving = currentRemainingS - candidateS
        val avoidsClosure = currentClosures > 0 && candidateClosures == 0
        if (saving < MIN_SAVING_S && !avoidsClosure) return null
        val reason = when {
            currentClosures > 0 -> FasterReason.CLOSURE
            currentCrashes > 0 -> FasterReason.CRASH
            else -> FasterReason.TRAFFIC
        }
        return (saving.coerceAtLeast(0.0) / 60.0).roundToInt() to reason
    }
}
