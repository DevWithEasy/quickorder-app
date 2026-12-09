package com.example.network

import com.example.model.OrderItemsUpdateRequest
import com.example.model.OrderItemsUpdateResponse
import com.example.model.OrderUpdateRequest
import com.example.model.OrderUpdateResponse
import com.example.model.OrdersResponse
import com.example.model.ProductPriceUpdateRequest
import com.example.model.ProductPriceUpdateResponse
import com.example.model.ProductsResponse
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

    @POST("wp-json/order-app/v1/send-steadfast")
    suspend fun sendToSteadfast(
        @Body request: SendSteadfastRequest
    ): Response<SendSteadfastResponse>

    @GET("wp-json/order-app/v1/products")
    suspend fun getProducts(
        @Query("search") search: String = "",
        @Query("per_page") perPage: Int = 50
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
        @Part image: MultipartBody.Part? = null
    ): Response<ProductPriceUpdateResponse>
}
