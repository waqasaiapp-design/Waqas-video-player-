package com.example.downloader

import android.net.Uri
import android.webkit.MimeTypeMap
import com.example.share.ShareCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Compliant URL validator, redirect resolver & authorized media inspector:
 * 1. Extracts & normalizes HTTP/HTTPS URLs from raw links or shared captions.
 * 2. Unwraps Facebook outbound redirect links (l.facebook.com/l.php?u=...).
 * 3. Validates every URL and redirect hop (http/https only; blocks private/loopback hosts).
 * 4. Follows real HTTP redirects (301/302/303/307/308, up to 10 hops) and detects login walls.
 * 5. Probes actual response headers (Content-Type, Content-Length, Accept-Ranges, Content-Disposition).
 * 6. For publicly accessible HTML pages, inspects standard published OpenGraph (`og:video*`,
 *    `og:title`, `og:image`) and Schema.org `VideoObject.contentUrl` metadata (bounded read, zero
 *    cookies/login/scraping/watermark-removal). Any declared media URL is directly probed and
 *    offered ONLY if it responds with a real, unauthenticated video or audio MIME stream.
 * 7. Uses official public oEmbed APIs (TikTok, YouTube) to verify availability and display metadata.
 */
object LinkInspector {

    private val videoExtensions = setOf("mp4", "webm", "mov", "mkv", "m4v", "3gp", "avi", "ts")
    private val audioExtensions = setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus")
    private val urlRegex = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private const val MAX_REDIRECTS = 10
    private const val MAX_HTML_INSPECT_BYTES = 256 * 1024
    private const val USER_AGENT = "WaqasVideoPlayer/1.3.1"

    private val loginPathHints = listOf(
        "/login", "login.php", "/checkpoint", "/recover", "/accounts/login",
        "/challenge", "/signin", "auth/login"
    )

    private val unavailableTitleHints = listOf(
        "content isn't available",
        "content not found",
        "page not found",
        "video isn't available",
        "this page isn't available",
        "video unavailable"
    )

    private val ogMetaRegex = Regex(
        """<meta\s+[^>]*?(?:property|name)\s*=\s*["']([^"']+)["'][^>]*?content\s*=\s*["']([^"']*)["'][^>]*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val ogMetaReverseRegex = Regex(
        """<meta\s+[^>]*?content\s*=\s*["']([^"']*)["'][^>]*?(?:property|name)\s*=\s*["']([^"']+)["'][^>]*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val htmlTitleRegex = Regex(
        """<title[^>]*>(.*?)</title>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val jsonLdRegex = Regex(
        """<script\s+[^>]*type\s*=\s*["']application/ld\+json["'][^>]*>(.*?)</script>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    fun extractNormalizedUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        val match = urlRegex.find(trimmed)?.value?.trimEnd('.', ',', ';', ')', ']', '>', '"', '\'')
        if (match != null) return unwrapRedirectWrapper(match)
        if (!trimmed.contains(' ') && trimmed.contains('.') && !trimmed.contains("://")) {
            return unwrapRedirectWrapper("https://$trimmed")
        }
        return trimmed
    }

    /**
     * Safely unwraps Facebook outbound link wrappers like `l.facebook.com/l.php?u=https%3A%2F%2F...`
     * so authorized direct media URLs shared inside Facebook posts are resolved properly.
     */
    fun unwrapRedirectWrapper(url: String): String {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return url
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path?.lowercase().orEmpty()
        if ((host == "l.facebook.com" || host == "lm.facebook.com") && path == "/l.php") {
            val inner = uri.getQueryParameter("u")
            if (!inner.isNullOrBlank()) {
                val decoded = runCatching { URLDecoder.decode(inner, "UTF-8") }.getOrDefault(inner)
                val innerScheme = runCatching { Uri.parse(decoded).scheme?.lowercase() }.getOrNull()
                if (innerScheme == "http" || innerScheme == "https") {
                    return decoded
                }
            }
        }
        return url
    }

