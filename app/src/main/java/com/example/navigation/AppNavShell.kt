package com.example.navigation

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.ImageViewCompat
import androidx.drawerlayout.widget.DrawerLayout
import com.example.AnalyticsActivity
import com.example.LoginActivity
import com.example.MainActivity
import com.example.NotificationSettingsActivity
import com.example.ProductsActivity
import com.example.R
import com.example.StoresActivity
import com.example.data.PrefsManager
import com.example.service.OrderAlertDispatcher
import com.example.service.OrderMonitorService
import com.example.service.PushTokenManager
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationView

/**
 * Unified Navigation Controller binding the Bottom Navigation Bar (Orders, Analytics, Products, Stores)
 * and the Slide-Out Side Drawer Menu consistently across all top-level merchant screens.
 */
object AppNavShell {

    enum class TopLevelTab(val bottomMenuId: Int, val drawerMenuId: Int) {
        ORDERS(R.id.nav_orders, R.id.drawer_nav_orders),
        ANALYTICS(R.id.nav_analytics, R.id.drawer_nav_analytics),
        PRODUCTS(R.id.nav_products, R.id.drawer_nav_products),
        STORES(R.id.nav_stores, R.id.drawer_nav_stores)
    }

    fun bind(
        activity: AppCompatActivity,
        drawerLayout: DrawerLayout,
        navigationView: NavigationView,
        bottomNav: BottomNavigationView,
        menuButton: View,
        addStoreButton: View?,
        activeTab: TopLevelTab,
        prefsManager: PrefsManager,
        activeSiteFilterProvider: () -> String = { prefsManager.activeSiteFilter },
        onRefreshRequested: (() -> Unit)? = null,
        onMonitorToggled: (() -> Unit)? = null
    ) {
        applyDrawerHeaderInsets(activity, navigationView)

        navigationView.getHeaderView(0)
            ?.findViewById<View>(R.id.pillDrawerMonitorStatus)
            ?.setOnClickListener {
                drawerLayout.closeDrawer(GravityCompat.START)
                activity.startActivity(
                    Intent(activity, NotificationSettingsActivity::class.java)
                )
            }

        menuButton.setOnClickListener {
            applyDrawerHeaderInsets(activity, navigationView)
            refreshDrawerState(navigationView, prefsManager, activeTab)
            drawerLayout.openDrawer(GravityCompat.START)
        }

        addStoreButton?.setOnClickListener {
            openAddStoreScreen(activity)
        }

        // Bottom Navigation Bar
        bottomNav.setOnItemSelectedListener(null)
        bottomNav.selectedItemId = activeTab.bottomMenuId
        bottomNav.setOnItemSelectedListener { item ->
            val targetTab = TopLevelTab.entries.firstOrNull { it.bottomMenuId == item.itemId }
                ?: return@setOnItemSelectedListener false
            if (targetTab == activeTab) {
                return@setOnItemSelectedListener true
            }
            navigateToTab(activity, targetTab, activeSiteFilterProvider())
            false
        }
        bottomNav.setOnItemReselectedListener {
            // Already on this tab; no re-launch needed
        }

        // Slide-Out Side Drawer
        refreshDrawerState(navigationView, prefsManager, activeTab)
        navigationView.setNavigationItemSelectedListener { menuItem ->
            drawerLayout.closeDrawer(GravityCompat.START)
            when (menuItem.itemId) {
                R.id.drawer_nav_orders -> {
                    if (activeTab != TopLevelTab.ORDERS) {
                        navigateToTab(activity, TopLevelTab.ORDERS, activeSiteFilterProvider())
                    }
                    true
                }
                R.id.drawer_nav_analytics -> {
                    if (activeTab != TopLevelTab.ANALYTICS) {
                        navigateToTab(activity, TopLevelTab.ANALYTICS, activeSiteFilterProvider())
                    }
                    true
                }
                R.id.drawer_nav_products -> {
                    if (activeTab != TopLevelTab.PRODUCTS) {
                        navigateToTab(activity, TopLevelTab.PRODUCTS, activeSiteFilterProvider())
                    }
                    true
                }
                R.id.drawer_nav_stores -> {
                    if (activeTab != TopLevelTab.STORES) {
                        navigateToTab(activity, TopLevelTab.STORES, activeSiteFilterProvider())
                    }
                    true
                }
                R.id.drawer_alert_settings -> {
                    activity.startActivity(
                        Intent(activity, NotificationSettingsActivity::class.java)
                    )
                    true
                }
                R.id.drawer_toggle_monitor -> {
                    val nextState = !prefsManager.backgroundMonitorEnabled
                    prefsManager.backgroundMonitorEnabled = nextState
                    PushTokenManager.syncPeriodicHealthCheckSchedule(activity)
                    if (nextState) {
                        OrderAlertDispatcher.cancelPushLimitNotification(activity)
                        OrderMonitorService.startService(activity)
                        Toast.makeText(
                            activity,
                            "Local Background Check turned ON",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        OrderMonitorService.stopService(activity)
                        Toast.makeText(
                            activity,
                            "Local Background Check turned OFF",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    refreshDrawerState(navigationView, prefsManager, activeTab)
                    onMonitorToggled?.invoke()
                    true
                }
                R.id.drawer_refresh -> {
                    if (onRefreshRequested != null) {
                        onRefreshRequested.invoke()
                    } else {
                        navigateToTab(activity, TopLevelTab.ORDERS, activeSiteFilterProvider())
                    }
                    true
                }
                R.id.drawer_add_store -> {
                    openAddStoreScreen(activity)
                    true
                }
                R.id.drawer_disconnect_all -> {
                    confirmDisconnectAllStores(activity, prefsManager)
                    true
                }
                else -> false
            }
        }

        // Back handling: close drawer first; return from secondary tabs to Orders cleanly
        activity.onBackPressedDispatcher.addCallback(
            activity,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (drawerLayout.isDrawerOpen(GravityCompat.START)) {
                        drawerLayout.closeDrawer(GravityCompat.START)
                        return
                    }
                    if (activeTab != TopLevelTab.ORDERS) {
                        navigateToTab(activity, TopLevelTab.ORDERS, activeSiteFilterProvider())
                        return
                    }
                    isEnabled = false
                    activity.onBackPressedDispatcher.onBackPressed()
                }
            }
        )
    }

    fun syncOnResume(
        bottomNav: BottomNavigationView,
        navigationView: NavigationView,
        prefsManager: PrefsManager,
        activeTab: TopLevelTab
    ) {
        bottomNav.menu.findItem(activeTab.bottomMenuId)?.isChecked = true
        refreshDrawerState(navigationView, prefsManager, activeTab)
    }

    fun refreshDrawerState(
        navigationView: NavigationView,
        prefsManager: PrefsManager,
        activeTab: TopLevelTab
    ) {
        navigationView.setCheckedItem(activeTab.drawerMenuId)

        val toggleItem = navigationView.menu.findItem(R.id.drawer_toggle_monitor)
        val monitorOn = prefsManager.backgroundMonitorEnabled
        toggleItem?.setTitle(
            if (monitorOn) R.string.action_pause_monitor else R.string.action_resume_monitor
        )

        val disconnectItem = navigationView.menu.findItem(R.id.drawer_disconnect_all)
        if (disconnectItem != null) {
            val label = navigationView.context.getString(R.string.menu_disconnect_qr)
            val spannable = SpannableString(label).apply {
                setSpan(
                    ForegroundColorSpan(Color.parseColor("#DC2626")),
                    0,
                    length,
                    0
                )
            }
            disconnectItem.title = spannable
        }

        val headerView = navigationView.getHeaderView(0) ?: return
        val sites = prefsManager.getConnectedSites()
        val tvTitle = headerView.findViewById<TextView>(R.id.tvDrawerBrandTitle)
        val tvSubtitle = headerView.findViewById<TextView>(R.id.tvDrawerStoreSubtitle)
        val pillMonitor = headerView.findViewById<View>(R.id.pillDrawerMonitorStatus)
        val ivMonitorIcon = headerView.findViewById<ImageView>(R.id.ivDrawerMonitorIcon)
        val tvMonitorText = headerView.findViewById<TextView>(R.id.tvDrawerMonitorText)

        tvTitle?.text = if (sites.size == 1) {
            sites.first().displayName
        } else {
            navigationView.context.getString(R.string.app_name)
        }
        val pushOn = prefsManager.pushNotificationsEnabled
        val limitHit = prefsManager.pushLimitReached
        val isSleepingNow = monitorOn && prefsManager.isInSleepWindow()

        tvSubtitle?.text = if (!monitorOn && pushOn) {
            "${sites.size} Website${if (sites.size == 1) "" else "s"} Connected • Push Alerts"
        } else {
            "${sites.size} Website${if (sites.size == 1) "" else "s"} Connected • ${prefsManager.pollIntervalSeconds}s Poll"
        }

        when {
            !monitorOn && limitHit -> {
                pillMonitor?.setBackgroundResource(R.drawable.bg_paused_pill)
                ivMonitorIcon?.setImageResource(R.drawable.ic_bell_ring)
                ivMonitorIcon?.let {
                    ImageViewCompat.setImageTintList(
                        it,
                        ColorStateList.valueOf(Color.parseColor("#FDE68A"))
                    )
                }
                tvMonitorText?.setTextColor(Color.parseColor("#FEF3C7"))
                tvMonitorText?.text = "Push Limit • Enable Check"
            }
            !monitorOn && pushOn -> {
                pillMonitor?.setBackgroundResource(R.drawable.bg_live_pill)
                ivMonitorIcon?.setImageResource(R.drawable.ic_bell_ring)
                ivMonitorIcon?.let {
                    ImageViewCompat.setImageTintList(
                        it,
                        ColorStateList.valueOf(Color.parseColor("#A7F3D0"))
                    )
                }
                tvMonitorText?.setTextColor(Color.parseColor("#EAFBF4"))
                tvMonitorText?.text = "Push Alerts Active • Local OFF"
            }
            !monitorOn -> {
                pillMonitor?.setBackgroundResource(R.drawable.bg_paused_pill)
                ivMonitorIcon?.setImageResource(R.drawable.ic_sleep_moon)
                ivMonitorIcon?.let {
                    ImageViewCompat.setImageTintList(
                        it,
                        ColorStateList.valueOf(Color.parseColor("#FDE68A"))
                    )
                }
                tvMonitorText?.setTextColor(Color.parseColor("#FEF3C7"))
                tvMonitorText?.text = "Background Check OFF"
            }
            isSleepingNow -> {
                pillMonitor?.setBackgroundResource(R.drawable.bg_paused_pill)
                ivMonitorIcon?.setImageResource(R.drawable.ic_sleep_moon)
                ivMonitorIcon?.let {
                    ImageViewCompat.setImageTintList(
                        it,
                        ColorStateList.valueOf(Color.parseColor("#FDE68A"))
                    )
                }
                tvMonitorText?.setTextColor(Color.parseColor("#FEF3C7"))
                tvMonitorText?.text = "Night Sleep Mode Active"
            }
            else -> {
                pillMonitor?.setBackgroundResource(R.drawable.bg_live_pill)
                ivMonitorIcon?.setImageResource(R.drawable.ic_login_check_mint)
                ivMonitorIcon?.let { ImageViewCompat.setImageTintList(it, null) }
                tvMonitorText?.setTextColor(Color.parseColor("#EAFBF4"))
                tvMonitorText?.text = "24/7 Background Check Active"
            }
        }
    }

    fun navigateToTab(
        activity: Activity,
        targetTab: TopLevelTab,
        siteFilter: String
    ) {
        val targetClass: Class<*> = when (targetTab) {
            TopLevelTab.ORDERS -> MainActivity::class.java
            TopLevelTab.ANALYTICS -> AnalyticsActivity::class.java
            TopLevelTab.PRODUCTS -> ProductsActivity::class.java
            TopLevelTab.STORES -> StoresActivity::class.java
        }

        val intent = Intent(activity, targetClass).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            if (targetTab == TopLevelTab.ANALYTICS) {
                putExtra(AnalyticsActivity.EXTRA_SITE_FILTER, siteFilter)
            } else if (targetTab == TopLevelTab.PRODUCTS) {
                putExtra(ProductsActivity.EXTRA_SITE_FILTER, siteFilter)
            }
        }
        activity.startActivity(intent)
        applyNoFlickerTransition(activity)
    }

