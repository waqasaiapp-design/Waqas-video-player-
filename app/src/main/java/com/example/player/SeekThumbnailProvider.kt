package com.example.player

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lightweight background frame preview extractor for MX Player-style seeking.
 * - Uses Android MediaMetadataRetriever strictly on Dispatchers.IO.
 * - Buckets frames (default 2-second granularity) inside an LruCache to prevent repeated decoding
 *   and decoder stalls while dragging horizontally.
 * - Gracefully emits null when the format/URI/stream does not support frame extraction so the UI
 *   cleanly falls back to timestamp-only floating preview.
 */
class SeekThumbnailProvider(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeUriString: String? = null
    private var retriever: MediaMetadataRetriever? = null
    private var retrieverFailed = false
    private var fetchJob: Job? = null

    private val cache = object : LruCache<Long, Bitmap>(MAX_CACHED_FRAMES) {
        override fun sizeOf(key: Long, value: Bitmap): Int = 1
    }

    private val _previewBitmap = MutableStateFlow<Bitmap?>(null)
    val previewBitmap: StateFlow<Bitmap?> = _previewBitmap.asStateFlow()

    @Synchronized
    fun prepareForUri(uri: Uri?) {
        val next = uri?.toString()
        if (next == activeUriString) return
        fetchJob?.cancel()
        releaseRetrieverLocked()
        cache.evictAll()
        activeUriString = next
        retrieverFailed = false
        _previewBitmap.value = null
    }

    fun requestFrame(uri: Uri?, positionMs: Long, enabled: Boolean) {
        if (!enabled || uri == null || positionMs < 0L) {
            _previewBitmap.value = null
            return
        }
        val uriStr = uri.toString()
        if (uriStr != activeUriString) {
            prepareForUri(uri)
        }
        // Only local content/file URIs support fast keyframe extraction cleanly without stalling.
        val scheme = uri.scheme?.lowercase()
        if (scheme != "content" && scheme != "file") {
            _previewBitmap.value = null
            return
        }
        if (retrieverFailed) {
            _previewBitmap.value = null
            return
        }

        val bucketMs = (positionMs / BUCKET_MS) * BUCKET_MS
        cache.get(bucketMs)?.let { cached ->
            _previewBitmap.value = cached
            return
        }

        fetchJob?.cancel()
        fetchJob = scope.launch {
            // Brief debounce so super-fast swipes don't pile up frame decodes.
            delay(55L)
            val bitmap = extractScaledFrame(uri, bucketMs)
            if (bitmap != null) {
                cache.put(bucketMs, bitmap)
                _previewBitmap.value = bitmap
            }
        }
    }

    fun clearActivePreview() {
        fetchJob?.cancel()
        _previewBitmap.value = null
    }

    @Synchronized
    private fun ensureRetriever(uri: Uri): MediaMetadataRetriever? {
        if (retrieverFailed) return null
        retriever?.let { return it }
        return runCatching {
            val mmr = MediaMetadataRetriever()
            mmr.setDataSource(context, uri)
            retriever = mmr
            mmr
        }.getOrElse {
            retrieverFailed = true
            null
        }
    }

    private suspend fun extractScaledFrame(uri: Uri, timeMs: Long): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val mmr = ensureRetriever(uri) ?: return@withContext null
            val timeUs = timeMs * 1000L
            val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                mmr.getScaledFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    THUMB_WIDTH_PX,
                    THUMB_HEIGHT_PX
                )
            } else {
                mmr.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
            if (raw != null && (raw.width > THUMB_WIDTH_PX * 2 || raw.height > THUMB_HEIGHT_PX * 2)) {
                val scaled = Bitmap.createScaledBitmap(raw, THUMB_WIDTH_PX, THUMB_HEIGHT_PX, true)
                if (scaled !== raw) raw.recycle()
                scaled
            } else {
                raw
            }
        }.getOrNull()
    }

    @Synchronized
    private fun releaseRetrieverLocked() {
        runCatching { retriever?.release() }
        retriever = null
    }

    fun release() {
        fetchJob?.cancel()
        synchronized(this) {
            releaseRetrieverLocked()
            cache.evictAll()
            activeUriString = null
        }
        _previewBitmap.value = null
        scope.cancel()
    }

    companion object {
        private const val BUCKET_MS = 2_000L
        private const val MAX_CACHED_FRAMES = 24
        private const val THUMB_WIDTH_PX = 224
        private const val THUMB_HEIGHT_PX = 126
    }
}
