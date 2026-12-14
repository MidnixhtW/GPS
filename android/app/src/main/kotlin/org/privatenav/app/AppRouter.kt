package org.privatenav.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.privatenav.core.places.Place

sealed interface Screen {
    data object Welcome : Screen
    /** First run, step 2 (spec §7.8): the bundled list of maps. */
    data object GetMap : Screen
    /** "I use my own server": the v1 server step. */
    data object ChooseServer : Screen
    data object AllowLocation : Screen
    /** First run, the optional last step when no server was chosen: add a hub, or Not now. */
    data object ReportsTraffic : Screen
    data object Map : Screen
    /** [pickStop]: opened by route preview's "Add stop"; a pick adds a stop instead of opening a preview. */
    data class Search(val pickStop: Boolean = false) : Screen
    data class Preview(val destination: Place) : Screen
    data object Navigating : Screen
    data object Settings : Screen
    data object Servers : Screen
    data object WhatWeSend : Screen
    data object Maps : Screen
    data class PackDetails(val id: String) : Screen
    data object PackSource : Screen
    data object TrustedKeys : Screen
}

/** One screen on the stack. [id] is unique for the router's life, so visiting the same screen twice gives two entries. */
data class Entry(val id: Long, val screen: Screen)

/**
 * In-memory screen stack. System back pops; while navigating, back does nothing (End is the only exit).
 * Each entry owns its own view models (see [EntryStores]); they are cleared as soon as the entry leaves the stack.
 */
class AppRouter(start: Screen, private val stores: EntryStores? = null) {
    private var nextId = 0L
    private val _entries = MutableStateFlow(listOf(Entry(nextId++, start)))
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    private val _stack = MutableStateFlow(listOf(start))
    val stack: StateFlow<List<Screen>> = _stack.asStateFlow()

    val current: Screen get() = _entries.value.last().screen
    val currentEntry: Entry get() = _entries.value.last()

    fun go(s: Screen) = set(_entries.value + Entry(nextId++, s))

    /** Pops one screen. Returns false when there is nothing to pop (the activity should close). */
    fun back(): Boolean {
        val st = _entries.value
        if (st.last().screen == Screen.Navigating) return true
        if (st.size <= 1) return false
        set(st.dropLast(1))
        return true
    }

    fun replaceAll(s: Screen) = set(listOf(Entry(nextId++, s)))

    /**
     * Opens Settings › Maps (the "map update available" notification's tap). Only once first run is done (the stack
     * starts at the map) and never over the driving screen. True when Maps is showing.
     */
    fun openMaps(): Boolean {
        if (_entries.value.first().screen != Screen.Map || current == Screen.Navigating) return false
        if (current == Screen.Maps) return true
        if (current != Screen.Settings) go(Screen.Settings)
        go(Screen.Maps)
        return true
    }

    private fun set(list: List<Entry>) {
        _entries.value = list
        _stack.value = list.map { it.screen }
        stores?.retain(list.map { it.id }.toSet())
    }
}

/**
 * A [ViewModelStore] per stack entry. A screen's view models live exactly as long as its entry: popping or
 * replacing the entry clears them, so a second trip, a Resume or the same destination previewed again always
 * starts from a fresh view model. Held by the activity-scoped [ShellViewModel], so rotation keeps them.
 */
class EntryStores {
    private val stores = HashMap<Long, Owner>()

    private class Owner : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }

    @Synchronized
    fun owner(id: Long): ViewModelStoreOwner = stores.getOrPut(id) { Owner() }

    /** Clears the view models of every entry not in [ids]. */
    fun retain(ids: Set<Long>) {
        val gone = synchronized(this) {
            val g = stores.filterKeys { it !in ids }
            g.keys.forEach(stores::remove)
            g.values.toList()
        }
        gone.forEach { it.viewModelStore.clear() }
    }

    fun clearAll() = retain(emptySet())

    /** The view model [key] of entry [id], created by [create] the first time. */
    fun <T : ViewModel> get(id: Long, key: String, cls: kotlin.reflect.KClass<T>, create: () -> T): T {
        val f = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <V : ViewModel> create(modelClass: Class<V>): V = create() as V
        }
        return ViewModelProvider.create(owner(id), f)[key, cls]
    }

    val size: Int @Synchronized get() = stores.size
}
