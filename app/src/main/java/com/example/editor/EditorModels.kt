package com.example.editor

import android.net.Uri
import java.util.Locale
import kotlin.math.roundToInt

enum class EditorMode(val label: String) {
    HUB("Editor"),
    VIDEO("Video"),
    PHOTO("Photo"),
    AUDIO("Audio")
}

enum class EditorTool(val label: String) {
    CANVAS("Canvas"),
    TRIM("Trim"),
    MUSIC("Music"),
    FILTER("Filter"),
    ADJUST("Adjust"),
    SPEED("Speed"),
    TEXT("Text"),
    STICKER("Sticker"),
    ROTATE("Rotate")
}

enum class PhotoTool(val label: String) {
    RATIO("Ratio"),
    FILTER("Filter"),
    ADJUST("Adjust"),
    TEXT("Text"),
    STICKER("Sticker"),
    ROTATE("Rotate")
}

enum class EditorAspectRatio(
    val label: String,
    val ratio: Float? // null = Original
) {
    ORIGINAL("Original", null),
    REELS_9_16("9:16", 9f / 16f),
    SQUARE_1_1("1:1", 1f),
    PORTRAIT_4_5("4:5", 4f / 5f),
    YOUTUBE_16_9("16:9", 16f / 9f)
}

enum class EditorFilterPreset(
    val label: String,
    val redScale: Float = 1f,
    val greenScale: Float = 1f,
    val blueScale: Float = 1f,
    val contrastDelta: Float = 0f,     // -0.5 .. +0.5
    val saturationFactor: Float = 1f,  // 0 .. 2
    val brightnessOffset: Float = 0f,  // -0.5 .. +0.5
    val isGrayscale: Boolean = false
) {
    ORIGINAL("Original"),
    VIVID("Vivid", contrastDelta = 0.18f, saturationFactor = 1.38f),
    WARM("Warm", redScale = 1.14f, greenScale = 1.03f, blueScale = 0.84f, saturationFactor = 1.12f),
    COOL("Cool", redScale = 0.85f, greenScale = 0.99f, blueScale = 1.16f, contrastDelta = 0.08f),
    BW("B&W", contrastDelta = 0.14f, saturationFactor = 0f, isGrayscale = true),
    CINEMA("Cinema", redScale = 1.05f, greenScale = 1.0f, blueScale = 0.90f, contrastDelta = 0.24f, saturationFactor = 0.80f),
    VINTAGE("Vintage", redScale = 1.14f, greenScale = 1.02f, blueScale = 0.76f, contrastDelta = -0.06f, saturationFactor = 0.72f, brightnessOffset = 0.03f),
    FADE("Fade", contrastDelta = -0.22f, saturationFactor = 0.78f, brightnessOffset = 0.10f)
}

enum class EditorExportQuality(val label: String, val maxDimension: Int) {
    HD_720("720p", 1280),
    FHD_1080("1080p", 1920),
    ORIGINAL("Original", 0)
}

enum class OverlayVerticalPos(val label: String, val yFraction: Float) {
    TOP("Top", 0.16f),
    CENTER("Center", 0.50f),
    BOTTOM("Bottom", 0.82f)
}

data class EditorOverlayText(
    val id: String = "main_text",
    val text: String = "",
    val colorArgb: Long = 0xFFFFFFFFL,
    val fontSizeSp: Float = 28f,
    val showPillBackground: Boolean = true,
    val yFraction: Float = 0.80f,
    val xFraction: Float = 0.50f
)

data class EditorSticker(
    val id: String,
    val emoji: String,
    val sizeScale: Float = 1.0f,
    val xFraction: Float = 0.50f,
    val yFraction: Float = 0.35f
)

