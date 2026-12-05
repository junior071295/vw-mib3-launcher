package com.vw.mib3.launcher.data.media

import android.graphics.Bitmap

data class NowPlayingState(
    val title: String = "Blinding Lights",
    val artist: String = "The Weeknd",
    val album: String = "After Hours",
    val isPlaying: Boolean = false,
    val positionMs: Long = 84_000L,
    val durationMs: Long = 200_000L,
    val sourceLabel: String = "Bluetooth Audio",
    val packageName: String = "",
    val staticArtwork: Bitmap? = null,
    val animatedArtworkPath: String? = null,
    val hasActiveSession: Boolean = false
) {
    val progress: Float
        get() = if (durationMs > 0L) {
            (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
}
