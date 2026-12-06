package com.vw.mib3.launcher.data.network

import android.content.Context
import android.util.Log
import com.google.gson.annotations.SerializedName
import com.vw.mib3.launcher.data.db.TrackCacheDao
import com.vw.mib3.launcher.data.db.TrackCacheEntity
import com.vw.mib3.launcher.data.db.TrackCacheStatus
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query
import java.io.File
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class ItunesSearchResponse(
    @SerializedName("resultCount") val resultCount: Int = 0,
    @SerializedName("results") val results: List<ItunesTrackResult> = emptyList()
)

data class ItunesTrackResult(
    @SerializedName("trackId") val trackId: Long? = null,
    @SerializedName("collectionId") val collectionId: Long? = null,
    @SerializedName("trackName") val trackName: String? = null,
    @SerializedName("artistName") val artistName: String? = null,
    @SerializedName("collectionName") val collectionName: String? = null,
    @SerializedName("collectionViewUrl") val collectionViewUrl: String? = null,
    @SerializedName("artworkUrl100") val artworkUrl100: String? = null
)

interface ItunesCatalogApi {
    @GET("search")
    suspend fun searchCatalog(
        @Query("term") term: String,
        @Query("entity") entity: String = "song",
        @Query("limit") limit: Int = 15,
        @Query("country") country: String? = null
    ): ItunesSearchResponse

    @GET("lookup")
    suspend fun lookupAlbumTracks(
        @Query("id") collectionId: Long,
        @Query("entity") entity: String = "song",
        @Query("limit") limit: Int = 200,
        @Query("country") country: String? = "MX"
    ): ItunesSearchResponse
}

data class IndexedAlbumTrack(
    val title: String,
    val artist: String,
    val album: String
)

sealed class MotionArtworkResult {
    data class AnimatedAndStatic(
        val motionFilePath: String,
        val staticCoverPath: String?,
        val resolvedAlbum: String = "",
        val albumTracks: List<IndexedAlbumTrack> = emptyList()
    ) : MotionArtworkResult()

    data class StaticOnly(
        val staticCoverPath: String,
        val resolvedAlbum: String = "",
        val albumTracks: List<IndexedAlbumTrack> = emptyList()
    ) : MotionArtworkResult()

    data object Unavailable : MotionArtworkResult()
    data class TransientError(val message: String) : MotionArtworkResult()
}

/**
 * Fetches Apple Music animated album covers (editorialVideo / motionDetailSquare) AND always
 * downloads a high-resolution 600x600 static `.jpg` fallback cover so Bluetooth, ZLink, and Radio
 * tracks display crisp album art even when Apple Music has no animated version — persisted permanently
 * on device for instant offline reuse.
 *
 * Deep fuzzy matching:
 * - Case-insensitive AND accent/diacritic-insensitive (`Normalizer.Form.NFD`, e.g. `Café` == `cafe`, `Ñ` == `n`).
 * - Strips parenthetical noise (`(feat...)`, `(Remastered)`, `(Official Video)`, `[Deluxe]`, `- Single`).
 * - Ignores placeholder artists (`Bluetooth Audio`, `Android Auto`, `Unknown`, etc.) and splits
 *   `"Artist - Title"` strings if packed inside `title`.
 * - Multi-stage search cascade (MX + Global storefronts; artist+title, artist+album, primaryArtist+title,
 *   and title-only fallback) scored via combined token overlap + Levenshtein similarity.
 */
class MotionArtworkFetcher(private val context: Context) {

