package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.FullscreenOrderAlertActivity
import com.example.MainActivity
import com.example.OrderDetailActivity
import com.example.R
import com.example.data.PrefsManager
import com.example.model.ConnectedSite
import com.example.model.Order
import com.example.model.OrderItem
import com.example.network.ApiClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Step 5 + Multi-Website Support + Reliable Screen ON & OFF Full-Screen Order Alerts:
 *
 * - Runs as a persistent ForegroundService (with DATA_SYNC type on Android 10+).
 * - Polls GET {site_url}/wp-json/order-app/v1/orders across ALL connected websites every poll interval.
 * - Whenever any connected website has latest_order_id > last_seen_order_id:
 *   1. Acquires a brief WakeLock to turn on the screen immediately if the screen is OFF.
 *   2. Posts a non-silent HIGH/MAX-priority Notification with setFullScreenIntent(true) + View Order / Close buttons.
 *   3. Launches FullscreenOrderAlertActivity directly (works over any app when Screen is ON with Display Over Other Apps permission).
 */
class OrderMonitorService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pollingJob: Job? = null
    private lateinit var prefsManager: PrefsManager

    override fun onCreate() {
        super.onCreate()
        prefsManager = PrefsManager(this)
        createNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISMISS_NOTIFICATION -> {
                val notifId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
                if (notifId != -1) {
                    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    manager?.cancel(notifId)
                }
                return START_STICKY
            }

            ACTION_PAUSE_FROM_NOTIFICATION -> {
                prefsManager.backgroundMonitorEnabled = false
                sendBroadcast(Intent(ACTION_MONITOR_STATE_CHANGED).setPackage(packageName))
                pollingJob?.cancel()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_TEST_DELAYED_ALERT -> {
                ensureForegroundStarted()
                serviceScope.launch {
                    delay(5_000L)
                    val siteName = prefsManager.siteName.ifBlank { getString(R.string.app_name) }
                    val sampleOrder = Order(
                        id = 999,
                        status = "processing",
                        total = "1,450",
                        date = "Just now (Live Test)",
                        customerName = "Rahim Mia",
                        phone = "01700000000",
                        address = "Mirpur 10, Dhaka",
                        items = listOf(
                            OrderItem(name = "Premium Polo T-Shirt", qty = 1, total = "1,450")
                        ),
                        siteUrl = prefsManager.siteUrl,
                        siteName = siteName
                    )
                    dispatchIncomingOrderAlert(sampleOrder, siteName, isTestPreview = true)
                }
                return START_STICKY
            }

            ACTION_STOP_SERVICE -> {
                pollingJob?.cancel()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        if (!prefsManager.isConnected() || !prefsManager.backgroundMonitorEnabled) {
            pollingJob?.cancel()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        ensureForegroundStarted()
        if (intent?.action == ACTION_REFRESH_SCHEDULE) {
            updateForegroundNotification()
        }
        startPollingLoop()
        return START_STICKY
    }

    private fun ensureForegroundStarted() {
        val foregroundNotification = buildForegroundMonitorNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID_FOREGROUND,
                foregroundNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID_FOREGROUND, foregroundNotification)
        }
    }

    private fun updateForegroundNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(NOTIFICATION_ID_FOREGROUND, buildForegroundMonitorNotification())
    }

    private fun startPollingLoop() {
        if (pollingJob?.isActive == true) return

        pollingJob = serviceScope.launch {
            var wasSleepingLastTick: Boolean? = null

            while (isActive) {
                if (!prefsManager.isConnected() || !prefsManager.backgroundMonitorEnabled) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    break
                }

                val isSleeping = prefsManager.isInSleepWindow()
                if (wasSleepingLastTick != null && isSleeping != wasSleepingLastTick) {
                    updateForegroundNotification()
                    sendBroadcast(Intent(ACTION_MONITOR_STATE_CHANGED).setPackage(packageName))
                }
                wasSleepingLastTick = isSleeping

                if (isSleeping) {
                    // Night Sleep Mode is active: skip network calls & alerts, re-check clock every 60s
                    delay(60_000L)
                } else {
                    checkAllConnectedSitesOnce()
                    val pollSeconds = prefsManager.pollIntervalSeconds.coerceIn(15, 300)
                    delay(pollSeconds * 1000L)
                }
            }
        }
    }

    /**
     * Loops through every connected website in PrefsManager and checks for new orders.
     */
    private suspend fun checkAllConnectedSitesOnce() {
        val sites = prefsManager.getConnectedSites()
        if (sites.isEmpty()) return

        for (site in sites) {
            checkSingleSiteForNewOrders(site)
        }
    }

    private suspend fun checkSingleSiteForNewOrders(site: ConnectedSite) {
        val normalizedUrl = PrefsManager.normalizeBaseUrl(site.siteUrl)

        try {
            val apiService = ApiClient.getServiceForSite(site)
            val response = apiService.getOrders()

            if (response.isSuccessful) {
                val body = response.body()
                if (body != null && body.success) {
                    val resolvedShopName = body.siteName?.takeIf { it.isNotBlank() }
                        ?: site.displayName
                    val serverStatuses = body.availableStatuses.orEmpty()

                    val latestOrderId = body.latestOrderId
                    val previousSeenId = prefsManager.getSiteLastSeenOrderId(normalizedUrl)
                    val ordersList = body.orders.orEmpty()

                    // Keep site name & statuses updated
                    prefsManager.updateSiteMetadata(
                        siteUrl = normalizedUrl,
                        shopName = resolvedShopName,
                        statuses = serverStatuses
                    )

                    if (previousSeenId == 0 && latestOrderId > 0) {
                        prefsManager.setSiteLastSeenOrderId(normalizedUrl, latestOrderId)
                    } else if (latestOrderId > previousSeenId) {
                        // Update this website's last_seen_order_id immediately so we don't duplicate
                        prefsManager.setSiteLastSeenOrderId(normalizedUrl, latestOrderId)

                        val newOrders = ordersList
                            .filter { it.id > previousSeenId }
                            .sortedBy { it.id }
                            .map { order ->
                                order.copy(
                                    siteUrl = normalizedUrl,
                                    siteName = resolvedShopName
                                )
                            }

                        if (newOrders.isNotEmpty()) {
                            for (index in newOrders.indices) {
                                val order = newOrders[index]
                                val isLatest = index == newOrders.lastIndex
                                if (isLatest) {
                                    dispatchIncomingOrderAlert(order, resolvedShopName, isTestPreview = false)
                                } else {
                                    fireNewOrderNotification(order, resolvedShopName, isTestPreview = false)
                                }
                            }
                        } else {
                            val fallbackOrder = (ordersList.firstOrNull { it.id == latestOrderId }
                                ?: Order(
                                    id = latestOrderId,
                                    customerName = "Customer",
                                    total = "0"
                                )).copy(
                                siteUrl = normalizedUrl,
                                siteName = resolvedShopName
                            )
                            dispatchIncomingOrderAlert(fallbackOrder, resolvedShopName, isTestPreview = false)
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Ignore transient network errors for this site until the next poll cycle
        }
    }

    /**
     * Triggers full-screen alert reliably whether the screen is OFF (locked) or ON (unlocked/in another app):
     * 1. Turns screen backlight ON via WakeLock if screen is OFF.
     * 2. Posts high-priority non-silent notification with setFullScreenIntent(true) for lockscreen launch.
     * 3. Launches FullscreenOrderAlertActivity directly on main thread for Screen-ON overlay launch.
     */
    private fun dispatchIncomingOrderAlert(order: Order, shopName: String, isTestPreview: Boolean) {
        val fullScreenEnabled = prefsManager.fullScreenAlertEnabled

        if (fullScreenEnabled) {
            wakeUpScreen()
        }

        val notificationPosted = fireNewOrderNotification(order, shopName, isTestPreview)

        if (fullScreenEnabled) {
            // If notification already played the standard notification sound, don't double-play inside Activity
            val playSoundInsideActivity = !notificationPosted ||
                prefsManager.loopAlertSound ||
                prefsManager.alertSoundType != PrefsManager.SOUND_TYPE_NOTIFICATION

            launchFullScreenAlertPopup(
                order = order,
                isTestPreview = isTestPreview,
                playSoundInActivity = playSoundInsideActivity
            )
        }
    }

    /**
     * Forces the device screen to wake up immediately if the screen light is OFF.
     */
    @Suppress("DEPRECATION")
    private fun wakeUpScreen() {
        try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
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

    /**
     * Fires a high-priority Local Notification with a single notification sound and "View Order" / "Close" buttons.
     * IMPORTANT: Never call setSilent(true) here — Android suppresses setFullScreenIntent() for silent notifications!
     */
    private fun fireNewOrderNotification(
        order: Order,
        shopName: String,
        isTestPreview: Boolean
    ): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasPermission = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasPermission) return false
        }

        val customerName = order.safeCustomerName.ifEmpty { "Customer" }
        val total = order.safeTotal
        val alertText = "New Order #${order.id} - $customerName ($total TK)"
        val uniqueNotifId = computeNotificationId(order)

        val openDetailIntent = if (isTestPreview) {
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        } else {
            Intent(this, OrderDetailActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_ORDER, order)
                putExtra(
                    MainActivity.EXTRA_AVAILABLE_STATUSES,
                    HashMap(prefsManager.getAvailableStatuses(order.safeSiteUrl))
                )
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            uniqueNotifId,
            openDetailIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val dismissIntent = Intent(this, OrderMonitorService::class.java).apply {
            action = ACTION_DISMISS_NOTIFICATION
            putExtra(EXTRA_NOTIFICATION_ID, uniqueNotifId)
        }
        val dismissPendingIntent = PendingIntent.getService(
            this,
            uniqueNotifId + 90_000,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playSoundInsideActivity = prefsManager.loopAlertSound ||
            prefsManager.alertSoundType != PrefsManager.SOUND_TYPE_NOTIFICATION

        val fullScreenIntent = Intent(this, FullscreenOrderAlertActivity::class.java).apply {
            putExtra(FullscreenOrderAlertActivity.EXTRA_ALERT_ORDER, order)
            putExtra(FullscreenOrderAlertActivity.EXTRA_IS_TEST_PREVIEW, isTestPreview)
            putExtra(FullscreenOrderAlertActivity.EXTRA_PLAY_SOUND_IN_ACTIVITY, playSoundInsideActivity)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val fullScreenPendingIntent = PendingIntent.getActivity(
            this,
            uniqueNotifId + 50_000,
            fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

        val builder = NotificationCompat.Builder(this, CHANNEL_ID_NEW_ORDERS)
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
            .addAction(0, getString(R.string.btn_accept_view_order), contentPendingIntent)
            .addAction(0, getString(R.string.btn_dismiss_alert), dismissPendingIntent)

        if (prefsManager.vibrationEnabled) {
            builder.setVibrate(longArrayOf(0L, 250L, 150L, 250L))
        }

        if (prefsManager.fullScreenAlertEnabled) {
            builder.setFullScreenIntent(fullScreenPendingIntent, true)
        }

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(uniqueNotifId, builder.build())
        return true
    }

    private fun launchFullScreenAlertPopup(
        order: Order,
        isTestPreview: Boolean,
        playSoundInActivity: Boolean
    ) {
        mainHandler.post {
            try {
                val fullScreenIntent = Intent(this, FullscreenOrderAlertActivity::class.java).apply {
                    putExtra(FullscreenOrderAlertActivity.EXTRA_ALERT_ORDER, order)
                    putExtra(FullscreenOrderAlertActivity.EXTRA_IS_TEST_PREVIEW, isTestPreview)
                    putExtra(FullscreenOrderAlertActivity.EXTRA_PLAY_SOUND_IN_ACTIVITY, playSoundInActivity)
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
                }
                startActivity(fullScreenIntent)
            } catch (_: Exception) {
            }
        }
    }

    private fun buildForegroundMonitorNotification(): Notification {
        val sites = prefsManager.getConnectedSites()
        val siteSummary = when {
            sites.isEmpty() -> getString(R.string.app_name)
            sites.size == 1 -> sites.first().displayName
            else -> "${sites.size} Websites (${sites.joinToString(", ") { it.displayName }})"
        }
        val pollSecs = prefsManager.pollIntervalSeconds
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseIntent = Intent(this, OrderMonitorService::class.java).apply {
            action = ACTION_PAUSE_FROM_NOTIFICATION
        }
        val pausePendingIntent = PendingIntent.getService(
            this,
            1002,
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val isSleeping = prefsManager.isInSleepWindow()
        val title = if (isSleeping) {
            getString(R.string.monitor_paused_title)
        } else {
            getString(R.string.monitor_notification_title)
        }
        val body = if (isSleeping) {
            getString(
                R.string.monitor_paused_sleep_body,
                PrefsManager.formatMinutesOfDay(prefsManager.sleepEndMinutes)
            )
        } else {
            getString(R.string.monitor_notification_body, siteSummary, pollSecs)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID_MONITOR)
            .setSmallIcon(R.drawable.ic_notification_order)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingIntent)
            .addAction(0, getString(R.string.btn_notif_pause_now), pausePendingIntent)
            .build()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Clean up older channels so Android uses our clean high-importance notification sound channel
        listOf(LEGACY_CHANNEL_ID_ALARM, LEGACY_CHANNEL_ID_V2).forEach { oldId ->
            try {
                manager.deleteNotificationChannel(oldId)
            } catch (_: Exception) {
            }
        }

        val monitorChannel = NotificationChannel(
            CHANNEL_ID_MONITOR,
            getString(R.string.channel_monitor_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.channel_monitor_desc)
            setShowBadge(false)
        }

        val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val newOrderChannel = NotificationChannel(
            CHANNEL_ID_NEW_ORDERS,
            getString(R.string.channel_new_order_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.channel_new_order_desc)
            enableVibration(true)
            vibrationPattern = longArrayOf(0L, 250L, 150L, 250L)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setBypassDnd(true)
            setSound(soundUri, audioAttributes)
        }

        manager.createNotificationChannel(monitorChannel)
        manager.createNotificationChannel(newOrderChannel)
    }

    override fun onDestroy() {
        pollingJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID_MONITOR = "orderflow_monitor_channel"
        private const val LEGACY_CHANNEL_ID_ALARM = "orderflow_new_orders_fullscreen_channel"
        private const val LEGACY_CHANNEL_ID_V2 = "quickorder_new_orders_notif_channel_v2"
        private const val CHANNEL_ID_NEW_ORDERS = "quickorder_new_orders_fs_channel_v3"
        private const val NOTIFICATION_ID_FOREGROUND = 1001
        const val NOTIFICATION_ID_NEW_ORDER_BASE = 20_000
        private const val ACTION_STOP_SERVICE = "com.example.service.ACTION_STOP_MONITOR"
        private const val ACTION_PAUSE_FROM_NOTIFICATION = "com.example.service.ACTION_PAUSE_FROM_NOTIFICATION"
        private const val ACTION_REFRESH_SCHEDULE = "com.example.service.ACTION_REFRESH_SCHEDULE"
        private const val ACTION_DISMISS_NOTIFICATION = "com.example.service.ACTION_DISMISS_ORDER_NOTIFICATION"
        private const val ACTION_TEST_DELAYED_ALERT = "com.example.service.ACTION_TEST_DELAYED_ALERT"
        private const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
        const val ACTION_MONITOR_STATE_CHANGED = "com.example.service.ACTION_MONITOR_STATE_CHANGED"

        fun computeNotificationId(order: Order): Int {
            val siteHash = abs(order.safeSiteUrl.hashCode() % 10_000)
            return NOTIFICATION_ID_NEW_ORDER_BASE + siteHash + order.id
        }

        fun startService(context: Context) {
            val appContext = context.applicationContext
            val prefs = PrefsManager(appContext)
            if (!prefs.isConnected() || !prefs.backgroundMonitorEnabled) return

            val intent = Intent(appContext, OrderMonitorService::class.java)
            ContextCompat.startForegroundService(appContext, intent)
        }

        fun refreshSchedule(context: Context) {
            val appContext = context.applicationContext
            val prefs = PrefsManager(appContext)
            if (!prefs.isConnected() || !prefs.backgroundMonitorEnabled) return

            val intent = Intent(appContext, OrderMonitorService::class.java).apply {
                action = ACTION_REFRESH_SCHEDULE
            }
            ContextCompat.startForegroundService(appContext, intent)
        }

        fun scheduleDelayedTestAlert(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, OrderMonitorService::class.java).apply {
                action = ACTION_TEST_DELAYED_ALERT
            }
            ContextCompat.startForegroundService(appContext, intent)
        }

        fun stopService(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, OrderMonitorService::class.java)
            appContext.stopService(intent)
        }
    }
}
