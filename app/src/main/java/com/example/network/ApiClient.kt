package com.example.network

import android.content.Context
import com.example.BuildConfig
import com.example.data.PrefsManager
import com.example.demo.DemoOrderApiService
import com.example.model.ConnectedSite
import com.google.gson.GsonBuilder
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Dynamic multi-website Retrofit & OkHttp client that caches an OrderApiService
 * per connected WordPress site_url and attaches that site's X-Secret-Key header.
 */
object ApiClient {

    private const val HEADER_SECRET_KEY = "X-Secret-Key"
    private const val CONNECT_TIMEOUT_SECONDS = 20L
    private const val READ_TIMEOUT_SECONDS = 30L
    private const val WRITE_TIMEOUT_SECONDS = 30L

    private val serviceCache = ConcurrentHashMap<String, OrderApiService>()

    /**
     * Returns an OrderApiService for a specific [ConnectedSite].
     */
    fun getServiceForSite(site: ConnectedSite): OrderApiService {
        val normalizedUrl = PrefsManager.normalizeBaseUrl(site.siteUrl)
        val trimmedKey = site.secretKey.trim()
        val cacheKey = "$normalizedUrl|$trimmedKey"

        return serviceCache.getOrPut(cacheKey) {
            createService(normalizedUrl, trimmedKey)
        }
    }

    /**
     * Returns an OrderApiService for a specific [siteUrl] looked up from [PrefsManager],
     * or falls back to the active/primary connected site if [siteUrl] is null/blank.
     */
    fun getService(context: Context, siteUrl: String? = null): OrderApiService {
        val prefs = PrefsManager(context)
        val targetSite = if (!siteUrl.isNullOrBlank()) {
            prefs.getSiteByUrl(siteUrl)
        } else {
            null
        }

        if (targetSite != null) {
            return getServiceForSite(targetSite)
        }

        val savedUrl = prefs.siteUrl
        val savedKey = prefs.secretKey

        if (savedUrl.isBlank() || savedKey.isBlank()) {
            throw IllegalStateException("No website is connected. Please scan a QR code first.")
        }

        val cacheKey = "$savedUrl|$savedKey"
        return serviceCache.getOrPut(cacheKey) {
            createService(savedUrl, savedKey)
        }
    }

    /**
     * Builds a fresh OrderApiService for an explicit siteUrl and secretKey.
     */
    fun createService(siteUrl: String, secretKey: String): OrderApiService {
        val normalizedUrl = PrefsManager.normalizeBaseUrl(siteUrl)
        val trimmedKey = secretKey.trim()

        // TODO: DEMO_MODE_REMOVE_BEFORE_RELEASE
        if (DemoOrderApiService.isDemoSite(normalizedUrl, trimmedKey)) {
            return DemoOrderApiService(normalizedUrl)
        }

        require(normalizedUrl.isNotBlank() && normalizedUrl.toHttpUrlOrNull() != null) {
            "Invalid store URL: $siteUrl"
        }
        require(trimmedKey.isNotBlank()) {
            "Secret key cannot be empty."
        }

        val authInterceptor = Interceptor { chain ->
            val request = chain.request().newBuilder()
                .header(HEADER_SECRET_KEY, trimmedKey)
                .header("Accept", "application/json")
                .build()
            chain.proceed(request)
        }

        val loggingInterceptor = HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) {
                HttpLoggingInterceptor.Level.BODY
            } else {
                HttpLoggingInterceptor.Level.NONE
            }
            redactHeader(HEADER_SECRET_KEY)
        }

        val okHttpClient = OkHttpClient.Builder()
            .addInterceptor(authInterceptor)
            .addInterceptor(loggingInterceptor)
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        val gson = GsonBuilder()
            .setLenient()
            .create()

        val retrofit = Retrofit.Builder()
            .baseUrl(normalizedUrl)
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .build()

        return retrofit.create(OrderApiService::class.java)
    }

    /**
     * Clears all cached Retrofit instances when sites are added, updated, or removed.
     */
    fun reset() {
        serviceCache.clear()
    }
}
