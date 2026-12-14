package org.privatenav.core.places

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import org.privatenav.core.geo.Geo
import org.privatenav.core.server.ServerJson
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Saved places, on the phone only: one app-private JSON file, written atomically (temp file + rename).
 * A corrupt file loads as empty and is replaced on the next write. Recents are kept only when the user
 * turned them on.
 */
class PlacesStore(private val file: File) {
    private val mutex = Mutex()
    private val _places = MutableStateFlow<List<Place>>(emptyList())
    val places: StateFlow<List<Place>> = _places.asStateFlow()

    init {
        load()
    }

    fun load() {
        _places.value = try {
            if (file.exists()) ServerJson.decodeFromString(ListSerializer(Place.serializer()), file.readText()) else emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** HOME and WORK replace the previous one of the same kind. */
    suspend fun save(p: Place) = update { list ->
        val rest = list.filterNot { it.id == p.id || (p.kind in UNIQUE && it.kind == p.kind) }
        rest + p
    }

    suspend fun remove(id: String) = update { list -> list.filterNot { it.id == id } }

    /** No-op when [enabled] is false. Newest first, at most [MAX_RECENTS], one per 30 m. */
    suspend fun addRecent(p: Place, enabled: Boolean) {
        if (!enabled) return
        update { list ->
            val recent = p.copy(kind = PlaceKind.RECENT)
            val (recents, others) = list.partition { it.kind == PlaceKind.RECENT }
            val kept = recents.filterNot { it.id == recent.id || Geo.distanceM(it.at, recent.at) <= DEDUPE_M }
            others + (listOf(recent) + kept).take(MAX_RECENTS)
        }
    }

    suspend fun clearRecents() = update { list -> list.filterNot { it.kind == PlaceKind.RECENT } }

    private suspend fun update(transform: (List<Place>) -> List<Place>) = mutex.withLock {
        val next = transform(_places.value)
        withContext(Dispatchers.IO) {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(ServerJson.encodeToString(ListSerializer(Place.serializer()), next))
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
        _places.value = next
    }

    companion object {
        const val MAX_RECENTS = 20
        const val DEDUPE_M = 30.0
        private val UNIQUE = setOf(PlaceKind.HOME, PlaceKind.WORK)
    }
}
