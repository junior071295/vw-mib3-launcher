package com.vw.mib3.launcher.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

object TrackCacheStatus {
    const val PENDING = "PENDING"
    const val CACHED = "CACHED"
    const val UNAVAILABLE = "UNAVAILABLE"
}

@Entity(tableName = "track_artwork_cache")
data class TrackCacheEntity(
    @PrimaryKey
    val trackKey: String,
    val title: String,
    val artist: String,
    val album: String,
    val status: String = TrackCacheStatus.PENDING,
    val localFilePath: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
) {
    companion object {
        fun buildKey(artist: String, title: String): String {
            return "${artist.trim().lowercase()}|${title.trim().lowercase()}"
        }
    }
}
