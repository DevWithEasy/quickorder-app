package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.FullscreenOrderAlertActivity
import com.example.MainActivity
import com.example.NotificationSettingsActivity
import com.example.OrderDetailActivity
import com.example.R
import com.example.data.PrefsManager
import com.example.model.Order
import kotlin.math.abs

/**
 * Shared notification & full-screen order alert dispatcher used by BOTH:
 * - QuickOrderFirebaseMessagingService (Real-time FCM Push Notifications)
 * - OrderMonitorService (Optional / Fallback Local Background Check)
 * - PushHealthCheckWorker (Push limit detection alerts)
 */
object OrderAlertDispatcher {

    const val CHANNEL_ID_MONITOR = "orderflow_monitor_channel"
    private const val LEGACY_CHANNEL_ID_ALARM = "orderflow_new_orders_fullscreen_channel"
    private const val LEGACY_CHANNEL_ID_V2 = "quickorder_new_orders_notif_channel_v2"
    const val CHANNEL_ID_NEW_ORDERS = "quickorder_new_orders_fs_channel_v3"
    const val CHANNEL_ID_PUSH_FALLBACK = "quickorder_push_limit_fallback_v1"

    const val NOTIFICATION_ID_PUSH_LIMIT = 9_501
    private const val NOTIFICATION_ID_NEW_ORDER_BASE = 20_000

    private val mainHandler = Handler(Looper.getMainLooper())

    fun createNotificationChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return

        listOf(LEGACY_CHANNEL_ID_ALARM, LEGACY_CHANNEL_ID_V2).forEach { oldId ->
            try {
                manager.deleteNotificationChannel(oldId)
            } catch (_: Exception) {
            }
        }

        val monitorChannel = NotificationChannel(
            CHANNEL_ID_MONITOR,
            context.getString(R.string.channel_monitor_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.channel_monitor_desc)
            setShowBadge(false)
        }

        val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val newOrderChannel = NotificationChannel(
            CHANNEL_ID_NEW_ORDERS,
            context.getString(R.string.channel_new_order_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.channel_new_order_desc)
            enableVibration(true)
            vibrationPattern = longArrayOf(0L, 250L, 150L, 250L)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setBypassDnd(true)
            setSound(soundUri, audioAttributes)
        }

        val fallbackChannel = NotificationChannel(
            CHANNEL_ID_PUSH_FALLBACK,
            context.getString(R.string.channel_push_fallback_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.channel_push_fallback_desc)
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        manager.createNotificationChannel(monitorChannel)
        manager.createNotificationChannel(newOrderChannel)
        manager.createNotificationChannel(fallbackChannel)
    }

    fun computeNotificationId(order: Order): Int {
        val siteHash = abs(order.safeSiteUrl.hashCode() % 10_000)
        return NOTIFICATION_ID_NEW_ORDER_BASE + siteHash + order.id
    }

    fun dispatchIncomingOrderAlert(
        context: Context,
        prefsManager: PrefsManager,
        order: Order,
        shopName: String,
        isTestPreview: Boolean = false
    ) {
        createNotificationChannels(context)
        val fullScreenEnabled = prefsManager.fullScreenAlertEnabled

        if (fullScreenEnabled) {
            wakeUpScreen(context)
        }

        val notificationPosted = fireNewOrderNotification(
            context = context,
            prefsManager = prefsManager,
            order = order,
            shopName = shopName,
            isTestPreview = isTestPreview
        )

        if (fullScreenEnabled) {
            val playSoundInsideActivity = !notificationPosted ||
                prefsManager.loopAlertSound ||
                prefsManager.alertSoundType != PrefsManager.SOUND_TYPE_NOTIFICATION

            launchFullScreenAlertPopup(
                context = context,
                order = order,
                isTestPreview = isTestPreview,
                playSoundInActivity = playSoundInsideActivity
            )
        }
    }

    fun fireNewOrderNotification(
        context: Context,
        prefsManager: PrefsManager,
        order: Order,
        shopName: String,
        isTestPreview: Boolean = false
    ): Boolean {
        createNotificationChannels(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasPermission = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasPermission) return false
        }

        val customerName = order.safeCustomerName.ifEmpty { "Customer" }
        val total = order.safeTotal
        val alertText = "New Order #${order.id} - $customerName ($total TK)"
        val uniqueNotifId = computeNotificationId(order)

