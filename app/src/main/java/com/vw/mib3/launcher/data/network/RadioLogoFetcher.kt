package com.vw.mib3.launcher.data.network

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit

sealed class RadioLogoResult {
    data class Success(
        val localFilePath: String?,
        val resolvedStationName: String?
    ) : RadioLogoResult()

    data object Unavailable : RadioLogoResult()
    data class TransientError(val message: String) : RadioLogoResult()
}

data class RadioGeoContext(
    val city: String,
    val state: String,
    val countryCode: String
) {
    val displayRegion: String
        get() = listOf(city, state).firstOrNull { it.isNotBlank() }.orEmpty()
}

/**
 * Resolves FM/AM radio station names AND logos using **GPS Location (City/State/Country) + Frequency**
 * (e.g., `101.7 FM` + `Aguascalientes, MX` -> `"Magia 101"` + HD logo) as well as RDS PS names when
 * available. Persists both station logo (`filesDir/radio_logos`) and last GPS city in SharedPreferences
 * for instant offline reuse!
 */
class RadioLogoFetcher(private val context: Context) {

    companion object {
        private const val TAG = "RadioLogoFetcher"
        private const val CACHE_DIR = "radio_logos"
        private const val GEO_PREFS = "vw_mib3_radio_geo"
        private const val KEY_CITY = "last_city"
        private const val KEY_STATE = "last_state"
        private const val KEY_CC = "last_country_code"
        private const val KEY_GEO_TS = "last_geo_ts"
        private const val GEO_REFRESH_MS = 20L * 60L * 1000L
        private const val DIRECTORY_TTL_MS = 30L * 60L * 1000L

        private const val USER_AGENT = "VWMIB3Launcher/1.0 (TopwayTS10)"
        private val RADIO_BROWSER_HOSTS = listOf(
            "https://de1.api.radio-browser.info",
            "https://at1.api.radio-browser.info"
        )
        private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    }

    private data class RadioBrowserStation(
        val rawName: String,
        val cleanName: String,
        val favicon: String,
        val state: String,
        val tags: String,
        val countryCode: String,
        val votes: Int
    )

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val geoPrefs = context.getSharedPreferences(GEO_PREFS, Context.MODE_PRIVATE)

    @Volatile
    private var cachedDirectoryKey: String = ""
    @Volatile
    private var cachedDirectoryAtMs: Long = 0L
    @Volatile
    private var cachedDirectoryStations: List<RadioBrowserStation> = emptyList()

    fun getLastKnownGeoContext(): RadioGeoContext {
        return RadioGeoContext(
            city = geoPrefs.getString(KEY_CITY, "").orEmpty(),
            state = geoPrefs.getString(KEY_STATE, "").orEmpty(),
            countryCode = geoPrefs.getString(KEY_CC, "MX").orEmpty().ifBlank { "MX" }
        )
    }

    suspend fun resolveGeoContextIfNeeded(forceRefresh: Boolean = false): RadioGeoContext = withContext(Dispatchers.IO) {
        val saved = getLastKnownGeoContext()
        val lastTs = geoPrefs.getLong(KEY_GEO_TS, 0L)
        val fresh = saved.displayRegion.isNotBlank() && (System.currentTimeMillis() - lastTs) < GEO_REFRESH_MS
        if (fresh && !forceRefresh) return@withContext saved

        // 1. Try real Android GPS / Network / Passive location first!
        val loc = getBestLastKnownLocation()
        if (loc != null) {
            val geocoded = reverseGeocodeAndroid(loc) ?: reverseGeocodeNominatim(loc)
            if (geocoded != null && geocoded.displayRegion.isNotBlank()) {
                saveGeoContext(geocoded)
                Log.i(TAG, "Resolved GPS radio location: ${geocoded.city}, ${geocoded.state} (${geocoded.countryCode})")
                return@withContext geocoded
            }
        }

        // 2. Fallback when GPS hasn't locked yet (e.g. garage or no permission): IP geolocation!
        val ipGeo = fetchIpGeoContext()
        if (ipGeo != null && ipGeo.displayRegion.isNotBlank()) {
            saveGeoContext(ipGeo)
            Log.i(TAG, "Resolved IP radio location: ${ipGeo.city}, ${ipGeo.state} (${ipGeo.countryCode})")
            return@withContext ipGeo
        }

        saved
    }