data class VideoEditState(
    val sourceUri: Uri? = null,
    val sourceName: String = "",
    val durationMs: Long = 0L,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 0L,
    val aspectRatio: EditorAspectRatio = EditorAspectRatio.ORIGINAL,
    val canvasColorArgb: Long = 0xFF000000L,
    val filter: EditorFilterPreset = EditorFilterPreset.ORIGINAL,
    val brightness: Float = 0f,      // -0.4 .. +0.4
    val contrast: Float = 1f,        // 0.6 .. 1.6
    val saturation: Float = 1f,      // 0.0 .. 2.0
    val speed: Float = 1.0f,         // 0.5 .. 2.0
    val rotationDegrees: Int = 0,    // 0, 90, 180, 270
    val flipHorizontal: Boolean = false,
    val originalVolume: Float = 1f,  // 0.0 .. 1.0
    val isOriginalMuted: Boolean = false,
    val musicUri: Uri? = null,
    val musicName: String = "",
    val musicVolume: Float = 0.7f,   // 0.0 .. 1.0
    val textOverlay: EditorOverlayText = EditorOverlayText(),
    val stickers: List<EditorSticker> = emptyList(),
    val quality: EditorExportQuality = EditorExportQuality.FHD_1080
) {
    val trimmedDurationMs: Long
        get() = (trimEndMs.coerceAtLeast(trimStartMs) - trimStartMs).coerceAtLeast(0L)
}

data class PhotoEditState(
    val sourceUri: Uri? = null,
    val sourceName: String = "",
    val aspectRatio: EditorAspectRatio = EditorAspectRatio.ORIGINAL,
    val canvasColorArgb: Long = 0xFF000000L,
    val framePaddingFraction: Float = 0f, // 0f .. 0.14f
    val filter: EditorFilterPreset = EditorFilterPreset.ORIGINAL,
    val brightness: Float = 0f,           // -0.4 .. +0.4
    val contrast: Float = 1f,             // 0.6 .. 1.6
    val saturation: Float = 1f,           // 0.0 .. 2.0
    val rotationDegrees: Int = 0,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val textOverlay: EditorOverlayText = EditorOverlayText(),
    val stickers: List<EditorSticker> = emptyList()
)

data class AudioEditState(
    val sourceUri: Uri? = null,
    val sourceName: String = "",
    val isExtractedFromVideo: Boolean = false,
    val durationMs: Long = 0L,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 0L,
    val speed: Float = 1.0f,
    val volume: Float = 1.0f
) {
    val trimmedDurationMs: Long
        get() = (trimEndMs.coerceAtLeast(trimStartMs) - trimStartMs).coerceAtLeast(0L)
}

data class EditorExportResult(
    val uri: Uri,
    val displayPath: String,
    val mimeType: String,
    val mode: EditorMode
)

sealed class EditorExportStatus {
    data object Idle : EditorExportStatus()
    data class Exporting(val progressPercent: Int, val label: String) : EditorExportStatus()
    data class Success(val result: EditorExportResult) : EditorExportStatus()
    data class Error(val message: String) : EditorExportStatus()
}

object EditorPalette {
    val CANVAS_COLORS = listOf(
        0xFF000000L,
        0xFFFFFFFFL,
        0xFF0D1B2AL,
        0xFF2B193DL,
        0xFF5C162EL,
        0xFF0F3D2EL,
        0xFF3D2B1FL,
        0xFF1F2937L
    )

    val TEXT_COLORS = listOf(
        0xFFFFFFFFL,
        0xFF000000L,
        0xFF00E5FFL,
        0xFFFFD54FL,
        0xFFFF5A5FL,
        0xFF25D366L,
        0xFFE040FBL,
        0xFFFF8A65L
    )

    val STICKER_EMOJIS = listOf(
        "🔥", "❤️", "😂", "✨", "⭐", "🎵",
        "👍", "🎉", "💯", "😍", "🎬", "👑",
        "💎", "⚡", "🌟", "🎶"
    )

    val SPEED_PRESETS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
}

object EditorMath {

    fun formatTimestamp(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val totalSeconds = safe / 1000L
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        val tenths = (safe % 1000L) / 100L
        return if (minutes >= 60L) {
            val hours = minutes / 60L
            val remMin = minutes % 60L
            String.format(Locale.US, "%d:%02d:%02d", hours, remMin, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, tenths)
        }
    }

