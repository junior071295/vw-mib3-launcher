package com.vw.mib3.launcher.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.io.File
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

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
        private val PAREN_NOISE_REGEX = Regex(
            """\((?:feat\.?|ft\.?|featuring|with|con|official|audio|video|lyric|lyrics|remaster\w*|deluxe\w*|bonus\w*|explicit|clean|radio\s+edit|album\s+version|single\s+version|original\s+mix|en\s+vivo|hd|hq|4k)[^)]*\)""",
            RegexOption.IGNORE_CASE
        )
        private val BRACKET_NOISE_REGEX = Regex("""\[[^\]]*]""")
        private val TRAILING_EDITION_REGEX = Regex(
            """\s*[-–—]\s*(?:single|ep|remaster\w*|deluxe\w*|official\s+\w+|audio|video|en\s+vivo|radio\s+edit).*$""",
            RegexOption.IGNORE_CASE
        )
        private val ARTIST_SPLIT_REGEX = Regex(
            """\s*(?:,|&|\+|/|;|\bx\b|\bvs\.?\b|\bfeat\.?\b|\bft\.?\b|\bwith\b|\by\b)\s*""",
            RegexOption.IGNORE_CASE
        )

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

        fun cleanForFuzzy(raw: String): String {
            if (raw.isBlank()) return ""
            val stripped = raw
                .let { PAREN_NOISE_REGEX.replace(it, " ") }
                .let { BRACKET_NOISE_REGEX.replace(it, " ") }
                .let { TRAILING_EDITION_REGEX.replace(it, "") }
            return normalizeForKey(stripped)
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

        /**
         * Cross-source offline fuzzy matcher!
         * Allows a song cached while playing on Spotify (e.g. `artist="Bad Bunny, Feid"`, `title="PERRO NEGRO"`)
         * to match instantaneously offline when played via Bluetooth/ZLink (e.g. `artist="Bad Bunny"` or
         * `artist="Bluetooth Audio"`, `title="Perro Negro (feat. Feid)"`) without requiring internet!
         */
        fun findBestOfflineMatch(
            title: String,
            artist: String,
            album: String,
            cachedEntries: List<TrackCacheEntity>
        ): TrackCacheEntity? {
            if (cachedEntries.isEmpty() || title.isBlank()) return null

            val rawTitleClean = cleanForFuzzy(title)
            val artistReal = !isPlaceholderArtist(artist)
            val rawArtistClean = if (artistReal) cleanForFuzzy(artist) else ""
            val rawAlbumClean = cleanForFuzzy(album)

            // Also handle "Artist - Title" packed inside title on Bluetooth streams
            var queryTitle = rawTitleClean
            var queryArtist = rawArtistClean
            if (queryArtist.isBlank()) {
                for (sep in listOf(" - ", " – ", " — ", " | ")) {
                    val idx = title.indexOf(sep)
                    if (idx in 2..(title.length - sep.length - 2)) {
                        val left = cleanForFuzzy(title.substring(0, idx))
                        val right = cleanForFuzzy(title.substring(idx + sep.length))
                        if (left.length >= 2 && right.length >= 2) {
                            queryArtist = left
                            queryTitle = right
                            break
                        }
                    }
                }
            }
            if (queryTitle.isBlank()) return null

            val queryArtistParts = splitArtistParts(queryArtist)

            var bestEntry: TrackCacheEntity? = null
            var bestScore = 0.0

            for (entry in cachedEntries) {
                val hasMp4 = entry.status == TrackCacheStatus.CACHED &&
                    !entry.localFilePath.isNullOrBlank() && File(entry.localFilePath).exists()
                val hasJpg = !entry.staticCoverLocalPath.isNullOrBlank() && File(entry.staticCoverLocalPath).exists()
                if (!hasMp4 && !hasJpg) continue

                val entryTitle = cleanForFuzzy(entry.title)
                if (entryTitle.isBlank()) continue
                val titleSim = fuzzySimilarity(queryTitle, entryTitle)
                if (titleSim < 0.78) continue

                val entryArtist = if (isPlaceholderArtist(entry.artist)) "" else cleanForFuzzy(entry.artist)
                val entryAlbum = cleanForFuzzy(entry.album)

                val artistSim = if (queryArtist.isNotBlank() && entryArtist.isNotBlank()) {
                    bestArtistSimilarity(queryArtist, queryArtistParts, entryArtist)
                } else {
                    -1.0
                }

                val albumSim = if (rawAlbumClean.isNotBlank() && entryAlbum.isNotBlank()) {
                    fuzzySimilarity(rawAlbumClean, entryAlbum)
                } else {
                    -1.0
                }

                val accepted = when {
                    // Both sides have real artist: strong title+artist OR title+album OR exact album+artist link
                    artistSim >= 0.0 -> (titleSim >= 0.80 && artistSim >= 0.65) ||
                        (titleSim >= 0.92 && artistSim >= 0.45) ||
                        (titleSim >= 0.85 && albumSim >= 0.78) ||
                        (albumSim >= 0.88 && artistSim >= 0.70)
                    // One side has placeholder/missing artist (e.g. Bluetooth 0x9f00): require very strong title match
                    else -> titleSim >= 0.88
                }
                if (!accepted) continue

                var score = titleSim * 60.0
                if (artistSim >= 0.0) score += artistSim * 35.0
                if (albumSim >= 0.0) score += albumSim * 15.0
                // Strongly prefer animated Apple Music MP4 over static-only cover whenever available!
                if (hasMp4) score += 25.0

                if (score > bestScore) {
                    bestScore = score
                    bestEntry = entry
                }
            }

            return bestEntry
        }

        private fun splitArtistParts(normArtist: String): List<String> {
            if (normArtist.isBlank()) return emptyList()
            return normArtist.split(ARTIST_SPLIT_REGEX)
                .map { it.trim() }
                .filter { it.length >= 2 }
        }

        private fun bestArtistSimilarity(
            queryArtist: String,
            queryParts: List<String>,
            entryArtist: String
        ): Double {
            var best = fuzzySimilarity(queryArtist, entryArtist)
            val entryParts = splitArtistParts(entryArtist)
            for (qp in queryParts) {
                best = max(best, fuzzySimilarity(qp, entryArtist) * 0.96)
                for (ep in entryParts) {
                    best = max(best, fuzzySimilarity(qp, ep) * 0.96)
                }
            }
            for (ep in entryParts) {
                best = max(best, fuzzySimilarity(queryArtist, ep) * 0.96)
            }
            return best
        }

        fun fuzzySimilarity(a: String, b: String): Double {
            if (a.isBlank() || b.isBlank()) return 0.0
            if (a == b) return 1.0

            val minLen = min(a.length, b.length)
            val maxLen = max(a.length, b.length)
            if (minLen >= 3 && (a.contains(b) || b.contains(a))) {
                val ratio = minLen.toDouble() / maxLen.toDouble()
                return 0.80 + (0.18 * ratio)
            }

            val tokA = a.split(' ').filter { it.isNotBlank() }.toSet()
            val tokB = b.split(' ').filter { it.isNotBlank() }.toSet()
            val tokenScore = if (tokA.isNotEmpty() && tokB.isNotEmpty()) {
                var matched = 0.0
                for (ta in tokA) {
                    if (ta in tokB) {
                        matched += 1.0
                    } else {
                        val bestTok = tokB.maxOf { tb -> levenshteinSimilarity(ta, tb) }
                        if (bestTok >= 0.80) matched += bestTok
                    }
                }
                val r = matched / tokA.size.toDouble()
                val p = matched / tokB.size.toDouble()
                if (r + p > 0.0) (2.0 * r * p) / (r + p) else 0.0
            } else {
                0.0
            }

            return max(tokenScore, levenshteinSimilarity(a, b))
        }

        fun levenshteinSimilarity(s1: String, s2: String): Double {
            if (s1 == s2) return 1.0
            val len1 = s1.length
            val len2 = s2.length
            val maxLen = max(len1, len2)
            if (maxLen == 0) return 1.0
            if (abs(len1 - len2) > maxLen * 0.65) return 0.0

            var prev = IntArray(len2 + 1) { it }
            var curr = IntArray(len2 + 1)
            for (i in 1..len1) {
                curr[0] = i
                val c1 = s1[i - 1]
                for (j in 1..len2) {
                    val cost = if (c1 == s2[j - 1]) 0 else 1
                    curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
                }
                val tmp = prev
                prev = curr
                curr = tmp
            }
            return (1.0 - prev[len2].toDouble() / maxLen.toDouble()).coerceIn(0.0, 1.0)
        }
    }
}
