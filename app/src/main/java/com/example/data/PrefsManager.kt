package com.example.data

import android.content.Context
import android.content.SharedPreferences
import com.example.model.ConnectedSite
import com.example.network.ApiClient
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.Calendar
import java.util.Locale
import java.util.UUID

/**
 * Centralized SharedPreferences manager supporting MULTIPLE WordPress WooCommerce websites,
 * per-site secret keys, per-site lastSeenOrderId tracking, active website filter ("ALL" or specific site),
 * and customizable Full-Screen Alert & Notification settings.
 */
class PrefsManager(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    init {
        migrateLegacySingleSiteIfNeeded()
    }

    /**
     * Automatically migrates any single-site credentials from earlier versions into the multi-site list.
     */
    private fun migrateLegacySingleSiteIfNeeded() {
        val rawSitesJson = prefs.getString(KEY_CONNECTED_SITES_JSON, null)
        if (!rawSitesJson.isNullOrBlank()) return

        val legacyUrl = prefs.getString(KEY_SITE_URL, "").orEmpty()
        val legacyKey = prefs.getString(KEY_SECRET_KEY, "").orEmpty()
        if (legacyUrl.isNotBlank() && legacyKey.isNotBlank()) {
            val normalizedUrl = normalizeBaseUrl(legacyUrl)
            val legacyName = prefs.getString(KEY_SITE_NAME, "").orEmpty().ifBlank { "My Shop" }
            val legacyLastSeen = prefs.getInt(KEY_LAST_SEEN_ORDER_ID, 0)
            val legacyStatuses = parseStatusesJson(prefs.getString(KEY_AVAILABLE_STATUSES, null))

            val migratedSite = ConnectedSite(
                siteUrl = normalizedUrl,
                secretKey = legacyKey.trim(),
                siteName = legacyName,
                lastSeenOrderId = legacyLastSeen,
                availableStatuses = legacyStatuses
            )
            saveConnectedSitesList(listOf(migratedSite))
        }
    }

    // ---------------- Multi-Website Management ----------------

    fun getConnectedSites(): List<ConnectedSite> {
        val json = prefs.getString(KEY_CONNECTED_SITES_JSON, null)
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val type = object : TypeToken<List<ConnectedSite>>() {}.type
            gson.fromJson<List<ConnectedSite>>(json, type).orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveConnectedSitesList(sites: List<ConnectedSite>) {
        prefs.edit().putString(KEY_CONNECTED_SITES_JSON, gson.toJson(sites)).apply()
    }

    fun getSiteByUrl(url: String): ConnectedSite? {
        val normalized = normalizeBaseUrl(url)
        return getConnectedSites().firstOrNull {
            normalizeBaseUrl(it.siteUrl).equals(normalized, ignoreCase = true)
        }
    }

    /**
     * Which website filter is currently active on the Dashboard:
     * - [SITE_FILTER_ALL] ("__ALL_SITES__") shows orders from all connected websites combined.
     * - Or a specific normalized `siteUrl` to view orders from one website only.
     */
    var activeSiteFilter: String
        get() = prefs.getString(KEY_ACTIVE_SITE_FILTER, SITE_FILTER_ALL).orEmpty()
            .ifBlank { SITE_FILTER_ALL }
        set(value) = prefs.edit().putString(KEY_ACTIVE_SITE_FILTER, value).apply()

    /**
     * Adds a new website or updates an existing website with the same normalized URL.
     */
    fun addOrUpdateSite(
        url: String,
        key: String,
        shopName: String = "",
        latestOrderId: Int = 0,
        statuses: Map<String, String> = emptyMap(),
        steadfastConfigured: Boolean? = null,
        pathaoConfigured: Boolean? = null
    ): ConnectedSite {
        val normalizedUrl = normalizeBaseUrl(url)
        val trimmedKey = key.trim()
        val currentList = getConnectedSites().toMutableList()

        val existingIndex = currentList.indexOfFirst {
            normalizeBaseUrl(it.siteUrl).equals(normalizedUrl, ignoreCase = true)
        }

        val existingSite = if (existingIndex >= 0) currentList[existingIndex] else null

        val mergedName = shopName.trim().ifBlank {
            existingSite?.siteName?.takeIf { it.isNotBlank() }
                ?: normalizedUrl.removePrefix("https://").removePrefix("http://").trimEnd('/')
        }
        val mergedLastSeen = when {
            latestOrderId > 0 && existingSite != null -> maxOf(existingSite.lastSeenOrderId, latestOrderId)
            latestOrderId > 0 -> latestOrderId
            existingSite != null -> existingSite.lastSeenOrderId
            else -> 0
        }
        val mergedStatuses = if (statuses.isNotEmpty()) {
            statuses
        } else {
            existingSite?.availableStatuses?.takeIf { it.isNotEmpty() } ?: defaultStatuses()
        }
        val mergedSteadfast = steadfastConfigured ?: existingSite?.steadfastConfigured ?: true
        val mergedPathao = pathaoConfigured ?: existingSite?.pathaoConfigured ?: true

        val updatedSite = ConnectedSite(
            siteUrl = normalizedUrl,
            secretKey = trimmedKey,
            siteName = mergedName,
            lastSeenOrderId = mergedLastSeen,
            availableStatuses = mergedStatuses,
            steadfastConfigured = mergedSteadfast,
            pathaoConfigured = mergedPathao
        )

        if (existingIndex >= 0) {
            currentList[existingIndex] = updatedSite
        } else {
            currentList.add(updatedSite)
        }

        saveConnectedSitesList(currentList)

        // Keep legacy keys in sync with the most recently added/updated site
        prefs.edit()
            .putString(KEY_SITE_URL, normalizedUrl)
            .putString(KEY_SECRET_KEY, trimmedKey)
            .putString(KEY_SITE_NAME, mergedName)
            .putInt(KEY_LAST_SEEN_ORDER_ID, mergedLastSeen)
            .apply()

        ApiClient.reset()
        return updatedSite
    }

    fun updateSiteMetadata(
        siteUrl: String,
        shopName: String? = null,
        latestOrderId: Int? = null,
        statuses: Map<String, String>? = null,
        steadfastConfigured: Boolean? = null,
        pathaoConfigured: Boolean? = null
    ) {
        val normalizedUrl = normalizeBaseUrl(siteUrl)
        val currentList = getConnectedSites().toMutableList()
        val idx = currentList.indexOfFirst {
            normalizeBaseUrl(it.siteUrl).equals(normalizedUrl, ignoreCase = true)
        }
        if (idx < 0) return

        val current = currentList[idx]
        val newName = shopName?.trim()?.takeIf { it.isNotBlank() } ?: current.siteName
        val newLastSeen = if (latestOrderId != null && latestOrderId > current.lastSeenOrderId) {
            latestOrderId
        } else {
            current.lastSeenOrderId
        }
        val newStatuses = if (!statuses.isNullOrEmpty()) statuses else current.availableStatuses
        val newSteadfast = steadfastConfigured ?: current.steadfastConfigured
        val newPathao = pathaoConfigured ?: current.pathaoConfigured

        currentList[idx] = current.copy(
            siteName = newName,
            lastSeenOrderId = newLastSeen,
            availableStatuses = newStatuses,
            steadfastConfigured = newSteadfast,
            pathaoConfigured = newPathao
        )
        saveConnectedSitesList(currentList)
    }

    fun getSiteLastSeenOrderId(siteUrl: String): Int {
        return getSiteByUrl(siteUrl)?.lastSeenOrderId ?: 0
    }

    fun setSiteLastSeenOrderId(siteUrl: String, orderId: Int) {
        val normalizedUrl = normalizeBaseUrl(siteUrl)
        val currentList = getConnectedSites().toMutableList()
        val idx = currentList.indexOfFirst {
            normalizeBaseUrl(it.siteUrl).equals(normalizedUrl, ignoreCase = true)
        }
        if (idx < 0) return
        currentList[idx] = currentList[idx].copy(lastSeenOrderId = orderId)
        saveConnectedSitesList(currentList)
    }

    /**
     * Removes a single website from the connected websites list.
     */
    fun removeSite(siteUrl: String) {
        val normalizedUrl = normalizeBaseUrl(siteUrl)
        val updated = getConnectedSites().filterNot {
            normalizeBaseUrl(it.siteUrl).equals(normalizedUrl, ignoreCase = true)
        }
        saveConnectedSitesList(updated)

        if (activeSiteFilter.equals(normalizedUrl, ignoreCase = true)) {
            activeSiteFilter = SITE_FILTER_ALL
        }
        ApiClient.reset()
    }

    // ---------------- Backward-Compatible Properties (Active or Primary Site) ----------------

    private fun resolvePrimaryOrActiveSite(): ConnectedSite? {
        val sites = getConnectedSites()
        if (sites.isEmpty()) return null
        val filter = activeSiteFilter
        if (filter != SITE_FILTER_ALL) {
            sites.firstOrNull { normalizeBaseUrl(it.siteUrl).equals(filter, ignoreCase = true) }
                ?.let { return it }
        }
        return sites.first()
    }

    var siteUrl: String
        get() = resolvePrimaryOrActiveSite()?.siteUrl
            ?: prefs.getString(KEY_SITE_URL, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_SITE_URL, normalizeBaseUrl(value)).apply()

    var secretKey: String
        get() = resolvePrimaryOrActiveSite()?.secretKey
            ?: prefs.getString(KEY_SECRET_KEY, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_SECRET_KEY, value.trim()).apply()

    var siteName: String
        get() = resolvePrimaryOrActiveSite()?.displayName
            ?: prefs.getString(KEY_SITE_NAME, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_SITE_NAME, value.trim()).apply()

    var lastSeenOrderId: Int
        get() = resolvePrimaryOrActiveSite()?.lastSeenOrderId
            ?: prefs.getInt(KEY_LAST_SEEN_ORDER_ID, 0)
        set(value) {
            val target = resolvePrimaryOrActiveSite()
            if (target != null) {
                setSiteLastSeenOrderId(target.siteUrl, value)
            }
            prefs.edit().putInt(KEY_LAST_SEEN_ORDER_ID, value).apply()
        }

    fun isConnected(): Boolean {
        return getConnectedSites().isNotEmpty()
    }

    fun saveConnection(url: String, key: String, shopName: String = "", latestOrderId: Int = 0) {
        addOrUpdateSite(
            url = url,
            key = key,
            shopName = shopName,
            latestOrderId = latestOrderId
        )
    }

    fun saveAvailableStatuses(statuses: Map<String, String>) {
        if (statuses.isEmpty()) return
        val json = gson.toJson(statuses)
        prefs.edit().putString(KEY_AVAILABLE_STATUSES, json).apply()
        resolvePrimaryOrActiveSite()?.let { site ->
            updateSiteMetadata(site.siteUrl, statuses = statuses)
        }
    }

    fun getAvailableStatuses(forSiteUrl: String? = null): LinkedHashMap<String, String> {
        if (!forSiteUrl.isNullOrBlank()) {
            val siteStatuses = getSiteByUrl(forSiteUrl)?.availableStatuses
            if (!siteStatuses.isNullOrEmpty()) {
                return LinkedHashMap(siteStatuses)
            }
        }

        // Merge available statuses across all connected websites
        val merged = LinkedHashMap<String, String>()
        for (site in getConnectedSites()) {
            for ((k, v) in site.availableStatuses) {
                if (k.isNotBlank() && v.isNotBlank()) {
                    merged[k] = v
                }
            }
        }
        if (merged.isNotEmpty()) return merged

        return parseStatusesJson(prefs.getString(KEY_AVAILABLE_STATUSES, null))
    }

    private fun parseStatusesJson(json: String?): LinkedHashMap<String, String> {
        if (json.isNullOrBlank()) return defaultStatuses()
        return try {
            val type = object : TypeToken<LinkedHashMap<String, String>>() {}.type
            val parsed: LinkedHashMap<String, String>? = gson.fromJson(json, type)
            if (parsed.isNullOrEmpty()) defaultStatuses() else parsed
        } catch (_: Exception) {
            defaultStatuses()
        }
    }

    fun clearConnection() {
        prefs.edit()
            .remove(KEY_CONNECTED_SITES_JSON)
            .remove(KEY_ACTIVE_SITE_FILTER)
            .remove(KEY_SITE_URL)
            .remove(KEY_SECRET_KEY)
            .remove(KEY_SITE_NAME)
            .remove(KEY_LAST_SEEN_ORDER_ID)
            .remove(KEY_AVAILABLE_STATUSES)
            .apply()
        ApiClient.reset()
    }

    // ---------------- Notification & Full-Screen Alert Settings ----------------

    var fullScreenAlertEnabled: Boolean
        get() = prefs.getBoolean(KEY_FULLSCREEN_ALERT_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_FULLSCREEN_ALERT_ENABLED, value).apply()

    var alertSoundType: String
        get() = prefs.getString(KEY_ALERT_SOUND_TYPE, SOUND_TYPE_NOTIFICATION).orEmpty()
            .ifBlank { SOUND_TYPE_NOTIFICATION }
        set(value) = prefs.edit().putString(KEY_ALERT_SOUND_TYPE, value).apply()

    var loopAlertSound: Boolean
        get() = prefs.getBoolean(KEY_LOOP_ALERT_SOUND, false)
        set(value) = prefs.edit().putBoolean(KEY_LOOP_ALERT_SOUND, value).apply()

    var vibrationEnabled: Boolean
        get() = prefs.getBoolean(KEY_VIBRATION_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_VIBRATION_ENABLED, value).apply()

    var pollIntervalSeconds: Int
        get() = prefs.getInt(KEY_POLL_INTERVAL_SECONDS, 30).coerceIn(15, 300)
        set(value) = prefs.edit().putInt(KEY_POLL_INTERVAL_SECONDS, value.coerceIn(15, 300)).apply()

    // ---------------- Push Notifications, Background Check (Default OFF) & Sleep ----------------

    /**
     * Primary real-time order alerts via Firebase Cloud Messaging (FCM Push).
     */
    var pushNotificationsEnabled: Boolean
        get() = prefs.getBoolean(KEY_PUSH_NOTIFICATIONS_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_PUSH_NOTIFICATIONS_ENABLED, value).apply()

    /**
     * When Push Notification hits its daily server limit or fails, automatically turn ON
     * the local Background Order Monitor (or alert the merchant immediately).
     */
    var autoFallbackToLocalCheck: Boolean
        get() = prefs.getBoolean(KEY_AUTO_FALLBACK_LOCAL_CHECK, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_FALLBACK_LOCAL_CHECK, value).apply()

    var fcmToken: String
        get() = prefs.getString(KEY_FCM_TOKEN, "").orEmpty().trim()
        set(value) = prefs.edit().putString(KEY_FCM_TOKEN, value.trim()).apply()

    val deviceId: String
        get() {
            val existing = prefs.getString(KEY_DEVICE_ID, "").orEmpty().trim()
            if (existing.isNotEmpty()) return existing
            val generated = "qo_${UUID.randomUUID().toString().replace("-", "").take(16)}"
            prefs.edit().putString(KEY_DEVICE_ID, generated).apply()
            return generated
        }

    var pushLimitReached: Boolean
        get() = prefs.getBoolean(KEY_PUSH_LIMIT_REACHED, false)
        set(value) = prefs.edit().putBoolean(KEY_PUSH_LIMIT_REACHED, value).apply()

    var pushLimitMessage: String
        get() = prefs.getString(KEY_PUSH_LIMIT_MESSAGE, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_PUSH_LIMIT_MESSAGE, value).apply()

    var pushLimitBannerDismissed: Boolean
        get() = prefs.getBoolean(KEY_PUSH_LIMIT_BANNER_DISMISSED, false)
        set(value) = prefs.edit().putBoolean(KEY_PUSH_LIMIT_BANNER_DISMISSED, value).apply()

    fun recordPushLimitReached(message: String) {
        val clean = message.trim().ifEmpty {
            "Daily Push Notification limit reached. Enable Local Background Check so you never miss an order."
        }
        prefs.edit()
            .putBoolean(KEY_PUSH_LIMIT_REACHED, true)
            .putString(KEY_PUSH_LIMIT_MESSAGE, clean)
            .putBoolean(KEY_PUSH_LIMIT_BANNER_DISMISSED, false)
            .apply()
    }

    fun clearPushLimitReached() {
        if (!pushLimitReached && pushLimitMessage.isEmpty()) return
        prefs.edit()
            .putBoolean(KEY_PUSH_LIMIT_REACHED, false)
            .remove(KEY_PUSH_LIMIT_MESSAGE)
            .putBoolean(KEY_PUSH_LIMIT_BANNER_DISMISSED, false)
            .apply()
    }

    /**
     * Master switch for 24/7 Background Order Monitoring (Polling).
     * OFF by default when Push Notifications handle real-time alerts; can be enabled manually
     * or automatically as a fallback if Push hits its daily limit.
     */
    var backgroundMonitorEnabled: Boolean
        get() = prefs.getBoolean(KEY_BACKGROUND_MONITOR_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_BACKGROUND_MONITOR_ENABLED, value).apply()

    /**
     * Optional Night Sleep Schedule: automatically pauses background checks & alerts during configured sleep hours.
     */
    var sleepScheduleEnabled: Boolean
        get() = prefs.getBoolean(KEY_SLEEP_SCHEDULE_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_SLEEP_SCHEDULE_ENABLED, value).apply()

    /**
     * Sleep start time in minutes from midnight (default 23:00 = 1380 -> 11:00 PM).
     */
    var sleepStartMinutes: Int
        get() = prefs.getInt(KEY_SLEEP_START_MINUTES, DEFAULT_SLEEP_START_MINUTES).coerceIn(0, 1439)
        set(value) = prefs.edit().putInt(KEY_SLEEP_START_MINUTES, value.coerceIn(0, 1439)).apply()

    /**
     * Sleep end / wake-up time in minutes from midnight (default 07:00 = 420 -> 7:00 AM).
     */
    var sleepEndMinutes: Int
        get() = prefs.getInt(KEY_SLEEP_END_MINUTES, DEFAULT_SLEEP_END_MINUTES).coerceIn(0, 1439)
        set(value) = prefs.edit().putInt(KEY_SLEEP_END_MINUTES, value.coerceIn(0, 1439)).apply()

    /**
     * Returns true if Night Sleep Schedule is enabled and the current local time falls inside the sleep window.
     */
    fun isInSleepWindow(now: Calendar = Calendar.getInstance()): Boolean {
        if (!sleepScheduleEnabled) return false
        val currentMinutes = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val start = sleepStartMinutes
        val end = sleepEndMinutes
        if (start == end) return false
        return if (start < end) {
            currentMinutes in start until end
        } else {
            // Overnight span (e.g., 11:00 PM -> 7:00 AM)
            currentMinutes >= start || currentMinutes < end
        }
    }

    fun getSleepWindowSummary(): String {
        return "${formatMinutesOfDay(sleepStartMinutes)} – ${formatMinutesOfDay(sleepEndMinutes)}"
    }

    private fun defaultStatuses(): LinkedHashMap<String, String> = linkedMapOf(
        "processing" to "Processing",
        "on-hold" to "On hold",
        "completed" to "Completed",
        "cancelled" to "Cancelled"
    )

    companion object {
        private const val PREFS_NAME = "orderflow_wc_prefs"
        private const val KEY_CONNECTED_SITES_JSON = "connected_sites_json"
        private const val KEY_ACTIVE_SITE_FILTER = "active_site_filter"

        private const val KEY_SITE_URL = "site_url"
        private const val KEY_SECRET_KEY = "secret_key"
        private const val KEY_SITE_NAME = "site_name"
        private const val KEY_LAST_SEEN_ORDER_ID = "last_seen_order_id"
        private const val KEY_AVAILABLE_STATUSES = "available_statuses"

        private const val KEY_FULLSCREEN_ALERT_ENABLED = "fullscreen_alert_enabled"
        private const val KEY_ALERT_SOUND_TYPE = "alert_sound_type_v2"
        private const val KEY_LOOP_ALERT_SOUND = "loop_alert_sound_v2"
        private const val KEY_VIBRATION_ENABLED = "vibration_enabled"
        private const val KEY_POLL_INTERVAL_SECONDS = "poll_interval_seconds"
        private const val KEY_BACKGROUND_MONITOR_ENABLED = "background_monitor_enabled_v2"
        private const val KEY_PUSH_NOTIFICATIONS_ENABLED = "push_notifications_enabled"
        private const val KEY_AUTO_FALLBACK_LOCAL_CHECK = "auto_fallback_local_check"
        private const val KEY_FCM_TOKEN = "fcm_device_token"
        private const val KEY_DEVICE_ID = "persistent_device_id"
        private const val KEY_PUSH_LIMIT_REACHED = "push_limit_reached"
        private const val KEY_PUSH_LIMIT_MESSAGE = "push_limit_message"
        private const val KEY_PUSH_LIMIT_BANNER_DISMISSED = "push_limit_banner_dismissed"
        private const val KEY_SLEEP_SCHEDULE_ENABLED = "sleep_schedule_enabled"
        private const val KEY_SLEEP_START_MINUTES = "sleep_start_minutes"
        private const val KEY_SLEEP_END_MINUTES = "sleep_end_minutes"

        const val DEFAULT_SLEEP_START_MINUTES = 23 * 60 // 11:00 PM
        const val DEFAULT_SLEEP_END_MINUTES = 7 * 60    // 7:00 AM

        const val SITE_FILTER_ALL = "__ALL_SITES__"

        const val SOUND_TYPE_ALARM = "alarm"
        const val SOUND_TYPE_RINGTONE = "ringtone"
        const val SOUND_TYPE_NOTIFICATION = "notification"

        fun formatMinutesOfDay(totalMinutes: Int): String {
            val safe = totalMinutes.coerceIn(0, 1439)
            val hour24 = safe / 60
            val minute = safe % 60
            val period = if (hour24 >= 12) "PM" else "AM"
            val hour12 = when {
                hour24 == 0 -> 12
                hour24 > 12 -> hour24 - 12
                else -> hour24
            }
            return String.format(Locale.US, "%d:%02d %s", hour12, minute, period)
        }

        /**
         * Ensures the site URL has a valid scheme, no trailing /wp-json path, and ends with '/'.
         */
        fun normalizeBaseUrl(rawUrl: String): String {
            var cleaned = rawUrl.trim()
            if (cleaned.isEmpty()) return ""

            if (!cleaned.startsWith("http://", ignoreCase = true) &&
                !cleaned.startsWith("https://", ignoreCase = true)
            ) {
                cleaned = "https://$cleaned"
            }

            val wpJsonIndex = cleaned.indexOf("/wp-json", ignoreCase = true)
            if (wpJsonIndex != -1) {
                cleaned = cleaned.substring(0, wpJsonIndex)
            }

            cleaned = cleaned.trimEnd('/')
            return "$cleaned/"
        }
    }
}
