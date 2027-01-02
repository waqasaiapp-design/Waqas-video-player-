package com.example.editor

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbFilter
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Hardware-accelerated export engine for Video, Photo, and Audio Studio:
 * - Video: Media3 Transformer (trim, ratio, rotate/flip, filter/adjust, burned-in text & stickers, music mix/mute)
 * - Photo: Full-resolution Android Bitmap/Canvas render (ratio/canvas/frame, filter/adjust, rotate/flip, text & stickers)
 * - Audio: Media3 Transformer (extract audio from video, trim, speed, volume gain)
 * Saves all outputs cleanly via MediaStore (zero broad storage permissions on Android 10–16).
 */
class EditorExportEngine(private val context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var activeTransformer: Transformer? = null

    fun cancelActiveExport() {
        mainHandler.post {
            runCatching { activeTransformer?.cancel() }
            activeTransformer = null
        }
    }

    /**
     * Loads a safe downsampled Bitmap for photo preview or full-res editing with EXIF rotation applied.
     */
    suspend fun decodePhotoBitmap(uri: Uri, maxDimension: Int = 2048): Result<Bitmap> =
        withContext(Dispatchers.IO) {
            runCatching {
                val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                appContext.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, boundsOpts)
                } ?: throw IOException("Unable to read image.")

                var sampleSize = 1
                val largest = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
                while (largest / sampleSize > maxDimension) {
                    sampleSize *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val raw = appContext.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, decodeOpts)
                } ?: throw IOException("Failed to decode image.")

                val exifRot = readExifRotation(uri)
                if (exifRot != 0) {
                    val m = Matrix().apply { postRotate(exifRot.toFloat()) }
                    Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also {
                        if (it !== raw) raw.recycle()
                    }
                } else {
                    raw
                }
            }
        }

    /**
     * Renders the edited photo onto an output Bitmap (reusable by both preview and export).
     */
    fun renderEditedPhotoBitmap(source: Bitmap, state: PhotoEditState, maxOutputSize: Int = 2048): Bitmap {
        val rotMatrix = Matrix().apply {
            val sx = if (state.flipHorizontal) -1f else 1f
            val sy = if (state.flipVertical) -1f else 1f
            postScale(sx, sy)
            postRotate(EditorMath.normalizeRotation(state.rotationDegrees).toFloat())
        }
        val transformed = Bitmap.createBitmap(source, 0, 0, source.width, source.height, rotMatrix, true)

        val (outW, outH) = EditorMath.computeCanvasSize(
            srcWidth = transformed.width,
            srcHeight = transformed.height,
            aspectRatio = state.aspectRatio,
            maxDimension = maxOutputSize
        )

        val result = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawColor(state.canvasColorArgb.toInt())

        val padPx = (minOf(outW, outH) * state.framePaddingFraction.coerceIn(0f, 0.2f))
        val innerRect = RectF(padPx, padPx, outW - padPx, outH - padPx)
        val scale = minOf(innerRect.width() / transformed.width, innerRect.height() / transformed.height)
        val drawW = transformed.width * scale
        val drawH = transformed.height * scale
        val dstLeft = innerRect.left + (innerRect.width() - drawW) / 2f
        val dstTop = innerRect.top + (innerRect.height() - drawH) / 2f
        val dstRect = RectF(dstLeft, dstTop, dstLeft + drawW, dstTop + drawH)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            val values = EditorMath.buildColorMatrixValues(
                filter = state.filter,
                brightness = state.brightness,
                contrast = state.contrast,
                saturation = state.saturation
            )
            colorFilter = ColorMatrixColorFilter(ColorMatrix(values))
        }
        canvas.drawBitmap(transformed, null, dstRect, paint)
        if (transformed !== source) transformed.recycle()

        drawTextAndStickers(canvas, outW, outH, state.textOverlay, state.stickers)
        return result
    }

    suspend fun exportPhoto(source: Bitmap, state: PhotoEditState): Result<EditorExportResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val rendered = renderEditedPhotoBitmap(source, state, maxOutputSize = 2048)
                val fileName = "WAQAS_Photo_${System.currentTimeMillis()}.jpg"
                val relPath = "Pictures/WAQAS Editor/"
                val savedUri = writeOutputToMediaStore(
                    fileName = fileName,
                    mimeType = "image/jpeg",
                    relativePath = relPath,
                    mode = EditorMode.PHOTO
                ) { outStream ->
                    if (!rendered.compress(Bitmap.CompressFormat.JPEG, 95, outStream)) {
                        throw IOException("Failed to encode JPEG photo.")
                    }
                }
                rendered.recycle()
                EditorExportResult(
                    uri = savedUri,
                    displayPath = "$relPath$fileName",
                    mimeType = "image/jpeg",
                    mode = EditorMode.PHOTO
                )
            }
        }

    @OptIn(UnstableApi::class)
    suspend fun exportVideo(
        state: VideoEditState,
        onProgress: (Int) -> Unit
    ): Result<EditorExportResult> {
        val srcUri = state.sourceUri ?: return Result.failure(IllegalArgumentException("No video selected."))
        return runCatching {
            val meta = withContext(Dispatchers.IO) { readVideoMetadata(srcUri) }
            val tempOut = File(appContext.cacheDir, "waqas_edit_video_${System.currentTimeMillis()}.mp4")
            try {
                // Build clipping config if trimmed
                val clipBuilder = MediaItem.ClippingConfiguration.Builder()
                if (state.trimStartMs > 0L) clipBuilder.setStartPositionMs(state.trimStartMs)
                if (state.trimEndMs > 0L && state.durationMs > 0L && state.trimEndMs < state.durationMs) {
                    clipBuilder.setEndPositionMs(state.trimEndMs)
                }
                val mainItem = MediaItem.Builder()
                    .setUri(srcUri)
                    .setClippingConfiguration(clipBuilder.build())
                    .build()

                // Build video effects
                val videoEffects = mutableListOf<Effect>()
                if (state.rotationDegrees != 0 || state.flipHorizontal) {
                    videoEffects.add(
                        ScaleAndRotateTransformation.Builder()
                            .setRotationDegrees(EditorMath.normalizeRotation(state.rotationDegrees).toFloat())
                            .setScale(if (state.flipHorizontal) -1f else 1f, 1f)
                            .build()
                    )
                }

                // Target aspect ratio / resolution cap
                val effectiveW = if (state.rotationDegrees % 180 != 0) meta.height else meta.width
                val effectiveH = if (state.rotationDegrees % 180 != 0) meta.width else meta.height
                val ratio = state.aspectRatio.ratio
                val maxDim = state.quality.maxDimension
                if (ratio != null) {
                    videoEffects.add(Presentation.createForAspectRatio(ratio, Presentation.LAYOUT_SCALE_TO_FIT))
                } else if (maxDim > 0 && maxOf(effectiveW, effectiveH) > maxDim) {
                    val (_, targetH) = EditorMath.computeCanvasSize(effectiveW, effectiveH, EditorAspectRatio.ORIGINAL, maxDim)
                    videoEffects.add(Presentation.createForHeight(targetH))
                }

                // Color Filter & Adjustments
                appendVideoColorEffects(
                    videoEffects = videoEffects,
                    filter = state.filter,
                    brightness = state.brightness,
                    contrast = state.contrast,
                    saturation = state.saturation
                )

                // Burned-in text & emoji sticker overlay bitmap
                if (state.textOverlay.text.isNotBlank() || state.stickers.isNotEmpty()) {
                    val (overlayW, overlayH) = EditorMath.computeCanvasSize(
                        srcWidth = effectiveW,
                        srcHeight = effectiveH,
                        aspectRatio = state.aspectRatio,
                        maxDimension = if (maxDim > 0) maxDim else 1280
                    )
                    val overlayBmp = Bitmap.createBitmap(overlayW, overlayH, Bitmap.Config.ARGB_8888)
                    val overlayCanvas = Canvas(overlayBmp)
                    drawTextAndStickers(overlayCanvas, overlayW, overlayH, state.textOverlay, state.stickers)
                    videoEffects.add(OverlayEffect(listOf(BitmapOverlay.createStaticBitmapOverlay(overlayBmp))))
                }

                // Audio processors for main clip (speed + volume)
                val mainAudioProcessors = mutableListOf<AudioProcessor>()
                if (state.speed != 1.0f) {
                    mainAudioProcessors.add(SonicAudioProcessor().apply { setSpeed(state.speed.coerceIn(0.5f, 2.0f)) })
                }
                if (!state.isOriginalMuted && state.originalVolume != 1.0f) {
                    mainAudioProcessors.add(VolumeGainAudioProcessor(state.originalVolume))
                }

                val mainEditedItem = EditedMediaItem.Builder(mainItem)
                    .setRemoveAudio(state.isOriginalMuted || state.originalVolume <= 0.01f)
                    .setEffects(Effects(mainAudioProcessors, videoEffects))
                    .build()

                val hasMusic = state.musicUri != null && state.musicVolume > 0.01f
                if (hasMusic) {
                    val musicTargetDurationMs = EditorMath.effectiveSpeedAdjustedDurationMs(
                        trimmedDurationMs = state.trimmedDurationMs.takeIf { it > 0L } ?: meta.durationMs,
                        speed = state.speed
                    ).coerceAtLeast(500L)
                    val musicItem = MediaItem.Builder()
                        .setUri(state.musicUri!!)
                        .setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(0L)
                                .setEndPositionMs(musicTargetDurationMs)
                                .build()
                        )
                        .build()
                    val musicProcessors = listOf<AudioProcessor>(VolumeGainAudioProcessor(state.musicVolume))
                    val musicEdited = EditedMediaItem.Builder(musicItem)
                        .setRemoveVideo(true)
                        .setEffects(Effects(musicProcessors, emptyList()))
                        .build()
                    val composition = Composition.Builder(
                        listOf(
                            EditedMediaItemSequence.Builder(listOf(mainEditedItem)).build(),
                            EditedMediaItemSequence.Builder(listOf(musicEdited)).build()
                        )
                    ).build()
                    runTransformer(
                        outputPath = tempOut.absolutePath,
                        composition = composition,
                        singleItem = null,
                        audioOnly = false,
                        onProgress = onProgress
                    )
                } else {
                    runTransformer(
                        outputPath = tempOut.absolutePath,
                        composition = null,
                        singleItem = mainEditedItem,
                        audioOnly = false,
                        onProgress = onProgress
                    )
                }

                val fileName = "WAQAS_Edit_${System.currentTimeMillis()}.mp4"
                val relPath = "Movies/WAQAS Editor/"
                val savedUri = withContext(Dispatchers.IO) {
                    writeOutputToMediaStore(
                        fileName = fileName,
                        mimeType = "video/mp4",
                        relativePath = relPath,
                        mode = EditorMode.VIDEO
                    ) { outStream ->
                        FileInputStream(tempOut).use { it.copyTo(outStream, 64 * 1024) }
                    }
                }
                EditorExportResult(
                    uri = savedUri,
                    displayPath = "$relPath$fileName",
                    mimeType = "video/mp4",
                    mode = EditorMode.VIDEO
                )
            } finally {
                runCatching { tempOut.delete() }
            }
        }
    }

    @OptIn(UnstableApi::class)
    suspend fun exportAudio(
        state: AudioEditState,
        onProgress: (Int) -> Unit
    ): Result<EditorExportResult> {
        val srcUri = state.sourceUri ?: return Result.failure(IllegalArgumentException("No audio or video selected."))
        return runCatching {
            val tempOut = File(appContext.cacheDir, "waqas_edit_audio_${System.currentTimeMillis()}.m4a")
            try {
                val clipBuilder = MediaItem.ClippingConfiguration.Builder()
                if (state.trimStartMs > 0L) clipBuilder.setStartPositionMs(state.trimStartMs)
                if (state.trimEndMs > 0L && state.durationMs > 0L && state.trimEndMs < state.durationMs) {
                    clipBuilder.setEndPositionMs(state.trimEndMs)
                }
                val item = MediaItem.Builder()
                    .setUri(srcUri)
                    .setClippingConfiguration(clipBuilder.build())
                    .build()

                val audioProcessors = mutableListOf<AudioProcessor>()
                if (state.speed != 1.0f) {
                    audioProcessors.add(SonicAudioProcessor().apply { setSpeed(state.speed.coerceIn(0.5f, 2.0f)) })
                }
                if (state.volume != 1.0f) {
                    audioProcessors.add(VolumeGainAudioProcessor(state.volume))
                }

                val edited = EditedMediaItem.Builder(item)
                    .setRemoveVideo(true)
                    .setEffects(Effects(audioProcessors, emptyList()))
                    .build()

                runTransformer(
                    outputPath = tempOut.absolutePath,
                    composition = null,
                    singleItem = edited,
                    audioOnly = true,
                    onProgress = onProgress
                )

                val fileName = "WAQAS_Audio_${System.currentTimeMillis()}.m4a"
                val relPath = "Music/WAQAS Editor/"
                val savedUri = withContext(Dispatchers.IO) {
                    writeOutputToMediaStore(
                        fileName = fileName,
                        mimeType = "audio/mp4",
                        relativePath = relPath,
                        mode = EditorMode.AUDIO
                    ) { outStream ->
                        FileInputStream(tempOut).use { it.copyTo(outStream, 64 * 1024) }
                    }
                }
                EditorExportResult(
                    uri = savedUri,
                    displayPath = "$relPath$fileName",
                    mimeType = "audio/mp4",
                    mode = EditorMode.AUDIO
                )
            } finally {
                runCatching { tempOut.delete() }
            }
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun runTransformer(
        outputPath: String,
        composition: Composition?,
        singleItem: EditedMediaItem?,
        audioOnly: Boolean,
        onProgress: (Int) -> Unit
    ) = suspendCancellableCoroutine<Unit> { cont ->
        mainHandler.post {
            val builder = Transformer.Builder(appContext)
            if (audioOnly) {
                builder.setAudioMimeType(MimeTypes.AUDIO_AAC)
            } else {
                builder.setVideoMimeType(MimeTypes.VIDEO_H264)
                builder.setAudioMimeType(MimeTypes.AUDIO_AAC)
            }
            val progressHolder = ProgressHolder()
            lateinit var pollRunnable: Runnable

            val transformer = builder.addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    mainHandler.removeCallbacks(pollRunnable)
                    activeTransformer = null
                    onProgress(100)
                    if (cont.isActive) cont.resume(Unit)
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    mainHandler.removeCallbacks(pollRunnable)
                    activeTransformer = null
                    if (cont.isActive) cont.resumeWithException(exportException)
                }
            }).build()

            pollRunnable = object : Runnable {
                override fun run() {
                    if (!cont.isActive) return
                    val state = transformer.getProgress(progressHolder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress(progressHolder.progress.coerceIn(0, 99))
                    }
                    mainHandler.postDelayed(this, 200L)
                }
            }

            activeTransformer = transformer
            cont.invokeOnCancellation {
                mainHandler.post {
                    mainHandler.removeCallbacks(pollRunnable)
                    runCatching { transformer.cancel() }
                    activeTransformer = null
                }
            }

            try {
                if (composition != null) {
                    transformer.start(composition, outputPath)
                } else {
                    transformer.start(singleItem!!, outputPath)
                }
                mainHandler.post(pollRunnable)
            } catch (t: Throwable) {
                mainHandler.removeCallbacks(pollRunnable)
                activeTransformer = null
                if (cont.isActive) cont.resumeWithException(t)
            }
        }
    }

    @OptIn(UnstableApi::class)
    private fun appendVideoColorEffects(
        videoEffects: MutableList<Effect>,
        filter: EditorFilterPreset,
        brightness: Float,
        contrast: Float,
        saturation: Float
    ) {
        if (filter.isGrayscale) {
            videoEffects.add(RgbFilter.createGrayscaleFilter())
        }
        val bScale = (1f + brightness + filter.brightnessOffset).coerceIn(0.3f, 1.8f)
        val rScale = (filter.redScale * bScale).coerceIn(0.2f, 2.0f)
        val gScale = (filter.greenScale * bScale).coerceIn(0.2f, 2.0f)
        val blScale = (filter.blueScale * bScale).coerceIn(0.2f, 2.0f)
        if (rScale != 1f || gScale != 1f || blScale != 1f) {
            videoEffects.add(
                RgbAdjustment.Builder()
                    .setRedScale(rScale)
                    .setGreenScale(gScale)
                    .setBlueScale(blScale)
                    .build()
            )
        }
        val contrastOffset = ((contrast - 1f) + filter.contrastDelta).coerceIn(-0.9f, 0.9f)
        if (contrastOffset != 0f) {
            videoEffects.add(Contrast(contrastOffset))
        }
        if (!filter.isGrayscale) {
            val effectiveSat = (filter.saturationFactor * saturation).coerceIn(0f, 2.0f)
            val satAdjust = ((effectiveSat - 1f) * 100f).coerceIn(-100f, 100f)
            if (satAdjust != 0f) {
                videoEffects.add(HslAdjustment.Builder().adjustSaturation(satAdjust).build())
            }
        }
    }

    private fun drawTextAndStickers(
        canvas: Canvas,
        width: Int,
        height: Int,
        textOverlay: EditorOverlayText,
        stickers: List<EditorSticker>
    ) {
        val baseUnit = minOf(width, height).toFloat()

        // Stickers
        val stickerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
        }
        stickers.forEach { sticker ->
            stickerPaint.textSize = (baseUnit * 0.14f * sticker.sizeScale).coerceIn(28f, 280f)
            val x = width * sticker.xFraction.coerceIn(0.08f, 0.92f)
            val y = height * sticker.yFraction.coerceIn(0.08f, 0.92f) + stickerPaint.textSize * 0.32f
            canvas.drawText(sticker.emoji, x, y, stickerPaint)
        }

        // Text overlay
        val label = textOverlay.text.trim()
        if (label.isNotEmpty()) {
            val textSizePx = (baseUnit * (textOverlay.fontSizeSp / 360f)).coerceIn(24f, 220f)
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = textOverlay.colorArgb.toInt()
                textSize = textSizePx
                textAlign = Paint.Align.CENTER
                isFakeBoldText = true
                setShadowLayer(6f, 0f, 2f, Color.argb(180, 0, 0, 0))
            }
            val lines = label.split("\n")
            val lineHeight = textSizePx * 1.25f
            val totalHeight = lineHeight * lines.size
            val cx = width * textOverlay.xFraction.coerceIn(0.1f, 0.9f)
            val cy = height * textOverlay.yFraction.coerceIn(0.1f, 0.9f)

            if (textOverlay.showPillBackground) {
                val maxLineWidth = lines.maxOfOrNull { textPaint.measureText(it) } ?: 0f
                val padH = textSizePx * 0.55f
                val padV = textSizePx * 0.30f
                val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(165, 0, 0, 0)
                }
                val rect = RectF(
                    cx - maxLineWidth / 2f - padH,
                    cy - totalHeight / 2f - padV,
                    cx + maxLineWidth / 2f + padH,
                    cy + totalHeight / 2f + padV
                )
                canvas.drawRoundRect(rect, textSizePx * 0.35f, textSizePx * 0.35f, bgPaint)
            }

            var baseline = cy - totalHeight / 2f + textSizePx * 0.92f
            lines.forEach { line ->
                canvas.drawText(line, cx, baseline, textPaint)
                baseline += lineHeight
            }
        }
    }

    private fun readExifRotation(uri: Uri): Int {
        return runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                val exif = ExifInterface(input)
                when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        }.getOrDefault(0)
    }

    fun readMediaDurationMs(uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    private data class VideoMeta(val width: Int, val height: Int, val durationMs: Long)

    private fun readVideoMetadata(uri: Uri): VideoMeta {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, uri)
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1080
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1920
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (rot % 180 != 0) VideoMeta(h, w, dur) else VideoMeta(w, h, dur)
        } catch (_: Throwable) {
            VideoMeta(1080, 1920, 0L)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun writeOutputToMediaStore(
        fileName: String,
        mimeType: String,
        relativePath: String,
        mode: EditorMode,
        writer: (java.io.OutputStream) -> Unit
    ): Uri {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = when (mode) {
                EditorMode.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                EditorMode.PHOTO -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                else -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val outUri = appContext.contentResolver.insert(collection, values)
                ?: throw IOException("Could not save output file to Gallery.")
            try {
                appContext.contentResolver.openOutputStream(outUri)?.use(writer)
                    ?: throw IOException("Unable to open output stream.")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                values.put(MediaStore.MediaColumns.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
                appContext.contentResolver.update(outUri, values, null, null)
                runCatching {
                    appContext.contentResolver.notifyChange(outUri, null)
                    appContext.contentResolver.notifyChange(collection, null)
                }
                outUri
            } catch (t: Throwable) {
                runCatching { appContext.contentResolver.delete(outUri, null, null) }
                throw t
            }
        } else {
            @Suppress("DEPRECATION")
            val dirRoot = Environment.getExternalStoragePublicDirectory(
                when (mode) {
                    EditorMode.VIDEO -> Environment.DIRECTORY_MOVIES
                    EditorMode.PHOTO -> Environment.DIRECTORY_PICTURES
                    else -> Environment.DIRECTORY_MUSIC
                }
            )
            val folder = File(dirRoot, "WAQAS Editor").apply { mkdirs() }
            val dest = File(folder, fileName)
            FileOutputStream(dest).use(writer)
            runCatching {
                MediaScannerConnection.scanFile(appContext, arrayOf(dest.absolutePath), arrayOf(mimeType), null)
            }
            Uri.fromFile(dest)
        }
    }
}

/**
 * Lightweight 16-bit PCM volume multiplier for Media3 Transformer audio mixing/gain control.
 */
@OptIn(UnstableApi::class)
private class VolumeGainAudioProcessor(volume: Float) : BaseAudioProcessor() {

    private val gain = volume.coerceIn(0f, 1.5f)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return if (inputAudioFormat.encoding == androidx.media3.common.C.ENCODING_PCM_16BIT) {
            inputAudioFormat
        } else {
            AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val out = replaceOutputBuffer(remaining)
        while (inputBuffer.hasRemaining()) {
            val sample = inputBuffer.short.toFloat() * gain
            val clamped = sample.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            out.putShort(clamped)
        }
        out.flip()
    }
}
