package org.privatenav.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.privatenav.core.places.Place

sealed interface Screen {
    data object Welcome : Screen
    data object ChooseServer : Screen
    data object AllowLocation : Screen
    data object Map : Screen
    data object Search : Screen
    data class Preview(val destination: Place) : Screen
    data object Navigating : Screen
    data object Settings : Screen
    data object Servers : Screen
    data object WhatWeSend : Screen
}

/** In-memory screen stack. System back pops; while navigating, back does nothing (End is the only exit). */
class AppRouter(start: Screen) {
    private val _stack = MutableStateFlow(listOf(start))
    val stack: StateFlow<List<Screen>> = _stack.asStateFlow()

    val current: Screen get() = _stack.value.last()

    fun go(s: Screen) {
        _stack.value = _stack.value + s
    }

    /** Pops one screen. Returns false when there is nothing to pop (the activity should close). */
    fun back(): Boolean {
        val st = _stack.value
        if (st.last() == Screen.Navigating) return true
        if (st.size <= 1) return false
        _stack.value = st.dropLast(1)
        return true
    }

    fun replaceAll(s: Screen) {
        _stack.value = listOf(s)
    }
}
