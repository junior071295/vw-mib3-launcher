package com.vw.mib3.launcher.data.media

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Icon
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.vw.mib3.launcher.data.navigation.ManeuverDirection
import com.vw.mib3.launcher.data.navigation.NavigationRepository
import com.vw.mib3.launcher.data.navigation.NavigationState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared state bridge for projection/ZLink media notifications observed by MediaNotificationListener.
 */
object ProjectionMediaBridge {
    private val _notificationMedia = MutableStateFlow<NotificationMediaSnapshot?>(null)
    val notificationMedia: StateFlow<NotificationMediaSnapshot?> = _notificationMedia.asStateFlow()

    fun update(snapshot: NotificationMediaSnapshot?) {
        _notificationMedia.value = snapshot
    }
}

/**
 * Unified NotificationListenerService handling priority-based extraction for:
 *
 * 1. NAVIGATION:
 *    - Priority 1: `com.zjinnova.zlink` (Android Auto / CarPlay navigation cues)
 *    - Priority 2: System navigation apps (`com.google.android.apps.maps`, `com.waze`, or any CATEGORY_NAVIGATION)
 *
 * 2. NOW PLAYING:
 *    - Exposes ZLink / projection media notifications via ProjectionMediaBridge and enables
 *      MediaSessionManager.getActiveSessions(...) access for MediaSessionRepository.
 */
class MediaNotificationListener : NotificationListenerService() {

    companion object {
        private const val TAG = "MediaNotificationListener"
        const val PKG_ZLINK = "com.zjinnova.zlink"
        const val PKG_ANDROID_AUTO = "com.google.android.projection.gearhead"
        const val PKG_TOPWAY_BT = "com.tw.bt"
        const val PKG_GOOGLE_MAPS = "com.google.android.apps.maps"
        const val PKG_WAZE = "com.waze"

        private val DISTANCE_REGEX = Regex(
            """(\d+(?:[.,]\d+)?\s*(?:km|m|mi|ft)\b)""",
            RegexOption.IGNORE_CASE
        )
        private val ETA_TIME_REGEX = Regex(
            """(\d{1,2}:\d{2}(?:\s*[ap]\.?m\.?)?)""",
            RegexOption.IGNORE_CASE
        )
        private val DURATION_REGEX = Regex(
            """(\d+\s*(?:h|hr|hrs|min)\b(?:\s*\d+\s*min)?)""",
            RegexOption.IGNORE_CASE
        )

        fun isPermissionGranted(context: Context): Boolean {
            val enabledListeners = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ).orEmpty()
            val expected = ComponentName(
                context,
                MediaNotificationListener::class.java
            ).flattenToString()
            return enabledListeners.contains(expected) ||
                enabledListeners.contains(context.packageName)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.i(TAG, "MediaNotificationListener connected")
        NavigationRepository.setListenerConnected(true)
        recomputeAllActiveNotifications()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        NavigationRepository.setListenerConnected(false)
        ProjectionMediaBridge.update(null)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        recomputeAllActiveNotifications()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        recomputeAllActiveNotifications()
    }

    private fun recomputeAllActiveNotifications() {
        val active = try {
            activeNotifications?.toList().orEmpty()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read active notifications", e)
            return
        }

        // --- 1. NAVIGATION PRIORITY ---
        // Priority 1: ZLink / Android Auto navigation notification
        val zlinkNav = active
            .filter { it.packageName == PKG_ZLINK || it.packageName == PKG_ANDROID_AUTO }
            .firstNotNullOfOrNull { parseNavigationCandidate(it, isProjection = true) }

        // Priority 2: System navigation apps (Google Maps, Waze, or CATEGORY_NAVIGATION)
        val systemNav = if (zlinkNav == null) {
            active
                .filter {
                    it.packageName == PKG_GOOGLE_MAPS ||
                        it.packageName == PKG_WAZE ||
                        it.notification?.category == Notification.CATEGORY_NAVIGATION
                }
                .firstNotNullOfOrNull { parseNavigationCandidate(it, isProjection = false) }
        } else {
            null
        }

        val resolvedNav = zlinkNav ?: systemNav
        if (resolvedNav != null) {
            NavigationRepository.updateLiveNavigation(resolvedNav)
        } else {
            NavigationRepository.clearLiveNavigation()
        }

        // --- 2. PROJECTION / ZLINK MEDIA NOTIFICATION BRIDGE ---
        val zlinkMedia = active
            .filter {
                it.packageName == PKG_ZLINK ||
                    it.packageName == PKG_ANDROID_AUTO ||
                    it.packageName.startsWith(PKG_TOPWAY_BT)
            }
            .firstNotNullOfOrNull { parseProjectionMediaCandidate(it) }

        ProjectionMediaBridge.update(zlinkMedia)
    }