    fun detectPlatform(url: String): DownloaderPlatform {
        val host = runCatching { Uri.parse(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return DownloaderPlatform.entries.firstOrNull { platform ->
            platform != DownloaderPlatform.DIRECT &&
                platform.hostHints.any { host == it || host.endsWith(".$it") }
        } ?: DownloaderPlatform.DIRECT
    }

    fun detectContentKind(url: String, platform: DownloaderPlatform): LinkContentKind {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return LinkContentKind.UNKNOWN
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path?.lowercase().orEmpty()
        val ext = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()

        if (ext in videoExtensions || ext in audioExtensions) {
            return LinkContentKind.DIRECT_MEDIA
        }
        if (ext == "m3u8" || ext == "mpd") {
            return LinkContentKind.STREAMING_MANIFEST
        }

        return when (platform) {
            DownloaderPlatform.FACEBOOK -> when {
                path.contains("/share/r/") || path.contains("/reel/") || path.contains("/reels/") ->
                    LinkContentKind.FACEBOOK_REEL
                path.contains("/share/v/") || path.contains("/watch") || path.contains("/videos/") ||
                    host == "fb.watch" || host.endsWith(".fb.watch") ->
                    LinkContentKind.FACEBOOK_VIDEO
                path.contains("/share/") -> LinkContentKind.FACEBOOK_SHARE_LINK
                else -> LinkContentKind.FACEBOOK_VIDEO
            }
            DownloaderPlatform.TIKTOK -> when {
                path.contains("/photo/") -> LinkContentKind.TIKTOK_PHOTO
                path.contains("/video/") -> LinkContentKind.TIKTOK_VIDEO
                host == "vt.tiktok.com" || host == "vm.tiktok.com" || path.startsWith("/t/") ->
                    LinkContentKind.TIKTOK_SHARE_LINK
                else -> LinkContentKind.TIKTOK_VIDEO
            }
            DownloaderPlatform.YOUTUBE -> LinkContentKind.YOUTUBE_VIDEO
            DownloaderPlatform.INSTAGRAM -> LinkContentKind.INSTAGRAM_MEDIA
            DownloaderPlatform.DIRECT -> LinkContentKind.WEB_PAGE
        }
    }

    fun normalizePlatformUrl(url: String, platform: DownloaderPlatform): String {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return url
        return when (platform) {
            DownloaderPlatform.YOUTUBE -> {
                val host = uri.host?.lowercase().orEmpty()
                val segments = uri.pathSegments
                when {
                    host == "youtu.be" && segments.isNotEmpty() ->
                        "https://www.youtube.com/watch?v=${segments.first()}"
                    segments.size >= 2 && segments[0].equals("shorts", ignoreCase = true) ->
                        "https://www.youtube.com/watch?v=${segments[1]}"
                    segments.size >= 2 && segments[0].equals("embed", ignoreCase = true) ->
                        "https://www.youtube.com/watch?v=${segments[1]}"
                    else -> url
                }
            }
            DownloaderPlatform.FACEBOOK -> {
                // Strip tracking query params on canonical Reel/Video URLs while preserving video ID `v`
                val videoId = uri.getQueryParameter("v")
                val path = uri.path.orEmpty()
                when {
                    !videoId.isNullOrBlank() && path.contains("/watch", ignoreCase = true) ->
                        "https://www.facebook.com/watch/?v=$videoId"
                    path.contains("/reel/", ignoreCase = true) || path.contains("/videos/", ignoreCase = true) ->
                        "https://www.facebook.com$path"
                    else -> url
                }
            }
            DownloaderPlatform.TIKTOK -> {
                val path = uri.path.orEmpty()
                if (path.contains("/video/", ignoreCase = true) || path.contains("/photo/", ignoreCase = true)) {
                    "https://www.tiktok.com$path"
                } else {
                    url
                }
            }
            else -> url
        }
    }

    internal fun isLoginUrl(url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val pathAndQuery = "${uri.path.orEmpty().lowercase()}?${uri.query.orEmpty().lowercase()}"
        return loginPathHints.any { pathAndQuery.contains(it) }
    }

    internal fun isSafeRemoteUrl(url: String, allowLoopbackForTesting: Boolean = false): Boolean {
        val parsed = runCatching { URL(url) }.getOrNull() ?: return false
        val scheme = parsed.protocol?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") return false
        val host = parsed.host?.lowercase()?.trim().orEmpty()
        if (host.isBlank()) return false
        if (allowLoopbackForTesting && (host == "127.0.0.1" || host == "localhost" || host == "::1")) {
            return true
        }
        if (!host.contains('.') || host == "localhost" || host.endsWith(".local")) return false
        return runCatching {
            val addr = InetAddress.getByName(host)
            !(addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isLinkLocalAddress ||
                addr.isMulticastAddress || addr.isSiteLocalAddress)
        }.getOrDefault(false)
    }

    private data class ProbeResult(
        val finalUrl: String,
        val statusCode: Int,
        val contentType: String,
        val contentLength: Long,
        val acceptRanges: Boolean,
        val disposition: String,
        val redirectHops: Int,
        val hitLoginRedirect: Boolean
    )

    private data class OEmbedInfo(
        val title: String?,
        val authorName: String?,
        val thumbnailUrl: String?,
        val statusCode: Int
    )

    private data class PublicPageMetadata(
        val title: String?,
        val imageUrl: String?,
        val mediaCandidates: List<String>
    )

    suspend fun inspectUrl(rawUrl: String): LinkInspectionResult =
        inspectUrlInternal(rawUrl, allowLoopbackForTesting = false)

    internal suspend fun inspectUrlInternal(
        rawUrl: String,
        allowLoopbackForTesting: Boolean = false,
        tiktokOEmbedBase: String = "https://www.tiktok.com/oembed",
        youtubeOEmbedBase: String = "https://www.youtube.com/oembed"
    ): LinkInspectionResult = withContext(Dispatchers.IO) {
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
        if (host.isBlank() || (!allowLoopbackForTesting && !host.contains('.'))) {
            return@withContext LinkInspectionResult.Error(
                extracted,
                "Invalid URL: missing a valid domain name."
            )
        }
        if (!isSafeRemoteUrl(extracted, allowLoopbackForTesting)) {
            return@withContext LinkInspectionResult.Error(
                extracted,
                "Local or private network addresses cannot be checked by the downloader."
            )
        }

        val initialPlatform = detectPlatform(extracted)

        // Step 1: Follow safe HTTP redirects & probe actual server headers
        val probe = runCatching {
            probeWithRedirects(extracted, allowLoopbackForTesting)
        }.getOrElse { err ->
            return@withContext LinkInspectionResult.Error(
                originalUrl = extracted,
                message = "Network error while checking link: ${err.localizedMessage ?: "unable to reach server"}."
            )
        }

        val resolvedPlatform = detectPlatform(probe.finalUrl).let {
            if (it != DownloaderPlatform.DIRECT) it else initialPlatform
        }
        val normalizedUrl = normalizePlatformUrl(probe.finalUrl, resolvedPlatform)
        val contentKind = detectContentKind(probe.finalUrl, resolvedPlatform).let {
            if (it == LinkContentKind.WEB_PAGE && initialPlatform != DownloaderPlatform.DIRECT) {
                detectContentKind(extracted, initialPlatform)
            } else it
        }
        val resolvedUri = runCatching { Uri.parse(probe.finalUrl) }.getOrNull()
        val pathExt = resolvedUri?.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
        val looksLikeDirectMediaExt = pathExt in videoExtensions || pathExt in audioExtensions
        val diagnostics = buildDiagnostics(probe, contentKind)

        // Step 2: Real HTTP error / expired / login-wall detection
        if (probe.hitLoginRedirect || isLoginUrl(probe.finalUrl)) {
            return@withContext LinkInspectionResult.RestrictedByPlatform(
                platform = resolvedPlatform,
                originalUrl = extracted,
                resolvedUrl = probe.finalUrl,
                reason = "${resolvedPlatform.label} redirected this link to a login/verification page. Private or login-protected content cannot be downloaded.",
                httpStatus = probe.statusCode,
                isVerifiedAvailable = false,
                contentKind = contentKind,
                contentType = probe.contentType,
                loginRequired = true,
                redirectHops = probe.redirectHops,
                diagnostics = diagnostics
            )
        }

        when (probe.statusCode) {
            404, 410 -> {
                return@withContext LinkInspectionResult.Error(
                    originalUrl = extracted,
                    resolvedUrl = probe.finalUrl,
                    message = "This ${contentKind.label} is unavailable, deleted, or expired (HTTP ${probe.statusCode}).",
                    httpStatus = probe.statusCode,
                    contentKind = contentKind
                )
            }
            401 -> {
                return@withContext LinkInspectionResult.RestrictedByPlatform(
                    platform = resolvedPlatform,
                    originalUrl = extracted,
                    resolvedUrl = probe.finalUrl,
                    reason = "This ${contentKind.label} requires login or authorization (HTTP 401). Private content cannot be accessed.",
                    httpStatus = 401,
                    isVerifiedAvailable = false,
                    contentKind = contentKind,
                    contentType = probe.contentType,
                    loginRequired = true,
                    redirectHops = probe.redirectHops,
                    diagnostics = diagnostics
                )
            }
        }

        // Step 3: Direct authorized media file response
        if (isDirectMediaProbe(probe, looksLikeDirectMediaExt)) {
            val option = buildFormatOption(probe, pathExt, "opt_source")
            val fileName = deriveSafeFileName(probe, option.isAudioOnly)
            return@withContext LinkInspectionResult.Downloadable(
                platform = resolvedPlatform,
                originalUrl = extracted,
                resolvedUrl = probe.finalUrl,
                suggestedFileName = fileName,
                options = listOf(option),
                contentKind = LinkContentKind.DIRECT_MEDIA,
                httpStatus = probe.statusCode,
                contentType = probe.contentType,
                redirectHops = probe.redirectHops
            )
        }

        // Step 4: Streaming manifests (HLS/DASH)
        if (probe.contentType.contains("mpegurl") ||
            probe.contentType.contains("dash+xml") ||
            pathExt == "m3u8" || pathExt == "mpd"
        ) {
            return@withContext LinkInspectionResult.Error(
                originalUrl = extracted,
                resolvedUrl = probe.finalUrl,
                message = "Streaming manifests (HLS/DASH) often use segmented playback or DRM and cannot be saved directly as a single MP4 file.",
                httpStatus = probe.statusCode,
                contentKind = LinkContentKind.STREAMING_MANIFEST
            )
        }

        // Step 5: Public HTML page metadata check (standard OpenGraph & JSON-LD only, zero auth/scraping)
        val pageMeta = if (probe.statusCode in 200..299 &&
            (probe.contentType.contains("html") || probe.contentType.isBlank())
        ) {
            fetchPublicPageMetadata(probe.finalUrl, allowLoopbackForTesting)
        } else {
            null
        }

        // Check if public page reports deleted/unavailable content
        if (pageMeta?.title != null) {
            val lowerTitle = pageMeta.title.lowercase()
            if (unavailableTitleHints.any { lowerTitle.contains(it) }) {
                return@withContext LinkInspectionResult.Error(
                    originalUrl = extracted,
                    resolvedUrl = normalizedUrl,
                    message = "This ${contentKind.label} is unavailable, deleted, or private (page reported: \"${pageMeta.title}\").",
                    httpStatus = probe.statusCode,
                    contentKind = contentKind
                )
            }
        }

        // Probe any publicly declared og:video / VideoObject.contentUrl candidates
        if (pageMeta != null && pageMeta.mediaCandidates.isNotEmpty()) {
            val verifiedOptions = mutableListOf<DownloadFormatOption>()
            val seenUrls = mutableSetOf<String>()
            var idx = 0
            for (candidate in pageMeta.mediaCandidates.take(5)) {
                if (!isSafeRemoteUrl(candidate, allowLoopbackForTesting)) continue
                val mediaProbe = runCatching {
                    probeWithRedirects(candidate, allowLoopbackForTesting)
                }.getOrNull() ?: continue
                if (mediaProbe.hitLoginRedirect || isLoginUrl(mediaProbe.finalUrl)) continue
                if (!seenUrls.add(mediaProbe.finalUrl)) continue

                val candExt = runCatching { Uri.parse(mediaProbe.finalUrl).lastPathSegment }
                    .getOrNull()?.substringAfterLast('.', "")?.lowercase().orEmpty()
                val candLooksDirect = candExt in videoExtensions || candExt in audioExtensions
                if (isDirectMediaProbe(mediaProbe, candLooksDirect)) {
                    idx++
                    verifiedOptions.add(buildFormatOption(mediaProbe, candExt, "opt_pub_$idx"))
                }
            }
            if (verifiedOptions.isNotEmpty()) {
                val sortedOptions = verifiedOptions.sortedWith(
                    compareBy<DownloadFormatOption> { it.isAudioOnly }
                        .thenByDescending { it.formatLabel.equals("MP4", ignoreCase = true) }
                        .thenByDescending { it.sizeBytes }
                )
                val firstOpt = sortedOptions.first()
                val safeName = deriveFileNameFromTitleOrProbe(
                    title = pageMeta.title,
                    formatExt = firstOpt.formatLabel.lowercase(),
                    fallbackProbe = probe,
                    isAudio = firstOpt.isAudioOnly
                )
                return@withContext LinkInspectionResult.Downloadable(
                    platform = resolvedPlatform,
                    originalUrl = extracted,
                    resolvedUrl = normalizedUrl,
                    suggestedFileName = safeName,
                    options = sortedOptions,
                    title = pageMeta.title,
                    thumbnailUrl = pageMeta.imageUrl,
                    contentKind = contentKind,
                    httpStatus = probe.statusCode,
                    contentType = firstOpt.mimeType,
                    redirectHops = probe.redirectHops
                )
            }
        }

        // Step 6: Official platform oEmbed metadata check (TikTok / YouTube) & exact restriction explanation
        if (resolvedPlatform != DownloaderPlatform.DIRECT) {
            val oembed = when (resolvedPlatform) {
                DownloaderPlatform.YOUTUBE -> fetchOEmbed(
                    "$youtubeOEmbedBase?url=${URLEncoder.encode(normalizedUrl, "UTF-8")}&format=json",
                    allowLoopbackForTesting
                )
                DownloaderPlatform.TIKTOK -> fetchOEmbed(
                    "$tiktokOEmbedBase?url=${URLEncoder.encode(normalizedUrl, "UTF-8")}",
                    allowLoopbackForTesting
                )
                else -> null
            }

            if (oembed != null && (oembed.statusCode == 404 || oembed.statusCode == 410)) {
                return@withContext LinkInspectionResult.Error(
                    originalUrl = extracted,
                    resolvedUrl = normalizedUrl,
                    message = "This ${contentKind.label} appears deleted, expired, or unavailable (oEmbed HTTP ${oembed.statusCode}).",
                    httpStatus = oembed.statusCode,
                    contentKind = contentKind
                )
            }

            val isVerifiedPublic = (oembed != null && oembed.statusCode in 200..299 && !oembed.title.isNullOrBlank()) ||
                (pageMeta != null && !pageMeta.title.isNullOrBlank() && probe.statusCode in 200..299)
            val displayTitle = oembed?.title ?: pageMeta?.title
            val displayThumb = oembed?.thumbnailUrl ?: pageMeta?.imageUrl
            val loginRequired = oembed?.statusCode == 401 || oembed?.statusCode == 403 || probe.statusCode == 401

            val detailReason = when {
                oembed?.statusCode == 401 || oembed?.statusCode == 403 ->
                    "This ${contentKind.label} is private, login-protected, or restricted by the creator/platform (oEmbed HTTP ${oembed.statusCode})."
                probe.statusCode == 403 ->
                    "${resolvedPlatform.label} denied unauthenticated access (HTTP 403). Private, login-protected, or region-restricted videos cannot be downloaded externally."
                resolvedPlatform == DownloaderPlatform.TIKTOK && isVerifiedPublic ->
                    "Public TikTok link verified, but TikTok does not expose creator download permissions or an authorized direct MP4 URL to third-party apps via its official API. Save inside the official TikTok app if the creator enabled downloads, or paste an authorized direct MP4 URL."
                resolvedPlatform == DownloaderPlatform.FACEBOOK && isVerifiedPublic ->
                    "Public ${contentKind.label} resolved (${probe.redirectHops} redirect hop(s)), but Facebook did not expose an authorized direct MP4 download URL without login or official app access. Open it in Facebook, or paste a creator-authorized direct MP4 URL."
                resolvedPlatform == DownloaderPlatform.FACEBOOK && probe.statusCode in 200..299 ->
                    "Facebook ${contentKind.label} resolved, however no public downloadable MP4 URL was provided by Facebook (it may require login, be private, or restrict direct saving)."
                isVerifiedPublic ->
                    "Video verified as public on ${resolvedPlatform.label}, however ${resolvedPlatform.label} does not provide an authorized direct MP4/WebM download URL via its official API."
                else -> resolvedPlatform.policyNote
            }

            return@withContext LinkInspectionResult.RestrictedByPlatform(
                platform = resolvedPlatform,
                originalUrl = extracted,
                resolvedUrl = normalizedUrl,
                reason = detailReason,
                title = displayTitle,
                authorName = oembed?.authorName,
                thumbnailUrl = displayThumb,
                httpStatus = probe.statusCode,
                isVerifiedAvailable = isVerifiedPublic,
                contentKind = contentKind,
                contentType = probe.contentType,
                loginRequired = loginRequired,
                redirectHops = probe.redirectHops,
                diagnostics = diagnostics
            )
        }

        // Step 7: Generic non-media URL or HTTP failure
        if (probe.statusCode !in 200..299 && probe.statusCode != 206) {
            return@withContext LinkInspectionResult.Error(
                originalUrl = extracted,
                resolvedUrl = probe.finalUrl,
                message = "Server returned HTTP ${probe.statusCode}. The file may require login, be unavailable, or block direct downloads.",
                httpStatus = probe.statusCode,
                contentKind = contentKind
            )
        }

        LinkInspectionResult.Error(
            originalUrl = extracted,
            resolvedUrl = probe.finalUrl,
            message = "This link points to a web page (${probe.contentType.ifBlank { "unknown" }}) with no publicly declared direct MP4/WebM/audio download URL.",
            httpStatus = probe.statusCode,
            contentKind = contentKind
        )
    }

    private fun isDirectMediaProbe(probe: ProbeResult, looksLikeDirectMediaExt: Boolean): Boolean {
        if (probe.statusCode !in 200..299 && probe.statusCode != 206) return false
        val ct = probe.contentType
        if (ct.contains("html") || ct.contains("json") || ct.contains("mpegurl") || ct.contains("dash+xml")) {
            return false
        }
        val isVideo = ct.startsWith("video/") || (looksLikeDirectMediaExt && ct.isBlank())
        val isAudio = ct.startsWith("audio/")
        val isAttachment = probe.disposition.contains("attachment", ignoreCase = true) &&
            (looksLikeDirectMediaExt || ct.startsWith("video/") || ct.startsWith("audio/") || ct == "application/octet-stream")
        val isBinaryMedia = ct == "application/octet-stream" && looksLikeDirectMediaExt
        return isVideo || isAudio || isAttachment || isBinaryMedia
    }

    private fun buildFormatOption(
        probe: ProbeResult,
        pathExt: String,
        id: String
    ): DownloadFormatOption {
        val ct = probe.contentType
        val isAudio = ct.startsWith("audio/") || (!ct.startsWith("video/") && pathExt in audioExtensions)
        val extFromMime = MimeTypeMap.getSingleton().getExtensionFromMimeType(ct).orEmpty()
        val finalExt = when {
            pathExt in videoExtensions || pathExt in audioExtensions -> pathExt.uppercase()
            extFromMime.isNotBlank() -> extFromMime.uppercase()
            isAudio -> "MP3"
            else -> "MP4"
        }
        val resolvedMime = ct.ifBlank {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(finalExt.lowercase())
                ?: if (isAudio) "audio/mpeg" else "video/mp4"
        }
        return DownloadFormatOption(
            id = id,
            url = probe.finalUrl,
            label = if (isAudio) "Original Audio ($finalExt)" else "Original Video ($finalExt)",
            resolutionLabel = if (isAudio) "Audio Only" else "Source Quality",
            formatLabel = finalExt,
            mimeType = resolvedMime,
            isAudioOnly = isAudio,
            sizeBytes = probe.contentLength,
            supportsRangeResume = probe.acceptRanges
        )
    }

    private fun deriveSafeFileName(probe: ProbeResult, isAudio: Boolean): String {
        val dispName = Regex("""filename\*?=(?:UTF-8'')?["']?([^"';]+)["']?""", RegexOption.IGNORE_CASE)
            .find(probe.disposition)?.groupValues?.getOrNull(1)
            ?.let { raw -> runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw) }
        val resolvedUri = runCatching { Uri.parse(probe.finalUrl) }.getOrNull()
        val rawName = dispName ?: resolvedUri?.lastPathSegment?.substringBefore('?')
            ?.takeIf { it.isNotBlank() }
            ?: "waqas_media_${System.currentTimeMillis()}"
        var safeName = ShareCrypto.sanitizeFileName(rawName)
        val extFromMime = MimeTypeMap.getSingleton().getExtensionFromMimeType(probe.contentType).orEmpty()
        if (!safeName.contains('.')) {
            safeName = when {
                extFromMime.isNotBlank() -> "$safeName.$extFromMime"
                isAudio -> "$safeName.mp3"
                else -> "$safeName.mp4"
            }
        }
        return safeName
    }

    private fun deriveFileNameFromTitleOrProbe(
        title: String?,
        formatExt: String,
        fallbackProbe: ProbeResult,
        isAudio: Boolean
    ): String {
        val cleanExt = formatExt.ifBlank { if (isAudio) "mp3" else "mp4" }.lowercase()
        val fromTitle = title?.trim()?.take(60)?.takeIf { it.isNotBlank() }
        if (fromTitle != null) {
            val base = ShareCrypto.sanitizeFileName(fromTitle).substringBeforeLast('.')
            if (base.isNotBlank()) return "$base.$cleanExt"
        }
        return deriveSafeFileName(fallbackProbe, isAudio)
    }

    private fun buildDiagnostics(probe: ProbeResult, kind: LinkContentKind): String {
        val parts = mutableListOf<String>()
        parts.add(kind.label)
        parts.add("HTTP ${probe.statusCode}")
        if (probe.contentType.isNotBlank()) parts.add(probe.contentType)
        if (probe.redirectHops > 0) parts.add("${probe.redirectHops} redirect(s)")
        return parts.joinToString(" · ")
    }

    private fun probeWithRedirects(startUrl: String, allowLoopbackForTesting: Boolean): ProbeResult {
        var currentUrl = unwrapRedirectWrapper(startUrl)
        var hops = 0
        var hitLogin = isLoginUrl(currentUrl)

        while (hops < MAX_REDIRECTS) {
            if (!isSafeRemoteUrl(currentUrl, allowLoopbackForTesting)) {
                throw SecurityException("Redirect blocked: unsafe destination URL")
            }
            if (isLoginUrl(currentUrl)) hitLogin = true

            val headConn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 10_000
                requestMethod = "HEAD"
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "*/*")
            }
            var code = headConn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = headConn.getHeaderField("Location")
                headConn.disconnect()
                if (loc.isNullOrBlank()) {
                    return ProbeResult(currentUrl, code, "", 0L, false, "", hops, hitLogin)
                }
                val nextUrl = unwrapRedirectWrapper(URL(URL(currentUrl), loc).toString())
                if (isLoginUrl(nextUrl)) hitLogin = true
                currentUrl = nextUrl
                hops++
                continue
            }

