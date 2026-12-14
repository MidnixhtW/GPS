package org.privatenav.core.pack

import org.privatenav.core.geo.Polyline
import org.privatenav.core.geo.Tile12
import org.privatenav.core.geo.decodePolyline6
import org.privatenav.core.poi.Poi
import org.privatenav.core.poi.poiOf
import org.privatenav.core.speeds.Segment
import org.privatenav.core.speeds.SegmentId
import org.privatenav.core.speeds.SegmentKey

/** A pack segment and its Valhalla edge id, which the traffic file writer needs (Task 43). */
data class PackSegment(val segment: Segment, val edgeId: Long)

/**
 * Reads a pack's data.sqlite (packs/schema/data.sql; spec §7.1): segments by zoom-12 tile, a segment by key, and places
 * by tile. It feeds the v1 code (SegmentMatcher, SpeedSampler, traffic lines, along-route places, cameras) through the
 * same [Segment] and [Poi] types, so inside a pack none of that asks a server. Shapes are polyline6, so their keys
 * recompute exactly with [SegmentKey].
 */
class PackData(private val db: PackDb) {
    /** Every segment whose shape touches [tile] (the `segment_tiles` join), with its key. Bad rows are skipped. */
    fun segmentsInTile(tile: Tile12): List<Segment> = db.query(
        "SELECT s.key, s.way_id, s.idx, s.road_class, s.shape FROM segment_tiles t JOIN segments s ON s.key = t.key " +
            "WHERE t.tile_x = ? AND t.tile_y = ? ORDER BY s.key",
        listOf(tile.x, tile.y),
    ) { st -> segmentOf(st.getText(0), st.isNull(1), st.getLong(1), st.getLong(2), textOrNull(st, 3), textOrNull(st, 4)) }
        .filterNotNull()

    /** The segment with [key] and its edge id, or null. */
    fun segment(key: String): PackSegment? {
        if (!SegmentKey.isValid(key)) return null
        return db.query(
            "SELECT s.key, s.way_id, s.idx, s.road_class, s.shape, s.edge_id FROM segments s WHERE s.key = ?",
            listOf(key),
        ) { st ->
            val seg = segmentOf(st.getText(0), st.isNull(1), st.getLong(1), st.getLong(2), textOrNull(st, 3), textOrNull(st, 4))
            if (seg == null || st.isNull(5)) null else PackSegment(seg, st.getLong(5))
        }.firstOrNull()
    }

    /** The places in [tile], in id order, as [org.privatenav.core.poi.parsePoiTile] would give them. */
    fun placesInTile(tile: Tile12): List<Poi> = db.query(
        "SELECT k, lat, lon, n, m, s, d FROM places WHERE tile_x = ? AND tile_y = ? ORDER BY id",
        listOf(tile.x, tile.y),
    ) { st ->
        val k = textOrNull(st, 0)
        if (k == null || st.isNull(1) || st.isNull(2)) {
            null
        } else {
            val sockets = textOrNull(st, 5)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            val m = if (st.isNull(4)) null else st.getLong(4).toInt()
            poiOf(k, st.getDouble(1), st.getDouble(2), textOrNull(st, 3), m, sockets, textOrNull(st, 6)?.trim()?.toIntOrNull())
        }
    }.filterNotNull()

    private fun textOrNull(st: androidx.sqlite.SQLiteStatement, i: Int): String? = if (st.isNull(i)) null else st.getText(i)

    private fun segmentOf(key: String, wayNull: Boolean, way: Long, idx: Long, roadClass: String?, shape: String?): Segment? {
        if (wayNull || roadClass == null || shape == null || !SegmentKey.isValid(key)) return null
        val pts = try { decodePolyline6(shape) } catch (_: Exception) { return null }
        if (pts.size < 2) return null
        return Segment(SegmentId(way, idx.toInt()), roadClass, Polyline(pts), key)
    }
}
