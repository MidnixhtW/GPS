package org.privatenav.core.routing

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.settings.Units

class ValhallaOptionsTest {
    private fun JsonObject.auto(k: String) = this["costing_options"]!!.jsonObject["auto"]!!.jsonObject[k]!!.jsonPrimitive.double

    @Test fun defaultsSingleStop() {
        val o = ValhallaOptions.build(RouteOptions(), emptyList(), Units.MILES, 1)
        assertEquals(JsonPrimitive(0), o["date_time"]!!.jsonObject["type"])
        assertEquals(JsonPrimitive(2), o["alternates"])
        assertEquals(JsonPrimitive("miles"), o["units"])
        assertEquals(JsonPrimitive("en-US"), o["language"])
        assertNull(o["exclude_polygons"])
        assertEquals(0.5, o.auto("use_tolls"), 0.0); assertEquals(1.0, o.auto("use_highways"), 0.0); assertEquals(0.5, o.auto("use_ferry"), 0.0)
    }

    @Test fun avoidAll() {
        val o = ValhallaOptions.build(RouteOptions(true, true, true), emptyList(), Units.KILOMETERS, 1)
        listOf("use_tolls", "use_highways", "use_ferry").forEach { assertEquals(0.0, o.auto(it), 0.0) }
        assertEquals(JsonPrimitive("kilometers"), o["units"])
    }

    @Test fun noAlternatesWithStops() = assertNull(ValhallaOptions.build(RouteOptions(), emptyList(), Units.MILES, 3)["alternates"])

    @Test fun closureSquare() {
        val ring = ValhallaOptions.build(RouteOptions(), listOf(LatLng(60.0, 10.0)), Units.MILES, 1)["exclude_polygons"]!!.jsonArray.single().jsonArray
        assertEquals(5, ring.size); assertEquals(ring.first(), ring.last())
        assertEquals(10.0006, ring.maxOf { it.jsonArray[0].jsonPrimitive.double }, 1e-6)
        assertEquals(60.0003, ring.maxOf { it.jsonArray[1].jsonPrimitive.double }, 1e-6)
    }
}
