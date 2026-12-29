package com.example.player

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.example.share.ShareCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

data class ScreenshotResult(
    val uriString: String,
    val displayPath: String,
    val fileName: String,
    val width: Int,
    val height: Int,
    val sizeBytes: Long
)

/**
 * Captures the EXACT current video frame ONLY (never player buttons, subtitles, or UI overlays)
 * from either Media3 ExoPlayer or LibVLC, and saves high-quality PNG images directly to
 * `Pictures/WAQAS VIDEO SCREENSHOTS` via MediaStore (zero storage permission needed on Android 10–16).
 */
object VideoScreenshotSaver {

    const val SCREENSHOT_SUBFOLDER = "WAQAS VIDEO SCREENSHOTS"
    const val SCREENSHOT_RELATIVE_PATH = "Pictures/$SCREENSHOT_SUBFOLDER"

    fun buildScreenshotFileName(title: String, positionMs: Long, timestampMs: Long = System.currentTimeMillis()): String {
        val cleanBase = ShareCrypto.sanitizeFileName(
            title.substringBeforeLast('.').ifBlank { "video" }
        ).replace(' ', '_').take(48).trim('_').ifBlank { "video" }
        val totalSec = (positionMs / 1000L).coerceAtLeast(0L)
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(timestampMs))
        return "WAQAS_${cleanBase}_${String.format(Locale.US, "%02dm%02ds", mins, secs)}_${stamp}.png"
    }

    fun findTextureView(root: View?): TextureView? {
        if (root == null) return null
        if (root is TextureView) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findTextureView(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    fun findSurfaceView(root: View?): SurfaceView? {
        if (root == null) return null
        if (root is SurfaceView) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findSurfaceView(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    @OptIn(UnstableApi::class)
    suspend fun captureAndSaveFrame(
        context: Context,
        videoTitle: String,
        videoUri: Uri,
        positionMs: Long,
        videoWidth: Int,
        videoHeight: Int,
        playerView: PlayerView?,
        vlcLayout: VLCVideoLayout?,
        isLibVlcActive: Boolean
    ): Result<ScreenshotResult> {
        val mainHandler = Handler(Looper.getMainLooper())
        var capturedBitmap: Bitmap? = null

        // 1. Capture straight from the active video rendering surface (frame ONLY, zero UI overlay)
        val surfaceRoot: View? = if (isLibVlcActive) vlcLayout else playerView?.videoSurfaceView ?: playerView
        capturedBitmap = captureFromVideoView(surfaceRoot, videoWidth, videoHeight, mainHandler)

        // 2. Fallback: extract exact raw frame via MediaMetadataRetriever (still zero UI elements)
        if (capturedBitmap == null) {
            capturedBitmap = withContext(Dispatchers.IO) {
                captureWithRetriever(context, videoUri, positionMs)
            }
        }

        val bitmap = capturedBitmap ?: return Result.failure(
            IllegalStateException("Could not capture current video frame. Make sure the video is actively displaying and not DRM-protected.")
        )

        val fileName = buildScreenshotFileName(videoTitle, positionMs)
        return withContext(Dispatchers.IO) {
            try {
                saveBitmapToPictures(context, bitmap, fileName)
            } finally {
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        }
    }

    private suspend fun captureFromVideoView(
        surfaceRoot: View?,
        videoWidth: Int,
        videoHeight: Int,
        mainHandler: Handler
    ): Bitmap? = withContext(Dispatchers.Main.immediate) {
        if (surfaceRoot == null) return@withContext null

        // Prefer TextureView (instant frame readback, works cleanly for both Media3 & LibVLC)
        val textureView = findTextureView(surfaceRoot)
        if (textureView != null && textureView.isAvailable && textureView.width > 0 && textureView.height > 0) {
            val targetW = if (videoWidth > 0 && videoHeight > 0) videoWidth.coerceAtMost(3840) else textureView.width
            val targetH = if (videoWidth > 0 && videoHeight > 0) videoHeight.coerceAtMost(2160) else textureView.height
            val bmp = runCatching {
                textureView.getBitmap(targetW, targetH)
            }.getOrNull() ?: runCatching { textureView.bitmap }.getOrNull()
            if (bmp != null && bmp.width > 0 && bmp.height > 0) {
                return@withContext bmp
            }
        }

        // Fallback to PixelCopy on the video SurfaceView itself (NOT the Activity window!)
        val surfaceView = findSurfaceView(surfaceRoot)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            surfaceView != null &&
            surfaceView.holder.surface?.isValid == true &&
            surfaceView.width > 0 &&
            surfaceView.height > 0
        ) {
            val targetW = (if (videoWidth > 0) videoWidth else surfaceView.width).coerceIn(1, 3840)
            val targetH = (if (videoHeight > 0) videoHeight else surfaceView.height).coerceIn(1, 2160)
            return@withContext suspendCancellableCoroutine<Bitmap?> { cont ->
                val bmp = runCatching { Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888) }.getOrNull()
                if (bmp == null) {
                    cont.resume(null)
                    return@suspendCancellableCoroutine
                }
                val started = runCatching {
                    PixelCopy.request(
                        surfaceView,
                        bmp,
                        { copyResult ->
                            if (cont.isActive) {
                                if (copyResult == PixelCopy.SUCCESS) {
                                    cont.resume(bmp)
                                } else {
                                    bmp.recycle()
                                    cont.resume(null)
                                }
                            } else {
                                bmp.recycle()
                            }
                        },
                        mainHandler
                    )
                }.isSuccess
                if (!started && cont.isActive) {
                    bmp.recycle()
                    cont.resume(null)
                }
            }
        }
        null
    }

    private fun captureWithRetriever(context: Context, uri: Uri, positionMs: Long): Bitmap? {
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        if (scheme != "content" && scheme != "file") return null
        val retriever = MediaMetadataRetriever()
        return try {
            if (scheme == "file" && uri.path != null) {
                retriever.setDataSource(uri.path)
            } else {
                retriever.setDataSource(context, uri)
            }
            val timeUs = (positionMs.coerceAtLeast(0L)) * 1000L
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    internal fun saveBitmapToPictures(
        context: Context,
        bitmap: Bitmap,
        fileName: String
    ): Result<ScreenshotResult> {
        val safeName = if (fileName.endsWith(".png", ignoreCase = true)) fileName else "$fileName.png"
        val relPath = SCREENSHOT_RELATIVE_PATH

        // Android 10–16 (including 13, 14, 15, 16): zero-permission MediaStore saving
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var pendingUri: Uri? = null
            val mediaResult = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, safeName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, relPath)
                    put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val itemUri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IOException("MediaStore returned null when creating screenshot entry")
                pendingUri = itemUri

                context.contentResolver.openOutputStream(itemUri)?.use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                        throw IOException("Failed to encode screenshot as PNG")
                    }
                    out.flush()
                } ?: throw IOException("Unable to open MediaStore output stream")

                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                context.contentResolver.update(itemUri, values, null, null)
                pendingUri = null

                val savedSize = runCatching {
                    context.contentResolver.query(itemUri, arrayOf(MediaStore.Images.Media.SIZE), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getLong(0) else 0L
                    } ?: 0L
                }.getOrDefault(0L)

                ScreenshotResult(
                    uriString = itemUri.toString(),
                    displayPath = "$relPath/$safeName",
                    fileName = safeName,
                    width = bitmap.width,
                    height = bitmap.height,
                    sizeBytes = savedSize
                )
            }
            if (mediaResult.isSuccess) return mediaResult
            pendingUri?.let { orphan ->
                runCatching { context.contentResolver.delete(orphan, null, null) }
            }
        }

        // Fallback for Android 7–9 or if MediaStore insert failed
        return runCatching {
            val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
            val targetDir = File(baseDir, SCREENSHOT_SUBFOLDER).apply { mkdirs() }
            val target = File(targetDir, safeName)
            FileOutputStream(target).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw IOException("Failed to encode screenshot as PNG")
                }
                out.flush()
            }
            if (!target.exists() || target.length() <= 0L) {
                throw IOException("Screenshot file could not be saved")
            }
            runCatching {
                MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf("image/png"), null)
            }
            ScreenshotResult(
                uriString = Uri.fromFile(target).toString(),
                displayPath = target.absolutePath,
                fileName = safeName,
                width = bitmap.width,
                height = bitmap.height,
                sizeBytes = target.length()
            )
        }
    }
}
