package com.example

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.WindowManager
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.data.PrefsManager
import com.example.databinding.ActivityFullscreenOrderAlertBinding
import com.example.model.Order
import com.example.service.OrderMonitorService

/**
 * Full-Screen Incoming Order Notification Screen (FullscreenOrderAlertActivity)
 *
 * - Displays cleanly over the lockscreen when screen is OFF (without immediately triggering the PIN keypad)
 *   AND opens full-screen over any app when screen is ON.
 * - Plays a single notification sound (avoiding double-chiming when the notification channel already chimed).
 * - Shows 2 bottom buttons: "Close" and "View Order".
 */
class FullscreenOrderAlertActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFullscreenOrderAlertBinding
    private lateinit var prefsManager: PrefsManager
    private var alertOrder: Order? = null

    private var activeRingtone: Ringtone? = null
    private var activeVibrator: Vibrator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        configureLockScreenWakeUpFlags()
        super.onCreate(savedInstanceState)

        prefsManager = PrefsManager(this)
        alertOrder = extractOrderFromIntent(intent)

        enableEdgeToEdge()
        binding = ActivityFullscreenOrderAlertBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets()
        bindOrderDetails()
        setupActionButtons()
        maybePlayAlertSoundAndVibration(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        stopAlertSoundAndVibration()
        alertOrder = extractOrderFromIntent(intent)
        bindOrderDetails()
        maybePlayAlertSoundAndVibration(intent)
    }

    /**
     * Shows this Activity directly over the lockscreen and wakes the screen ON.
     * IMPORTANT: Do NOT call requestDismissKeyguard() in onCreate — doing so on PIN/pattern phones
     * hides this popup behind the lockscreen keypad! We only unlock when the user taps "View Order".
     */
    @Suppress("DEPRECATION")
    private fun configureLockScreenWakeUpFlags() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    @Suppress("DEPRECATION")
    private fun extractOrderFromIntent(targetIntent: Intent?): Order? {
        if (targetIntent == null) return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            targetIntent.getSerializableExtra(EXTRA_ALERT_ORDER, Order::class.java)
        } else {
            targetIntent.getSerializableExtra(EXTRA_ALERT_ORDER) as? Order
        }
    }

    private fun applyWindowInsets() {
        val initialTop = binding.fullscreenContentContainer.paddingTop
        val initialBottom = binding.fullscreenContentContainer.paddingBottom
        val initialLeft = binding.fullscreenContentContainer.paddingLeft
        val initialRight = binding.fullscreenContentContainer.paddingRight

        ViewCompat.setOnApplyWindowInsetsListener(binding.fullscreenAlertRoot) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.fullscreenContentContainer.setPadding(
                initialLeft + systemBars.left,
                initialTop + systemBars.top,
                initialRight + systemBars.right,
                initialBottom + systemBars.bottom
            )
            insets
        }
    }

    private fun bindOrderDetails() {
        val order = alertOrder ?: Order(
            id = 105,
            customerName = "Rahim Mia",
            phone = "01700000000",
            address = "Mirpur, Dhaka",
            total = "1250"
        )

        val shopName = order.safeSiteName.ifBlank {
            prefsManager.siteName.ifBlank { getString(R.string.app_name) }
        }
        binding.tvAlertOrderTitle.text = "Order #${order.id}"
        binding.tvAlertShopName.text = if (order.safeDate.isNotEmpty()) {
            "🌐 $shopName • ${order.safeDate}"
        } else {
            "🌐 $shopName • Just received"
        }

        binding.tvAlertTotalAmount.text = "৳ ${order.safeTotal} TK"
        binding.tvAlertCustomerName.text = order.safeCustomerName.ifEmpty { "Customer" }
        binding.tvAlertCustomerPhone.text = order.safePhone.ifEmpty { "No phone provided" }
        binding.tvAlertCustomerAddress.text = order.safeAddress.ifEmpty { "No address provided" }

        val items = order.safeItems
        binding.tvAlertItemsSummary.text = if (items.isEmpty()) {
            "New WooCommerce Order #${order.id}"
        } else {
            items.joinToString(", ") { "${it.safeName} x${it.qty}" }
        }
    }

    private fun setupActionButtons() {
        binding.btnAcceptViewOrder.setOnClickListener {
            stopAlertSoundAndVibration()
            cancelMatchingNotification()

            val order = alertOrder
            val isTestPreview = intent.getBooleanExtra(EXTRA_IS_TEST_PREVIEW, false)

            // If screen is locked, request unlock only when user taps "View Order"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                if (keyguardManager?.isKeyguardLocked == true) {
                    keyguardManager.requestDismissKeyguard(this, null)
                }
            }

            if (order != null && !isTestPreview) {
                val detailIntent = Intent(this, OrderDetailActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_ORDER, order)
                    putExtra(
                        MainActivity.EXTRA_AVAILABLE_STATUSES,
                        HashMap(prefsManager.getAvailableStatuses(order.safeSiteUrl))
                    )
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                startActivity(detailIntent)
            } else {
                val mainIntent = Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                startActivity(mainIntent)
            }
            finish()
        }

        binding.btnDismissAlert.setOnClickListener {
            stopAlertSoundAndVibration()
            cancelMatchingNotification()
            finish()
        }
    }

    private fun maybePlayAlertSoundAndVibration(targetIntent: Intent?) {
        val shouldPlayInActivity = targetIntent?.getBooleanExtra(EXTRA_PLAY_SOUND_IN_ACTIVITY, true) ?: true
        if (!shouldPlayInActivity) return

        val shouldLoop = prefsManager.loopAlertSound

        // 1. Play Notification Sound (single chime by default, not continuous alarm)
        try {
            val ringtoneType = when (prefsManager.alertSoundType) {
                PrefsManager.SOUND_TYPE_ALARM -> RingtoneManager.TYPE_ALARM
                PrefsManager.SOUND_TYPE_RINGTONE -> RingtoneManager.TYPE_RINGTONE
                else -> RingtoneManager.TYPE_NOTIFICATION
            }
            var soundUri = RingtoneManager.getDefaultUri(ringtoneType)
            if (soundUri == null) {
                soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            }

            val ringtone = RingtoneManager.getRingtone(applicationContext, soundUri)
            if (ringtone != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    val usage = if (ringtoneType == RingtoneManager.TYPE_ALARM) {
                        AudioAttributes.USAGE_ALARM
                    } else {
                        AudioAttributes.USAGE_NOTIFICATION
                    }
                    ringtone.audioAttributes = AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    ringtone.isLooping = shouldLoop
                }
                ringtone.play()
                activeRingtone = ringtone

                // If not set to loop, ensure any long tone stops cleanly after 3.5 seconds
                if (!shouldLoop) {
                    binding.root.postDelayed({
                        try {
                            if (activeRingtone?.isPlaying == true) {
                                activeRingtone?.stop()
                            }
                        } catch (_: Exception) {
                        }
                    }, 3500L)
                }
            }
        } catch (_: Exception) {
        }

        // 2. Short Notification Vibration if enabled
        if (prefsManager.vibrationEnabled) {
            try {
                val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                    vm?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                }

                val pattern = if (shouldLoop) {
                    longArrayOf(0L, 500L, 400L, 500L, 400L)
                } else {
                    longArrayOf(0L, 250L, 150L, 250L)
                }
                val repeatIndex = if (shouldLoop) 0 else -1

                if (vibrator != null && vibrator.hasVibrator()) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vibrator.vibrate(VibrationEffect.createWaveform(pattern, repeatIndex))
                    } else {
                        @Suppress("DEPRECATION")
                        vibrator.vibrate(pattern, repeatIndex)
                    }
                    activeVibrator = vibrator
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun stopAlertSoundAndVibration() {
        try {
            activeRingtone?.let {
                if (it.isPlaying) it.stop()
            }
            activeRingtone = null
        } catch (_: Exception) {
        }

        try {
            activeVibrator?.cancel()
            activeVibrator = null
        } catch (_: Exception) {
        }
    }

    private fun cancelMatchingNotification() {
        val order = alertOrder ?: return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.cancel(OrderMonitorService.computeNotificationId(order))
    }

    override fun onDestroy() {
        stopAlertSoundAndVibration()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ALERT_ORDER = "extra_alert_order"
        const val EXTRA_IS_TEST_PREVIEW = "extra_is_test_preview"
        const val EXTRA_PLAY_SOUND_IN_ACTIVITY = "extra_play_sound_in_activity"
    }
}
