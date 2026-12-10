package com.example.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.PrefsManager
import com.example.network.ApiClient

/**
 * Lightweight WorkManager periodic health check (runs every ~15 min when Background Check is OFF)
 * to inspect `push_status` returned by connected WordPress sites:
 * - If any site reports `push_status == "limit_reached"`, triggers Push Limit fallback alert
 *   (or auto-enables OrderMonitorService when autoFallbackToLocalCheck is enabled).
 * - Also acts as a safety net for any unseen orders if Push failed silently.
 */
class PushHealthCheckWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefsManager = PrefsManager(applicationContext)
        if (!prefsManager.isConnected() || prefsManager.backgroundMonitorEnabled) {
            return Result.success()
        }
        if (prefsManager.isInSleepWindow()) {
            return Result.success()
        }

        val sites = prefsManager.getConnectedSites()
        var anyLimitReached = false
        var limitMsg: String? = null

        for (site in sites) {
            val normalizedUrl = PrefsManager.normalizeBaseUrl(site.siteUrl)
            try {
                val response = ApiClient.getServiceForSite(site).getOrders()
                if (!response.isSuccessful) continue
                val body = response.body() ?: continue
                if (!body.success) continue

                val status = body.pushStatus?.trim()?.lowercase().orEmpty()
                if (status == "limit_reached" || status == "error") {
                    anyLimitReached = true
                    if (!body.pushLimitMessage.isNullOrBlank()) {
                        limitMsg = body.pushLimitMessage
                    }
                }

                prefsManager.updateSiteMetadata(
                    siteUrl = normalizedUrl,
                    shopName = body.siteName,
                    statuses = body.availableStatuses,
                    steadfastConfigured = body.steadfastConfigured,
                    pathaoConfigured = body.pathaoConfigured
                )

                // Safety net: catch any order missed while push failed
                val previousSeen = prefsManager.getSiteLastSeenOrderId(normalizedUrl)
                val latestId = body.latestOrderId
                if (previousSeen > 0 && latestId > previousSeen) {
                    prefsManager.setSiteLastSeenOrderId(normalizedUrl, latestId)
                    val resolvedShopName = body.siteName?.takeIf { it.isNotBlank() }
                        ?: site.displayName
                    val latestOrder = body.orders.orEmpty()
                        .firstOrNull { it.id == latestId }
                        ?.copy(siteUrl = normalizedUrl, siteName = resolvedShopName)
                    if (latestOrder != null) {
                        OrderAlertDispatcher.dispatchIncomingOrderAlert(
                            context = applicationContext,
                            prefsManager = prefsManager,
                            order = latestOrder,
                            shopName = resolvedShopName,
                            isTestPreview = false
                        )
                    }
                }
            } catch (_: Exception) {
            }
        }

        if (anyLimitReached) {
            OrderAlertDispatcher.handlePushLimitDetected(
                context = applicationContext,
                prefsManager = prefsManager,
                serverMessage = limitMsg
            )
        } else if (prefsManager.pushLimitReached) {
            prefsManager.clearPushLimitReached()
            OrderAlertDispatcher.cancelPushLimitNotification(applicationContext)
        }

        return Result.success()
    }
}
