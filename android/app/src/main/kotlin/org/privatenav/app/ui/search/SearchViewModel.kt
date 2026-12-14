package org.privatenav.app.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.privatenav.app.AppGraph
import org.privatenav.app.AppRouter
import org.privatenav.app.Screen
import org.privatenav.core.format.Distances
import org.privatenav.core.geo.Geo
import org.privatenav.core.places.Place
import org.privatenav.core.places.PlaceKind
import org.privatenav.core.search.PhotonClient
import org.privatenav.core.search.SearchResult
import org.privatenav.core.server.Server
import org.privatenav.core.server.ServerRegistry
import java.io.IOException
import java.util.Locale

sealed interface SearchUi {
    data object Empty : SearchUi
    data object Loading : SearchUi
    data class Results(val items: List<ResultRow>) : SearchUi
    data class NoResults(val query: String) : SearchUi
    /** Nothing in the phone's maps. [server] is a full server the user may tap to search instead (never automatic). */
    data class NoLocalResults(val query: String, val server: String?) : SearchUi
    data object Offline : SearchUi
    /** No pack and no full server: nothing can be searched, and nothing is sent. */
    data object Unavailable : SearchUi
}

/** Where searches go, for the line under the search field. */
sealed interface SearchNote {
    data object OnPhone : SearchNote
    data class ToServer(val name: String) : SearchNote
}

data class ResultRow(val result: SearchResult, val distanceText: String?, val outside: Boolean)

/**
 * With a map pack installed, search runs on the phone (spec §7.3, §7.6) and the phone's position is used only to rank
 * results here. A full server is asked only when the user taps "Search {server} instead", and then gets only what was
 * typed. With no pack, search goes to the geocoder of the full server you're inside (else the primary), as in v1.
 * Hub-only servers are never searched. Nothing typed is stored.
 */
