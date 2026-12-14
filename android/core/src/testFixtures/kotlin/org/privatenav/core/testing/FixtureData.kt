package org.privatenav.core.testing

import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Tile12
import org.privatenav.core.pack.PackDb
import org.privatenav.core.pack.createForTest

/** Builds a pack's data.sqlite (packs/schema/data.sql) from a few rows, for app and core tests. */
object FixtureData {
    /** One segment row; it is listed in every tile its points fall in. */
    data class Seg(val key: String, val wayId: Long, val index: Int, val edgeId: Long, val roadClass: String, val shape: List<LatLng>)

    /** One places row, as data.sql stores it (`s` comma-joined, `d` text). */
    data class Place(val k: String, val at: LatLng, val n: String? = null, val m: Int? = null, val s: String? = null, val d: String? = null)

    fun bytes(segments: List<Seg>, places: List<Place> = emptyList()): ByteArray {
        val schema = FixtureData::class.java.getResourceAsStream("/pack-fixtures/data.sql")!!.use { it.readBytes().decodeToString() }
        val f = java.io.File.createTempFile("fixture-data", ".sqlite").apply { delete() }
        try {
            PackDb.createForTest(f, schema).use { db ->
                db.exec("INSERT INTO meta(k, v) VALUES ('format', '1')")
                for (s in segments) {
                    val tiles = s.shape.map(Tile12::of).distinct()
                    db.exec(
                        "INSERT INTO segments(key, way_id, idx, edge_id, road_class, tile_x, tile_y, shape) VALUES (?,?,?,?,?,?,?,?)",
                        listOf(s.key, s.wayId, s.index, s.edgeId, s.roadClass, tiles[0].x, tiles[0].y, encodePolyline6(s.shape)),
                    )
                    tiles.forEach { t -> db.exec("INSERT INTO segment_tiles(tile_x, tile_y, key) VALUES (?,?,?)", listOf(t.x, t.y, s.key)) }
                }
                places.forEachIndexed { i, p ->
                    val t = Tile12.of(p.at)
                    db.exec(
                        "INSERT INTO places(id, k, lat, lon, n, m, s, d, tile_x, tile_y) VALUES (?,?,?,?,?,?,?,?,?,?)",
                        listOf(i + 1, p.k, p.at.lat, p.at.lon, p.n, p.m, p.s, p.d, t.x, t.y),
                    )
                }
            }
            return f.readBytes()
        } finally {
            f.delete()
        }
    }
}