    fun openAddStoreScreen(activity: Activity) {
        val intent = Intent(activity, LoginActivity::class.java).apply {
            putExtra(LoginActivity.EXTRA_ADD_ANOTHER_SITE, true)
        }
        activity.startActivity(intent)
    }

    private fun confirmDisconnectAllStores(activity: Activity, prefsManager: PrefsManager) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.dialog_disconnect_title)
            .setMessage(R.string.dialog_disconnect_message)
            .setPositiveButton(R.string.action_disconnect_confirm) { _, _ ->
                PushTokenManager.unregisterFromSitesAsync(activity, prefsManager.getConnectedSites())
                OrderMonitorService.stopService(activity)
                prefsManager.clearConnection()
                PushTokenManager.syncPeriodicHealthCheckSchedule(activity)
                val intent = Intent(activity, LoginActivity::class.java).apply {
                    putExtra(LoginActivity.EXTRA_ADD_ANOTHER_SITE, false)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                }
                activity.startActivity(intent)
                activity.finish()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    @Suppress("DEPRECATION")
    private fun applyNoFlickerTransition(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            activity.overrideActivityTransition(
                Activity.OVERRIDE_TRANSITION_OPEN,
                android.R.anim.fade_in,
                android.R.anim.fade_out
            )
        } else {
            activity.overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        }
    }

    private fun applyDrawerHeaderInsets(
        activity: AppCompatActivity,
        navigationView: NavigationView
    ) {
        val headerRoot = navigationView.getHeaderView(0)
            ?.findViewById<View>(R.id.drawerHeaderRoot)
            ?: return

        val baseTop = (headerRoot.getTag(R.id.drawerHeaderRoot) as? Int)
            ?: headerRoot.paddingTop.also { headerRoot.setTag(R.id.drawerHeaderRoot, it) }

        val applyTop = { topInset: Int ->
            val targetTop = baseTop + topInset
            if (headerRoot.paddingTop != targetTop) {
                headerRoot.setPadding(
                    headerRoot.paddingLeft,
                    targetTop,
                    headerRoot.paddingRight,
                    headerRoot.paddingBottom
                )
            }
        }

        val currentTopInset = ViewCompat.getRootWindowInsets(activity.window.decorView)
            ?.getInsets(WindowInsetsCompat.Type.statusBars())
            ?.top ?: 0
        if (currentTopInset > 0) {
            applyTop(currentTopInset)
        }

        ViewCompat.setOnApplyWindowInsetsListener(headerRoot) { _, insets ->
            val topInset = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            val fallbackTop = ViewCompat.getRootWindowInsets(activity.window.decorView)
                ?.getInsets(WindowInsetsCompat.Type.statusBars())
                ?.top ?: 0
            applyTop(maxOf(topInset, fallbackTop))
            insets
        }
    }
}
