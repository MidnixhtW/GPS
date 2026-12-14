package org.privatenav.core.nav

import org.privatenav.core.geo.Polyline
import org.privatenav.core.hub.Report
import org.privatenav.core.hub.ReportSource

/** Picks the driver report to ask "Still there?" about: user reports only, once per trip, never your own. */
object StillThere {
    const val AHEAD_M = 482.8 // 0.3 mi
    const val MAX_OFFSET_M = 30.0

    fun candidate(route: Polyline, alongM: Double, reports: List<Report>, asked: Set<String>, ownIds: Set<String>): Pair<Report, Double>? {
        if (route.points.size < 2) return null
        return reports.asSequence()
            .filter { it.source == ReportSource.USER && it.id !in asked && it.id !in ownIds }
            .map { it to route.project(it.at) }
            .filter { (_, p) -> p.offsetM <= MAX_OFFSET_M && p.alongM - alongM > 0.0 && p.alongM - alongM <= AHEAD_M }
            .minByOrNull { (_, p) -> p.alongM }
            ?.let { (r, p) -> r to p.alongM }
    }
}
