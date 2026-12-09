package com.example

import android.app.ProgressDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import com.example.model.ConnectedSite
import com.example.model.ProductPriceUpdateRequest
import com.example.model.StoreProduct
import com.example.network.ApiClient
import com.example.network.ProductImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
 * Store Products Manager (ProductsActivity)
 *
 * Allows merchants to browse/search WooCommerce products & variations for any connected website
 * and immediately update Product Name, Regular Price, Sale Price, and Product Image via:
 * - GET  {site_url}/wp-json/order-app/v1/products
 * - POST {site_url}/wp-json/order-app/v1/product-price-update (when only price changed)
 * - POST {site_url}/wp-json/order-app/v1/product-update (multipart: name, prices & optional image)
 */
class ProductsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityProductsBinding
    private lateinit var prefsManager: PrefsManager
    private lateinit var productAdapter: StoreProductAdapter

    private var activeSite: ConnectedSite? = null
    private val currentProducts = mutableListOf<StoreProduct>()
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
            Toast.makeText(this, "No connected store found.", Toast.LENGTH_SHORT).show()
            finish()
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
        setupRecyclerView()
        setupListeners()
        rebuildSitePills(sites)
        updateScopeSubtitle()
        fetchProducts("")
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
            showEditProductDialog(clickedProduct)
        }
        binding.rvProducts.apply {
            layoutManager = LinearLayoutManager(this@ProductsActivity)
            adapter = productAdapter
        }
    }

    private fun setupListeners() {
        binding.btnBackProducts.setOnClickListener {
            finish()
        }

        binding.btnRefreshProducts.setOnClickListener {
            fetchProducts(currentSearchQuery)
        }

        binding.swipeRefreshProducts.setColorSchemeResources(
            R.color.brand_primary,
            R.color.status_processing,
            R.color.status_completed
        )
        binding.swipeRefreshProducts.setOnRefreshListener {
            fetchProducts(currentSearchQuery)
        }

        binding.etSearchProducts.doAfterTextChanged { editable ->
            val q = editable?.toString().orEmpty().trim()
            currentSearchQuery = q
            binding.btnClearProductSearch.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE

            searchJob?.cancel()
            searchJob = lifecycleScope.launch {
                delay(300L)
                fetchProducts(q)
            }
        }

        binding.btnClearProductSearch.setOnClickListener {
            binding.etSearchProducts.setText("")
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
                        rebuildSitePills(sites)
                        updateScopeSubtitle()
                        fetchProducts(currentSearchQuery)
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

    private fun updateScopeSubtitle(productCount: Int? = null) {
        val site = activeSite ?: return
        val base = site.displayName
        binding.tvProductsScopeSubtitle.text = if (productCount != null) {
            "$base • $productCount products • Tap any product to edit"
        } else {
            "$base • Tap any product to edit"
        }
    }

    private fun fetchProducts(query: String) {
        val site = activeSite ?: return
        binding.swipeRefreshProducts.isRefreshing = true
        binding.layoutProductsEmptyState.visibility = View.GONE

        lifecycleScope.launch {
            try {
                val apiService = ApiClient.getServiceForSite(site)
                val response = withContext(Dispatchers.IO) {
                    apiService.getProducts(search = query, perPage = 60)
                }

                if (response.isSuccessful) {
                    val body = response.body()
                    if (body != null && body.success) {
                        val list = body.products.orEmpty()
                        currentProducts.clear()
                        currentProducts.addAll(list)
                        productAdapter.submitList(list.toList())
                        updateScopeSubtitle(list.size)

                        if (list.isEmpty()) {
                            showEmptyState(
                                title = if (query.isEmpty()) "No Products Found" else "No Matching Products",
                                subtitle = if (query.isEmpty()) {
                                    "Your WooCommerce store returned 0 products."
                                } else {
                                    "Try a different product name or SKU."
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
                        subtitle = "Endpoint /wp-json/order-app/v1/products returned HTTP 404 on ${site.displayName}. Please update your WordPress plugin with the prompt provided."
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

    private fun showEditProductDialog(product: StoreProduct) {
        val site = activeSite ?: return
        pendingSelectedImageUri = null

        val dialogView = layoutInflater.inflate(R.layout.dialog_edit_product, null)
        val ivThumb = dialogView.findViewById<ImageView>(R.id.ivEditProductThumb)
        val tvImageStatus = dialogView.findViewById<TextView>(R.id.tvEditImageStatus)
        val btnPickImage = dialogView.findViewById<View>(R.id.btnPickProductImage)
        val btnResetImage = dialogView.findViewById<View>(R.id.btnResetProductImage)
        val etName = dialogView.findViewById<EditText>(R.id.etEditProductName)
        val etRegular = dialogView.findViewById<EditText>(R.id.etEditRegularPrice)
        val etSale = dialogView.findViewById<EditText>(R.id.etEditSalePrice)
        val tvHint = dialogView.findViewById<TextView>(R.id.tvEditProductHint)

        activeEditImageView = ivThumb
        activeEditImageStatusView = tvImageStatus
        activeResetImageButton = btnResetImage

        ProductImageLoader.loadInto(
            imageView = ivThumb,
            imageUrl = product.image,
            scope = lifecycleScope,
            placeholderRes = R.drawable.ic_package_box
        )
        tvImageStatus.text = if (product.image.isNullOrBlank()) {
            "No product photo yet"
        } else {
            "Current product photo"
        }

        val initialName = product.safeName.ifEmpty { "Product #${product.id}" }
        etName.setText(initialName)
        etName.setSelection(etName.text.length)

        val initialRegular = product.safeRegularPrice.ifEmpty { product.safePrice }
        etRegular.setText(initialRegular)
        etSale.setText(product.safeSalePrice)

        tvHint.text = if (product.variationId > 0) {
            "Store: ${site.displayName} • Updates product title, variation image & prices."
        } else {
            "Store: ${site.displayName} • Updates live WooCommerce catalog immediately."
        }

        btnPickImage.setOnClickListener {
            pickProductImageLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }

        btnResetImage.setOnClickListener {
            pendingSelectedImageUri = null
            btnResetImage.visibility = View.GONE
            tvImageStatus.text = if (product.image.isNullOrBlank()) {
                "No product photo yet"
            } else {
                "Current product photo"
            }
            ProductImageLoader.loadInto(
                imageView = ivThumb,
                imageUrl = product.image,
                scope = lifecycleScope,
                placeholderRes = R.drawable.ic_package_box
            )
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Edit Product")
            .setView(dialogView)
            .setPositiveButton("Save Update", null)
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
                dialog.dismiss()

                val nameChanged = updatedName != product.safeName
                if (!nameChanged && chosenImageUri == null) {
                    submitPriceOnlyUpdate(site, product, regularRaw, saleRaw)
                } else {
                    submitFullProductUpdate(site, product, updatedName, regularRaw, saleRaw, chosenImageUri)
                }
            }
        }

        dialog.show()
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
                val apiService = ApiClient.getServiceForSite(site)
                val response = withContext(Dispatchers.IO) {
                    apiService.updateProduct(
                        productId = product.id.toString().toRequestBody(textType),
                        variationId = product.variationId.toString().toRequestBody(textType),
                        name = updatedName.toRequestBody(textType),
                        regularPrice = regularPrice.toRequestBody(textType),
                        salePrice = salePrice.toRequestBody(textType),
                        image = imagePart
                    )
                }

                if (response.isSuccessful) {
                    val body = response.body()
                    if (body != null && body.success) {
                        ProductImageLoader.invalidate(product.image)
                        val updatedProduct = body.product ?: product.copy(
                            name = updatedName,
                            regularPrice = regularPrice,
                            salePrice = salePrice,
                            price = salePrice.ifEmpty { regularPrice }
                        )
                        ProductImageLoader.invalidate(updatedProduct.image)
                        applyUpdatedProductToList(product, updatedProduct)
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
                        "Plugin update needed: /product-update endpoint not found (HTTP 404). Add it using the plugin prompt.",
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
