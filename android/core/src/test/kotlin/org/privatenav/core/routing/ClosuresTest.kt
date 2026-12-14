package org.privatenav.core.routing

import org.junit.Assert.assertEquals
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
import org.privatenav.core.hub.Report
import org.privatenav.core.hub.ReportSource
import org.privatenav.core.hub.ReportType

class ClosuresTest {
    private val route = Polyline(listOf(LatLng(33.749, -84.40), LatLng(33.749, -84.38)))
    private fun r(id: String, type: ReportType, offM: Double, src: ReportSource = ReportSource.USER) =
        Report(id, type, 33.749 + offM / 111_195.0, -84.39, src, 0, 0)

    @Test fun closuresNearRouteOnly() {
        val c = closuresOn(route, listOf(r("a", ReportType.CLOSED, 20.0), r("b", ReportType.CLOSED, 100.0), r("c", ReportType.CRASH, 5.0), r("d", ReportType.CLOSED, -10.0, ReportSource.OFFICIAL)))
        assertEquals(2, c.size)
    }

    @Test fun reportCounts() = assertEquals(
        mapOf(ReportType.CRASH to 2, ReportType.POLICE to 1),
        reportsOn(route, listOf(r("a", ReportType.CRASH, 5.0), r("b", ReportType.CRASH, -5.0), r("c", ReportType.POLICE, 0.0), r("d", ReportType.HAZARD, 300.0))),
    )
}
