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
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RemoteViews
import android.widget.TextView
import com.vw.mib3.launcher.data.navigation.ManeuverDirection
import com.vw.mib3.launcher.data.navigation.NavigationRepository
import com.vw.mib3.launcher.data.navigation.NavigationState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared state bridge for ZLink / Android Auto / CarPlay / Bluetooth media & navigation
 * coming from either MediaNotificationListener or TopwayProjectionReceiver broadcasts.
 */
object ProjectionMediaBridge {
    private val _notificationMedia = MutableStateFlow<NotificationMediaSnapshot?>(null)
    val notificationMedia: StateFlow<NotificationMediaSnapshot?> = _notificationMedia.asStateFlow()

    private val _bridgeDebug = MutableStateFlow("Bridge: sin eventos de ZLink/Notificaciones aún")
    val bridgeDebug: StateFlow<String> = _bridgeDebug.asStateFlow()

    fun update(snapshot: NotificationMediaSnapshot?) {
        _notificationMedia.value = snapshot
    }

    fun updateDebug(message: String) {
        _bridgeDebug.value = message
    }
}

/**
 * Unified NotificationListenerService handling priority-based extraction for:
 *
 * 1. NAVIGATION:
 *    - Priority 1: ZLink / Android Auto / CarPlay (`zlink`, `carlink`, `speedplay`, `gearhead`)
 *    - Priority 2: System navigation apps (`com.google.android.apps.maps`, `com.waze`, `CATEGORY_NAVIGATION`)
 *    - Supports Android 10 custom RemoteViews extraction (critical for Google Maps / Waze / ZLink on API 29!).
 *
 * 2. NOW PLAYING:
 *    - Bridges ZLink / projection media notifications into ProjectionMediaBridge and enables
 *      MediaSessionManager.getActiveSessions(...) access.
 */
class MediaNotificationListener : NotificationListenerService() {

    companion object {
        private const val TAG = "MediaNotificationListener"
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

        fun requestRebindIfPermitted(context: Context) {
            if (!isPermissionGranted(context)) return
            try {
                requestRebind(ComponentName(context, MediaNotificationListener::class.java))
            } catch (_: Exception) {
            }
        }

        fun isProjectionPackage(pkg: String): Boolean {
            val l = pkg.lowercase()
            return l.contains("zlink") ||
                l.contains("carlink") ||
                l.contains("speedplay") ||
                l.contains("projection.gearhead") ||
                l.startsWith("com.tw.bt") ||
                l.contains("btmusic")
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.i(TAG, "MediaNotificationListener connected")
        NavigationRepository.setListenerConnected(true)
        ProjectionMediaBridge.updateDebug("Listener: conectado")
        recomputeAllActiveNotifications()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        NavigationRepository.setListenerConnected(false)
        ProjectionMediaBridge.update(null)
        ProjectionMediaBridge.updateDebug("Listener: desconectado")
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
        val zlinkNav = active
            .filter { isProjectionPackage(it.packageName) }
            .firstNotNullOfOrNull { parseNavigationCandidate(it, isProjection = true) }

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
            // Only clear if the current live route came from a notification (don't wipe active ZLink broadcast nav)
            val currentNav = NavigationRepository.navigationState.value
            if (currentNav.hasActiveRoute && !currentNav.sourceApp.contains("Broadcast", ignoreCase = true)) {
                NavigationRepository.clearLiveNavigation()
            }
        }

        // --- 2. PROJECTION / ZLINK MEDIA NOTIFICATION BRIDGE ---
        val zlinkMedia = active
            .filter { isProjectionPackage(it.packageName) }
            .firstNotNullOfOrNull { parseProjectionMediaCandidate(it) }

        if (zlinkMedia != null) {
            ProjectionMediaBridge.update(zlinkMedia)
        }

        val pkgsSummary = active.map { it.packageName }.distinct().take(4).joinToString(", ")
        ProjectionMediaBridge.updateDebug(
            "Listener OK | notifs=${active.size} [$pkgsSummary] | nav=${resolvedNav?.sourceApp ?: "none"}"
        )
    }

