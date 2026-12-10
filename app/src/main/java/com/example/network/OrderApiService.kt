package com.example.network

import com.example.model.CategoriesResponse
import com.example.model.CategoryCreateRequest
import com.example.model.CategoryMutationResponse
import com.example.model.CategoryUpdateRequest
import com.example.model.CreateOrderRequest
import com.example.model.CreateOrderResponse
import com.example.model.OrderItemsUpdateRequest
import com.example.model.OrderItemsUpdateResponse
import com.example.model.OrderUpdateRequest
import com.example.model.OrderUpdateResponse
import com.example.model.OrdersResponse
import com.example.model.PathaoAreasResponse
import com.example.model.PathaoCitiesResponse
import com.example.model.PathaoZonesResponse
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
import okhttp3.MultipartBody
import okhttp3.RequestBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.Query

/**
 * Retrofit service interface matching the custom WordPress WooCommerce REST API endpoints.
 * The X-Secret-Key header is automatically injected by ApiClient's OkHttp Interceptor.
 */
interface OrderApiService {

    @GET("wp-json/order-app/v1/orders")
    suspend fun getOrders(): Response<OrdersResponse>

    @POST("wp-json/order-app/v1/order-update")
    suspend fun updateOrder(
        @Body request: OrderUpdateRequest
    ): Response<OrderUpdateResponse>

    @POST("wp-json/order-app/v1/order-create")
    suspend fun createOrder(
        @Body request: CreateOrderRequest
    ): Response<CreateOrderResponse>

    @POST("wp-json/order-app/v1/send-steadfast")
    suspend fun sendToSteadfast(
        @Body request: SendSteadfastRequest
    ): Response<SendSteadfastResponse>

    @GET("wp-json/order-app/v1/pathao-cities")
    suspend fun getPathaoCities(): Response<PathaoCitiesResponse>

    @GET("wp-json/order-app/v1/pathao-zones")
    suspend fun getPathaoZones(
        @Query("city_id") cityId: Int
    ): Response<PathaoZonesResponse>

    @GET("wp-json/order-app/v1/pathao-areas")
    suspend fun getPathaoAreas(
        @Query("zone_id") zoneId: Int
    ): Response<PathaoAreasResponse>

    @POST("wp-json/order-app/v1/send-pathao")
    suspend fun sendToPathao(
        @Body request: SendPathaoRequest
    ): Response<SendPathaoResponse>

    @GET("wp-json/order-app/v1/products")
    suspend fun getProducts(
        @Query("search") search: String = "",
        @Query("per_page") perPage: Int = 60,
        @Query("category_id") categoryId: Int = 0
    ): Response<ProductsResponse>

    @POST("wp-json/order-app/v1/order-items-update")
    suspend fun updateOrderItems(
        @Body request: OrderItemsUpdateRequest
    ): Response<OrderItemsUpdateResponse>

    @POST("wp-json/order-app/v1/product-price-update")
    suspend fun updateProductPrice(
        @Body request: ProductPriceUpdateRequest
    ): Response<ProductPriceUpdateResponse>

    @Multipart
    @POST("wp-json/order-app/v1/product-update")
    suspend fun updateProduct(
        @Part("product_id") productId: RequestBody,
        @Part("variation_id") variationId: RequestBody,
        @Part("name") name: RequestBody,
        @Part("regular_price") regularPrice: RequestBody,
        @Part("sale_price") salePrice: RequestBody,
        @Part("sku") sku: RequestBody,
        @Part("stock_status") stockStatus: RequestBody,
        @Part("category_ids") categoryIds: RequestBody,
        @Part image: MultipartBody.Part? = null
    ): Response<ProductPriceUpdateResponse>

    @Multipart
    @POST("wp-json/order-app/v1/product-create")
    suspend fun createProduct(
        @Part("name") name: RequestBody,
        @Part("regular_price") regularPrice: RequestBody,
        @Part("sale_price") salePrice: RequestBody,
        @Part("sku") sku: RequestBody,
        @Part("stock_status") stockStatus: RequestBody,
        @Part("category_ids") categoryIds: RequestBody,
        @Part image: MultipartBody.Part? = null
    ): Response<ProductPriceUpdateResponse>

    @GET("wp-json/order-app/v1/categories")
    suspend fun getCategories(): Response<CategoriesResponse>

    @POST("wp-json/order-app/v1/category-create")
    suspend fun createCategory(
        @Body request: CategoryCreateRequest
    ): Response<CategoryMutationResponse>

    @POST("wp-json/order-app/v1/category-update")
    suspend fun updateCategory(
        @Body request: CategoryUpdateRequest
    ): Response<CategoryMutationResponse>

    @POST("wp-json/order-app/v1/register-push-token")
    suspend fun registerPushToken(
        @Body request: PushTokenRegisterRequest
    ): Response<PushTokenResponse>

    @POST("wp-json/order-app/v1/unregister-push-token")
    suspend fun unregisterPushToken(
        @Body request: PushTokenUnregisterRequest
    ): Response<PushTokenResponse>
}
