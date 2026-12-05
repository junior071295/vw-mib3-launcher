package com.vw.mib3.launcher.data.network

import android.content.Context
import android.util.Log
import com.google.gson.annotations.SerializedName
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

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
        @Query("limit") limit: Int = 10
    ): ItunesSearchResponse
}

sealed class MotionArtworkResult {
    data class Success(val localFilePath: String) : MotionArtworkResult()
    data object Unavailable : MotionArtworkResult()
    data class TransientError(val message: String) : MotionArtworkResult()
}

/**
 * Fetches real Apple Music animated album covers (editorialVideo / motionDetailSquare)
 * and saves an optimized local square H.264 `.mp4` file in internal storage for seamless
 * offline looping in Media3/ExoPlayer.
 *
 * Verified Apple Music pipeline:
 * 1. Query iTunes Search API (song + album fallback) and rank top distinct Apple Music album URLs.
 * 2. Fetch the Apple Music album page HTML and extract `mvod.itunes.apple.com` `.m3u8` master playlists.
 * 3. Parse master `.m3u8` to select the square (1:1) `avc1` H.264 SDR variant (preferring 540..1080px).
 * 4. Parse variant `.m3u8` and read `#EXT-X-MAP:URI="...mp4"` to download the direct `.mp4` loop!
 */
class MotionArtworkFetcher(private val context: Context) {

