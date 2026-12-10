package com.example.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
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

/**
 * Optional / Fallback 24/7 Background Order Monitor Foreground Service.
 *
 * - Default OFF when real-time FCM Push Notifications handle incoming orders.
 * - Can be turned ON manually anytime, OR automatically enabled if Push hits its daily limit.
 * - Shares OrderAlertDispatcher with FCM Push so both deliver identical High-Priority Notifications
 *   and Full-Screen Order Alert popups.
 */
class OrderMonitorService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollingJob: Job? = null
    private lateinit var prefsManager: PrefsManager

    override fun onCreate() {
        super.onCreate()
        prefsManager = PrefsManager(this)
        OrderAlertDispatcher.createNotificationChannels(this)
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
                PushTokenManager.syncPeriodicHealthCheckSchedule(this)
                sendBroadcast(Intent(ACTION_MONITOR_STATE_CHANGED).setPackage(packageName))
                pollingJob?.cancel()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_ENABLE_LOCAL_CHECK_FROM_ALERT -> {
                prefsManager.backgroundMonitorEnabled = true
                OrderAlertDispatcher.cancelPushLimitNotification(this)
                PushTokenManager.syncPeriodicHealthCheckSchedule(this)
                sendBroadcast(Intent(ACTION_MONITOR_STATE_CHANGED).setPackage(packageName))
                if (prefsManager.isConnected()) {
                    ensureForegroundStarted()
                    startPollingLoop()
                    return START_STICKY
                }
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
                    OrderAlertDispatcher.dispatchIncomingOrderAlert(
                        context = this@OrderMonitorService,
                        prefsManager = prefsManager,
                        order = sampleOrder,
                        shopName = siteName,
                        isTestPreview = true
                    )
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
                    delay(60_000L)
                } else {
                    checkAllConnectedSitesOnce()
                    val pollSeconds = prefsManager.pollIntervalSeconds.coerceIn(15, 300)
                    delay(pollSeconds * 1000L)
                }
            }
        }
    }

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
                    val pushStatus = body.pushStatus?.trim()?.lowercase().orEmpty()
                    if (pushStatus == "ok" && prefsManager.pushLimitReached) {
                        prefsManager.clearPushLimitReached()
                        OrderAlertDispatcher.cancelPushLimitNotification(this)
                        sendBroadcast(Intent(ACTION_MONITOR_STATE_CHANGED).setPackage(packageName))
                    } else if (pushStatus == "limit_reached") {
                        prefsManager.recordPushLimitReached(body.pushLimitMessage.orEmpty())
                    }

                    val resolvedShopName = body.siteName?.takeIf { it.isNotBlank() }
                        ?: site.displayName
                    val serverStatuses = body.availableStatuses.orEmpty()

                    val latestOrderId = body.latestOrderId
                    val previousSeenId = prefsManager.getSiteLastSeenOrderId(normalizedUrl)
                    val ordersList = body.orders.orEmpty()

                    prefsManager.updateSiteMetadata(
                        siteUrl = normalizedUrl,
                        shopName = resolvedShopName,
                        statuses = serverStatuses,
                        steadfastConfigured = body.steadfastConfigured,
                        pathaoConfigured = body.pathaoConfigured
                    )

                    if (previousSeenId == 0 && latestOrderId > 0) {
                        prefsManager.setSiteLastSeenOrderId(normalizedUrl, latestOrderId)
                    } else if (latestOrderId > previousSeenId) {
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
                                    OrderAlertDispatcher.dispatchIncomingOrderAlert(
                                        context = this,
                                        prefsManager = prefsManager,
                                        order = order,
                                        shopName = resolvedShopName,
                                        isTestPreview = false
                                    )
                                } else {
                                    OrderAlertDispatcher.fireNewOrderNotification(
                                        context = this,
                                        prefsManager = prefsManager,
                                        order = order,
                                        shopName = resolvedShopName,
                                        isTestPreview = false
                                    )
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
                            OrderAlertDispatcher.dispatchIncomingOrderAlert(
                                context = this,
                                prefsManager = prefsManager,
                                order = fallbackOrder,
                                shopName = resolvedShopName,
                                isTestPreview = false
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Ignore transient network errors for this site until the next poll cycle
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

        return NotificationCompat.Builder(this, OrderAlertDispatcher.CHANNEL_ID_MONITOR)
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

    override fun onDestroy() {
        pollingJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val NOTIFICATION_ID_FOREGROUND = 1001
        private const val ACTION_STOP_SERVICE = "com.example.service.ACTION_STOP_MONITOR"
        private const val ACTION_PAUSE_FROM_NOTIFICATION = "com.example.service.ACTION_PAUSE_FROM_NOTIFICATION"
        const val ACTION_ENABLE_LOCAL_CHECK_FROM_ALERT = "com.example.service.ACTION_ENABLE_LOCAL_CHECK_FROM_ALERT"
        private const val ACTION_REFRESH_SCHEDULE = "com.example.service.ACTION_REFRESH_SCHEDULE"
        const val ACTION_DISMISS_NOTIFICATION = "com.example.service.ACTION_DISMISS_ORDER_NOTIFICATION"
        private const val ACTION_TEST_DELAYED_ALERT = "com.example.service.ACTION_TEST_DELAYED_ALERT"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
        const val ACTION_MONITOR_STATE_CHANGED = "com.example.service.ACTION_MONITOR_STATE_CHANGED"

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

        fun computeNotificationId(order: Order): Int =
            OrderAlertDispatcher.computeNotificationId(order)
    }
}
