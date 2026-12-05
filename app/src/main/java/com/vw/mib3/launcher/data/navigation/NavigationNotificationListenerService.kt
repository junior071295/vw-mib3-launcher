package com.vw.mib3.launcher.data.navigation

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/**
 * Extracts live turn-by-turn navigation guidance from Google Maps and Waze notifications
 * and feeds NavigationRepository for the cluster-style navigation card.
 */
class NavigationNotificationListenerService : NotificationListenerService() {

    companion object {
        private const val TAG = "NavNotificationListener"
        const val PKG_GOOGLE_MAPS = "com.google.android.apps.maps"
        const val PKG_WAZE = "com.waze"

        private val DISTANCE_REGEX = Regex(
            """(\d+(?:[.,]\d+)?\s*(?:km|m|mi|ft))""",
            RegexOption.IGNORE_CASE
        )
        private val ETA_TIME_REGEX = Regex("""(\d{1,2}:\d{2}(?:\s*[ap]\.?m\.?)?)""", RegexOption.IGNORE_CASE)
        private val DURATION_REGEX = Regex("""(\d+\s*(?:h|hr|hrs|min|m)\b(?:\s*\d+\s*min)?)""", RegexOption.IGNORE_CASE)

        fun isPermissionGranted(context: Context): Boolean {
            val enabledListeners = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ).orEmpty()
            val expected = ComponentName(
                context,
                NavigationNotificationListenerService::class.java
            ).flattenToString()
            return enabledListeners.contains(expected) ||
                enabledListeners.contains(context.packageName)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.i(TAG, "NotificationListenerService connected")
        NavigationRepository.setListenerConnected(true)
        try {
            activeNotifications?.forEach { parseIfNavigation(it) }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to inspect initial active notifications", e)
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        NavigationRepository.setListenerConnected(false)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        parseIfNavigation(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == PKG_GOOGLE_MAPS || sbn.packageName == PKG_WAZE) {
            val stillActive = try {
                activeNotifications?.any {
                    (it.packageName == PKG_GOOGLE_MAPS || it.packageName == PKG_WAZE) &&
                        it.isOngoing
                } ?: false
            } catch (_: Exception) {
                false
            }
            if (!stillActive) {
                NavigationRepository.clearLiveNavigation()
            }
        }
    }

    private fun parseIfNavigation(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (pkg != PKG_GOOGLE_MAPS && pkg != PKG_WAZE) return

        val notification = sbn.notification ?: return
        val extras = notification.extras ?: return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()

        val combined = listOf(title, text, subText, bigText).filter { it.isNotBlank() }.joinToString(" · ")
        if (combined.isBlank()) return

        // Ignore non-navigation promos or review notifications from Maps
        val isNavCategory = notification.category == Notification.CATEGORY_NAVIGATION || sbn.isOngoing
        if (!isNavCategory && DISTANCE_REGEX.find(combined) == null) return

        val sourceLabel = if (pkg == PKG_WAZE) "Waze" else "Google Maps"

        val distanceMatch = DISTANCE_REGEX.find(title) ?: DISTANCE_REGEX.find(text)
        val distanceText = distanceMatch?.value?.let {
            if (it.startsWith("En ", ignoreCase = true)) it else "En $it"
        } ?: "Continúe"

        // Derive clean street instruction
        val rawInstruction = when {
            text.isNotBlank() && !text.equals(distanceMatch?.value, ignoreCase = true) -> text
            title.isNotBlank() && distanceMatch != null -> title.replace(distanceMatch.value, "").trim(' ', '-', '·', '•')
            else -> title
        }.ifBlank { "Siga la ruta activa" }

        // Extract ETA & remaining duration from subText or combined metadata
        val metaSource = listOf(subText, bigText, text).joinToString(" ")
        val etaText = ETA_TIME_REGEX.find(metaSource)?.value ?: "--:--"
        val durationText = DURATION_REGEX.find(metaSource)?.value ?: "En ruta"

        val destination = subText
            .split("·", "•", "-")
            .map { it.trim() }
            .lastOrNull { it.length > 2 && !it.contains(":") && !it.endsWith("min", ignoreCase = true) }
            ?: if (pkg == PKG_WAZE) "Destino Waze" else "Destino Google Maps"

        val maneuver = inferManeuver("$title $text $bigText")

        NavigationRepository.updateLiveNavigation(
            NavigationState(
                isLiveRoute = true,
                sourceApp = sourceLabel,
                distanceText = distanceText,
                streetInstruction = rawInstruction,
                etaText = etaText,
                remainingTimeText = durationText,
                destinationText = destination,
                maneuver = maneuver
            )
        )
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
            lower.contains("ligeramente a la izquierda") || lower.contains("mantente a la izquierda") || lower.contains("slight left") || lower.contains("keep left") ->
                ManeuverDirection.SLIGHT_LEFT
            lower.contains("ligeramente a la derecha") || lower.contains("mantente a la derecha") || lower.contains("slight right") || lower.contains("keep right") ->
                ManeuverDirection.SLIGHT_RIGHT
            lower.contains("izquierda") || lower.contains("left") ->
                ManeuverDirection.TURN_LEFT
            lower.contains("derecha") || lower.contains("right") ->
                ManeuverDirection.TURN_RIGHT
            else -> ManeuverDirection.STRAIGHT
        }
    }
}
