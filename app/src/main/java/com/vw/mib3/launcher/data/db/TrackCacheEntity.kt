package com.vw.mib3.launcher.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.text.Normalizer
import java.util.Locale

object TrackCacheStatus {
    const val PENDING = "PENDING"
    const val CACHED = "CACHED"
    const val STATIC_ONLY = "STATIC_ONLY"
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
    /** Local path to cached Apple Music animated `.mp4` loop, if available. */
    val localFilePath: String? = null,
    /** Local path to cached 600x600 HD static `.jpg` cover, used offline when no animated loop exists. */
    val staticCoverLocalPath: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
) {
    companion object {
        private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
        private val NON_ALNUM_REGEX = Regex("[^a-z0-9\\s]+")
        private val MULTI_SPACE_REGEX = Regex("\\s+")

        private val PLACEHOLDER_ARTISTS = setOf(
            "bluetooth audio",
            "audio bluetooth",
            "bt audio",
            "bt music",
            "bluetooth",
            "android auto",
            "carplay",
            "android auto carplay",
            "android auto carplay bt",
            "conectado via zlink",
            "zlink",
            "conexion movil",
            "musica local",
            "musica",
            "music",
            "unknown",
            "unknown artist",
            "desconocido",
            "artista desconocido",
            "sin reproduccion activa",
            "none",
            "null"
        )

        fun normalizeForKey(raw: String): String {
            if (raw.isBlank()) return ""
            val nfd = Normalizer.normalize(raw, Normalizer.Form.NFD)
            return DIACRITICS_REGEX.replace(nfd, "")
                .lowercase(Locale.ROOT)
                .let { NON_ALNUM_REGEX.replace(it, " ") }
                .let { MULTI_SPACE_REGEX.replace(it, " ") }
                .trim()
        }

        fun isPlaceholderArtist(artist: String): Boolean {
            val norm = normalizeForKey(artist)
            return norm.isBlank() || norm in PLACEHOLDER_ARTISTS
        }

        fun buildKey(artist: String, title: String): String {
            val cleanArtist = if (isPlaceholderArtist(artist)) "" else normalizeForKey(artist)
            val cleanTitle = normalizeForKey(title)
            return "$cleanArtist|$cleanTitle"
        }
    }
}
