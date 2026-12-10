package com.example

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.adapter.StoreProductAdapter
import com.example.data.PrefsManager
import com.example.databinding.ActivityCreateOrderBinding
import com.example.model.ConnectedSite
import com.example.model.CreateOrderRequest
import com.example.model.EditableOrderItemPayload
import com.example.model.Order
import com.example.model.OrderItem
import com.example.model.StoreProduct
import com.example.network.ApiClient
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

/**
 * Manual Order Creation Screen (CreateOrderActivity)
 *
 * Allows merchants to quickly create a real WooCommerce order directly from WhatsApp,
 * phone, or Facebook messages—including selecting Simple or Website-created Variable products,
 * custom items, delivery fee, discount, and initial status—and immediately open OrderDetailActivity
 * for 1-click Steadfast or Pathao dispatch.
 */
class CreateOrderActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCreateOrderBinding
    private lateinit var prefsManager: PrefsManager

    private data class DraftOrderItem(
        val productId: Int,
        val variationId: Int,
        val name: String,
        var qty: Int,
        var unitPrice: Double
    ) {
        val lineTotal: Double get() = qty.coerceAtLeast(1) * unitPrice.coerceAtLeast(0.0)
    }

    private var selectedSite: ConnectedSite? = null
    private val draftItems = mutableListOf<DraftOrderItem>()
    private val statusKeys = mutableListOf<String>()
    private val statusLabels = mutableListOf<String>()
    private var cachedStoreProducts = mutableListOf<StoreProduct>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefsManager = PrefsManager(this)

        val sites = prefsManager.getConnectedSites()
        if (sites.isEmpty()) {
            finish()
            return
        }

        val requestedSiteUrl = intent.getStringExtra(EXTRA_SITE_URL)
            ?.takeIf { it.isNotBlank() && it != PrefsManager.SITE_FILTER_ALL }
            ?: prefsManager.activeSiteFilter.takeIf { it != PrefsManager.SITE_FILTER_ALL }

        selectedSite = if (requestedSiteUrl != null) {
            prefsManager.getSiteByUrl(requestedSiteUrl) ?: sites.first()
        } else {
            sites.first()
        }

        enableEdgeToEdge()
        binding = ActivityCreateOrderBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
        }

        applyWindowInsets()
        setupListeners()
        rebuildStoreSelector(sites)
        populateStatusSpinner()
        renderDraftItems()
        recalculateTotals()
    }

    private fun applyWindowInsets() {
        val initialAppBarTop = binding.appBarLayout.paddingTop
        val initialRootLeft = binding.createOrderRoot.paddingLeft
        val initialRootRight = binding.createOrderRoot.paddingRight
        val initialBottomPad = binding.bottomCreateBar.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.createOrderRoot) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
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
            binding.bottomCreateBar.setPadding(
                binding.bottomCreateBar.paddingLeft,
                binding.bottomCreateBar.paddingTop,
                binding.bottomCreateBar.paddingRight,
                initialBottomPad + maxOf(systemBars.bottom, ime.bottom)
            )
            insets
        }
    }

    private fun setupListeners() {
        binding.btnBackCreateOrder.setOnClickListener { finish() }

        binding.btnPickStoreProduct.setOnClickListener {
            openProductPickerSheet()
        }

        binding.btnAddCustomItem.setOnClickListener {
            showAddCustomItemDialog()
        }

        binding.chipShip0.setOnClickListener { binding.etShippingFee.setText("0") }
        binding.chipShip60.setOnClickListener { binding.etShippingFee.setText("60") }
        binding.chipShip100.setOnClickListener { binding.etShippingFee.setText("100") }
        binding.chipShip120.setOnClickListener { binding.etShippingFee.setText("120") }
        binding.chipShip150.setOnClickListener { binding.etShippingFee.setText("150") }

        binding.etShippingFee.doAfterTextChanged { recalculateTotals() }
        binding.etDiscountAmount.doAfterTextChanged { recalculateTotals() }

        binding.btnSubmitCreateOrder.setOnClickListener {
            submitManualOrder()
        }
    }

    private fun rebuildStoreSelector(sites: List<ConnectedSite>) {
        val current = selectedSite ?: sites.first()
        binding.tvCreateOrderStoreSubtitle.text = "Store: ${current.displayName}"

        if (sites.size <= 1) {
            binding.scrollCreateOrderSites.visibility = View.GONE
            return
        }

        binding.scrollCreateOrderSites.visibility = View.VISIBLE
        binding.layoutCreateOrderSiteChips.removeAllViews()

        val activeNormalized = PrefsManager.normalizeBaseUrl(current.siteUrl)
        for (site in sites) {
            val siteNorm = PrefsManager.normalizeBaseUrl(site.siteUrl)
            val isSelected = siteNorm.equals(activeNormalized, ignoreCase = true)

            val pill = TextView(this).apply {
                text = site.displayName
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                setBackgroundResource(
                    if (isSelected) R.drawable.bg_site_pill_white else R.drawable.bg_site_pill_dark
                )
                setTextColor(
                    ContextCompat.getColor(
                        this@CreateOrderActivity,
                        if (isSelected) R.color.text_primary else R.color.white
                    )
                )
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), 0, dp(12), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(33)
                ).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener {
                    if (!siteNorm.equals(activeNormalized, ignoreCase = true)) {
                        selectedSite = site
                        cachedStoreProducts.clear()
                        rebuildStoreSelector(sites)
                        populateStatusSpinner()
                    }
                }
            }
            binding.layoutCreateOrderSiteChips.addView(pill)
        }
    }

    private fun populateStatusSpinner() {
        val site = selectedSite ?: return
        val statuses = prefsManager.getAvailableStatuses(site.siteUrl)
        statusKeys.clear()
        statusLabels.clear()

        if (statuses.isEmpty()) {
            statusKeys.addAll(listOf("processing", "pending", "on-hold", "completed"))
            statusLabels.addAll(listOf("Processing", "Pending Payment", "On hold", "Completed"))
        } else {
            for ((k, v) in statuses) {
                statusKeys.add(k)
                statusLabels.add(v)
            }
        }

        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, statusLabels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerNewOrderStatus.adapter = adapter

        val defaultIdx = statusKeys.indexOfFirst { it.equals("processing", ignoreCase = true) }
        if (defaultIdx >= 0) {
            binding.spinnerNewOrderStatus.setSelection(defaultIdx)
        }
    }

    private fun openProductPickerSheet() {
        val site = selectedSite ?: return
        val dialog = BottomSheetDialog(this)
        val pickerView = layoutInflater.inflate(R.layout.dialog_product_picker, null)
        dialog.setContentView(pickerView)

        val tvTitle = pickerView.findViewById<TextView>(R.id.tvPickerTitle)
        val tvSubtitle = pickerView.findViewById<TextView>(R.id.tvPickerSubtitle)
        val btnClose = pickerView.findViewById<ImageButton>(R.id.btnClosePicker)
        val etSearch = pickerView.findViewById<EditText>(R.id.etPickerSearch)
        val layoutLoading = pickerView.findViewById<View>(R.id.layoutPickerLoading)
        val tvStatus = pickerView.findViewById<TextView>(R.id.tvPickerStatus)
        val rvProducts = pickerView.findViewById<RecyclerView>(R.id.rvPickerProducts)

        tvTitle.text = "Select Product (${site.displayName})"
        tvSubtitle.text = "Simple products & website variations appear here"

        val adapter = StoreProductAdapter("+ Add") { product ->
            val existingIdx = draftItems.indexOfFirst {
                it.productId == product.id &&
                    it.variationId == product.variationId &&
                    product.id > 0
            }
            if (existingIdx >= 0) {
                draftItems[existingIdx].qty += 1
            } else {
                draftItems.add(
                    DraftOrderItem(
                        productId = product.id,
                        variationId = product.variationId,
                        name = product.safeName.ifEmpty { "Product #${product.id}" },
                        qty = 1,
                        unitPrice = product.effectiveUnitPrice
                    )
                )
            }
            renderDraftItems()
            recalculateTotals()
            dialog.dismiss()
        }

        rvProducts.layoutManager = LinearLayoutManager(this)
        rvProducts.adapter = adapter

        var searchJob: Job? = null

        fun loadProducts(query: String) {
            layoutLoading.visibility = View.VISIBLE
            tvStatus.visibility = View.GONE
            lifecycleScope.launch {
                try {
                    val service = ApiClient.getServiceForSite(site)
                    val response = withContext(Dispatchers.IO) {
                        service.getProducts(search = query, perPage = 60)
                    }
                    if (response.isSuccessful && response.body()?.success == true) {
                        val list = response.body()?.products.orEmpty()
                        if (query.isEmpty()) {
                            cachedStoreProducts.clear()
                            cachedStoreProducts.addAll(list)
                        }
                        adapter.submitList(list)
                        if (list.isEmpty()) {
                            tvStatus.text = "No matching products found."
                            tvStatus.visibility = View.VISIBLE
                        }
                    } else {
                        tvStatus.text = response.body()?.message
                            ?: "HTTP ${response.code()}: Could not load store products."
                        tvStatus.visibility = View.VISIBLE
                    }
                } catch (e: Exception) {
                    tvStatus.text = "Error: ${e.localizedMessage ?: "Network error"}"
                    tvStatus.visibility = View.VISIBLE
                } finally {
                    layoutLoading.visibility = View.GONE
                }
            }
        }

        btnClose.setOnClickListener { dialog.dismiss() }

        etSearch.doAfterTextChanged { editable ->
            val q = editable?.toString().orEmpty().trim()
            searchJob?.cancel()
            searchJob = lifecycleScope.launch {
                delay(280L)
                loadProducts(q)
            }
        }

        if (cachedStoreProducts.isNotEmpty()) {
            adapter.submitList(cachedStoreProducts)
        }
        loadProducts("")
        dialog.show()
    }

    private fun showAddCustomItemDialog() {
        val pad = dp(16)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8), pad, 0)
        }

        val etName = EditText(this).apply {
            hint = "Item Name (e.g. Custom Panjabi XL)"
            setSingleLine(true)
        }
        val etPrice = EditText(this).apply {
            hint = "Unit Price (TK)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setSingleLine(true)
        }
        val etQty = EditText(this).apply {
            hint = "Quantity"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText("1")
            setSingleLine(true)
        }
        container.addView(etName)
        container.addView(etPrice)
        container.addView(etQty)

        AlertDialog.Builder(this)
            .setTitle("Add Custom Item")
            .setView(container)
            .setPositiveButton("Add Item") { _, _ ->
                val name = etName.text?.toString().orEmpty().trim()
                val price = etPrice.text?.toString().orEmpty().trim().toDoubleOrNull() ?: 0.0
                val qty = etQty.text?.toString().orEmpty().trim().toIntOrNull()?.coerceAtLeast(1) ?: 1
                if (name.isEmpty()) {
                    Toast.makeText(this, "Enter item name.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                draftItems.add(
                    DraftOrderItem(
                        productId = 0,
                        variationId = 0,
                        name = name,
                        qty = qty,
                        unitPrice = price
                    )
                )
                renderDraftItems()
                recalculateTotals()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun renderDraftItems() {
        binding.layoutDraftItemsContainer.removeAllViews()
        binding.tvDraftItemsCount.text = "${draftItems.size} item${if (draftItems.size == 1) "" else "s"}"
        binding.tvEmptyDraftItems.visibility = if (draftItems.isEmpty()) View.VISIBLE else View.GONE

        for (index in draftItems.indices) {
            val item = draftItems[index]
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_search_box)
                setPadding(dp(12), dp(10), dp(10), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(8)
                }
            }

            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val tvName = TextView(this).apply {
                text = item.name
                setTextColor(ContextCompat.getColor(this@CreateOrderActivity, R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setTypeface(null, Typeface.BOLD)
            }
            val tvPrice = TextView(this).apply {
                text = "৳${formatDecimal(item.unitPrice)} × ${item.qty} = ৳${formatDecimal(item.lineTotal)}"
                setTextColor(ContextCompat.getColor(this@CreateOrderActivity, R.color.brand_primary_dark))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            }
            infoCol.addView(tvName)
            infoCol.addView(tvPrice)
            row.addView(infoCol)

            val btnMinus = buildMiniButton("-") {
                if (item.qty > 1) {
                    item.qty -= 1
                    renderDraftItems()
                    recalculateTotals()
                }
            }
            val tvQty = TextView(this).apply {
                text = item.qty.toString()
                setTextColor(ContextCompat.getColor(this@CreateOrderActivity, R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(28), dp(34))
            }
            val btnPlus = buildMiniButton("+") {
                item.qty += 1
                renderDraftItems()
                recalculateTotals()
            }
            val btnRemove = buildMiniButton("✕", Color.parseColor("#DC2626")) {
                draftItems.removeAt(index)
                renderDraftItems()
                recalculateTotals()
            }

            row.addView(btnMinus)
            row.addView(tvQty)
            row.addView(btnPlus)
            row.addView(btnRemove)
            binding.layoutDraftItemsContainer.addView(row)
        }
    }

    private fun buildMiniButton(
        label: String,
        textColor: Int = ContextCompat.getColor(this, R.color.text_primary),
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setBackgroundResource(R.drawable.bg_tab_inactive)
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                marginStart = dp(4)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun recalculateTotals() {
        val subtotal = draftItems.sumOf { it.lineTotal }
        val shipping = binding.etShippingFee.text?.toString()?.trim()?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
        val discount = binding.etDiscountAmount.text?.toString()?.trim()?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
        val grandTotal = (subtotal + shipping - discount).coerceAtLeast(0.0)

        binding.tvSummaryItemsSubtotal.text = "৳${formatDecimal(subtotal)}"
        binding.tvSummaryShipping.text = "৳${formatDecimal(shipping)}"
        if (discount > 0.0) {
            binding.rowSummaryDiscount.visibility = View.VISIBLE
            binding.tvSummaryDiscount.text = "-৳${formatDecimal(discount)}"
        } else {
            binding.rowSummaryDiscount.visibility = View.GONE
        }
        binding.tvSummaryGrandTotal.text = "৳${formatDecimal(grandTotal)}"
    }

    private fun submitManualOrder() {
        val site = selectedSite ?: return
        val name = binding.etNewCustomerName.text?.toString().orEmpty().trim()
        val phone = binding.etNewCustomerPhone.text?.toString().orEmpty().trim()
        val address = binding.etNewCustomerAddress.text?.toString().orEmpty().trim()
        val note = binding.etNewOrderNote.text?.toString().orEmpty().trim()

        if (name.isEmpty()) {
            Toast.makeText(this, "Please enter customer name.", Toast.LENGTH_SHORT).show()
            binding.etNewCustomerName.requestFocus()
            return
        }
        if (phone.isEmpty()) {
            Toast.makeText(this, "Please enter customer phone number.", Toast.LENGTH_SHORT).show()
            binding.etNewCustomerPhone.requestFocus()
            return
        }
        if (address.isEmpty()) {
            Toast.makeText(this, "Please enter delivery address.", Toast.LENGTH_SHORT).show()
            binding.etNewCustomerAddress.requestFocus()
            return
        }
        if (draftItems.isEmpty()) {
            Toast.makeText(this, "Please add at least 1 product or custom item.", Toast.LENGTH_SHORT).show()
            return
        }

        val shipping = binding.etShippingFee.text?.toString()?.trim()?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
        val discount = binding.etDiscountAmount.text?.toString()?.trim()?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
        val statusPos = binding.spinnerNewOrderStatus.selectedItemPosition
        val selectedStatus = statusKeys.getOrElse(statusPos) { "processing" }

        val itemsPayload = draftItems.map { item ->
            EditableOrderItemPayload(
                productId = item.productId,
                variationId = item.variationId,
                name = item.name,
                qty = item.qty.coerceAtLeast(1),
                unitPrice = formatDecimal(item.unitPrice),
                total = formatDecimal(item.lineTotal)
            )
        }

        val request = CreateOrderRequest(
            customerName = name,
            phone = phone,
            address = address,
            note = note,
            status = selectedStatus,
            shippingFee = shipping,
            discount = discount,
            items = itemsPayload
        )

        setSubmitting(true)
        lifecycleScope.launch {
            try {
                val service = ApiClient.getServiceForSite(site)
                val response = withContext(Dispatchers.IO) {
                    service.createOrder(request)
                }
                if (response.isSuccessful) {
                    val body = response.body()
                    if (body != null && body.success) {
                        val normalizedSiteUrl = PrefsManager.normalizeBaseUrl(site.siteUrl)
                        val createdId = body.order?.id?.takeIf { it > 0 } ?: body.orderId
                        if (createdId > 0) {
                            prefsManager.updateSiteMetadata(
                                siteUrl = normalizedSiteUrl,
                                latestOrderId = createdId
                            )
                        }

                        val fallbackTotal = formatDecimal(
                            (draftItems.sumOf { it.lineTotal } + shipping - discount).coerceAtLeast(0.0)
                        )
                        val resolvedOrder = (body.order ?: Order(
                            id = createdId,
                            status = selectedStatus,
                            total = fallbackTotal,
                            date = "Just now",
                            customerName = name,
                            phone = phone,
                            address = address,
                            note = note,
                            items = draftItems.map {
                                OrderItem(
                                    name = it.name,
                                    qty = it.qty,
                                    total = formatDecimal(it.lineTotal),
                                    productId = it.productId,
                                    variationId = it.variationId,
                                    unitPrice = formatDecimal(it.unitPrice)
                                )
                            },
                            shippingTotal = formatDecimal(shipping)
                        )).copy(
                            siteUrl = normalizedSiteUrl,
                            siteName = site.displayName
                        )

                        Toast.makeText(
                            this@CreateOrderActivity,
                            body.message?.takeIf { it.isNotBlank() }
                                ?: "Order #${resolvedOrder.id} created!",
                            Toast.LENGTH_SHORT
                        ).show()

                        val detailIntent = Intent(this@CreateOrderActivity, OrderDetailActivity::class.java).apply {
                            putExtra(MainActivity.EXTRA_ORDER, resolvedOrder)
                            putExtra(
                                MainActivity.EXTRA_AVAILABLE_STATUSES,
                                HashMap(prefsManager.getAvailableStatuses(normalizedSiteUrl))
                            )
                        }
                        startActivity(detailIntent)
                        finish()
                    } else {
                        Toast.makeText(
                            this@CreateOrderActivity,
                            body?.message ?: "Could not create order.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } else if (response.code() == 404) {
                    Toast.makeText(
                        this@CreateOrderActivity,
                        "Plugin update needed: /wp-json/order-app/v1/order-create not found (HTTP 404).",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    Toast.makeText(
                        this@CreateOrderActivity,
                        "HTTP ${response.code()}: Could not create order.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                Toast.makeText(
                    this@CreateOrderActivity,
                    "Error creating order: ${e.localizedMessage ?: "Network error"}",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                setSubmitting(false)
            }
        }
    }

    private fun setSubmitting(isSubmitting: Boolean) {
        binding.layoutCreatingOrderProgress.visibility = if (isSubmitting) View.VISIBLE else View.GONE
        binding.btnSubmitCreateOrder.isEnabled = !isSubmitting
        binding.btnPickStoreProduct.isEnabled = !isSubmitting
        binding.btnAddCustomItem.isEnabled = !isSubmitting
    }

    private fun formatDecimal(value: Double): String {
        val rounded = (value * 100.0).roundToLong() / 100.0
        return if (rounded % 1.0 == 0.0) {
            rounded.roundToLong().toString()
        } else {
            rounded.toString()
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
        const val EXTRA_SITE_URL = "extra_site_url"
    }
}