    fun clampTrimRange(startMs: Long, endMs: Long, durationMs: Long, minDurationMs: Long = 500L): Pair<Long, Long> {
        if (durationMs <= 0L) return 0L to 0L
        val safeMin = minDurationMs.coerceAtMost(durationMs)
        val clampedStart = startMs.coerceIn(0L, (durationMs - safeMin).coerceAtLeast(0L))
        val clampedEnd = endMs.coerceIn(clampedStart + safeMin, durationMs)
        return clampedStart to clampedEnd
    }

    /**
     * Computes target output canvas dimensions for aspect ratio + optional maxDimension cap.
     * Guarantees even integer sizes for hardware video codecs.
     */
    fun computeCanvasSize(
        srcWidth: Int,
        srcHeight: Int,
        aspectRatio: EditorAspectRatio,
        maxDimension: Int = 2048
    ): Pair<Int, Int> {
        val safeW = srcWidth.coerceAtLeast(16)
        val safeH = srcHeight.coerceAtLeast(16)
        val targetRatio = aspectRatio.ratio ?: (safeW.toFloat() / safeH.toFloat())

        var outW: Float
        var outH: Float
        if (targetRatio >= safeW.toFloat() / safeH.toFloat()) {
            outH = safeH.toFloat()
            outW = outH * targetRatio
        } else {
            outW = safeW.toFloat()
            outH = outW / targetRatio
        }

        if (maxDimension > 0) {
            val largest = maxOf(outW, outH)
            if (largest > maxDimension) {
                val scale = maxDimension / largest
                outW *= scale
                outH *= scale
            }
        }

        val evenW = ((outW.roundToInt() / 2) * 2).coerceAtLeast(16)
        val evenH = ((outH.roundToInt() / 2) * 2).coerceAtLeast(16)
        return evenW to evenH
    }

    /**
     * Builds a 4x5 Android ColorMatrix float array combining preset filter + manual sliders.
     */
    fun buildColorMatrixValues(
        filter: EditorFilterPreset,
        brightness: Float,
        contrast: Float,
        saturation: Float
    ): FloatArray {
        val effectiveSat = (filter.saturationFactor * saturation).let {
            if (filter.isGrayscale) 0f else it.coerceIn(0f, 2.5f)
        }
        val effectiveContrast = (contrast + filter.contrastDelta).coerceIn(0.4f, 2.0f)
        val effectiveBrightness = (brightness + filter.brightnessOffset).coerceIn(-0.6f, 0.6f) * 255f
        val contrastTranslate = 128f * (1f - effectiveContrast)

        // Saturation matrix weights (Rec. 709 / Android ColorMatrix luminance)
        val invSat = 1f - effectiveSat
        val rW = 0.213f * invSat
        val gW = 0.715f * invSat
        val bW = 0.072f * invSat

        val satMatrix = floatArrayOf(
            rW + effectiveSat, gW, bW, 0f, 0f,
            rW, gW + effectiveSat, bW, 0f, 0f,
            rW, gW, bW + effectiveSat, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )

        // Apply per-channel tint scales + contrast + brightness offset
        val rs = filter.redScale * effectiveContrast
        val gs = filter.greenScale * effectiveContrast
        val bs = filter.blueScale * effectiveContrast
        val offset = contrastTranslate + effectiveBrightness

        return floatArrayOf(
            satMatrix[0] * rs, satMatrix[1] * rs, satMatrix[2] * rs, 0f, offset,
            satMatrix[5] * gs, satMatrix[6] * gs, satMatrix[7] * gs, 0f, offset,
            satMatrix[10] * bs, satMatrix[11] * bs, satMatrix[12] * bs, 0f, offset,
            0f, 0f, 0f, 1f, 0f
        )
    }

    fun normalizeRotation(deg: Int): Int {
        val mod = deg % 360
        return if (mod < 0) mod + 360 else mod
    }

    fun effectiveSpeedAdjustedDurationMs(trimmedDurationMs: Long, speed: Float): Long {
        val safeSpeed = speed.coerceIn(0.25f, 4.0f)
        return (trimmedDurationMs / safeSpeed).toLong().coerceAtLeast(0L)
    }
}
