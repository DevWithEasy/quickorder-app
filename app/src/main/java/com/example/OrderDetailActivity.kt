package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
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
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.adapter.StoreProductAdapter
import com.example.analytics.OrderAnalyticsCalculator
import com.example.data.PrefsManager
import com.example.databinding.ActivityOrderDetailBinding
import com.example.model.EditableOrderItemPayload
import com.example.model.Order
import com.example.model.OrderItem
import com.example.model.OrderItemsUpdateRequest
import com.example.model.OrderUpdateRequest
import com.example.model.SendSteadfastRequest
import com.example.model.StoreProduct
import com.example.network.ApiClient
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Step 4: Order Details, Edit Order, Call/WhatsApp & 1-Click Steadfast Screen (OrderDetailActivity)
 *
 * - Displays ordered items list.
 * - Quick action buttons: Call Customer, WhatsApp Customer with pre-filled Bengali confirmation message,
 *   and Copy Info.
 * - Editable fields for customer_name, phone, address, total, note, and a status Spinner populated
 *   from available_statuses.
 * - "Save Changes" button calling POST {site_url}/wp-json/order-app/v1/order-update.
 * - Below that, if consignment_id is empty, shows a "Send to Steadfast Courier" button calling
 *   POST {site_url}/wp-json/order-app/v1/send-steadfast; once sent or if consignment_id already exists,
 *   hides the button and displays consignment_id and tracking_code in a green card.
 */
class OrderDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityOrderDetailBinding
    private lateinit var prefsManager: PrefsManager
    private lateinit var currentOrder: Order

    private val statusKeys = mutableListOf<String>()
    private val statusLabels = mutableListOf<String>()

    private data class EditableItemDraft(
        val productId: Int,
        val variationId: Int,
        val name: String,
        var qty: Int,
        var unitPrice: Double
    ) {
        val lineTotal: Double get() = qty.coerceAtLeast(1) * unitPrice.coerceAtLeast(0.0)
    }

    private var isEditingItems: Boolean = false
    private val editableItems = mutableListOf<EditableItemDraft>()
    private var inferredShippingFee: Double = 0.0
    private var cachedPickerProducts: List<StoreProduct> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefsManager = PrefsManager(this)

        val orderFromIntent = extractOrderFromIntent()
        if (orderFromIntent == null) {
            Toast.makeText(this, "Order data not found.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        currentOrder = orderFromIntent

        enableEdgeToEdge()
        binding = ActivityOrderDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets()
        setupToolbar()
        populateOrderedItems(currentOrder.safeItems)
        populateEditFieldsAndStatusSpinner()
        updateSteadfastSectionUi(
            consignmentId = currentOrder.safeConsignmentId,
            trackingCode = currentOrder.safeTrackingCode
        )
        setupActionListeners()
    }

    @Suppress("DEPRECATION")
    private fun extractOrderFromIntent(): Order? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getSerializableExtra(MainActivity.EXTRA_ORDER, Order::class.java)
        } else {
            intent.getSerializableExtra(MainActivity.EXTRA_ORDER) as? Order
        }
    }

    @Suppress("DEPRECATION", "UNCHECKED_CAST")
    private fun extractStatusesFromIntent(): LinkedHashMap<String, String> {
        val rawMap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getSerializableExtra(MainActivity.EXTRA_AVAILABLE_STATUSES, HashMap::class.java)
                as? Map<String, String>
        } else {
            intent.getSerializableExtra(MainActivity.EXTRA_AVAILABLE_STATUSES) as? Map<String, String>
        }
        return if (!rawMap.isNullOrEmpty()) {
            LinkedHashMap(rawMap)
        } else {
            prefsManager.getAvailableStatuses()
        }
    }

    private fun applyWindowInsets() {
        val initialAppBarTop = binding.appBarLayout.paddingTop
        val initialRootLeft = binding.detailRoot.paddingLeft
        val initialRootRight = binding.detailRoot.paddingRight
        val initialContentBottom = binding.layoutDetailContent.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.detailRoot) { view, insets ->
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
            binding.layoutDetailContent.setPadding(
                binding.layoutDetailContent.paddingLeft,
                binding.layoutDetailContent.paddingTop,
                binding.layoutDetailContent.paddingRight,
                initialContentBottom + systemBars.bottom
            )
            insets
        }
    }

    private fun setupToolbar() {
        val orderShopName = currentOrder.safeSiteName.ifBlank {
            prefsManager.siteName.ifBlank { getString(R.string.app_name) }
        }
        binding.toolbarDetail.title = "Order #${currentOrder.id} • $orderShopName"
        binding.toolbarDetail.subtitle = currentOrder.safeDate.ifEmpty {
            currentOrder.safeSiteUrl.removeSuffix("/")
        }
        binding.toolbarDetail.setNavigationOnClickListener {
            finish()
        }
    }

    /**
     * Populates the Ordered Items card (either compact View mode or interactive Edit mode).
     */
    private fun populateOrderedItems(items: List<OrderItem>) {
        if (isEditingItems) {
            renderEditableItemsList()
            return
        }

        binding.btnToggleEditItems.text = getString(R.string.btn_edit_items)
        binding.layoutEditItemsFooter.visibility = View.GONE
        binding.layoutOrderedItemsContainer.removeAllViews()

        val totalQty = items.sumOf { it.qty }
        binding.tvItemsCountBadge.text = if (totalQty == 1) "1 Item" else "$totalQty Items"

        if (items.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "No line items recorded for this order."
                setTextColor(ContextCompat.getColor(this@OrderDetailActivity, R.color.text_secondary))
                textSize = 13f
            }
            binding.layoutOrderedItemsContainer.addView(emptyTv)
            return
        }

        val density = resources.displayMetrics.density
        items.forEachIndexed { index, item ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val verticalPad = (8 * density).toInt()
                setPadding(0, verticalPad, 0, verticalPad)
            }

            val nameTv = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                text = "${item.safeName}  × ${item.qty}"
                setTextColor(ContextCompat.getColor(this@OrderDetailActivity, R.color.text_primary))
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
            }

            val priceTv = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                text = "৳ ${item.safeTotal}"
                setTextColor(ContextCompat.getColor(this@OrderDetailActivity, R.color.brand_primary_dark))
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
            }

            row.addView(nameTv)
            row.addView(priceTv)
            binding.layoutOrderedItemsContainer.addView(row)

            if (index < items.lastIndex) {
                val divider = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        (1 * density).toInt()
                    )
                    setBackgroundColor(
                        ContextCompat.getColor(this@OrderDetailActivity, R.color.divider_color)
                    )
                }
                binding.layoutOrderedItemsContainer.addView(divider)
            }
        }
    }

    private fun enterItemsEditMode() {
        val originalItems = currentOrder.safeItems
        val originalItemsSubtotal = originalItems.sumOf {
            OrderAnalyticsCalculator.parseOrderAmount(it.safeTotal)
        }
        val explicitShipping = currentOrder.shippingTotal?.let {
            OrderAnalyticsCalculator.parseOrderAmount(it)
        }
        val orderTotal = OrderAnalyticsCalculator.parseOrderAmount(currentOrder.safeTotal)
        inferredShippingFee = if (explicitShipping != null && explicitShipping > 0.0) {
            explicitShipping
        } else {
            (orderTotal - originalItemsSubtotal).coerceAtLeast(0.0)
        }

        editableItems.clear()
        for (item in originalItems) {
            editableItems.add(
                EditableItemDraft(
                    productId = item.productId,
                    variationId = item.variationId,
                    name = item.safeName.ifEmpty { "Product" },
                    qty = item.qty.coerceAtLeast(1),
                    unitPrice = item.safeUnitPrice
                )
            )
        }

        isEditingItems = true
        renderEditableItemsList()
    }

    private fun exitItemsEditMode() {
        isEditingItems = false
        populateOrderedItems(currentOrder.safeItems)
    }

    private fun renderEditableItemsList() {
        binding.btnToggleEditItems.text = getString(R.string.action_cancel)
        binding.layoutEditItemsFooter.visibility = View.VISIBLE
        binding.layoutOrderedItemsContainer.removeAllViews()

        val totalQty = editableItems.sumOf { it.qty }
        binding.tvItemsCountBadge.text = if (totalQty == 1) "1 Item" else "$totalQty Items"

        val density = resources.displayMetrics.density
        if (editableItems.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "All items removed. Tap '+ Add Product from Store' below to add products."
                setTextColor(ContextCompat.getColor(this@OrderDetailActivity, R.color.status_on_hold))
                textSize = 13f
                setPadding(0, (6 * density).toInt(), 0, (6 * density).toInt())
            }
            binding.layoutOrderedItemsContainer.addView(emptyTv)
        } else {
            editableItems.forEachIndexed { index, draft ->
                val itemWrapper = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    val padV = (8 * density).toInt()
                    setPadding(0, padV, 0, padV)
                }

                // Row A: Product Name + Line Total
                val topRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }

                val tvName = TextView(this).apply {
                    text = draft.name
                    setTextColor(ContextCompat.getColor(this@OrderDetailActivity, R.color.text_primary))
                    textSize = 14f
                    setTypeface(typeface, Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { marginEnd = (8 * density).toInt() }
                }
                topRow.addView(tvName)

                val tvLineTotal = TextView(this).apply {
                    text = OrderAnalyticsCalculator.formatTaka(draft.lineTotal)
                    setTextColor(ContextCompat.getColor(this@OrderDetailActivity, R.color.brand_primary_dark))
                    textSize = 14.5f
                    setTypeface(typeface, Typeface.BOLD)
                }
                topRow.addView(tvLineTotal)
                itemWrapper.addView(topRow)

                // Row B: Price/pc (clickable to edit) + Stepper (- qty +) + Swap + Remove
                val controlsRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (6 * density).toInt() }
                }

                val tvUnitPrice = TextView(this).apply {
                    text = "${OrderAnalyticsCalculator.formatTaka(draft.unitPrice)}/pc ✎"
                    setBackgroundResource(R.drawable.bg_search_box)
                    setTextColor(ContextCompat.getColor(this@OrderDetailActivity, R.color.text_primary))
                    textSize = 12f
                    setTypeface(typeface, Typeface.BOLD)
                    setPadding((9 * density).toInt(), (4 * density).toInt(), (9 * density).toInt(), (4 * density).toInt())
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        showEditUnitPriceDialog(index)
                    }
                }
                controlsRow.addView(tvUnitPrice)

                // Spacer
                controlsRow.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                })

                // Stepper: [-] qty [+]
                val btnMinus = buildCompactChipButton("−", "#F1F5F9", "#0F172A") {
                    if (draft.qty > 1) {
                        draft.qty--
                        renderEditableItemsList()
                    }
                }
                val tvQty = TextView(this).apply {
                    text = draft.qty.toString()
                    gravity = Gravity.CENTER
                    setTextColor(ContextCompat.getColor(this@OrderDetailActivity, R.color.text_primary))
                    textSize = 13.5f
                    setTypeface(typeface, Typeface.BOLD)
                    setPadding((8 * density).toInt(), 0, (8 * density).toInt(), 0)
                }
                val btnPlus = buildCompactChipButton("+", "#F1F5F9", "#0F172A") {
                    draft.qty++
                    renderEditableItemsList()
                }
                val btnSwap = buildCompactChipButton("Swap", "#E0F2FE", "#0284C7") {
                    openProductPicker(replaceIndex = index)
                }.apply {
                    (layoutParams as LinearLayout.LayoutParams).marginStart = (6 * density).toInt()
                }
                val btnRemove = buildCompactChipButton("×", "#FEE2E2", "#DC2626") {
                    editableItems.removeAt(index)
                    renderEditableItemsList()
                }.apply {
                    (layoutParams as LinearLayout.LayoutParams).marginStart = (5 * density).toInt()
                }

                controlsRow.addView(btnMinus)
                controlsRow.addView(tvQty)
                controlsRow.addView(btnPlus)
                controlsRow.addView(btnSwap)
                controlsRow.addView(btnRemove)
                itemWrapper.addView(controlsRow)

                binding.layoutOrderedItemsContainer.addView(itemWrapper)

                if (index < editableItems.lastIndex) {
                    val divider = View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            (1 * density).toInt()
                        )
                        setBackgroundColor(
                            ContextCompat.getColor(this@OrderDetailActivity, R.color.divider_color)
                        )
                    }
                    binding.layoutOrderedItemsContainer.addView(divider)
                }
            }
        }

        val newItemsSubtotal = editableItems.sumOf { it.lineTotal }
        val newOrderTotal = newItemsSubtotal + inferredShippingFee
        val shippingPart = if (inferredShippingFee > 0.0) {
            " + ${OrderAnalyticsCalculator.formatTaka(inferredShippingFee)} ship"
        } else {
            ""
        }
        binding.tvEditedItemsTotalPreview.text =
            "Items: ${OrderAnalyticsCalculator.formatTaka(newItemsSubtotal)}$shippingPart = Total: ${OrderAnalyticsCalculator.formatTaka(newOrderTotal)}"
    }

    private fun buildCompactChipButton(
        label: String,
        bgHex: String,
        textHex: String,
        onClick: () -> Unit
    ): TextView {
        val density = resources.displayMetrics.density
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_rounded_badge)
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor(bgHex))
            setTextColor(Color.parseColor(textHex))
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding((9 * density).toInt(), (4 * density).toInt(), (9 * density).toInt(), (4 * density).toInt())
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
        }
    }

    private fun showEditUnitPriceDialog(itemIndex: Int) {
        val draft = editableItems.getOrNull(itemIndex) ?: return
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            val initial = if (draft.unitPrice % 1.0 == 0.0) {
                draft.unitPrice.roundToLong().toString()
            } else {
                draft.unitPrice.toString()
            }
            setText(initial)
            setSelection(text.length)
            hint = "Enter unit price (TK)"
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }

        AlertDialog.Builder(this)
            .setTitle("Adjust Price: ${draft.name}")
            .setMessage("Set custom unit price for this customer on Order #${currentOrder.id}:")
            .setView(container)
            .setPositiveButton("Apply") { _, _ ->
                val entered = input.text?.toString()?.trim()?.toDoubleOrNull()
                if (entered == null || entered < 0.0) {
                    Toast.makeText(this, "Enter a valid price.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                draft.unitPrice = entered
                renderEditableItemsList()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    /**
     * Populates editable fields (customer_name, phone, address, total, note)
     * and the status Spinner from available_statuses.
     */
    private fun populateEditFieldsAndStatusSpinner() {
        binding.etCustomerName.setText(currentOrder.safeCustomerName)
        binding.etPhone.setText(currentOrder.safePhone)
        binding.etAddress.setText(currentOrder.safeAddress)
        binding.etTotal.setText(currentOrder.safeTotal)
        binding.etNote.setText(currentOrder.safeNote)

        val statusesMap = extractStatusesFromIntent()
        statusKeys.clear()
        statusLabels.clear()

        for ((key, label) in statusesMap) {
            statusKeys.add(key.trim())
            statusLabels.add(label.trim())
        }

        // Ensure current order's status is present in the Spinner even if custom
        val currentStatusKey = currentOrder.safeStatus
        if (currentStatusKey.isNotEmpty() &&
            statusKeys.none { it.equals(currentStatusKey, ignoreCase = true) }
        ) {
            statusKeys.add(currentStatusKey)
            statusLabels.add(
                currentStatusKey.replace('-', ' ').replaceFirstChar {
                    if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
                }
            )
        }

        val spinnerAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            statusLabels
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerStatus.adapter = spinnerAdapter

        val selectedIndex = statusKeys.indexOfFirst {
            it.equals(currentStatusKey, ignoreCase = true)
        }
        if (selectedIndex >= 0) {
            binding.spinnerStatus.setSelection(selectedIndex)
        }
    }

    /**
     * Toggles between the "Send to Steadfast Courier" button and the green Steadfast booked card.
     */
    private fun updateSteadfastSectionUi(consignmentId: String, trackingCode: String) {
        val cleanConsignment = consignmentId.trim()
        val cleanTracking = trackingCode.trim()

        if (cleanConsignment.isNotEmpty()) {
            binding.cardSteadfastAction.visibility = View.GONE
            binding.cardSteadfastBooked.visibility = View.VISIBLE
            binding.tvConsignmentId.text = "Consignment ID: #$cleanConsignment"
            binding.tvTrackingCode.text = if (cleanTracking.isNotEmpty()) {
                "Tracking Code: $cleanTracking"
            } else {
                "Tracking Code: N/A"
            }
        } else {
            binding.cardSteadfastAction.visibility = View.VISIBLE
            binding.cardSteadfastBooked.visibility = View.GONE
        }
    }

    private fun setupActionListeners() {
        // 0. Order Item Editing (Add / Swap / Remove / Custom Price / Qty)
        binding.btnToggleEditItems.setOnClickListener {
            if (isEditingItems) {
                exitItemsEditMode()
            } else {
                enterItemsEditMode()
            }
        }

        binding.btnCancelEditItems.setOnClickListener {
            exitItemsEditMode()
        }

        binding.btnAddProductToOrder.setOnClickListener {
            openProductPicker(replaceIndex = null)
        }

        binding.btnSaveOrderItems.setOnClickListener {
            saveOrderItemsChanges()
        }

        // 1. Call Customer
        binding.btnCallCustomer.setOnClickListener {
            val phone = binding.etPhone.text?.toString().orEmpty().trim()
            if (phone.isBlank()) {
                Toast.makeText(this, "Customer phone number is empty.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone"))
            startActivity(dialIntent)
        }

        // 2. WhatsApp Customer with pre-filled Bengali order confirmation message
        binding.btnWhatsAppCustomer.setOnClickListener {
            openWhatsAppWithBengaliConfirmation()
        }

        // 3. Copy Order Info to Clipboard
        binding.btnCopyInfo.setOnClickListener {
            copyOrderSummaryToClipboard()
        }

        // 4. Save Changes (POST /wp-json/order-app/v1/order-update)
        binding.btnSaveChanges.setOnClickListener {
            saveOrderChanges()
        }

        // 5. 1-Click Send to Steadfast Courier (POST /wp-json/order-app/v1/send-steadfast)
        binding.btnSendSteadfast.setOnClickListener {
            sendOrderToSteadfast()
        }

        // 6. Copy Steadfast Consignment & Tracking Code
        binding.btnCopySteadfast.setOnClickListener {
            val textToCopy = "${binding.tvConsignmentId.text}\n${binding.tvTrackingCode.text}"
            copyToClipboard("Steadfast Courier Info", textToCopy)
            Toast.makeText(this, "Steadfast tracking info copied!", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openProductPicker(replaceIndex: Int?) {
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

        if (replaceIndex != null) {
            val oldName = editableItems.getOrNull(replaceIndex)?.name ?: "Product"
            tvTitle.text = "Replace Product"
            tvSubtitle.text = "Select replacement for: $oldName"
        } else {
            tvTitle.text = "Add Product to Order #${currentOrder.id}"
            tvSubtitle.text = "Search and tap a product from your store"
        }

        val actionChipText = if (replaceIndex != null) "Select" else "+ Add"
        val adapter = StoreProductAdapter(actionChipText) { product ->
            if (replaceIndex != null && replaceIndex in editableItems.indices) {
                val oldQty = editableItems[replaceIndex].qty
                editableItems[replaceIndex] = EditableItemDraft(
                    productId = product.id,
                    variationId = product.variationId,
                    name = product.safeName.ifEmpty { "Product #${product.id}" },
                    qty = oldQty,
                    unitPrice = product.effectiveUnitPrice
                )
            } else {
                val existingIdx = editableItems.indexOfFirst {
                    it.productId == product.id &&
                        it.variationId == product.variationId &&
                        product.id > 0
                }
                if (existingIdx >= 0) {
                    editableItems[existingIdx].qty += 1
                } else {
                    editableItems.add(
                        EditableItemDraft(
                            productId = product.id,
                            variationId = product.variationId,
                            name = product.safeName.ifEmpty { "Product #${product.id}" },
                            qty = 1,
                            unitPrice = product.effectiveUnitPrice
                        )
                    )
                }
            }
            renderEditableItemsList()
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
                    val apiService = ApiClient.getService(
                        this@OrderDetailActivity,
                        currentOrder.safeSiteUrl
                    )
                    val response = withContext(Dispatchers.IO) {
                        apiService.getProducts(search = query, perPage = 50)
                    }
                    if (response.isSuccessful) {
                        val body = response.body()
                        if (body != null && body.success) {
                            val list = body.products.orEmpty()
                            if (query.isEmpty()) {
                                cachedPickerProducts = list
                            }
                            adapter.submitList(list)
                            if (list.isEmpty()) {
                                tvStatus.text = "No matching products found."
                                tvStatus.visibility = View.VISIBLE
                            }
                        } else {
                            tvStatus.text = body?.message ?: "Could not load products."
                            tvStatus.visibility = View.VISIBLE
                        }
                    } else if (response.code() == 404) {
                        tvStatus.text =
                            "Store plugin update needed: /wp-json/order-app/v1/products endpoint not found (HTTP 404)."
                        tvStatus.visibility = View.VISIBLE
                    } else {
                        tvStatus.text = "HTTP ${response.code()}: Could not load store products."
                        tvStatus.visibility = View.VISIBLE
                    }
                } catch (e: Exception) {
                    tvStatus.text = "Error loading products: ${e.localizedMessage ?: "Network error"}"
                    tvStatus.visibility = View.VISIBLE
                } finally {
                    layoutLoading.visibility = View.GONE
                }
            }
        }

        btnClose.setOnClickListener {
            dialog.dismiss()
        }

        etSearch.doAfterTextChanged { editable ->
            val q = editable?.toString().orEmpty().trim()
            searchJob?.cancel()
            searchJob = lifecycleScope.launch {
                delay(300L)
                loadProducts(q)
            }
        }

        if (cachedPickerProducts.isNotEmpty()) {
            adapter.submitList(cachedPickerProducts)
        }
        loadProducts("")
        dialog.show()
    }

    private fun saveOrderItemsChanges() {
        if (editableItems.isEmpty()) {
            Toast.makeText(
                this,
                "Please keep at least 1 product in the order.",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        setSavingItemsState(true)

        val payloadItems = editableItems.map { draft ->
            val unitStr = formatCleanDecimal(draft.unitPrice)
            val totalStr = formatCleanDecimal(draft.lineTotal)
            EditableOrderItemPayload(
                productId = draft.productId,
                variationId = draft.variationId,
                name = draft.name,
                qty = draft.qty.coerceAtLeast(1),
                unitPrice = unitStr,
                total = totalStr
            )
        }

        val request = OrderItemsUpdateRequest(
            orderId = currentOrder.id,
            items = payloadItems
        )

        lifecycleScope.launch {
            try {
                val apiService = ApiClient.getService(
                    this@OrderDetailActivity,
                    currentOrder.safeSiteUrl
                )
                val response = withContext(Dispatchers.IO) {
                    apiService.updateOrderItems(request)
                }

                if (response.isSuccessful) {
                    val body = response.body()
                    if (body != null && body.success) {
                        val updatedItems = body.items?.takeIf { it.isNotEmpty() }
                            ?: editableItems.map { draft ->
                                OrderItem(
                                    name = draft.name,
                                    qty = draft.qty,
                                    total = formatCleanDecimal(draft.lineTotal),
                                    productId = draft.productId,
                                    variationId = draft.variationId,
                                    unitPrice = formatCleanDecimal(draft.unitPrice)
                                )
                            }
                        val fallbackTotal = formatCleanDecimal(
                            editableItems.sumOf { it.lineTotal } + inferredShippingFee
                        )
                        val updatedTotal = body.total?.takeIf { it.isNotBlank() } ?: fallbackTotal

                        currentOrder = currentOrder.copy(
                            items = updatedItems,
                            total = updatedTotal
                        )
                        binding.etTotal.setText(updatedTotal)
                        isEditingItems = false
                        populateOrderedItems(updatedItems)

                        Toast.makeText(
                            this@OrderDetailActivity,
                            body.message?.takeIf { it.isNotBlank() } ?: "Order items & price updated!",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(
                            this@OrderDetailActivity,
                            body?.message ?: "Failed to update order items.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } else if (response.code() == 404) {
                    Toast.makeText(
                        this@OrderDetailActivity,
                        "Plugin update needed: /order-items-update endpoint not found (HTTP 404).",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    Toast.makeText(
                        this@OrderDetailActivity,
                        "HTTP ${response.code()}: Could not update order items.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                Toast.makeText(
                    this@OrderDetailActivity,
                    "Error updating items: ${e.localizedMessage ?: "Network failure"}",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                setSavingItemsState(false)
            }
        }
    }

    private fun setSavingItemsState(isSaving: Boolean) {
        binding.layoutSavingItems.visibility = if (isSaving) View.VISIBLE else View.GONE
        binding.btnSaveOrderItems.isEnabled = !isSaving
        binding.btnCancelEditItems.isEnabled = !isSaving
        binding.btnAddProductToOrder.isEnabled = !isSaving
    }

    private fun formatCleanDecimal(value: Double): String {
        val rounded = (value * 100.0).roundToLong() / 100.0
        return if (rounded % 1.0 == 0.0) {
            rounded.roundToLong().toString()
        } else {
            rounded.toString()
        }
    }

    /**
     * Formats Bangladeshi phone numbers to international format (8801XXXXXXXXX)
     * and opens WhatsApp with a polite, pre-filled Bengali order confirmation message.
     */
    private fun openWhatsAppWithBengaliConfirmation() {
        val rawPhone = binding.etPhone.text?.toString().orEmpty().trim()
        if (rawPhone.isBlank()) {
            Toast.makeText(this, "Customer phone number is empty.", Toast.LENGTH_SHORT).show()
            return
        }

        val digitsOnly = rawPhone.filter { it.isDigit() }
        val formattedPhone = when {
            digitsOnly.startsWith("880") -> digitsOnly
            digitsOnly.startsWith("0") -> "88$digitsOnly"
            digitsOnly.length == 10 && digitsOnly.startsWith("1") -> "880$digitsOnly"
            else -> digitsOnly
        }

        val customerName = binding.etCustomerName.text?.toString().orEmpty().trim()
            .ifEmpty { "গ্রাহক" }
        val address = binding.etAddress.text?.toString().orEmpty().trim()
            .ifEmpty { "উল্লেখ নেই" }
        val total = binding.etTotal.text?.toString().orEmpty().trim()
            .ifEmpty { currentOrder.safeTotal }
        val shopName = currentOrder.safeSiteName.ifBlank {
            prefsManager.siteName.ifBlank { getString(R.string.app_name) }
        }

        val itemsText = currentOrder.safeItems.joinToString(", ") {
            "${it.safeName} (${it.qty}টি)"
        }.ifEmpty { "অর্ডারকৃত পণ্য" }

        val bengaliMessage = buildString {
            append("আসসালামু আলাইকুম $customerName,\n")
            append("$shopName থেকে আপনার অর্ডার #${currentOrder.id} কনফার্ম করার জন্য মেসেজ দেওয়া হয়েছে।\n\n")
            append("🛍️ পণ্য: $itemsText\n")
            append("💰 মোট বিল: $total টাকা\n")
            append("📍 ঠিকানা: $address\n\n")
            append("আপনার অর্ডারটি কি কনফার্ম করব? অনুগ্রহ করে জানাবেন। ধন্যবাদ!")
        }

        try {
            val encodedMsg = URLEncoder.encode(bengaliMessage, "UTF-8")
            val whatsappUri = Uri.parse("https://wa.me/$formattedPhone?text=$encodedMsg")
            val intent = Intent(Intent.ACTION_VIEW, whatsappUri)
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Could not open WhatsApp: ${e.localizedMessage}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun copyOrderSummaryToClipboard() {
        val name = binding.etCustomerName.text?.toString().orEmpty().trim()
        val phone = binding.etPhone.text?.toString().orEmpty().trim()
        val address = binding.etAddress.text?.toString().orEmpty().trim()
        val total = binding.etTotal.text?.toString().orEmpty().trim()
        val note = binding.etNote.text?.toString().orEmpty().trim()
        val itemsSummary = currentOrder.safeItems.joinToString(", ") { "${it.safeName} x${it.qty}" }
        val shopName = currentOrder.safeSiteName.ifBlank { prefsManager.siteName }

        val summary = buildString {
            if (shopName.isNotEmpty()) append("Store: $shopName\n")
            append("Order #${currentOrder.id}\n")
            append("Name: $name\n")
            append("Phone: $phone\n")
            append("Address: $address\n")
            append("Total: $total TK\n")
            if (itemsSummary.isNotEmpty()) append("Items: $itemsSummary\n")
            if (note.isNotEmpty()) append("Note: $note")
        }.trim()

        copyToClipboard("Order #${currentOrder.id}", summary)
        Toast.makeText(this, "Order info copied to clipboard!", Toast.LENGTH_SHORT).show()
    }

    private fun copyToClipboard(label: String, text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    /**
     * Calls POST {site_url}/wp-json/order-app/v1/order-update on the specific website that owns this order.
     */
    private fun saveOrderChanges() {
        val updatedName = binding.etCustomerName.text?.toString().orEmpty().trim()
        val updatedPhone = binding.etPhone.text?.toString().orEmpty().trim()
        val updatedAddress = binding.etAddress.text?.toString().orEmpty().trim()
        val updatedTotal = binding.etTotal.text?.toString().orEmpty().trim()
        val updatedNote = binding.etNote.text?.toString().orEmpty().trim()

        val selectedPos = binding.spinnerStatus.selectedItemPosition
        val selectedStatusKey = statusKeys.getOrElse(selectedPos) {
            currentOrder.safeStatus.ifEmpty { "processing" }
        }

        if (updatedName.isBlank() || updatedPhone.isBlank() || updatedTotal.isBlank()) {
            Toast.makeText(
                this,
                "Customer name, phone, and total amount are required.",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        setSavingOrderState(true)

        val requestBody = OrderUpdateRequest(
            orderId = currentOrder.id,
            customerName = updatedName,
            phone = updatedPhone,
            address = updatedAddress,
            total = updatedTotal,
            note = updatedNote,
            status = selectedStatusKey
        )

        lifecycleScope.launch {
            try {
                val apiService = ApiClient.getService(
                    this@OrderDetailActivity,
                    currentOrder.safeSiteUrl
                )
                val response = withContext(Dispatchers.IO) {
                    apiService.updateOrder(requestBody)
                }

                if (response.isSuccessful) {
                    val body = response.body()
                    if (body != null && body.success) {
                        currentOrder = currentOrder.copy(
                            customerName = updatedName,
                            phone = updatedPhone,
                            address = updatedAddress,
                            total = updatedTotal,
                            note = updatedNote,
                            status = selectedStatusKey
                        )
                        val msg = body.message?.takeIf { it.isNotBlank() }
                            ?: "Order updated successfully"
                        Toast.makeText(this@OrderDetailActivity, msg, Toast.LENGTH_SHORT).show()
                    } else {
                        val errMsg = body?.message?.takeIf { it.isNotBlank() }
                            ?: "Failed to update order."
                        Toast.makeText(this@OrderDetailActivity, errMsg, Toast.LENGTH_LONG).show()
                    }
                } else {
                    Toast.makeText(
                        this@OrderDetailActivity,
                        "HTTP ${response.code()}: Could not update order.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                Toast.makeText(
                    this@OrderDetailActivity,
                    "Error updating order: ${e.localizedMessage ?: "Network failure"}",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                setSavingOrderState(false)
            }
        }
    }

    /**
     * Calls POST {site_url}/wp-json/order-app/v1/send-steadfast on the specific website that owns this order.
     */
    private fun sendOrderToSteadfast() {
        setSendingSteadfastState(true)

        val requestBody = SendSteadfastRequest(orderId = currentOrder.id)

        lifecycleScope.launch {
            try {
                val apiService = ApiClient.getService(
                    this@OrderDetailActivity,
                    currentOrder.safeSiteUrl
                )
                val response = withContext(Dispatchers.IO) {
                    apiService.sendToSteadfast(requestBody)
                }

                if (response.isSuccessful) {
                    val body = response.body()
                    val consignmentId = body?.consignmentId?.trim().orEmpty()
                    val trackingCode = body?.trackingCode?.trim().orEmpty()

                    if (body != null && body.success && consignmentId.isNotEmpty()) {
                        currentOrder = currentOrder.copy(
                            consignmentId = consignmentId,
                            trackingCode = trackingCode
                        )
                        updateSteadfastSectionUi(
                            consignmentId = consignmentId,
                            trackingCode = trackingCode
                        )
                        val successMsg = body.message?.takeIf { it.isNotBlank() }
                            ?: "Steadfast Booking Successful!"
                        Toast.makeText(this@OrderDetailActivity, successMsg, Toast.LENGTH_LONG).show()
                    } else {
                        val errMsg = body?.message?.takeIf { it.isNotBlank() }
                            ?: "Steadfast booking failed. Please check your Steadfast API credentials in WordPress."
                        Toast.makeText(this@OrderDetailActivity, errMsg, Toast.LENGTH_LONG).show()
                    }
                } else {
                    Toast.makeText(
                        this@OrderDetailActivity,
                        "HTTP ${response.code()}: Steadfast request failed.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                Toast.makeText(
                    this@OrderDetailActivity,
                    "Error booking Steadfast: ${e.localizedMessage ?: "Network failure"}",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                setSendingSteadfastState(false)
            }
        }
    }

    private fun setSavingOrderState(isSaving: Boolean) {
        binding.layoutSavingOrder.visibility = if (isSaving) View.VISIBLE else View.GONE
        binding.btnSaveChanges.isEnabled = !isSaving
        binding.etCustomerName.isEnabled = !isSaving
        binding.etPhone.isEnabled = !isSaving
        binding.etAddress.isEnabled = !isSaving
        binding.etTotal.isEnabled = !isSaving
        binding.etNote.isEnabled = !isSaving
        binding.spinnerStatus.isEnabled = !isSaving
    }

    private fun setSendingSteadfastState(isSending: Boolean) {
        binding.layoutSendingSteadfast.visibility = if (isSending) View.VISIBLE else View.GONE
        binding.btnSendSteadfast.isEnabled = !isSending
    }
}
