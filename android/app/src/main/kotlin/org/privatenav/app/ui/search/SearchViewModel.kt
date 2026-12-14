package org.privatenav.app.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.privatenav.app.AppGraph
import org.privatenav.app.AppRouter
import org.privatenav.app.Screen
import org.privatenav.core.format.Distances
import org.privatenav.core.geo.Geo
import org.privatenav.core.places.Place
import org.privatenav.core.places.PlaceKind
import org.privatenav.core.search.PhotonClient
import org.privatenav.core.search.SearchResult
import java.io.IOException
import java.util.Locale

sealed interface SearchUi {
    data object Empty : SearchUi
    data object Loading : SearchUi
    data class Results(val items: List<ResultRow>) : SearchUi
    data class NoResults(val query: String) : SearchUi
    data object Offline : SearchUi
}

data class ResultRow(val result: SearchResult, val distanceText: String?, val outside: Boolean)

/** Search goes to the geocoder of the server you're inside (else the primary) only; nothing typed is stored. */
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

    private fun target() = graph.serverRepository.registry.value.servingAt(graph.gps.lastFix)

    val serverName: String? get() = target()?.info?.name

    private var job: Job? = null

    fun setQuery(q: String) {
        _query.value = q
        job?.cancel()
        if (q.isBlank()) {
            _results.value = SearchUi.Empty
            return
        }
        job = viewModelScope.launch {
            delay(debounceMs)
            _results.value = SearchUi.Loading
            _results.value = run(q)
        }
    }

    private suspend fun run(q: String): SearchUi {
        val server = target() ?: return SearchUi.Offline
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
