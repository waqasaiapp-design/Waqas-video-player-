package com.example.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import com.example.R
import com.example.data.MediaItemModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Loads and scales album artwork bytes for lock-screen, notification, and Bluetooth metadata.
 *
 * Uses a bounded LRU cache and caps output dimensions at 512px JPEG so Binder metadata
 * transactions stay small and track switches update artwork immediately on Android 14/15/16.
 */
object MusicArtworkLoader {
    private const val MAX_DIMENSION_PX = 512
    private const val JPEG_QUALITY = 82
    private const val CACHE_ENTRIES = 16

    private val cache = object : LruCache<String, ByteArray>(CACHE_ENTRIES) {}

    @Volatile
    private var defaultArtworkBytes: ByteArray? = null

    fun getCached(key: String): ByteArray? = cache.get(key)

    suspend fun loadArtworkBytes(
        context: Context,
        item: MediaItemModel
    ): ByteArray? = withContext(Dispatchers.IO) {
        val cacheKey = item.albumArtUri?.takeIf { it.isNotBlank() } ?: item.uriString
        cache.get(cacheKey)?.let { return@withContext it }

        val loaded = extractEmbeddedArtwork(context, item.uri)
            ?: loadFromArtUri(context, item.albumArtUri)
            ?: loadSystemThumbnail(context, item.uri)
            ?: getDefaultArtworkBytes(context)

        if (loaded != null && loaded.isNotEmpty()) {
            cache.put(cacheKey, loaded)
        }
        loaded
    }

    private fun extractEmbeddedArtwork(context: Context, uri: Uri): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val embedded = retriever.embeddedPicture ?: return null
            scaleToJpegBytes(embedded)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun loadFromArtUri(context: Context, artUriString: String?): ByteArray? {
        if (artUriString.isNullOrBlank()) return null
        return runCatching {
            val uri = Uri.parse(artUriString)
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val raw = stream.readBytes()
                if (raw.isNotEmpty()) scaleToJpegBytes(raw) else null
            }
        }.getOrNull()
    }

    private fun loadSystemThumbnail(context: Context, uri: Uri): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return runCatching {
            val bitmap = context.contentResolver.loadThumbnail(
                uri,
                Size(MAX_DIMENSION_PX, MAX_DIMENSION_PX),
                null
            )
            bitmapToJpegBytes(bitmap)
        }.getOrNull()
    }

    fun getDefaultArtworkBytes(context: Context): ByteArray? {
        defaultArtworkBytes?.let { return it }
        return runCatching {
            val bitmap = BitmapFactory.decodeResource(
                context.resources,
                R.drawable.img_audio_disc_art_1798492018259
            ) ?: return null
            bitmapToJpegBytes(bitmap).also { defaultArtworkBytes = it }
        }.getOrNull()
    }

    internal fun scaleToJpegBytes(rawBytes: ByteArray): ByteArray? {
        if (rawBytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val maxSide = max(bounds.outWidth, bounds.outHeight)
        if (maxSide <= 0) return null

        var sample = 1
        while (maxSide / sample > MAX_DIMENSION_PX * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts) ?: return null
        return bitmapToJpegBytes(decoded)
    }

    internal fun bitmapToJpegBytes(bitmap: Bitmap): ByteArray {
        val w = bitmap.width
        val h = bitmap.height
        val target = if (w > MAX_DIMENSION_PX || h > MAX_DIMENSION_PX) {
            val scale = MAX_DIMENSION_PX.toFloat() / max(w, h).toFloat()
            val nw = (w * scale).toInt().coerceAtLeast(1)
            val nh = (h * scale).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, nw, nh, true)
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        target.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        if (target !== bitmap) {
            runCatching { target.recycle() }
        }
        return out.toByteArray()
    }

    fun clearCache() {
        cache.evictAll()
    }
}