    private fun parseNavigationCandidate(
        sbn: StatusBarNotification,
        isProjection: Boolean
    ): NavigationState? {
        val notification = sbn.notification ?: return null
        val extras = notification.extras

        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()

        // Extract Android 10 custom RemoteViews text lines (Google Maps / Waze / ZLink often use RemoteViews!)
        val rvExtraction = extractFromRemoteViews(notification)
        val allTexts = buildList {
            if (title.isNotBlank()) add(title)
            if (text.isNotBlank()) add(text)
            if (subText.isNotBlank()) add(subText)
            if (bigText.isNotBlank()) add(bigText)
            rvExtraction.texts.forEach { t ->
                if (t.isNotBlank() && none { it.equals(t, ignoreCase = true) }) add(t)
            }
        }

        val combined = allTexts.joinToString(" · ")
        if (combined.isBlank()) return null

        val hasDistance = DISTANCE_REGEX.find(combined) != null
        val hasNavKeywords = containsNavigationKeywords(combined)
        val isNavCategory = notification.category == Notification.CATEGORY_NAVIGATION

        if (isProjection) {
            if (!isNavCategory && !hasDistance && !hasNavKeywords) return null
        } else {
            if (!isNavCategory && !sbn.isOngoing && !hasDistance) return null
            if (!hasDistance && !hasNavKeywords && !isNavCategory) return null
        }

        val sourceLabel = when {
            sbn.packageName.contains("zlink", ignoreCase = true) -> "Android Auto / CarPlay"
            sbn.packageName.contains("gearhead", ignoreCase = true) -> "Android Auto"
            sbn.packageName == PKG_WAZE -> "Waze"
            sbn.packageName == PKG_GOOGLE_MAPS -> "Google Maps"
            else -> resolveAppLabel(sbn.packageName)
        }

        val distanceMatch = allTexts.firstNotNullOfOrNull { DISTANCE_REGEX.find(it) }
        val distanceText = distanceMatch?.value?.let {
            if (it.startsWith("En ", ignoreCase = true)) it else "En $it"
        } ?: "Continúe"

        // Find the cleanest street/instruction line (excluding pure distance/ETA lines)
        val streetInstruction = allTexts.firstOrNull { line ->
            val cleaned = distanceMatch?.let { line.replace(it.value, "").trim(' ', '-', '·', '•') } ?: line
            cleaned.length >= 3 &&
                !cleaned.matches(Regex("""^\d+\s*(min|h|hr|km|m)$""", RegexOption.IGNORE_CASE)) &&
                !cleaned.contains("Exit navigation", ignoreCase = true) &&
                !cleaned.contains("Salir de la navegación", ignoreCase = true)
        }?.let { line ->
            if (distanceMatch != null && line.contains(distanceMatch.value)) {
                val stripped = line.replace(distanceMatch.value, "").trim(' ', '-', '·', '•')
                stripped.ifBlank { line }
            } else {
                line
            }
        } ?: "Siga la ruta activa"

        val durationText = DURATION_REGEX.find(combined)?.value.orEmpty()
        val etaTime = ETA_TIME_REGEX.find(combined)?.value.orEmpty()
        val etaDisplay = when {
            durationText.isNotBlank() -> durationText
            etaTime.isNotBlank() -> etaTime
            else -> "--"
        }

        val destination = allTexts
            .flatMap { it.split("·", "•", "-") }
            .map { it.trim() }
            .lastOrNull {
                it.length > 2 &&
                    !it.contains(":") &&
                    !it.endsWith("min", ignoreCase = true) &&
                    !it.equals(streetInstruction, ignoreCase = true) &&
                    DISTANCE_REGEX.find(it) == null
            } ?: sourceLabel

        val maneuverBitmap = extractLargeBitmap(notification) ?: rvExtraction.primaryBitmap

        return NavigationState(
            hasActiveRoute = true,
            sourceApp = sourceLabel,
            distanceText = distanceText,
            streetInstruction = streetInstruction,
            etaText = etaDisplay,
            remainingTimeText = etaTime,
            destinationText = destination,
            maneuver = inferManeuver(combined),
            maneuverBitmap = maneuverBitmap
        )
    }

