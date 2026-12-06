package com.vw.mib3.launcher.data.media

import android.app.PendingIntent
import android.graphics.Bitmap

/**
 * Live Now Playing state with zero static demo song defaults.
 * Fed with Priority 1: ZLink / Android Auto / CarPlay / Bluetooth (`com.zjinnova.zlink`, `com.tw.bt`),
 * Priority 2: System/local media players (Spotify, Apple Music, YouTube Music, BitChord, etc.).
 */
data class NowPlayingState(
    val title: String = "Sin reproducción activa",
    val artist: String = "Conecte ZLink o abra un reproductor",
    val album: String = "",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val sourceLabel: String = "Sin fuente activa",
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

/**
 * Lightweight bridge holding live projection/ZLink media notification metadata
 * for cases where ZLink posts playback info in a notification without registering a standard MediaSession.
 */
data class NotificationMediaSnapshot(
    val packageName: String,
    val sourceLabel: String,
    val title: String,
    val artist: String,
    val album: String,
    val artwork: Bitmap?,
    val isPlaying: Boolean,
    val prevIntent: PendingIntent?,
    val playPauseIntent: PendingIntent?,
    val nextIntent: PendingIntent?,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L
)
