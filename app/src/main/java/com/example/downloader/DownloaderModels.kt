package com.example.downloader

import com.example.data.db.DownloadEntity
import java.util.Locale

enum class SocialPlatform(
    val displayName: String,
    val homeUrl: String,
    val accentHex: Long
) {
    YOUTUBE("YouTube", "https://m.youtube.com/", 0xFFFF2D2D),
    TIKTOK("TikTok", "https://www.tiktok.com/", 0xFF00F2EA),
    FACEBOOK("Facebook", "https://m.facebook.com/", 0xFF1877F2),
    INSTAGRAM("Instagram", "https://www.instagram.com/", 0xFFE1306C),
    DIRECT("Direct Link", "", 0xFF00E5FF),
    WEB("Web Page", "", 0xFF3B82F6);

    companion object {
        fun fromStored(value: String): SocialPlatform =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: WEB
    }
}

enum class MediaKind {
    VIDEO,
    PHOTO,
    AUDIO
}

enum class DownloadTaskStatus {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED;

    val isActive: Boolean
        get() = this == QUEUED || this == DOWNLOADING

    val isFinished: Boolean
        get() = this == COMPLETED || this == FAILED || this == CANCELLED

    companion object {
        fun fromStored(value: String): DownloadTaskStatus =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: QUEUED
    }
}

enum class DownloaderTab(val label: String) {
    HOME("Home"),
    BROWSER("Browser"),
    STATUS("Status"),
    DOWNLOADS("Downloads")
}

enum class DownloadFilter(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    VIDEOS("Videos"),
    PHOTOS("Photos")
}

data class DownloadableMedia(
    val id: String,
    val title: String,
    val mediaUrl: String,
    val thumbnailUrl: String = "",
    val mimeType: String,
    val qualityLabel: String,
    val formatLabel: String,
    val kind: MediaKind,
    val sizeBytesEstimate: Long = -1L,
    val headers: Map<String, String> = emptyMap(),
    val platform: SocialPlatform = SocialPlatform.DIRECT,
    val pageUrl: String = "",
    val audioCompanionUrl: String? = null,
    val audioCompanionMime: String? = null
)

sealed interface ResolveResult {
    data class Success(
        val pageTitle: String,
        val author: String = "",
        val thumbnailUrl: String = "",
        val platform: SocialPlatform,
        val pageUrl: String,
        val items: List<DownloadableMedia>,
        val note: String? = null
    ) : ResolveResult

    data class NeedsBrowser(
        val url: String,
        val platform: SocialPlatform,
        val title: String = "",
        val thumbnailUrl: String = "",
        val reason: String
    ) : ResolveResult

    data class Error(
        val message: String,
        val targetUrl: String? = null,
        val platform: SocialPlatform = SocialPlatform.WEB
    ) : ResolveResult
}

data class DownloadTask(
    val id: String,
    val sourceUrl: String,
    val originalPageUrl: String,
    val platform: SocialPlatform,
    val fileName: String,
    val mimeType: String,
    val formatLabel: String,
    val qualityLabel: String,
    val kind: MediaKind,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val supportsRangeResume: Boolean,
    val status: DownloadTaskStatus,
    val speedBytesPerSec: Long,
    val etaSeconds: Long,
    val savedUriString: String,
    val savedAbsolutePath: String,
    val errorMessage: String?,
    val createdAtMs: Long,
    val updatedAtMs: Long
) {
    val progressFraction: Float
        get() = when {
            status == DownloadTaskStatus.COMPLETED -> 1f
            totalBytes > 0L -> (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
}

data class DownloadCompletedEvent(
    val id: String,
    val fileName: String,
    val kind: MediaKind,
    val savedUriString: String
)

fun DownloadEntity.toTask(): DownloadTask {
    val inferredKind = when {
        mimeType.startsWith("image/", ignoreCase = true) ||
            formatLabel.equals("PHOTO", ignoreCase = true) ||
            fileName.substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "avif") ->
            MediaKind.PHOTO
        isAudioOnly || mimeType.startsWith("audio/", ignoreCase = true) ->
            MediaKind.AUDIO
        else -> MediaKind.VIDEO
    }
    return DownloadTask(
        id = id,
        sourceUrl = sourceUrl,
        originalPageUrl = originalPageUrl,
        platform = SocialPlatform.fromStored(platform),
        fileName = fileName,
        mimeType = mimeType,
        formatLabel = formatLabel,
        qualityLabel = qualityLabel,
        kind = inferredKind,
        totalBytes = totalBytes,
        downloadedBytes = downloadedBytes,
        supportsRangeResume = supportsRangeResume,
        status = DownloadTaskStatus.fromStored(status),
        speedBytesPerSec = speedBytesPerSec,
        etaSeconds = etaSeconds,
        savedUriString = savedUriString,
        savedAbsolutePath = savedAbsolutePath,
        errorMessage = errorMessage,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs
    )
}

fun formatByteSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB")
    var value = bytes.toDouble()
    var unitIdx = 0
    while (value >= 1024.0 && unitIdx < units.lastIndex) {
        value /= 1024.0
        unitIdx++
    }
    return if (unitIdx == 0) {
        "${bytes} B"
    } else {
        String.format(Locale.US, "%.1f %s", value, units[unitIdx])
    }
}

fun formatSpeed(bytesPerSec: Long): String {
    if (bytesPerSec <= 0L) return ""
    return "${formatByteSize(bytesPerSec)}/s"
}

fun formatEta(seconds: Long): String {
    if (seconds < 0L) return ""
    return when {
        seconds < 60L -> "${seconds}s left"
        seconds < 3600L -> "${seconds / 60L}m ${seconds % 60L}s left"
        else -> "${seconds / 3600L}h ${(seconds % 3600L) / 60L}m left"
    }
}
