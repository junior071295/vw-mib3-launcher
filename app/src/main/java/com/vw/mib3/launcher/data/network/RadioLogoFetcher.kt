package com.vw.mib3.launcher.data.network

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

sealed class RadioLogoResult {
    data class Success(val localFilePath: String) : RadioLogoResult()
    data object Unavailable : RadioLogoResult()
    data class TransientError(val message: String) : RadioLogoResult()
}

/**
 * Fetches FM/AM station logos from the public Radio Browser directory API (with mirror fallback)
 * using the RDS PS station name and/or formatted frequency (e.g. "98.1"), validates the decoded
 * bitmap, and caches it permanently to internal storage (`filesDir/radio_logos`) for offline use.
 */
class RadioLogoFetcher(private val context: Context) {

    companion object {
        private const val TAG = "RadioLogoFetcher"
        private const val CACHE_DIR = "radio_logos"
        private const val USER_AGENT = "VWMIB3Launcher/1.0 (TopwayTS10)"
        private val RADIO_BROWSER_HOSTS = listOf(
            "https://de1.api.radio-browser.info",
            "https://at1.api.radio-browser.info"
        )
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun fetchAndCacheStationLogo(
        stationKey: String,
        stationName: String,
        band: String,
        frequencyRaw: Int
    ): RadioLogoResult = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, CACHE_DIR).apply { if (!exists()) mkdirs() }
        val fileName = "${sha256Short(stationKey)}.img"
        val targetFile = File(dir, fileName)

        if (targetFile.exists() && targetFile.length() > 1_024L && isValidImageFile(targetFile)) {
            return@withContext RadioLogoResult.Success(targetFile.absolutePath)
        }

        val freqQuery = formatFrequencyQuery(band, frequencyRaw)
        val queries = buildList {
            val cleanName = stationName.trim()
                .replace(Regex("\\s+"), " ")
            if (cleanName.length >= 3 && !cleanName.equals("FM", ignoreCase = true) && !cleanName.equals("AM", ignoreCase = true)) {
                add(cleanName)
                if (freqQuery.isNotBlank() && !cleanName.contains(freqQuery)) {
                    add("$cleanName $freqQuery")
                }
            }
            if (freqQuery.isNotBlank()) {
                add("$freqQuery FM")
            }
        }.distinct()

        if (queries.isEmpty()) return@withContext RadioLogoResult.Unavailable

        var hadNetworkError = false
        for (query in queries) {
            val faviconUrls = try {
                searchRadioBrowserFavicons(query)
            } catch (e: IOException) {
                hadNetworkError = true
                Log.w(TAG, "RadioBrowser IO error for '$query': ${e.message}")
                emptyList()
            } catch (e: Exception) {
                Log.w(TAG, "RadioBrowser parse error for '$query': ${e.message}")
                emptyList()
            }

            for (logoUrl in faviconUrls) {
                if (downloadAndVerifyImage(logoUrl, targetFile)) {
                    Log.i(TAG, "Cached radio logo for '$stationName' ($freqQuery) -> ${targetFile.name}")
                    return@withContext RadioLogoResult.Success(targetFile.absolutePath)
                }
            }
        }

        if (hadNetworkError) {
            RadioLogoResult.TransientError("Sin respuesta de RadioBrowser")
        } else {
            RadioLogoResult.Unavailable
        }
    }

    private fun searchRadioBrowserFavicons(query: String): List<String> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        var lastIo: IOException? = null
        for (host in RADIO_BROWSER_HOSTS) {
            val url = "$host/json/stations/search?name=$encoded&limit=8&hidebroken=true&order=clickcount&reverse=true"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build()
            try {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string().orEmpty()
                    if (body.isBlank()) return@use
                    val array = JsonParser.parseString(body).asJsonArray
                    val urls = mutableListOf<String>()
                    for (el in array) {
                        val obj = el.asJsonObject
                        val favicon = obj.get("favicon")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                        if (favicon.startsWith("http://") || favicon.startsWith("https://")) {
                            val lower = favicon.lowercase(Locale.US)
                            if (!lower.endsWith(".ico") && !lower.endsWith(".svg")) {
                                urls.add(favicon)
                            }
                        }
                    }
                    if (urls.isNotEmpty()) return urls.distinct().take(4)
                }
            } catch (e: IOException) {
                lastIo = e
            }
        }
        if (lastIo != null) throw lastIo
        return emptyList()
    }

    private fun downloadAndVerifyImage(url: String, targetFile: File): Boolean {
        val tmpFile = File(targetFile.parentFile, "${targetFile.name}.part")
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val bytes = resp.body?.bytes() ?: return false
                if (bytes.size < 512 || bytes.size > 4 * 1024 * 1024) return false

                // Verify it's a decodable raster image before committing to cache
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                if (opts.outWidth < 32 || opts.outHeight < 32) return false

                tmpFile.writeBytes(bytes)
                if (targetFile.exists()) targetFile.delete()
                tmpFile.renameTo(targetFile)
            }
        } catch (_: Exception) {
            tmpFile.delete()
            false
        }
    }

    private fun isValidImageFile(file: File): Boolean {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            opts.outWidth >= 32 && opts.outHeight >= 32
        } catch (_: Exception) {
            false
        }
    }

    private fun formatFrequencyQuery(band: String, freqRaw: Int): String {
        if (freqRaw <= 0) return ""
        return if (band.uppercase(Locale.US).startsWith("AM")) {
            freqRaw.toString()
        } else {
            val mhz = when {
                freqRaw >= 8000 -> freqRaw / 100.0
                freqRaw >= 800 -> freqRaw / 10.0
                else -> freqRaw.toDouble()
            }
            String.format(Locale.US, "%.1f", mhz)
        }
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }
}
