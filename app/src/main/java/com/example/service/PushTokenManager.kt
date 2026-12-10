package com.example.service

import android.content.Context
import android.os.Build
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.data.PrefsManager
import com.example.model.ConnectedSite
import com.example.model.PushTokenRegisterRequest
import com.example.model.PushTokenUnregisterRequest
import com.example.network.ApiClient
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Manages Firebase Cloud Messaging (FCM) device tokens safely (even before google-services.json
 * is placed in app/), syncs the token to all connected WordPress stores, subscribes to the
 * early-warning limit topic, and schedules lightweight WorkManager fallback health checks.
 */
object PushTokenManager {

    const val TOPIC_PUSH_LIMIT_WARNING = "quickorder_limit_alert"
    private const val HEALTH_WORK_NAME = "quickorder_push_health_check"

    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun isFirebaseConfigured(context: Context): Boolean {
        return try {
            FirebaseApp.getApps(context.applicationContext).isNotEmpty() ||
                FirebaseApp.initializeApp(context.applicationContext) != null
        } catch (_: Exception) {
            false
        }
    }

    fun refreshAndSyncAllSites(context: Context, onComplete: ((Boolean, String) -> Unit)? = null) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        if (!prefs.isConnected()) {
            onComplete?.invoke(false, "No connected stores.")
            return
        }

        if (!isFirebaseConfigured(appContext)) {
            onComplete?.invoke(false, "Firebase google-services.json not added yet.")
            return
        }

        try {
            val messaging = FirebaseMessaging.getInstance()
            messaging.subscribeToTopic(TOPIC_PUSH_LIMIT_WARNING)
            messaging.token
                .addOnSuccessListener { token ->
                    val cleanToken = token?.trim().orEmpty()
                    if (cleanToken.isEmpty()) {
                        onComplete?.invoke(false, "Empty FCM token returned.")
                        return@addOnSuccessListener
                    }
                    prefs.fcmToken = cleanToken
                    backgroundScope.launch {
                        val okCount = registerTokenToSites(
                            prefs = prefs,
                            token = cleanToken,
                            sites = prefs.getConnectedSites()
                        )
                        withContext(Dispatchers.Main) {
                            onComplete?.invoke(okCount > 0, "Synced token to $okCount store(s).")
                        }
                    }
                }
                .addOnFailureListener { err ->
                    onComplete?.invoke(false, err.localizedMessage ?: "Failed to get FCM token.")
                }
        } catch (e: Exception) {
            onComplete?.invoke(false, e.localizedMessage ?: "Firebase Messaging unavailable.")
        }
    }

    fun syncStoredTokenForAllSites(context: Context) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        if (!prefs.isConnected()) return

        val existingToken = prefs.fcmToken
        if (existingToken.isNotEmpty()) {
            backgroundScope.launch {
                registerTokenToSites(prefs, existingToken, prefs.getConnectedSites())
            }
        } else {
            refreshAndSyncAllSites(appContext)
        }
    }

    suspend fun registerTokenToSites(
        prefs: PrefsManager,
        token: String,
        sites: List<ConnectedSite>
    ): Int {
        if (token.isBlank() || sites.isEmpty()) return 0
        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val payload = PushTokenRegisterRequest(
            fcmToken = token,
            deviceId = prefs.deviceId,
            deviceName = deviceName
        )
        var successCount = 0
        for (site in sites) {
            try {
                val service = ApiClient.getServiceForSite(site)
                val response = service.registerPushToken(payload)
                if (response.isSuccessful && response.body()?.success == true) {
                    successCount++
                }
            } catch (_: Exception) {
            }
        }
        return successCount
    }

    fun unregisterFromSitesAsync(context: Context, sites: List<ConnectedSite>) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        val token = prefs.fcmToken
        val deviceId = prefs.deviceId
        if (sites.isEmpty()) return

        backgroundScope.launch {
            val payload = PushTokenUnregisterRequest(fcmToken = token, deviceId = deviceId)
            for (site in sites) {
                try {
                    ApiClient.getServiceForSite(site).unregisterPushToken(payload)
                } catch (_: Exception) {
                }
            }
        }
    }

    fun syncPeriodicHealthCheckSchedule(context: Context) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        val workManager = WorkManager.getInstance(appContext)

        if (!prefs.isConnected() || prefs.backgroundMonitorEnabled || !prefs.pushNotificationsEnabled) {
            workManager.cancelUniqueWork(HEALTH_WORK_NAME)
            return
        }

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = PeriodicWorkRequestBuilder<PushHealthCheckWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()

        workManager.enqueueUniquePeriodicWork(
            HEALTH_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }
}
