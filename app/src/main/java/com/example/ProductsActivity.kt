package com.example

import android.app.ProgressDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.adapter.StoreProductAdapter
import com.example.data.PrefsManager
import com.example.databinding.ActivityProductsBinding
import com.example.model.CategoryCreateRequest
import com.example.model.CategoryUpdateRequest
import com.example.model.ConnectedSite
import com.example.model.ProductCategory
import com.example.model.ProductPriceUpdateRequest
import com.example.model.StoreProduct
import com.example.navigation.AppNavShell
import com.example.network.ApiClient
import com.example.network.ProductImageLoader
import com.google.android.material.button.MaterialButton
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Store Products & Category Manager (ProductsActivity)
 *
 * Allows merchants to:
 * - Browse, search, and filter WooCommerce products by Category across any connected store
 * - Add new products (photo, title, regular/sale price, SKU, stock status, categories)
 * - Edit existing product photo, title, prices, SKU, stock status, and assigned categories
 * - Create and rename WooCommerce product categories
 */
class ProductsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityProductsBinding
    private lateinit var prefsManager: PrefsManager
    private lateinit var productAdapter: StoreProductAdapter
    private val gson = Gson()

    private var activeSite: ConnectedSite? = null
    private val currentProducts = mutableListOf<StoreProduct>()
    private val storeCategories = mutableListOf<ProductCategory>()
    private var selectedCategoryFilterId: Int = 0
    private var currentSearchQuery: String = ""
    private var searchJob: Job? = null

    private var pendingSelectedImageUri: Uri? = null
    private var activeEditImageView: ImageView? = null
    private var activeEditImageStatusView: TextView? = null
    private var activeResetImageButton: View? = null

    private val pickProductImageLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            pendingSelectedImageUri = uri
            activeEditImageView?.let { iv ->
                iv.scaleType = ImageView.ScaleType.CENTER_CROP
                iv.setImageURI(uri)
            }
            activeEditImageStatusView?.text = "New photo selected"
            activeResetImageButton?.visibility = View.VISIBLE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefsManager = PrefsManager(this)

        val sites = prefsManager.getConnectedSites()
        if (sites.isEmpty()) {
            redirectToLogin()
            return
        }

        enableEdgeToEdge()
        binding = ActivityProductsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
        }

        val requestedFilter = intent.getStringExtra(EXTRA_SITE_FILTER)
            ?.takeIf { it.isNotBlank() && it != PrefsManager.SITE_FILTER_ALL }
            ?: prefsManager.activeSiteFilter.takeIf { it != PrefsManager.SITE_FILTER_ALL }

        activeSite = if (requestedFilter != null) {
            prefsManager.getSiteByUrl(requestedFilter) ?: sites.first()
        } else {
            sites.first()
        }

        applyWindowInsets()
        setupNavigationShell()
        setupRecyclerView()
        setupListeners()
        rebuildSitePills(sites)
        rebuildCategoryFilterChips()
        updateScopeSubtitle()
        fetchProductsAndCategories("", refreshCategories = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val sites = prefsManager.getConnectedSites()
        if (sites.isEmpty()) {
            redirectToLogin()
            return
        }
        val requestedFilter = intent.getStringExtra(EXTRA_SITE_FILTER)
            ?.takeIf { it.isNotBlank() && it != PrefsManager.SITE_FILTER_ALL }
        if (requestedFilter != null) {
            val matched = prefsManager.getSiteByUrl(requestedFilter)
            if (matched != null && !PrefsManager.normalizeBaseUrl(matched.siteUrl)
                    .equals(activeSite?.siteUrl?.let { PrefsManager.normalizeBaseUrl(it) }, ignoreCase = true)
            ) {
                activeSite = matched
                selectedCategoryFilterId = 0
                storeCategories.clear()
                rebuildSitePills(sites)
                rebuildCategoryFilterChips()
                updateScopeSubtitle()
                fetchProductsAndCategories(currentSearchQuery, refreshCategories = true)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val sites = prefsManager.getConnectedSites()
        if (sites.isEmpty()) {
            redirectToLogin()
            return
        }
        AppNavShell.syncOnResume(
            binding.bottomNav,
            binding.navView,
            prefsManager,
            AppNavShell.TopLevelTab.PRODUCTS
        )

        val currentUrl = activeSite?.siteUrl?.let { PrefsManager.normalizeBaseUrl(it) }.orEmpty()
        val stillExists = sites.firstOrNull {
            PrefsManager.normalizeBaseUrl(it.siteUrl).equals(currentUrl, ignoreCase = true)
        }
        if (stillExists == null) {
            activeSite = sites.first()
            selectedCategoryFilterId = 0
            storeCategories.clear()
            rebuildSitePills(sites)
            rebuildCategoryFilterChips()
            updateScopeSubtitle()
            fetchProductsAndCategories(currentSearchQuery, refreshCategories = true)
        } else {
            rebuildSitePills(sites)
        }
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
            activeTab = AppNavShell.TopLevelTab.PRODUCTS,
            prefsManager = prefsManager,
            activeSiteFilterProvider = {
                activeSite?.siteUrl?.let { PrefsManager.normalizeBaseUrl(it) }
                    ?: prefsManager.activeSiteFilter
            },
            onRefreshRequested = {
                fetchProductsAndCategories(currentSearchQuery, refreshCategories = true)
            },
            onMonitorToggled = {
                AppNavShell.refreshDrawerState(
                    binding.navView,
                    prefsManager,
                    AppNavShell.TopLevelTab.PRODUCTS
                )
            }
        )
    }

    private fun applyWindowInsets() {
        val initialAppBarTop = binding.appBarLayout.paddingTop
        val initialRootLeft = binding.productsRoot.paddingLeft
        val initialRootRight = binding.productsRoot.paddingRight
        val initialRvBottom = binding.rvProducts.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.productsRoot) { view, insets ->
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
            binding.rvProducts.setPadding(
                binding.rvProducts.paddingLeft,
                binding.rvProducts.paddingTop,
                binding.rvProducts.paddingRight,
                initialRvBottom + systemBars.bottom
            )
            insets
        }
    }

    private fun setupRecyclerView() {
        productAdapter = StoreProductAdapter("Edit") { clickedProduct ->
            showProductEditorDialog(clickedProduct)
        }
        binding.rvProducts.apply {
            layoutManager = LinearLayoutManager(this@ProductsActivity)
            adapter = productAdapter
        }
    }

    private fun setupListeners() {
        binding.swipeRefreshProducts.setColorSchemeResources(
            R.color.brand_primary,
            R.color.status_processing,
            R.color.status_completed
        )
        binding.swipeRefreshProducts.setOnRefreshListener {
            fetchProductsAndCategories(currentSearchQuery, refreshCategories = true)
        }

        binding.etSearchProducts.doAfterTextChanged { editable ->
            val q = editable?.toString().orEmpty().trim()
            currentSearchQuery = q
            binding.btnClearProductSearch.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE

            searchJob?.cancel()
            searchJob = lifecycleScope.launch {
                delay(300L)
                fetchProductsAndCategories(q, refreshCategories = false)
            }
        }

        binding.btnClearProductSearch.setOnClickListener {
            binding.etSearchProducts.setText("")
        }

        binding.btnManageCategories.setOnClickListener {
            showCategoryManagerDialog()
        }

        binding.fabAddProduct.setOnClickListener {
            showProductEditorDialog(null)
        }
    }

    private fun rebuildSitePills(sites: List<ConnectedSite>) {
        binding.layoutProductsSiteChips.removeAllViews()
        val activeUrl = activeSite?.siteUrl?.let { PrefsManager.normalizeBaseUrl(it) }.orEmpty()

        for (site in sites) {
            val normalizedUrl = PrefsManager.normalizeBaseUrl(site.siteUrl)
            val isSelected = normalizedUrl.equals(activeUrl, ignoreCase = true)

            val pill = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(
                    if (isSelected) R.drawable.bg_site_pill_white else R.drawable.bg_site_pill_dark
                )
                setPadding(dp(11), 0, dp(11), 0)
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(33)
                ).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener {
                    if (!isSelected) {
                        activeSite = site
                        selectedCategoryFilterId = 0
                        storeCategories.clear()
                        rebuildSitePills(sites)
                        rebuildCategoryFilterChips()
                        updateScopeSubtitle()
                        fetchProductsAndCategories(currentSearchQuery, refreshCategories = true)
                    }
                }
            }

            val icon = ImageView(this).apply {
                setImageResource(R.drawable.ic_globe_blue)
                layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply {
                    marginEnd = dp(6)
                }
            }
            pill.addView(icon)

            val label = TextView(this).apply {
                text = site.displayName
                setTextColor(
                    ContextCompat.getColor(
                        this@ProductsActivity,
                        if (isSelected) R.color.text_primary else R.color.white
                    )
                )
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                maxLines = 1
            }
            pill.addView(label)

            binding.layoutProductsSiteChips.addView(pill)
        }
    }

    private fun rebuildCategoryFilterChips() {
        binding.layoutCategoryFilterChips.removeAllViews()

        val allSelected = selectedCategoryFilterId == 0
        binding.layoutCategoryFilterChips.addView(
            buildFilterPill(
                label = getString(R.string.products_all_categories),
                selected = allSelected
            ) {
                if (selectedCategoryFilterId != 0) {
                    selectedCategoryFilterId = 0
                    rebuildCategoryFilterChips()
                    fetchProductsAndCategories(currentSearchQuery, refreshCategories = false)
                }
            }
        )

        for (cat in storeCategories) {
            val isSelected = selectedCategoryFilterId == cat.id
            val countSuffix = if (cat.count > 0) " (${cat.count})" else ""
            binding.layoutCategoryFilterChips.addView(
                buildFilterPill(
                    label = "${cat.safeName}$countSuffix",
                    selected = isSelected
                ) {
                    if (selectedCategoryFilterId != cat.id) {
                        selectedCategoryFilterId = cat.id
                        rebuildCategoryFilterChips()
                        fetchProductsAndCategories(currentSearchQuery, refreshCategories = false)
                    }
                }
            )
        }
    }

    private fun buildFilterPill(label: String, selected: Boolean, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setBackgroundResource(if (selected) R.drawable.bg_tab_active else R.drawable.bg_tab_inactive)
            setTextColor(
                ContextCompat.getColor(
                    this@ProductsActivity,
                    if (selected) R.color.white else R.color.text_primary
                )
            )
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(12), 0, dp(12), 0)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(32)
            ).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun updateScopeSubtitle(productCount: Int? = null) {
        val site = activeSite ?: return
        val base = site.displayName
        binding.tvProductsScopeSubtitle.text = if (productCount != null) {
            "$base • $productCount products • Tap + to add or edit"
        } else {
            "$base • Tap + to add or tap product to edit"
        }
    }

    private fun fetchProductsAndCategories(query: String, refreshCategories: Boolean) {
        val site = activeSite ?: return
        binding.swipeRefreshProducts.isRefreshing = true
        binding.layoutProductsEmptyState.visibility = View.GONE

        lifecycleScope.launch {
            try {
                val apiService = ApiClient.getServiceForSite(site)
                val productsDeferred = async(Dispatchers.IO) {
                    apiService.getProducts(
                        search = query,
                        perPage = 60,
                        categoryId = selectedCategoryFilterId
                    )
                }
                val categoriesDeferred = if (refreshCategories || storeCategories.isEmpty()) {
                    async(Dispatchers.IO) {
                        runCatching { apiService.getCategories() }.getOrNull()
                    }
                } else {
                    null
                }

                val catResp = categoriesDeferred?.await()
                if (catResp != null && catResp.isSuccessful && catResp.body()?.success == true) {
                    val fetchedCats = catResp.body()?.categories.orEmpty()
                    storeCategories.clear()
                    storeCategories.addAll(fetchedCats)
                    rebuildCategoryFilterChips()
                }

                val response = productsDeferred.await()
                if (response.isSuccessful) {
                    val body = response.body()
                    if (body != null && body.success) {
                        val embeddedCats = body.categories.orEmpty()
                        if (embeddedCats.isNotEmpty() && storeCategories.isEmpty()) {
                            storeCategories.clear()
                            storeCategories.addAll(embeddedCats)
                            rebuildCategoryFilterChips()
                        }

                        var list = body.products.orEmpty()
                        if (selectedCategoryFilterId > 0) {
                            // Defensive client filter if server ignores category_id on older plugin builds
                            val catFiltered = list.filter {
                                selectedCategoryFilterId in it.resolvedCategoryIds
                            }
                            if (catFiltered.isNotEmpty() || list.any { it.resolvedCategoryIds.isNotEmpty() }) {
                                list = catFiltered
                            }
                        }

                        currentProducts.clear()
                        currentProducts.addAll(list)
                        productAdapter.submitList(list.toList())
                        updateScopeSubtitle(list.size)

                        if (list.isEmpty()) {
                            showEmptyState(
                                title = if (query.isEmpty() && selectedCategoryFilterId == 0) {
                                    "No Products Found"
                                } else {
                                    "No Matching Products"
                                },
                                subtitle = if (query.isEmpty() && selectedCategoryFilterId == 0) {
                                    "Tap Add Product below to publish your first product."
                                } else {
                                    "Try clearing your search or category filter."
                                }
                            )
                        }
                    } else {
                        showEmptyState(
                            title = "Could Not Load Products",
                            subtitle = body?.message ?: "Server returned success=false."
                        )
                    }
                } else if (response.code() == 404) {
                    currentProducts.clear()
                    productAdapter.submitList(emptyList())
                    showEmptyState(
                        title = "WordPress Plugin Update Required",
                        subtitle = "Endpoint /wp-json/order-app/v1/products returned HTTP 404 on ${site.displayName}. Please update your WordPress plugin."
                    )
                } else {
                    showEmptyState(
                        title = "HTTP ${response.code()} Error",
                        subtitle = "Unable to fetch products from ${site.displayName}."
                    )
                }
            } catch (e: Exception) {
                showEmptyState(
                    title = "Network Error",
                    subtitle = e.localizedMessage ?: "Failed to connect to ${site.displayName}."
                )
            } finally {
                binding.swipeRefreshProducts.isRefreshing = false
            }
        }
    }

    private fun showEmptyState(title: String, subtitle: String) {
        binding.layoutProductsEmptyState.visibility = View.VISIBLE
        binding.tvProductsEmptyTitle.text = title
        binding.tvProductsEmptySubtitle.text = subtitle
    }

    // ---------------- Add / Edit Product Dialog ----------------

    private fun showProductEditorDialog(existingProduct: StoreProduct?) {
        val site = activeSite ?: return
        val isCreateMode = existingProduct == null
        pendingSelectedImageUri = null

        val dialogView = layoutInflater.inflate(R.layout.dialog_edit_product, null)
        val ivThumb = dialogView.findViewById<ImageView>(R.id.ivEditProductThumb)
        val tvImageStatus = dialogView.findViewById<TextView>(R.id.tvEditImageStatus)
        val btnPickImage = dialogView.findViewById<View>(R.id.btnPickProductImage)
        val btnResetImage = dialogView.findViewById<View>(R.id.btnResetProductImage)
        val etName = dialogView.findViewById<EditText>(R.id.etEditProductName)
        val etRegular = dialogView.findViewById<EditText>(R.id.etEditRegularPrice)
        val etSale = dialogView.findViewById<EditText>(R.id.etEditSalePrice)
        val etSku = dialogView.findViewById<EditText>(R.id.etEditProductSku)
        val btnStockIn = dialogView.findViewById<TextView>(R.id.btnStockInStock)
        val btnStockOut = dialogView.findViewById<TextView>(R.id.btnStockOutOfStock)
        val btnQuickAddCategory = dialogView.findViewById<View>(R.id.btnQuickAddCategory)
        val layoutCategoryRows = dialogView.findViewById<LinearLayout>(R.id.layoutDialogCategoryRows)
        val tvNoCategoriesHint = dialogView.findViewById<TextView>(R.id.tvNoCategoriesHint)
        val tvHint = dialogView.findViewById<TextView>(R.id.tvEditProductHint)

        activeEditImageView = ivThumb
        activeEditImageStatusView = tvImageStatus
        activeResetImageButton = btnResetImage

        if (existingProduct != null) {
            ProductImageLoader.loadInto(
                imageView = ivThumb,
                imageUrl = existingProduct.image,
                scope = lifecycleScope,
                placeholderRes = R.drawable.ic_package_box
            )
            tvImageStatus.text = if (existingProduct.image.isNullOrBlank()) {
                "No product photo yet"
            } else {
                "Current product photo"
            }
            etName.setText(existingProduct.safeName.ifEmpty { "Product #${existingProduct.id}" })
            etName.setSelection(etName.text.length)
            etRegular.setText(existingProduct.safeRegularPrice.ifEmpty { existingProduct.safePrice })
            etSale.setText(existingProduct.safeSalePrice)
            etSku.setText(existingProduct.safeSku)
            tvHint.text = if (existingProduct.variationId > 0) {
                "Store: ${site.displayName} • Updates variation title, photo, prices & categories."
            } else {
                "Store: ${site.displayName} • Updates live WooCommerce catalog immediately."
            }
        } else {
            ivThumb.scaleType = ImageView.ScaleType.CENTER_INSIDE
            ivThumb.setImageResource(R.drawable.ic_package_box)
            tvImageStatus.text = "Select product photo (Optional)"
            tvHint.text = "Store: ${site.displayName} • Publishes directly to WooCommerce catalog."
        }

        // Stock status toggle
        var selectedStockStatus = if (existingProduct?.safeStockStatus.equals("outofstock", ignoreCase = true)) {
            "outofstock"
        } else {
            "instock"
        }
        val renderStockToggle = {
            val isInStock = selectedStockStatus == "instock"
            if (isInStock) {
                btnStockIn.setBackgroundResource(R.drawable.bg_tab_active)
                btnStockIn.setTextColor(Color.WHITE)
                btnStockOut.background = null
                btnStockOut.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            } else {
                btnStockOut.setBackgroundResource(R.drawable.bg_tab_active)
                btnStockOut.setTextColor(Color.WHITE)
                btnStockIn.background = null
                btnStockIn.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            }
        }
        renderStockToggle()
        btnStockIn.setOnClickListener {
            selectedStockStatus = "instock"
            renderStockToggle()
        }
        btnStockOut.setOnClickListener {
            selectedStockStatus = "outofstock"
            renderStockToggle()
        }

        // Multi-select categories inside dialog
        val initialCategoryIds = if (existingProduct != null) {
            existingProduct.resolvedCategoryIds.toSet()
        } else if (selectedCategoryFilterId > 0) {
            setOf(selectedCategoryFilterId)
        } else {
            emptySet()
        }
        val selectedCategoryIds = LinkedHashSet<Int>(initialCategoryIds)

        fun renderDialogCategories() {
            layoutCategoryRows.removeAllViews()
            if (storeCategories.isEmpty()) {
                tvNoCategoriesHint.visibility = View.VISIBLE
                return
            }
            tvNoCategoriesHint.visibility = View.GONE

            // Wrap category chips cleanly into 2-3 per row
            var currentRow: LinearLayout? = null
            var itemsInRow = 0
            for (cat in storeCategories) {
                if (currentRow == null || itemsInRow >= 3) {
                    currentRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = dp(6)
                        }
                    }
                    layoutCategoryRows.addView(currentRow)
                    itemsInRow = 0
                }

                val isSelected = selectedCategoryIds.contains(cat.id)
                val chip = TextView(this).apply {
                    text = if (isSelected) "✓ ${cat.safeName}" else cat.safeName
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setBackgroundResource(if (isSelected) R.drawable.bg_tab_active else R.drawable.bg_tab_inactive)
                    setTextColor(
                        ContextCompat.getColor(
                            this@ProductsActivity,
                            if (isSelected) R.color.white else R.color.text_primary
                        )
                    )
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(11), dp(6), dp(11), dp(6))
                    isClickable = true
                    isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginEnd = dp(6)
                    }
                    setOnClickListener {
                        if (selectedCategoryIds.contains(cat.id)) {
                            selectedCategoryIds.remove(cat.id)
                        } else {
                            selectedCategoryIds.add(cat.id)
                        }
                        renderDialogCategories()
                    }
                }
                currentRow.addView(chip)
                itemsInRow++
            }
        }
        renderDialogCategories()

        btnQuickAddCategory.setOnClickListener {
            promptCreateCategory { createdCat ->
                selectedCategoryIds.add(createdCat.id)
                renderDialogCategories()
            }
        }

        btnPickImage.setOnClickListener {
            pickProductImageLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }

        btnResetImage.setOnClickListener {
            pendingSelectedImageUri = null
            btnResetImage.visibility = View.GONE
            if (existingProduct != null) {
                tvImageStatus.text = if (existingProduct.image.isNullOrBlank()) {
                    "No product photo yet"
                } else {
                    "Current product photo"
                }
                ProductImageLoader.loadInto(
                    imageView = ivThumb,
                    imageUrl = existingProduct.image,
                    scope = lifecycleScope,
                    placeholderRes = R.drawable.ic_package_box
                )
            } else {
                tvImageStatus.text = "Select product photo (Optional)"
                ivThumb.scaleType = ImageView.ScaleType.CENTER_INSIDE
                ivThumb.setImageResource(R.drawable.ic_package_box)
            }
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (isCreateMode) "Add New Product" else "Edit Product")
            .setView(dialogView)
            .setPositiveButton(if (isCreateMode) "Create Product" else "Save Update", null)
            .setNegativeButton(R.string.action_cancel, null)
            .create()

        dialog.setOnDismissListener {
            activeEditImageView = null
            activeEditImageStatusView = null
            activeResetImageButton = null
            pendingSelectedImageUri = null
        }

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val updatedName = etName.text?.toString()?.trim().orEmpty()
                val regularRaw = etRegular.text?.toString()?.trim().orEmpty()
                val saleRaw = etSale.text?.toString()?.trim().orEmpty()
                val skuRaw = etSku.text?.toString()?.trim().orEmpty()

                if (updatedName.isEmpty()) {
                    Toast.makeText(this, "Product name cannot be empty.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                val regularNum = regularRaw.toDoubleOrNull()
                if (regularNum == null || regularNum < 0.0) {
                    Toast.makeText(this, "Please enter a valid Regular Price.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                if (saleRaw.isNotEmpty()) {
                    val saleNum = saleRaw.toDoubleOrNull()
                    if (saleNum == null || saleNum < 0.0) {
                        Toast.makeText(this, "Please enter a valid Sale Price or leave empty.", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    if (saleNum >= regularNum) {
                        Toast.makeText(this, "Sale Price must be lower than Regular Price.", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                }

                val chosenImageUri = pendingSelectedImageUri
                val catIdsList = selectedCategoryIds.toList()
                dialog.dismiss()

                if (existingProduct == null) {
                    submitCreateProduct(
                        site = site,
                        name = updatedName,
                        regularPrice = regularRaw,
                        salePrice = saleRaw,
                        sku = skuRaw,
                        stockStatus = selectedStockStatus,
                        categoryIds = catIdsList,
                        imageUri = chosenImageUri
                    )
                } else {
                    val initialStock = if (existingProduct.safeStockStatus.equals("outofstock", ignoreCase = true)) {
                        "outofstock"
                    } else {
                        "instock"
                    }
                    val onlyPriceChanged = updatedName == existingProduct.safeName &&
                        skuRaw == existingProduct.safeSku &&
                        selectedStockStatus == initialStock &&
                        selectedCategoryIds == initialCategoryIds &&
                        chosenImageUri == null

                    if (onlyPriceChanged) {
                        submitPriceOnlyUpdate(site, existingProduct, regularRaw, saleRaw)
                    } else {
                        submitFullProductUpdate(
                            site = site,
                            product = existingProduct,
                            updatedName = updatedName,
                            regularPrice = regularRaw,
                            salePrice = saleRaw,
                            sku = skuRaw,
                            stockStatus = selectedStockStatus,
                            categoryIds = catIdsList,
                            imageUri = chosenImageUri
                        )
                    }
                }
            }
        }

        dialog.show()
    }

    // ---------------- Category Manager Dialog ----------------

    private fun showCategoryManagerDialog() {
        val site = activeSite ?: return
        val view = layoutInflater.inflate(R.layout.dialog_manage_categories, null)
        val etNewName = view.findViewById<EditText>(R.id.etNewCategoryName)
        val btnAddCat = view.findViewById<MaterialButton>(R.id.btnCreateCategory)
        val tvCountHeader = view.findViewById<TextView>(R.id.tvCategoryManagerCount)
        val listContainer = view.findViewById<LinearLayout>(R.id.layoutCategoriesList)

        fun renderCategoryList() {
            listContainer.removeAllViews()
            tvCountHeader.text = "Store Categories (${storeCategories.size}) • ${site.displayName}"
            if (storeCategories.isEmpty()) {
                val emptyTv = TextView(this).apply {
                    text = "No categories yet. Add your first category above."
                    setTextColor(ContextCompat.getColor(this@ProductsActivity, R.color.text_muted))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setPadding(0, dp(8), 0, dp(8))
                }
                listContainer.addView(emptyTv)
                return
            }

            storeCategories.forEachIndexed { index, cat ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_search_box)
                    setPadding(dp(12), dp(9), dp(10), dp(9))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (index < storeCategories.lastIndex) bottomMargin = dp(8)
                    }
                }

                val nameCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val tvCatName = TextView(this).apply {
                    text = cat.safeName
                    setTextColor(ContextCompat.getColor(this@ProductsActivity, R.color.text_primary))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTypeface(null, Typeface.BOLD)
                }
                val tvCatSub = TextView(this).apply {
                    text = "${cat.count} product${if (cat.count == 1) "" else "s"} • ID #${cat.id}"
                    setTextColor(ContextCompat.getColor(this@ProductsActivity, R.color.text_secondary))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                }
                nameCol.addView(tvCatName)
                nameCol.addView(tvCatSub)
                row.addView(nameCol)

                val btnRename = TextView(this).apply {
                    text = "Rename"
                    setBackgroundResource(R.drawable.bg_order_id_pill)
                    setTextColor(Color.parseColor("#065F46"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(11), dp(6), dp(11), dp(6))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        promptRenameCategory(cat) {
                            renderCategoryList()
                        }
                    }
                }
                row.addView(btnRename)

                listContainer.addView(row)
            }
        }
        renderCategoryList()

        btnAddCat.setOnClickListener {
            val newName = etNewName.text?.toString()?.trim().orEmpty()
            if (newName.isEmpty()) {
                Toast.makeText(this, "Enter category name first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnAddCat.isEnabled = false
            performCreateCategory(newName) { created ->
                btnAddCat.isEnabled = true
                if (created != null) {
                    etNewName.setText("")
                    renderCategoryList()
                }
            }
        }

        AlertDialog.Builder(this)
            .setTitle("Manage Product Categories")
            .setView(view)
            .setPositiveButton("Done", null)
            .show()
    }

    private fun promptCreateCategory(onCreated: (ProductCategory) -> Unit) {
        val input = EditText(this).apply {
            hint = "Category name (e.g. Perfumes)"
            setSingleLine()
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("New Product Category")
            .setView(input)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) {
                    Toast.makeText(this, "Category name cannot be empty.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                performCreateCategory(name) { created ->
                    if (created != null) onCreated(created)
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun promptRenameCategory(category: ProductCategory, onUpdated: () -> Unit) {
        val input = EditText(this).apply {
            setText(category.safeName)
            setSelection(text.length)
            setSingleLine()
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("Rename Category")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val newName = input.text?.toString()?.trim().orEmpty()
                if (newName.isEmpty()) {
                    Toast.makeText(this, "Category name cannot be empty.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                performUpdateCategory(category.id, newName) {
                    onUpdated()
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun performCreateCategory(name: String, onResult: (ProductCategory?) -> Unit) {
        val site = activeSite ?: return
        lifecycleScope.launch {
            try {
                val apiService = ApiClient.getServiceForSite(site)
                val response = withContext(Dispatchers.IO) {
                    apiService.createCategory(CategoryCreateRequest(name = name))
                }
                if (response.isSuccessful && response.body()?.success == true) {
                    val created = response.body()?.category
                    if (created != null) {
                        if (storeCategories.none { it.id == created.id }) {
                            storeCategories.add(created)
                            storeCategories.sortBy { it.safeName.lowercase() }
                        }
                        rebuildCategoryFilterChips()
                        Toast.makeText(
                            this@ProductsActivity,
                            "Category '${created.safeName}' created!",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    onResult(created)
                } else {
                    val msg = if (response.code() == 404) {
                        "Plugin update required for /category-create (HTTP 404)."
                    } else {
                        response.body()?.message ?: "Could not create category (HTTP ${response.code()})."
                    }
                    Toast.makeText(this@ProductsActivity, msg, Toast.LENGTH_LONG).show()
                    onResult(null)
                }
            } catch (e: Exception) {
                Toast.makeText(
                    this@ProductsActivity,
                    "Error: ${e.localizedMessage ?: "Network error"}",
                    Toast.LENGTH_LONG
                ).show()
                onResult(null)
            }
        }
    }

    private fun performUpdateCategory(categoryId: Int, newName: String, onUpdated: () -> Unit) {
        val site = activeSite ?: return
        lifecycleScope.launch {
            try {
                val apiService = ApiClient.getServiceForSite(site)
                val response = withContext(Dispatchers.IO) {
                    apiService.updateCategory(CategoryUpdateRequest(categoryId = categoryId, name = newName))
                }
                if (response.isSuccessful && response.body()?.success == true) {
                    val updatedCat = response.body()?.category ?: ProductCategory(
                        id = categoryId,
                        name = newName
                    )
                    val idx = storeCategories.indexOfFirst { it.id == categoryId }
                    if (idx >= 0) {
                        storeCategories[idx] = updatedCat.copy(
                            count = maxOf(updatedCat.count, storeCategories[idx].count)
                        )
                    }
                    rebuildCategoryFilterChips()
                    // Refresh visible product category chips cleanly
                    fetchProductsAndCategories(currentSearchQuery, refreshCategories = false)
                    Toast.makeText(
                        this@ProductsActivity,
                        "Category renamed to '$newName'",
                        Toast.LENGTH_SHORT
                    ).show()
                    onUpdated()
                } else {
                    val msg = if (response.code() == 404) {
                        "Plugin update required for /category-update (HTTP 404)."
                    } else {
                        response.body()?.message ?: "Failed to rename category."
                    }
                    Toast.makeText(this@ProductsActivity, msg, Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                Toast.makeText(
                    this@ProductsActivity,
                    "Error: ${e.localizedMessage ?: "Network error"}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // ---------------- Product Mutations (Create / Price Update / Full Update) ----------------

    @Suppress("DEPRECATION")
    private fun submitCreateProduct(
        site: ConnectedSite,
        name: String,
        regularPrice: String,
        salePrice: String,
        sku: String,
        stockStatus: String,
        categoryIds: List<Int>,
        imageUri: Uri?
    ) {
        val progress = ProgressDialog(this).apply {
            setMessage("Creating product on ${site.displayName}…")
            setCancelable(false)
            show()
        }

        lifecycleScope.launch {
            try {
                val imagePart = if (imageUri != null) {
                    withContext(Dispatchers.IO) {
                        buildCompressedImagePart(imageUri, System.currentTimeMillis().toInt())
                    }
                } else {
                    null
                }

                if (imageUri != null && imagePart == null) {
                    Toast.makeText(
                        this@ProductsActivity,
                        "Could not read the selected image.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@launch
                }

                val textType = "text/plain".toMediaType()
                val categoryJson = gson.toJson(categoryIds)
                val apiService = ApiClient.getServiceForSite(site)
                val response = withContext(Dispatchers.IO) {
                    apiService.createProduct(
                        name = name.toRequestBody(textType),
                        regularPrice = regularPrice.toRequestBody(textType),
                        salePrice = salePrice.toRequestBody(textType),
                        sku = sku.toRequestBody(textType),
                        stockStatus = stockStatus.toRequestBody(textType),
                        categoryIds = categoryJson.toRequestBody(textType),
                        image = imagePart
                    )
                }

                if (response.isSuccessful && response.body()?.success == true) {
                    val body = response.body()!!
                    val created = body.product
                    if (created != null) {
                        currentProducts.add(0, created)
                        productAdapter.submitList(currentProducts.toList())
                        updateScopeSubtitle(currentProducts.size)
                        binding.layoutProductsEmptyState.visibility = View.GONE
                    }
                    fetchProductsAndCategories(currentSearchQuery, refreshCategories = true)
                    Toast.makeText(
                        this@ProductsActivity,
                        body.message?.takeIf { it.isNotBlank() } ?: "Product created!",
                        Toast.LENGTH_SHORT
                    ).show()
                } else if (response.code() == 404) {
                    Toast.makeText(
                        this@ProductsActivity,
                        "Plugin update required: /product-create endpoint not found (HTTP 404).",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    Toast.makeText(
                        this@ProductsActivity,
                        response.body()?.message ?: "HTTP ${response.code()}: Could not create product.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                Toast.makeText(
                    this@ProductsActivity,
                    "Error: ${e.localizedMessage ?: "Network failure"}",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                progress.dismiss()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun submitPriceOnlyUpdate(
        site: ConnectedSite,
        product: StoreProduct,
        regularPrice: String,
        salePrice: String
    ) {
        val progress = ProgressDialog(this).apply {
            setMessage("Updating product price on ${site.displayName}…")
            setCancelable(false)
            show()
        }

        val request = ProductPriceUpdateRequest(
            productId = product.id,
            variationId = product.variationId,
            regularPrice = regularPrice,
            salePrice = salePrice
        )

        lifecycleScope.launch {
            try {
                val apiService = ApiClient.getServiceForSite(site)
                val response = withContext(Dispatchers.IO) {
                    apiService.updateProductPrice(request)
                }

                if (response.isSuccessful) {
                    val body = response.body()
                    if (body != null && body.success) {
                        val updatedProduct = body.product ?: product.copy(
                            regularPrice = regularPrice,
                            salePrice = salePrice,
                            price = salePrice.ifEmpty { regularPrice }
                        )
                        applyUpdatedProductToList(product, updatedProduct)
                        Toast.makeText(
                            this@ProductsActivity,
                            body.message?.takeIf { it.isNotBlank() } ?: "Product price updated!",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(
                            this@ProductsActivity,
                            body?.message ?: "Failed to update product price.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } else if (response.code() == 404) {
                    Toast.makeText(
                        this@ProductsActivity,
                        "Plugin update needed: /product-price-update endpoint not found (HTTP 404).",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    Toast.makeText(
                        this@ProductsActivity,
                        "HTTP ${response.code()}: Could not update price.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                Toast.makeText(
                    this@ProductsActivity,
                    "Error: ${e.localizedMessage ?: "Network failure"}",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                progress.dismiss()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun submitFullProductUpdate(
        site: ConnectedSite,
        product: StoreProduct,
        updatedName: String,
        regularPrice: String,
        salePrice: String,
        sku: String,
        stockStatus: String,
        categoryIds: List<Int>,
        imageUri: Uri?
    ) {
        val progress = ProgressDialog(this).apply {
            setMessage(
                if (imageUri != null) {
                    "Uploading photo & updating product on ${site.displayName}…"
                } else {
                    "Updating product on ${site.displayName}…"
                }
            )
            setCancelable(false)
            show()
        }

        lifecycleScope.launch {
            try {
                val imagePart = if (imageUri != null) {
                    withContext(Dispatchers.IO) {
                        buildCompressedImagePart(imageUri, product.id)
                    }
                } else {
                    null
                }

                if (imageUri != null && imagePart == null) {
                    Toast.makeText(
                        this@ProductsActivity,
                        "Could not read the selected image.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@launch
                }

                val textType = "text/plain".toMediaType()
                val categoryJson = gson.toJson(categoryIds)
                val apiService = ApiClient.getServiceForSite(site)
                val response = withContext(Dispatchers.IO) {
                    apiService.updateProduct(
                        productId = product.id.toString().toRequestBody(textType),
                        variationId = product.variationId.toString().toRequestBody(textType),
                        name = updatedName.toRequestBody(textType),
                        regularPrice = regularPrice.toRequestBody(textType),
                        salePrice = salePrice.toRequestBody(textType),
                        sku = sku.toRequestBody(textType),
                        stockStatus = stockStatus.toRequestBody(textType),
                        categoryIds = categoryJson.toRequestBody(textType),
                        image = imagePart
                    )
                }

                if (response.isSuccessful) {
                    val body = response.body()
                    if (body != null && body.success) {
                        ProductImageLoader.invalidate(product.image)
                        val resolvedCats = storeCategories.filter { it.id in categoryIds }
                        val updatedProduct = body.product ?: product.copy(
                            name = updatedName,
                            sku = sku,
                            stockStatus = stockStatus,
                            regularPrice = regularPrice,
                            salePrice = salePrice,
                            price = salePrice.ifEmpty { regularPrice },
                            categoryIds = categoryIds,
                            categories = resolvedCats
                        )
                        ProductImageLoader.invalidate(updatedProduct.image)
                        applyUpdatedProductToList(product, updatedProduct)
                        fetchProductsAndCategories(currentSearchQuery, refreshCategories = true)
                        Toast.makeText(
                            this@ProductsActivity,
                            body.message?.takeIf { it.isNotBlank() } ?: "Product updated!",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(
                            this@ProductsActivity,
                            body?.message ?: "Failed to update product.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } else if (response.code() == 404) {
                    Toast.makeText(
                        this@ProductsActivity,
                        "Plugin update needed: /product-update endpoint not found (HTTP 404).",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    Toast.makeText(
                        this@ProductsActivity,
                        "HTTP ${response.code()}: Could not update product.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                Toast.makeText(
                    this@ProductsActivity,
                    "Error: ${e.localizedMessage ?: "Network failure"}",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                progress.dismiss()
            }
        }
    }

    private fun applyUpdatedProductToList(oldProduct: StoreProduct, updatedProduct: StoreProduct) {
        val idx = currentProducts.indexOfFirst {
            it.id == oldProduct.id && it.variationId == oldProduct.variationId
        }
        if (idx >= 0) {
            currentProducts[idx] = updatedProduct
            productAdapter.submitList(currentProducts.toList())
        }
    }

    private fun buildCompressedImagePart(uri: Uri, productId: Int): MultipartBody.Part? {
        return runCatching {
            val rawBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } else {
                @Suppress("DEPRECATION")
                contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            } ?: return null

            val maxDim = 1000
            val currentMax = max(rawBitmap.width, rawBitmap.height)
            val scaledBitmap = if (currentMax > maxDim) {
                val scale = maxDim.toFloat() / currentMax.toFloat()
                val w = (rawBitmap.width * scale).roundToInt().coerceAtLeast(1)
                val h = (rawBitmap.height * scale).roundToInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(rawBitmap, w, h, true).also {
                    if (it !== rawBitmap) rawBitmap.recycle()
                }
            } else {
                rawBitmap
            }

            val outputStream = ByteArrayOutputStream()
            scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 85, outputStream)
            scaledBitmap.recycle()

            val bytes = outputStream.toByteArray()
            val requestBody = bytes.toRequestBody("image/jpeg".toMediaType())
            MultipartBody.Part.createFormData(
                "image",
                "product_${productId}_${System.currentTimeMillis()}.jpg",
                requestBody
            )
        }.getOrNull()
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    companion object {
        const val EXTRA_SITE_FILTER = "extra_site_filter"
    }
}
