package com.vw.mib3.launcher.data.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import com.vw.mib3.launcher.data.navigation.ManeuverDirection
import com.vw.mib3.launcher.data.navigation.NavigationRepository
import com.vw.mib3.launcher.data.navigation.NavigationState

/**
 * Dynamic BroadcastReceiver + Topway Settings.System reader capturing ZLink (Android Auto / CarPlay),
 * Topway MainUI, Bluetooth AVRCP, and AutoNavi cluster navigation/media broadcasts.
 *
 * Because ZLink on Topway TS10 renders Android Auto/CarPlay inside a native surface without posting
 * standard Android notifications, we listen to ALL known ZLink/Topway broadcast channels, send ZLink's
 * status/media handshake request, and also inspect Topway's shared Settings.System media/navi keys.
 */
class TopwayProjectionReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "TopwayProjectionRcv"

        val SUPPORTED_ACTIONS = listOf(
            // ZLink (Android Auto / CarPlay) official & TS10 ROM actions
            "com.zjinnova.zlink",
            "com.zjinnova.zlink.action.OUT",
            "com.zjinnova.zlink.action.MEDIA_INFO",
            "com.zjinnova.zlink.action.NAVI_INFO",
            "com.zjinnova.zlink.media",
            "com.zjinnova.zlink.navi",
            "com.zjinnova.zlink.action.STATUS",
            "com.zjinnova.android.action.MEDIA_INFO",
            "com.zjinnova.android.action.NAVI_INFO",
            // Topway TS10 MainUI / Car / BT bridges
            "com.ts.mainui.ZLINK_MEDIA",
            "com.ts.MainUI.ZLINK_NAVI",
            "com.tw.car.media",
            "com.tw.car.navi",
            "com.tw.action.MEDIA_INFO",
            "com.tw.action.NAVI_INFO",
            "com.tw.service.action.MEDIA",
            // Exact Topway TS10 Bluetooth ID3 & state broadcasts decoded from com.tw.bt.apk
            "com.unisound.intent.action.SEND_ID3_INFO",
            "com.unisound.intent.action.SEND_DEVICE_INFO",
            "com.unisound.intent.action.SEND_PAIR_INFO",
            "com.android.bt.connected",
            "com.android.bt.disconnected",
            "com.tw.bt.action.MEDIA_INFO",
            "com.tw.bt.music",
            "com.tw.music.info",
            "com.tw.media.info",
            // Standard Android / AVRCP / FYT / SYU head-unit broadcasts
            "com.android.music.metachanged",
            "com.android.music.playstatechanged",
            "com.syu.music.playinfo",
            "com.fyt.music",
            // Standard cluster navigation guide protocol emitted by ZLink / AutoNavi
            "AUTONAVI_STANDARD_BROADCAST_SEND"
        )

        private val SYSTEM_MEDIA_TITLE_KEYS = listOf(
            "zlink_media_title", "zlink_music_title", "tw_media_title",
            "tw_bt_title", "tw_music_title", "music_title", "bt_music_title"
        )
        private val SYSTEM_MEDIA_ARTIST_KEYS = listOf(
            "zlink_media_artist", "zlink_music_artist", "tw_media_artist",
            "tw_bt_artist", "tw_music_artist", "music_artist", "bt_music_artist"
        )
        private val SYSTEM_NAVI_ROAD_KEYS = listOf(
            "zlink_navi_road", "zlink_nav_street", "tw_navi_road", "navi_next_road"
        )
        private val SYSTEM_NAVI_DIST_KEYS = listOf(
            "zlink_navi_dist", "zlink_nav_distance", "tw_navi_dist", "navi_seg_dis"
        )

        fun createIntentFilter(): IntentFilter {
            return IntentFilter().apply {
                SUPPORTED_ACTIONS.forEach { addAction(it) }
            }
        }

        /**
         * Fast lightweight ping to `com.tw.bt` (`GET_ID3_INFO`) that keeps `BroadcastManager.oz = true`
         * and immediately triggers a fresh `SEND_ID3_INFO` reply with the latest track & progress.
         */
        fun requestBtId3Only(context: Context) {
            try {
                context.sendBroadcast(Intent("com.unisound.intent.action.GET_ID3_INFO"))
            } catch (_: Exception) {
            }
        }

        /**
         * Requests live media & Bluetooth ID3 state from BOTH Topway `com.tw.bt` and ZLink:
         * - Sending `com.unisound.intent.action.GET_ID3_INFO` sets `BroadcastManager.oz = true`
         *   inside `com.tw.bt` (verified in `Lb/b/a/b/b/a/a;.onReceive`) and IMMEDIATELY unlocks
         *   live `SEND_ID3_INFO` broadcasts for both Bluetooth Audio AND ZLink / Android Auto!
         */
        fun requestZLinkHandshake(context: Context) {
            try {
                // CRITICAL: unlocks oz=true in com.tw.bt so it emits SEND_ID3_INFO on every track!
                context.sendBroadcast(Intent("com.unisound.intent.action.GET_ID3_INFO"))
                context.sendBroadcast(Intent("com.unisound.intent.action.GET_BT_INFO"))
                context.sendBroadcast(
                    Intent("com.zjinnova.zlink").apply {
                        putExtra("command", "REQ_SPEC_FUNC_CMD")
                        putExtra("specFuncCode", 100)
                    }
                )
                context.sendBroadcast(Intent("com.zjinnova.zlink.action.REQ_MEDIA_INFO"))
            } catch (_: Exception) {
            }
        }

        /**
         * Reads Topway TS10 shared Settings.System keys (accessible without root/special permission)
         * as a secondary channel when ZLink/Topway BT writes current track or navigation state there.
         */
        fun pollTopwaySystemSettings(context: Context) {
            val cr = context.contentResolver
            try {
                val title = SYSTEM_MEDIA_TITLE_KEYS.firstNotNullOfOrNull { key ->
                    Settings.System.getString(cr, key)?.trim()?.takeIf { it.isNotBlank() }
                }
                if (!title.isNullOrBlank()) {
                    val artist = SYSTEM_MEDIA_ARTIST_KEYS.firstNotNullOfOrNull { key ->
                        Settings.System.getString(cr, key)?.trim()?.takeIf { it.isNotBlank() }
                    }.orEmpty()
                    val current = ProjectionMediaBridge.notificationMedia.value
                    if (current == null || current.title != title || current.artist != artist) {
                        ProjectionMediaBridge.update(
                            NotificationMediaSnapshot(
                                packageName = "com.zjinnova.zlink",
                                sourceLabel = "Android Auto / CarPlay",
                                title = title,
                                artist = artist.ifBlank { "Conexión móvil" },
                                album = "",
                                artwork = current?.takeIf { it.title == title }?.artwork,
                                isPlaying = true,
                                prevIntent = null,
                                playPauseIntent = null,
                                nextIntent = null
                            )
                        )
                        ProjectionMediaBridge.updateDebug("Settings.System Media: $title - $artist")
                    }
                }

                val navRoad = SYSTEM_NAVI_ROAD_KEYS.firstNotNullOfOrNull { key ->
                    Settings.System.getString(cr, key)?.trim()?.takeIf { it.isNotBlank() }
                }
                if (!navRoad.isNullOrBlank()) {
                    val navDist = SYSTEM_NAVI_DIST_KEYS.firstNotNullOfOrNull { key ->
                        Settings.System.getString(cr, key)?.trim()?.takeIf { it.isNotBlank() }
                    } ?: "Continúe"
                    NavigationRepository.updateLiveNavigation(
                        NavigationState(
                            hasActiveRoute = true,
                            sourceApp = "Android Auto / CarPlay (Broadcast)",
                            distanceText = navDist,
                            streetInstruction = navRoad,
                            etaText = "--",
                            destinationText = "En ruta",
                            maneuver = ManeuverDirection.STRAIGHT
                        )
                    )
                }
            } catch (_: Throwable) {
            }
        }
    }

    override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action ?: return
        val extras = intent.extras

        try {
            when {
                action == "com.android.bt.disconnected" -> {
                    val cur = ProjectionMediaBridge.notificationMedia.value
                    if (cur != null && cur.packageName == "com.tw.bt") {
                        ProjectionMediaBridge.update(cur.copy(isPlaying = false))
                    }
                    ProjectionMediaBridge.updateDebug("BT desconectado")
                }
                action == "com.android.bt.connected" -> {
                    ProjectionMediaBridge.updateDebug("BT conectado (solicitando ID3)")
                    context?.sendBroadcast(Intent("com.unisound.intent.action.GET_BT_INFO"))
                }
                extras == null -> return
                action == "AUTONAVI_STANDARD_BROADCAST_SEND" -> handleAutoNaviClusterNav(extras)
                action.contains("navi", ignoreCase = true) -> handleZLinkNav(extras)
                action.startsWith("com.zjinnova.zlink") -> handleGenericZLinkPacket(action, extras)
                else -> handleMediaBroadcast(action, extras)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error handling projection broadcast $action", e)
        }
    }

    private fun handleGenericZLinkPacket(action: String, extras: Bundle) {
        val command = extras.getString("command").orEmpty()
        val hasNavKeys = extras.containsKey("roadName") || extras.containsKey("NEXT_ROAD_NAME") ||
            extras.containsKey("segRemainDis") || extras.containsKey("maneuver") ||
            extras.containsKey("turnName") || extras.containsKey("curRoadName")
        val hasMediaKeys = extras.containsKey("title") || extras.containsKey("song") ||
            extras.containsKey("songName") || extras.containsKey("track") ||
            extras.containsKey("mediaTitle") || extras.containsKey("musicTitle")

        if (hasNavKeys || command.contains("NAVI", ignoreCase = true)) {
            handleZLinkNav(extras)
        }
        if (hasMediaKeys || command.contains("MEDIA", ignoreCase = true) || command.contains("MUSIC", ignoreCase = true)) {
            handleMediaBroadcast(action, extras)
        }
        if (!hasNavKeys && !hasMediaKeys) {
            val keys = extras.keySet().orEmpty().take(8).joinToString(",")
            ProjectionMediaBridge.updateDebug("ZLink pkt ($action cmd=$command): [$keys]")
        }
    }

    private fun handleMediaBroadcast(action: String, extras: Bundle) {
        val title = firstString(extras, "musicTitle", "title", "song", "songName", "track", "musicName", "mediaTitle", "name")
        val artist = firstString(extras, "musicArtist", "artist", "singer", "artistName", "mediaArtist")
        val album = firstString(extras, "musicAlbum", "album", "albumName", "mediaAlbum").orEmpty()

        val rawDuration = firstLong(extras, "musicDuration", "duration", "totalTime")
        val rawProgress = firstLong(extras, "musicProgress", "progress", "position", "currentTime")
        // Normalize Topway BT values (some ROMs report seconds, others milliseconds)
        val durationMs = normalizeTimeToMs(rawDuration)
        val positionMs = normalizeTimeToMs(rawProgress, referenceDurationMs = durationMs)

        val playingRaw = when {
            extras.containsKey("playing") -> extras.getBoolean("playing", true)
            extras.containsKey("isPlaying") -> extras.getBoolean("isPlaying", true)
            extras.containsKey("playState") -> extras.getInt("playState", 1) == 1
            extras.containsKey("status") -> extras.getInt("status", 1) == 1
            else -> true
        }

        if (title.isNullOrBlank()) {
            val current = ProjectionMediaBridge.notificationMedia.value
            if (current != null && (action.contains("playstate", ignoreCase = true) || durationMs > 0L || positionMs > 0L)) {
                ProjectionMediaBridge.update(
                    current.copy(
                        isPlaying = if (action.contains("playstate", ignoreCase = true)) playingRaw else current.isPlaying,
                        positionMs = if (positionMs > 0L) positionMs else current.positionMs,
                        durationMs = if (durationMs > 0L) durationMs else current.durationMs
                    )
                )
            }
            return
        }

        val artwork = extractArtwork(extras)
        val isUnisoundBt = action == "com.unisound.intent.action.SEND_ID3_INFO"
        val sourceLabel = when {
            action.contains("zlink", ignoreCase = true) -> "Android Auto / CarPlay"
            isUnisoundBt || action.contains("tw.bt", ignoreCase = true) -> "Bluetooth Audio"
            else -> "Conexión móvil"
        }

        val existing = ProjectionMediaBridge.notificationMedia.value
        val sameTitle = existing != null && existing.title.equals(title, ignoreCase = true)
        val resolvedArtist = when {
            !artist.isNullOrBlank() -> artist
            sameTitle && existing != null && existing.artist.isNotBlank() -> existing.artist
            else -> sourceLabel
        }
        val sameTrack = sameTitle && existing != null && existing.artist.equals(resolvedArtist, ignoreCase = true)

        ProjectionMediaBridge.update(
            NotificationMediaSnapshot(
                packageName = if (action.contains("zlink", true)) "com.zjinnova.zlink" else "com.tw.bt",
                sourceLabel = sourceLabel,
                title = title,
                artist = resolvedArtist,
                album = album.ifBlank { if (sameTitle) existing?.album.orEmpty() else "" },
                artwork = artwork ?: if (sameTrack) existing?.artwork else null,
                isPlaying = playingRaw,
                prevIntent = null,
                playPauseIntent = null,
                nextIntent = null,
                positionMs = if (positionMs > 0L) positionMs else if (sameTrack) existing?.positionMs ?: 0L else 0L,
                durationMs = if (durationMs > 0L) durationMs else if (sameTrack) existing?.durationMs ?: 0L else 0L
            )
        )
        ProjectionMediaBridge.updateDebug("ID3 ($sourceLabel): $title - $resolvedArtist")
    }

    private fun handleZLinkNav(extras: Bundle) {
        val street = firstString(extras, "roadName", "nextRoad", "NEXT_ROAD_NAME", "street", "instruction", "turnName", "curRoadName")
        val distInt = firstInt(extras, "segRemainDis", "SEG_REMAIN_DIS", "distance", "remainDis")
        val distStr = firstString(extras, "distanceText", "distStr")
        val remainSec = firstInt(extras, "routeRemainTime", "ROUTE_REMAIN_TIME", "remainTime", "etaSec")
        val etaStr = firstString(extras, "eta", "etaText")
        val dest = firstString(extras, "destination", "destName", "END_POI_NAME")
        val iconCode = firstInt(extras, "ICON", "iconType", "maneuver", "turnType")

        if (street.isNullOrBlank() && distInt < 0 && distStr.isNullOrBlank()) return

        val formattedDist = distStr?.ifBlank { null } ?: formatMeters(distInt)
        val formattedEta = etaStr?.ifBlank { null } ?: formatSecondsToEta(remainSec)

        NavigationRepository.updateLiveNavigation(
            NavigationState(
                hasActiveRoute = true,
                sourceApp = "Android Auto / CarPlay (Broadcast)",
                distanceText = formattedDist,
                streetInstruction = street?.ifBlank { "Siga la ruta activa" } ?: "Siga la ruta activa",
                etaText = formattedEta,
                destinationText = dest?.ifBlank { "Android Auto / CarPlay" } ?: "Android Auto / CarPlay",
                maneuver = mapClusterIconToManeuver(iconCode)
            )
        )
        ProjectionMediaBridge.updateDebug("Broadcast Nav ZLink: $formattedDist -> ${street.orEmpty()}")
    }

    private fun handleAutoNaviClusterNav(extras: Bundle) {
        val keyType = extras.getInt("KEY_TYPE", -1)
        if (keyType == 10019) {
            val state = extras.getInt("EXTRA_STATE", -1)
            if (state == 2 || state == 9 || state == 12) {
                NavigationRepository.clearLiveNavigation()
            }
            return
        }
        if (keyType != 10001) return

        val nextRoad = extras.getString("NEXT_ROAD_NAME").orEmpty()
        val curRoad = extras.getString("CUR_ROAD_NAME").orEmpty()
        val segDis = extras.getInt("SEG_REMAIN_DIS", -1)
        val remainTimeSec = extras.getInt("ROUTE_REMAIN_TIME", -1)
        val icon = extras.getInt("ICON", -1)

        if (nextRoad.isBlank() && curRoad.isBlank() && segDis < 0) return

        NavigationRepository.updateLiveNavigation(
            NavigationState(
                hasActiveRoute = true,
                sourceApp = "Android Auto / CarPlay (Broadcast)",
                distanceText = formatMeters(segDis),
                streetInstruction = nextRoad.ifBlank { curRoad.ifBlank { "Siga la ruta activa" } },
                etaText = formatSecondsToEta(remainTimeSec),
                destinationText = curRoad.ifBlank { "En ruta" },
                maneuver = mapClusterIconToManeuver(icon)
            )
        )
        ProjectionMediaBridge.updateDebug("Broadcast AutoNavi/ZLink: ${formatMeters(segDis)} -> $nextRoad")
    }

    private fun extractArtwork(extras: Bundle): Bitmap? {
        return try {
            val bytes = extras.getByteArray("cover") ?: extras.getByteArray("albumArt")
            if (bytes != null && bytes.isNotEmpty()) {
                return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
            val path = extras.getString("coverPath") ?: extras.getString("albumArtPath")
            if (!path.isNullOrBlank()) {
                return BitmapFactory.decodeFile(path)
            }
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelable("bitmap", Bitmap::class.java)
            } else {
                extras.getParcelable("bitmap")
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun firstString(bundle: Bundle, vararg keys: String): String? {
        for (k in keys) {
            val v = bundle.getString(k)
            if (!v.isNullOrBlank()) return v.trim()
        }
        return null
    }

    private fun firstInt(bundle: Bundle, vararg keys: String): Int {
        for (k in keys) {
            if (bundle.containsKey(k)) {
                val v = bundle.getInt(k, -1)
                if (v >= 0) return v
            }
        }
        return -1
    }

    private fun firstLong(bundle: Bundle, vararg keys: String): Long {
        for (k in keys) {
            if (!bundle.containsKey(k)) continue
            val raw = @Suppress("DEPRECATION") bundle.get(k)
            val parsed = when (raw) {
                is Number -> raw.toLong()
                is String -> raw.trim().toLongOrNull()
                else -> null
            }
            if (parsed != null && parsed >= 0L) return parsed
        }
        return -1L
    }

    private fun normalizeTimeToMs(value: Long, referenceDurationMs: Long = 0L): Long {
        if (value <= 0L) return 0L
        // If duration is known and already in ms while value is small (seconds), multiply by 1000
        if (referenceDurationMs > 10_000L && value <= 3_600L) {
            return value * 1000L
        }
        // Standalone track duration / progress under 10,000 is typically seconds on Topway BT MCU
        return if (value < 10_000L) value * 1000L else value
    }

    private fun formatMeters(meters: Int): String {
        return when {
            meters < 0 -> "Continúe"
            meters >= 1000 -> String.format("En %.1f km", meters / 1000f)
            else -> "En $meters m"
        }
    }

    private fun formatSecondsToEta(seconds: Int): String {
        if (seconds <= 0) return "--"
        val mins = (seconds / 60).coerceAtLeast(1)
        val hours = mins / 60
        val remMins = mins % 60
        return if (hours > 0) "${hours}h ${remMins}m" else "$mins min"
    }

    private fun mapClusterIconToManeuver(icon: Int): ManeuverDirection {
        return when (icon) {
            2 -> ManeuverDirection.TURN_LEFT
            3 -> ManeuverDirection.TURN_RIGHT
            4 -> ManeuverDirection.SLIGHT_LEFT
            5 -> ManeuverDirection.SLIGHT_RIGHT
            8 -> ManeuverDirection.UTURN
            11, 12, 17, 18 -> ManeuverDirection.ROUNDABOUT
            15 -> ManeuverDirection.ARRIVE
            else -> ManeuverDirection.STRAIGHT
        }
    }
}
