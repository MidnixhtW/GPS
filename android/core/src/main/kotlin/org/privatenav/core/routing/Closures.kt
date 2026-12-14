package org.privatenav.core.routing

import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
import org.privatenav.core.hub.Report
import org.privatenav.core.hub.ReportType

/** Closed-road reports (user and official) within [withinM] of the route: sent as areas to avoid. */
fun closuresOn(route: Polyline, reports: List<Report>, withinM: Double = 40.0): List<LatLng> =
    if (route.points.size < 2) emptyList()
    else reports.filter { it.type == ReportType.CLOSED && route.project(it.at).offsetM <= withinM }.map { it.at }

/** Count of reports of each type within [withinM] of the route (for route cards). */
fun reportsOn(route: Polyline, reports: List<Report>, withinM: Double = 40.0): Map<ReportType, Int> =
    if (route.points.size < 2) emptyMap()
    else reports.filter { route.project(it.at).offsetM <= withinM }.groupingBy { it.type }.eachCount()
