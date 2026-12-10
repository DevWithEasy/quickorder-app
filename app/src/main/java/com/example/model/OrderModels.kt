package com.example.model

import com.google.gson.annotations.SerializedName
import java.io.Serializable
import java.util.Locale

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
    val availableStatuses: Map<String, String> = emptyMap(),
    @SerializedName("steadfast_configured")
    val steadfastConfigured: Boolean = true,
    @SerializedName("pathao_configured")
    val pathaoConfigured: Boolean = true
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
    @SerializedName("push_status")
    val pushStatus: String? = null,
    @SerializedName("push_limit_message")
    val pushLimitMessage: String? = null,
    @SerializedName("steadfast_configured")
    val steadfastConfigured: Boolean? = null,
    @SerializedName("pathao_configured")
    val pathaoConfigured: Boolean? = null,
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
    @SerializedName("courier_name")
    val courierName: String? = "",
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
    val safeCourierName: String
        get() {
            val raw = courierName.orEmpty().trim().lowercase(Locale.ROOT)
            if (raw.isNotEmpty()) return raw
            return if (safeConsignmentId.isNotEmpty()) "steadfast" else ""
        }
    val safeItems: List<OrderItem> get() = items.orEmpty()
    val safeSiteUrl: String get() = siteUrl.orEmpty().trim()
    val safeSiteName: String get() = siteName.orEmpty().trim()
    val hasCourierBooking: Boolean get() = safeConsignmentId.isNotEmpty()
    val isPathaoBooked: Boolean get() = hasCourierBooking && safeCourierName == "pathao"
    val isSteadfastBooked: Boolean get() = hasCourierBooking && safeCourierName != "pathao"
    val hasSteadfastBooking: Boolean get() = isSteadfastBooked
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
    @SerializedName("courier_name")
    val courierName: String? = "steadfast",
    @SerializedName("consignment_id")
    val consignmentId: String? = null,
    @SerializedName("tracking_code")
    val trackingCode: String? = null,
    @SerializedName("message")
    val message: String? = null
)

/**
 * Pathao Merchant Store item returned by GET /wp-json/order-app/v1/pathao-cities
 */
data class PathaoStore(
    @SerializedName("store_id")
    val storeId: Int = 0,
    @SerializedName("store_name")
    val storeName: String? = "",
    @SerializedName("store_address")
    val storeAddress: String? = "",
    @SerializedName("is_default_store")
    val isDefaultStore: Boolean = false
) : Serializable {
    val safeName: String get() = storeName.orEmpty().trim().ifEmpty { "Store #$storeId" }
}

data class PathaoCity(
    @SerializedName("city_id")
    val cityId: Int = 0,
    @SerializedName("city_name")
    val cityName: String? = ""
) : Serializable {
    val safeName: String get() = cityName.orEmpty().trim()
}

data class PathaoZone(
    @SerializedName("zone_id")
    val zoneId: Int = 0,
    @SerializedName("zone_name")
    val zoneName: String? = ""
) : Serializable {
    val safeName: String get() = zoneName.orEmpty().trim()
}

data class PathaoArea(
    @SerializedName("area_id")
    val areaId: Int = 0,
    @SerializedName("area_name")
    val areaName: String? = "",
    @SerializedName("home_delivery_available")
    val homeDeliveryAvailable: Boolean = true,
    @SerializedName("pickup_available")
    val pickupAvailable: Boolean = false
) : Serializable {
    val safeName: String get() = areaName.orEmpty().trim()
}

data class PathaoCitiesResponse(
    @SerializedName("success")
    val success: Boolean = false,
    @SerializedName("default_store_id")
    val defaultStoreId: Int = 0,
    @SerializedName("stores")
    val stores: List<PathaoStore>? = emptyList(),
    @SerializedName("cities")
    val cities: List<PathaoCity>? = emptyList(),
    @SerializedName("message")
    val message: String? = null
)

data class PathaoZonesResponse(
    @SerializedName("success")
    val success: Boolean = false,
    @SerializedName("zones")
    val zones: List<PathaoZone>? = emptyList(),
    @SerializedName("message")
    val message: String? = null
)

data class PathaoAreasResponse(
    @SerializedName("success")
    val success: Boolean = false,
    @SerializedName("areas")
    val areas: List<PathaoArea>? = emptyList(),
    @SerializedName("message")
    val message: String? = null
)

data class SendPathaoRequest(
    @SerializedName("order_id")
    val orderId: Int,
    @SerializedName("city_id")
    val cityId: Int,
    @SerializedName("zone_id")
    val zoneId: Int,
    @SerializedName("area_id")
    val areaId: Int = 0,
    @SerializedName("store_id")
    val storeId: Int = 0,
    @SerializedName("item_weight")
    val itemWeight: Double = 0.5,
    @SerializedName("delivery_type")
    val deliveryType: Int = 48,
    @SerializedName("item_type")
    val itemType: Int = 2,
    @SerializedName("amount_to_collect")
    val amountToCollect: Double? = null,
    @SerializedName("special_instruction")
    val specialInstruction: String = ""
)

