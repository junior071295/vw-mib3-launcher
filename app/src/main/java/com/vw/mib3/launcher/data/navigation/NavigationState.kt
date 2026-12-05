package com.vw.mib3.launcher.data.navigation

enum class ManeuverDirection {
    STRAIGHT,
    TURN_LEFT,
    TURN_RIGHT,
    SLIGHT_LEFT,
    SLIGHT_RIGHT,
    UTURN,
    ROUNDABOUT,
    MERGE,
    ARRIVE
}

data class NavigationState(
    val isLiveRoute: Boolean = false,
    val sourceApp: String = "Clúster Demo",
    val distanceText: String = "En 250 m",
    val streetInstruction: String = "Incorpórese a Av. Universidad",
    val etaText: String = "14:35",
    val remainingTimeText: String = "12 min",
    val destinationText: String = "Centro Histórico",
    val maneuver: ManeuverDirection = ManeuverDirection.SLIGHT_RIGHT
)