            var contentType = headConn.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            var contentLength = headConn.contentLengthLong.takeIf { it > 0L } ?: 0L
            var acceptRanges = headConn.getHeaderField("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
            var disposition = headConn.getHeaderField("Content-Disposition").orEmpty()
            headConn.disconnect()

            // Fallback to 1-byte Range GET when servers reject HEAD (400/403/405/501) or omit Content-Type
            if (code == 400 || code == 403 || code == 405 || code == 501 ||
                (code in 200..299 && contentType.isBlank())
            ) {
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
                        val nextUrl = unwrapRedirectWrapper(URL(URL(currentUrl), loc).toString())
                        if (isLoginUrl(nextUrl)) hitLogin = true
                        currentUrl = nextUrl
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

            return ProbeResult(currentUrl, code, contentType, contentLength, acceptRanges, disposition, hops, hitLogin)
        }
        return ProbeResult(currentUrl, 310, "", 0L, false, "", hops, hitLogin)
    }

    /**
     * Bounded, unauthenticated read of public HTML head/meta tags ONLY for standard published
     * OpenGraph (`og:video*`, `og:title`, `og:image`) and Schema.org `VideoObject.contentUrl`.
     * Never sends cookies, never authenticates, never scrapes internal platform APIs.
     */
    private fun fetchPublicPageMetadata(
        pageUrl: String,
        allowLoopbackForTesting: Boolean
    ): PublicPageMetadata? {
        if (!isSafeRemoteUrl(pageUrl, allowLoopbackForTesting)) return null
        return runCatching {
            val conn = (URL(pageUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 8_000
                readTimeout = 8_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "text/html,application/xhtml+xml")
            }
            val code = conn.responseCode
            val contentType = conn.contentType?.lowercase().orEmpty()
            if (code !in 200..299 || (!contentType.contains("html") && contentType.isNotBlank())) {
                conn.disconnect()
                return null
            }
            val html = conn.inputStream.use { input ->
                val buf = ByteArray(8192)
                val out = java.io.ByteArrayOutputStream()
                var total = 0
                while (total < MAX_HTML_INSPECT_BYTES) {
                    val read = input.read(buf, 0, minOf(buf.size, MAX_HTML_INSPECT_BYTES - total))
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    total += read
                }
                out.toString("UTF-8")
            }
            conn.disconnect()

            val metaMap = mutableMapOf<String, MutableList<String>>()
            fun recordMeta(rawKey: String, rawVal: String) {
                val key = rawKey.trim().lowercase()
                val value = unescapeHtml(rawVal.trim())
                if (key.isNotBlank() && value.isNotBlank()) {
                    metaMap.getOrPut(key) { mutableListOf() }.add(value)
                }
            }
            ogMetaRegex.findAll(html).forEach { recordMeta(it.groupValues[1], it.groupValues[2]) }
            ogMetaReverseRegex.findAll(html).forEach { recordMeta(it.groupValues[2], it.groupValues[1]) }

            val title = metaMap["og:title"]?.firstOrNull()
                ?: metaMap["twitter:title"]?.firstOrNull()
                ?: htmlTitleRegex.find(html)?.groupValues?.getOrNull(1)?.let { unescapeHtml(it.trim()) }
                    ?.takeIf { it.isNotBlank() }
            val imageUrl = metaMap["og:image"]?.firstOrNull()
                ?: metaMap["twitter:image"]?.firstOrNull()

            val candidates = linkedSetOf<String>()
            listOf("og:video:secure_url", "og:video:url", "og:video", "twitter:player:stream").forEach { key ->
                metaMap[key]?.forEach { raw ->
                    resolveCandidateUrl(pageUrl, raw)?.let { candidates.add(it) }
                }
            }

            // Parse standard JSON-LD VideoObject.contentUrl if present
            jsonLdRegex.findAll(html).forEach { match ->
                val rawJson = match.groupValues[1].trim()
                if (rawJson.isNotBlank()) {
                    extractJsonLdVideoUrls(rawJson, pageUrl, candidates)
                }
            }

            PublicPageMetadata(
                title = title,
                imageUrl = imageUrl?.let { resolveCandidateUrl(pageUrl, it) },
                mediaCandidates = candidates.toList()
            )
        }.getOrNull()
    }

