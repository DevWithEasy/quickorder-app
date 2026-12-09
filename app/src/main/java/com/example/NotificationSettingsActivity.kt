package com.example

import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.data.PrefsManager
import com.example.databinding.ActivityNotificationSettingsBinding
import com.example.model.Order
import com.example.model.OrderItem
import com.example.service.OrderMonitorService

/**
 * Alert & Notification Settings Screen (NotificationSettingsActivity)
 *
 * Allows the merchant to customize:
 * - Full-Screen Incoming Order Alert popup (Screen ON via Display Over Other Apps + Screen OFF via Full-Screen Intent)
 * - Optional repeat sound toggle (Off by default -> single notification sound)
 * - Vibration on new order (on/off)
 * - Notification Sound Tone (Standard Notification Sound, Ringtone, or Alarm)
 * - Background Order Check Interval (15s, 30s, or 60s)
 * - Instant Preview & 5-Second Lock Screen / Home Screen Live Test
 */
class NotificationSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityNotificationSettingsBinding
    private lateinit var prefsManager: PrefsManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefsManager = PrefsManager(this)

        enableEdgeToEdge()
        binding = ActivityNotificationSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets()
        setupToolbar()
        loadCurrentSettingsIntoUi()
        setupListeners()
    }

    override fun onResume() {
        super.onResume()
        updateFullScreenPermissionBanner()
    }

    private fun applyWindowInsets() {
        val initialAppBarTop = binding.appBarLayout.paddingTop
        val initialRootLeft = binding.settingsRoot.paddingLeft
        val initialRootRight = binding.settingsRoot.paddingRight
        val initialContentBottom = binding.layoutSettingsContent.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.settingsRoot) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                initialRootLeft + systemBars.left,
                0,
                initialRootRight + systemBars.right,
                0
            )
            binding.appBarLayout.setPadding(
                binding.appBarLayout.paddingLeft,
                initialAppBarTop + systemBars.top,
                binding.appBarLayout.paddingRight,
                binding.appBarLayout.paddingBottom
            )
            binding.layoutSettingsContent.setPadding(
                binding.layoutSettingsContent.paddingLeft,
                binding.layoutSettingsContent.paddingTop,
                binding.layoutSettingsContent.paddingRight,
                initialContentBottom + systemBars.bottom
            )
            insets
        }
    }

    private fun setupToolbar() {
        binding.toolbarSettings.setNavigationOnClickListener {
            finish()
        }
    }

    private fun loadCurrentSettingsIntoUi() {
        binding.switchBackgroundMonitor.isChecked = prefsManager.backgroundMonitorEnabled
        binding.switchSleepSchedule.isChecked = prefsManager.sleepScheduleEnabled
        binding.tvSleepStartValue.text = PrefsManager.formatMinutesOfDay(prefsManager.sleepStartMinutes)
        binding.tvSleepEndValue.text = PrefsManager.formatMinutesOfDay(prefsManager.sleepEndMinutes)
        binding.layoutSleepTimeRow.visibility =
            if (prefsManager.sleepScheduleEnabled) View.VISIBLE else View.GONE
        updateMonitorRuntimeStatusUi()

        binding.switchFullScreenAlert.isChecked = prefsManager.fullScreenAlertEnabled
        binding.switchLoopSound.isChecked = prefsManager.loopAlertSound
        binding.switchVibration.isChecked = prefsManager.vibrationEnabled

        when (prefsManager.alertSoundType) {
            PrefsManager.SOUND_TYPE_ALARM -> binding.rbSoundAlarm.isChecked = true
            PrefsManager.SOUND_TYPE_RINGTONE -> binding.rbSoundRingtone.isChecked = true
            else -> binding.rbSoundNotification.isChecked = true
        }

        when (prefsManager.pollIntervalSeconds) {
            15 -> binding.rbPoll15.isChecked = true
            60 -> binding.rbPoll60.isChecked = true
            else -> binding.rbPoll30.isChecked = true
        }

        updateFullScreenPermissionBanner()
    }

    private fun updateMonitorRuntimeStatusUi() {
        val monitorOn = prefsManager.backgroundMonitorEnabled
        val isSleepingNow = monitorOn && prefsManager.isInSleepWindow()

        when {
            !monitorOn -> {
                binding.tvMonitorRuntimeStatus.text =
                    "⏸ Paused — Background order check is turned OFF"
                binding.tvMonitorRuntimeStatus.setTextColor(
                    ContextCompat.getColor(this, R.color.status_on_hold)
                )
            }
            isSleepingNow -> {
                binding.tvMonitorRuntimeStatus.text =
                    "🌙 Night Sleep Mode active — paused until ${PrefsManager.formatMinutesOfDay(prefsManager.sleepEndMinutes)}"
                binding.tvMonitorRuntimeStatus.setTextColor(
                    ContextCompat.getColor(this, R.color.status_on_hold)
                )
            }
            prefsManager.sleepScheduleEnabled -> {
                binding.tvMonitorRuntimeStatus.text =
                    "✓ Active (${prefsManager.pollIntervalSeconds}s) • Sleep auto-pause: ${prefsManager.getSleepWindowSummary()}"
                binding.tvMonitorRuntimeStatus.setTextColor(
                    ContextCompat.getColor(this, R.color.brand_primary_dark)
                )
            }
            else -> {
                binding.tvMonitorRuntimeStatus.text =
                    "✓ Active — checking orders every ${prefsManager.pollIntervalSeconds} seconds"
                binding.tvMonitorRuntimeStatus.setTextColor(
                    ContextCompat.getColor(this, R.color.brand_primary_dark)
                )
            }
        }
    }

    private fun updateFullScreenPermissionBanner() {
        val fullScreenEnabled = prefsManager.fullScreenAlertEnabled

        val canDrawOverlays = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else {
            true
        }

        val canUseFullScreenIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.canUseFullScreenIntent() ?: true
        } else {
            true
        }

        binding.btnGrantOverlayPermission.visibility =
            if (fullScreenEnabled && !canDrawOverlays) View.VISIBLE else View.GONE

        binding.btnGrantFullScreenPermission.visibility =
            if (fullScreenEnabled && !canUseFullScreenIntent) View.VISIBLE else View.GONE

        if (!fullScreenEnabled) {
            binding.tvPermissionStatus.visibility = View.GONE
        } else {
            binding.tvPermissionStatus.visibility = View.VISIBLE
            if (canDrawOverlays && canUseFullScreenIntent) {
                binding.tvPermissionStatus.text = getString(R.string.status_permissions_all_ready)
                binding.tvPermissionStatus.setTextColor(
                    ContextCompat.getColor(this, R.color.brand_primary_dark)
                )
            } else {
                binding.tvPermissionStatus.text = getString(R.string.status_permissions_needed)
                binding.tvPermissionStatus.setTextColor(
                    ContextCompat.getColor(this, R.color.status_on_hold)
                )
            }
        }
    }

    private fun setupListeners() {
        binding.switchBackgroundMonitor.setOnCheckedChangeListener { _, isChecked ->
            prefsManager.backgroundMonitorEnabled = isChecked
            if (isChecked) {
                OrderMonitorService.startService(this)
                Toast.makeText(
                    this,
                    "Background order check turned ON",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                OrderMonitorService.stopService(this)
                Toast.makeText(
                    this,
                    "Background order check turned OFF",
                    Toast.LENGTH_SHORT
                ).show()
            }
            updateMonitorRuntimeStatusUi()
        }

        binding.switchSleepSchedule.setOnCheckedChangeListener { _, isChecked ->
            prefsManager.sleepScheduleEnabled = isChecked
            binding.layoutSleepTimeRow.visibility = if (isChecked) View.VISIBLE else View.GONE
            OrderMonitorService.refreshSchedule(this)
            updateMonitorRuntimeStatusUi()
            if (isChecked) {
                Toast.makeText(
                    this,
                    "Night Sleep auto-pause: ${prefsManager.getSleepWindowSummary()}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        binding.btnSleepStartTime.setOnClickListener {
            showSleepTimePicker(isStart = true)
        }

        binding.btnSleepEndTime.setOnClickListener {
            showSleepTimePicker(isStart = false)
        }

        binding.switchFullScreenAlert.setOnCheckedChangeListener { _, isChecked ->
            prefsManager.fullScreenAlertEnabled = isChecked
            updateFullScreenPermissionBanner()
        }

        binding.btnGrantOverlayPermission.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                try {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                } catch (_: Exception) {
                    Toast.makeText(
                        this,
                        "Open Android Settings → Apps → QuickOrder → Display over other apps",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        binding.btnGrantFullScreenPermission.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                try {
                    val intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (_: Exception) {
                }
            }
        }

        binding.switchLoopSound.setOnCheckedChangeListener { _, isChecked ->
            prefsManager.loopAlertSound = isChecked
        }

        binding.switchVibration.setOnCheckedChangeListener { _, isChecked ->
            prefsManager.vibrationEnabled = isChecked
        }

        binding.rgSoundType.setOnCheckedChangeListener { _, checkedId ->
            prefsManager.alertSoundType = when (checkedId) {
                R.id.rbSoundAlarm -> PrefsManager.SOUND_TYPE_ALARM
                R.id.rbSoundRingtone -> PrefsManager.SOUND_TYPE_RINGTONE
                else -> PrefsManager.SOUND_TYPE_NOTIFICATION
            }
        }

        binding.rgPollInterval.setOnCheckedChangeListener { _, checkedId ->
            val seconds = when (checkedId) {
                R.id.rbPoll15 -> 15
                R.id.rbPoll60 -> 60
                else -> 30
            }
            prefsManager.pollIntervalSeconds = seconds
            Toast.makeText(
                this,
                "Background check interval set to every $seconds seconds",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.btnTestFullScreenAlert.setOnClickListener {
            val sampleOrder = Order(
                id = 999,
                status = "processing",
                total = "1,450",
                date = "Just now (Test Alert)",
                customerName = "Test Customer (Rahim Mia)",
                phone = "01700000000",
                address = "Mirpur 10, Dhaka",
                items = listOf(
                    OrderItem(name = "Premium Polo T-Shirt", qty = 1, total = "1,450")
                ),
                siteUrl = prefsManager.siteUrl,
                siteName = prefsManager.siteName.ifBlank { getString(R.string.app_name) }
            )

            val intent = Intent(this, FullscreenOrderAlertActivity::class.java).apply {
                putExtra(FullscreenOrderAlertActivity.EXTRA_ALERT_ORDER, sampleOrder)
                putExtra(FullscreenOrderAlertActivity.EXTRA_IS_TEST_PREVIEW, true)
                putExtra(FullscreenOrderAlertActivity.EXTRA_PLAY_SOUND_IN_ACTIVITY, true)
            }
            startActivity(intent)
        }

        binding.btnTestDelayedAlert.setOnClickListener {
            OrderMonitorService.scheduleDelayedTestAlert(this)
            Toast.makeText(
                this,
                "Full-screen test scheduled in 5 seconds! Lock your phone or go to Home screen now.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun showSleepTimePicker(isStart: Boolean) {
        val currentMinutes = if (isStart) prefsManager.sleepStartMinutes else prefsManager.sleepEndMinutes
        val initialHour = currentMinutes / 60
        val initialMinute = currentMinutes % 60

        TimePickerDialog(
            this,
            { _, hourOfDay, minute ->
                val newMinutes = hourOfDay * 60 + minute
                if (isStart) {
                    prefsManager.sleepStartMinutes = newMinutes
                    binding.tvSleepStartValue.text = PrefsManager.formatMinutesOfDay(newMinutes)
                } else {
                    prefsManager.sleepEndMinutes = newMinutes
                    binding.tvSleepEndValue.text = PrefsManager.formatMinutesOfDay(newMinutes)
                }
                OrderMonitorService.refreshSchedule(this)
                updateMonitorRuntimeStatusUi()
            },
            initialHour,
            initialMinute,
            false
        ).show()
    }
}
