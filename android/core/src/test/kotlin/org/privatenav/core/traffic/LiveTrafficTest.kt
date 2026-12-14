package org.privatenav.core.traffic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.privatenav.core.hub.TileSpeed
import java.io.File

class LiveTrafficTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun golden(name: String): ByteArray = javaClass.getResourceAsStream("/traffic/$name")!!.use { it.readBytes() }

    private val speeds = Json.parseToJsonElement(String(golden("golden-speeds.json"))).jsonObject["speeds"]!!.jsonArray.map {
        Triple(it.jsonObject["key"]!!.jsonPrimitive.content, it.jsonObject["edge_id"]!!.jsonPrimitive.long, it.jsonObject["speed_kmh"]!!.jsonPrimitive.int)
    }
    private val edges = speeds.associate { it.first to it.second }

    private var now = 1_000_000L
    private lateinit var file: File
    private var tar: TrafficTar? = null

    private fun live(withTar: Boolean = true): LiveTraffic {
        file = tmp.newFile().also { it.writeBytes(golden("golden-zeroed.tar")) }
        tar = if (withTar) TrafficTar(file) else null
        return LiveTraffic({ tar }, { edges[it] }, { now })
    }

    @After fun close() { tar?.close() }

    private fun read(edge: Long) = TrafficTar(file).use { it.read(edge) }

    @Test fun writesKnownKeys() {
        val l = live()
        assertEquals(0L, l.changedSinceMs)
        l.update(speeds.map { TileSpeed(segment = it.first, speedKmh = it.third) })
        for ((_, edge, kmh) in speeds) assertEquals(TrafficTar.encodeSpeed(kmh), read(edge))
        assertEquals(now, l.changedSinceMs)
        // The same speeds again change nothing in the file.
        now += 60_000
        l.update(speeds.map { TileSpeed(segment = it.first, speedKmh = it.third) })
        assertEquals(now - 60_000, l.changedSinceMs)
        // A new value does.
        l.update(listOf(TileSpeed(segment = speeds[0].first, speedKmh = 33)))
        assertEquals(TrafficTar.encodeSpeed(33), read(speeds[0].second))
        assertEquals(now, l.changedSinceMs)
    }

    @Test fun ignoresUnknownKeys() {
        val l = live()
        l.update(
            listOf(
                TileSpeed(segment = "0123456789abcdef", speedKmh = 50), // not in the pack
                TileSpeed(wayId = 100, index = 0, speedKmh = 50), // legacy rows carry no key: never written
                TileSpeed(segment = "NOT-HEX", speedKmh = 50),
            ),
        )
        assertEquals(0L, l.changedSinceMs)
        assertArrayEquals(golden("golden-zeroed.tar"), file.readBytes())
    }

    @Test fun expiresAfter15Minutes() {
        val l = live()
        l.update(listOf(TileSpeed(segment = speeds[0].first, speedKmh = 20)))
        now += 10 * 60_000
        l.update(listOf(TileSpeed(segment = speeds[1].first, speedKmh = 45)))
        now += 5 * 60_000 // the first is now exactly 15 minutes old
        l.expire()
        assertEquals(TrafficTar.encodeSpeed(20), read(speeds[0].second))
        now += 1
        l.expire()
        assertEquals(0L, read(speeds[0].second))
        assertEquals(TrafficTar.encodeSpeed(45), read(speeds[1].second))
        assertEquals(now, l.changedSinceMs)
        // Seen again in a later fetch: its age starts over.
        l.update(listOf(TileSpeed(segment = speeds[1].first, speedKmh = 45)))
        now += LiveTraffic.EXPIRY_MS
        l.expire()
        assertEquals(TrafficTar.encodeSpeed(45), read(speeds[1].second))
    }

    @Test fun clearZeroesAll() {
        val l = live()
        l.update(speeds.map { TileSpeed(segment = it.first, speedKmh = it.third) })
        now += 1_000
        l.clear()
        for ((_, edge, _) in speeds) assertEquals(0L, read(edge))
        assertEquals(now, l.changedSinceMs)
        // Nothing is left to expire.
        now += LiveTraffic.EXPIRY_MS * 2
        val before = l.changedSinceMs
        l.expire()
        assertEquals(before, l.changedSinceMs)
    }

    @Test fun noTarIsNoop() {
        val l = live(withTar = false)
        l.update(speeds.map { TileSpeed(segment = it.first, speedKmh = it.third) })
        l.expire()
        l.clear()
        assertEquals(0L, l.changedSinceMs)
        assertTrue(file.readBytes().contentEquals(golden("golden-zeroed.tar")))
    }

    @Test fun reapplyRestoresSpeedsSomethingElseZeroed() {
        // The traffic probe zeroes its edges when done; a live speed already on one must come back.
        val l = live()
        l.update(listOf(TileSpeed(segment = speeds[0].first, speedKmh = 20)))
        tar!!.write(speeds[0].second, null); tar!!.flush()
        assertEquals(0L, read(speeds[0].second))
        l.reapply(setOf(speeds[0].second))
        assertEquals(TrafficTar.encodeSpeed(20), read(speeds[0].second))
        // An edge it holds no speed for stays as it is.
        l.reapply(setOf(speeds[1].second))
        assertEquals(0L, read(speeds[1].second))
    }

    @Test fun keysThePackLacksAreLookedUpOnce() {
        file = tmp.newFile().also { it.writeBytes(golden("golden-zeroed.tar")) }
        tar = TrafficTar(file)
        val asked = mutableListOf<String>()
        val l = LiveTraffic({ tar }, { asked += it; edges[it] }, { now })
        repeat(3) { l.update(listOf(TileSpeed(segment = "0123456789abcdef", speedKmh = 50))) }
        assertEquals(listOf("0123456789abcdef"), asked)
    }

    /** A lookup that fails (data.sqlite couldn't be opened for a moment) is not a miss: the key is asked again later. */
    @Test fun failedLookupsAreNotCachedAsMisses() {
        file = tmp.newFile().also { it.writeBytes(golden("golden-zeroed.tar")) }
        tar = TrafficTar(file)
        var readable = false
        val asked = mutableListOf<String>()
        val l = LiveTraffic({ tar }, { key ->
            asked += key
            if (!readable) throw java.io.IOException("data.sqlite unavailable")
            edges[key]
        }, { now })
        val (key, edge, kmh) = speeds[0]
        l.update(listOf(TileSpeed(segment = key, speedKmh = kmh)))
        assertEquals(0L, read(edge))
        readable = true
        l.update(listOf(TileSpeed(segment = key, speedKmh = kmh)))
        assertEquals(TrafficTar.encodeSpeed(kmh), read(edge))
        assertEquals(listOf(key, key), asked)
    }

    /** An SQLite error or a database closed under the lookup is "unreadable just now", like an IOException. */
    @Test fun databaseErrorsAreUnreadableNotMisses() {
        file = tmp.newFile().also { it.writeBytes(golden("golden-zeroed.tar")) }
        tar = TrafficTar(file)
        val (key, edge, kmh) = speeds[0]
        val errors = ArrayDeque<RuntimeException>(listOf(
            org.privatenav.core.pack.PackDbException("disk I/O error", null), IllegalStateException("closed"),
        ))
        val l = LiveTraffic({ tar }, { k -> errors.removeFirstOrNull()?.let { throw it }; edges[k] }, { now })
        repeat(3) { l.update(listOf(TileSpeed(segment = key, speedKmh = kmh))) }
        assertEquals(TrafficTar.encodeSpeed(kmh), read(edge))
    }

    /** Review P6 Minor 8: a programming error in the lookup surfaces instead of passing for "unreadable" forever. */
    @Test(expected = IllegalArgumentException::class)
    fun programmingErrorsSurface() {
        file = tmp.newFile().also { it.writeBytes(golden("golden-zeroed.tar")) }
        tar = TrafficTar(file)
        val l = LiveTraffic({ tar }, { throw IllegalArgumentException("bug") }, { now })
        l.update(listOf(TileSpeed(segment = speeds[0].first, speedKmh = 50)))
    }
}
