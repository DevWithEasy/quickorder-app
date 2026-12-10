package com.example

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.example.analytics.AnalyticsPeriod
import com.example.analytics.DailyStat
import com.example.analytics.FullAnalyticsSnapshot
import com.example.analytics.OrderAnalyticsCalculator
import com.example.analytics.PeriodMetrics
import com.example.data.PrefsManager
import com.example.databinding.ActivityAnalyticsBinding
import com.example.model.Order
import com.example.navigation.AppNavShell
import com.example.network.ApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sales & Order Analytics Board (AnalyticsActivity)
 *
 * Gives merchants an instant overview of:
 * - Today's orders & sales
 * - Last 7 days orders & sales
 * - Last 30 days (1 month) orders & sales
 * - Average order value & Steadfast courier booking count
 * - Interactive 7-day bar chart (toggleable between Sales ৳ and Orders #)
 * - Order status breakdown across Today / 7 Days / 30 Days / All
 * - Top-selling products ranked by quantity
 */
class AnalyticsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAnalyticsBinding
    private lateinit var prefsManager: PrefsManager

    private val allOrders = mutableListOf<Order>()
    private var selectedSiteFilter: String = PrefsManager.SITE_FILTER_ALL
    private var selectedDetailPeriod: AnalyticsPeriod = AnalyticsPeriod.TODAY
    private var isRevenueChartMode: Boolean = true
    private var selectedChartDayIndex: Int = 6
    private var latestSnapshot: FullAnalyticsSnapshot? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefsManager = PrefsManager(this)

        if (!prefsManager.isConnected()) {
            redirectToLogin()
            return
        }

        enableEdgeToEdge()
        binding = ActivityAnalyticsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
        }

        selectedSiteFilter = intent.getStringExtra(EXTRA_SITE_FILTER)
            ?.takeIf { it.isNotBlank() }
            ?: prefsManager.activeSiteFilter

        loadInitialOrdersFromIntent()
        applyWindowInsets()
        setupNavigationShell()
        setupListeners()
        rebuildSitePills()
        recomputeAndRender()

        // If no orders passed in Intent, fetch fresh immediately
        if (allOrders.isEmpty()) {
            fetchFreshOrders()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val passedFilter = intent.getStringExtra(EXTRA_SITE_FILTER)?.takeIf { it.isNotBlank() }
        if (passedFilter != null) {
            selectedSiteFilter = passedFilter
        }
        if (cachedOrdersSnapshot.isNotEmpty() && allOrders.isEmpty()) {
            allOrders.addAll(cachedOrdersSnapshot)
        }
        rebuildSitePills()
        recomputeAndRender()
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
            AppNavShell.TopLevelTab.ANALYTICS
        )
        if (cachedOrdersSnapshot.isNotEmpty() && allOrders.isEmpty()) {
            allOrders.addAll(cachedOrdersSnapshot)
        }
        rebuildSitePills()
        recomputeAndRender()
    }

    private fun redirectToLogin() {
        val intent = Intent(this, LoginActivity::class.java).apply {
            putExtra(LoginActivity.EXTRA_ADD_ANOTHER_SITE, false)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        startActivity(intent)
        finish()
    }

    private fun setupNavigationShell() {
        AppNavShell.bind(
            activity = this,
            drawerLayout = binding.drawerLayout,
            navigationView = binding.navView,
            bottomNav = binding.bottomNav,
            menuButton = binding.btnOpenDrawer,
            addStoreButton = binding.btnAddStore,
            activeTab = AppNavShell.TopLevelTab.ANALYTICS,
            prefsManager = prefsManager,
            activeSiteFilterProvider = { selectedSiteFilter },
            onRefreshRequested = { fetchFreshOrders() },
            onMonitorToggled = {
                AppNavShell.refreshDrawerState(
                    binding.navView,
                    prefsManager,
                    AppNavShell.TopLevelTab.ANALYTICS
                )
            }
        )
    }

    @Suppress("DEPRECATION")
    private fun loadInitialOrdersFromIntent() {
        val snapshot = cachedOrdersSnapshot
        if (snapshot.isNotEmpty()) {
            allOrders.clear()
            allOrders.addAll(snapshot)
            return
        }

        val passedOrders: ArrayList<Order>? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getSerializableExtra(EXTRA_ORDERS, ArrayList::class.java)
                    ?.filterIsInstance<Order>()
                    ?.let { ArrayList(it) }
            } else {
                (intent.getSerializableExtra(EXTRA_ORDERS) as? ArrayList<*>)
                    ?.filterIsInstance<Order>()
                    ?.let { ArrayList(it) }
            }

        if (!passedOrders.isNullOrEmpty()) {
            allOrders.clear()
            allOrders.addAll(passedOrders)
        }
    }

    private fun applyWindowInsets() {
        val initialAppBarTop = binding.appBarLayout.paddingTop
        val initialRootLeft = binding.analyticsRoot.paddingLeft
        val initialRootRight = binding.analyticsRoot.paddingRight
        val initialContentBottom = binding.layoutAnalyticsContent.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.analyticsRoot) { view, insets ->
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
            binding.layoutAnalyticsContent.setPadding(
                binding.layoutAnalyticsContent.paddingLeft,
                binding.layoutAnalyticsContent.paddingTop,
                binding.layoutAnalyticsContent.paddingRight,
                initialContentBottom + systemBars.bottom
            )
            insets
        }
    }

    private fun setupListeners() {
        binding.swipeRefreshAnalytics.setColorSchemeResources(
            R.color.brand_primary,
            R.color.status_processing,
            R.color.status_completed
        )
        binding.swipeRefreshAnalytics.setOnRefreshListener {
            fetchFreshOrders()
        }

        binding.btnChartModeRevenue.setOnClickListener {
            if (!isRevenueChartMode) {
                isRevenueChartMode = true
                updateChartModeButtons()
                renderChart()
            }
        }

        binding.btnChartModeOrders.setOnClickListener {
            if (isRevenueChartMode) {
                isRevenueChartMode = false
                updateChartModeButtons()
                renderChart()
            }
        }

        binding.cardAnalyticsToday.setOnClickListener {
            selectDetailPeriod(AnalyticsPeriod.TODAY)
        }
        binding.cardAnalyticsWeek.setOnClickListener {
            selectDetailPeriod(AnalyticsPeriod.LAST_7_DAYS)
        }
        binding.cardAnalyticsMonth.setOnClickListener {
            selectDetailPeriod(AnalyticsPeriod.LAST_30_DAYS)
        }
        binding.cardAnalyticsAvg.setOnClickListener {
            selectDetailPeriod(AnalyticsPeriod.LAST_30_DAYS)
        }
    }

    private fun rebuildSitePills() {
        val sites = prefsManager.getConnectedSites()
        if (sites.none { PrefsManager.normalizeBaseUrl(it.siteUrl).equals(selectedSiteFilter, ignoreCase = true) }) {
            selectedSiteFilter = PrefsManager.SITE_FILTER_ALL
        }

        binding.layoutAnalyticsSiteChips.removeAllViews()

        val allSelected = selectedSiteFilter == PrefsManager.SITE_FILTER_ALL
        val allPill = buildSitePill(
            text = getString(R.string.chip_all_websites, sites.size),
            bgRes = if (allSelected) R.drawable.bg_site_pill_white else R.drawable.bg_site_pill_dark,
            textColor = ContextCompat.getColor(
                this,
                if (allSelected) R.color.text_primary else R.color.white
            ),
            leadingIconRes = null,
            bold = allSelected
        ) {
            selectedSiteFilter = PrefsManager.SITE_FILTER_ALL
            rebuildSitePills()
            recomputeAndRender()
        }
        binding.layoutAnalyticsSiteChips.addView(allPill)

        for (site in sites) {
            val normalizedUrl = PrefsManager.normalizeBaseUrl(site.siteUrl)
            val isActive = normalizedUrl.equals(selectedSiteFilter, ignoreCase = true)
            val pill = buildSitePill(
                text = site.displayName,
                bgRes = if (isActive) R.drawable.bg_site_pill_white else R.drawable.bg_site_pill_dark,
                textColor = ContextCompat.getColor(
                    this,
                    if (isActive) R.color.text_primary else R.color.white
                ),
                leadingIconRes = R.drawable.ic_globe_blue,
                bold = isActive
            ) {
                selectedSiteFilter = normalizedUrl
                rebuildSitePills()
                recomputeAndRender()
            }
            binding.layoutAnalyticsSiteChips.addView(pill)
        }

        // Subtitle update
        if (selectedSiteFilter == PrefsManager.SITE_FILTER_ALL) {
            binding.tvAnalyticsScopeSubtitle.text =
                if (sites.size <= 1) {
                    sites.firstOrNull()?.displayName ?: getString(R.string.app_name)
                } else {
                    "All ${sites.size} Connected Websites • Sales Report"
                }
        } else {
            val activeSite = prefsManager.getSiteByUrl(selectedSiteFilter)
            binding.tvAnalyticsScopeSubtitle.text =
                "${activeSite?.displayName ?: "Store"} • Sales Report"
        }
    }

    private fun buildSitePill(
        text: String,
        bgRes: Int,
        textColor: Int,
        leadingIconRes: Int?,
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
                dp(32)
            ).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { onClick() }
        }

        if (leadingIconRes != null) {
            val icon = ImageView(this).apply {
                setImageResource(leadingIconRes)
                layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply {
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
        return pill
    }

    private fun getScopedOrders(): List<Order> {
        if (selectedSiteFilter == PrefsManager.SITE_FILTER_ALL) {
            return allOrders
        }
        val normalizedFilter = PrefsManager.normalizeBaseUrl(selectedSiteFilter)
        return allOrders.filter { order ->
            PrefsManager.normalizeBaseUrl(order.safeSiteUrl)
                .equals(normalizedFilter, ignoreCase = true)
        }
    }

    private fun recomputeAndRender() {
        val scopedOrders = getScopedOrders()
        val snapshot = OrderAnalyticsCalculator.calculate(scopedOrders)
        latestSnapshot = snapshot

        // 1. Summary KPI Cards
        binding.tvTodaySales.text = OrderAnalyticsCalculator.formatTaka(snapshot.today.validSales)
        binding.tvTodayOrders.text = formatOrdersCountText(snapshot.today, "today")

        binding.tvWeekSales.text = OrderAnalyticsCalculator.formatTaka(snapshot.last7Days.validSales)
        binding.tvWeekOrders.text = formatOrdersCountText(snapshot.last7Days, "in 7 days")

        binding.tvMonthSales.text = OrderAnalyticsCalculator.formatTaka(snapshot.last30Days.validSales)
        binding.tvMonthOrders.text = formatOrdersCountText(snapshot.last30Days, "in 30 days")

        val avgSource = if (snapshot.last30Days.validOrders > 0) snapshot.last30Days else snapshot.allTime
        binding.tvAvgOrderValue.text = OrderAnalyticsCalculator.formatTaka(avgSource.avgOrderValue)
        binding.tvSteadfastBookedSummary.text = if (avgSource.pathaoBookedCount > 0) {
            "${avgSource.steadfastBookedCount} SF • ${avgSource.pathaoBookedCount} Pathao"
        } else {
            "${avgSource.steadfastBookedCount} Steadfast"
        }

        // 2. 7-Day Bar Chart
        updateChartModeButtons()
        renderChart()

        // 3. Breakdown & Top Products for selected detail period
        rebuildPeriodTabs()
        renderBreakdownAndTopProducts(scopedOrders, snapshot)

        // 4. Footer Scope Note
        binding.tvSyncedOrdersFooter.text =
            "Calculated from ${snapshot.totalSyncedCount} synced order${if (snapshot.totalSyncedCount == 1) "" else "s"} • Cancelled/refunded excluded from sales"
    }

    private fun formatOrdersCountText(metrics: PeriodMetrics, suffix: String): String {
        val base = "${metrics.totalOrders} order${if (metrics.totalOrders == 1) "" else "s"} $suffix"
        return if (metrics.cancelledOrders > 0) {
            "$base (${metrics.cancelledOrders} cancel)"
        } else {
            base
        }
    }

    private fun updateChartModeButtons() {
        if (isRevenueChartMode) {
            binding.btnChartModeRevenue.setBackgroundResource(R.drawable.bg_tab_active)
            binding.btnChartModeRevenue.setTextColor(ContextCompat.getColor(this, R.color.white))
            binding.btnChartModeOrders.background = null
            binding.btnChartModeOrders.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        } else {
            binding.btnChartModeOrders.setBackgroundResource(R.drawable.bg_tab_active)
            binding.btnChartModeOrders.setTextColor(ContextCompat.getColor(this, R.color.white))
            binding.btnChartModeRevenue.background = null
            binding.btnChartModeRevenue.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        }
    }

    private fun renderChart() {
        val dailyStats = latestSnapshot?.daily7Stats.orEmpty()
        if (dailyStats.isEmpty()) return

        val clampedIdx = selectedChartDayIndex.coerceIn(0, dailyStats.lastIndex)
        selectedChartDayIndex = clampedIdx
        updateSelectedDayLabel(dailyStats[clampedIdx])

        binding.salesBarChart.setData(
            dailyStats = dailyStats,
            showRevenueMode = isRevenueChartMode,
            selectedBarIndex = clampedIdx
        ) { stat ->
            val idx = dailyStats.indexOf(stat)
            if (idx >= 0) {
                selectedChartDayIndex = idx
            }
            updateSelectedDayLabel(stat)
        }
    }

    private fun updateSelectedDayLabel(stat: DailyStat) {
        val orderWord = if (stat.validOrders == 1) "order" else "orders"
        val cancelNote = if (stat.totalOrders > stat.validOrders) {
            " (+${stat.totalOrders - stat.validOrders} cancel)"
        } else {
            ""
        }
        binding.tvSelectedDaySummary.text =
            "${stat.fullDateLabel}: ${stat.validOrders} $orderWord$cancelNote • ${OrderAnalyticsCalculator.formatTaka(stat.validSales)}"
    }

    private fun selectDetailPeriod(period: AnalyticsPeriod) {
        selectedDetailPeriod = period
        rebuildPeriodTabs()
        val snapshot = latestSnapshot ?: return
        renderBreakdownAndTopProducts(getScopedOrders(), snapshot)
    }

    private fun rebuildPeriodTabs() {
        binding.layoutBreakdownPeriodTabs.removeAllViews()

        val periods = listOf(
            AnalyticsPeriod.TODAY to "Today",
            AnalyticsPeriod.LAST_7_DAYS to "7 Days",
            AnalyticsPeriod.LAST_30_DAYS to "30 Days",
            AnalyticsPeriod.ALL_TIME to "All Synced"
        )

        periods.forEachIndexed { index, (period, label) ->
            val isActive = period == selectedDetailPeriod
            val chip = TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                setBackgroundResource(if (isActive) R.drawable.bg_tab_active else R.drawable.bg_tab_inactive)
                setTextColor(
                    ContextCompat.getColor(
                        this@AnalyticsActivity,
                        if (isActive) R.color.white else R.color.text_primary
                    )
                )
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(11), dp(6), dp(11), dp(6))
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    if (index < periods.lastIndex) marginEnd = dp(6)
                }
                setOnClickListener {
                    selectDetailPeriod(period)
                }
            }
            binding.layoutBreakdownPeriodTabs.addView(chip)
        }
    }

    private fun renderBreakdownAndTopProducts(
        scopedOrders: List<Order>,
        snapshot: FullAnalyticsSnapshot
    ) {
        val metrics = when (selectedDetailPeriod) {
            AnalyticsPeriod.TODAY -> snapshot.today
            AnalyticsPeriod.LAST_7_DAYS -> snapshot.last7Days
            AnalyticsPeriod.LAST_30_DAYS -> snapshot.last30Days
            AnalyticsPeriod.ALL_TIME -> snapshot.allTime
        }

        val periodTitle = when (selectedDetailPeriod) {
            AnalyticsPeriod.TODAY -> "Today"
            AnalyticsPeriod.LAST_7_DAYS -> "Last 7 Days"
            AnalyticsPeriod.LAST_30_DAYS -> "Last 30 Days"
            AnalyticsPeriod.ALL_TIME -> "All Synced"
        }
        binding.tvTopProductsPeriodBadge.text = periodTitle

        // Render Status Breakdown Rows
        binding.layoutStatusBreakdownRows.removeAllViews()
        val totalOrders = metrics.totalOrders.coerceAtLeast(1)

        data class BreakdownRow(
            val label: String,
            val count: Int,
            val sales: Double,
            val colorHex: String
        )

        val rows = listOf(
            BreakdownRow("Processing", metrics.processingCount, metrics.processingSales, "#0284C7"),
            BreakdownRow("Completed / Done", metrics.completedCount, metrics.completedSales, "#15803D"),
            BreakdownRow("On-Hold", metrics.onHoldCount, metrics.onHoldSales, "#D97706"),
            BreakdownRow("Pending Payment", metrics.pendingCount, metrics.pendingSales, "#EA580C"),
            BreakdownRow("Cancelled / Failed", metrics.cancelledOrders, metrics.cancelledSales, "#DC2626")
        )

        rows.forEachIndexed { idx, row ->
            binding.layoutStatusBreakdownRows.addView(
                buildStatusBreakdownRow(
                    label = row.label,
                    count = row.count,
                    total = totalOrders,
                    sales = row.sales,
                    colorInt = Color.parseColor(row.colorHex),
                    addBottomMargin = idx < rows.lastIndex
                )
            )
        }

        // Render Top Products for selected period
        val periodOrders = OrderAnalyticsCalculator.filterOrdersByPeriod(scopedOrders, selectedDetailPeriod)
        val topProducts = OrderAnalyticsCalculator.computeTopProducts(periodOrders, limit = 5)

        binding.layoutTopProductsContainer.removeAllViews()
        if (topProducts.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "No product sales recorded in $periodTitle."
                setTextColor(ContextCompat.getColor(this@AnalyticsActivity, R.color.text_secondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, dp(4), 0, dp(4))
            }
            binding.layoutTopProductsContainer.addView(emptyTv)
        } else {
            topProducts.forEachIndexed { index, prod ->
                binding.layoutTopProductsContainer.addView(
                    buildTopProductRow(
                        rank = index + 1,
                        name = prod.name,
                        qty = prod.totalQty,
                        sales = prod.totalSales,
                        showDivider = index < topProducts.lastIndex
                    )
                )
            }
        }
    }

    private fun buildStatusBreakdownRow(
        label: String,
        count: Int,
        total: Int,
        sales: Double,
        colorInt: Int,
        addBottomMargin: Boolean
    ): View {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (addBottomMargin) bottomMargin = dp(10)
            }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(colorInt)
            }
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply {
                marginEnd = dp(8)
            }
        }
        topRow.addView(dot)

        val tvLabel = TextView(this).apply {
            text = label
            setTextColor(ContextCompat.getColor(this@AnalyticsActivity, R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        topRow.addView(tvLabel)

        val tvValues = TextView(this).apply {
            text = "$count  •  ${OrderAnalyticsCalculator.formatTaka(sales)}"
            setTextColor(ContextCompat.getColor(this@AnalyticsActivity, R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(null, Typeface.BOLD)
        }
        topRow.addView(tvValues)

        wrapper.addView(topRow)

        // Progress Bar Track
        val track = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(99).toFloat()
                setColor(Color.parseColor("#EEF3F1"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(6)
            ).apply {
                topMargin = dp(5)
            }
        }

        val ratio = (count.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        if (ratio > 0f) {
            val fill = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(99).toFloat()
                    setColor(colorInt)
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, ratio)
            }
            val remainder = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, (1f - ratio).coerceAtLeast(0f))
            }
            track.addView(fill)
            track.addView(remainder)
        }
        wrapper.addView(track)

        return wrapper
    }

    private fun buildTopProductRow(
        rank: Int,
        name: String,
        qty: Int,
        sales: Double,
        showDivider: Boolean
    ): View {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, dp(7))
        }

        val tvRank = TextView(this).apply {
            text = "#$rank"
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_order_id_pill)
            setTextColor(Color.parseColor("#065F46"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(7), dp(3), dp(7), dp(3))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(9)
            }
        }
        row.addView(tvRank)

        val tvName = TextView(this).apply {
            text = name
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(ContextCompat.getColor(this@AnalyticsActivity, R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        row.addView(tvName)

        val statsText = if (sales > 0.0) {
            "×$qty  •  ${OrderAnalyticsCalculator.formatTaka(sales)}"
        } else {
            "×$qty sold"
        }
        val tvStats = TextView(this).apply {
            text = statsText
            setTextColor(Color.parseColor("#0F766E"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(null, Typeface.BOLD)
        }
        row.addView(tvStats)

        container.addView(row)

        if (showDivider) {
            val divider = View(this).apply {
                setBackgroundColor(Color.parseColor("#EEF3F1"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(1)
                )
            }
            container.addView(divider)
        }

        return container
    }

    private fun fetchFreshOrders() {
        val sites = prefsManager.getConnectedSites()
        if (sites.isEmpty()) {
            binding.swipeRefreshAnalytics.isRefreshing = false
            return
        }

        binding.swipeRefreshAnalytics.isRefreshing = true

        lifecycleScope.launch {
            try {
                val combinedOrders = mutableListOf<Order>()
                var anySucceeded = false

                val results = withContext(Dispatchers.IO) {
                    sites.map { site ->
                        async {
                            try {
                                val service = ApiClient.getServiceForSite(site)
                                Pair(site, service.getOrders())
                            } catch (_: Exception) {
                                Pair(site, null)
                            }
                        }
                    }.awaitAll()
                }

                for ((site, response) in results) {
                    val normalizedUrl = PrefsManager.normalizeBaseUrl(site.siteUrl)
                    if (response != null && response.isSuccessful) {
                        val body = response.body()
                        if (body != null && body.success) {
                            anySucceeded = true
                            val siteName = body.siteName?.takeIf { it.isNotBlank() } ?: site.displayName
                            val tagged = body.orders.orEmpty().map { order ->
                                order.copy(siteUrl = normalizedUrl, siteName = siteName)
                            }
                            combinedOrders.addAll(tagged)
                        }
                    }
                }

                if (anySucceeded) {
                    allOrders.clear()
                    allOrders.addAll(combinedOrders.sortedByDescending { it.id })
                    rebuildSitePills()
                    recomputeAndRender()
                } else {
                    Toast.makeText(
                        this@AnalyticsActivity,
                        "Could not refresh analytics right now.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } finally {
                binding.swipeRefreshAnalytics.isRefreshing = false
            }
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
        const val EXTRA_ORDERS = "extra_analytics_orders"
        const val EXTRA_SITE_FILTER = "extra_analytics_site_filter"

        @Volatile
        var cachedOrdersSnapshot: List<Order> = emptyList()
    }
}
