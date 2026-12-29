package com.example.downloader

import android.net.Uri
import android.webkit.MimeTypeMap
import com.example.share.ShareCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Compliant URL validator, redirect resolver & metadata verifier:
 * 1. Extracts & normalizes HTTP/HTTPS URLs (including Shorts, youtu.be, vt.tiktok.com, fb.watch, share links).
 * 2. Resolves real HTTP redirects (301/302/303/307/308, max 6 hops) before deciding availability.
 * 3. Probes real server headers (Content-Type, Content-Length, Accept-Ranges, Content-Disposition):
 *    - If the resolved URL is a direct authorized media file -> returns Downloadable.
 *    - If HTTP 404/410 -> returns Error ("unavailable or expired").
 *    - If HTTP 401/403 -> returns Error/Restricted with exact access reason.
 * 4. For public YouTube & TikTok links, queries ONLY official public oEmbed APIs to verify availability
 *    and show real video title, creator name & thumbnail (never scrapes, never bypasses DRM/watermarks/login).
 */
object LinkInspector {

    private val videoExtensions = setOf("mp4", "webm", "mov", "mkv", "m4v", "3gp", "avi", "ts")
    private val audioExtensions = setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus")
    private val urlRegex = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private const val MAX_REDIRECTS = 6
    private const val USER_AGENT = "WaqasVideoPlayer/1.3"