    private fun extractJsonLdVideoUrls(rawJson: String, baseUrl: String, out: MutableSet<String>) {
        runCatching {
            val trimmed = rawJson.trim()
            if (trimmed.startsWith("[")) {
                val arr = JSONArray(trimmed)
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { inspectJsonLdObject(it, baseUrl, out) }
                }
            } else if (trimmed.startsWith("{")) {
                inspectJsonLdObject(JSONObject(trimmed), baseUrl, out)
            }
        }
    }

    private fun inspectJsonLdObject(obj: JSONObject, baseUrl: String, out: MutableSet<String>) {
        val type = obj.optString("@type")
        if (type.equals("VideoObject", ignoreCase = true)) {
            val contentUrl = obj.optString("contentUrl")
            if (contentUrl.isNotBlank()) {
                resolveCandidateUrl(baseUrl, contentUrl)?.let { out.add(it) }
            }
        }
        val graph = obj.optJSONArray("@graph")
        if (graph != null) {
            for (i in 0 until graph.length()) {
                graph.optJSONObject(i)?.let { inspectJsonLdObject(it, baseUrl, out) }
            }
        }
    }

    private fun resolveCandidateUrl(baseUrl: String, raw: String): String? {
        val clean = raw.trim()
        if (clean.isBlank()) return null
        return runCatching {
            val resolved = URL(URL(baseUrl), clean).toString()
            val scheme = URL(resolved).protocol.lowercase()
            if (scheme == "http" || scheme == "https") resolved else null
        }.getOrNull()
    }

    private fun unescapeHtml(input: String): String = input
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")
        .replace("&#x2F;", "/")
        .replace("&lt;", "<")
        .replace("&gt;", ">")

    private fun fetchOEmbed(endpointUrl: String, allowLoopbackForTesting: Boolean): OEmbedInfo? {
        return runCatching {
            var currentUrl = endpointUrl
            var hops = 0
            while (hops < 5) {
                if (!isSafeRemoteUrl(currentUrl, allowLoopbackForTesting)) return null
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept", "application/json")
                }
                val code = conn.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (loc.isNullOrBlank()) return OEmbedInfo(null, null, null, code)
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    hops++
                    continue
                }
                if (code in 200..299) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    conn.disconnect()
                    val json = JSONObject(body)
                    return OEmbedInfo(
                        title = json.optString("title").takeIf { it.isNotBlank() },
                        authorName = json.optString("author_name").takeIf { it.isNotBlank() },
                        thumbnailUrl = json.optString("thumbnail_url").takeIf {
                            it.startsWith("http://") || it.startsWith("https://")
                        },
                        statusCode = code
                    )
                } else {
                    conn.disconnect()
                    return OEmbedInfo(null, null, null, code)
                }
            }
            null
        }.getOrNull()
    }
}
