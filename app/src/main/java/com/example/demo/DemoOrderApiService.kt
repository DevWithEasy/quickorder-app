package com.example.demo

import com.example.data.PrefsManager
import com.example.model.CategoriesResponse
import com.example.model.CategoryCreateRequest
import com.example.model.CategoryMutationResponse
import com.example.model.CategoryUpdateRequest
import com.example.model.CreateOrderRequest
import com.example.model.CreateOrderResponse
import com.example.model.Order
import com.example.model.OrderItem
import com.example.model.OrderItemsUpdateRequest
import com.example.model.OrderItemsUpdateResponse
import com.example.model.OrderUpdateRequest
import com.example.model.OrderUpdateResponse
import com.example.model.OrdersResponse
import com.example.model.PathaoArea
import com.example.model.PathaoAreasResponse
import com.example.model.PathaoCitiesResponse
import com.example.model.PathaoCity
import com.example.model.PathaoStore
import com.example.model.PathaoZone
import com.example.model.PathaoZonesResponse
import com.example.model.ProductCategory
import com.example.model.ProductPriceUpdateRequest
import com.example.model.ProductPriceUpdateResponse
import com.example.model.ProductsResponse
import com.example.model.PushTokenRegisterRequest
import com.example.model.PushTokenResponse
import com.example.model.PushTokenUnregisterRequest
import com.example.model.SendPathaoRequest
import com.example.model.SendPathaoResponse
import com.example.model.SendSteadfastRequest
import com.example.model.SendSteadfastResponse
import com.example.model.StoreProduct
import com.example.network.OrderApiService
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okio.Buffer
import retrofit2.Response
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

/**
 * TEMPORARY DEMO DATA SERVICE (For UI Testing Without a Live WordPress Store)
 *
 * TODO: DEMO_MODE_REMOVE_BEFORE_RELEASE
 * Delete this package, remove the check in ApiClient.createService(),
 * and remove the demo button in LoginActivity/activity_login.xml before final production build.
 */
