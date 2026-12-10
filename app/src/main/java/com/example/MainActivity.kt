package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.ImageViewCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.adapter.OrderAdapter
import com.example.data.PrefsManager
import com.example.databinding.ActivityMainBinding
import com.example.model.ConnectedSite
import com.example.model.Order
import com.example.network.ApiClient
import com.example.service.OrderAlertDispatcher
import com.example.service.OrderMonitorService
import com.example.service.PushTokenManager
import com.example.service.QuickOrderFirebaseMessagingService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Multi-Website Order Management Dashboard (MainActivity)
 *
 * Compact, high-density merchant UI designed to maximize visible orders on screen:
 * - Compact deep emerald header with brand/store title, URL, live sync badge, and quick action icons.
 * - Compact single-row website switcher pills ("All Websites", site pills, "+ Add Site").
 * - Single horizontal 4-column statistics card (Total, Processing, On-Hold, Done).
 * - Compact search field + dedicated Filter & Sort button.
 * - Compact horizontally scrollable status tabs (Orders, Pending Payment, Processing, On-Hold, Completed, Cancelled).
 * - High-density order cards with pull-to-refresh and 24/7 background multi-site monitoring.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefsManager: PrefsManager
    private lateinit var orderAdapter: OrderAdapter

    private val allOrders = mutableListOf<Order>()
    private var availableStatuses: LinkedHashMap<String, String> = linkedMapOf()

    private var selectedWebsiteFilter: String = PrefsManager.SITE_FILTER_ALL
    private var selectedStatusFilter: String = FILTER_ALL
    private var currentSearchQuery: String = ""
    private var selectedCourierFilter: Int = COURIER_FILTER_ALL
    private var selectedSortOption: Int = SORT_NEWEST_FIRST
    private var hasPromptedFullScreenPermissions: Boolean = false

    private val monitorStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                OrderMonitorService.ACTION_MONITOR_STATE_CHANGED -> {
                    updateHeaderTitles()
                    updatePushLimitBanner()
                }
                QuickOrderFirebaseMessagingService.ACTION_NEW_ORDER_PUSH_RECEIVED -> {
                    fetchAllWebsitesOrders()
                }
            }
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        startOrderMonitorServiceAndRequestBatteryExemption()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefsManager = PrefsManager(this)

        if (!prefsManager.isConnected()) {
            navigateToLogin(addAnother = false)
            return
        }

        selectedWebsiteFilter = prefsManager.activeSiteFilter

        enableEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Crisp white status bar icons over the deep emerald header
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
        }

        applyWindowInsets()
        setupHeaderActions()
        setupRecyclerView()
        setupSearchFilterAndStats()

        availableStatuses = prefsManager.getAvailableStatuses()
        orderAdapter.updateStatusLabels(availableStatuses)
        rebuildWebsiteSwitcherPills()
        rebuildStatusTabs()

        initBackgroundOrderMonitor()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter().apply {
            addAction(OrderMonitorService.ACTION_MONITOR_STATE_CHANGED)
            addAction(QuickOrderFirebaseMessagingService.ACTION_NEW_ORDER_PUSH_RECEIVED)
        }
        ContextCompat.registerReceiver(
            this,
            monitorStateReceiver,
            filter,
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
            navigateToLogin(addAnother = false)
            return
        }
        selectedWebsiteFilter = prefsManager.activeSiteFilter
        com.example.navigation.AppNavShell.syncOnResume(
            binding.bottomNav,
            binding.navView,
            prefsManager,
            com.example.navigation.AppNavShell.TopLevelTab.ORDERS
        )
        rebuildWebsiteSwitcherPills()
        updateHeaderTitles()
        updatePushLimitBanner()
        fetchAllWebsitesOrders()
    }

    private fun initBackgroundOrderMonitor() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        startOrderMonitorServiceAndRequestBatteryExemption()
    }

    @SuppressLint("BatteryLife")
    private fun startOrderMonitorServiceAndRequestBatteryExemption() {
        PushTokenManager.syncStoredTokenForAllSites(this)
        PushTokenManager.syncPeriodicHealthCheckSchedule(this)

        if (prefsManager.backgroundMonitorEnabled) {
            OrderMonitorService.startService(this)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
                val pkg = packageName
                if (powerManager != null && !powerManager.isIgnoringBatteryOptimizations(pkg)) {
                    try {
                        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                            data = Uri.parse("package:$pkg")
                        }
                        startActivity(intent)
                        return
                    } catch (_: Exception) {
                        try {
                            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            return
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }

        checkFullScreenAlertPermissionsOnce()
    }

    private fun checkFullScreenAlertPermissionsOnce() {
        if (hasPromptedFullScreenPermissions || !prefsManager.fullScreenAlertEnabled) return

        val needsOverlay = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            !Settings.canDrawOverlays(this)

        val needsFullScreenIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.canUseFullScreenIntent() == false
        } else {
            false
        }

        if (!needsOverlay && !needsFullScreenIntent) return

        hasPromptedFullScreenPermissions = true

        val message = buildString {
            append("To show Full-Screen Order Notifications whether your screen is ON or OFF, Android requires:")
            if (needsOverlay) {
                append("\n\n• Display Over Other Apps (for Screen ON popup)")
            }
            if (needsFullScreenIntent) {
                append("\n• Full-Screen Lockscreen Alert (for Screen OFF popup)")
            }
        }

        AlertDialog.Builder(this)
            .setTitle("Enable Full-Screen Order Alerts")
            .setMessage(message)
            .setPositiveButton("Allow Now") { _, _ ->
                if (needsOverlay && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    try {
                        startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:$packageName")
                            )
                        )
                    } catch (_: Exception) {
                        startActivity(Intent(this, NotificationSettingsActivity::class.java))
                    }
                } else if (needsFullScreenIntent && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    try {
                        startActivity(
                            Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
                                data = Uri.parse("package:$packageName")
                            }
                        )
                    } catch (_: Exception) {
                        startActivity(Intent(this, NotificationSettingsActivity::class.java))
                    }
                }
            }
            .setNeutralButton("Alert Settings") { _, _ ->
                startActivity(Intent(this, NotificationSettingsActivity::class.java))
            }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun applyWindowInsets() {
        val initialAppBarTop = binding.appBarLayout.paddingTop
        val initialRootLeft = binding.mainRoot.paddingLeft
        val initialRootRight = binding.mainRoot.paddingRight
        val initialRvBottom = binding.rvOrders.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.mainRoot) { view, insets ->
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
            binding.rvOrders.setPadding(
                binding.rvOrders.paddingLeft,
                binding.rvOrders.paddingTop,
                binding.rvOrders.paddingRight,
                initialRvBottom + systemBars.bottom
            )
            insets
        }
    }

    private fun setupHeaderActions() {
        updateHeaderTitles()
        updatePushLimitBanner()

        binding.btnEnableLocalFromBanner.setOnClickListener {
            setBackgroundMonitorState(true)
            OrderAlertDispatcher.cancelPushLimitNotification(this)
        }

        binding.btnDismissPushBanner.setOnClickListener {
            prefsManager.pushLimitBannerDismissed = true
            updatePushLimitBanner()
        }

        binding.fabCreateOrder.setOnClickListener {
            val intent = Intent(this, CreateOrderActivity::class.java).apply {
                putExtra(CreateOrderActivity.EXTRA_SITE_URL, selectedWebsiteFilter)
            }
            startActivity(intent)
        }

        com.example.navigation.AppNavShell.bind(
            activity = this,
            drawerLayout = binding.drawerLayout,
            navigationView = binding.navView,
            bottomNav = binding.bottomNav,
            menuButton = binding.btnOpenDrawer,
            addStoreButton = binding.btnAddWebsite,
            activeTab = com.example.navigation.AppNavShell.TopLevelTab.ORDERS,
            prefsManager = prefsManager,
            activeSiteFilterProvider = { selectedWebsiteFilter },
            onRefreshRequested = { fetchAllWebsitesOrders() },
            onMonitorToggled = {
                updateHeaderTitles()
                updatePushLimitBanner()
            }
        )
    }

    private fun updatePushLimitBanner() {
        val shouldShow = prefsManager.pushLimitReached &&
            !prefsManager.backgroundMonitorEnabled &&
            !prefsManager.pushLimitBannerDismissed

        if (shouldShow) {
            binding.tvPushLimitBannerMsg.text = prefsManager.pushLimitMessage.ifBlank {
                getString(R.string.push_limit_default_message)
            }
            binding.cardPushLimitBanner.visibility = View.VISIBLE
        } else {
            binding.cardPushLimitBanner.visibility = View.GONE
        }
    }

    private fun openAnalyticsBoard() {
        AnalyticsActivity.cachedOrdersSnapshot = allOrders.toList()
        val intent = Intent(this, AnalyticsActivity::class.java).apply {
            putExtra(AnalyticsActivity.EXTRA_SITE_FILTER, selectedWebsiteFilter)
        }
        startActivity(intent)
    }

    private fun openProductsManager() {
        val intent = Intent(this, ProductsActivity::class.java).apply {
            putExtra(ProductsActivity.EXTRA_SITE_FILTER, selectedWebsiteFilter)
        }
        startActivity(intent)
    }

    private fun handleMonitorPillTap() {
        if (!prefsManager.backgroundMonitorEnabled) {
            setBackgroundMonitorState(true)
            return
        }

        val options = arrayOf(
            "Turn Off Background Check Now (Before Sleep)",
            "Set Automatic Night Sleep Schedule"
        )
        AlertDialog.Builder(this)
            .setTitle("Background Order Check")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> setBackgroundMonitorState(false)
                    1 -> startActivity(Intent(this, NotificationSettingsActivity::class.java))
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun setBackgroundMonitorState(enabled: Boolean) {
        prefsManager.backgroundMonitorEnabled = enabled
        PushTokenManager.syncPeriodicHealthCheckSchedule(this)
        if (enabled) {
            OrderAlertDispatcher.cancelPushLimitNotification(this)
            OrderMonitorService.startService(this)
            Toast.makeText(
                this,
                "Local Background Check turned ON",
                Toast.LENGTH_SHORT
            ).show()
        } else {
            OrderMonitorService.stopService(this)
            Toast.makeText(
                this,
                "Local Background Check turned OFF",
                Toast.LENGTH_SHORT
            ).show()
        }
        updateHeaderTitles()
        updatePushLimitBanner()
    }

    private fun updateHeaderTitles() {
        val sites = prefsManager.getConnectedSites()
        if (selectedWebsiteFilter == PrefsManager.SITE_FILTER_ALL) {
            if (sites.size == 1) {
                val single = sites.first()
                binding.tvHeaderTitle.text = single.displayName
                binding.tvHeaderSubtitle.text = single.siteUrl.removeSuffix("/")
            } else {
                binding.tvHeaderTitle.text = getString(R.string.app_name)
                binding.tvHeaderSubtitle.text = "${sites.size} Websites Connected • All Orders"
            }
        } else {
            val activeSite = prefsManager.getSiteByUrl(selectedWebsiteFilter)
            if (activeSite != null) {
                binding.tvHeaderTitle.text = activeSite.displayName
                binding.tvHeaderSubtitle.text = activeSite.siteUrl.removeSuffix("/")
            } else {
                binding.tvHeaderTitle.text = getString(R.string.app_name)
                binding.tvHeaderSubtitle.text = "${sites.size} Websites Connected"
            }
        }
        com.example.navigation.AppNavShell.refreshDrawerState(
            binding.navView,
            prefsManager,
            com.example.navigation.AppNavShell.TopLevelTab.ORDERS
        )
    }

    /**
     * Builds compact website selector pills inside the emerald header matching the reference layout:
     * - "All Websites (N) ▾"
     * - Individual site pills with blue globe icon
     * - "+ Add Site" soft mint pill
     */
    private fun rebuildWebsiteSwitcherPills() {
        val sites = prefsManager.getConnectedSites()
        if (sites.none { PrefsManager.normalizeBaseUrl(it.siteUrl).equals(selectedWebsiteFilter, ignoreCase = true) }) {
            selectedWebsiteFilter = PrefsManager.SITE_FILTER_ALL
            prefsManager.activeSiteFilter = PrefsManager.SITE_FILTER_ALL
        }

        binding.layoutWebsiteChips.removeAllViews()

        // 1. "All Websites (N) ▾" pill
        val allSelected = selectedWebsiteFilter == PrefsManager.SITE_FILTER_ALL
        val allPill = buildCompactHeaderPill(
            text = getString(R.string.chip_all_websites, sites.size),
            bgRes = R.drawable.bg_site_pill_dark,
            textColor = ContextCompat.getColor(this, R.color.white),
            leadingIconRes = null,
            trailingIconRes = R.drawable.ic_chevron_down_white,
            bold = allSelected
        ) {
            if (sites.size > 1 && selectedWebsiteFilter == PrefsManager.SITE_FILTER_ALL) {
                showQuickWebsitePickerDialog(sites)
            } else {
                selectWebsiteFilter(PrefsManager.SITE_FILTER_ALL)
            }
        }
        binding.layoutWebsiteChips.addView(allPill)

        // 2. Individual website pills
        for (site in sites) {
            val normalizedUrl = PrefsManager.normalizeBaseUrl(site.siteUrl)
            val isThisSiteActive = normalizedUrl.equals(selectedWebsiteFilter, ignoreCase = true) ||
                (sites.size == 1 && allSelected)

            val sitePill = buildCompactHeaderPill(
                text = site.displayName,
                bgRes = if (isThisSiteActive) R.drawable.bg_site_pill_white else R.drawable.bg_site_pill_dark,
                textColor = ContextCompat.getColor(
                    this,
                    if (isThisSiteActive) R.color.text_primary else R.color.white
                ),
                leadingIconRes = R.drawable.ic_globe_blue,
                trailingIconRes = null,
                bold = isThisSiteActive
            ) {
                selectWebsiteFilter(normalizedUrl)
            }
            binding.layoutWebsiteChips.addView(sitePill)
        }

        // 3. "+ Add Site" mint-white pill
        val addPill = buildCompactHeaderPill(
            text = getString(R.string.chip_add_website),
            bgRes = R.drawable.bg_site_pill_add,
            textColor = ContextCompat.getColor(this, R.color.brand_primary_dark),
            leadingIconRes = null,
            trailingIconRes = null,
            bold = true
        ) {
            navigateToLogin(addAnother = true)
        }
        binding.layoutWebsiteChips.addView(addPill)
    }

    private fun buildCompactHeaderPill(
        text: String,
        bgRes: Int,
        textColor: Int,
        leadingIconRes: Int?,
        trailingIconRes: Int?,
        bold: Boolean,
        onClick: () -> Unit
    ): View {
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(bgRes)
            setPadding(dp(11), 0, dp(11), 0)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(33)
            ).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { onClick() }
        }

        if (leadingIconRes != null) {
            val icon = ImageView(this).apply {
                setImageResource(leadingIconRes)
                layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply {
                    marginEnd = dp(6)
                }
            }
            pill.addView(icon)
        }

        val label = TextView(this).apply {
            this.text = text
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(null, if (bold) Typeface.BOLD else Typeface.NORMAL)
            maxLines = 1
        }
        pill.addView(label)

        if (trailingIconRes != null) {
            val chevron = ImageView(this).apply {
                setImageResource(trailingIconRes)
                layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply {
                    marginStart = dp(5)
                }
            }
            pill.addView(chevron)
        }

        return pill
    }

    private fun selectWebsiteFilter(siteFilter: String) {
        selectedWebsiteFilter = siteFilter
        prefsManager.activeSiteFilter = siteFilter
        rebuildWebsiteSwitcherPills()
        updateHeaderTitles()
        updateSummaryCountCards()
        rebuildStatusTabs()
        applyFiltersAndRefreshList()
    }

    private fun showQuickWebsitePickerDialog(sites: List<ConnectedSite>) {
        val labels = mutableListOf(getString(R.string.chip_all_websites, sites.size))
        labels.addAll(sites.map { it.displayName })

        AlertDialog.Builder(this)
            .setTitle("Select Website")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == 0) {
                    selectWebsiteFilter(PrefsManager.SITE_FILTER_ALL)
                } else {
                    val chosen = sites[which - 1]
                    selectWebsiteFilter(PrefsManager.normalizeBaseUrl(chosen.siteUrl))
                }
            }
            .show()
    }

    private fun setupRecyclerView() {
        orderAdapter = OrderAdapter { clickedOrder ->
            onOrderSelected(clickedOrder)
        }

        binding.rvOrders.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = orderAdapter
            setHasFixedSize(false)
        }

        binding.swipeRefreshLayout.setColorSchemeResources(
            R.color.brand_primary,
            R.color.status_processing,
            R.color.status_completed
        )
        binding.swipeRefreshLayout.setOnRefreshListener {
            fetchAllWebsitesOrders()
        }
    }

    private fun setupSearchFilterAndStats() {
        binding.etSearch.doAfterTextChanged { editable ->
            currentSearchQuery = editable?.toString().orEmpty().trim()
            binding.btnClearSearch.visibility =
                if (currentSearchQuery.isNotEmpty()) View.VISIBLE else View.GONE
            applyFiltersAndRefreshList()
        }

        binding.btnClearSearch.setOnClickListener {
            binding.etSearch.setText("")
        }

        binding.btnFilter.setOnClickListener {
            showFilterAndSortDialog()
        }

        binding.cardSummaryTotal.setOnClickListener {
            selectStatusTab(FILTER_ALL)
        }
        binding.cardSummaryProcessing.setOnClickListener {
            selectStatusTab("processing")
        }
        binding.cardSummaryOnHold.setOnClickListener {
            selectStatusTab("on-hold")
        }
        binding.cardSummaryCompletedCancelled.setOnClickListener {
            selectStatusTab("completed")
        }
    }

    private fun showFilterAndSortDialog() {
        val options = arrayOf(
            "Sort: Newest Orders First${if (selectedSortOption == SORT_NEWEST_FIRST) " ✓" else ""}",
            "Sort: Oldest Orders First${if (selectedSortOption == SORT_OLDEST_FIRST) " ✓" else ""}",
            "Sort: Highest Amount First${if (selectedSortOption == SORT_AMOUNT_DESC) " ✓" else ""}",
            "Sort: Lowest Amount First${if (selectedSortOption == SORT_AMOUNT_ASC) " ✓" else ""}",
            "Courier: All Orders${if (selectedCourierFilter == COURIER_FILTER_ALL) " ✓" else ""}",
            "Courier: Any Courier Booked${if (selectedCourierFilter == COURIER_FILTER_BOOKED) " ✓" else ""}",
            "Courier: Steadfast Only${if (selectedCourierFilter == COURIER_FILTER_STEADFAST) " ✓" else ""}",
            "Courier: Pathao Only${if (selectedCourierFilter == COURIER_FILTER_PATHAO) " ✓" else ""}",
            "Courier: Not Sent to Courier${if (selectedCourierFilter == COURIER_FILTER_UNBOOKED) " ✓" else ""}"
        )

        AlertDialog.Builder(this)
            .setTitle("Filter & Sort Orders")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> selectedSortOption = SORT_NEWEST_FIRST
                    1 -> selectedSortOption = SORT_OLDEST_FIRST
                    2 -> selectedSortOption = SORT_AMOUNT_DESC
                    3 -> selectedSortOption = SORT_AMOUNT_ASC
                    4 -> selectedCourierFilter = COURIER_FILTER_ALL
                    5 -> selectedCourierFilter = COURIER_FILTER_BOOKED
                    6 -> selectedCourierFilter = COURIER_FILTER_STEADFAST
                    7 -> selectedCourierFilter = COURIER_FILTER_PATHAO
                    8 -> selectedCourierFilter = COURIER_FILTER_UNBOOKED
                }
                updateFilterButtonStyle()
                applyFiltersAndRefreshList()
            }
            .setNeutralButton("Reset Filters") { _, _ ->
                selectedSortOption = SORT_NEWEST_FIRST
                selectedCourierFilter = COURIER_FILTER_ALL
                selectedStatusFilter = FILTER_ALL
                binding.etSearch.setText("")
                updateFilterButtonStyle()
                rebuildStatusTabs()
                applyFiltersAndRefreshList()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun updateFilterButtonStyle() {
        val isExtraFilterActive = selectedSortOption != SORT_NEWEST_FIRST ||
            selectedCourierFilter != COURIER_FILTER_ALL
        binding.btnFilter.setBackgroundResource(
            if (isExtraFilterActive) R.drawable.bg_filter_btn_active else R.drawable.bg_search_box
        )
    }

    /**
     * Rebuilds the compact horizontally scrollable Order Status Tabs row:
     * Orders (N), Pending Payment, Processing, On-Hold, Completed, Cancelled (+ any extra server statuses).
     */
    private fun rebuildStatusTabs() {
        binding.layoutStatusTabs.removeAllViews()

        val ordersCount = getOrdersMatchingWebsiteFilter().size
        val orderedTabs = LinkedHashMap<String, String>()
        orderedTabs[FILTER_ALL] = "${getString(R.string.chip_all_orders)} ($ordersCount)"
        orderedTabs["pending"] = "Pending Payment"
        orderedTabs["processing"] = "Processing"
        orderedTabs["on-hold"] = "On-Hold"
        orderedTabs["completed"] = "Completed"
        orderedTabs["cancelled"] = "Cancelled"

        // Merge any custom statuses returned by WordPress API
        for ((rawKey, rawLabel) in availableStatuses) {
            val key = rawKey.trim().lowercase(Locale.ROOT)
            if (key.isEmpty() || key == "pending" || key == "pending-payment") continue
            if (!orderedTabs.containsKey(key)) {
                orderedTabs[key] = rawLabel
            }
        }

        for ((statusKey, label) in orderedTabs) {
            val isActive = selectedStatusFilter == statusKey
            val tabView = buildStatusTabView(statusKey, label, isActive)
            binding.layoutStatusTabs.addView(tabView)
        }
    }

    private fun buildStatusTabView(statusKey: String, label: String, isActive: Boolean): View {
        val tab = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(if (isActive) R.drawable.bg_tab_active else R.drawable.bg_tab_inactive)
            setPadding(dp(10), 0, dp(11), 0)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(33)
            ).apply {
                marginEnd = dp(7)
            }
            setOnClickListener {
                selectStatusTab(statusKey)
            }
        }

        val iconRes = when (statusKey) {
            FILTER_ALL -> R.drawable.ic_tab_orders
            "pending", "pending-payment" -> R.drawable.ic_tab_pending
            "processing" -> R.drawable.ic_tab_processing
            "on-hold" -> R.drawable.ic_tab_on_hold
            "completed" -> R.drawable.ic_tab_completed
            "cancelled", "failed", "refunded" -> R.drawable.ic_tab_cancelled
            else -> R.drawable.ic_tab_orders
        }

        val contentColor = ContextCompat.getColor(
            this,
            if (isActive) R.color.white else R.color.text_primary
        )

        val icon = ImageView(this).apply {
            setImageResource(iconRes)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(contentColor))
            layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply {
                marginEnd = dp(6)
            }
        }
        tab.addView(icon)

        val textView = TextView(this).apply {
            text = label
            setTextColor(contentColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
        }
        tab.addView(textView)

        return tab
    }

    private fun selectStatusTab(statusKey: String) {
        selectedStatusFilter = statusKey
        rebuildStatusTabs()
        applyFiltersAndRefreshList()
    }

    /**
     * Fetches orders concurrently from ALL connected WordPress websites in parallel,
     * tagging each order with its origin `siteUrl` and `siteName`.
     */
    private fun fetchAllWebsitesOrders() {
        val sites = prefsManager.getConnectedSites()
        if (sites.isEmpty()) {
            navigateToLogin(addAnother = false)
            return
        }

        binding.swipeRefreshLayout.isRefreshing = true

        lifecycleScope.launch {
            try {
                val combinedOrders = mutableListOf<Order>()
                val mergedStatuses = LinkedHashMap<String, String>()
                var anySiteSucceeded = false
                var lastErrorMessage = "Unable to load orders."
                var limitReachedDetected = false
                var limitReachedServerMsg: String? = null
                var anySiteReportedPushOk = false

                val siteResults = withContext(Dispatchers.IO) {
                    sites.map { site ->
                        async {
                            try {
                                val service = ApiClient.getServiceForSite(site)
                                val response = service.getOrders()
                                Triple(site, response, null as Exception?)
                            } catch (e: Exception) {
                                Triple(site, null, e)
                            }
                        }
                    }.awaitAll()
                }

                for ((site, response, error) in siteResults) {
                    val normalizedSiteUrl = PrefsManager.normalizeBaseUrl(site.siteUrl)

                    if (response != null && response.isSuccessful) {
                        val body = response.body()
                        if (body != null && body.success) {
                            anySiteSucceeded = true

                            val pushStatus = body.pushStatus?.trim()?.lowercase(Locale.ROOT).orEmpty()
                            if (pushStatus == "limit_reached" || pushStatus == "error") {
                                limitReachedDetected = true
                                if (!body.pushLimitMessage.isNullOrBlank()) {
                                    limitReachedServerMsg = body.pushLimitMessage
                                }
                            } else if (pushStatus == "ok") {
                                anySiteReportedPushOk = true
                            }

                            val resolvedSiteName = body.siteName?.takeIf { it.isNotBlank() }
                                ?: site.displayName
                            val serverStatuses = body.availableStatuses.orEmpty()

                            prefsManager.updateSiteMetadata(
                                siteUrl = normalizedSiteUrl,
                                shopName = resolvedSiteName,
                                latestOrderId = body.latestOrderId,
                                statuses = serverStatuses,
                                steadfastConfigured = body.steadfastConfigured,
                                pathaoConfigured = body.pathaoConfigured
                            )

                            for ((k, v) in serverStatuses) {
                                if (k.isNotBlank() && v.isNotBlank()) {
                                    mergedStatuses[k] = v
                                }
                            }

                            val taggedOrders = body.orders.orEmpty().map { order ->
                                order.copy(
                                    siteUrl = normalizedSiteUrl,
                                    siteName = resolvedSiteName
                                )
                            }
                            combinedOrders.addAll(taggedOrders)
                        } else {
                            lastErrorMessage = "${site.displayName}: ${body?.message ?: "success=false"}"
                        }
                    } else if (response != null) {
                        lastErrorMessage = "${site.displayName}: HTTP ${response.code()}"
                    } else if (error != null) {
                        lastErrorMessage = "${site.displayName}: ${error.localizedMessage ?: "Network error"}"
                    }
                }

                if (limitReachedDetected) {
                    OrderAlertDispatcher.handlePushLimitDetected(
                        context = this@MainActivity,
                        prefsManager = prefsManager,
                        serverMessage = limitReachedServerMsg
                    )
                    PushTokenManager.syncPeriodicHealthCheckSchedule(this@MainActivity)
                } else if (anySiteReportedPushOk && prefsManager.pushLimitReached) {
                    prefsManager.clearPushLimitReached()
                    OrderAlertDispatcher.cancelPushLimitNotification(this@MainActivity)
                }

                if (mergedStatuses.isNotEmpty() && mergedStatuses != availableStatuses) {
                    availableStatuses = mergedStatuses
                    orderAdapter.updateStatusLabels(availableStatuses)
                }

                rebuildWebsiteSwitcherPills()
                updateHeaderTitles()
                updatePushLimitBanner()

                if (anySiteSucceeded) {
                    allOrders.clear()
                    allOrders.addAll(combinedOrders.sortedByDescending { it.id })
                    AnalyticsActivity.cachedOrdersSnapshot = allOrders.toList()

                    updateSummaryCountCards()
                    rebuildStatusTabs()
                    applyFiltersAndRefreshList()
                } else {
                    Toast.makeText(this@MainActivity, lastErrorMessage, Toast.LENGTH_SHORT).show()
                    updateEmptyStateIfNeeded(lastErrorMessage)
                }
            } catch (e: Exception) {
                val errorMsg = e.localizedMessage ?: "Network error while loading orders."
                Toast.makeText(this@MainActivity, errorMsg, Toast.LENGTH_SHORT).show()
                updateEmptyStateIfNeeded(errorMsg)
            } finally {
                binding.swipeRefreshLayout.isRefreshing = false
            }
        }
    }

    private fun updateSummaryCountCards() {
        val ordersForSelectedSite = getOrdersMatchingWebsiteFilter()

        val totalCount = ordersForSelectedSite.size
        var processingCount = 0
        var onHoldCount = 0
        var doneCount = 0

        for (order in ordersForSelectedSite) {
            when (order.safeStatus.lowercase(Locale.ROOT)) {
                "processing" -> processingCount++
                "on-hold" -> onHoldCount++
                "completed" -> doneCount++
            }
        }

        binding.tvCountTotal.text = totalCount.toString()
        binding.tvCountProcessing.text = processingCount.toString()
        binding.tvCountOnHold.text = onHoldCount.toString()
        binding.tvCountCompletedCancelled.text = doneCount.toString()
    }

    private fun getOrdersMatchingWebsiteFilter(): List<Order> {
        if (selectedWebsiteFilter == PrefsManager.SITE_FILTER_ALL) {
            return allOrders
        }
        val normalizedFilter = PrefsManager.normalizeBaseUrl(selectedWebsiteFilter)
        return allOrders.filter { order ->
            PrefsManager.normalizeBaseUrl(order.safeSiteUrl).equals(normalizedFilter, ignoreCase = true)
        }
    }

    private fun parseOrderAmount(rawTotal: String): Double {
        return rawTotal.replace(",", "").replace("৳", "").trim().toDoubleOrNull() ?: 0.0
    }

    private fun applyFiltersAndRefreshList() {
        val query = currentSearchQuery.lowercase(Locale.ROOT).removePrefix("#")
        val siteFilteredOrders = getOrdersMatchingWebsiteFilter()

        val filtered = siteFilteredOrders.filter { order ->
            val orderStatus = order.safeStatus.lowercase(Locale.ROOT)
            val statusMatches = when (selectedStatusFilter) {
                FILTER_ALL -> true
                "pending" -> orderStatus == "pending" || orderStatus == "pending-payment"
                else -> orderStatus == selectedStatusFilter
            }

            val courierMatches = when (selectedCourierFilter) {
                COURIER_FILTER_BOOKED -> order.hasCourierBooking
                COURIER_FILTER_STEADFAST -> order.isSteadfastBooked
                COURIER_FILTER_PATHAO -> order.isPathaoBooked
                COURIER_FILTER_UNBOOKED -> !order.hasCourierBooking
                else -> true
            }

            val searchMatches = if (query.isEmpty()) {
                true
            } else {
                order.id.toString().contains(query) ||
                    order.safeCustomerName.lowercase(Locale.ROOT).contains(query) ||
                    order.safePhone.lowercase(Locale.ROOT).contains(query) ||
                    order.safeAddress.lowercase(Locale.ROOT).contains(query) ||
                    order.safeSiteName.lowercase(Locale.ROOT).contains(query)
            }

            statusMatches && courierMatches && searchMatches
        }

        val sorted = when (selectedSortOption) {
            SORT_OLDEST_FIRST -> filtered.sortedBy { it.id }
            SORT_AMOUNT_DESC -> filtered.sortedByDescending { parseOrderAmount(it.safeTotal) }
            SORT_AMOUNT_ASC -> filtered.sortedBy { parseOrderAmount(it.safeTotal) }
            else -> filtered.sortedByDescending { it.id }
        }

        orderAdapter.submitList(sorted)

        if (sorted.isEmpty()) {
            binding.layoutEmptyState.visibility = View.VISIBLE
            binding.tvEmptyTitle.text = getString(R.string.empty_orders_title)
            binding.tvEmptySubtitle.text = getString(R.string.empty_orders_subtitle)
        } else {
            binding.layoutEmptyState.visibility = View.GONE
        }
    }

    private fun updateEmptyStateIfNeeded(errorSubtitle: String) {
        if (allOrders.isEmpty()) {
            binding.layoutEmptyState.visibility = View.VISIBLE
            binding.tvEmptyTitle.text = getString(R.string.empty_orders_title)
            binding.tvEmptySubtitle.text = errorSubtitle
        }
    }

    private fun onOrderSelected(order: Order) {
        val siteStatuses = prefsManager.getAvailableStatuses(order.safeSiteUrl)
        val intent = Intent(this, OrderDetailActivity::class.java).apply {
            putExtra(EXTRA_ORDER, order)
            putExtra(EXTRA_AVAILABLE_STATUSES, HashMap(siteStatuses))
        }
        startActivity(intent)
    }

    private fun showManageWebsitesDialog() {
        val sites = prefsManager.getConnectedSites()
        if (sites.isEmpty()) {
            navigateToLogin(addAnother = false)
            return
        }

        val items = sites.map { site ->
            "🌐 ${site.displayName}\n${site.siteUrl.removeSuffix("/")}  (Tap to Remove)"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Connected Websites (${sites.size})")
            .setItems(items) { _, which ->
                val targetSite = sites[which]
                confirmRemoveSingleWebsite(targetSite)
            }
            .setPositiveButton("+ Add Website") { _, _ ->
                navigateToLogin(addAnother = true)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun confirmRemoveSingleWebsite(site: ConnectedSite) {
        AlertDialog.Builder(this)
            .setTitle("Remove ${site.displayName}?")
            .setMessage("Remove ${site.siteUrl} from QuickOrder?")
            .setPositiveButton("Remove") { _, _ ->
                PushTokenManager.unregisterFromSitesAsync(this, listOf(site))
                prefsManager.removeSite(site.siteUrl)
                PushTokenManager.syncPeriodicHealthCheckSchedule(this)
                if (!prefsManager.isConnected()) {
                    OrderMonitorService.stopService(this)
                    navigateToLogin(addAnother = false)
                } else {
                    rebuildWebsiteSwitcherPills()
                    updateHeaderTitles()
                    fetchAllWebsitesOrders()
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun confirmDisconnectAllStores() {
        AlertDialog.Builder(this)
            .setTitle(R.string.dialog_disconnect_title)
            .setMessage(R.string.dialog_disconnect_message)
            .setPositiveButton(R.string.action_disconnect_confirm) { _, _ ->
                PushTokenManager.unregisterFromSitesAsync(this, prefsManager.getConnectedSites())
                OrderMonitorService.stopService(this)
                prefsManager.clearConnection()
                PushTokenManager.syncPeriodicHealthCheckSchedule(this)
                navigateToLogin(addAnother = false)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun navigateToLogin(addAnother: Boolean) {
        val intent = Intent(this, LoginActivity::class.java).apply {
            putExtra(LoginActivity.EXTRA_ADD_ANOTHER_SITE, addAnother)
            if (!addAnother) {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
        }
        startActivity(intent)
        if (!addAnother) {
            finish()
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    companion object {
        private const val FILTER_ALL = "all"

        private const val COURIER_FILTER_ALL = 0
        private const val COURIER_FILTER_BOOKED = 1
        private const val COURIER_FILTER_STEADFAST = 3
        private const val COURIER_FILTER_PATHAO = 4
        private const val COURIER_FILTER_UNBOOKED = 2

        private const val SORT_NEWEST_FIRST = 0
        private const val SORT_OLDEST_FIRST = 1
        private const val SORT_AMOUNT_DESC = 2
        private const val SORT_AMOUNT_ASC = 3

        private const val MENU_ID_REFRESH = 101
        private const val MENU_ID_ANALYTICS = 105
        private const val MENU_ID_PRODUCTS = 106
        private const val MENU_ID_TOGGLE_MONITOR = 104
        private const val MENU_ID_MANAGE_SITES = 102
        private const val MENU_ID_DISCONNECT = 103

        const val EXTRA_ORDER = "extra_order"
        const val EXTRA_AVAILABLE_STATUSES = "extra_available_statuses"
    }
}
