package com.vw.mib3.launcher.data.navigation

import android.graphics.Bitmap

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

/**
 * Live turn-by-turn navigation state fed by MediaNotificationListener.
 * When no active navigation route exists, `hasActiveRoute` is false so the UI shows
 * a clean "Sin ruta activa" state with quick-launch shortcuts instead of fake mock data.
 */
data class NavigationState(
    val hasActiveRoute: Boolean = false,
    val sourceApp: String = "",
    val distanceText: String = "",
    val streetInstruction: String = "",
    val etaText: String = "",
    val remainingTimeText: String = "",
    val destinationText: String = "",
    val maneuver: ManeuverDirection = ManeuverDirection.STRAIGHT,
    val maneuverBitmap: Bitmap? = null
)
