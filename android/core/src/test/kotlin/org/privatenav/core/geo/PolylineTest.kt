package org.privatenav.core.geo

import org.junit.Assert.assertEquals
import org.junit.Test

class PolylineTest {
    @Test fun decodesPolyline6() = assertEquals(
        listOf(LatLng(38.5, -120.2), LatLng(40.7, -120.95), LatLng(43.252, -126.453)),
        decodePolyline6("_izlhA~rlgdF_{geC~ywl@_kwzCn`{nI"),
    )

    @Test fun projectsOntoLine() {
        val l = Polyline(listOf(LatLng(0.0, 0.0), LatLng(0.0, 0.01)))
        val p = l.project(LatLng(0.0001, 0.005))
        assertEquals(556.6, p.alongM, 2.0)
        assertEquals(11.1, p.offsetM, 0.5)
        assertEquals(90.0, p.bearingDeg, 0.5)
    }

    @Test fun pointAtAndSlice() {
        val l = Polyline(listOf(LatLng(0.0, 0.0), LatLng(0.0, 0.01), LatLng(0.01, 0.01)))
        val mid = l.pointAt(l.lengthM / 4)
        assertEquals(0.005, mid.lon, 1e-4)
        val s = l.slice(500.0, 1_500.0)
        assertEquals(1_000.0, s.lengthM, 1.0)
        assertEquals(3, s.points.size)
    }
}
