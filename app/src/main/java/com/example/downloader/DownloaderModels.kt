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
        policyNote = "YouTube does not expose direct third-party MP4/WebM downloads under its Terms of Service and DRM. Public video details are checked via YouTube oEmbed; use offline downloads inside the official YouTube app, or paste an authorized direct MP4/WebM file URL you own."
    ),
    TIKTOK(
        label = "TikTok",
        hostHints = listOf(
            "tiktok.com", "www.tiktok.com", "m.tiktok.com", "vm.tiktok.com", "vt.tiktok.com",
            "tiktokcdn.com", "tiktokcdn-us.com", "tiktokv.com"
        ),
        officialUrl = "https://www.tiktok.com",
        policyNote = "Share links (vt.tiktok.com, vm.tiktok.com, tiktok.com/@user/video/...) are resolved and checked via TikTok oEmbed and authorized public media headers. When a creator-authorized direct MP4 URL is provided, it downloads to Movies/WAQAS VIDEO DOWNLOADS. TikTok does not expose creator download permissions or direct MP4 URLs to third-party apps; use Save inside the official TikTok app when enabled by the creator."
    ),
    FACEBOOK(
        label = "Facebook",
        hostHints = listOf(
            "facebook.com", "www.facebook.com", "m.facebook.com", "web.facebook.com",
            "fb.watch", "fb.com", "l.facebook.com", "lm.facebook.com", "fbcdn.net"
        ),
        officialUrl = "https://www.facebook.com",
        policyNote = "Share links (fb.watch, facebook.com/share/r/, /reel/, /watch/) and l.facebook.com wrappers are resolved and inspected for authorized MP4 headers or publicly declared og:video URLs. Login-protected, private, or restricted videos are never bypassed; when an authorized direct MP4 URL is available, it downloads straight to Movies/WAQAS VIDEO DOWNLOADS."
    ),
    INSTAGRAM(
        label = "Instagram",
        hostHints = listOf("instagram.com", "www.instagram.com", "instagr.am"),
        officialUrl = "https://www.instagram.com",
        policyNote = "Instagram restricts unauthorized downloading of Reels, Stories, and posts. Redirects and authorized public media headers are checked; only direct authorized media URLs can be saved locally."
    ),
    DIRECT(
        label = "Direct URL",
        hostHints = emptyList(),
        officialUrl = "",
        policyNote = "Supports direct, authorized HTTP/HTTPS media links (MP4, WebM, MOV, MKV, M4V, 3GP, MP3, M4A, WAV, FLAC, OGG) with real progress, percentage, speed, pause/resume (byte ranges), retry, and MediaStore saving to Movies/WAQAS VIDEO DOWNLOADS."
    )
}

enum class LinkContentKind(val label: String) {
    DIRECT_MEDIA("Direct Media File"),
    FACEBOOK_REEL("Facebook Reel"),
    FACEBOOK_VIDEO("Facebook Video"),
    FACEBOOK_SHARE_LINK("Facebook Share Link"),
    TIKTOK_VIDEO("TikTok Video"),
    TIKTOK_PHOTO("TikTok Photo Post"),
    TIKTOK_SHARE_LINK("TikTok Share Link"),
    YOUTUBE_VIDEO("YouTube Video"),
    INSTAGRAM_MEDIA("Instagram Post/Reel"),
    STREAMING_MANIFEST("Streaming Manifest (HLS/DASH)"),
    WEB_PAGE("Web Page"),
    UNKNOWN("Unknown")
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
        val options: List<DownloadFormatOption>,
        val title: String? = null,
        val authorName: String? = null,
        val thumbnailUrl: String? = null,
        val contentKind: LinkContentKind = LinkContentKind.DIRECT_MEDIA,
        val httpStatus: Int? = null,
        val contentType: String = "",
        val redirectHops: Int = 0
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
        val isVerifiedAvailable: Boolean = false,
        val contentKind: LinkContentKind = LinkContentKind.WEB_PAGE,
        val contentType: String = "",
        val loginRequired: Boolean = false,
        val redirectHops: Int = 0,
        val diagnostics: String = ""
    ) : LinkInspectionResult()

    data class Error(
        val originalUrl: String,
        val message: String,
        val httpStatus: Int? = null,
        val resolvedUrl: String = originalUrl,
        val contentKind: LinkContentKind = LinkContentKind.UNKNOWN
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
