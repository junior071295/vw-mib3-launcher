package com.vw.mib3.launcher.data.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.util.Log
import com.vw.mib3.launcher.data.navigation.ManeuverDirection
import com.vw.mib3.launcher.data.navigation.NavigationRepository
import com.vw.mib3.launcher.data.navigation.NavigationState

/**
 * Dynamic BroadcastReceiver capturing Topway TS10, ZLink (Android Auto / CarPlay),
 * Bluetooth AVRCP, and AutoNavi/CarPlay standard cluster navigation broadcasts.
 *
 * Crucial on Topway TS10 where ZLink broadcasts Android Auto / CarPlay Now Playing and
 * turn-by-turn navigation directly via custom intents rather than standard MediaSession/Notifications.
 */
class TopwayProjectionReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "TopwayProjectionRcv"

        val SUPPORTED_ACTIONS = listOf(
            // ZLink (Android Auto / CarPlay)
            "com.zjinnova.zlink",
            "com.zjinnova.zlink.action.MEDIA_INFO",
            "com.zjinnova.zlink.action.NAVI_INFO",
            "com.zjinnova.zlink.media",
            "com.zjinnova.zlink.navi",
            "com.zjinnova.zlink.action.STATUS",
            // Standard Android / AVRCP / Topway BT music metadata broadcasts
            "com.android.music.metachanged",
            "com.android.music.playstatechanged",
            "com.tw.bt.action.MEDIA_INFO",
            "com.tw.bt.music",
            "com.tw.music.info",
            "com.tw.media.info",
            // Standard Chinese/Topway head-unit cluster navigation broadcast (used by ZLink AA/CarPlay)
            "AUTONAVI_STANDARD_BROADCAST_SEND"
        )

        fun createIntentFilter(): IntentFilter {
            return IntentFilter().apply {
                SUPPORTED_ACTIONS.forEach { addAction(it) }
            }
        }
    }

    override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action ?: return
        val extras = intent.extras ?: return

        try {
            when {
                action == "AUTONAVI_STANDARD_BROADCAST_SEND" -> handleAutoNaviClusterNav(extras)
                action.contains("navi", ignoreCase = true) -> handleZLinkNav(extras)
                action == "com.zjinnova.zlink" -> handleGenericZLinkPacket(extras)
                else -> handleMediaBroadcast(action, extras)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error handling projection broadcast $action", e)
        }
    }

    private fun handleGenericZLinkPacket(extras: Bundle) {
        val command = extras.getString("command").orEmpty()
        val hasNavKeys = extras.containsKey("roadName") || extras.containsKey("NEXT_ROAD_NAME") ||
            extras.containsKey("segRemainDis") || extras.containsKey("maneuver")
        val hasMediaKeys = extras.containsKey("title") || extras.containsKey("song") ||
            extras.containsKey("songName") || extras.containsKey("track")

        if (hasNavKeys || command.contains("NAVI", ignoreCase = true)) {
            handleZLinkNav(extras)
        }
        if (hasMediaKeys || command.contains("MEDIA", ignoreCase = true) || command.contains("MUSIC", ignoreCase = true)) {
            handleMediaBroadcast("com.zjinnova.zlink", extras)
        }
    }

    private fun handleMediaBroadcast(action: String, extras: Bundle) {
        val title = firstString(extras, "title", "song", "songName", "track", "musicName", "mediaTitle")
        val artist = firstString(extras, "artist", "singer", "artistName", "mediaArtist")
        val album = firstString(extras, "album", "albumName", "mediaAlbum").orEmpty()

        val playingRaw = when {
            extras.containsKey("playing") -> extras.getBoolean("playing", true)
            extras.containsKey("isPlaying") -> extras.getBoolean("isPlaying", true)
            extras.containsKey("playState") -> extras.getInt("playState", 1) == 1
            extras.containsKey("status") -> extras.getInt("status", 1) == 1
            else -> true
        }

        if (title.isNullOrBlank()) {
            // Update play state on existing snapshot if only playstate changed
            val current = ProjectionMediaBridge.notificationMedia.value
            if (current != null && action.contains("playstate", ignoreCase = true)) {
                ProjectionMediaBridge.update(current.copy(isPlaying = playingRaw))
            }
            return
        }

        val artwork = extractArtwork(extras)
        val sourceLabel = when {
            action.contains("zlink", ignoreCase = true) -> "Android Auto / CarPlay"
            action.contains("tw.bt", ignoreCase = true) -> "Bluetooth Audio"
            else -> "Conexión móvil"
        }

        ProjectionMediaBridge.update(
            NotificationMediaSnapshot(
                packageName = if (action.contains("zlink", true)) "com.zjinnova.zlink" else "com.tw.bt",
                sourceLabel = sourceLabel,
                title = title,
                artist = artist?.ifBlank { sourceLabel } ?: sourceLabel,
                album = album,
                artwork = artwork,
                isPlaying = playingRaw,
                prevIntent = null,
                playPauseIntent = null,
                nextIntent = null
            )
        )
        ProjectionMediaBridge.updateDebug("Broadcast Media ($action): $title - ${artist.orEmpty()}")
    }

    private fun handleZLinkNav(extras: Bundle) {
        val street = firstString(extras, "roadName", "nextRoad", "NEXT_ROAD_NAME", "street", "instruction")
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
        // 10001 = Active turn-by-turn guide info; 10019 = Guide state (2/9 = stopped)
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
            val parcel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelable("bitmap", Bitmap::class.java)
            } else {
                extras.getParcelable("bitmap")
            }
            parcel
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