    companion object {
        private const val TAG = "MotionArtworkFetcher"
        private const val ITUNES_BASE_URL = "https://itunes.apple.com/"
        private const val MOTION_CACHE_DIR = "motion_artwork"
        private const val STATIC_CACHE_DIR = "static_artwork"
        private const val MAX_VIDEO_BYTES = 18L * 1024L * 1024L
        private const val MAX_IMAGE_BYTES = 3L * 1024L * 1024L
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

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
        private val ARTIST_SPLIT_REGEX = Regex("""\s*(?:,|&|\+|/|;|\bx\b|\bvs\.?\b|\bfeat\.?\b|\bft\.?\b|\bwith\b|\by\b)\s*""", RegexOption.IGNORE_CASE)

        private val M3U8_URL_REGEX = Regex(
            """https://mvod\.itunes\.apple\.com/[^"'\s<>\\]+\.m3u8""",
            RegexOption.IGNORE_CASE
        )
        private val DIRECT_MP4_REGEX = Regex(
            """https://(?:mvod\.itunes\.apple\.com|video-ssl\.itunes\.apple\.com)[^"'\s<>\\]+\.mp4""",
            RegexOption.IGNORE_CASE
        )
        private val RESOLUTION_REGEX = Regex("""RESOLUTION=(\d+)x(\d+)""", RegexOption.IGNORE_CASE)
        private val EXT_X_MAP_URI_REGEX = Regex("""URI="([^"]+)"""", RegexOption.IGNORE_CASE)

        /**
         * Persists the fetched cover for `trackKey` AND indexes every track belonging to the same album
         * in `track_artwork_cache` pointing to the shared `.mp4` / `.jpg` file on disk.
         * ALWAYS gives priority to animated `.mp4` (`CACHED`): upgrades any existing `STATIC_ONLY` /
         * `PENDING` / `UNAVAILABLE` sibling track to animated, and NEVER downgrades an animated track to static!
         */
        suspend fun persistAndIndexAlbum(
            dao: TrackCacheDao,
            trackKey: String,
            outcome: MotionArtworkResult
        ) {
            when (outcome) {
                is MotionArtworkResult.AnimatedAndStatic -> {
                    dao.updateArtwork(
                        trackKey = trackKey,
                        status = TrackCacheStatus.CACHED,
                        localFilePath = outcome.motionFilePath,
                        staticCoverLocalPath = outcome.staticCoverPath
                    )
                    for (sibling in outcome.albumTracks) {
                        val sibKey = TrackCacheEntity.buildKey(sibling.artist, sibling.title)
                        if (sibKey == trackKey) continue
                        // Always upsert/upgrade sibling track to ANIMATED cover!
                        dao.upsert(
                            TrackCacheEntity(
                                trackKey = sibKey,
                                title = sibling.title,
                                artist = sibling.artist,
                                album = sibling.album,
                                status = TrackCacheStatus.CACHED,
                                localFilePath = outcome.motionFilePath,
                                staticCoverLocalPath = outcome.staticCoverPath
                            )
                        )
                    }
                }

                is MotionArtworkResult.StaticOnly -> {
                    val cur = dao.getByKey(trackKey)
                    val curHasAnimated = cur != null &&
                        cur.status == TrackCacheStatus.CACHED &&
                        !cur.localFilePath.isNullOrBlank() &&
                        File(cur.localFilePath).exists()
                    if (!curHasAnimated) {
                        dao.updateArtwork(
                            trackKey = trackKey,
                            status = TrackCacheStatus.STATIC_ONLY,
                            localFilePath = null,
                            staticCoverLocalPath = outcome.staticCoverPath
                        )
                    }
                    for (sibling in outcome.albumTracks) {
                        val sibKey = TrackCacheEntity.buildKey(sibling.artist, sibling.title)
                        if (sibKey == trackKey) continue
                        val existing = dao.getByKey(sibKey)
                        val existingHasAnimated = existing != null &&
                            existing.status == TrackCacheStatus.CACHED &&
                            !existing.localFilePath.isNullOrBlank() &&
                            File(existing.localFilePath).exists()
                        // Never downgrade an animated cover to static!
                        if (!existingHasAnimated) {
                            dao.upsert(
                                TrackCacheEntity(
                                    trackKey = sibKey,
                                    title = sibling.title,
                                    artist = sibling.artist,
                                    album = sibling.album,
                                    status = TrackCacheStatus.STATIC_ONLY,
                                    localFilePath = null,
                                    staticCoverLocalPath = outcome.staticCoverPath
                                )
                            )
                        }
                    }
                }

                is MotionArtworkResult.Unavailable -> {
                    dao.updateArtwork(
                        trackKey = trackKey,
                        status = TrackCacheStatus.UNAVAILABLE,
                        localFilePath = null,
                        staticCoverLocalPath = null
                    )
                }

                is MotionArtworkResult.TransientError -> Unit
            }
        }
    }

    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val itunesApi: ItunesCatalogApi by lazy {
        Retrofit.Builder()
            .baseUrl(ITUNES_BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ItunesCatalogApi::class.java)
    }

    private data class RankedCandidate(
        val collectionId: Long?,
        val collectionName: String?,
        val albumPageUrl: String?,
        val artworkUrl600: String?,
        val score: Double,
        val label: String
    )

    suspend fun fetchAndCache(
        trackKey: String,
        title: String,
        artist: String,
        album: String
    ): MotionArtworkResult {
        if (title.isBlank()) return MotionArtworkResult.Unavailable

        return try {
            // Handle Bluetooth / YouTube streams where artist is placeholder and title is "Artist - Song"
            val effectivePair = splitPackedTitleIfNeeded(title, artist)
            val effectiveTitle = effectivePair.first
            val effectiveArtist = effectivePair.second

            val candidates = findRankedCandidates(
                title = effectiveTitle,
                artist = effectiveArtist,
                album = album
            )
            if (candidates.isEmpty()) return MotionArtworkResult.Unavailable

            // 1. Prioritize ANIMATED `.mp4` across top 5 distinct candidate albums!
            //    When an animated album is found, reuse ONE shared file (`album_<collectionId>.mp4`)
            //    and fetch the album's complete tracklist so EVERY track on that album gets animated art offline!
            val animatedCandidates = candidates.filter { !it.albumPageUrl.isNullOrBlank() }.take(5)
            for (cand in animatedCandidates) {
                val albumUrl = cand.albumPageUrl ?: continue
                val mp4Url = resolveMotionMp4FromAlbumPage(albumUrl)
                if (!mp4Url.isNullOrBlank()) {
                    val cacheKey = cand.collectionId?.let { "album_$it" } ?: trackKey
                    val savedVideo = downloadMotionToCache(cacheKey, mp4Url)
                    if (savedVideo != null && savedVideo.exists() && savedVideo.length() > 4096L) {
                        val staticPath = cand.artworkUrl600
                            ?.let { downloadStaticCover(cacheKey, it) }
                            ?.takeIf { it.exists() && it.length() > 1024L }
                            ?.absolutePath
                        val albumTracks = fetchAlbumTracklist(cand.collectionId, cand.collectionName)
                        Log.i(
                            TAG,
                            "Cached animated cover for $trackKey -> ${savedVideo.name} (indexed ${albumTracks.size} album tracks)"
                        )
                        return MotionArtworkResult.AnimatedAndStatic(
                            motionFilePath = savedVideo.absolutePath,
                            staticCoverPath = staticPath,
                            resolvedAlbum = cand.collectionName.orEmpty(),
                            albumTracks = albumTracks
                        )
                    }
                }
            }

            // 2. Fallback: no animated cover exists -> download 600x600 static HD cover + index album tracklist!
            for (cand in candidates.take(3)) {
                val artUrl = cand.artworkUrl600 ?: continue
                val cacheKey = cand.collectionId?.let { "album_$it" } ?: trackKey
                val imgFile = downloadStaticCover(cacheKey, artUrl)
                if (imgFile != null && imgFile.exists() && imgFile.length() > 1024L) {
                    val albumTracks = fetchAlbumTracklist(cand.collectionId, cand.collectionName)
                    Log.i(
                        TAG,
                        "Cached static cover for $trackKey (${cand.label}, indexed ${albumTracks.size} album tracks)"
                    )
                    return MotionArtworkResult.StaticOnly(
                        staticCoverPath = imgFile.absolutePath,
                        resolvedAlbum = cand.collectionName.orEmpty(),
                        albumTracks = albumTracks
                    )
                }
            }

            MotionArtworkResult.Unavailable
        } catch (e: java.io.IOException) {
            Log.w(TAG, "Network error fetching artwork for $trackKey: ${e.message}")
            MotionArtworkResult.TransientError(e.message ?: "Network error")
        } catch (e: Exception) {
            Log.w(TAG, "Failed fetching artwork for $trackKey", e)
            MotionArtworkResult.Unavailable
        }
    }

    /**
     * Fetches ALL songs belonging to `collectionId` via iTunes Lookup API (1 lightweight JSON request)
     * so every track on the album is linked to the same cached cover file offline — even when
     * Bluetooth/ZLink later reports only `(title, artist)` without an album name!
     */
    private suspend fun fetchAlbumTracklist(
        collectionId: Long?,
        fallbackAlbumName: String?
    ): List<IndexedAlbumTrack> {
        if (collectionId == null || collectionId <= 0L) return emptyList()
        return try {
            val response = itunesApi.lookupAlbumTracks(collectionId = collectionId, country = "MX")
            val results = if (response.results.size > 1) {
                response.results
            } else {
                itunesApi.lookupAlbumTracks(collectionId = collectionId, country = null).results
            }
            results.mapNotNull { item ->
                val t = item.trackName?.trim().orEmpty()
                val a = item.artistName?.trim().orEmpty()
                val alb = item.collectionName?.trim().orEmpty().ifBlank { fallbackAlbumName.orEmpty() }
                if (t.isNotBlank() && a.isNotBlank()) {
                    IndexedAlbumTrack(title = t, artist = a, album = alb)
                } else {
                    null
                }
            }.distinctBy { TrackCacheEntity.buildKey(it.artist, it.title) }
        } catch (e: Exception) {
            Log.w(TAG, "Album tracklist lookup failed for collectionId=$collectionId: ${e.message}")
            emptyList()
        }
    }

    private fun splitPackedTitleIfNeeded(title: String, artist: String): Pair<String, String> {
        val artistIsReal = !TrackCacheEntity.isPlaceholderArtist(artist)
        if (artistIsReal) return title.trim() to artist.trim()

        val seps = listOf(" - ", " – ", " — ", " | ")
        for (sep in seps) {
            val idx = title.indexOf(sep)
            if (idx in 2..(title.length - sep.length - 2)) {
                val left = title.substring(0, idx).trim()
                val right = title.substring(idx + sep.length).trim()
                if (left.length >= 2 && right.length >= 2) {
                    return right to left
                }
            }
        }
        return title.trim() to ""
    }

    private suspend fun findRankedCandidates(
        title: String,
        artist: String,
        album: String
    ): List<RankedCandidate> {
        val cleanTitle = cleanQueryText(title)
        val cleanArtist = if (TrackCacheEntity.isPlaceholderArtist(artist)) "" else cleanQueryText(artist)
        val cleanAlbum = cleanQueryText(album)

        val normTitle = normalizeFuzzy(cleanTitle)
        val normArtist = normalizeFuzzy(cleanArtist)
        val normAlbum = normalizeFuzzy(cleanAlbum)
        if (normTitle.isBlank() && normAlbum.isBlank()) return emptyList()

        val rawResults = mutableListOf<ItunesTrackResult>()

        // Stage 1: Artist + Title (MX storefront first for Latin/Spanish catalog accuracy, plus global if sparse)
        if (cleanArtist.isNotBlank() && cleanTitle.isNotBlank()) {
            val songQuery = "$cleanArtist $cleanTitle"
            val mxSongs = safeSearch(songQuery, entity = "song", limit = 15, country = "MX")
            rawResults += mxSongs
            if (mxSongs.size < 4) {
                rawResults += safeSearch(songQuery, entity = "song", limit = 15, country = null)
            }

            // If multi-artist ("Artist A, Artist B"), also search with primary artist only
            val primaryArtist = cleanArtist.split(ARTIST_SPLIT_REGEX).firstOrNull()?.trim().orEmpty()
            if (primaryArtist.isNotBlank() && !primaryArtist.equals(cleanArtist, ignoreCase = true)) {
                rawResults += safeSearch("$primaryArtist $cleanTitle", entity = "song", limit = 12, country = "MX")
            }
        }

        // Stage 2: Artist + Album (finds exact album motion covers & deluxe editions)
        if (cleanAlbum.isNotBlank() && !normalizeFuzzy(cleanAlbum).equals(normTitle)) {
            val albumQuery = listOf(cleanArtist, cleanAlbum).filter { it.isNotBlank() }.joinToString(" ")
            rawResults += safeSearch(albumQuery, entity = "album", limit = 10, country = "MX")
        }

        // Evaluate preliminary best score; if weak or no results (e.g. misspelled artist or Bluetooth without artist),
        // run Stage 3 fuzzy fallback using title-only and accent-stripped queries!
        val prelimBest = scoreResults(rawResults, normTitle, normArtist, normAlbum).firstOrNull()?.score ?: 0.0
        if (rawResults.isEmpty() || prelimBest < 45.0) {
            if (cleanTitle.isNotBlank()) {
                val mxTitle = safeSearch(cleanTitle, entity = "song", limit = 15, country = "MX")
                rawResults += mxTitle
                if (mxTitle.size < 5) {
                    rawResults += safeSearch(cleanTitle, entity = "song", limit = 15, country = null)
                }
            }
            // Also try pure ASCII accent-stripped query if original had accents or symbols
            val asciiQuery = listOf(normArtist, normTitle).filter { it.isNotBlank() }.joinToString(" ")
            if (asciiQuery.isNotBlank() && asciiQuery != "$cleanArtist $cleanTitle".lowercase(Locale.ROOT)) {
                rawResults += safeSearch(asciiQuery, entity = "song", limit = 12, country = null)
            }
        }

        val ranked = scoreResults(rawResults, normTitle, normArtist, normAlbum)
        if (ranked.isEmpty()) return emptyList()

        // Require a reasonable similarity floor so completely unrelated tracks are rejected
        val minScore = if (normArtist.isNotBlank()) 22.0 else 30.0
        val accepted = ranked.filter { it.score >= minScore }
        return if (accepted.isNotEmpty()) accepted else ranked.take(1).filter { it.score >= 16.0 }
    }

    private suspend fun safeSearch(
        term: String,
        entity: String,
        limit: Int,
        country: String?
    ): List<ItunesTrackResult> {
        return try {
            itunesApi.searchCatalog(term = term, entity = entity, limit = limit, country = country).results
        } catch (e: java.io.IOException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun scoreResults(
        rawResults: List<ItunesTrackResult>,
        normTitle: String,
        normArtist: String,
        normAlbum: String
    ): List<RankedCandidate> {
        val queryWantsRemix = normTitle.contains("remix")
        val queryWantsLive = normTitle.contains("live") || normTitle.contains("en vivo")
        val queryWantsAcoustic = normTitle.contains("acoustic") || normTitle.contains("acustico")
        val queryWantsKaraoke = normTitle.contains("karaoke") || normTitle.contains("instrumental")

        val queryArtistParts = normArtist.split(ARTIST_SPLIT_REGEX).map { it.trim() }.filter { it.length >= 2 }

        val bestByAlbum = LinkedHashMap<String, RankedCandidate>()

        for (item in rawResults) {
            val cleanAlbumUrl = item.collectionViewUrl?.substringBefore("?")?.takeIf { it.isNotBlank() }
            val artUrl600 = upgradeArtworkUrl(item.artworkUrl100)
            if (cleanAlbumUrl == null && artUrl600 == null) continue

            val itemTitle = normalizeFuzzy(cleanQueryText(item.trackName.orEmpty()))
            val itemArtist = normalizeFuzzy(cleanQueryText(item.artistName.orEmpty()))
            val itemAlbum = normalizeFuzzy(cleanQueryText(item.collectionName.orEmpty()))

            var score = 0.0

            // 1. Title fuzzy similarity (up to +55)
            if (normTitle.isNotBlank() && itemTitle.isNotBlank()) {
                score += fuzzySimilarity(normTitle, itemTitle) * 55.0
            } else if (normTitle.isNotBlank() && itemAlbum.isNotBlank()) {
                // Album entity result has no trackName; compare against collectionName
                score += fuzzySimilarity(normTitle, itemAlbum) * 35.0
            }

            // 2. Artist fuzzy similarity (up to +45) — checks full string AND individual co-artists
            if (normArtist.isNotBlank() && itemArtist.isNotBlank()) {
                var bestArtistSim = fuzzySimilarity(normArtist, itemArtist)
                val itemArtistParts = itemArtist.split(ARTIST_SPLIT_REGEX).map { it.trim() }.filter { it.length >= 2 }
                for (qPart in queryArtistParts) {
                    bestArtistSim = max(bestArtistSim, fuzzySimilarity(qPart, itemArtist) * 0.96)
                    for (iPart in itemArtistParts) {
                        bestArtistSim = max(bestArtistSim, fuzzySimilarity(qPart, iPart) * 0.95)
                    }
                }
                score += bestArtistSim * 45.0
            }

            // 3. Album fuzzy similarity (up to +30)
            if (normAlbum.isNotBlank() && itemAlbum.isNotBlank()) {
                score += fuzzySimilarity(normAlbum, itemAlbum) * 30.0
            }

            // 4. Penalize unwanted karaoke/tribute/cover/remix mismatches
            val fullItemBlob = "$itemTitle $itemAlbum $itemArtist"
            if (!queryWantsKaraoke && (fullItemBlob.contains("karaoke") || fullItemBlob.contains("tribute") ||
                    fullItemBlob.contains("lullaby") || fullItemBlob.contains("ringtone") ||
                    fullItemBlob.contains("8 bit") || fullItemBlob.contains("made famous"))
            ) {
                score -= 40.0
            }
            if (!queryWantsRemix && (itemTitle.contains("remix") || itemAlbum.contains("remix"))) {
                score -= 18.0
            }
            if (!queryWantsLive && (itemTitle.contains("live") || itemTitle.contains("en vivo"))) {
                score -= 10.0
            }
            if (!queryWantsAcoustic && (itemTitle.contains("acoustic") || itemTitle.contains("acustico"))) {
                score -= 8.0
            }

            val dedupKey = cleanAlbumUrl ?: artUrl600 ?: continue
            val candidate = RankedCandidate(
                collectionId = item.collectionId,
                collectionName = item.collectionName?.trim(),
                albumPageUrl = cleanAlbumUrl,
                artworkUrl600 = artUrl600,
                score = score,
                label = "${item.artistName.orEmpty()} - ${item.trackName ?: item.collectionName.orEmpty()}"
            )
            val prev = bestByAlbum[dedupKey]
            if (prev == null || candidate.score > prev.score) {
                bestByAlbum[dedupKey] = candidate
            }
        }

        return bestByAlbum.values.sortedByDescending { it.score }
    }

    /**
     * Combined accent/case-insensitive similarity in `[0.0, 1.0]`:
     * Exact match = 1.0, strong substring = 0.88+, token overlap + Levenshtein distance for spelling diffs.
     */
    private fun fuzzySimilarity(a: String, b: String): Double {
        if (a.isBlank() || b.isBlank()) return 0.0
        if (a == b) return 1.0

        val minLen = min(a.length, b.length)
        val maxLen = max(a.length, b.length)
        if (minLen >= 3 && (a.contains(b) || b.contains(a))) {
            val lengthRatio = minLen.toDouble() / maxLen.toDouble()
            return 0.78 + (0.20 * lengthRatio)
        }

        val tokensA = a.split(' ').filter { it.isNotBlank() }.toSet()
        val tokensB = b.split(' ').filter { it.isNotBlank() }.toSet()
        val tokenScore = if (tokensA.isNotEmpty() && tokensB.isNotEmpty()) {
            var matched = 0.0
            for (ta in tokensA) {
                if (ta in tokensB) {
                    matched += 1.0
                } else {
                    // Allow near-identical tokens (e.g. typo or plural)
                    val bestTok = tokensB.maxOf { tb -> levenshteinSimilarity(ta, tb) }
                    if (bestTok >= 0.78) matched += bestTok
                }
            }
            val recall = matched / tokensA.size.toDouble()
            val precision = matched / tokensB.size.toDouble()
            if (recall + precision > 0.0) (2.0 * recall * precision) / (recall + precision) else 0.0
        } else {
            0.0
        }

        val editScore = levenshteinSimilarity(a, b)
        return max(tokenScore, editScore)
    }

    private fun levenshteinSimilarity(s1: String, s2: String): Double {
        if (s1 == s2) return 1.0
        val len1 = s1.length
        val len2 = s2.length
        val maxLen = max(len1, len2)
        if (maxLen == 0) return 1.0
        if (abs(len1 - len2) > maxLen * 0.7) return 0.0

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

    private fun upgradeArtworkUrl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return raw
            .replace("100x100bb", "600x600bb")
            .replace("60x60bb", "600x600bb")
            .replace("30x30bb", "600x600bb")
    }

    private fun resolveMotionMp4FromAlbumPage(albumPageUrl: String): String? {
        val html = httpGetString(albumPageUrl) ?: return null
        val unescaped = html.replace("\\u002F", "/").replace("\\/", "/")

        val masterPlaylists = M3U8_URL_REGEX.findAll(unescaped)
            .map { it.value }
            .distinct()
            .toList()

        if (masterPlaylists.isNotEmpty()) {
            var fallbackVariantUrl: String? = null
            for (masterUrl in masterPlaylists) {
                val selection = selectBestVariantFromMaster(masterUrl) ?: continue
                if (selection.isSquare) {
                    val directMp4 = extractMp4FromVariantPlaylist(selection.variantUrl)
                    if (!directMp4.isNullOrBlank()) return directMp4
                } else if (fallbackVariantUrl == null) {
                    fallbackVariantUrl = selection.variantUrl
                }
            }
            if (fallbackVariantUrl != null) {
                val directMp4 = extractMp4FromVariantPlaylist(fallbackVariantUrl)
                if (!directMp4.isNullOrBlank()) return directMp4
            }
        }

        return DIRECT_MP4_REGEX.find(unescaped)?.value
    }

    private data class VariantSelection(
        val variantUrl: String,
        val isSquare: Boolean,
        val width: Int
    )

    private fun selectBestVariantFromMaster(masterUrl: String): VariantSelection? {
        val body = httpGetString(masterUrl) ?: return null
        val lines = body.lines().map { it.trim() }
        val base = masterUrl.substringBeforeLast("/") + "/"

        val candidates = mutableListOf<VariantSelection>()
        for (i in lines.indices) {
            val line = lines[i]
            if (!line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) continue
            if (i + 1 >= lines.size) continue
            val uriLine = lines[i + 1]
            if (uriLine.isBlank() || uriLine.startsWith("#")) continue

            val isAvc = line.contains("avc1", ignoreCase = true)
            if (!isAvc) continue

            val resMatch = RESOLUTION_REGEX.find(line)
            val w = resMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val h = resMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
            val isSquare = w > 0 && h > 0 && abs(w - h) <= 16
            val fullUri = if (uriLine.startsWith("http")) uriLine else base + uriLine
            candidates += VariantSelection(variantUrl = fullUri, isSquare = isSquare, width = w)
        }

        if (candidates.isEmpty()) return null

        return candidates
            .sortedWith(
                compareByDescending<VariantSelection> { it.isSquare }
                    .thenBy { abs(it.width - 768) }
            )
            .firstOrNull()
    }

    private fun extractMp4FromVariantPlaylist(variantUrl: String): String? {
        val body = httpGetString(variantUrl) ?: return null
        val base = variantUrl.substringBeforeLast("/") + "/"

        for (line in body.lines()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("#EXT-X-MAP:", ignoreCase = true)) {
                val uri = EXT_X_MAP_URI_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
                if (!uri.isNullOrBlank()) {
                    return if (uri.startsWith("http")) uri else base + uri
                }
            }
        }

        val directSegment = body.lines()
            .map { it.trim() }
            .firstOrNull { !it.startsWith("#") && it.endsWith(".mp4", ignoreCase = true) }
        return directSegment?.let { if (it.startsWith("http")) it else base + it }
    }

    private fun httpGetString(url: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_UA)
            .header("Accept-Language", "es-MX,es;q=0.9,en;q=0.8")
            .build()
        return okHttpClient.newCall(request).execute().use { resp ->
            if (resp.code >= 500) {
                throw java.io.IOException("Server HTTP ${resp.code}")
            }
            if (!resp.isSuccessful) null else resp.body?.string()
        }
    }

    private fun downloadStaticCover(trackKey: String, imageUrl: String): File? {
        val cacheDir = File(context.filesDir, STATIC_CACHE_DIR).apply { mkdirs() }
        val fileName = "${sha256Short(trackKey)}.jpg"
        val finalFile = File(cacheDir, fileName)
        if (finalFile.exists() && finalFile.length() > 1024L) return finalFile
        val tempFile = File(cacheDir, "$fileName.tmp")

        val request = Request.Builder()
            .url(imageUrl)
            .header("User-Agent", DESKTOP_UA)
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val contentLength = response.body?.contentLength() ?: -1L
            if (contentLength > MAX_IMAGE_BYTES) return null

            val bodyStream = response.body?.byteStream() ?: return null
            tempFile.outputStream().use { out ->
                val buffer = ByteArray(8 * 1024)
                var totalRead = 0L
                while (true) {
                    val read = bodyStream.read(buffer)
                    if (read == -1) break
                    totalRead += read
                    if (totalRead > MAX_IMAGE_BYTES) {
                        tempFile.delete()
                        return null
                    }
                    out.write(buffer, 0, read)
                }
            }
        }

        if (finalFile.exists()) finalFile.delete()
        return if (tempFile.renameTo(finalFile)) finalFile else null
    }

