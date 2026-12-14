package org.privatenav.core.places

import kotlinx.serialization.Serializable
import org.privatenav.core.geo.LatLng
import org.privatenav.core.server.ServerJson
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.abs

/** Where the user parked, and when they saved it. */
@Serializable
data class ParkingSpot(val at: LatLng, val savedMs: Long)

/**
 * "Remember where I parked", on the phone only: one spot in one app-private file, replaced by the next save,
 * deleted by [forget] and automatically once it is older than [MAX_AGE_MS]. Never sent anywhere.
 */
class ParkingSpotStore(private val file: File, private val nowMs: () -> Long = System::currentTimeMillis) {
    @Synchronized
    fun load(): ParkingSpot? {
        val spot = try {
            if (file.exists()) ServerJson.decodeFromString(ParkingSpot.serializer(), file.readText()) else null
        } catch (_: Exception) {
            null
        }
        if (spot == null) {
            file.delete()
            return null
        }
        if (abs(nowMs() - spot.savedMs) > MAX_AGE_MS) {
            file.delete()
            return null
        }
        return spot
    }

    @Synchronized
    fun save(at: LatLng): ParkingSpot {
        val spot = ParkingSpot(at, nowMs())
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(ServerJson.encodeToString(ParkingSpot.serializer(), spot))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        return spot
    }

    @Synchronized
    fun forget() {
        file.delete()
    }

    companion object {
        const val MAX_AGE_MS = 7 * 24 * 3_600_000L
    }
}
