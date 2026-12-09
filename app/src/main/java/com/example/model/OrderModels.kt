package com.example.model

import com.google.gson.annotations.SerializedName
import java.io.Serializable

/**
 * Payload parsed from the WordPress plugin connection QR code:
 * {"url":"https://example.com","key":"sk_..."}
 */
data class QrConnectionPayload(
    @SerializedName("url")
    val url: String? = null,
    @SerializedName("key")
    val key: String? = null
)

/**
 * Represents a connected WordPress WooCommerce website in a multi-store setup.
 */
data class ConnectedSite(
    @SerializedName("site_url")
    val siteUrl: String = "",
    @SerializedName("secret_key")
    val secretKey: String = "",
    @SerializedName("site_name")
    val siteName: String = "",
    @SerializedName("last_seen_order_id")
    val lastSeenOrderId: Int = 0,
    @SerializedName("available_statuses")
    val availableStatuses: Map<String, String> = emptyMap()
) : Serializable {
    val displayName: String
        get() = siteName.trim().ifEmpty {
            siteUrl.removePrefix("https://").removePrefix("http://").trimEnd('/')
        }
}

/**
 * Response from GET {site_url}/wp-json/order-app/v1/orders
 */
data class OrdersResponse(
    @SerializedName("success")
    val success: Boolean = false,
    @SerializedName("site_name")
    val siteName: String? = "",
    @SerializedName("latest_order_id")
    val latestOrderId: Int = 0,
    @SerializedName("available_statuses")
    val availableStatuses: Map<String, String>? = emptyMap(),
    @SerializedName("orders")
    val orders: List<Order>? = emptyList(),
    @SerializedName("message")
    val message: String? = null
)

/**
 * Single WooCommerce order object returned inside OrdersResponse.orders.
 * Includes transient/multi-site metadata (siteUrl & siteName) so the app knows
 * which website each order belongs to when viewing "All Websites" or editing/booking Steadfast.
 */
data class Order(
    @SerializedName("id")
    val id: Int = 0,
    @SerializedName("status")
    val status: String? = "",
    @SerializedName("total")
    val total: String? = "0",
    @SerializedName("date")
    val date: String? = "",
    @SerializedName("customer_name")
    val customerName: String? = "",
    @SerializedName("phone")
    val phone: String? = "",
    @SerializedName("address")
    val address: String? = "",
    @SerializedName("note")
    val note: String? = "",
    @SerializedName("consignment_id")
    val consignmentId: String? = "",
    @SerializedName("tracking_code")
    val trackingCode: String? = "",
    @SerializedName("items")
    val items: List<OrderItem>? = emptyList(),
    @SerializedName("shipping_total")
    val shippingTotal: String? = "0",
    @SerializedName("site_url")
    val siteUrl: String? = "",
    @SerializedName("site_name")
    val siteName: String? = ""
) : Serializable {
    val safeStatus: String get() = status.orEmpty().trim()
    val safeTotal: String get() = total.orEmpty().trim().ifEmpty { "0" }
    val safeDate: String get() = date.orEmpty().trim()
    val safeCustomerName: String get() = customerName.orEmpty().trim()
    val safePhone: String get() = phone.orEmpty().trim()
    val safeAddress: String get() = address.orEmpty().trim()
    val safeNote: String get() = note.orEmpty().trim()
    val safeConsignmentId: String get() = consignmentId.orEmpty().trim()
    val safeTrackingCode: String get() = trackingCode.orEmpty().trim()
    val safeItems: List<OrderItem> get() = items.orEmpty()
    val safeSiteUrl: String get() = siteUrl.orEmpty().trim()
    val safeSiteName: String get() = siteName.orEmpty().trim()
    val hasSteadfastBooking: Boolean get() = safeConsignmentId.isNotEmpty()
}

/**
 * Single line item inside an Order
 */
data class OrderItem(
    @SerializedName("name")
    val name: String? = "",
    @SerializedName("qty")
    val qty: Int = 1,
    @SerializedName("total")
    val total: String? = "0",
    @SerializedName("product_id")
    val productId: Int = 0,
    @SerializedName("variation_id")
    val variationId: Int = 0,
    @SerializedName("unit_price")
    val unitPrice: String? = null
) : Serializable {
    val safeName: String get() = name.orEmpty().trim()
    val safeTotal: String get() = total.orEmpty().trim().ifEmpty { "0" }
    val safeUnitPrice: Double
        get() {
            val direct = unitPrice?.replace(",", "")?.trim()?.toDoubleOrNull()
            if (direct != null && direct > 0.0) return direct
            val totalNum = safeTotal.replace(",", "").trim().toDoubleOrNull() ?: 0.0
            val count = qty.coerceAtLeast(1)
            return if (totalNum > 0.0) totalNum / count else 0.0
        }
}

/**
 * Request body for POST {site_url}/wp-json/order-app/v1/order-update
 */
