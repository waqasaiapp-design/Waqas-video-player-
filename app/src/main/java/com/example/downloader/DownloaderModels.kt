package com.example.downloader

enum class DownloaderPlatform(
    val label: String,
    val hostHints: List<String>,
    val officialUrl: String,
    val policyNote: String
) {
    YOUTUBE(
        label = "YouTube",
        hostHints = listOf("youtube.com", "www.youtube.com", "youtu.be", "m.youtube.com", "youtube-nocookie.com"),
        officialUrl = "https://www.youtube.com",
        policyNote = "YouTube does not expose direct third-party MP4/WebM downloads under its Terms of Service and DRM. Public video details are verified via YouTube oEmbed; use offline downloads inside the official YouTube app, or paste an authorized direct MP4/WebM file URL you own."
    ),
    TIKTOK(
        label = "TikTok",
        hostHints = listOf("tiktok.com", "www.tiktok.com", "m.tiktok.com", "vm.tiktok.com", "vt.tiktok.com"),
        officialUrl = "https://www.tiktok.com",
        policyNote = "TikTok allows saving only when the creator enables downloads inside the official TikTok app. Redirects and public video info are checked via TikTok oEmbed; unauthorized scraping or watermark removal is not performed."
    ),
    FACEBOOK(
        label = "Facebook",
        hostHints = listOf("facebook.com", "www.facebook.com", "m.facebook.com", "web.facebook.com", "fb.watch", "fb.com"),
        officialUrl = "https://www.facebook.com",
        policyNote = "Facebook restricts third-party downloading of private or protected videos. Redirects are resolved to check availability; paste a direct authorized MP4 URL provided by the content owner to save directly."
    ),
    INSTAGRAM(
        label = "Instagram",
        hostHints = listOf("instagram.com", "www.instagram.com", "instagr.am"),
        officialUrl = "https://www.instagram.com",
        policyNote = "Instagram restricts unauthorized downloading of Reels, Stories, and posts. Only direct authorized media URLs can be saved locally."
    ),
    DIRECT(
        label = "Direct URL",
        hostHints = emptyList(),
        officialUrl = "",
        policyNote = "Supports direct, authorized HTTP/HTTPS media links (MP4, WebM, MOV, MKV, M4V, 3GP, MP3, M4A, WAV, FLAC, OGG) with real progress, speed, retry, and pause/resume when the server supports byte ranges."
    )
}

enum class DownloaderTab {
    HOME,
    ACTIVE,
    COMPLETED,
    HISTORY,
    SETTINGS
}

enum class DownloadSaveLocation(val label: String, val subFolder: String) {
    MOVIES("Movies / WAQAS VIDEO DOWNLOADS", "WAQAS VIDEO DOWNLOADS"),
    DOWNLOADS("Downloads / WAQAS VIDEO DOWNLOADS", "WAQAS VIDEO DOWNLOADS")
}

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class DownloadFormatOption(
    val id: String,
    val url: String,
    val label: String,
    val resolutionLabel: String,
    val formatLabel: String,
    val mimeType: String,
    val isAudioOnly: Boolean,
    val sizeBytes: Long,
    val supportsRangeResume: Boolean
)

sealed class LinkInspectionResult {
    data class Downloadable(
        val platform: DownloaderPlatform,
        val originalUrl: String,
        val resolvedUrl: String = originalUrl,
        val suggestedFileName: String,
        val options: List<DownloadFormatOption>
    ) : LinkInspectionResult()

    data class RestrictedByPlatform(
        val platform: DownloaderPlatform,
        val originalUrl: String,
        val resolvedUrl: String = originalUrl,
        val reason: String,
        val title: String? = null,
        val authorName: String? = null,
        val thumbnailUrl: String? = null,
        val httpStatus: Int? = null,
        val isVerifiedAvailable: Boolean = false
    ) : LinkInspectionResult()

    data class Error(
        val originalUrl: String,
        val message: String,
        val httpStatus: Int? = null
    ) : LinkInspectionResult()
}

data class DownloadSettings(
    val defaultLocation: DownloadSaveLocation = DownloadSaveLocation.MOVIES,
    val maxConcurrentDownloads: Int = 2,
    val wifiOnlyHint: Boolean = false,
    val autoScanToLibrary: Boolean = true
)

data class StorageStatus(
    val freeBytes: Long = 0L,
    val totalBytes: Long = 0L
) {
    val hasLowSpace: Boolean get() = freeBytes in 1L..(100L * 1024L * 1024L)
}