    suspend fun fetchAndCacheStationLogo(
        stationKey: String,
        stationName: String,
        band: String,
        frequencyRaw: Int
    ): RadioLogoResult = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, CACHE_DIR).apply { if (!exists()) mkdirs() }
        val fileName = "${sha256Short(stationKey)}.img"
        val targetFile = File(dir, fileName)

        val freqStr = formatFrequencyQuery(band, frequencyRaw)
        val isAm = band.uppercase(Locale.US).startsWith("AM")
        val bandToken = if (isAm) "am" else "fm"
        val cleanInputName = stationName.trim().replace(Regex("\\s+"), " ")
        val hasRealRdsName = cleanInputName.length >= 3 &&
            !cleanInputName.matches(Regex("^\\d+([.,]\\d+)?\\s*(fm|am|mhz|khz)?$", RegexOption.IGNORE_CASE)) &&
            !cleanInputName.equals("FM", ignoreCase = true) &&
            !cleanInputName.equals("AM", ignoreCase = true)

        val geo = resolveGeoContextIfNeeded()
        var hadNetworkError = false

        try {
            val candidates = mutableListOf<RadioBrowserStation>()

            // Stage 1: Full local city/state directory from Radio-Browser (cached in RAM for 30 min!)
            if (geo.state.isNotBlank() || geo.city.isNotBlank()) {
                val region = geo.state.ifBlank { geo.city }
                val localDir = getOrFetchRegionDirectory(region, geo.countryCode)
                candidates += localDir
                if (geo.city.isNotBlank() && !geo.city.equals(geo.state, ignoreCase = true)) {
                    candidates += searchRadioBrowser(state = geo.city, countryCode = geo.countryCode, limit = 80)
                }
            }

            // Stage 2: Direct frequency search scoped to country (e.g. name="101.7" + countrycode="MX")
            if (freqStr.isNotBlank()) {
                val matchedInLocal = candidates.any { matchesFrequency(it, freqStr, bandToken) }
                if (!matchedInLocal) {
                    candidates += searchRadioBrowser(name = freqStr, countryCode = geo.countryCode, limit = 30)
                    candidates += searchRadioBrowser(tag = "$freqStr $bandToken", countryCode = geo.countryCode, limit = 25)
                }
            }

            // Stage 3: RDS station name search if RDS PS was actually provided
            if (hasRealRdsName) {
                candidates += searchRadioBrowser(name = cleanInputName, countryCode = geo.countryCode, limit = 15)
                if (candidates.none { normalize(it.rawName).contains(normalize(cleanInputName)) }) {
                    candidates += searchRadioBrowser(name = cleanInputName, countryCode = null, limit = 10)
                }
            }

            // Score candidates strongly by exact frequency + GPS city/state match + RDS name match + logo presence
            val ranked = rankStations(
                stations = candidates,
                freqStr = freqStr,
                bandToken = bandToken,
                geo = geo,
                rdsName = if (hasRealRdsName) cleanInputName else ""
            )

            if (ranked.isNotEmpty()) {
                val bestName = ranked.first().cleanName.ifBlank { if (hasRealRdsName) cleanInputName else null }

                // Reuse existing valid cached logo if already downloaded
                if (targetFile.exists() && targetFile.length() > 512L && isValidImageFile(targetFile)) {
                    return@withContext RadioLogoResult.Success(targetFile.absolutePath, bestName)
                }

                // Try downloading logo from top matching stations for this frequency/city
                for (st in ranked.take(5)) {
                    if (st.favicon.isBlank()) continue
                    if (downloadAndVerifyImage(st.favicon, targetFile)) {
                        Log.i(TAG, "Cached radio station '${st.cleanName}' ($freqStr ${geo.displayRegion}) -> ${targetFile.name}")
                        return@withContext RadioLogoResult.Success(targetFile.absolutePath, st.cleanName)
                    }
                }

                // Even if none of the favicons downloaded, STILL return the resolved station name!
                if (!bestName.isNullOrBlank()) {
                    Log.i(TAG, "Resolved radio station name '$bestName' ($freqStr ${geo.displayRegion}) without logo")
                    return@withContext RadioLogoResult.Success(null, bestName)
                }
            }
        } catch (e: IOException) {
            hadNetworkError = true
            Log.w(TAG, "Radio lookup IO error for $freqStr (${geo.displayRegion}): ${e.message}")
        } catch (e: Exception) {
            Log.w(TAG, "Radio lookup error for $freqStr: ${e.message}")
        }

        if (hadNetworkError) {
            RadioLogoResult.TransientError("Sin respuesta de RadioBrowser")
        } else {
            RadioLogoResult.Unavailable
        }
    }

    private fun getOrFetchRegionDirectory(region: String, countryCode: String): List<RadioBrowserStation> {
        val key = "${normalize(region)}|${countryCode.uppercase(Locale.US)}"
        val now = System.currentTimeMillis()
        if (key == cachedDirectoryKey && (now - cachedDirectoryAtMs) < DIRECTORY_TTL_MS && cachedDirectoryStations.isNotEmpty()) {
            return cachedDirectoryStations
        }
        val fetched = searchRadioBrowser(state = region, countryCode = countryCode, limit = 200)
        if (fetched.isNotEmpty()) {
            cachedDirectoryKey = key
            cachedDirectoryAtMs = now
            cachedDirectoryStations = fetched
        }
        return fetched
    }

    private fun searchRadioBrowser(
        name: String? = null,
        state: String? = null,
        tag: String? = null,
        countryCode: String? = null,
        limit: Int = 50
    ): List<RadioBrowserStation> {
        val params = buildList {
            if (!name.isNullOrBlank()) add("name=${URLEncoder.encode(name, "UTF-8")}")
            if (!state.isNullOrBlank()) add("state=${URLEncoder.encode(state, "UTF-8")}")
            if (!tag.isNullOrBlank()) add("tag=${URLEncoder.encode(tag, "UTF-8")}")
            if (!countryCode.isNullOrBlank()) add("countrycode=${URLEncoder.encode(countryCode.uppercase(Locale.US), "UTF-8")}")
            add("limit=$limit")
            add("order=votes")
            add("reverse=true")
        }.joinToString("&")

        var lastIo: IOException? = null
        for (host in RADIO_BROWSER_HOSTS) {
            val url = "$host/json/stations/search?$params"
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
                    val out = mutableListOf<RadioBrowserStation>()
                    for (el in array) {
                        val obj = el.asJsonObject
                        val rawName = obj.get("name")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                        if (rawName.isBlank()) continue
                        val faviconRaw = obj.get("favicon")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                        val favicon = if ((faviconRaw.startsWith("http://") || faviconRaw.startsWith("https://")) &&
                            !faviconRaw.lowercase(Locale.US).endsWith(".ico") &&
                            !faviconRaw.lowercase(Locale.US).endsWith(".svg")
                        ) faviconRaw else ""
                        val stState = obj.get("state")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                        val stTags = obj.get("tags")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                        val stCc = obj.get("countrycode")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                        val votes = obj.get("votes")?.takeIf { !it.isJsonNull }?.asInt ?: 0
                        out += RadioBrowserStation(
                            rawName = rawName,
                            cleanName = cleanStationDisplayName(rawName),
                            favicon = favicon,
                            state = stState,
                            tags = stTags,
                            countryCode = stCc,
                            votes = votes
                        )
                    }
                    return out
                }
            } catch (e: IOException) {
                lastIo = e
            }
        }
        if (lastIo != null) throw lastIo
        return emptyList()
    }

    private fun rankStations(
        stations: List<RadioBrowserStation>,
        freqStr: String,
        bandToken: String,
        geo: RadioGeoContext,
        rdsName: String
    ): List<RadioBrowserStation> {
        if (stations.isEmpty()) return emptyList()
        val normCity = normalize(geo.city)
        val normState = normalize(geo.state)
        val normRds = normalize(rdsName)
        val normCc = geo.countryCode.uppercase(Locale.US)

        val scored = stations.mapNotNull { st ->
            val freqOk = freqStr.isBlank() || matchesFrequency(st, freqStr, bandToken)
            val blob = normalize("${st.rawName} ${st.state} ${st.tags}")
            val rdsOk = normRds.isNotBlank() && blob.contains(normRds)
            if (!freqOk && !rdsOk) return@mapNotNull null

            var score = 0
            if (freqOk && freqStr.isNotBlank()) score += 50
            if (rdsOk) score += 45

            val cityMatch = normCity.isNotBlank() && blob.contains(normCity)
            val stateMatch = normState.isNotBlank() && blob.contains(normState)
            if (cityMatch) score += 60
            if (stateMatch) score += 40
            if (normCc.isNotBlank() && st.countryCode.equals(normCc, ignoreCase = true)) score += 15
            if (st.favicon.isNotBlank()) score += 12
            score += (st.votes.coerceAtMost(200) / 20)

            // When we have a GPS city/state AND frequency, avoid picking a station from a totally different city
            // unless no local station exists (local city/state scores >= 100 vs remote ~65)
            st to score
        }

        val sorted = scored.sortedByDescending { it.second }
        if (sorted.isEmpty()) return emptyList()

        // If we matched a local city/state station (>= 95), keep only local matches so we never steal a wrong city's logo
        val topScore = sorted.first().second
        val filtered = if (topScore >= 95) {
            sorted.filter { it.second >= 90 }
        } else if (normCity.isNotBlank() || normState.isNotBlank()) {
            // If we KNOW the GPS city/state, only accept an RDS-verified match or a high-confidence country match
            sorted.filter { it.second >= 65 }
        } else {
            sorted
        }

        return filtered.map { it.first }.distinctBy { "${it.cleanName}|${it.favicon}" }
    }

    private fun matchesFrequency(st: RadioBrowserStation, freqStr: String, bandToken: String): Boolean {
        if (freqStr.isBlank()) return false
        val escaped = Regex.escape(freqStr)
        val regex = Regex("""(?<!\d)$escaped(?!\d)""")
        val combined = "${st.rawName} ${st.tags}".lowercase(Locale.US)
        if (!regex.containsMatchIn(combined)) return false
        // Make sure AM doesn't accidentally match an FM callsign or vice-versa when band is mentioned
        val otherBand = if (bandToken == "am") "fm" else "am"
        if (combined.contains("$freqStr $otherBand") && !combined.contains("$freqStr $bandToken")) {
            return false
        }
        return true
    }

    /**
     * Turns verbose Radio-Browser titles like
     * `"101.7 Magia 101 (Aguascalientes) - 101.7 FM - XHUNO-FM - Radiogrupo - Aguascalientes, Aguascalientes"`
     * into clean automotive OEM labels like `"Magia 101"`!
     */
    private fun cleanStationDisplayName(raw: String): String {
        var s = raw.trim()
        // Drop everything from first " - " onward (callsigns, group, city/state suffix)
        if (s.contains(" - ")) {
            s = s.substringBefore(" - ").trim()
        }
        // Drop parenthetical city tags like "(Aguascalientes)" or "(Calvillo)"
        s = s.replace(Regex("""\s*\([^)]*\)\s*"""), " ").trim()
        // Drop leading frequency if followed by actual station brand (e.g. "101.7 Magia 101" -> "Magia 101")
        val withoutLeadingFreq = s.replace(Regex("""^\d{2,4}(?:\.\d)?\s*(?:fm|am|mhz|khz)?\s+""", RegexOption.IGNORE_CASE), "").trim()
        if (withoutLeadingFreq.length >= 3) {
            s = withoutLeadingFreq
        }
        return s.replace(Regex("\\s+"), " ").trim()
    }

    private fun getBestLastKnownLocation(): Location? {
        val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return null

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        )
        var best: Location? = null
        for (p in providers) {
            val loc = try {
                lm.getLastKnownLocation(p)
            } catch (_: SecurityException) {
                null
            } catch (_: Exception) {
                null
            } ?: continue
            if (best == null || loc.time > best.time) {
                best = loc
            }
        }
        return best
    }

    private fun reverseGeocodeAndroid(loc: Location): RadioGeoContext? {
        if (!Geocoder.isPresent()) return null
        return try {
            @Suppress("DEPRECATION")
            val list = Geocoder(context, Locale("es", "MX")).getFromLocation(loc.latitude, loc.longitude, 1)
            val addr = list?.firstOrNull() ?: return null
            val city = addr.locality ?: addr.subAdminArea ?: ""
            val state = addr.adminArea ?: city
            val cc = addr.countryCode ?: "MX"
            if (city.isBlank() && state.isBlank()) null else RadioGeoContext(city.trim(), state.trim(), cc.uppercase(Locale.US))
        } catch (_: Exception) {
            null
        }
    }

    private fun reverseGeocodeNominatim(loc: Location): RadioGeoContext? {
        return try {
            val url = String.format(
                Locale.US,
                "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=%.5f&lon=%.5f&zoom=10&addressdetails=1",
                loc.latitude,
                loc.longitude
            )
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept-Language", "es")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string().orEmpty()
                val root = JsonParser.parseString(body).asJsonObject
                val addr = root.getAsJsonObject("address") ?: return null
                val city = addr.get("city")?.asString
                    ?: addr.get("town")?.asString
                    ?: addr.get("municipality")?.asString
                    ?: addr.get("county")?.asString
                    ?: ""
                val state = addr.get("state")?.asString ?: city
                val cc = addr.get("country_code")?.asString?.uppercase(Locale.US) ?: "MX"
                if (city.isBlank() && state.isBlank()) null else RadioGeoContext(city.trim(), state.trim(), cc)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchIpGeoContext(): RadioGeoContext? {
        return try {
            val req = Request.Builder()
                .url("https://ipwho.is/")
                .header("User-Agent", USER_AGENT)
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string().orEmpty()
                val obj = JsonParser.parseString(body).asJsonObject
                if (obj.get("success")?.asBoolean == false) return null
                val city = obj.get("city")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val region = obj.get("region")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val cc = obj.get("country_code")?.takeIf { !it.isJsonNull }?.asString?.trim()?.uppercase(Locale.US) ?: "MX"
                if (city.isBlank() && region.isBlank()) null else RadioGeoContext(city, region.ifBlank { city }, cc)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun saveGeoContext(geo: RadioGeoContext) {
        geoPrefs.edit()
            .putString(KEY_CITY, geo.city)
            .putString(KEY_STATE, geo.state)
            .putString(KEY_CC, geo.countryCode)
            .putLong(KEY_GEO_TS, System.currentTimeMillis())
            .apply()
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
                if (bytes.size < 400 || bytes.size > 4 * 1024 * 1024) return false

                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                if (opts.outWidth < 24 || opts.outHeight < 24) return false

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
            opts.outWidth >= 24 && opts.outHeight >= 24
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
                freqRaw >= 60000 -> freqRaw / 1000.0
                freqRaw >= 6000 -> freqRaw / 100.0
                freqRaw >= 600 -> freqRaw / 10.0
                else -> freqRaw.toDouble()
            }
            String.format(Locale.US, "%.1f", mhz)
        }
    }

    private fun normalize(raw: String): String {
        if (raw.isBlank()) return ""
        val nfd = Normalizer.normalize(raw, Normalizer.Form.NFD)
        return DIACRITICS_REGEX.replace(nfd, "")
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\s]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }
}