        val openDetailIntent = if (isTestPreview) {
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        } else {
            Intent(context, OrderDetailActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_ORDER, order)
                putExtra(
                    MainActivity.EXTRA_AVAILABLE_STATUSES,
                    HashMap(prefsManager.getAvailableStatuses(order.safeSiteUrl))
                )
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            uniqueNotifId,
            openDetailIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val dismissIntent = Intent(context, OrderMonitorService::class.java).apply {
            action = OrderMonitorService.ACTION_DISMISS_NOTIFICATION
            putExtra(OrderMonitorService.EXTRA_NOTIFICATION_ID, uniqueNotifId)
        }
        val dismissPendingIntent = PendingIntent.getService(
            context,
            uniqueNotifId + 90_000,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playSoundInsideActivity = prefsManager.loopAlertSound ||
            prefsManager.alertSoundType != PrefsManager.SOUND_TYPE_NOTIFICATION

        val fullScreenIntent = Intent(context, FullscreenOrderAlertActivity::class.java).apply {
            putExtra(FullscreenOrderAlertActivity.EXTRA_ALERT_ORDER, order)
            putExtra(FullscreenOrderAlertActivity.EXTRA_IS_TEST_PREVIEW, isTestPreview)
            putExtra(FullscreenOrderAlertActivity.EXTRA_PLAY_SOUND_IN_ACTIVITY, playSoundInsideActivity)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val fullScreenPendingIntent = PendingIntent.getActivity(
            context,
            uniqueNotifId + 50_000,
            fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

        val builder = NotificationCompat.Builder(context, CHANNEL_ID_NEW_ORDERS)
            .setSmallIcon(R.drawable.ic_notification_order)
            .setContentTitle(alertText)
            .setContentText("🌐 $shopName • Tap to view Order #${order.id}")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "$alertText\n🌐 Store: $shopName\n📞 Phone: ${order.safePhone.ifEmpty { "N/A" }} • 📍 ${order.safeAddress.ifEmpty { "N/A" }}"
                )
            )
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSound(soundUri)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .addAction(0, context.getString(R.string.btn_accept_view_order), contentPendingIntent)
            .addAction(0, context.getString(R.string.btn_dismiss_alert), dismissPendingIntent)

        if (prefsManager.vibrationEnabled) {
            builder.setVibrate(longArrayOf(0L, 250L, 150L, 250L))
        }

        if (prefsManager.fullScreenAlertEnabled) {
            builder.setFullScreenIntent(fullScreenPendingIntent, true)
        }

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return false
        manager.notify(uniqueNotifId, builder.build())
        return true
    }

    /**
     * Handles Push Notification limit warnings:
     * - If autoFallbackToLocalCheck is enabled, starts OrderMonitorService automatically and informs the user.
     * - Otherwise posts an actionable notification with a 1-tap "Enable Local Check" button.
     */
    fun handlePushLimitDetected(
        context: Context,
        prefsManager: PrefsManager,
        serverMessage: String?
    ) {
        val resolvedMsg = serverMessage?.trim().takeIf { !it.isNullOrEmpty() }
            ?: context.getString(R.string.push_limit_default_message)
        prefsManager.recordPushLimitReached(resolvedMsg)

        if (prefsManager.autoFallbackToLocalCheck && !prefsManager.backgroundMonitorEnabled) {
            prefsManager.backgroundMonitorEnabled = true
            OrderMonitorService.startService(context)
            context.sendBroadcast(
                Intent(OrderMonitorService.ACTION_MONITOR_STATE_CHANGED)
                    .setPackage(context.packageName)
            )
            firePushLimitInfoNotification(
                context = context,
                title = context.getString(R.string.push_limit_auto_switched_title),
                body = context.getString(R.string.push_limit_auto_switched_body),
                includeEnableAction = false
            )
        } else if (!prefsManager.backgroundMonitorEnabled) {
            firePushLimitInfoNotification(
                context = context,
                title = context.getString(R.string.push_limit_action_title),
                body = resolvedMsg,
                includeEnableAction = true
            )
        }
    }

    private fun firePushLimitInfoNotification(
        context: Context,
        title: String,
        body: String,
        includeEnableAction: Boolean
    ) {
        createNotificationChannels(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val openSettingsIntent = Intent(context, NotificationSettingsActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val settingsPendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID_PUSH_LIMIT,
            openSettingsIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID_PUSH_FALLBACK)
            .setSmallIcon(R.drawable.ic_bell_ring)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(settingsPendingIntent)

        if (includeEnableAction) {
            val enableIntent = Intent(context, OrderMonitorService::class.java).apply {
                action = OrderMonitorService.ACTION_ENABLE_LOCAL_CHECK_FROM_ALERT
            }
            val enablePendingIntent = PendingIntent.getService(
                context,
                NOTIFICATION_ID_PUSH_LIMIT + 1,
                enableIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                0,
                context.getString(R.string.btn_enable_local_check),
                enablePendingIntent
            )
        }

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        manager.notify(NOTIFICATION_ID_PUSH_LIMIT, builder.build())
    }

    fun cancelPushLimitNotification(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.cancel(NOTIFICATION_ID_PUSH_LIMIT)
    }

    @Suppress("DEPRECATION")
    private fun wakeUpScreen(context: Context) {
        try {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val wakeLock = powerManager.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "QuickOrder::FullScreenOrderWakeLock"
            )
            wakeLock.acquire(8_000L)
        } catch (_: Exception) {
        }
    }

    private fun launchFullScreenAlertPopup(
        context: Context,
        order: Order,
        isTestPreview: Boolean,
        playSoundInActivity: Boolean
    ) {
        mainHandler.post {
            try {
                val fullScreenIntent = Intent(context, FullscreenOrderAlertActivity::class.java).apply {
                    putExtra(FullscreenOrderAlertActivity.EXTRA_ALERT_ORDER, order)
                    putExtra(FullscreenOrderAlertActivity.EXTRA_IS_TEST_PREVIEW, isTestPreview)
                    putExtra(FullscreenOrderAlertActivity.EXTRA_PLAY_SOUND_IN_ACTIVITY, playSoundInActivity)
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
                }
                context.startActivity(fullScreenIntent)
            } catch (_: Exception) {
            }
        }
    }
}