    private fun parseNavigationCandidate(
        sbn: StatusBarNotification,
        isProjection: Boolean
    ): NavigationState? {
        val notification = sbn.notification ?: return null
        val extras = notification.extras ?: return null

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val combined = listOf(title, text, subText, bigText).filter { it.isNotBlank() }.joinToString(" · ")
        if (combined.isBlank()) return null

        val hasDistance = DISTANCE_REGEX.find(combined) != null
        val hasNavKeywords = containsNavigationKeywords(combined)
        val isNavCategory = notification.category == Notification.CATEGORY_NAVIGATION

        if (isProjection) {
            // Avoid mistaking ZLink's persistent "Connected" or music notification for navigation
            if (!isNavCategory && !hasDistance && !hasNavKeywords) return null
        } else {
            if (!isNavCategory && !sbn.isOngoing && !hasDistance) return null
            // Skip generic Maps promo notifications lacking distance/turn cues
            if (!hasDistance && !hasNavKeywords && !isNavCategory) return null
        }

        val sourceLabel = when (sbn.packageName) {
            PKG_ZLINK -> "Android Auto / CarPlay"
            PKG_ANDROID_AUTO -> "Android Auto"
            PKG_WAZE -> "Waze"
            PKG_GOOGLE_MAPS -> "Google Maps"
            else -> resolveAppLabel(sbn.packageName)
        }

        val distanceMatch = DISTANCE_REGEX.find(title) ?: DISTANCE_REGEX.find(text)
        val distanceText = distanceMatch?.value?.let {
            if (it.startsWith("En ", ignoreCase = true)) it else "En $it"
        } ?: "Continúe"

        val streetInstruction = when {
            text.isNotBlank() && !text.equals(distanceMatch?.value, ignoreCase = true) -> text
            title.isNotBlank() && distanceMatch != null ->
                title.replace(distanceMatch.value, "").trim(' ', '-', '·', '•')
            else -> title
        }.ifBlank { "Siga la ruta activa" }

        val metaSource = listOf(subText, bigText, text).joinToString(" ")
        val durationText = DURATION_REGEX.find(metaSource)?.value.orEmpty()
        val etaTime = ETA_TIME_REGEX.find(metaSource)?.value.orEmpty()
        val etaDisplay = when {
            durationText.isNotBlank() -> durationText
            etaTime.isNotBlank() -> etaTime
            else -> "--"
        }

        val destination = subText
            .split("·", "•", "-")
            .map { it.trim() }
            .lastOrNull { it.length > 2 && !it.contains(":") && !it.endsWith("min", ignoreCase = true) }
            ?: sourceLabel

        val maneuverBitmap = extractLargeBitmap(notification)

        return NavigationState(
            hasActiveRoute = true,
            sourceApp = sourceLabel,
            distanceText = distanceText,
            streetInstruction = streetInstruction,
            etaText = etaDisplay,
            remainingTimeText = etaTime,
            destinationText = destination,
            maneuver = inferManeuver("$title $text $bigText"),
            maneuverBitmap = maneuverBitmap
        )
    }

