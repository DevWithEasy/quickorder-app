package com.example.network

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import androidx.annotation.DrawableRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Lightweight OkHttp + LruCache bitmap loader for WooCommerce product thumbnails.
 */
object ProductImageLoader {

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private val memoryCache: LruCache<String, Bitmap> by lazy {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        val cacheSizeKb = (maxKb / 10).coerceAtLeast(4 * 1024)
        object : LruCache<String, Bitmap>(cacheSizeKb) {
            override fun sizeOf(key: String, bitmap: Bitmap): Int {
                return bitmap.byteCount / 1024
            }
        }
    }

    fun loadInto(
        imageView: ImageView,
        imageUrl: String?,
        scope: CoroutineScope,
        @DrawableRes placeholderRes: Int
    ) {
        val url = imageUrl?.trim().orEmpty()
        imageView.tag = url

        val previousJob = imageView.getTag(placeholderRes) as? Job
        previousJob?.cancel()

        if (url.isEmpty() || (!url.startsWith("http://") && !url.startsWith("https://"))) {
            imageView.setImageResource(placeholderRes)
            imageView.scaleType = ImageView.ScaleType.CENTER_INSIDE
            return
        }

        val cached = memoryCache.get(url)
        if (cached != null && !cached.isRecycled) {
            imageView.scaleType = ImageView.ScaleType.CENTER_CROP
            imageView.setImageBitmap(cached)
            return
        }

        imageView.scaleType = ImageView.ScaleType.CENTER_INSIDE
        imageView.setImageResource(placeholderRes)

        val job = scope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                fetchScaledBitmap(url, targetSizePx = 240)
            }
            if (bitmap != null) {
                memoryCache.put(url, bitmap)
                if (imageView.tag == url) {
                    imageView.scaleType = ImageView.ScaleType.CENTER_CROP
                    imageView.setImageBitmap(bitmap)
                }
            }
        }
        imageView.setTag(placeholderRes, job)
    }

    fun invalidate(imageUrl: String?) {
        val url = imageUrl?.trim().orEmpty()
        if (url.isNotEmpty()) {
            memoryCache.remove(url)
        }
    }

    private fun fetchScaledBitmap(url: String, targetSizePx: Int): Bitmap? {
        return runCatching {
            val request = Request.Builder().url(url).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val bytes = response.body?.bytes() ?: return null

                val boundsOpts = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)

                var sampleSize = 1
                val maxDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
                if (maxDim > targetSizePx) {
                    while ((maxDim / (sampleSize * 2)) >= targetSizePx) {
                        sampleSize *= 2
                    }
                }

                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            }
        }.getOrNull()
    }
}