    private fun downloadMotionToCache(trackKey: String, mp4Url: String): File? {
        val cacheDir = File(context.filesDir, MOTION_CACHE_DIR).apply { mkdirs() }
        val fileName = "${sha256Short(trackKey)}.mp4"
        val finalFile = File(cacheDir, fileName)
        val tempFile = File(cacheDir, "$fileName.tmp")

        val request = Request.Builder()
            .url(mp4Url)
            .header("User-Agent", DESKTOP_UA)
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val contentLength = response.body?.contentLength() ?: -1L
            if (contentLength > MAX_VIDEO_BYTES) {
                Log.w(TAG, "Skipping oversized motion cover ($contentLength bytes)")
                return null
            }

            val bodyStream = response.body?.byteStream() ?: return null
            tempFile.outputStream().use { out ->
                val buffer = ByteArray(16 * 1024)
                var totalRead = 0L
                while (true) {
                    val read = bodyStream.read(buffer)
                    if (read == -1) break
                    totalRead += read
                    if (totalRead > MAX_VIDEO_BYTES) {
                        tempFile.delete()
                        return null
                    }
                    out.write(buffer, 0, read)
                }
            }
        }

        if (finalFile.exists()) finalFile.delete()
        return if (tempFile.renameTo(finalFile)) finalFile else null
    }

    private fun cleanQueryText(raw: String): String {
        return raw
            .let { PAREN_NOISE_REGEX.replace(it, " ") }
            .let { BRACKET_NOISE_REGEX.replace(it, " ") }
            .let { TRAILING_EDITION_REGEX.replace(it, "") }
            .let { MULTI_SPACE_REGEX.replace(it, " ") }
            .trim()
    }

    private fun normalizeFuzzy(raw: String): String {
        if (raw.isBlank()) return ""
        val nfd = Normalizer.normalize(raw, Normalizer.Form.NFD)
        return DIACRITICS_REGEX.replace(nfd, "")
            .lowercase(Locale.ROOT)
            .let { NON_ALNUM_REGEX.replace(it, " ") }
            .let { MULTI_SPACE_REGEX.replace(it, " ") }
            .trim()
    }

    private fun sha256Short(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.take(12).joinToString("") { "%02x".format(it) }
    }
}
