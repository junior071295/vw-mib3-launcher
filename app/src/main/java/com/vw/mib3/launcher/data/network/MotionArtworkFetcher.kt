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
    @SerializedName("trackName") val trackName: String? = null,
    @SerializedName("artistName") val artistName: String? = null,
    @SerializedName("collectionName") val collectionName: String? = null,
    @SerializedName("collectionViewUrl") val collectionViewUrl: String? = null,
    @SerializedName("artworkUrl100") val artworkUrl100: String? = null
)

interface ItunesCatalogApi {
    @GET("search")
    suspend fun searchTrack(
        @Query("term") term: String,
        @Query("entity") entity: String = "song",
        @Query("limit") limit: Int = 5
    ): ItunesSearchResponse
}

sealed class MotionArtworkResult {
    data class Success(val localFilePath: String) : MotionArtworkResult()
    data object Unavailable : MotionArtworkResult()
    data class TransientError(val message: String) : MotionArtworkResult()
}

/**
 * Fetches animated album artwork (.mp4) from the Apple Music / iTunes catalog
 * and saves an optimized local file inside internal app storage.
 * Designed to be invoked exclusively by MotionArtworkWorker under UNMETERED Wi-Fi constraints.
 */
class MotionArtworkFetcher(private val context: Context) {

    companion object {
        private const val TAG = "MotionArtworkFetcher"
        private const val ITUNES_BASE_URL = "https://itunes.apple.com/"
        private const val CACHE_DIR_NAME = "motion_artwork"
        private const val MAX_VIDEO_BYTES = 18L * 1024L * 1024L // 18 MB safety cap per loop
        private val MP4_URL_REGEX = Regex(
            """https://[^"'\s\\]+?(?:motion|editorial|video|mv|artwork)[^"'\s\\]*?\.mp4""",
            RegexOption.IGNORE_CASE
        )
        private val GENERIC_APPLE_MP4_REGEX = Regex(
            """https://(?:mvod\.itunes\.apple\.com|video-ssl\.itunes\.apple\.com|is\d+-ssl\.mzstatic\.com)[^"'\s\\]+\.mp4""",
            RegexOption.IGNORE_CASE
        )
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
            val query = listOf(artist, title, album)
                .filter { it.isNotBlank() }
                .take(2)
                .joinToString(" ")

            val response = itunesApi.searchTrack(term = query)
            val bestMatch = selectBestMatch(response.results, title, artist)
                ?: return MotionArtworkResult.Unavailable

            val albumPageUrl = bestMatch.collectionViewUrl
                ?: return MotionArtworkResult.Unavailable

            val mp4Url = discoverMotionMp4Url(albumPageUrl)
                ?: return MotionArtworkResult.Unavailable

            val destination = downloadToCache(trackKey, mp4Url)
            if (destination != null && destination.exists() && destination.length() > 1024L) {
                MotionArtworkResult.Success(destination.absolutePath)
            } else {
                MotionArtworkResult.Unavailable
            }
        } catch (e: java.io.IOException) {
            Log.w(TAG, "Network error fetching motion artwork for $trackKey: ${e.message}")
            MotionArtworkResult.TransientError(e.message ?: "Network error")
        } catch (e: Exception) {
            Log.w(TAG, "Failed fetching motion artwork for $trackKey", e)
            MotionArtworkResult.Unavailable
        }
    }

    private fun selectBestMatch(
        results: List<ItunesTrackResult>,
        title: String,
        artist: String
    ): ItunesTrackResult? {
        if (results.isEmpty()) return null
        val normTitle = title.trim().lowercase()
        val normArtist = artist.trim().lowercase()

        return results.firstOrNull { item ->
            val itemTitle = item.trackName?.lowercase().orEmpty()
            val itemArtist = item.artistName?.lowercase().orEmpty()
            itemTitle.contains(normTitle) && (normArtist.isBlank() || itemArtist.contains(normArtist))
        } ?: results.firstOrNull { !it.collectionViewUrl.isNullOrBlank() }
    }

    /**
     * Parses the public Apple Music album page metadata looking for square/editorial
     * motion artwork MP4 streams hosted on Apple's media CDN.
     */
    private fun discoverMotionMp4Url(albumPageUrl: String): String? {
        val request = Request.Builder()
            .url(albumPageUrl)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
            )
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return null

            val unescaped = body.replace("\\u002F", "/").replace("\\/", "/")
            return MP4_URL_REGEX.find(unescaped)?.value
                ?: GENERIC_APPLE_MP4_REGEX.find(unescaped)?.value
        }
    }

    private fun downloadToCache(trackKey: String, mp4Url: String): File? {
        val cacheDir = File(context.filesDir, CACHE_DIR_NAME).apply { mkdirs() }
        val fileName = "${sha256Short(trackKey)}.mp4"
        val finalFile = File(cacheDir, fileName)
        val tempFile = File(cacheDir, "$fileName.tmp")

        val request = Request.Builder().url(mp4Url).build()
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

    private fun sha256Short(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.take(12).joinToString("") { "%02x".format(it) }
    }
}
