package org.privatenav.core.pack

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Tile12
import org.privatenav.core.poi.parsePoiTile
import org.privatenav.core.speeds.SegmentId
import org.privatenav.core.speeds.SegmentKey
import org.privatenav.core.testing.encodePolyline6

/** PackData against a data.sqlite made from packs/schema/data.sql (spec §7.1, §11). */
class PackDataTest {
    @get:Rule val tmp = TemporaryFolder()
    private val opened = mutableListOf<PackDb>()

    @After fun close() = opened.forEach { it.close() }

    private val schema = PackDataTest::class.java.getResourceAsStream("/pack/data.sql")!!.use { it.readBytes().decodeToString() }

    private val shapeA = listOf(LatLng(33.749, -84.388), LatLng(33.7493, -84.3875), LatLng(33.7495, -84.387))
    private val shapeB = listOf(LatLng(33.7495, -84.387), LatLng(33.749, -84.388))
    private val tile = Tile12.of(shapeA[0])
    private val other = Tile12(tile.x + 5, tile.y)

    private fun data(): PackData {
        val f = java.io.File(tmp.root, "data-${opened.size}.sqlite")
        val db = PackDb.createForTest(f, schema)
        fun seg(key: String, way: Long, idx: Int, edge: Long, cls: String, shape: List<LatLng>, tiles: List<Tile12>) {
            db.exec(
                "INSERT INTO segments(key, way_id, idx, edge_id, road_class, tile_x, tile_y, shape) VALUES (?,?,?,?,?,?,?,?)",
                listOf(key, way, idx, edge, cls, tiles[0].x, tiles[0].y, encodePolyline6(shape)),
            )
            tiles.forEach { t -> db.exec("INSERT INTO segment_tiles(tile_x, tile_y, key) VALUES (?,?,?)", listOf(t.x, t.y, key)) }
        }
        seg(SegmentKey.of(19570471, shapeA), 19570471, 0, 1234, "primary", shapeA, listOf(tile))
        seg(SegmentKey.of(19570471, shapeB), 19570471, 1, 1235, "primary", shapeB, listOf(tile, other))
        seg("00000000000000ff", 99, 0, 77, "residential", shapeB, listOf(other))
        fun place(id: Int, k: String, lat: Double, lon: Double, n: String?, m: Int?, s: String?, d: String?, t: Tile12) =
            db.exec("INSERT INTO places(id, k, lat, lon, n, m, s, d, tile_x, tile_y) VALUES (?,?,?,?,?,?,?,?,?,?)", listOf(id, k, lat, lon, n, m, s, d, t.x, t.y))
        place(1, "fuel", 33.7491, -84.3881, "Corner Gas", null, null, null, tile)
        place(2, "charging", 33.7492, -84.3882, null, null, "ccs,type2", null, tile)
        place(3, "speed_camera", 33.7493, -84.3883, null, 55, null, "270", tile)
        place(4, "parking", 33.7494, -84.3884, "Deck", null, null, null, tile)
        place(5, "not_a_kind", 33.7495, -84.3885, null, null, null, null, tile)
        place(6, "fuel", 34.0, -84.0, "Elsewhere", null, null, null, other)
        db.close()
        return PackData(PackDb.open(f).also { opened += it })
    }

    @Test fun segmentsInTileDecodesShapes() {
        val segs = data().segmentsInTile(tile).sortedBy { it.id.index }
        assertEquals(listOf(SegmentId(19570471, 0), SegmentId(19570471, 1)), segs.map { it.id })
        assertEquals(listOf("primary", "primary"), segs.map { it.roadClass })
        assertEquals(shapeA, segs[0].line.points)
        assertEquals(shapeB, segs[1].line.points)
        // The key read back is the one SegmentKey computes from the decoded shape.
        segs.forEach { assertEquals(SegmentKey.of(it.id.wayId, it.line.points), it.key) }
        // A segment touching two tiles is in both.
        assertEquals(setOf(SegmentKey.of(19570471, shapeB), "00000000000000ff"), data().segmentsInTile(other).map { it.key }.toSet())
        assertTrue(data().segmentsInTile(Tile12(1, 1)).isEmpty())
    }

    @Test fun segmentByKey() {
        val d = data()
        val s = d.segment(SegmentKey.of(19570471, shapeA))!!
        assertEquals(1234L, s.edgeId)
        assertEquals(SegmentId(19570471, 0), s.segment.id)
        assertEquals(shapeA, s.segment.line.points)
        assertNull(d.segment("0123456789abcdef"))
        assertNull(d.segment("not a key"))
    }

    @Test fun placesInTileMatchPoiParser() {
        val json = """{"version":"v","places":[
            {"k":"fuel","lat":33.7491,"lon":-84.3881,"n":"Corner Gas"},
            {"k":"charging","lat":33.7492,"lon":-84.3882,"s":["ccs","type2"]},
            {"k":"speed_camera","lat":33.7493,"lon":-84.3883,"m":55,"d":270},
            {"k":"parking","lat":33.7494,"lon":-84.3884,"n":"Deck"},
            {"k":"not_a_kind","lat":33.7495,"lon":-84.3885}]}"""
        assertEquals(parsePoiTile(json), data().placesInTile(tile))
        assertEquals(listOf("Elsewhere"), data().placesInTile(other).map { it.name })
    }
}
