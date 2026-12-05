package com.vw.mib3.launcher.data.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared singleton repository bridging NotificationListenerService navigation updates
 * (Google Maps / Waze) with Compose UI. Falls back to realistic cluster demo cues when
 * no active navigation notification is present.
 */
object NavigationRepository {

    private val simulatedDefault = NavigationState(
        isLiveRoute = false,
        sourceApp = "Simulación Clúster",
        distanceText = "En 250 m",
        streetInstruction = "Incorpórese a Av. Universidad",
        etaText = "14:35",
        remainingTimeText = "12 min",
        destinationText = "Av. Universidad 1200",
        maneuver = ManeuverDirection.SLIGHT_RIGHT
    )

    private val _navigationState = MutableStateFlow(simulatedDefault)
    val navigationState: StateFlow<NavigationState> = _navigationState.asStateFlow()

    private val _listenerConnected = MutableStateFlow(false)
    val listenerConnected: StateFlow<Boolean> = _listenerConnected.asStateFlow()

    fun setListenerConnected(connected: Boolean) {
        _listenerConnected.value = connected
        if (!connected) {
            _navigationState.value = simulatedDefault
        }
    }

    fun updateLiveNavigation(state: NavigationState) {
        _navigationState.value = state.copy(isLiveRoute = true)
    }

    fun clearLiveNavigation() {
        _navigationState.value = simulatedDefault
    }
}