data class OrderUpdateRequest(
    @SerializedName("order_id")
    val orderId: Int,
    @SerializedName("customer_name")
    val customerName: String,
    @SerializedName("phone")
    val phone: String,
    @SerializedName("address")
    val address: String,
    @SerializedName("total")
    val total: String,
    @SerializedName("note")
    val note: String,
    @SerializedName("status")
    val status: String
)

/**
 * Response from POST {site_url}/wp-json/order-app/v1/order-update
 */
data class OrderUpdateResponse(
    @SerializedName("success")
    val success: Boolean = false,
    @SerializedName("message")
    val message: String? = null
)

/**
 * Request body for POST {site_url}/wp-json/order-app/v1/send-steadfast
 */
data class SendSteadfastRequest(
    @SerializedName("order_id")
    val orderId: Int
)

/**
 * Response from POST {site_url}/wp-json/order-app/v1/send-steadfast
 */
data class SendSteadfastResponse(
    @SerializedName("success")
    val success: Boolean = false,
    @SerializedName("consignment_id")
    val consignmentId: String? = null,
    @SerializedName("tracking_code")
    val trackingCode: String? = null,
    @SerializedName("message")
    val message: String? = null
)

/**
 * Product returned by GET {site_url}/wp-json/order-app/v1/products
 */
data class StoreProduct(
    @SerializedName("id")
    val id: Int = 0,
    @SerializedName("variation_id")
    val variationId: Int = 0,
    @SerializedName("name")
    val name: String? = "",
    @SerializedName("sku")
    val sku: String? = "",
    @SerializedName("price")
    val price: String? = "0",
    @SerializedName("regular_price")
    val regularPrice: String? = "",
    @SerializedName("sale_price")
    val salePrice: String? = "",
    @SerializedName("stock_status")
    val stockStatus: String? = "instock",
    @SerializedName("image")
    val image: String? = null
) : Serializable {
    val safeName: String get() = name.orEmpty().trim()
    val safeSku: String get() = sku.orEmpty().trim()
    val safePrice: String get() = price.orEmpty().trim().ifEmpty { "0" }
    val safeRegularPrice: String get() = regularPrice.orEmpty().trim()
    val safeSalePrice: String get() = salePrice.orEmpty().trim()
    val safeStockStatus: String get() = stockStatus.orEmpty().trim().ifEmpty { "instock" }
    val effectiveUnitPrice: Double
        get() = safeSalePrice.replace(",", "").toDoubleOrNull()?.takeIf { it > 0.0 }
            ?: safePrice.replace(",", "").toDoubleOrNull()
            ?: safeRegularPrice.replace(",", "").toDoubleOrNull()
            ?: 0.0
}

/**
 * Response from GET {site_url}/wp-json/order-app/v1/products
 */
data class ProductsResponse(
    @SerializedName("success")
    val success: Boolean = false,
    @SerializedName("products")
    val products: List<StoreProduct>? = emptyList(),
    @SerializedName("message")
    val message: String? = null
)

/**
 * Editable line item payload for POST {site_url}/wp-json/order-app/v1/order-items-update
 */
data class EditableOrderItemPayload(
    @SerializedName("product_id")
    val productId: Int,
    @SerializedName("variation_id")
    val variationId: Int = 0,
    @SerializedName("name")
    val name: String,
    @SerializedName("qty")
    val qty: Int,
    @SerializedName("unit_price")
    val unitPrice: String,
    @SerializedName("total")
    val total: String
)

/**
 * Request body for POST {site_url}/wp-json/order-app/v1/order-items-update
 */
data class OrderItemsUpdateRequest(
    @SerializedName("order_id")
    val orderId: Int,
    @SerializedName("items")
    val items: List<EditableOrderItemPayload>
)

/**
 * Response from POST {site_url}/wp-json/order-app/v1/order-items-update
 */
data class OrderItemsUpdateResponse(
    @SerializedName("success")
    val success: Boolean = false,
    @SerializedName("total")
    val total: String? = null,
    @SerializedName("items")
    val items: List<OrderItem>? = null,
    @SerializedName("message")
    val message: String? = null
)

/**
 * Request body for POST {site_url}/wp-json/order-app/v1/product-price-update
 */
data class ProductPriceUpdateRequest(
    @SerializedName("product_id")
    val productId: Int,
    @SerializedName("variation_id")
    val variationId: Int = 0,
    @SerializedName("regular_price")
    val regularPrice: String,
    @SerializedName("sale_price")
    val salePrice: String
)

/**
 * Response from POST {site_url}/wp-json/order-app/v1/product-price-update
 */
data class ProductPriceUpdateResponse(
    @SerializedName("success")
    val success: Boolean = false,
    @SerializedName("product")
    val product: StoreProduct? = null,
    @SerializedName("message")
    val message: String? = null
)