    fun extractNormalizedUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        val match = urlRegex.find(trimmed)?.value?.trimEnd('.', ',', ';', ')', ']')
        if (match != null) return match
        if (!trimmed.contains(' ') && trimmed.contains('.') && !trimmed.contains("://")) {
            return "https://$trimmed"
        }
        return trimmed
    }

    fun detectPlatform(url: String): DownloaderPlatform {
        val host = runCatching { Uri.parse(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return DownloaderPlatform.entries.firstOrNull { platform ->
            platform != DownloaderPlatform.DIRECT &&
                platform.hostHints.any { host == it || host.endsWith(".$it") }
        } ?: DownloaderPlatform.DIRECT
    }

    fun normalizePlatformUrl(url: String, platform: DownloaderPlatform): String {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return url
        return when (platform) {
            DownloaderPlatform.YOUTUBE -> {
                val host = uri.host?.lowercase().orEmpty()
                val segments = uri.pathSegments
                when {
                    host == "youtu.be" && segments.isNotEmpty() -> {
                        "https://www.youtube.com/watch?v=${segments.first()}"
                    }
                    segments.size >= 2 && segments[0].equals("shorts", ignoreCase = true) -> {
                        "https://www.youtube.com/watch?v=${segments[1]}"
                    }
                    segments.size >= 2 && segments[0].equals("embed", ignoreCase = true) -> {
                        "https://www.youtube.com/watch?v=${segments[1]}"
                    }
                    else -> url
                }
            }
            else -> url
        }
    }

    private data class ProbeResult(
        val finalUrl: String,
        val statusCode: Int,
        val contentType: String,
        val contentLength: Long,
        val acceptRanges: Boolean,
        val disposition: String
    )

    private data class OEmbedInfo(
        val title: String?,
        val authorName: String?,
        val thumbnailUrl: String?,
        val statusCode: Int
    )

    suspend fun inspectUrl(rawUrl: String): LinkInspectionResult = withContext(Dispatchers.IO) {
        val extracted = extractNormalizedUrl(rawUrl)
        if (extracted.isBlank()) {
            return@withContext LinkInspectionResult.Error(
                extracted,
                "Please paste a valid HTTP or HTTPS video/audio link."
            )
        }
        val parsed = runCatching { Uri.parse(extracted) }.getOrNull()
        val scheme = parsed?.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") {
            return@withContext LinkInspectionResult.Error(
                extracted,
                "Only http:// and https:// links are supported."
            )
        }
        val host = parsed?.host.orEmpty()
        if (host.isBlank() || !host.contains('.')) {
            return@withContext LinkInspectionResult.Error(
                extracted,
                "Invalid URL: missing a valid domain name."
            )
        }

        val initialPlatform = detectPlatform(extracted)

        // Step 1: Always follow safe HTTP redirects & probe actual server headers first
        // (resolves vt.tiktok.com, vm.tiktok.com, fb.watch, facebook.com/share/r/, youtu.be, etc.)
        val probe = runCatching { probeWithRedirects(extracted) }.getOrElse { err ->
            // Network/DNS error — report clearly with Retry option instead of a false restriction message
            return@withContext LinkInspectionResult.Error(
                extracted,
                "Network error while checking link: ${err.localizedMessage ?: "unable to reach server"}."
            )
        }

        val resolvedPlatform = detectPlatform(probe.finalUrl).let {
            if (it != DownloaderPlatform.DIRECT) it else initialPlatform
        }
        val normalizedUrl = normalizePlatformUrl(probe.finalUrl, resolvedPlatform)
        val resolvedUri = runCatching { Uri.parse(probe.finalUrl) }.getOrNull()
        val pathExt = resolvedUri?.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
        val looksLikeDirectMediaExt = pathExt in videoExtensions || pathExt in audioExtensions

        // Step 2: Real HTTP error / expired / private detection
        when (probe.statusCode) {
            404, 410 -> {
                return@withContext LinkInspectionResult.Error(
                    originalUrl = extracted,
                    message = "This ${resolvedPlatform.label} video link is unavailable or has expired (HTTP ${probe.statusCode}).",
                    httpStatus = probe.statusCode
                )
            }
            401 -> {
                return@withContext LinkInspectionResult.Error(
                    originalUrl = extracted,
                    message = "This link requires login or authorization (HTTP 401). Private content cannot be accessed.",
                    httpStatus = 401
                )
            }
        }

        // Step 3: Check if resolved URL is an actual authorized direct downloadable media file
        val isVideo = probe.contentType.startsWith("video/") || (looksLikeDirectMediaExt && pathExt in videoExtensions)
        val isAudio = probe.contentType.startsWith("audio/") || (looksLikeDirectMediaExt && pathExt in audioExtensions)
        val isAttachment = probe.disposition.contains("attachment", ignoreCase = true)
        val isBinaryStream = probe.contentType == "application/octet-stream" && looksLikeDirectMediaExt

        if ((probe.statusCode in 200..299 || probe.statusCode == 206) &&
            (isVideo || isAudio || isAttachment || isBinaryStream)
        ) {
            val dispName = Regex("""filename\*?=(?:UTF-8'')?["']?([^"';]+)["']?""", RegexOption.IGNORE_CASE)
                .find(probe.disposition)?.groupValues?.getOrNull(1)
                ?.let { raw -> runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw) }
            val rawName = dispName ?: resolvedUri?.lastPathSegment?.substringBefore('?')
                ?: "media_${System.currentTimeMillis()}"
            var safeName = ShareCrypto.sanitizeFileName(rawName)
            val extFromMime = MimeTypeMap.getSingleton().getExtensionFromMimeType(probe.contentType).orEmpty()
            if (!safeName.contains('.') && extFromMime.isNotBlank()) {
                safeName = "$safeName.$extFromMime"
            } else if (!safeName.contains('.')) {
                safeName = if (isAudio) "$safeName.mp3" else "$safeName.mp4"
            }
            val finalExt = safeName.substringAfterLast('.', if (isAudio) "MP3" else "MP4").uppercase()
            val resolvedMime = probe.contentType.ifBlank {
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(finalExt.lowercase())
                    ?: if (isAudio) "audio/mpeg" else "video/mp4"
            }

            val option = DownloadFormatOption(
                id = "opt_source",
                url = probe.finalUrl,
                label = if (isAudio) "Original Audio ($finalExt)" else "Original Source ($finalExt)",
                resolutionLabel = if (isAudio) "Audio Only" else "Source Quality",
                formatLabel = finalExt,
                mimeType = resolvedMime,
                isAudioOnly = isAudio && !isVideo,
                sizeBytes = probe.contentLength,
                supportsRangeResume = probe.acceptRanges
            )

            return@withContext LinkInspectionResult.Downloadable(
                platform = resolvedPlatform,
                originalUrl = extracted,
                resolvedUrl = probe.finalUrl,
                suggestedFileName = safeName,
                options = listOf(option)
            )
        }

        // Step 4: Streaming manifests (HLS/DASH)
        if (probe.contentType.contains("mpegurl") ||
            probe.contentType.contains("dash+xml") ||
            pathExt == "m3u8" || pathExt == "mpd"
        ) {
            return@withContext LinkInspectionResult.Error(
                extracted,
                "Streaming manifests (HLS/DASH) often use DRM or segmented playback and cannot be saved directly as a single file.",
                httpStatus = probe.statusCode
            )
        }

        // Step 5: Platform web pages — verify real public metadata via official oEmbed APIs where available
        if (resolvedPlatform != DownloaderPlatform.DIRECT) {
            val oembed = when (resolvedPlatform) {
                DownloaderPlatform.YOUTUBE -> fetchOEmbed(
                    "https://www.youtube.com/oembed?url=${URLEncoder.encode(normalizedUrl, "UTF-8")}&format=json"
                )
                DownloaderPlatform.TIKTOK -> fetchOEmbed(
                    "https://www.tiktok.com/oembed?url=${URLEncoder.encode(normalizedUrl, "UTF-8")}"
                )
                else -> null
            }

            if (oembed != null && (oembed.statusCode == 404 || oembed.statusCode == 410)) {
                return@withContext LinkInspectionResult.Error(
                    originalUrl = extracted,
                    message = "This ${resolvedPlatform.label} video appears deleted, expired, or unavailable (oEmbed HTTP ${oembed.statusCode}).",
                    httpStatus = oembed.statusCode
                )
            }

            val isVerifiedPublic = oembed != null && oembed.statusCode in 200..299 && !oembed.title.isNullOrBlank()
            val detailReason = when {
                oembed?.statusCode == 401 || oembed?.statusCode == 403 ->
                    "This ${resolvedPlatform.label} video is private, age-restricted, or does not allow external access (HTTP ${oembed.statusCode})."
                probe.statusCode == 403 ->
                    "${resolvedPlatform.label} blocked direct file probing (HTTP 403). Private or protected videos cannot be downloaded externally. Open it in the official app."
                isVerifiedPublic ->
                    "Video verified as public on ${resolvedPlatform.label}, however ${resolvedPlatform.label} does not provide an authorized direct MP4/WebM download URL via its official API. Use the official Save / Offline button in ${resolvedPlatform.label}, or provide a direct authorized media file URL."
                else -> resolvedPlatform.policyNote
            }

            return@withContext LinkInspectionResult.RestrictedByPlatform(
                platform = resolvedPlatform,
                originalUrl = extracted,
                resolvedUrl = normalizedUrl,
                reason = detailReason,
                title = oembed?.title,
                authorName = oembed?.authorName,
                thumbnailUrl = oembed?.thumbnailUrl,
                httpStatus = probe.statusCode,
                isVerifiedAvailable = isVerifiedPublic
            )
        }

        // Step 6: Generic non-media URL or HTTP failure
        if (probe.statusCode !in 200..299 && probe.statusCode != 206) {
            return@withContext LinkInspectionResult.Error(
                extracted,
                "Server returned HTTP ${probe.statusCode}. The file may require login, be unavailable, or block direct downloads.",
                httpStatus = probe.statusCode
            )
        }

        LinkInspectionResult.Error(
            extracted,
            "This link points to a web page or unsupported type (${probe.contentType.ifBlank { "unknown" }}), not a direct downloadable video or audio file.",
            httpStatus = probe.statusCode
        )
    }

    private fun probeWithRedirects(startUrl: String): ProbeResult {
        var currentUrl = startUrl
        var hops = 0
        while (hops < MAX_REDIRECTS) {
            val headConn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 10_000
                requestMethod = "HEAD"
                setRequestProperty("User-Agent", USER_AGENT)
            }
            var code = headConn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = headConn.getHeaderField("Location")
                headConn.disconnect()
                if (loc.isNullOrBlank()) {
                    return ProbeResult(currentUrl, code, "", 0L, false, "")
                }
                currentUrl = URL(URL(currentUrl), loc).toString()
                hops++
                continue
            }

            var contentType = headConn.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            var contentLength = headConn.contentLengthLong.takeIf { it > 0L } ?: 0L
            var acceptRanges = headConn.getHeaderField("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
            var disposition = headConn.getHeaderField("Content-Disposition").orEmpty()
            headConn.disconnect()

            // Fallback to 1-byte Range GET when servers reject HEAD (400/403/405)
            if (code == 400 || code == 403 || code == 405 || code == 501) {
                val getConn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    requestMethod = "GET"
                    setRequestProperty("Range", "bytes=0-0")
                    setRequestProperty("User-Agent", USER_AGENT)
                }
                code = getConn.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val loc = getConn.getHeaderField("Location")
                    getConn.disconnect()
                    if (!loc.isNullOrBlank()) {
                        currentUrl = URL(URL(currentUrl), loc).toString()
                        hops++
                        continue
                    }
                }
                contentType = getConn.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                disposition = getConn.getHeaderField("Content-Disposition").orEmpty()
                val contentRange = getConn.getHeaderField("Content-Range").orEmpty()
                if (contentRange.contains("/")) {
                    val total = contentRange.substringAfterLast('/').toLongOrNull()
                    if (total != null && total > 0L) contentLength = total
                    acceptRanges = true
                } else {
                    contentLength = getConn.contentLengthLong.takeIf { it > 0L } ?: contentLength
                    acceptRanges = acceptRanges ||
                        getConn.getHeaderField("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                }
                getConn.disconnect()
            }

            return ProbeResult(currentUrl, code, contentType, contentLength, acceptRanges, disposition)
        }
        return ProbeResult(currentUrl, 310, "", 0L, false, "")
    }

    private fun fetchOEmbed(endpointUrl: String): OEmbedInfo? {
        return runCatching {
            val conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 8_000
                readTimeout = 8_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            if (code in 200..299) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val json = JSONObject(body)
                OEmbedInfo(
                    title = json.optString("title").takeIf { it.isNotBlank() },
                    authorName = json.optString("author_name").takeIf { it.isNotBlank() },
                    thumbnailUrl = json.optString("thumbnail_url").takeIf { it.isNotBlank() },
                    statusCode = code
                )
            } else {
                conn.disconnect()
                OEmbedInfo(null, null, null, code)
            }
        }.getOrNull()
    }
}
