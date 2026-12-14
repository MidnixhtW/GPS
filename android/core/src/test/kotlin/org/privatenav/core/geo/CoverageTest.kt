package org.privatenav.core.geo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverageTest {
    private fun json(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
    private val square = "[[0,0],[1,0],[1,1],[0,1],[0,0]]"
    private val hole = "[[0.4,0.4],[0.6,0.4],[0.6,0.6],[0.4,0.6],[0.4,0.4]]"

    @Test fun coverageWithHole() {
        val c = Coverage.parse(json("""{"type":"Polygon","coordinates":[$square,$hole]}"""))!!
        assertTrue(c.contains(LatLng(0.1, 0.1)))
        assertFalse(c.contains(LatLng(0.5, 0.5)))
        assertFalse(c.contains(LatLng(2.0, 2.0)))
    }

    @Test fun multiPolygon() {
        val second = "[[2,2],[3,2],[3,3],[2,3],[2,2]]"
        val c = Coverage.parse(json("""{"type":"MultiPolygon","coordinates":[[$square],[$second]]}"""))!!
        assertTrue(c.contains(LatLng(2.5, 2.5)))
        assertFalse(c.contains(LatLng(1.5, 1.5)))
    }

    @Test fun rejectsPoint() = assertNull(Coverage.parse(buildJsonObject { put("type", "Point") }))

    @Test fun rejectsEmptyAndMalformed() {
        assertNull(Coverage.parse(json("""{"type":"Polygon","coordinates":[]}""")))
        assertNull(Coverage.parse(json("""{"type":"Polygon","coordinates":[[[0,0],[1,1]]]}""")))
        assertNull(Coverage.parse(json("""{"type":"Polygon","coordinates":[[["a",0],[1,0],[1,1],[0,0]]]}""")))
    }

    @Test fun fractionOutside() {
        val c = Coverage.parse(json("""{"type":"Polygon","coordinates":[$square]}"""))!!
        val line = Polyline(listOf(LatLng(0.5, 0.0), LatLng(0.5, 2.0)))
        assertEquals(0.5, c.fractionOutside(line), 0.05)
    }
}
