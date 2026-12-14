package org.privatenav.core.traffic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The port of hub/src/traffic/file.rs against golden files the hub's own writer made
 * (bundle/tests/test_traffic_golden.py, hub/examples/write_test_speeds.rs).
 */
class TrafficTarTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun golden(name: String): ByteArray = javaClass.getResourceAsStream("/traffic/$name")!!.use { it.readBytes() }

    private data class Item(val edge: Long, val kmh: Int)

    private val spec = Json.parseToJsonElement(String(golden("golden-speeds.json"))).jsonObject
    private val secs = spec["unix_secs"]!!.jsonPrimitive.long
    private val items = spec["speeds"]!!.jsonArray.map {
        Item(it.jsonObject["edge_id"]!!.jsonPrimitive.long, it.jsonObject["speed_kmh"]!!.jsonPrimitive.int)
    }

    private fun copyOf(name: String): File = tmp.newFile().also { it.writeBytes(golden(name)) }

    @Test fun parsesIndex() {
        TrafficTar(copyOf("golden-zeroed.tar")).use { t ->
            assertTrue(t.tileCount >= 1)
            for (i in items) assertTrue(t.hasEdge(i.edge))
            assertFalse(t.hasEdge(0x7L)) // a tile the file doesn't hold
            for (i in items) assertEquals(0L, t.read(i.edge))
        }
    }

    @Test fun encodesLikeTheHub() {
        // hub/src/traffic/file.rs encodes_speeds
        assertEquals(68_451_043_860L, TrafficTar.encodeSpeed(40))
        assertEquals(68_451_041_409L, TrafficTar.encodeSpeed(0)) // clamped to 2 km/h, never 0 (closed)
        assertEquals(68_451_057_534L, TrafficTar.encodeSpeed(300)) // clamped to 252
        assertEquals(3L, TrafficTar.encodeSpeed(5) and 0x7F) // 2.5 rounds half away from zero
    }

    @Test fun writesMatchGoldenBytes() {
        val f = copyOf("golden-zeroed.tar")
        TrafficTar(f).use { t ->
            for (i in items) t.write(i.edge, i.kmh)
            for (i in items) t.touch(i.edge, secs)
            t.flush()
            for (i in items) assertEquals(TrafficTar.encodeSpeed(i.kmh), t.read(i.edge))
        }
        assertArrayEquals(golden("golden-speeds.tar"), f.readBytes())
    }

    @Test fun zeroAllMatchesZeroedGolden() {
        val f = copyOf("golden-zeroed.tar")
        TrafficTar(f).use { t ->
            for (i in items) t.write(i.edge, i.kmh)
            t.zeroAll()
        }
        assertArrayEquals(golden("golden-zeroed.tar"), f.readBytes())
        // From the written file: every speed slot is zero again; only the last-update stamps stay, as in the hub.
        val g = copyOf("golden-speeds.tar")
        TrafficTar(g).use { t ->
            t.zeroAll()
            for (i in items) assertEquals(0L, t.read(i.edge))
        }
        val zeroed = golden("golden-zeroed.tar")
        val after = g.readBytes()
        val diff = after.indices.filter { after[it] != zeroed[it] }.map { it / 8L }.toSet()
        TrafficTar(copyOf("golden-zeroed.tar")).use { t ->
            assertEquals(items.map { t.headerWordOf(it.edge) / 8 }.toSet(), diff)
        }
        // null is "no speed": the slot is zeroed.
        TrafficTar(copyOf("golden-speeds.tar")).use { t ->
            t.write(items[0].edge, null)
            assertEquals(0L, t.read(items[0].edge))
        }
    }

    @Test fun unknownEdgeIgnored() {
        val f = copyOf("golden-zeroed.tar")
        TrafficTar(f).use { t ->
            t.write(0x7L, 50) // tile not in the file
            val e = items[0].edge
            val outOfRange = (e and 0x1FFFFFFL) or (0x1FFFFFL shl 25) // same tile, local id past its edges
            t.write(outOfRange, 50)
            t.touch(0x7L, secs)
        }
        assertArrayEquals(golden("golden-zeroed.tar"), f.readBytes())
    }

    @Test fun neverChangesFileLength() {
        val f = copyOf("golden-zeroed.tar")
        val len = f.length()
        TrafficTar(f).use { t ->
            for (i in items) t.write(i.edge, i.kmh)
            t.zeroAll()
            t.flush()
        }
        assertEquals(len, f.length())
    }

    @Test fun refusesBrokenFiles() {
        val bytes = golden("golden-zeroed.tar")
        val short = tmp.newFile().also { it.writeBytes(bytes.copyOf(600)) }
        assertThrows(TrafficTarException::class.java) { TrafficTar(short) }
        val wrongName = tmp.newFile().also { it.writeBytes(bytes.copyOf().also { b -> b[0] = 'x'.code.toByte() }) }
        assertThrows(TrafficTarException::class.java) { TrafficTar(wrongName) }
        // A tile with traffic_tile_version 2 (hub: rejects_wrong_version).
        val off = java.nio.ByteBuffer.wrap(bytes, 512, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN).long.toInt()
        val v2 = bytes.copyOf().also { b -> b[off + 20] = 2 }
        assertThrows(TrafficTarException::class.java) { TrafficTar(tmp.newFile().also { it.writeBytes(v2) }) }
    }
}
