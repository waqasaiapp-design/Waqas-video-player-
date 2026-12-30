package com.example.downloader

import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * Policy-compliant URL validator, platform detector, official oEmbed metadata fetcher,
 * and direct HTTP media inspector.
 *
 * Strictly NO scraping, NO hidden APIs, NO cookie/credential theft, NO DRM circumvention,
 * and NO login bypasses. Only authorized direct HTTP media streams (video and image MIME types)
 * are approved for downloading.
 */
object LinkAnalyzer {

    private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "mov", "m4v", "3gp", "avi")
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif")
    private const val MAX_REDIRECTS = 6
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 12_000
    private const val USER_AGENT = "WaqasVideoPlayer/1.3.5 (Android; Authorized Media Fetch)"

    fun normalizeUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        // Extract first http/https URL if user pasted share text containing extra caption words
        val urlRegex = Regex("https?://[^\\s\"'<>]+", RegexOption.IGNORE_CASE)
        val candidate = urlRegex.find(trimmed)?.value ?: trimmed
        val withScheme = if (candidate.startsWith("http://", ignoreCase = true) ||
            candidate.startsWith("https://", ignoreCase = true)
        ) {
            candidate
        } else if (candidate.contains('.') && !candidate.contains(' ')) {
            "https://$candidate"
        } else {
            return null
        }
        return runCatching {
            val u = URL(withScheme)
            if (!u.protocol.equals("http", true) && !u.protocol.equals("https", true)) return null
            if (u.host.isNullOrBlank()) return null
            u.toURI().toString()
        }.getOrNull()
    }

    fun detectPlatform(url: String, preferPhotoMode: Boolean = false): DownloadPlatform {
        val parsed = runCatching { URL(url) }.getOrNull() ?: return DownloadPlatform.OTHER
        val host = parsed.host.lowercase(Locale.US)
        val path = parsed.path.lowercase(Locale.US)
        val ext = path.substringAfterLast('/', "").substringAfterLast('.', "")

        return when {
            host == "youtu.be" || host.endsWith(".youtube.com") || host == "youtube.com" ->
                DownloadPlatform.YOUTUBE

            host == "tiktokcdn.com" || host.endsWith(".tiktokcdn.com") -> {
                if (ext in VIDEO_EXTENSIONS) DownloadPlatform.DIRECT_VIDEO else DownloadPlatform.TIKTOK
            }

            host == "tiktok.com" || host.endsWith(".tiktok.com") ||
                host == "tiktokv.com" || host.endsWith(".tiktokv.com") -> {
                if (ext in VIDEO_EXTENSIONS) DownloadPlatform.DIRECT_VIDEO else DownloadPlatform.TIKTOK
            }

            host == "cdninstagram.com" || host.endsWith(".cdninstagram.com") -> {
                if (ext in IMAGE_EXTENSIONS || preferPhotoMode) DownloadPlatform.INSTAGRAM_PHOTO
                else DownloadPlatform.INSTAGRAM_VIDEO
            }

            host == "instagram.com" || host.endsWith(".instagram.com") ||
                host == "instagr.am" || host.endsWith(".instagr.am") -> {
                if (preferPhotoMode) DownloadPlatform.INSTAGRAM_PHOTO else DownloadPlatform.INSTAGRAM_VIDEO
            }

            host == "fbcdn.net" || host.endsWith(".fbcdn.net") -> {
                if (ext in IMAGE_EXTENSIONS || preferPhotoMode) DownloadPlatform.INSTAGRAM_PHOTO
                else if (ext in VIDEO_EXTENSIONS) DownloadPlatform.DIRECT_VIDEO
                else DownloadPlatform.FACEBOOK
            }

            host == "facebook.com" || host.endsWith(".facebook.com") ||
                host == "fb.watch" || host == "fb.com" || host.endsWith(".fb.com") ->
                DownloadPlatform.FACEBOOK

            ext in VIDEO_EXTENSIONS -> DownloadPlatform.DIRECT_VIDEO
            ext in IMAGE_EXTENSIONS -> {
                if (preferPhotoMode) DownloadPlatform.INSTAGRAM_PHOTO else DownloadPlatform.DIRECT_IMAGE
            }
            else -> DownloadPlatform.OTHER
        }
    }

    fun isSafePublicUrl(url: String, allowLoopbackForTest: Boolean = false): Boolean {
        val parsed = runCatching { URL(url) }.getOrNull() ?: return false
        if (!parsed.protocol.equals("http", true) && !parsed.protocol.equals("https", true)) return false
        val host = parsed.host.lowercase(Locale.US)
        if (host.isBlank()) return false
        if (allowLoopbackForTest && (host == "127.0.0.1" || host == "localhost")) return true
        if (host == "localhost" || host == "::1" || host.endsWith(".local")) return false
        return runCatching {
            val addr = InetAddress.getByName(host)
            !addr.isLoopbackAddress && !addr.isSiteLocalAddress && !addr.isLinkLocalAddress && !addr.isAnyLocalAddress
        }.getOrDefault(true)
    }

    suspend fun inspectLink(
        rawInput: String,
        preferPhotoMode: Boolean = false,
        allowLoopbackForTest: Boolean = false
    ): LinkInspectionResult = withContext(Dispatchers.IO) {
        val normalized = normalizeUrl(rawInput)
            ?: return@withContext LinkInspectionResult(
                inputUrl = rawInput,
                resolvedUrl = "",
                platform = DownloadPlatform.OTHER,
                mediaKind = DownloadMediaKind.UNSUPPORTED,
                canDownloadDirectly = false,
                title = "Invalid URL",
                statusTitle = "Invalid Link",
                message = "Please paste a valid http:// or https:// video or image link."
            )

        if (!isSafePublicUrl(normalized, allowLoopbackForTest)) {
            return@withContext LinkInspectionResult(
                inputUrl = rawInput,
                resolvedUrl = normalized,
                platform = DownloadPlatform.OTHER,
                mediaKind = DownloadMediaKind.UNSUPPORTED,
                canDownloadDirectly = false,
                title = "Blocked Local Address",
                statusTitle = "Unsafe Link",
                message = "Local network or loopback URLs cannot be downloaded."
            )
        }

        val initialPlatform = detectPlatform(normalized, preferPhotoMode)

        // YouTube: fetch official public oEmbed metadata ONLY — never bypass DRM/Premium/ToS
        if (initialPlatform == DownloadPlatform.YOUTUBE) {
            val oembed = fetchJsonOEmbed("https://www.youtube.com/oembed?url=${URLEncoder.encode(normalized, "UTF-8")}&format=json")
            val title = oembed?.optString("title")?.takeIf { it.isNotBlank() } ?: "YouTube Video"
            val author = oembed?.optString("author_name").orEmpty()
            val thumb = oembed?.optString("thumbnail_url")?.takeIf { it.startsWith("http") }
            return@withContext LinkInspectionResult(
                inputUrl = rawInput,
                resolvedUrl = normalized,
                platform = DownloadPlatform.YOUTUBE,
                mediaKind = DownloadMediaKind.UNSUPPORTED,
                canDownloadDirectly = false,
                title = title,
                author = author,
                thumbnailUrl = thumb,
                statusTitle = "Official YouTube App Only",
                message = "YouTube does not authorize third-party downloading (DRM & platform policy). To save this video offline, open it in the official YouTube app and use its built-in Download option.",
                officialAppPackage = "com.google.android.youtube",
                officialAppLabel = "Open in YouTube"
            )
        }

        // First probe actual HTTP headers (safely following redirects) to check if it is an authorized direct media stream
        val probe = probeDirectMedia(normalized, allowLoopbackForTest)

        if (probe.isDirectVideo) {
            val resolvedPlatform = when (initialPlatform) {
                DownloadPlatform.TIKTOK,
                DownloadPlatform.FACEBOOK,
                DownloadPlatform.INSTAGRAM_VIDEO,
                DownloadPlatform.INSTAGRAM_PHOTO -> initialPlatform
                else -> DownloadPlatform.DIRECT_VIDEO
            }
            val safeName = buildSafeFileName(
                raw = probe.suggestedFileName.ifBlank { deriveFileNameFromUrl(probe.finalUrl, "video", "mp4") },
                mimeType = probe.mimeType,
                isImage = false
            )
            return@withContext LinkInspectionResult(
                inputUrl = rawInput,
                resolvedUrl = probe.finalUrl,
                platform = resolvedPlatform,
                mediaKind = DownloadMediaKind.VIDEO,
                canDownloadDirectly = true,
                title = safeName.substringBeforeLast('.').replace('_', ' ').ifBlank { "Video" },
                fileName = safeName,
                mimeType = probe.mimeType,
                formatLabel = extensionLabel(safeName, probe.mimeType, isImage = false),
                contentLengthBytes = probe.contentLength,
                supportsRangeResume = probe.supportsRange,
                statusTitle = "Ready to Download",
                message = buildString {
                    append("Verified downloadable video stream (${probe.mimeType}).")
                    if (probe.supportsRange) append(" Pause & resume supported.")
                }
            )
        }

        if (probe.isDirectImage) {
            val resolvedPlatform = if (preferPhotoMode || initialPlatform == DownloadPlatform.INSTAGRAM_PHOTO) {
                DownloadPlatform.INSTAGRAM_PHOTO
            } else {
                DownloadPlatform.DIRECT_IMAGE
            }
            val safeName = buildSafeFileName(
                raw = probe.suggestedFileName.ifBlank { deriveFileNameFromUrl(probe.finalUrl, "photo", "jpg") },
                mimeType = probe.mimeType,
                isImage = true
            )
            val dims = if (probe.contentLength in 1..10_000_000L && allowLoopbackForTest.not()) {
                probeImageResolution(probe.finalUrl)
            } else {
                ""
            }
            return@withContext LinkInspectionResult(
                inputUrl = rawInput,
                resolvedUrl = probe.finalUrl,
                platform = resolvedPlatform,
                mediaKind = DownloadMediaKind.IMAGE,
                canDownloadDirectly = true,
                title = safeName.substringBeforeLast('.').replace('_', ' ').ifBlank { "Image" },
                fileName = safeName,
                mimeType = probe.mimeType,
                formatLabel = extensionLabel(safeName, probe.mimeType, isImage = true),
                resolutionLabel = dims,
                contentLengthBytes = probe.contentLength,
                supportsRangeResume = probe.supportsRange,
                thumbnailUrl = probe.finalUrl,
                statusTitle = "Ready to Download Image",
                message = "Verified original image (${probe.mimeType}). Will be saved to Pictures/WAQAS INSTAGRAM PHOTOS."
            )
        }

        // Platform webpage (HTML / login wall / restricted) — explain honestly without fake scraping
        val finalPlatform = detectPlatform(probe.finalUrl.ifBlank { normalized }, preferPhotoMode)
        return@withContext when (finalPlatform) {
            DownloadPlatform.TIKTOK -> {
                val oembed = fetchJsonOEmbed("https://www.tiktok.com/oembed?url=${URLEncoder.encode(normalized, "UTF-8")}")
                val title = oembed?.optString("title")?.takeIf { it.isNotBlank() } ?: "TikTok Video"
                val author = oembed?.optString("author_name").orEmpty()
                val thumb = oembed?.optString("thumbnail_url")?.takeIf { it.startsWith("http") }
                LinkInspectionResult(
                    inputUrl = rawInput,
                    resolvedUrl = probe.finalUrl.ifBlank { normalized },
                    platform = DownloadPlatform.TIKTOK,
                    mediaKind = DownloadMediaKind.UNSUPPORTED,
                    canDownloadDirectly = false,
                    title = title,
                    author = author,
                    thumbnailUrl = thumb,
                    statusTitle = "Creator-Enabled Save Only",
                    message = "TikTok does not provide an authorized direct video file URL to third-party apps from a webpage link. If the creator enabled downloads, open in TikTok and tap Share → Save Video. You can also paste an authorized direct .mp4 URL.",
                    officialAppPackage = "com.zhiliaoapp.musically",
                    officialAppLabel = "Open in TikTok"
                )
            }

            DownloadPlatform.FACEBOOK -> {
                LinkInspectionResult(
                    inputUrl = rawInput,
                    resolvedUrl = probe.finalUrl.ifBlank { normalized },
                    platform = DownloadPlatform.FACEBOOK,
                    mediaKind = DownloadMediaKind.UNSUPPORTED,
                    canDownloadDirectly = false,
                    title = "Facebook Video",
                    statusTitle = "Permission / Login Required",
                    message = buildPlatformHttpMessage("Facebook", probe.httpCode, probe.errorMessage),
                    officialAppPackage = "com.facebook.katana",
                    officialAppLabel = "Open in Facebook"
                )
            }

            DownloadPlatform.INSTAGRAM_VIDEO -> {
                LinkInspectionResult(
                    inputUrl = rawInput,
                    resolvedUrl = probe.finalUrl.ifBlank { normalized },
                    platform = DownloadPlatform.INSTAGRAM_VIDEO,
                    mediaKind = DownloadMediaKind.UNSUPPORTED,
                    canDownloadDirectly = false,
                    title = "Instagram Video / Reel",
                    statusTitle = "Restricted by Instagram",
                    message = buildPlatformHttpMessage("Instagram", probe.httpCode, probe.errorMessage),
                    officialAppPackage = "com.instagram.android",
                    officialAppLabel = "Open in Instagram"
                )
            }

            DownloadPlatform.INSTAGRAM_PHOTO -> {
                LinkInspectionResult(
                    inputUrl = rawInput,
                    resolvedUrl = probe.finalUrl.ifBlank { normalized },
                    platform = DownloadPlatform.INSTAGRAM_PHOTO,
                    mediaKind = DownloadMediaKind.UNSUPPORTED,
                    canDownloadDirectly = false,
                    title = "Instagram Photo",
                    statusTitle = "Direct Image URL Required",
                    message = "This Instagram webpage did not return a directly accessible image file (${if (probe.httpCode > 0) "HTTP ${probe.httpCode}" else "login/restriction"}). Private content and login bypasses are blocked. Paste an authorized direct JPG/JPEG/PNG URL or open the post in Instagram.",
                    officialAppPackage = "com.instagram.android",
                    officialAppLabel = "Open in Instagram"
                )
            }

            else -> {
                val err = when {
                    probe.errorMessage != null -> probe.errorMessage
                    probe.httpCode == 401 || probe.httpCode == 403 -> "Access denied (HTTP ${probe.httpCode}). Login or authorization is required."
                    probe.httpCode == 404 || probe.httpCode == 410 -> "Link expired or file not found (HTTP ${probe.httpCode})."
                    probe.mimeType.contains("html", ignoreCase = true) ->
                        "This link opened a webpage (text/html), not a direct video or image file. Paste a direct .mp4, .mkv, .webm, .jpg, or .png link."
                    probe.mimeType.isNotBlank() ->
                        "Unsupported file type (${probe.mimeType}). Only video and image files are supported."
                    else -> "Could not detect a downloadable video or image file at this URL."
                }
                LinkInspectionResult(
                    inputUrl = rawInput,
                    resolvedUrl = probe.finalUrl.ifBlank { normalized },
                    platform = finalPlatform,
                    mediaKind = DownloadMediaKind.UNSUPPORTED,
                    canDownloadDirectly = false,
                    title = "Not Directly Downloadable",
                    mimeType = probe.mimeType,
                    statusTitle = "Unsupported or Restricted",
                    message = err
                )
            }
        }
    }

    private fun buildPlatformHttpMessage(platform: String, httpCode: Int, error: String?): String {
        return when {
            error != null -> "$platform check failed: $error"
            httpCode == 401 || httpCode == 403 ->
                "$platform blocked access (HTTP $httpCode). Login or account permission is required, which this app never bypasses."
            httpCode == 404 || httpCode == 410 ->
                "This $platform link appears expired or unavailable (HTTP $httpCode)."
            else ->
                "$platform returned a protected webpage instead of a direct downloadable media URL. This app does not scrape private posts or bypass login. Open the link in the official $platform app, or paste an authorized direct media URL."
        }
    }

    private data class ProbeResult(
        val finalUrl: String = "",
        val httpCode: Int = 0,
        val mimeType: String = "",
        val contentLength: Long = -1L,
        val supportsRange: Boolean = false,
        val suggestedFileName: String = "",
        val errorMessage: String? = null
    ) {
        val isDirectVideo: Boolean
            get() = mimeType.startsWith("video/", ignoreCase = true)
        val isDirectImage: Boolean
            get() = mimeType.startsWith("image/", ignoreCase = true)
    }

    private fun probeDirectMedia(startUrl: String, allowLoopbackForTest: Boolean): ProbeResult {
        var currentUrl = startUrl
        var lastError: String? = null
        repeat(MAX_REDIRECTS + 1) {
            if (!isSafePublicUrl(currentUrl, allowLoopbackForTest)) {
                return ProbeResult(finalUrl = currentUrl, errorMessage = "Redirect blocked for safety.")
            }
            val headAttempt = executeProbeRequest(currentUrl, method = "HEAD", withRangeHeader = false)
            if (headAttempt.redirectLocation != null) {
                currentUrl = resolveRedirect(currentUrl, headAttempt.redirectLocation)
                return@repeat
            }
            // Some CDNs reject HEAD with 403/405/501 — fall back to a 1-byte GET Range probe
            val result = if (headAttempt.httpCode in setOf(403, 405, 501) ||
                (headAttempt.httpCode in 200..299 && headAttempt.mimeType.isBlank())
            ) {
                val getAttempt = executeProbeRequest(currentUrl, method = "GET", withRangeHeader = true)
                if (getAttempt.redirectLocation != null) {
                    currentUrl = resolveRedirect(currentUrl, getAttempt.redirectLocation)
                    return@repeat
                }
                getAttempt
            } else {
                headAttempt
            }

            lastError = result.errorMessage
            if (result.httpCode in 200..299 || result.httpCode == 206) {
                val normalizedMime = result.mimeType.substringBefore(';').trim().lowercase(Locale.US)
                val inferredMime = if (normalizedMime.isBlank() || normalizedMime == "application/octet-stream") {
                    inferMimeFromUrl(currentUrl)
                } else {
                    normalizedMime
                }
                return ProbeResult(
                    finalUrl = currentUrl,
                    httpCode = result.httpCode,
                    mimeType = inferredMime,
                    contentLength = result.contentLength,
                    supportsRange = result.supportsRange,
                    suggestedFileName = result.suggestedFileName
                )
            }
            return ProbeResult(
                finalUrl = currentUrl,
                httpCode = result.httpCode,
                mimeType = result.mimeType.substringBefore(';').trim(),
                errorMessage = result.errorMessage
            )
        }
        return ProbeResult(finalUrl = currentUrl, errorMessage = lastError ?: "Too many redirects.")
    }

    private data class RawHttpProbe(
        val httpCode: Int = 0,
        val mimeType: String = "",
        val contentLength: Long = -1L,
        val supportsRange: Boolean = false,
        val suggestedFileName: String = "",
        val redirectLocation: String? = null,
        val errorMessage: String? = null
    )

    private fun executeProbeRequest(urlStr: String, method: String, withRangeHeader: Boolean): RawHttpProbe {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = method
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", USER_AGENT)
                if (withRangeHeader) setRequestProperty("Range", "bytes=0-0")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                return RawHttpProbe(httpCode = code, redirectLocation = loc)
            }
            val mime = conn.contentType.orEmpty()
            val contentRange = conn.getHeaderField("Content-Range")
            val totalFromRange = contentRange?.substringAfter('/', "")?.toLongOrNull() ?: -1L
            val length = if (totalFromRange > 0L) totalFromRange else conn.contentLengthLong
            val acceptRanges = conn.getHeaderField("Accept-Ranges").orEmpty()
            val supportsRange = code == 206 || acceptRanges.contains("bytes", ignoreCase = true)
            val disposition = conn.getHeaderField("Content-Disposition").orEmpty()
            val suggested = extractFileNameFromDisposition(disposition)
            RawHttpProbe(
                httpCode = code,
                mimeType = mime,
                contentLength = length,
                supportsRange = supportsRange,
                suggestedFileName = suggested
            )
        } catch (e: Throwable) {
            RawHttpProbe(errorMessage = e.message ?: "Network error while checking link.")
        } finally {
            conn?.disconnect()
        }
    }

    private fun fetchJsonOEmbed(oembedUrl: String): JSONObject? {
        var conn: HttpURLConnection? = null
        return runCatching {
            val connection = (URL(oembedUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 6_000
                setRequestProperty("User-Agent", USER_AGENT)
            }
            conn = connection
            if (connection.responseCode !in 200..299) return null
            val body = BufferedReader(InputStreamReader(connection.inputStream)).use { it.readText() }
            JSONObject(body)
        }.getOrNull().also { conn?.disconnect() }
    }

    private fun probeImageResolution(imageUrl: String): String {
        var conn: HttpURLConnection? = null
        return runCatching {
            val connection = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 6_000
                setRequestProperty("User-Agent", USER_AGENT)
            }
            conn = connection
            if (connection.responseCode !in 200..299) return ""
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            connection.inputStream.use { input ->
                var total = 0
                while (total < 256 * 1024) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    total += n
                }
            }
            val bytes = out.toByteArray()
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (opts.outWidth > 0 && opts.outHeight > 0) "${opts.outWidth}×${opts.outHeight}" else ""
        }.getOrDefault("").also { conn?.disconnect() }
    }

    private fun resolveRedirect(baseUrl: String, location: String): String {
        return runCatching { URL(URL(baseUrl), location).toString() }.getOrDefault(location)
    }

    fun inferMimeFromUrl(url: String): String {
        val ext = runCatching { URL(url).path }.getOrDefault(url)
            .substringAfterLast('/', "")
            .substringAfterLast('.', "")
            .lowercase(Locale.US)
        return when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "3gp" -> "video/3gpp"
            "avi" -> "video/x-msvideo"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> ""
        }
    }

    fun extractFileNameFromDisposition(header: String): String {
        if (header.isBlank()) return ""
        val utf8 = Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(header)?.groupValues?.get(1)
        if (!utf8.isNullOrBlank()) {
            return runCatching { java.net.URLDecoder.decode(utf8, "UTF-8") }.getOrDefault(utf8).trim('"')
        }
        return Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(header)?.groupValues?.get(1)?.trim().orEmpty()
    }

    fun deriveFileNameFromUrl(url: String, fallbackPrefix: String, fallbackExt: String): String {
        val segment = runCatching { Uri.parse(url).lastPathSegment }.getOrNull().orEmpty()
        val cleaned = segment.substringBefore('?').replace(Regex("[^A-Za-z0-9._-]"), "_")
        return if (cleaned.length >= 3 && cleaned.contains('.')) cleaned
        else "${fallbackPrefix}_${System.currentTimeMillis()}.$fallbackExt"
    }

    fun buildSafeFileName(raw: String, mimeType: String, isImage: Boolean): String {
        val sanitized = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._\\- ]"), "_")
            .trim()
            .take(80)
            .ifBlank { "${if (isImage) "photo" else "video"}_${System.currentTimeMillis()}" }
        val ext = extForMime(mimeType, isImage)
        return if (sanitized.substringAfterLast('.', "").lowercase(Locale.US) in (VIDEO_EXTENSIONS + IMAGE_EXTENSIONS)) {
            sanitized
        } else {
            "${sanitized.substringBeforeLast('.')}.$ext"
        }
    }

    private fun extForMime(mimeType: String, isImage: Boolean): String {
        return when (mimeType.lowercase(Locale.US)) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/jpeg", "image/jpg" -> "jpg"
            "video/webm" -> "webm"
            "video/x-matroska" -> "mkv"
            "video/quicktime" -> "mov"
            "video/3gpp" -> "3gp"
            "video/x-msvideo" -> "avi"
            else -> if (isImage) "jpg" else "mp4"
        }
    }

    private fun extensionLabel(fileName: String, mimeType: String, isImage: Boolean): String {
        val ext = fileName.substringAfterLast('.', "").uppercase(Locale.US)
        return if (ext.length in 2..5) ext else extForMime(mimeType, isImage).uppercase(Locale.US)
    }
}