    private fun parseProjectionMediaCandidate(sbn: StatusBarNotification): NotificationMediaSnapshot? {
        val notification = sbn.notification ?: return null
        val extras = notification.extras

        if (notification.category == Notification.CATEGORY_NAVIGATION) return null

        val hasMediaTemplate = (extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true) ||
            notification.category == Notification.CATEGORY_TRANSPORT
        val actions = notification.actions.orEmpty()
        val hasTransportActions = actions.any { act ->
            val t = act.title?.toString()?.lowercase().orEmpty()
            t.contains("play") || t.contains("pause") || t.contains("pausa") ||
                t.contains("next") || t.contains("siguiente") || t.contains("prev")
        }

        val rv = extractFromRemoteViews(notification)
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            .ifBlank { rv.texts.getOrNull(0).orEmpty() }
        val artist = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            .ifBlank { rv.texts.getOrNull(1).orEmpty() }
        val album = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()

        if (!hasMediaTemplate && !hasTransportActions && artist.isBlank()) return null
        if (title.isBlank()) return null

        val lowerTitle = title.lowercase()
        if ((lowerTitle.contains("zlink") || lowerTitle.contains("connected") || lowerTitle.contains("conectado")) &&
            artist.isBlank()
        ) {
            return null
        }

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
            sbn.packageName.contains("zlink", ignoreCase = true) -> "Android Auto / CarPlay"
            sbn.packageName.contains("gearhead", ignoreCase = true) -> "Android Auto"
            sbn.packageName.startsWith("com.tw.bt", ignoreCase = true) -> "Bluetooth Audio"
            else -> "ZLink"
        }

        return NotificationMediaSnapshot(
            packageName = sbn.packageName,
            sourceLabel = sourceLabel,
            title = title,
            artist = artist.ifBlank { sourceLabel },
            album = album,
            artwork = extractLargeBitmap(notification) ?: rv.primaryBitmap,
            isPlaying = isPlaying,
            prevIntent = prevIntent,
            playPauseIntent = playPauseIntent,
            nextIntent = nextIntent
        )
    }

    private data class RemoteViewsData(
        val texts: List<String> = emptyList(),
        val primaryBitmap: Bitmap? = null
    )

    @Suppress("DEPRECATION")
    private fun extractFromRemoteViews(notification: Notification): RemoteViewsData {
        val remoteViews: RemoteViews = notification.bigContentView ?: notification.contentView
            ?: return RemoteViewsData()

        return try {
            val container = FrameLayout(this)
            val inflated = remoteViews.apply(this, container)
            val texts = mutableListOf<String>()
            var bitmap: Bitmap? = null

            fun traverse(view: View) {
                when (view) {
                    is TextView -> {
                        val str = view.text?.toString()?.trim().orEmpty()
                        if (str.isNotBlank()) texts += str
                    }
                    is ImageView -> {
                        if (bitmap == null) {
                            val d = view.drawable
                            if (d is BitmapDrawable && d.bitmap != null && d.bitmap.width >= 32) {
                                bitmap = d.bitmap
                            }
                        }
                    }
                    is ViewGroup -> {
                        for (i in 0 until view.childCount) {
                            traverse(view.getChildAt(i))
                        }
                    }
                }
            }

            traverse(inflated)
            RemoteViewsData(texts = texts, primaryBitmap = bitmap)
        } catch (_: Throwable) {
            RemoteViewsData()
        }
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
            l.contains("roundabout") || l.contains("av.") || l.contains("blvd") ||
            l.contains("calle ") || l.contains("hacia ")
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
