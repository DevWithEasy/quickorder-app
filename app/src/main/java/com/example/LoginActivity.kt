package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.transition.TransitionManager
import com.example.data.PrefsManager
import com.example.databinding.ActivityLoginBinding
import com.example.demo.DemoOrderApiService
import com.example.model.QrConnectionPayload
import com.example.network.ApiClient
import com.example.service.PushTokenManager
import com.google.gson.Gson
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Step 2 + Multi-Website Support: Dark Emerald Connect Store Screen (LoginActivity)
 *
 * - Matches the custom dark emerald QR + Manual Store Connection design.
 * - If launched normally and at least one website is already saved in SharedPreferences,
 *   immediately redirects to MainActivity.
 * - If launched with [EXTRA_ADD_ANOTHER_SITE] = true from MainActivity, shows the back arrow
 *   and allows scanning a QR code or entering URL + Secret Key to add another WooCommerce store.
 */
class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private lateinit var prefsManager: PrefsManager
    private val gson = Gson()
    private var isAddingAnotherSite: Boolean = false

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            launchQrScanner()
        } else {
            showError(getString(R.string.error_camera_permission_denied))
            scrollToManualFields()
        }
    }

    private val qrScanLauncher = registerForActivityResult(ScanContract()) { result ->
        val contents = result.contents
        if (contents.isNullOrBlank()) {
            return@registerForActivityResult
        }
        handleScannedQrJson(contents)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefsManager = PrefsManager(this)
        isAddingAnotherSite = intent.getBooleanExtra(EXTRA_ADD_ANOTHER_SITE, false)

        // Auto-redirect to MainActivity if at least one store is connected and we aren't adding a new site
        if (prefsManager.isConnected() && !isAddingAnotherSite) {
            navigateToMain()
            return
        }

        enableEdgeToEdge()
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Dark status bar & navigation bar icons on our clean light background
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }

        if (isAddingAnotherSite) {
            binding.btnBack.visibility = View.VISIBLE
            binding.tvWelcomeSubtitle.text = getString(R.string.login_add_another_title)
        }

        applyWindowInsets()
        setupListeners()
    }

    private fun applyWindowInsets() {
        val initialTop = binding.loginContentContainer.paddingTop
        val initialBottom = binding.loginContentContainer.paddingBottom
        val initialLeft = binding.loginContentContainer.paddingLeft
        val initialRight = binding.loginContentContainer.paddingRight

        ViewCompat.setOnApplyWindowInsetsListener(binding.loginRoot) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottomInset = maxOf(systemBars.bottom, imeInsets.bottom)

            binding.loginContentContainer.setPadding(
                initialLeft + systemBars.left,
                initialTop + systemBars.top,
                initialRight + systemBars.right,
                initialBottom + bottomInset
            )
            insets
        }
    }

    private var isSecretVisible = false
    private var isManualExpanded = false

    private fun setupListeners() {
        binding.btnBack.setOnClickListener {
            finish()
        }

        binding.headerManualConnect.setOnClickListener {
            setManualExpanded(!isManualExpanded, animate = true)
        }

        val qrClickAction = View.OnClickListener {
            hideError()
            checkCameraPermissionAndScan()
        }
        binding.btnScanQr.setOnClickListener(qrClickAction)
        binding.boxQrPreview.setOnClickListener(qrClickAction)

        binding.boxSiteUrl.setOnClickListener {
            focusAndShowKeyboard(binding.etSiteUrl)
        }
        binding.boxSecretKey.setOnClickListener {
            focusAndShowKeyboard(binding.etSecretKey)
        }

        binding.btnToggleSecretVisibility.setOnClickListener {
            isSecretVisible = !isSecretVisible
            binding.etSecretKey.transformationMethod = if (isSecretVisible) {
                HideReturnsTransformationMethod.getInstance()
            } else {
                PasswordTransformationMethod.getInstance()
            }
            binding.etSecretKey.setSelection(binding.etSecretKey.text?.length ?: 0)
            binding.btnToggleSecretVisibility.alpha = if (isSecretVisible) 1.0f else 0.72f
        }

        // TODO: DEMO_MODE_REMOVE_BEFORE_RELEASE
        binding.btnDemoLogin.setOnClickListener {
            hideError()
            DemoOrderApiService.connectDemoStores(prefsManager)
            PushTokenManager.syncStoredTokenForAllSites(this)
            PushTokenManager.syncPeriodicHealthCheckSchedule(this)
            Toast.makeText(
                this,
                "Demo Mode active • 2 sample stores loaded",
                Toast.LENGTH_SHORT
            ).show()
            navigateToMain()
        }

        binding.btnConnectManual.setOnClickListener {
            hideError()
            val manualUrl = binding.etSiteUrl.text?.toString().orEmpty().trim()
            val manualKey = binding.etSecretKey.text?.toString().orEmpty().trim()

            // TODO: DEMO_MODE_REMOVE_BEFORE_RELEASE
            if (manualUrl.equals("demo", ignoreCase = true)) {
                DemoOrderApiService.connectDemoStores(prefsManager)
                PushTokenManager.syncStoredTokenForAllSites(this)
                PushTokenManager.syncPeriodicHealthCheckSchedule(this)
                Toast.makeText(this, "Demo Mode active", Toast.LENGTH_SHORT).show()
                navigateToMain()
                return@setOnClickListener
            }

            if (manualUrl.isBlank() || manualKey.isBlank()) {
                showError(getString(R.string.error_empty_manual_fields))
                return@setOnClickListener
            }

            testAndSaveConnection(manualUrl, manualKey)
        }
    }

    private fun setManualExpanded(expanded: Boolean, animate: Boolean) {
        isManualExpanded = expanded
        if (animate) {
            TransitionManager.beginDelayedTransition(binding.loginContentContainer)
        }
        binding.layoutManualFieldsContainer.visibility = if (expanded) View.VISIBLE else View.GONE
        binding.ivManualChevron.animate()
            .rotation(if (expanded) 180f else 0f)
            .setDuration(200L)
            .start()
        if (expanded) {
            binding.loginRoot.post {
                binding.loginRoot.smoothScrollTo(0, binding.cardManualContainer.top)
            }
        }
    }

    private fun focusAndShowKeyboard(view: View) {
        view.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun scrollToManualFields() {
        setManualExpanded(true, animate = true)
        binding.loginRoot.post {
            binding.loginRoot.smoothScrollTo(0, binding.cardManualContainer.top)
            binding.etSiteUrl.requestFocus()
        }
    }

    private fun checkCameraPermissionAndScan() {
        val permissionStatus = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
        if (permissionStatus == PackageManager.PERMISSION_GRANTED) {
            launchQrScanner()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun launchQrScanner() {
        val options = ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt(getString(R.string.qr_scanner_prompt))
            setCameraId(0)
            setBeepEnabled(true)
            setBarcodeImageEnabled(false)
            setOrientationLocked(true)
        }
        qrScanLauncher.launch(options)
    }

    private fun handleScannedQrJson(rawQrContent: String) {
        val trimmed = rawQrContent.trim()
        val payload = try {
            gson.fromJson(trimmed, QrConnectionPayload::class.java)
        } catch (_: Exception) {
            null
        }

        val siteUrl = payload?.url?.trim().orEmpty()
        val secretKey = payload?.key?.trim().orEmpty()

        if (siteUrl.isBlank() || secretKey.isBlank()) {
            showError(getString(R.string.error_invalid_qr_json))
            return
        }

        binding.etSiteUrl.setText(siteUrl)
        binding.etSecretKey.setText(secretKey)

        testAndSaveConnection(siteUrl, secretKey)
    }

    /**
     * Tests the connection via GET {site_url}/wp-json/order-app/v1/orders
     * and adds/updates the website in PrefsManager's multi-site list.
     */
    private fun testAndSaveConnection(rawUrl: String, rawKey: String) {
        val normalizedUrl = PrefsManager.normalizeBaseUrl(rawUrl)
        val trimmedKey = rawKey.trim()

        setLoadingState(true)

        lifecycleScope.launch {
            try {
                val apiService = ApiClient.createService(normalizedUrl, trimmedKey)
                val response = withContext(Dispatchers.IO) {
                    apiService.getOrders()
                }

                if (response.isSuccessful) {
                    val body = response.body()
                    if (body != null && body.success) {
                        val fallbackDomain = normalizedUrl
                            .removePrefix("https://")
                            .removePrefix("http://")
                            .trimEnd('/')
                        val shopName = body.siteName?.takeIf { it.isNotBlank() } ?: fallbackDomain
                        val latestId = body.latestOrderId
                        val statuses = body.availableStatuses.orEmpty()

                        prefsManager.addOrUpdateSite(
                            url = normalizedUrl,
                            key = trimmedKey,
                            shopName = shopName,
                            latestOrderId = latestId,
                            statuses = statuses,
                            steadfastConfigured = body.steadfastConfigured,
                            pathaoConfigured = body.pathaoConfigured
                        )
                        PushTokenManager.syncStoredTokenForAllSites(this@LoginActivity)
                        PushTokenManager.syncPeriodicHealthCheckSchedule(this@LoginActivity)

                        val totalSites = prefsManager.getConnectedSites().size
                        Toast.makeText(
                            this@LoginActivity,
                            "Connected to $shopName! ($totalSites website(s) active)",
                            Toast.LENGTH_SHORT
                        ).show()

                        navigateToMain()
                    } else {
                        val serverMsg = body?.message?.takeIf { it.isNotBlank() }
                            ?: "Plugin returned success=false. Please check your Secret Key and plugin status."
                        showError(serverMsg)
                    }
                } else {
                    val errorDetail = when (response.code()) {
                        401, 403 -> "Authentication failed (HTTP ${response.code()}). Please verify your Secret Key."
                        404 -> "Order App plugin endpoint not found (HTTP 404). Make sure the WordPress plugin is activated and permalinks are enabled."
                        else -> "Server error (HTTP ${response.code()}): ${response.message()}"
                    }
                    showError(errorDetail)
                }
            } catch (e: IllegalArgumentException) {
                showError(e.message ?: "Invalid store URL or Secret Key.")
            } catch (e: Exception) {
                showError(
                    "Could not reach store: ${e.localizedMessage ?: "Check your internet connection and store URL."}"
                )
            } finally {
                setLoadingState(false)
            }
        }
    }

    private fun setLoadingState(isLoading: Boolean) {
        binding.layoutLoading.visibility = if (isLoading) View.VISIBLE else View.GONE
        binding.btnScanQr.isEnabled = !isLoading
        binding.boxQrPreview.isEnabled = !isLoading
        binding.btnConnectManual.isEnabled = !isLoading
        binding.etSiteUrl.isEnabled = !isLoading
        binding.etSecretKey.isEnabled = !isLoading
    }

    private fun showError(message: String) {
        binding.tvErrorMessage.text = message
        binding.cardError.visibility = View.VISIBLE
    }

    private fun hideError() {
        binding.cardError.visibility = View.GONE
    }

    private fun navigateToMain() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        startActivity(intent)
        finish()
    }

    companion object {
        const val EXTRA_ADD_ANOTHER_SITE = "extra_add_another_site"
    }
}
