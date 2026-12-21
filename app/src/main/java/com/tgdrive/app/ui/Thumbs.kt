package com.tgdrive.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

/** Small preview pictures for the Photos grid, cached in memory (and on disk for Telegram-only photos). */
object Thumbs {
    private val cache = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val cloudGate = Semaphore(3)

    /** Preview of a photo or video that is on the phone. */
    suspend fun local(context: Context, uri: Uri): ImageBitmap? = withContext(Dispatchers.IO) {
        val key = "l:$uri"
        cache.get(key)?.let { return@withContext it.asImageBitmap() }
        try {
            val bmp = context.contentResolver.loadThumbnail(uri, Size(256, 256), null)
            cache.put(key, bmp)
            bmp.asImageBitmap()
        } catch (e: Exception) {
            null
        }
    }

    /** Preview of a file that only exists in Telegram; [fetch] downloads it to the given path when not cached. */
    suspend fun cloud(context: Context, msgId: Long, fetch: suspend (String) -> Boolean): ImageBitmap? =
        withContext(Dispatchers.IO) {
            val key = "c:$msgId"
            cache.get(key)?.let { return@withContext it.asImageBitmap() }
            try {
                val dir = File(context.cacheDir, "thumbs").also { it.mkdirs() }
                val file = File(dir, "$msgId.jpg")
                if (!file.exists() || file.length() == 0L) {
                    val ok = cloudGate.withPermit { fetch(file.path) }
                    if (!ok) {
                        file.delete()
                        return@withContext null
                    }
                }
                val bmp = BitmapFactory.decodeFile(file.path)
                if (bmp == null) {
                    file.delete()
                    null
                } else {
                    cache.put(key, bmp)
                    bmp.asImageBitmap()
                }
            } catch (e: Exception) {
                null
            }
        }
}
