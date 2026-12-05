package com.vw.mib3.launcher.data.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared singleton repository receiving live turn-by-turn navigation cues from
 * MediaNotificationListener (Priority 1: ZLink / Android Auto / CarPlay;
 * Priority 2: Google Maps, Waze, and other system navigation apps).
 */
object NavigationRepository {

    private val emptyState = NavigationState(hasActiveRoute = false)

    private val _navigationState = MutableStateFlow(emptyState)
    val navigationState: StateFlow<NavigationState> = _navigationState.asStateFlow()

    private val _listenerConnected = MutableStateFlow(false)
    val listenerConnected: StateFlow<Boolean> = _listenerConnected.asStateFlow()

    fun setListenerConnected(connected: Boolean) {
        _listenerConnected.value = connected
        if (!connected) {
            _navigationState.value = emptyState
        }
    }

    fun updateLiveNavigation(state: NavigationState) {
        _navigationState.value = state.copy(hasActiveRoute = true)
    }

    fun clearLiveNavigation() {
        _navigationState.value = emptyState
    }
}