data class SendPathaoResponse(
    @SerializedName("success")
    val success: Boolean = false,
    @SerializedName("courier_name")
    val courierName: String? = "pathao",
    @SerializedName("consignment_id")
    val consignmentId: String? = null,
    @SerializedName("tracking_code")
    val trackingCode: String? = null,
    @SerializedName("delivery_fee")
    val deliveryFee: Double? = null,
    @SerializedName("order_status")
    val orderStatus: String? = null,
    @SerializedName("message")
    val message: String? = null
)

/**
 * Request body for POST {site_url}/wp-json/order-app/v1/register-push-token
 */
data class PushTokenRegisterRequest(
    @SerializedName("fcm_token")
    val fcmToken: String,
    @SerializedName("device_id")
    val deviceId: String,
    @SerializedName("device_name")
    val deviceName: String = "",
    @SerializedName("app_version")
    val appVersion: String = "1.0"
)

/**
 * Request body for POST {site_url}/wp-json/order-app/v1/unregister-push-token
 */
data class PushTokenUnregisterRequest(
    @SerializedName("fcm_token")
    val fcmToken: String = "",
    @SerializedName("device_id")
    val deviceId: String
)

/**
 * Generic response from push token registration endpoints
 */
data class PushTokenResponse(
    @SerializedName("success")
    val success: Boolean = false,
    @SerializedName("registered_count")
    val registeredCount: Int = 0,
    @SerializedName("message")
    val message: String? = null
)

/**
 * WooCommerce Product Category returned by GET /categories or embedded in StoreProduct
 */
data class ProductCategory(
    @SerializedName("id")
    val id: Int = 0,
    @SerializedName("name")
    val name: String? = "",
    @SerializedName("slug")
    val slug: String? = "",
    @SerializedName("parent")
    val parent: Int = 0,
    @SerializedName("count")
    val count: Int = 0
) : Serializable {
    val safeName: String get() = name.orEmpty().trim()
    val safeSlug: String get() = slug.orEmpty().trim()
}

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
    val image: String? = null,
    @SerializedName("category_ids")
    val categoryIds: List<Int>? = emptyList(),
    @SerializedName("categories")
    val categories: List<ProductCategory>? = emptyList()
) : Serializable {
    val safeName: String get() = name.orEmpty().trim()
    val safeSku: String get() = sku.orEmpty().trim()
    val safePrice: String get() = price.orEmpty().trim().ifEmpty { "0" }
    val safeRegularPrice: String get() = regularPrice.orEmpty().trim()
    val safeSalePrice: String get() = salePrice.orEmpty().trim()
    val safeStockStatus: String get() = stockStatus.orEmpty().trim().ifEmpty { "instock" }
    val safeCategories: List<ProductCategory> get() = categories.orEmpty()
    val resolvedCategoryIds: List<Int>
        get() {
            val direct = categoryIds.orEmpty().filter { it > 0 }
            if (direct.isNotEmpty()) return direct
            return safeCategories.map { it.id }.filter { it > 0 }
        }
    val categorySummary: String
        get() = safeCategories.map { it.safeName }.filter { it.isNotEmpty() }.joinToString(", ")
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
    @SerializedName("categories")
    val categories: List<ProductCategory>? = emptyList(),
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

/**
 * Response from GET {site_url}/wp-json/order-app/v1/categories
 */
data class CategoriesResponse(
    @SerializedName("success")
    val success: Boolean = false,
    @SerializedName("categories")
    val categories: List<ProductCategory>? = emptyList(),
    @SerializedName("message")
    val message: String? = null
)

/**
 * Request body for POST {site_url}/wp-json/order-app/v1/category-create
 */
data class CategoryCreateRequest(
    @SerializedName("name")
    val name: String,
    @SerializedName("parent")
    val parent: Int = 0
)

/**
 * Request body for POST {site_url}/wp-json/order-app/v1/category-update
 */
data class CategoryUpdateRequest(
    @SerializedName("category_id")
    val categoryId: Int,
    @SerializedName("name")
    val name: String,
    @SerializedName("parent")
    val parent: Int = 0
)

/**
 * Response from category create/update endpoints
 */
data class CategoryMutationResponse(
    @SerializedName("success")
    val success: Boolean = false,
    @SerializedName("category")
    val category: ProductCategory? = null,
    @SerializedName("message")
    val message: String? = null
)

/**
 * Request body for POST {site_url}/wp-json/order-app/v1/order-create
 */
data class CreateOrderRequest(
    @SerializedName("customer_name")
    val customerName: String,
    @SerializedName("phone")
    val phone: String,
    @SerializedName("address")
    val address: String,
    @SerializedName("note")
    val note: String = "",
    @SerializedName("status")
    val status: String = "processing",
    @SerializedName("shipping_fee")
    val shippingFee: Double = 0.0,
    @SerializedName("discount")
    val discount: Double = 0.0,
    @SerializedName("payment_method_title")
    val paymentMethodTitle: String = "Cash on delivery",
    @SerializedName("items")
    val items: List<EditableOrderItemPayload>
)

/**
 * Response from POST {site_url}/wp-json/order-app/v1/order-create
 */
data class CreateOrderResponse(
    @SerializedName("success")
    val success: Boolean = false,
    @SerializedName("order")
    val order: Order? = null,
    @SerializedName("order_id")
    val orderId: Int = 0,
    @SerializedName("message")
    val message: String? = null
)
