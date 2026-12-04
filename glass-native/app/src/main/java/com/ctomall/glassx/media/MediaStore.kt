package com.ctomall.glassx.media

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.ctomall.glassx.data.BridgeApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Decodes images served by the bridge (`/api/media/<id>`) once and keeps the
 * bitmaps in a bounded in-memory cache (count of pixels, ~128 MB worth).
 */
class MediaStore(private val api: BridgeApi = BridgeApi()) {
    private val cache = object : LruCache<String, ImageBitmap>(32_000) {}
    private val mutex = Mutex()

    suspend fun image(url: String, maxPx: Int): ImageBitmap? {
        cache.get(url)?.let { return it }
        return mutex.withLock {
            cache.get(url) ?: withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = api.bytes(url)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    var sample = 1
                    while (bounds.outWidth / sample > maxPx || bounds.outHeight / sample > maxPx * 2) sample *= 2
                    BitmapFactory.decodeByteArray(
                        bytes, 0, bytes.size,
                        BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = android.graphics.Bitmap.Config.RGB_565 },
                    )?.asImageBitmap()
                }.getOrNull()
            }?.also { cache.put(url, it) }
        }
    }

    companion object {
        val instance: MediaStore by lazy { MediaStore() }
    }
}