    companion object {
        private const val TAG = "MotionArtworkFetcher"
        private const val ITUNES_BASE_URL = "https://itunes.apple.com/"
        private const val CACHE_DIR_NAME = "motion_artwork"
        private const val MAX_VIDEO_BYTES = 18L * 1024L * 1024L
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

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

    suspend fun fetchAndCache(
        trackKey: String,
        title: String,
        artist: String,
        album: String
    ): MotionArtworkResult {
        if (title.isBlank()) return MotionArtworkResult.Unavailable

        return try {
            val candidateAlbumUrls = findCandidateAlbumUrls(title = title, artist = artist, album = album)
            if (candidateAlbumUrls.isEmpty()) return MotionArtworkResult.Unavailable

            // Check top 3 distinct Apple Music album pages until we find an animated cover
            for (albumUrl in candidateAlbumUrls.take(3)) {
                val mp4Url = resolveMotionMp4FromAlbumPage(albumUrl)
                if (!mp4Url.isNullOrBlank()) {
                    val savedFile = downloadToCache(trackKey, mp4Url)
                    if (savedFile != null && savedFile.exists() && savedFile.length() > 4096L) {
                        Log.i(TAG, "Cached Apple Music motion cover for $trackKey -> ${savedFile.name} (${savedFile.length()} bytes)")
                        return MotionArtworkResult.Success(savedFile.absolutePath)
                    }
                }
            }
            MotionArtworkResult.Unavailable
        } catch (e: java.io.IOException) {
            Log.w(TAG, "Network error fetching Apple Music motion cover for $trackKey: ${e.message}")
            MotionArtworkResult.TransientError(e.message ?: "Network error")
        } catch (e: Exception) {
            Log.w(TAG, "Failed fetching Apple Music motion cover for $trackKey", e)
            MotionArtworkResult.Unavailable
        }
    }

    private suspend fun findCandidateAlbumUrls(
        title: String,
        artist: String,
        album: String
    ): List<String> {
        val cleanTitle = cleanTrackString(title)
        val cleanArtist = cleanTrackString(artist)
        val cleanAlbum = cleanTrackString(album)

        val rawResults = mutableListOf<ItunesTrackResult>()

        // 1. Search by artist + title
        val songQuery = listOf(cleanArtist, cleanTitle).filter { it.isNotBlank() }.joinToString(" ")
        if (songQuery.isNotBlank()) {
            rawResults += itunesApi.searchCatalog(term = songQuery, entity = "song", limit = 10).results
        }

        // 2. Also search by artist + album if album metadata is present
        if (cleanAlbum.isNotBlank() && !cleanAlbum.equals(cleanTitle, ignoreCase = true)) {
            val albumQuery = listOf(cleanArtist, cleanAlbum).filter { it.isNotBlank() }.joinToString(" ")
            rawResults += itunesApi.searchCatalog(term = albumQuery, entity = "album", limit = 5).results
        }

        if (rawResults.isEmpty()) return emptyList()

        val normTitle = cleanTitle.lowercase()
        val normArtist = cleanArtist.lowercase()
        val normAlbum = cleanAlbum.lowercase()
        val titleWantsRemix = normTitle.contains("remix")

        val scored = rawResults
            .filter { !it.collectionViewUrl.isNullOrBlank() }
            .map { item ->
                val itemTitle = item.trackName?.lowercase().orEmpty()
                val itemArtist = item.artistName?.lowercase().orEmpty()
                val itemAlbum = item.collectionName?.lowercase().orEmpty()
                var score = 0
                if (normArtist.isNotBlank() && itemArtist.contains(normArtist)) score += 30
                if (normTitle.isNotBlank() && itemTitle.contains(normTitle)) score += 25
                if (normAlbum.isNotBlank() && itemAlbum.contains(normAlbum)) score += 40
                if (!titleWantsRemix && (itemTitle.contains("remix") || itemAlbum.contains("remix") || itemAlbum.contains("karaoke") || itemAlbum.contains("tribute"))) {
                    score -= 35
                }
                // Strip ?i=... track parameter so Apple Music serves the full album page with motion cover
                val cleanUrl = item.collectionViewUrl!!.substringBefore("?")
                cleanUrl to score
            }
            .sortedByDescending { it.second }
            .map { it.first }
            .distinct()

        return scored
    }

    private fun resolveMotionMp4FromAlbumPage(albumPageUrl: String): String? {
        val html = httpGetString(albumPageUrl) ?: return null
        val unescaped = html.replace("\\u002F", "/").replace("\\/", "/")

        val masterPlaylists = M3U8_URL_REGEX.findAll(unescaped)
            .map { it.value }
            .distinct()
            .toList()

        if (masterPlaylists.isNotEmpty()) {
            // Inspect all master playlists on the album page; prefer a 1:1 square H.264 stream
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

        // Fallback if a direct MP4 link appears in page metadata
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

            // Prefer H.264 (avc1) SDR for universal hardware decoding on Topway TS10 Android 10
            val isAvc = line.contains("avc1", ignoreCase = true)
            if (!isAvc) continue

            val resMatch = RESOLUTION_REGEX.find(line)
            val w = resMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val h = resMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
            val isSquare = w > 0 && h > 0 && kotlin.math.abs(w - h) <= 16
            val fullUri = if (uriLine.startsWith("http")) uriLine else base + uriLine
            candidates += VariantSelection(variantUrl = fullUri, isSquare = isSquare, width = w)
        }

        if (candidates.isEmpty()) return null

        // Prefer square 1:1 streams around 640..960px (crisp on 1280x800, ~2–4 MB)
        return candidates
            .sortedWith(
                compareByDescending<VariantSelection> { it.isSquare }
                    .thenBy { kotlin.math.abs(it.width - 768) }
            )
            .firstOrNull()
    }

    private fun extractMp4FromVariantPlaylist(variantUrl: String): String? {
        val body = httpGetString(variantUrl) ?: return null
        val base = variantUrl.substringBeforeLast("/") + "/"

        // Apple Music VOD HLS playlists use #EXT-X-MAP:URI="...-.mp4" pointing to the complete single MP4 file
        for (line in body.lines()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("#EXT-X-MAP:", ignoreCase = true)) {
                val uri = EXT_X_MAP_URI_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
                if (!uri.isNullOrBlank()) {
                    return if (uri.startsWith("http")) uri else base + uri
                }
            }
        }

        // Secondary check: non-comment .mp4 line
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

    private fun downloadToCache(trackKey: String, mp4Url: String): File? {
        val cacheDir = File(context.filesDir, CACHE_DIR_NAME).apply { mkdirs() }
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

    private fun cleanTrackString(raw: String): String {
        return raw
            .replace(Regex("""\((?:feat\.|ft\.|with)[^)]*\)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\[[^\]]*]"""), "")
            .trim()
    }

    private fun sha256Short(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.take(12).joinToString("") { "%02x".format(it) }
    }
}
