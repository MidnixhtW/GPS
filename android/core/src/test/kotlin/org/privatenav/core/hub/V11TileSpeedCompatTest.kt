package org.privatenav.core.hub

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test
import org.privatenav.core.server.ServerJson

/**
 * Final review I2: v1.1 apps must decode a v2 full bundle's speed list. The model and the Json settings are v1.1's
 * exactly (android/core `HubModels.kt` and `ServerInfo.kt` at v1.1); the body is what the hub test
 * `v1_1_apps_decode_a_list_with_pack_only_rows` pins.
 */
class V11TileSpeedCompatTest {
    @Serializable
    private data class V11TileSpeed(
        @SerialName("way_id") val wayId: Long,
        val index: Int,
        @SerialName("speed_kmh") val speedKmh: Int,
    )

    private val v11Json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private val body = """[{"segment":"00000000000000a0","way_id":100,"index":0,"speed_kmh":30},""" +
        """{"segment":"00000000000000c1","way_id":0,"index":0,"speed_kmh":60}]"""

    @Test fun v11DecodesEveryRow() {
        val rows = v11Json.decodeFromString(ListSerializer(V11TileSpeed.serializer()), body)
        assertEquals(listOf(V11TileSpeed(100, 0, 30), V11TileSpeed(0, 0, 60)), rows)
    }

    @Test fun v2ReadsTheKeyOfTheSentinelRow() {
        val rows = ServerJson.decodeFromString(ListSerializer(TileSpeed.serializer()), body)
        assertEquals(listOf("00000000000000a0", "00000000000000c1"), rows.map { it.segment })
    }
}
