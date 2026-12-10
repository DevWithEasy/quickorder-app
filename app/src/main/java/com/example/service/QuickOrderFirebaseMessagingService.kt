package com.example.service

import android.content.Intent
import com.example.data.PrefsManager
import com.example.model.Order
import com.example.model.OrderItem
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Receives real-time FCM data payloads from the Cloudflare Worker:
 * 1. `type = "new_order"` -> Triggers high-priority notification + Full-Screen Order Alert popup.
 * 2. `type = "push_limit_warning"` -> Warns user / auto-enables Local Background Check.
 */
class QuickOrderFirebaseMessagingService : FirebaseMessagingService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gson = Gson()

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        val cleanToken = token.trim()
        if (cleanToken.isEmpty()) return

        val prefsManager = PrefsManager(applicationContext)
        prefsManager.fcmToken = cleanToken

        try {
            FirebaseMessaging.getInstance().subscribeToTopic(PushTokenManager.TOPIC_PUSH_LIMIT_WARNING)
        } catch (_: Exception) {
        }

        if (prefsManager.isConnected()) {
            serviceScope.launch {
                PushTokenManager.registerTokenToSites(
                    prefs = prefsManager,
                    token = cleanToken,
                    sites = prefsManager.getConnectedSites()
                )
            }
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        val data = remoteMessage.data
        if (data.isEmpty()) return

        val prefsManager = PrefsManager(applicationContext)
        if (!prefsManager.isConnected()) return

        val type = data["type"].orEmpty().trim().lowercase()

        if (type == "push_limit_warning") {
            OrderAlertDispatcher.handlePushLimitDetected(
                context = applicationContext,
                prefsManager = prefsManager,
                serverMessage = data["message"] ?: remoteMessage.notification?.body
            )
            return
        }

        if (!prefsManager.pushNotificationsEnabled || prefsManager.isInSleepWindow()) {
            return
        }

        val orderId = data["order_id"]?.trim()?.toIntOrNull() ?: 0
        if (orderId <= 0) return

        val rawSiteUrl = data["site_url"].orEmpty().trim()
        val normalizedSiteUrl = if (rawSiteUrl.isNotEmpty()) {
            PrefsManager.normalizeBaseUrl(rawSiteUrl)
        } else {
            prefsManager.siteUrl
        }

        // Deduplicate against orders already seen via Push or Local Check
        val lastSeenId = prefsManager.getSiteLastSeenOrderId(normalizedSiteUrl)
        if (lastSeenId > 0 && orderId <= lastSeenId) {
            return
        }
        prefsManager.setSiteLastSeenOrderId(normalizedSiteUrl, orderId)
        prefsManager.clearPushLimitReached()

        val siteObj = prefsManager.getSiteByUrl(normalizedSiteUrl)
        val shopName = data["site_name"]?.trim().takeIf { !it.isNullOrEmpty() }
            ?: siteObj?.displayName
            ?: getString(com.example.R.string.app_name)

        val parsedItems = parseOrderItems(data["items_json"])
        val order = Order(
            id = orderId,
            status = data["status"]?.trim().takeIf { !it.isNullOrEmpty() } ?: "processing",
            total = data["total"]?.trim().takeIf { !it.isNullOrEmpty() } ?: "0",
            date = data["date"]?.trim().takeIf { !it.isNullOrEmpty() } ?: "Just now",
            customerName = data["customer_name"]?.trim().orEmpty().ifEmpty { "Customer" },
            phone = data["phone"]?.trim().orEmpty(),
            address = data["address"]?.trim().orEmpty(),
            note = data["note"]?.trim().orEmpty(),
            items = parsedItems,
            siteUrl = normalizedSiteUrl,
            siteName = shopName
        )

        OrderAlertDispatcher.dispatchIncomingOrderAlert(
            context = applicationContext,
            prefsManager = prefsManager,
            order = order,
            shopName = shopName,
            isTestPreview = false
        )

        sendBroadcast(
            Intent(ACTION_NEW_ORDER_PUSH_RECEIVED).setPackage(packageName)
        )
    }

    private fun parseOrderItems(rawJson: String?): List<OrderItem> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return try {
            val type = object : TypeToken<List<OrderItem>>() {}.type
            gson.fromJson<List<OrderItem>>(rawJson, type).orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
    }

    companion object {
        const val ACTION_NEW_ORDER_PUSH_RECEIVED = "com.example.service.ACTION_NEW_ORDER_PUSH_RECEIVED"
    }
}