class SearchViewModel(
    private val graph: AppGraph,
    private val router: AppRouter,
    private val debounceMs: Long = 300,
    /** Opened by route preview's "Add stop": a pick becomes a stop. Ordinary searches never touch the picker. */
    private val pickStop: Boolean = false,
) : ViewModel() {
    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _results = MutableStateFlow<SearchUi>(SearchUi.Empty)
    val results: StateFlow<SearchUi> = _results.asStateFlow()

    /** Home, Work, favorites, and recents when remembering is on. */
    val saved: StateFlow<List<Place>> = combine(graph.placesStore.places, graph.settings) { places, s ->
        val order = listOf(PlaceKind.HOME, PlaceKind.WORK, PlaceKind.FAVORITE, PlaceKind.RECENT)
        places.filter { it.kind != PlaceKind.RECENT || s.rememberRecents }.sortedBy { order.indexOf(it.kind) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The full server you're inside, else the first full one; hub-only servers have no search. */
    private fun target() =
        ServerRegistry(graph.serverRepository.registry.value.servers.filter { it.isFull }).servingAt(graph.gps.lastFix)

    private fun hasPacks() = graph.packManager.registry.value.packs.isNotEmpty()

    val serverName: String? get() = target()?.info?.name

    private val _note = MutableStateFlow(noteFor(serverSearch = false))
    val note: StateFlow<SearchNote> = _note.asStateFlow()

    private fun noteFor(serverSearch: Boolean): SearchNote {
        val name = target()?.info?.name
        return if ((serverSearch || !hasPacks()) && name != null) SearchNote.ToServer(name) else SearchNote.OnPhone
    }

    private var job: Job? = null

    fun setQuery(q: String) {
        _query.value = q
        job?.cancel()
        _note.value = noteFor(serverSearch = false)
        if (q.isBlank()) {
            _results.value = SearchUi.Empty
            return
        }
        val local = hasPacks()
        job = viewModelScope.launch {
            if (local) {
                delay(minOf(debounceMs, LOCAL_DEBOUNCE_MS))
                _results.value = runLocal(q)
            } else {
                delay(debounceMs)
                val server = target()
                if (server == null) {
                    _results.value = SearchUi.Unavailable
                } else {
                    _results.value = SearchUi.Loading
                    _results.value = runServer(q, server)
                }
            }
        }
    }

    /** "Search {server} instead": one request with only what was typed, then back to the phone on the next keystroke. */
    fun searchServerInstead() {
        val q = _query.value
        val server = target() ?: return
        if (q.isBlank()) return
        job?.cancel()
        _note.value = SearchNote.ToServer(server.info.name)
        job = viewModelScope.launch {
            _results.value = SearchUi.Loading
            _results.value = runServer(q, server)
        }
    }

    private suspend fun runLocal(q: String): SearchUi {
        val here = graph.gps.lastFix
        val found = withContext(Dispatchers.IO) {
            val job = coroutineContext[Job]
            // A keystroke cancels this job: the search then stops before its next pack.
            graph.localSearch.search(q, here, cancelled = { job?.isActive == false })
        }
        if (found.isEmpty()) return SearchUi.NoLocalResults(q.trim(), target()?.info?.name)
        return SearchUi.Results(
            found.map { r ->
                ResultRow(
                    result = r,
                    distanceText = here?.let { Distances.short(Geo.distanceM(it, r.at), graph.settings.value.units) },
                    outside = false,
                )
            },
        )
    }

    private suspend fun runServer(q: String, server: Server): SearchUi {
        return try {
            val found = PhotonClient(graph.http, server.info.services.search).search(q)
            if (found.isEmpty()) {
                SearchUi.NoResults(q.trim())
            } else {
                val here = graph.gps.lastFix
                val registry = graph.serverRepository.registry.value
                SearchUi.Results(
                    found.map { r ->
                        ResultRow(
                            result = r,
                            distanceText = here?.let { Distances.short(Geo.distanceM(it, r.at), graph.settings.value.units) },
                            outside = !registry.covers(r.at),
                        )
                    },
                )
            }
        } catch (_: IOException) {
            SearchUi.Offline
        }
    }

    private fun ResultRow.toPlace(kind: PlaceKind) = Place(
        // The kind is part of the id, so a favorite at Home's spot doesn't replace Home.
        id = (if (kind == PlaceKind.RECENT) "" else kind.name.lowercase(Locale.ROOT) + ":") +
            String.format(Locale.US, "%.6f,%.6f", result.at.lat, result.at.lon),
        name = result.name,
        detail = result.detail,
        at = result.at,
        kind = kind,
    )

    /** Opens route preview; adds a recent only when remembering is on. */
    fun pick(row: ResultRow) {
        val place = row.toPlace(PlaceKind.RECENT)
        viewModelScope.launch { graph.placesStore.addRecent(place, enabled = graph.settings.value.rememberRecents) }
        open(place)
    }

    fun pickSaved(place: Place) = open(place)

    /** Adds the place as a stop when route preview asked for one; otherwise previews a route to it. */
    private fun open(place: Place) {
        val picker = if (pickStop) graph.stopPicker.value else null
        if (picker != null) {
            graph.stopPicker.value = null
            picker(place)
            router.back()
        } else {
            router.go(Screen.Preview(place))
        }
    }

    companion object {
        /** Local search is fast, so it waits less for typing to pause (spec §7.6 speed target 150 ms). */
        const val LOCAL_DEBOUNCE_MS = 150L
    }

    override fun onCleared() {
        // Backing out of "Add stop" without a pick: forget the request so it can't take over a later search.
        if (pickStop) graph.stopPicker.value = null
    }

    fun save(row: ResultRow, kind: PlaceKind) {
        viewModelScope.launch { graph.placesStore.save(row.toPlace(kind)) }
    }

    fun remove(place: Place) {
        viewModelScope.launch { graph.placesStore.remove(place.id) }
    }
}