class DemoOrderApiService(
    private val normalizedSiteUrl: String
) : OrderApiService {

    private val gson = Gson()

    private val isTechStore: Boolean
        get() = normalizedSiteUrl.contains("techhub", ignoreCase = true)

    private fun storeOrders() = if (isTechStore) techOrders else fashionOrders
    private fun storeProducts() = if (isTechStore) techProducts else fashionProducts
    private fun storeCategories() = if (isTechStore) techCategories else fashionCategories

    override suspend fun getOrders(): Response<OrdersResponse> {
        ensureSeeded()
        val orders = storeOrders()
        val siteName = if (isTechStore) DEMO_SITE_TECH_NAME else DEMO_SITE_FASHION_NAME
        val latestId = orders.maxOfOrNull { it.id } ?: 0
        return Response.success(
            OrdersResponse(
                success = true,
                siteName = siteName,
                latestOrderId = latestId,
                availableStatuses = demoStatuses,
                orders = orders.map { it.copy() },
                pushStatus = "ok",
                steadfastConfigured = true,
                pathaoConfigured = true
            )
        )
    }

    override suspend fun createOrder(request: CreateOrderRequest): Response<CreateOrderResponse> {
        ensureSeeded()
        val list = storeOrders()
        val siteName = if (isTechStore) DEMO_SITE_TECH_NAME else DEMO_SITE_FASHION_NAME
        val nextId = (list.maxOfOrNull { it.id } ?: 4108) + 1
        val itemsSubtotal = request.items.sumOf { it.total.toDoubleOrNull() ?: 0.0 }
        val grandTotal = (itemsSubtotal + request.shippingFee - request.discount).coerceAtLeast(0.0)
        val formattedTotal = grandTotal.roundToInt().toString()
        val orderItems = request.items.map {
            OrderItem(
                name = it.name,
                qty = it.qty,
                total = it.total,
                productId = it.productId,
                variationId = it.variationId,
                unitPrice = it.unitPrice
            )
        }
        val created = Order(
            id = nextId,
            status = request.status.ifBlank { "processing" },
            total = formattedTotal,
            date = relativeDate(0, 12, 0),
            customerName = request.customerName,
            phone = request.phone,
            address = request.address,
            note = request.note,
            items = orderItems,
            shippingTotal = request.shippingFee.roundToInt().toString(),
            siteUrl = normalizedSiteUrl,
            siteName = siteName
        )
        list.add(0, created)
        return Response.success(
            CreateOrderResponse(
                success = true,
                order = created,
                orderId = nextId,
                message = "Demo manual order #$nextId created!"
            )
        )
    }

    override suspend fun registerPushToken(request: PushTokenRegisterRequest): Response<PushTokenResponse> {
        return Response.success(
            PushTokenResponse(
                success = true,
                registeredCount = 1,
                message = "Demo push token registered"
            )
        )
    }

    override suspend fun unregisterPushToken(request: PushTokenUnregisterRequest): Response<PushTokenResponse> {
        return Response.success(
            PushTokenResponse(
                success = true,
                registeredCount = 0,
                message = "Demo push token unregistered"
            )
        )
    }

    override suspend fun updateOrder(request: OrderUpdateRequest): Response<OrderUpdateResponse> {
        ensureSeeded()
        val list = storeOrders()
        val idx = list.indexOfFirst { it.id == request.orderId }
        if (idx >= 0) {
            list[idx] = list[idx].copy(
                customerName = request.customerName,
                phone = request.phone,
                address = request.address,
                total = request.total,
                note = request.note,
                status = request.status
            )
        }
        return Response.success(
            OrderUpdateResponse(
                success = true,
                message = "Demo order #${request.orderId} updated"
            )
        )
    }

    override suspend fun sendToSteadfast(request: SendSteadfastRequest): Response<SendSteadfastResponse> {
        ensureSeeded()
        val list = storeOrders()
        val idx = list.indexOfFirst { it.id == request.orderId }
        val consignment = "SF-${920000 + request.orderId}"
        val tracking = "TRK${request.orderId}BDX"
        if (idx >= 0) {
            list[idx] = list[idx].copy(
                consignmentId = consignment,
                trackingCode = tracking,
                courierName = "steadfast",
                status = if (list[idx].safeStatus == "pending") "processing" else list[idx].status
            )
        }
        return Response.success(
            SendSteadfastResponse(
                success = true,
                courierName = "steadfast",
                consignmentId = consignment,
                trackingCode = tracking,
                message = "Demo parcel booked with Steadfast!"
            )
        )
    }

    override suspend fun getPathaoCities(): Response<PathaoCitiesResponse> {
        ensureSeeded()
        val stores = listOf(
            PathaoStore(
                storeId = if (isTechStore) 201 else 101,
                storeName = if (isTechStore) "TechHub Hub - Banani" else "UrbanStyle Warehouse - Mirpur",
                storeAddress = if (isTechStore) "Road 11, Banani, Dhaka" else "Section 10, Mirpur, Dhaka",
                isDefaultStore = true
            ),
            PathaoStore(
                storeId = if (isTechStore) 202 else 102,
                storeName = "Secondary Dispatch Point",
                storeAddress = "Dhanmondi 27, Dhaka",
                isDefaultStore = false
            )
        )
        return Response.success(
            PathaoCitiesResponse(
                success = true,
                defaultStoreId = stores.first().storeId,
                stores = stores,
                cities = demoPathaoCities
            )
        )
    }

    override suspend fun getPathaoZones(cityId: Int): Response<PathaoZonesResponse> {
        ensureSeeded()
        val zones = demoPathaoZonesByCity[cityId].orEmpty()
        return Response.success(
            PathaoZonesResponse(
                success = true,
                zones = zones
            )
        )
    }

    override suspend fun getPathaoAreas(zoneId: Int): Response<PathaoAreasResponse> {
        ensureSeeded()
        val areas = demoPathaoAreasByZone[zoneId].orEmpty()
        return Response.success(
            PathaoAreasResponse(
                success = true,
                areas = areas
            )
        )
    }

    override suspend fun sendToPathao(request: SendPathaoRequest): Response<SendPathaoResponse> {
        ensureSeeded()
        val list = storeOrders()
        val idx = list.indexOfFirst { it.id == request.orderId }
        val consignment = "PT-${840000 + request.orderId}"
        val fee = if (request.cityId == 1) 60.0 else 110.0
        if (idx >= 0) {
            list[idx] = list[idx].copy(
                consignmentId = consignment,
                trackingCode = consignment,
                courierName = "pathao",
                status = if (list[idx].safeStatus == "pending") "processing" else list[idx].status
            )
        }
        return Response.success(
            SendPathaoResponse(
                success = true,
                courierName = "pathao",
                consignmentId = consignment,
                trackingCode = consignment,
                deliveryFee = fee,
                orderStatus = "Pending",
                message = "Demo parcel booked with Pathao!"
            )
        )
    }

    override suspend fun getProducts(
        search: String,
        perPage: Int,
        categoryId: Int
    ): Response<ProductsResponse> {
        ensureSeeded()
        val source = storeProducts()
        val q = search.trim().lowercase(Locale.ROOT)
        val filtered = source.filter { prod ->
            val matchesQuery = q.isEmpty() ||
                prod.safeName.lowercase(Locale.ROOT).contains(q) ||
                prod.safeSku.lowercase(Locale.ROOT).contains(q)
            val matchesCategory = categoryId <= 0 || categoryId in prod.resolvedCategoryIds
            matchesQuery && matchesCategory
        }.take(perPage)

        return Response.success(
            ProductsResponse(
                success = true,
                products = filtered.map { enrichProductCategories(it) },
                categories = computeCategoriesWithCounts()
            )
        )
    }

    override suspend fun updateOrderItems(request: OrderItemsUpdateRequest): Response<OrderItemsUpdateResponse> {
        ensureSeeded()
        val list = storeOrders()
        val idx = list.indexOfFirst { it.id == request.orderId }
        val newItems = request.items.map {
            OrderItem(
                name = it.name,
                qty = it.qty,
                total = it.total,
                productId = it.productId,
                variationId = it.variationId,
                unitPrice = it.unitPrice
            )
        }
        val subtotal = request.items.sumOf { it.total.toDoubleOrNull() ?: 0.0 }
        val existingShipping = if (idx >= 0) {
            list[idx].shippingTotal?.toDoubleOrNull() ?: 0.0
        } else {
            0.0
        }
        val newTotal = (subtotal + existingShipping).roundToInt().toString()
        if (idx >= 0) {
            list[idx] = list[idx].copy(
                items = newItems,
                total = newTotal
            )
        }
        return Response.success(
            OrderItemsUpdateResponse(
                success = true,
                total = newTotal,
                items = newItems,
                message = "Demo order items updated"
            )
        )
    }

    override suspend fun updateProductPrice(request: ProductPriceUpdateRequest): Response<ProductPriceUpdateResponse> {
        ensureSeeded()
        val list = storeProducts()
        val idx = list.indexOfFirst {
            it.id == request.productId && it.variationId == request.variationId
        }
        val updated = if (idx >= 0) {
            list[idx].copy(
                regularPrice = request.regularPrice,
                salePrice = request.salePrice,
                price = request.salePrice.ifBlank { request.regularPrice }
            ).also { list[idx] = it }
        } else {
            null
        }
        return Response.success(
            ProductPriceUpdateResponse(
                success = true,
                product = updated?.let { enrichProductCategories(it) },
                message = "Demo product price updated"
            )
        )
    }

    override suspend fun updateProduct(
        productId: RequestBody,
        variationId: RequestBody,
        name: RequestBody,
        regularPrice: RequestBody,
        salePrice: RequestBody,
        sku: RequestBody,
        stockStatus: RequestBody,
        categoryIds: RequestBody,
        image: MultipartBody.Part?
    ): Response<ProductPriceUpdateResponse> {
        ensureSeeded()
        val pId = readBodyText(productId).toIntOrNull() ?: 0
        val vId = readBodyText(variationId).toIntOrNull() ?: 0
        val newName = readBodyText(name)
        val regPrice = readBodyText(regularPrice)
        val slPrice = readBodyText(salePrice)
        val newSku = readBodyText(sku)
        val newStock = readBodyText(stockStatus).ifBlank { "instock" }
        val parsedCatIds = parseCategoryIds(readBodyText(categoryIds))

        val list = storeProducts()
        val idx = list.indexOfFirst { it.id == pId && it.variationId == vId }
        val updated = if (idx >= 0) {
            val resolvedCats = storeCategories().filter { it.id in parsedCatIds }
            list[idx].copy(
                name = newName.ifBlank { list[idx].name },
                sku = newSku,
                stockStatus = newStock,
                regularPrice = regPrice,
                salePrice = slPrice,
                price = slPrice.ifBlank { regPrice },
                categoryIds = parsedCatIds,
                categories = resolvedCats
            ).also { list[idx] = it }
        } else {
            null
        }
        return Response.success(
            ProductPriceUpdateResponse(
                success = true,
                product = updated?.let { enrichProductCategories(it) },
                message = "Demo product updated"
            )
        )
    }

    override suspend fun createProduct(
        name: RequestBody,
        regularPrice: RequestBody,
        salePrice: RequestBody,
        sku: RequestBody,
        stockStatus: RequestBody,
        categoryIds: RequestBody,
        image: MultipartBody.Part?
    ): Response<ProductPriceUpdateResponse> {
        ensureSeeded()
        val pName = readBodyText(name)
        val regPrice = readBodyText(regularPrice)
        val slPrice = readBodyText(salePrice)
        val pSku = readBodyText(sku)
        val pStock = readBodyText(stockStatus).ifBlank { "instock" }
        val parsedCatIds = parseCategoryIds(readBodyText(categoryIds))

        val newId = nextDemoProductId++
        val resolvedCats = storeCategories().filter { it.id in parsedCatIds }
        val created = StoreProduct(
            id = newId,
            variationId = 0,
            name = pName,
            sku = pSku.ifBlank { "DEMO-$newId" },
            price = slPrice.ifBlank { regPrice },
            regularPrice = regPrice,
            salePrice = slPrice,
            stockStatus = pStock,
            image = null,
            categoryIds = parsedCatIds,
            categories = resolvedCats
        )
        storeProducts().add(0, created)

        return Response.success(
            ProductPriceUpdateResponse(
                success = true,
                product = enrichProductCategories(created),
                message = "Demo product added!"
            )
        )
    }

    override suspend fun getCategories(): Response<CategoriesResponse> {
        ensureSeeded()
        return Response.success(
            CategoriesResponse(
                success = true,
                categories = computeCategoriesWithCounts()
            )
        )
    }

    override suspend fun createCategory(request: CategoryCreateRequest): Response<CategoryMutationResponse> {
        ensureSeeded()
        val cleanName = request.name.trim()
        if (cleanName.isEmpty()) {
            return Response.success(CategoryMutationResponse(success = false, message = "Empty name"))
        }
        val cats = storeCategories()
        val existing = cats.firstOrNull { it.safeName.equals(cleanName, ignoreCase = true) }
        if (existing != null) {
            return Response.success(
                CategoryMutationResponse(
                    success = false,
                    message = "Category '$cleanName' already exists"
                )
            )
        }
        val created = ProductCategory(
            id = nextDemoCategoryId++,
            name = cleanName,
            slug = cleanName.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-"),
            parent = request.parent,
            count = 0
        )
        cats.add(created)
        return Response.success(
            CategoryMutationResponse(
                success = true,
                category = created,
                message = "Demo category created"
            )
        )
    }

    override suspend fun updateCategory(request: CategoryUpdateRequest): Response<CategoryMutationResponse> {
        ensureSeeded()
        val cleanName = request.name.trim()
        val cats = storeCategories()
        val idx = cats.indexOfFirst { it.id == request.categoryId }
        if (idx < 0) {
            return Response.success(
                CategoryMutationResponse(success = false, message = "Category not found")
            )
        }
        val updated = cats[idx].copy(
            name = cleanName,
            slug = cleanName.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-")
        )
        cats[idx] = updated

        // Reflect renamed category in product embedded objects
        val products = storeProducts()
        for (i in products.indices) {
            if (updated.id in products[i].resolvedCategoryIds) {
                products[i] = enrichProductCategories(products[i])
            }
        }

        return Response.success(
            CategoryMutationResponse(
                success = true,
                category = updated,
                message = "Demo category updated"
            )
        )
    }

    private fun enrichProductCategories(product: StoreProduct): StoreProduct {
        val ids = product.resolvedCategoryIds
        val cats = storeCategories().filter { it.id in ids }
        return product.copy(categoryIds = ids, categories = cats)
    }

    private fun computeCategoriesWithCounts(): List<ProductCategory> {
        val products = storeProducts()
        return storeCategories().map { cat ->
            val cnt = products.count { cat.id in it.resolvedCategoryIds }
            cat.copy(count = cnt)
        }.sortedBy { it.safeName.lowercase(Locale.ROOT) }
    }

    private fun parseCategoryIds(raw: String): List<Int> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.startsWith("[")) {
            return runCatching {
                val type = object : TypeToken<List<Int>>() {}.type
                gson.fromJson<List<Int>>(trimmed, type).orEmpty().filter { it > 0 }
            }.getOrDefault(emptyList())
        }
        return trimmed.split(",").mapNotNull { it.trim().toIntOrNull() }.filter { it > 0 }
    }

    private fun readBodyText(body: RequestBody): String {
        return runCatching {
            val buffer = Buffer()
            body.writeTo(buffer)
            buffer.readUtf8()
        }.getOrDefault("")
    }

    companion object {
        const val DEMO_SITE_FASHION_URL = "https://demo-urbanstyle.quickorder.app/"
        const val DEMO_SITE_FASHION_NAME = "UrbanStyle BD (Demo)"
        const val DEMO_SITE_FASHION_KEY = "demo_key_urbanstyle_2026"

        const val DEMO_SITE_TECH_URL = "https://demo-techhub.quickorder.app/"
        const val DEMO_SITE_TECH_NAME = "TechHub Store (Demo)"
        const val DEMO_SITE_TECH_KEY = "demo_key_techhub_2026"

        private var nextDemoProductId = 500
        private var nextDemoCategoryId = 90

        private val demoStatuses: LinkedHashMap<String, String> = linkedMapOf(
            "pending" to "Pending Payment",
            "processing" to "Processing",
            "on-hold" to "On hold",
            "completed" to "Completed",
            "cancelled" to "Cancelled"
        )

        private var seeded = false
        private val fashionOrders = mutableListOf<Order>()
        private val techOrders = mutableListOf<Order>()
        private val fashionProducts = mutableListOf<StoreProduct>()
        private val techProducts = mutableListOf<StoreProduct>()
        private val fashionCategories = mutableListOf<ProductCategory>()
        private val techCategories = mutableListOf<ProductCategory>()

        private val demoPathaoCities = listOf(
            PathaoCity(1, "Dhaka"),
            PathaoCity(2, "Chattogram"),
            PathaoCity(3, "Sylhet"),
            PathaoCity(4, "Rajshahi"),
            PathaoCity(5, "Khulna"),
            PathaoCity(6, "Cumilla"),
            PathaoCity(7, "Bogura"),
            PathaoCity(8, "Gazipur")
        )

        private val demoPathaoZonesByCity = mapOf(
            1 to listOf(
                PathaoZone(101, "Dhanmondi"),
                PathaoZone(102, "Mirpur 10"),
                PathaoZone(103, "Uttara"),
                PathaoZone(104, "Banani"),
                PathaoZone(105, "Gulshan"),
                PathaoZone(106, "Bashundhara R/A"),
                PathaoZone(107, "Mohammadpur")
            ),
            2 to listOf(
                PathaoZone(201, "Nasirabad"),
                PathaoZone(202, "GEC Circle"),
                PathaoZone(203, "Agrabad")
            ),
            3 to listOf(
                PathaoZone(301, "Zindabazar"),
                PathaoZone(302, "Amberkhana")
            ),
            4 to listOf(PathaoZone(401, "Shaheb Bazar")),
            5 to listOf(PathaoZone(501, "Sonadanga")),
            6 to listOf(PathaoZone(601, "Chawkbazar")),
            7 to listOf(PathaoZone(701, "Bogura Sadar")),
            8 to listOf(PathaoZone(801, "Tongi"))
        )

        private val demoPathaoAreasByZone = mapOf(
            101 to listOf(PathaoArea(1001, "Road 7, Dhanmondi"), PathaoArea(1002, "Satmasjid Road")),
            102 to listOf(PathaoArea(1003, "Mirpur 10 Circle"), PathaoArea(1004, "Senpara Parbata")),
            103 to listOf(PathaoArea(1005, "Uttara Sector 11"), PathaoArea(1006, "Uttara Sector 7")),
            104 to listOf(PathaoArea(1007, "Banani Road 11")),
            106 to listOf(PathaoArea(1008, "Block C, Bashundhara R/A")),
            201 to listOf(PathaoArea(2001, "Nasirabad Housing Society")),
            301 to listOf(PathaoArea(3001, "Zindabazar Point"))
        )

        fun isDemoSite(url: String, secretKey: String = ""): Boolean {
            val normalized = PrefsManager.normalizeBaseUrl(url)
            return normalized.equals(DEMO_SITE_FASHION_URL, ignoreCase = true) ||
                normalized.equals(DEMO_SITE_TECH_URL, ignoreCase = true) ||
                secretKey.startsWith("demo_key_", ignoreCase = true)
        }

        fun connectDemoStores(prefsManager: PrefsManager) {
            ensureSeeded()
            prefsManager.addOrUpdateSite(
                url = DEMO_SITE_FASHION_URL,
                key = DEMO_SITE_FASHION_KEY,
                shopName = DEMO_SITE_FASHION_NAME,
                latestOrderId = fashionOrders.maxOfOrNull { it.id } ?: 4108,
                statuses = demoStatuses
            )
            prefsManager.addOrUpdateSite(
                url = DEMO_SITE_TECH_URL,
                key = DEMO_SITE_TECH_KEY,
                shopName = DEMO_SITE_TECH_NAME,
                latestOrderId = techOrders.maxOfOrNull { it.id } ?: 2106,
                statuses = demoStatuses
            )
            prefsManager.activeSiteFilter = PrefsManager.SITE_FILTER_ALL
        }

        @Synchronized
        private fun ensureSeeded() {
            if (seeded) return
            seeded = true

            val catPerfumes = ProductCategory(11, "Perfumes", "perfumes", 0, 1)
            val catPanjabi = ProductCategory(12, "Panjabi", "panjabi", 0, 1)
            val catCasualWear = ProductCategory(13, "Casual Wear", "casual-wear", 0, 2)
            val catAccessories = ProductCategory(14, "Accessories", "accessories", 0, 1)
            fashionCategories.addAll(listOf(catPerfumes, catPanjabi, catCasualWear, catAccessories))

            val catAudio = ProductCategory(21, "Audio", "audio", 0, 1)
            val catWatches = ProductCategory(22, "Smart Watches", "smart-watches", 0, 1)
            val catPower = ProductCategory(23, "Chargers & Power", "chargers-power", 0, 2)
            techCategories.addAll(listOf(catAudio, catWatches, catPower))

            fashionProducts.addAll(
                listOf(
                    StoreProduct(101, 0, "Hugo Boss Luxury Perfume 100ml", "UB-HB100", "1450", "1750", "1450", "instock", null, listOf(11), listOf(catPerfumes)),
                    StoreProduct(102, 0, "Premium Linen Panjabi - Emerald", "UB-PJ02", "1890", "2200", "1890", "instock", null, listOf(12), listOf(catPanjabi)),
                    StoreProduct(103, 0, "Cotton Polo Shirt Combo (3 Pcs)", "UB-PL03", "1250", "1500", "1250", "instock", null, listOf(13), listOf(catCasualWear)),
                    StoreProduct(104, 0, "Genuine Leather Wallet - Brown", "UB-WL04", "690", "690", "", "instock", null, listOf(14), listOf(catAccessories)),
                    StoreProduct(105, 0, "Classic Chino Trouser - Slim Fit", "UB-CH05", "1150", "1350", "1150", "instock", null, listOf(13), listOf(catCasualWear))
                )
            )

            techProducts.addAll(
                listOf(
                    StoreProduct(201, 0, "ANC Wireless Earbuds Pro Max", "TH-EAR01", "2290", "2650", "2290", "instock", null, listOf(21), listOf(catAudio)),
                    StoreProduct(202, 0, "AMOLED Smart Watch Series 9", "TH-WCH02", "3490", "3990", "3490", "instock", null, listOf(22), listOf(catWatches)),
                    StoreProduct(203, 0, "20W Fast PD Type-C Adapter", "TH-CHG03", "590", "590", "", "instock", null, listOf(23), listOf(catPower)),
                    StoreProduct(204, 0, "MagSafe Power Bank 10000mAh", "TH-PB04", "1950", "2200", "1950", "instock", null, listOf(23), listOf(catPower))
                )
            )

            fashionOrders.addAll(
                listOf(
                    Order(
                        id = 4108,
                        status = "processing",
                        total = "1510",
                        date = relativeDate(0, 14, 20),
                        customerName = "Tanvir Hasan",
                        phone = "01712345678",
                        address = "House 14, Road 7, Dhanmondi, Dhaka",
                        note = "Deliver before 5 PM please",
                        items = listOf(OrderItem("Hugo Boss Luxury Perfume 100ml", 1, "1450", 101, 0, "1450")),
                        shippingTotal = "60",
                        siteUrl = DEMO_SITE_FASHION_URL,
                        siteName = DEMO_SITE_FASHION_NAME
                    ),
                    Order(
                        id = 4107,
                        status = "on-hold",
                        total = "1990",
                        date = relativeDate(0, 11, 5),
                        customerName = "Nusrat Jahan",
                        phone = "01819876543",
                        address = "Nasirabad Housing Society, Chattogram",
                        note = "Confirm size L by call",
                        items = listOf(OrderItem("Premium Linen Panjabi - Emerald", 1, "1890", 102, 0, "1890")),
                        shippingTotal = "100",
                        siteUrl = DEMO_SITE_FASHION_URL,
                        siteName = DEMO_SITE_FASHION_NAME
                    ),
                    Order(
                        id = 4106,
                        status = "completed",
                        total = "1310",
                        date = relativeDate(1, 16, 45),
                        customerName = "Mahmudul Karim",
                        phone = "01911223344",
                        address = "Uttara Sector 11, Dhaka",
                        consignmentId = "SF-924106",
                        trackingCode = "TRK4106BDX",
                        items = listOf(OrderItem("Cotton Polo Shirt Combo (3 Pcs)", 1, "1250", 103, 0, "1250")),
                        shippingTotal = "60",
                        siteUrl = DEMO_SITE_FASHION_URL,
                        siteName = DEMO_SITE_FASHION_NAME
                    ),
                    Order(
                        id = 4105,
                        status = "completed",
                        total = "2640",
                        date = relativeDate(2, 19, 15),
                        customerName = "Sajib Chowdhury",
                        phone = "01677889900",
                        address = "Zindabazar, Sylhet",
                        consignmentId = "PT-844105",
                        trackingCode = "PT-844105",
                        courierName = "pathao",
                        items = listOf(
                            OrderItem("Premium Linen Panjabi - Emerald", 1, "1890", 102, 0, "1890"),
                            OrderItem("Genuine Leather Wallet - Brown", 1, "690", 104, 0, "690")
                        ),
                        shippingTotal = "60",
                        siteUrl = DEMO_SITE_FASHION_URL,
                        siteName = DEMO_SITE_FASHION_NAME
                    ),
                    Order(
                        id = 4104,
                        status = "cancelled",
                        total = "1250",
                        date = relativeDate(3, 13, 10),
                        customerName = "Rashed Mia",
                        phone = "01555112233",
                        address = "Shaheb Bazar, Rajshahi",
                        note = "Customer postponed order",
                        items = listOf(OrderItem("Classic Chino Trouser - Slim Fit", 1, "1150", 105, 0, "1150")),
                        shippingTotal = "100",
                        siteUrl = DEMO_SITE_FASHION_URL,
                        siteName = DEMO_SITE_FASHION_NAME
                    ),
                    Order(
                        id = 4103,
                        status = "completed",
                        total = "2960",
                        date = relativeDate(5, 10, 30),
                        customerName = "Farhan Ahmed",
                        phone = "01744556677",
                        address = "Mirpur 10, Dhaka",
                        consignmentId = "SF-924103",
                        trackingCode = "TRK4103BDX",
                        items = listOf(OrderItem("Hugo Boss Luxury Perfume 100ml", 2, "2900", 101, 0, "1450")),
                        shippingTotal = "60",
                        siteUrl = DEMO_SITE_FASHION_URL,
                        siteName = DEMO_SITE_FASHION_NAME
                    ),
                    Order(
                        id = 4102,
                        status = "completed",
                        total = "1950",
                        date = relativeDate(12, 15, 0),
                        customerName = "Ariful Islam",
                        phone = "01822334455",
                        address = "Feni Sadar, Feni",
                        consignmentId = "SF-924102",
                        trackingCode = "TRK4102BDX",
                        items = listOf(OrderItem("Premium Linen Panjabi - Emerald", 1, "1890", 102, 0, "1890")),
                        shippingTotal = "60",
                        siteUrl = DEMO_SITE_FASHION_URL,
                        siteName = DEMO_SITE_FASHION_NAME
                    )
                )
            )

            techOrders.addAll(
                listOf(
                    Order(
                        id = 2106,
                        status = "processing",
                        total = "2350",
                        date = relativeDate(0, 13, 40),
                        customerName = "Rafiqul Islam",
                        phone = "01799001122",
                        address = "Banani Road 11, Dhaka",
                        note = "Check sealed box before shipping",
                        items = listOf(OrderItem("ANC Wireless Earbuds Pro Max", 1, "2290", 201, 0, "2290")),
                        shippingTotal = "60",
                        siteUrl = DEMO_SITE_TECH_URL,
                        siteName = DEMO_SITE_TECH_NAME
                    ),
                    Order(
                        id = 2105,
                        status = "pending",
                        total = "3590",
                        date = relativeDate(1, 18, 25),
                        customerName = "Mehedi Hasan",
                        phone = "01988776655",
                        address = "Sonadanga, Khulna",
                        items = listOf(OrderItem("AMOLED Smart Watch Series 9", 1, "3490", 202, 0, "3490")),
                        shippingTotal = "100",
                        siteUrl = DEMO_SITE_TECH_URL,
                        siteName = DEMO_SITE_TECH_NAME
                    ),
                    Order(
                        id = 2104,
                        status = "completed",
                        total = "2600",
                        date = relativeDate(4, 12, 15),
                        customerName = "Tarek Aziz",
                        phone = "01733445566",
                        address = "Bashundhara R/A, Block C, Dhaka",
                        consignmentId = "SF-922104",
                        trackingCode = "TRK2104BDX",
                        items = listOf(
                            OrderItem("MagSafe Power Bank 10000mAh", 1, "1950", 204, 0, "1950"),
                            OrderItem("20W Fast PD Type-C Adapter", 1, "590", 203, 0, "590")
                        ),
                        shippingTotal = "60",
                        siteUrl = DEMO_SITE_TECH_URL,
                        siteName = DEMO_SITE_TECH_NAME
                    ),
                    Order(
                        id = 2103,
                        status = "completed",
                        total = "3550",
                        date = relativeDate(6, 17, 50),
                        customerName = "Kamrul Hasan",
                        phone = "01611998877",
                        address = "Chawkbazar, Cumilla",
                        consignmentId = "PT-842103",
                        trackingCode = "PT-842103",
                        courierName = "pathao",
                        items = listOf(OrderItem("AMOLED Smart Watch Series 9", 1, "3490", 202, 0, "3490")),
                        shippingTotal = "60",
                        siteUrl = DEMO_SITE_TECH_URL,
                        siteName = DEMO_SITE_TECH_NAME
                    ),
                    Order(
                        id = 2102,
                        status = "completed",
                        total = "2350",
                        date = relativeDate(16, 11, 20),
                        customerName = "Imran Hossain",
                        phone = "01855667788",
                        address = "Bogura Sadar, Bogura",
                        consignmentId = "SF-922102",
                        trackingCode = "TRK2102BDX",
                        items = listOf(OrderItem("ANC Wireless Earbuds Pro Max", 1, "2290", 201, 0, "2290")),
                        shippingTotal = "60",
                        siteUrl = DEMO_SITE_TECH_URL,
                        siteName = DEMO_SITE_TECH_NAME
                    )
                )
            )
        }

        private fun relativeDate(daysAgo: Int, hour: Int, minute: Int): String {
            val cal = Calendar.getInstance().apply {
                add(Calendar.DAY_OF_YEAR, -daysAgo)
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
            }
            return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(cal.time)
        }
    }
}
