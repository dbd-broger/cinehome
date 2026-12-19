package com.dbd.cinehome

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Lightweight bitmap loader for Jellyfin artwork: in-memory LRU cache + OkHttp disk cache,
 * decoded off the main thread at the requested bounds.
 */
object ImageCache {
    private val memory = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    @Volatile
    private var client: OkHttpClient? = null

    private fun http(context: Context): OkHttpClient =
        client ?: synchronized(this) {
            client ?: OkHttpClient.Builder()
                .cache(Cache(File(context.cacheDir, "art"), 32L * 1024 * 1024))
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
                .also { client = it }
        }

    fun peek(url: String): Bitmap? = memory.get(url)

    suspend fun load(context: Context, url: String, maxW: Int, maxH: Int): Bitmap? {
        memory.get(url)?.let { if (!it.isRecycled) return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url(url).build()
                val bytes = http(context).newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    resp.body?.bytes()
                } ?: return@runCatching null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= maxW && bounds.outHeight / (sample * 2) >= maxH) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.also { bmp ->
                    memory.put(url, bmp)
                }
            }.getOrNull()
        }
    }

    /**
     * Full-screen backdrop decode: RGB_565 (half the memory of ARGB_8888) and kept out of the
     * poster LRU, because the caller keeps its own tiny cache of prepared backdrops. The GPU
     * upload is done here, off the main thread, so the first frame does not hitch.
     */
    suspend fun loadBackdrop(context: Context, url: String, maxW: Int, maxH: Int): Bitmap? =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url(url).build()
                val bytes = http(context).newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    resp.body?.bytes()
                } ?: return@runCatching null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= maxW && bounds.outHeight / (sample * 2) >= maxH) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.also { it.prepareToDraw() }
            }.getOrNull()
        }
}
