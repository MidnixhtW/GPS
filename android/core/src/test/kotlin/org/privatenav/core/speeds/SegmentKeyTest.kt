package org.privatenav.core.speeds

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.decodePolyline6
import org.privatenav.core.testing.encodePolyline6

/** The shared vectors in packs/schema/segment-key-vectors.json, which the pipeline and the hub also test. */
class SegmentKeyTest {
    private val vectors = Json.parseToJsonElement(
        SegmentKeyTest::class.java.getResourceAsStream("/pack/segment-key-vectors.json")!!.readBytes().decodeToString(),
    ).jsonArray

    private fun shapeOf(v: kotlinx.serialization.json.JsonElement): List<LatLng> =
        v.jsonObject["shape"]!!.jsonArray.map { p -> p.jsonArray.let { LatLng(it[1].jsonPrimitive.double, it[0].jsonPrimitive.double) } }

    @Test fun vectors() {
        assertTrue(vectors.size >= 9)
        for (v in vectors) {
            val o = v.jsonObject
            val way = o["way_id"]!!.jsonPrimitive.long
            val shape = shapeOf(v)
            val note = o["note"]!!.jsonPrimitive.content
            assertEquals(note, o["text"]!!.jsonPrimitive.content, SegmentKey.text(way, shape))
            assertEquals(note, o["key"]!!.jsonPrimitive.content, SegmentKey.of(way, shape))
        }
    }

    @Test fun polyline6RoundTripKeepsTheKey() {
        for (v in vectors) {
            val way = v.jsonObject["way_id"]!!.jsonPrimitive.long
            val shape = shapeOf(v)
            assertEquals(SegmentKey.of(way, shape), SegmentKey.of(way, decodePolyline6(encodePolyline6(shape))))
        }
    }

    @Test(expected = IllegalArgumentException::class) fun onePointIsRefused() {
        SegmentKey.of(1, listOf(LatLng(1.0, 2.0)))
    }
}
