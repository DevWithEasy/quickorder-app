package com.example

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.data.PrefsManager
import com.example.databinding.ActivityStoresBinding
import com.example.databinding.ItemConnectedStoreBinding
import com.example.model.ConnectedSite
import com.example.navigation.AppNavShell
import com.example.service.OrderAlertDispatcher
import com.example.service.OrderMonitorService
import com.example.service.PushTokenManager

/**
 * Dedicated Connected Stores Management Screen
 *
 * Allows merchants to view all connected WooCommerce websites, switch orders to a
 * specific website, add another store via QR/manual login, remove individual stores,
 * and manage 24/7 background sync & alert settings.
 */
class StoresActivity : AppCompatActivity() {

    private lateinit var binding: ActivityStoresBinding
    private lateinit var prefsManager: PrefsManager
    private lateinit var storesAdapter: ConnectedStoresAdapter

    private val monitorStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == OrderMonitorService.ACTION_MONITOR_STATE_CHANGED) {
                refreshStoresAndStatus()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefsManager = PrefsManager(this)

        if (!prefsManager.isConnected()) {
            redirectToLogin()
            return
        }

        enableEdgeToEdge()
        binding = ActivityStoresBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
        }

        applyWindowInsets()
        setupNavigationShell()
        setupRecyclerView()
        setupClickListeners()
        refreshStoresAndStatus()
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this,
            monitorStateReceiver,
            IntentFilter(OrderMonitorService.ACTION_MONITOR_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStop() {
        try {
            unregisterReceiver(monitorStateReceiver)
        } catch (_: Exception) {
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (!prefsManager.isConnected()) {
            redirectToLogin()
            return
        }
        AppNavShell.syncOnResume(
            binding.bottomNav,
            binding.navView,
            prefsManager,
            AppNavShell.TopLevelTab.STORES
        )
        refreshStoresAndStatus()
    }

    private fun applyWindowInsets() {
        val initialAppBarTop = binding.appBarLayout.paddingTop
        val initialRootLeft = binding.storesRoot.paddingLeft
        val initialRootRight = binding.storesRoot.paddingRight
        val initialScrollBottom = binding.scrollStores.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.storesRoot) { view, insets ->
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
            binding.scrollStores.setPadding(
                binding.scrollStores.paddingLeft,
                binding.scrollStores.paddingTop,
                binding.scrollStores.paddingRight,
                initialScrollBottom + systemBars.bottom
            )
            insets
        }
    }

    private fun setupNavigationShell() {
        AppNavShell.bind(
            activity = this,
            drawerLayout = binding.drawerLayout,
            navigationView = binding.navView,
            bottomNav = binding.bottomNav,
            menuButton = binding.btnOpenDrawer,
            addStoreButton = binding.btnAddStore,
            activeTab = AppNavShell.TopLevelTab.STORES,
            prefsManager = prefsManager,
            activeSiteFilterProvider = { prefsManager.activeSiteFilter },
            onRefreshRequested = {
                refreshStoresAndStatus()
                Toast.makeText(this, "Stores refreshed", Toast.LENGTH_SHORT).show()
            },
            onMonitorToggled = {
                refreshStoresAndStatus()
            }
        )
    }

    private fun setupRecyclerView() {
        storesAdapter = ConnectedStoresAdapter(
            onViewOrders = { site ->
                val normalizedUrl = PrefsManager.normalizeBaseUrl(site.siteUrl)
                prefsManager.activeSiteFilter = normalizedUrl
                AppNavShell.navigateToTab(
                    this,
                    AppNavShell.TopLevelTab.ORDERS,
                    normalizedUrl
                )
            },
            onRemoveStore = { site ->
                confirmRemoveSingleStore(site)
            }
        )
        binding.rvStores.layoutManager = LinearLayoutManager(this)
        binding.rvStores.adapter = storesAdapter
    }

    private fun setupClickListeners() {
        binding.btnConnectAnotherStore.setOnClickListener {
            AppNavShell.openAddStoreScreen(this)
        }

        binding.btnOpenAlertSettings.setOnClickListener {
            startActivity(Intent(this, NotificationSettingsActivity::class.java))
        }

        binding.btnToggleMonitorQuick.setOnClickListener {
            val nextState = !prefsManager.backgroundMonitorEnabled
            prefsManager.backgroundMonitorEnabled = nextState
            PushTokenManager.syncPeriodicHealthCheckSchedule(this)
            if (nextState) {
                OrderAlertDispatcher.cancelPushLimitNotification(this)
                OrderMonitorService.startService(this)
                Toast.makeText(this, "Local Background Check turned ON", Toast.LENGTH_SHORT).show()
            } else {
                OrderMonitorService.stopService(this)
                Toast.makeText(this, "Local Background Check turned OFF", Toast.LENGTH_SHORT).show()
            }
            refreshStoresAndStatus()
        }

        binding.btnViewAllStoresOrders.setOnClickListener {
            prefsManager.activeSiteFilter = PrefsManager.SITE_FILTER_ALL
            AppNavShell.navigateToTab(
                this,
                AppNavShell.TopLevelTab.ORDERS,
                PrefsManager.SITE_FILTER_ALL
            )
        }

        binding.btnDisconnectAllStores.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.dialog_disconnect_title)
                .setMessage(R.string.dialog_disconnect_message)
                .setPositiveButton(R.string.action_disconnect_confirm) { _, _ ->
                    PushTokenManager.unregisterFromSitesAsync(this, prefsManager.getConnectedSites())
                    OrderMonitorService.stopService(this)
                    prefsManager.clearConnection()
                    PushTokenManager.syncPeriodicHealthCheckSchedule(this)
                    redirectToLogin()
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    private fun refreshStoresAndStatus() {
        val sites = prefsManager.getConnectedSites()
        val activeFilter = prefsManager.activeSiteFilter
        storesAdapter.submitList(sites, activeFilter)

        val siteCountLabel = "${sites.size} Website${if (sites.size == 1) "" else "s"} Connected"
        val monitorOn = prefsManager.backgroundMonitorEnabled
        val pushOn = prefsManager.pushNotificationsEnabled
        val limitHit = prefsManager.pushLimitReached
        val isSleepingNow = monitorOn && prefsManager.isInSleepWindow()

        val subtitleSuffix = if (!monitorOn && pushOn) "Push Alerts Active" else "${prefsManager.pollIntervalSeconds}s Poll"
        binding.tvStoresHeaderSubtitle.text = "$siteCountLabel • $subtitleSuffix"
        binding.tvStoresSectionHeader.text = "Your WooCommerce Stores (${sites.size})"

        when {
            !monitorOn && limitHit -> {
                binding.tvMonitorTitle.text = "Push Limit Reached • Check Needed"
                binding.tvMonitorStatusSummary.text =
                    prefsManager.pushLimitMessage.ifBlank { getString(R.string.push_limit_default_message) }
                binding.btnToggleMonitorQuick.setText(R.string.btn_enable_local_check)
                binding.ivMonitorBadge.setColorFilter(Color.parseColor("#D97706"))
            }
            !monitorOn && pushOn -> {
                binding.tvMonitorTitle.text = "Push Alerts Active • Local Check OFF"
                binding.tvMonitorStatusSummary.text =
                    "Real-time Push handles instant order alerts • Tap below to also poll locally"
                binding.btnToggleMonitorQuick.setText(R.string.action_resume_monitor)
                binding.ivMonitorBadge.setColorFilter(
                    ContextCompat.getColor(this, R.color.brand_primary)
                )
            }
            !monitorOn -> {
                binding.tvMonitorTitle.text = "Background Order Check OFF"
                binding.tvMonitorStatusSummary.text =
                    "Paused manually • Tap Resume to receive new order alerts"
                binding.btnToggleMonitorQuick.setText(R.string.action_resume_monitor)
                binding.ivMonitorBadge.setColorFilter(Color.parseColor("#D97706"))
            }
            isSleepingNow -> {
                val wakeLabel = PrefsManager.formatMinutesOfDay(prefsManager.sleepEndMinutes)
                binding.tvMonitorTitle.text = "Night Sleep Mode Active"
                binding.tvMonitorStatusSummary.text =
                    "Auto-paused during sleep hours • Resumes at $wakeLabel"
                binding.btnToggleMonitorQuick.setText(R.string.action_pause_monitor)
                binding.ivMonitorBadge.setColorFilter(Color.parseColor("#D97706"))
            }
            else -> {
                binding.tvMonitorTitle.text = "24/7 Background Order Sync"
                binding.tvMonitorStatusSummary.text =
                    "Active • Checking $siteCountLabel every ${prefsManager.pollIntervalSeconds}s"
                binding.btnToggleMonitorQuick.setText(R.string.action_pause_monitor)
                binding.ivMonitorBadge.setColorFilter(
                    ContextCompat.getColor(this, R.color.brand_primary)
                )
            }
        }

        AppNavShell.refreshDrawerState(
            binding.navView,
            prefsManager,
            AppNavShell.TopLevelTab.STORES
        )
    }

    private fun confirmRemoveSingleStore(site: ConnectedSite) {
        AlertDialog.Builder(this)
            .setTitle("Remove ${site.displayName}?")
            .setMessage("Disconnect ${site.siteUrl} from QuickOrder? You can reconnect it anytime.")
            .setPositiveButton(R.string.stores_remove) { _, _ ->
                PushTokenManager.unregisterFromSitesAsync(this, listOf(site))
                prefsManager.removeSite(site.siteUrl)
                PushTokenManager.syncPeriodicHealthCheckSchedule(this)
                val remaining = prefsManager.getConnectedSites()
                if (remaining.isEmpty()) {
                    OrderMonitorService.stopService(this)
                    prefsManager.clearConnection()
                    redirectToLogin()
                } else {
                    Toast.makeText(
                        this,
                        "${site.displayName} removed",
                        Toast.LENGTH_SHORT
                    ).show()
                    refreshStoresAndStatus()
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun redirectToLogin() {
        val intent = Intent(this, LoginActivity::class.java).apply {
            putExtra(LoginActivity.EXTRA_ADD_ANOTHER_SITE, false)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        startActivity(intent)
        finish()
    }

    private class ConnectedStoresAdapter(
        private val onViewOrders: (ConnectedSite) -> Unit,
        private val onRemoveStore: (ConnectedSite) -> Unit
    ) : RecyclerView.Adapter<ConnectedStoresAdapter.StoreViewHolder>() {

        private var items: List<ConnectedSite> = emptyList()
        private var activeSiteFilter: String = PrefsManager.SITE_FILTER_ALL

        fun submitList(sites: List<ConnectedSite>, activeFilter: String) {
            items = sites
            activeSiteFilter = activeFilter
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): StoreViewHolder {
            val binding = ItemConnectedStoreBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return StoreViewHolder(binding)
        }

        override fun onBindViewHolder(holder: StoreViewHolder, position: Int) {
            holder.bind(items[position], activeSiteFilter, items.size)
        }

        override fun getItemCount(): Int = items.size

        inner class StoreViewHolder(
            private val itemBinding: ItemConnectedStoreBinding
        ) : RecyclerView.ViewHolder(itemBinding.root) {

            fun bind(site: ConnectedSite, activeFilter: String, totalSites: Int) {
                val normalized = PrefsManager.normalizeBaseUrl(site.siteUrl)
                val isFilteredToThisSite = normalized.equals(activeFilter, ignoreCase = true) ||
                    (totalSites == 1 && activeFilter == PrefsManager.SITE_FILTER_ALL)

                itemBinding.tvStoreName.text = site.displayName
                itemBinding.tvStoreUrl.text = site.siteUrl.removeSuffix("/")

                if (isFilteredToThisSite) {
                    itemBinding.tvStoreStatusBadge.text = "ACTIVE"
                    itemBinding.tvStoreStatusBadge.setTextColor(Color.parseColor("#0F766E"))
                } else {
                    itemBinding.tvStoreStatusBadge.text = "SYNCED"
                    itemBinding.tvStoreStatusBadge.setTextColor(Color.parseColor("#475569"))
                }

                itemBinding.tvStoreSyncInfo.text = if (site.lastSeenOrderId > 0) {
                    "Last synced order: #${site.lastSeenOrderId} • Secret Key Verified"
                } else {
                    "Connected • Ready to sync orders"
                }

                itemBinding.btnViewStoreOrders.setOnClickListener {
                    onViewOrders(site)
                }

                itemBinding.btnRemoveStore.setOnClickListener {
                    onRemoveStore(site)
                }
            }
        }
    }
}