    private fun parseProjectionMediaCandidate(sbn: StatusBarNotification): NotificationMediaSnapshot? {
        val notification = sbn.notification ?: return null
        val extras = notification.extras ?: return null

        // Skip navigation notifications
        if (notification.category == Notification.CATEGORY_NAVIGATION) return null

        val hasMediaTemplate = extras.containsKey(Notification.EXTRA_MEDIA_SESSION) ||
            notification.category == Notification.CATEGORY_TRANSPORT
        val actions = notification.actions.orEmpty()
        val hasTransportActions = actions.any { act ->
            val t = act.title?.toString()?.lowercase().orEmpty()
            t.contains("play") || t.contains("pause") || t.contains("pausa") ||
                t.contains("next") || t.contains("siguiente") || t.contains("prev")
        }

        if (!hasMediaTemplate && !hasTransportActions) return null

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val artist = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val album = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        if (title.isBlank()) return null

        // Ignore generic connection status notifications
        val lowerTitle = title.lowercase()
        if (lowerTitle.contains("zlink") && artist.isBlank()) return null

        var prevIntent: PendingIntent? = null
        var playPauseIntent: PendingIntent? = null
        var nextIntent: PendingIntent? = null
        var isPlaying = true

        actions.forEachIndexed { idx, action ->
            val label = action.title?.toString()?.lowercase().orEmpty()
            when {
                label.contains("prev") || label.contains("anterior") -> prevIntent = action.actionIntent
                label.contains("next") || label.contains("siguiente") -> nextIntent = action.actionIntent
                label.contains("pause") || label.contains("pausa") -> {
                    playPauseIntent = action.actionIntent
                    isPlaying = true
                }
                label.contains("play") || label.contains("reproduc") -> {
                    playPauseIntent = action.actionIntent
                    isPlaying = false
                }
                else -> {
                    // Positional fallback if action titles are blank icons (0=prev, 1=play/pause, 2=next)
                    if (actions.size >= 3) {
                        when (idx) {
                            0 -> if (prevIntent == null) prevIntent = action.actionIntent
                            1 -> if (playPauseIntent == null) playPauseIntent = action.actionIntent
                            2 -> if (nextIntent == null) nextIntent = action.actionIntent
                        }
                    }
                }
            }
        }

        val sourceLabel = when {
            sbn.packageName == PKG_ZLINK -> "Android Auto / CarPlay"
            sbn.packageName == PKG_ANDROID_AUTO -> "Android Auto"
            sbn.packageName.startsWith(PKG_TOPWAY_BT) -> "Bluetooth Audio"
            else -> "ZLink"
        }

        return NotificationMediaSnapshot(
            packageName = sbn.packageName,
            sourceLabel = sourceLabel,
            title = title,
            artist = artist.ifBlank { sourceLabel },
            album = album,
            artwork = extractLargeBitmap(notification),
            isPlaying = isPlaying,
            prevIntent = prevIntent,
            playPauseIntent = playPauseIntent,
            nextIntent = nextIntent
        )
    }

    private fun extractLargeBitmap(notification: Notification): Bitmap? {
        return try {
            val icon: Icon? = notification.getLargeIcon()
            val drawable = icon?.loadDrawable(this) ?: return null
            if (drawable is BitmapDrawable && drawable.bitmap != null) {
                drawable.bitmap
            } else {
                val w = drawable.intrinsicWidth.coerceIn(64, 256)
                val h = drawable.intrinsicHeight.coerceIn(64, 256)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                drawable.setBounds(0, 0, canvas.width, canvas.height)
                drawable.draw(canvas)
                bmp
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun containsNavigationKeywords(text: String): Boolean {
        val l = text.lowercase()
        return l.contains("gira") || l.contains("incorp") || l.contains("glorieta") ||
            l.contains("rotonda") || l.contains("contin") || l.contains("salida") ||
            l.contains("turn ") || l.contains("merge") || l.contains("head ") ||
            l.contains("roundabout") || l.contains("av.") || l.contains("blvd")
    }

    private fun inferManeuver(text: String): ManeuverDirection {
        val lower = text.lowercase()
        return when {
            lower.contains("glorieta") || lower.contains("rotonda") || lower.contains("roundabout") ->
                ManeuverDirection.ROUNDABOUT
            lower.contains("vuelta en u") || lower.contains("retorno") || lower.contains("u-turn") ->
                ManeuverDirection.UTURN
            lower.contains("incorp") || lower.contains("merge") ->
                ManeuverDirection.MERGE
            lower.contains("llegado") || lower.contains("destino") || lower.contains("arrived") ->
                ManeuverDirection.ARRIVE
            lower.contains("ligeramente a la izquierda") || lower.contains("mantente a la izquierda") ||
                lower.contains("slight left") || lower.contains("keep left") ->
                ManeuverDirection.SLIGHT_LEFT
            lower.contains("ligeramente a la derecha") || lower.contains("mantente a la derecha") ||
                lower.contains("slight right") || lower.contains("keep right") ->
                ManeuverDirection.SLIGHT_RIGHT
            lower.contains("izquierda") || lower.contains("left") ->
                ManeuverDirection.TURN_LEFT
            lower.contains("derecha") || lower.contains("right") ->
                ManeuverDirection.TURN_RIGHT
            else -> ManeuverDirection.STRAIGHT
        }
    }

    private fun resolveAppLabel(pkg: String): String {
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            "Navegación"
        }
    }
}
