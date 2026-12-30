package com.example.downloader

import com.example.data.db.DownloadEntity

enum class DownloadPlatform(val displayName: String, val dbKey: String) {
    TIKTOK("TikTok", "TIKTOK"),
    FACEBOOK("Facebook", "FACEBOOK"),
    INSTAGRAM_VIDEO("Instagram Video", "INSTAGRAM"),
    YOUTUBE("YouTube", "YOUTUBE"),
    INSTAGRAM_PHOTO("Instagram Photos", "INSTAGRAM_PHOTO"),
    DIRECT_VIDEO("Direct Video URL", "DIRECT"),
    DIRECT_IMAGE("Direct Image URL", "IMAGE_DIRECT"),
    OTHER("Unknown Link", "OTHER");

    companion object {
        fun fromDbKey(key: String): DownloadPlatform {
            return entries.firstOrNull { it.dbKey.equals(key, ignoreCase = true) } ?: OTHER
        }
    }
}

enum class DownloadStatus(val dbKey: String) {
    QUEUED("QUEUED"),
    DOWNLOADING("DOWNLOADING"),
    PAUSED("PAUSED"),
    COMPLETED("COMPLETED"),
    FAILED("FAILED"),
    CANCELLED("CANCELLED");

    companion object {
        fun fromDbKey(key: String): DownloadStatus {
            return entries.firstOrNull { it.dbKey.equals(key, ignoreCase = true) } ?: FAILED
        }
    }
}

enum class DownloadMediaKind {
    VIDEO,
    IMAGE,
    UNSUPPORTED
}

enum class DownloaderTab(val label: String) {
    HOME("Home"),
    ACTIVE("Active"),
    VIDEOS("Videos"),
    PHOTOS("IG Photos"),
    HISTORY("History"),
    SETTINGS("Settings")
}

data class LinkInspectionResult(
    val inputUrl: String,
    val resolvedUrl: String,
    val platform: DownloadPlatform,
    val mediaKind: DownloadMediaKind,
    val canDownloadDirectly: Boolean,
    val title: String,
    val author: String = "",
    val fileName: String = "",
    val mimeType: String = "",
    val formatLabel: String = "",
    val resolutionLabel: String = "",
    val contentLengthBytes: Long = -1L,
    val supportsRangeResume: Boolean = false,
    val thumbnailUrl: String? = null,
    val statusTitle: String,
    val message: String,
    val officialAppPackage: String? = null,
    val officialAppLabel: String? = null
)

data class DownloaderSettings(
    val wifiOnly: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val autoRefreshGallery: Boolean = true,
    val maxConcurrentDownloads: Int = 2
)

data class DownloadRecord(
    val id: String,
    val sourceUrl: String,
    val originalPageUrl: String,
    val platform: DownloadPlatform,
    val fileName: String,
    val mimeType: String,
    val formatLabel: String,
    val qualityLabel: String,
    val isImage: Boolean,
    val saveLocation: String, // MOVIES or PICTURES
    val totalBytes: Long,
    val downloadedBytes: Long,
    val supportsRangeResume: Boolean,
    val status: DownloadStatus,
    val speedBytesPerSec: Long,
    val etaSeconds: Long,
    val savedUriString: String,
    val savedAbsolutePath: String,
    val errorMessage: String?,
    val createdAtMs: Long,
    val updatedAtMs: Long
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) {
            (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else if (status == DownloadStatus.COMPLETED) {
            1f
        } else {
            0f
        }

    val progressPercent: Int
        get() = (progressFraction * 100f).toInt().coerceIn(0, 100)

    val isActive: Boolean
        get() = status == DownloadStatus.QUEUED ||
            status == DownloadStatus.DOWNLOADING ||
            status == DownloadStatus.PAUSED
}

fun DownloadEntity.toRecord(): DownloadRecord = DownloadRecord(
    id = id,
    sourceUrl = sourceUrl,
    originalPageUrl = originalPageUrl,
    platform = DownloadPlatform.fromDbKey(platform),
    fileName = fileName,
    mimeType = mimeType,
    formatLabel = formatLabel,
    qualityLabel = qualityLabel,
    isImage = mimeType.startsWith("image/", ignoreCase = true) ||
        saveLocation.equals("PICTURES", ignoreCase = true) ||
        platform.equals("INSTAGRAM_PHOTO", ignoreCase = true) ||
        platform.equals("IMAGE_DIRECT", ignoreCase = true),
    saveLocation = saveLocation,
    totalBytes = totalBytes,
    downloadedBytes = downloadedBytes,
    supportsRangeResume = supportsRangeResume,
    status = DownloadStatus.fromDbKey(status),
    speedBytesPerSec = speedBytesPerSec,
    etaSeconds = etaSeconds,
    savedUriString = savedUriString,
    savedAbsolutePath = savedAbsolutePath,
    errorMessage = errorMessage,
    createdAtMs = createdAtMs,
    updatedAtMs = updatedAtMs
)

fun formatByteSize(bytes: Long): String {
    if (bytes <= 0L) return "Unknown"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format(java.util.Locale.US, "%.2f GB", bytes / gb)
        bytes >= mb -> String.format(java.util.Locale.US, "%.1f MB", bytes / mb)
        bytes >= kb -> String.format(java.util.Locale.US, "%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}

fun formatSpeed(bytesPerSec: Long): String {
    if (bytesPerSec <= 0L) return ""
    return "${formatByteSize(bytesPerSec)}/s"
}

fun formatEta(seconds: Long): String {
    if (seconds < 0L) return ""
    val m = seconds / 60L
    val s = seconds % 60L
    return when {
        m >= 60L -> "${m / 60L}h ${m % 60L}m left"
        m > 0L -> "${m}m ${s}s left"
        else -> "${s}s left"
    }
}
