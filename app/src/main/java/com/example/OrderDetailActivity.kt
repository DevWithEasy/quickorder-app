package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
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
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.ImageViewCompat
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
import com.example.model.PathaoArea
import com.example.model.PathaoCity
import com.example.model.PathaoStore
import com.example.model.PathaoZone
import com.example.model.SendPathaoRequest
import com.example.model.SendSteadfastRequest
import com.example.model.StoreProduct
import com.example.network.ApiClient
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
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
    private var isSteadfastConfiguredForSite: Boolean = true
    private var isPathaoConfiguredForSite: Boolean = true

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
        updateCourierSectionUi(
            consignmentId = currentOrder.safeConsignmentId,
            trackingCode = currentOrder.safeTrackingCode,
            courierName = currentOrder.safeCourierName
        )
        setupActionListeners()
    }

    override fun onResume() {
        super.onResume()
        refreshCourierConfigFlagsFromPrefs()
        if (currentOrder.safeConsignmentId.isEmpty()) {
            refreshCourierConfigLive()
        }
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
     * Toggles between the courier dispatch buttons (Steadfast & Pathao) and the booked card.
     */
    private fun updateCourierSectionUi(
        consignmentId: String,
        trackingCode: String,
        courierName: String
    ) {
        val cleanConsignment = consignmentId.trim()
        val cleanTracking = trackingCode.trim()
        val isPathao = courierName.trim().equals("pathao", ignoreCase = true)

        if (cleanConsignment.isNotEmpty()) {
            binding.cardSteadfastAction.visibility = View.GONE
            binding.cardSteadfastBooked.visibility = View.VISIBLE

            val accentColor = ContextCompat.getColor(
                this,
                if (isPathao) R.color.pathao_red else R.color.steadfast_green
            )
            val bgColor = ContextCompat.getColor(
                this,
                if (isPathao) R.color.pathao_red_bg else R.color.steadfast_green_bg
            )
            val borderColor = ContextCompat.getColor(
                this,
                if (isPathao) R.color.pathao_red_border else R.color.steadfast_green_border
            )

            binding.cardSteadfastBooked.setCardBackgroundColor(bgColor)
            binding.cardSteadfastBooked.strokeColor = borderColor
            ImageViewCompat.setImageTintList(
                binding.ivBookedCourierIcon,
                ColorStateList.valueOf(accentColor)
            )
            binding.tvBookedCourierTitle.text = getString(
                if (isPathao) R.string.pathao_booked_title else R.string.steadfast_booked_title
            )
            binding.tvBookedCourierTitle.setTextColor(accentColor)
            binding.btnCopySteadfast.setTextColor(accentColor)
            binding.btnCopySteadfast.iconTint = ColorStateList.valueOf(accentColor)
            binding.btnCopySteadfast.strokeColor = ColorStateList.valueOf(accentColor)

            binding.tvConsignmentId.text = "Consignment ID: #$cleanConsignment"
            binding.tvTrackingCode.text = if (cleanTracking.isNotEmpty()) {
                "Tracking Code: $cleanTracking"
            } else {
                "Tracking Code: N/A"
            }
        } else {
            binding.cardSteadfastAction.visibility = View.VISIBLE
            binding.cardSteadfastBooked.visibility = View.GONE
            refreshCourierConfigFlagsFromPrefs()
        }
    }

    private fun refreshCourierConfigFlagsFromPrefs() {
        val site = prefsManager.getSiteByUrl(currentOrder.safeSiteUrl)
        isSteadfastConfiguredForSite = site?.steadfastConfigured ?: true
        isPathaoConfiguredForSite = site?.pathaoConfigured ?: true

        val white = ContextCompat.getColor(this, R.color.white)
        val disabledBg = Color.parseColor("#CBD5E1")
        val disabledText = Color.parseColor("#475569")

        if (isSteadfastConfiguredForSite) {
            val activeBg = ContextCompat.getColor(this, R.color.steadfast_green)
            binding.btnSendSteadfast.backgroundTintList = ColorStateList.valueOf(activeBg)
            binding.btnSendSteadfast.setTextColor(white)
            binding.btnSendSteadfast.iconTint = ColorStateList.valueOf(white)
            binding.btnSendSteadfast.text = getString(R.string.btn_send_steadfast)
            binding.btnSendSteadfast.isEnabled = true
            binding.btnSendSteadfast.alpha = 1f
        } else {
            binding.btnSendSteadfast.backgroundTintList = ColorStateList.valueOf(disabledBg)
            binding.btnSendSteadfast.setTextColor(disabledText)
            binding.btnSendSteadfast.iconTint = ColorStateList.valueOf(disabledText)
            binding.btnSendSteadfast.text = getString(R.string.btn_steadfast_not_configured)
            binding.btnSendSteadfast.isEnabled = false
            binding.btnSendSteadfast.alpha = 0.78f
        }

        if (isPathaoConfiguredForSite) {
            val activeBg = ContextCompat.getColor(this, R.color.pathao_red)
            binding.btnSendPathao.backgroundTintList = ColorStateList.valueOf(activeBg)
            binding.btnSendPathao.setTextColor(white)
            binding.btnSendPathao.iconTint = ColorStateList.valueOf(white)
            binding.btnSendPathao.text = getString(R.string.btn_send_pathao)
            binding.btnSendPathao.isEnabled = true
            binding.btnSendPathao.alpha = 1f
        } else {
            binding.btnSendPathao.backgroundTintList = ColorStateList.valueOf(disabledBg)
            binding.btnSendPathao.setTextColor(disabledText)
            binding.btnSendPathao.iconTint = ColorStateList.valueOf(disabledText)
            binding.btnSendPathao.text = getString(R.string.btn_pathao_not_configured)
            binding.btnSendPathao.isEnabled = false
            binding.btnSendPathao.alpha = 0.78f
        }

        binding.tvCourierConfigHint.visibility =
            if (!isSteadfastConfiguredForSite || !isPathaoConfiguredForSite) View.VISIBLE else View.GONE
    }

    private fun refreshCourierConfigLive() {
        val siteUrl = currentOrder.safeSiteUrl
        if (siteUrl.isBlank()) return
        lifecycleScope.launch {
            try {
                val apiService = ApiClient.getService(this@OrderDetailActivity, siteUrl)
                val response = withContext(Dispatchers.IO) { apiService.getOrders() }
                if (response.isSuccessful) {
                    val body = response.body()
                    if (body != null && body.success) {
                        prefsManager.updateSiteMetadata(
                            siteUrl = siteUrl,
                            shopName = body.siteName,
                            latestOrderId = body.latestOrderId,
                            statuses = body.availableStatuses,
                            steadfastConfigured = body.steadfastConfigured,
                            pathaoConfigured = body.pathaoConfigured
                        )
                        if (!isFinishing && !isDestroyed) {
                            refreshCourierConfigFlagsFromPrefs()
                        }
                    }
                }
            } catch (_: Exception) {
            }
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

        // 5B. Send via Pathao Courier (Bottom Sheet with City, Zone, Area & Store)
        binding.btnSendPathao.setOnClickListener {
            openSendPathaoSheet()
        }

        // 6. Copy Courier Consignment & Tracking Code
        binding.btnCopySteadfast.setOnClickListener {
            val courierLabel = if (currentOrder.isPathaoBooked) "Pathao Courier" else "Steadfast Courier"
            val textToCopy = "${binding.tvConsignmentId.text}\n${binding.tvTrackingCode.text}"
            copyToClipboard("$courierLabel Info", textToCopy)
            Toast.makeText(this, "$courierLabel tracking info copied!", Toast.LENGTH_SHORT).show()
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

        val selectedStatusLabel = try {
            val spinnerPos = binding.spinnerStatus.selectedItemPosition
            if (spinnerPos in statusLabels.indices) {
                statusLabels[spinnerPos]
            } else {
                currentOrder.safeStatus.replace('-', ' ').replaceFirstChar {
                    if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
                }
            }
        } catch (_: Exception) {
            currentOrder.safeStatus
        }

        val bengaliMessage = buildString {
            append("আসসালামু আলাইকুম $customerName,\n")
            append("$shopName থেকে আপনার অর্ডার #${currentOrder.id}-এর আপডেট:\n\n")
            append("📌 স্ট্যাটাস: $selectedStatusLabel\n")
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
                            trackingCode = trackingCode,
                            courierName = body.courierName?.ifBlank { "steadfast" } ?: "steadfast"
                        )
                        updateCourierSectionUi(
                            consignmentId = consignmentId,
                            trackingCode = trackingCode,
                            courierName = currentOrder.safeCourierName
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

    /**
     * Opens the Pathao Courier BottomSheetDialog to pick City, Zone, optional Area, Weight, COD, and book.
     */
    private fun openSendPathaoSheet() {
        val sheetDialog = BottomSheetDialog(this)
        val sheetView = layoutInflater.inflate(R.layout.dialog_send_pathao, null)
        sheetDialog.setContentView(sheetView)

        val tvRecipientSummary = sheetView.findViewById<TextView>(R.id.tvPathaoRecipientSummary)
        val btnClose = sheetView.findViewById<ImageButton>(R.id.btnClosePathaoSheet)
        val layoutLoading = sheetView.findViewById<View>(R.id.layoutPathaoLoading)
        val tvLoadingLabel = sheetView.findViewById<TextView>(R.id.tvPathaoLoadingLabel)
        val tvError = sheetView.findViewById<TextView>(R.id.tvPathaoError)

        val layoutStoreContainer = sheetView.findViewById<View>(R.id.layoutPathaoStoreContainer)
        val btnSelectStore = sheetView.findViewById<View>(R.id.btnSelectPathaoStore)
        val tvSelectedStore = sheetView.findViewById<TextView>(R.id.tvSelectedPathaoStore)

        val btnSelectCity = sheetView.findViewById<View>(R.id.btnSelectPathaoCity)
        val tvSelectedCity = sheetView.findViewById<TextView>(R.id.tvSelectedPathaoCity)

        val btnSelectZone = sheetView.findViewById<View>(R.id.btnSelectPathaoZone)
        val tvSelectedZone = sheetView.findViewById<TextView>(R.id.tvSelectedPathaoZone)

        val btnSelectArea = sheetView.findViewById<View>(R.id.btnSelectPathaoArea)
        val tvSelectedArea = sheetView.findViewById<TextView>(R.id.tvSelectedPathaoArea)

        val etWeight = sheetView.findViewById<EditText>(R.id.etPathaoWeight)
        val etCodAmount = sheetView.findViewById<EditText>(R.id.etPathaoCodAmount)
        val btnNormalDelivery = sheetView.findViewById<MaterialButton>(R.id.btnPathaoNormalDelivery)
        val btnOnDemandDelivery = sheetView.findViewById<MaterialButton>(R.id.btnPathaoOnDemandDelivery)
        val etNote = sheetView.findViewById<EditText>(R.id.etPathaoNote)
        val btnConfirm = sheetView.findViewById<MaterialButton>(R.id.btnConfirmSendPathao)

        val customerName = binding.etCustomerName.text?.toString().orEmpty().trim()
            .ifEmpty { currentOrder.safeCustomerName }
        val phone = binding.etPhone.text?.toString().orEmpty().trim()
            .ifEmpty { currentOrder.safePhone }
        val address = binding.etAddress.text?.toString().orEmpty().trim()
            .ifEmpty { currentOrder.safeAddress }
        val totalText = binding.etTotal.text?.toString().orEmpty().trim()
            .ifEmpty { currentOrder.safeTotal }
        val noteText = binding.etNote.text?.toString().orEmpty().trim()
            .ifEmpty { currentOrder.safeNote }

        tvRecipientSummary.text = listOf(customerName, phone, address)
            .filter { it.isNotBlank() }
            .joinToString(" • ")

        val parsedCod = OrderAnalyticsCalculator.parseOrderAmount(totalText)
        etCodAmount.setText(formatCleanDecimal(parsedCod))
        etNote.setText(noteText)

        var storesList: List<PathaoStore> = emptyList()
        var citiesList: List<PathaoCity> = emptyList()
        var zonesList: List<PathaoZone> = emptyList()
        var areasList: List<PathaoArea> = emptyList()

        var selectedStore: PathaoStore? = null
        var selectedCity: PathaoCity? = null
        var selectedZone: PathaoZone? = null
        var selectedArea: PathaoArea? = null
        var selectedDeliveryType = 48
        var isSubmitting = false

        fun updateDeliveryTypeButtons() {
            val activeBg = ContextCompat.getColor(this, R.color.pathao_red_bg)
            val activeStroke = ContextCompat.getColor(this, R.color.pathao_red)
            val activeText = ContextCompat.getColor(this, R.color.pathao_red_dark)
            val inactiveBg = Color.TRANSPARENT
            val inactiveStroke = ContextCompat.getColor(this, R.color.divider_color)
            val inactiveText = ContextCompat.getColor(this, R.color.text_secondary)

            if (selectedDeliveryType == 48) {
                btnNormalDelivery.setBackgroundColor(activeBg)
                btnNormalDelivery.strokeColor = ColorStateList.valueOf(activeStroke)
                btnNormalDelivery.setTextColor(activeText)
                btnOnDemandDelivery.setBackgroundColor(inactiveBg)
                btnOnDemandDelivery.strokeColor = ColorStateList.valueOf(inactiveStroke)
                btnOnDemandDelivery.setTextColor(inactiveText)
            } else {
                btnOnDemandDelivery.setBackgroundColor(activeBg)
                btnOnDemandDelivery.strokeColor = ColorStateList.valueOf(activeStroke)
                btnOnDemandDelivery.setTextColor(activeText)
                btnNormalDelivery.setBackgroundColor(inactiveBg)
                btnNormalDelivery.strokeColor = ColorStateList.valueOf(inactiveStroke)
                btnNormalDelivery.setTextColor(inactiveText)
            }
        }

        updateDeliveryTypeButtons()
        btnNormalDelivery.setOnClickListener {
            selectedDeliveryType = 48
            updateDeliveryTypeButtons()
        }
        btnOnDemandDelivery.setOnClickListener {
            selectedDeliveryType = 12
            updateDeliveryTypeButtons()
        }

        fun setSheetLoading(loading: Boolean, message: String = "") {
            layoutLoading.visibility = if (loading) View.VISIBLE else View.GONE
            if (message.isNotEmpty()) tvLoadingLabel.text = message
            btnConfirm.isEnabled = !loading && !isSubmitting && selectedCity != null && selectedZone != null
        }

        fun showSheetError(msg: String?) {
            if (msg.isNullOrBlank()) {
                tvError.visibility = View.GONE
            } else {
                tvError.text = msg
                tvError.visibility = View.VISIBLE
            }
        }

        fun updateLocationLabels() {
            if (selectedStore != null) {
                tvSelectedStore.text = selectedStore?.safeName
            }
            if (selectedCity != null) {
                tvSelectedCity.text = selectedCity?.safeName
                tvSelectedCity.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            } else {
                tvSelectedCity.text = "Select City (Tap to search)"
                tvSelectedCity.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            }

            if (selectedZone != null) {
                tvSelectedZone.text = selectedZone?.safeName
                tvSelectedZone.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            } else {
                tvSelectedZone.text = if (selectedCity != null) "Select Zone (Tap to search)" else "Select City first"
                tvSelectedZone.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            }

            if (selectedArea != null) {
                tvSelectedArea.text = selectedArea?.safeName
                tvSelectedArea.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            } else {
                tvSelectedArea.text = if (selectedZone != null) "Optional — tap to select area" else "Optional — select zone first"
                tvSelectedArea.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            }

            btnConfirm.isEnabled = !isSubmitting && selectedCity != null && selectedZone != null
        }

        fun loadAreasForZone(zoneId: Int) {
            selectedArea = null
            areasList = emptyList()
            updateLocationLabels()
            setSheetLoading(true, "Loading Pathao areas…")
            lifecycleScope.launch {
                try {
                    val apiService = ApiClient.getService(this@OrderDetailActivity, currentOrder.safeSiteUrl)
                    val resp = withContext(Dispatchers.IO) { apiService.getPathaoAreas(zoneId) }
                    if (resp.isSuccessful && resp.body()?.success == true) {
                        areasList = resp.body()?.areas.orEmpty()
                        val addrLower = address.lowercase(Locale.ROOT)
                        val matchedArea = areasList
                            .filter { it.safeName.length >= 3 }
                            .sortedByDescending { it.safeName.length }
                            .firstOrNull { addrLower.contains(it.safeName.lowercase(Locale.ROOT)) }
                        if (matchedArea != null) {
                            selectedArea = matchedArea
                        }
                    }
                } catch (_: Exception) {
                    // Area is optional; ignore transient fetch failure
                } finally {
                    setSheetLoading(false)
                    updateLocationLabels()
                }
            }
        }

        fun loadZonesForCity(cityId: Int) {
            selectedZone = null
            selectedArea = null
            zonesList = emptyList()
            areasList = emptyList()
            updateLocationLabels()
            showSheetError(null)
            setSheetLoading(true, "Loading Pathao zones…")
            lifecycleScope.launch {
                try {
                    val apiService = ApiClient.getService(this@OrderDetailActivity, currentOrder.safeSiteUrl)
                    val resp = withContext(Dispatchers.IO) { apiService.getPathaoZones(cityId) }
                    if (resp.isSuccessful && resp.body()?.success == true) {
                        zonesList = resp.body()?.zones.orEmpty()
                        val addrLower = address.lowercase(Locale.ROOT)
                        val matchedZone = zonesList
                            .filter { it.safeName.length >= 3 }
                            .sortedByDescending { it.safeName.length }
                            .firstOrNull { addrLower.contains(it.safeName.lowercase(Locale.ROOT)) }
                        if (matchedZone != null) {
                            selectedZone = matchedZone
                            updateLocationLabels()
                            loadAreasForZone(matchedZone.zoneId)
                            return@launch
                        }
                    } else {
                        showSheetError(resp.body()?.message ?: "Could not load zones for this city.")
                    }
                } catch (e: Exception) {
                    showSheetError("Error loading zones: ${e.localizedMessage ?: "Network error"}")
                } finally {
                    setSheetLoading(false)
                    updateLocationLabels()
                }
            }
        }

        fun loadInitialPathaoData() {
            showSheetError(null)
            setSheetLoading(true, getString(R.string.pathao_loading_locations))
            lifecycleScope.launch {
                try {
                    val apiService = ApiClient.getService(this@OrderDetailActivity, currentOrder.safeSiteUrl)
                    val resp = withContext(Dispatchers.IO) { apiService.getPathaoCities() }
                    if (resp.isSuccessful) {
                        val body = resp.body()
                        if (body != null && body.success) {
                            storesList = body.stores.orEmpty()
                            citiesList = body.cities.orEmpty()

                            if (storesList.isNotEmpty()) {
                                layoutStoreContainer.visibility = View.VISIBLE
                                selectedStore = storesList.firstOrNull {
                                    it.storeId == body.defaultStoreId || it.isDefaultStore
                                } ?: storesList.first()
                            } else {
                                layoutStoreContainer.visibility = View.GONE
                            }

                            val addrLower = address.lowercase(Locale.ROOT)
                            val matchedCity = citiesList
                                .filter { it.safeName.length >= 3 }
                                .sortedByDescending { it.safeName.length }
                                .firstOrNull { addrLower.contains(it.safeName.lowercase(Locale.ROOT)) }
                            if (matchedCity != null) {
                                selectedCity = matchedCity
                                updateLocationLabels()
                                loadZonesForCity(matchedCity.cityId)
                                return@launch
                            }
                        } else {
                            showSheetError(
                                body?.message
                                    ?: "Could not load Pathao cities. Check Pathao API credentials in WordPress."
                            )
                        }
                    } else if (resp.code() == 404) {
                        showSheetError("WordPress plugin update needed: /order-app/v1/pathao-cities not found (404).")
                    } else {
                        showSheetError("HTTP ${resp.code()}: Could not fetch Pathao cities.")
                    }
                } catch (e: Exception) {
                    showSheetError("Error loading Pathao data: ${e.localizedMessage ?: "Network error"}")
                } finally {
                    setSheetLoading(false)
                    updateLocationLabels()
                }
            }
        }

        btnSelectStore.setOnClickListener {
            if (storesList.isEmpty()) return@setOnClickListener
            showSearchableOptionDialog(
                title = "Select Pickup Store",
                items = storesList,
                labelProvider = { store ->
                    if (store.storeAddress.isNullOrBlank()) store.safeName
                    else "${store.safeName} (${store.storeAddress})"
                },
                onSelected = { chosen ->
                    selectedStore = chosen
                    updateLocationLabels()
                }
            )
        }

        btnSelectCity.setOnClickListener {
            if (citiesList.isEmpty()) {
                loadInitialPathaoData()
                return@setOnClickListener
            }
            showSearchableOptionDialog(
                title = "Select Pathao City",
                items = citiesList,
                labelProvider = { it.safeName },
                onSelected = { chosen ->
                    if (selectedCity?.cityId != chosen.cityId) {
                        selectedCity = chosen
                        loadZonesForCity(chosen.cityId)
                    }
                }
            )
        }

        btnSelectZone.setOnClickListener {
            val city = selectedCity
            if (city == null) {
                Toast.makeText(this, "Please select a City first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (zonesList.isEmpty()) {
                loadZonesForCity(city.cityId)
                return@setOnClickListener
            }
            showSearchableOptionDialog(
                title = "Select Zone in ${city.safeName}",
                items = zonesList,
                labelProvider = { it.safeName },
                onSelected = { chosen ->
                    if (selectedZone?.zoneId != chosen.zoneId) {
                        selectedZone = chosen
                        loadAreasForZone(chosen.zoneId)
                    }
                }
            )
        }

        btnSelectArea.setOnClickListener {
            val zone = selectedZone
            if (zone == null) {
                Toast.makeText(this, "Please select a Zone first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (areasList.isEmpty()) {
                Toast.makeText(this, "No sub-areas listed for ${zone.safeName}. You can book without Area.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            showSearchableOptionDialog(
                title = "Select Area in ${zone.safeName}",
                items = areasList,
                labelProvider = { it.safeName },
                allowClearLabel = "Skip / Any Area",
                onClear = {
                    selectedArea = null
                    updateLocationLabels()
                },
                onSelected = { chosen ->
                    selectedArea = chosen
                    updateLocationLabels()
                }
            )
        }

        btnClose.setOnClickListener {
            if (!isSubmitting) sheetDialog.dismiss()
        }

        btnConfirm.setOnClickListener {
            val city = selectedCity
            val zone = selectedZone
            if (city == null || zone == null) {
                Toast.makeText(this, "Please select both City and Zone.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val weight = etWeight.text?.toString()?.trim()?.toDoubleOrNull()?.coerceAtLeast(0.1) ?: 0.5
            val codAmount = etCodAmount.text?.toString()?.trim()?.toDoubleOrNull()?.coerceAtLeast(0.0)
            val specialInstruction = etNote.text?.toString().orEmpty().trim()

            isSubmitting = true
            btnConfirm.text = "Booking Pathao…"
            showSheetError(null)
            setSheetLoading(true, "Creating Pathao parcel…")

            lifecycleScope.launch {
                try {
                    val apiService = ApiClient.getService(this@OrderDetailActivity, currentOrder.safeSiteUrl)
                    val request = SendPathaoRequest(
                        orderId = currentOrder.id,
                        cityId = city.cityId,
                        zoneId = zone.zoneId,
                        areaId = selectedArea?.areaId ?: 0,
                        storeId = selectedStore?.storeId ?: 0,
                        itemWeight = weight,
                        deliveryType = selectedDeliveryType,
                        itemType = 2,
                        amountToCollect = codAmount,
                        specialInstruction = specialInstruction
                    )
                    val response = withContext(Dispatchers.IO) { apiService.sendToPathao(request) }
                    if (response.isSuccessful) {
                        val body = response.body()
                        val consignmentId = body?.consignmentId?.trim().orEmpty()
                        val trackingCode = body?.trackingCode?.trim().orEmpty().ifEmpty { consignmentId }
                        if (body != null && body.success && consignmentId.isNotEmpty()) {
                            currentOrder = currentOrder.copy(
                                consignmentId = consignmentId,
                                trackingCode = trackingCode,
                                courierName = body.courierName?.ifBlank { "pathao" } ?: "pathao"
                            )
                            updateCourierSectionUi(
                                consignmentId = consignmentId,
                                trackingCode = trackingCode,
                                courierName = "pathao"
                            )
                            val feePart = body.deliveryFee?.let {
                                " • Fee: ${OrderAnalyticsCalculator.formatTaka(it)}"
                            }.orEmpty()
                            val msg = (body.message?.takeIf { it.isNotBlank() } ?: "Pathao Booking Successful!") + feePart
                            Toast.makeText(this@OrderDetailActivity, msg, Toast.LENGTH_LONG).show()
                            sheetDialog.dismiss()
                        } else {
                            showSheetError(
                                body?.message?.takeIf { it.isNotBlank() }
                                    ?: "Pathao booking failed. Please verify address & Pathao credentials."
                            )
                        }
                    } else {
                        showSheetError("HTTP ${response.code()}: Pathao booking request failed.")
                    }
                } catch (e: Exception) {
                    showSheetError("Error booking Pathao: ${e.localizedMessage ?: "Network failure"}")
                } finally {
                    isSubmitting = false
                    btnConfirm.text = getString(R.string.pathao_confirm_book)
                    setSheetLoading(false)
                }
            }
        }

        updateLocationLabels()
        sheetDialog.show()
        loadInitialPathaoData()
    }

    private fun <T> showSearchableOptionDialog(
        title: String,
        items: List<T>,
        labelProvider: (T) -> String,
        allowClearLabel: String? = null,
        onClear: (() -> Unit)? = null,
        onSelected: (T) -> Unit
    ) {
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (8 * density).toInt(), pad, 0)
        }

        val etSearch = EditText(this).apply {
            hint = "Search…"
            setSingleLine(true)
            setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
            setBackgroundResource(R.drawable.bg_search_box)
        }
        container.addView(etSearch)

        val listView = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (320 * density).toInt()
            ).apply {
                topMargin = (8 * density).toInt()
            }
        }
        container.addView(listView)

        val filtered = mutableListOf<T>()
        filtered.addAll(items)
        val displayLabels = mutableListOf<String>()

        fun rebuildLabels(query: String) {
            filtered.clear()
            displayLabels.clear()
            if (allowClearLabel != null && query.isBlank()) {
                displayLabels.add(allowClearLabel)
            }
            val q = query.trim().lowercase(Locale.ROOT)
            items.forEach { item ->
                val label = labelProvider(item)
                if (q.isEmpty() || label.lowercase(Locale.ROOT).contains(q)) {
                    filtered.add(item)
                    displayLabels.add(label)
                }
            }
        }

        rebuildLabels("")
        val listAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, displayLabels)
        listView.adapter = listAdapter

        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(container)
            .setNegativeButton(R.string.action_cancel, null)
            .create()

        var showingClearRow = allowClearLabel != null
        etSearch.doAfterTextChanged { editable ->
            val q = editable?.toString().orEmpty()
            showingClearRow = allowClearLabel != null && q.isBlank()
            rebuildLabels(q)
            listAdapter.notifyDataSetChanged()
        }

        listView.setOnItemClickListener { _, _, position, _ ->
            if (showingClearRow && position == 0) {
                onClear?.invoke()
                dialog.dismiss()
                return@setOnItemClickListener
            }
            val itemIndex = if (showingClearRow) position - 1 else position
            val chosen = filtered.getOrNull(itemIndex)
            if (chosen != null) {
                onSelected(chosen)
                dialog.dismiss()
            }
        }

        dialog.show()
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
        binding.btnSendSteadfast.isEnabled = !isSending && isSteadfastConfiguredForSite
        binding.btnSendPathao.isEnabled = !isSending && isPathaoConfiguredForSite
    }
}
