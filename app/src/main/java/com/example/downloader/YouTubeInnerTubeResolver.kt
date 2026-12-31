package com.example.downloader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

internal class YouTubeInnerTubeResolver(
    private val fetchPage: (url: String, userAgent: String, referer: String?) -> HttpTextResult?,
    private val postJson: (url: String, jsonBody: String, userAgent: String, extraHeaders: Map<String, String>) -> String?,
    private val isSafePublicTarget: (String) -> Boolean
) {
    suspend fun resolve(url: String): ResolveResult = withContext(Dispatchers.IO) {
        val videoId = extractVideoId(url)
        var title = "YouTube Video"
        var author = ""
        var thumb = if (videoId != null) "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" else ""

        // 1. Official public oEmbed metadata
        runCatching {
            val encoded = URLEncoder.encode(url, "UTF-8")
            val oembed = fetchPage(
                "https://www.youtube.com/oembed?url=$encoded&format=json",
                MediaUrlResolver.DESKTOP_UA,
                "https://www.youtube.com/"
            )?.body
            if (!oembed.isNullOrBlank()) {
                val obj = JSONObject(oembed)
                title = obj.optString("title").ifBlank { title }
                author = obj.optString("author_name")
                thumb = obj.optString("thumbnail_url").ifBlank { thumb }
            }
        }

        // 2. Fetch watch page HTML once to discover live INNERTUBE_API_KEY, VISITOR_DATA and embedded player JSON
        val watchUrl = if (videoId != null) "https://www.youtube.com/watch?v=$videoId&bpctr=9999999999&has_verified=1" else url
        val html = fetchPage(watchUrl, MediaUrlResolver.DESKTOP_UA, "https://www.youtube.com/")?.body.orEmpty()

        val items = linkedMapOf<String, DownloadableMedia>()
        val apiKey = Regex(""""INNERTUBE_API_KEY"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
        val visitorData = Regex(""""VISITOR_DATA"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)

        // 3. Try InnerTube /youtubei/v1/player across multiple official client profiles
        if (videoId != null && !apiKey.isNullOrBlank()) {
            val clients = listOf(
                ClientProfile(
                    name = "ANDROID",
                    clientIdHeader = "3",
                    version = "20.10.38",
                    userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
                    extraClientFields = mapOf("androidSdkVersion" to 34, "osName" to "Android", "osVersion" to "14"),
                    includeOriginReferer = false
                ),
                ClientProfile(
                    name = "ANDROID_VR",
                    clientIdHeader = "28",
                    version = "1.60.19",
                    userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                    extraClientFields = mapOf("deviceMake" to "Oculus", "deviceModel" to "Quest 3", "osName" to "Android", "osVersion" to "12L", "androidSdkVersion" to 32),
                    includeOriginReferer = false
                ),
                ClientProfile(
                    name = "IOS",
                    clientIdHeader = "5",
                    version = "20.10.4",
                    userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                    extraClientFields = mapOf("deviceMake" to "Apple", "deviceModel" to "iPhone16,2", "osName" to "iPhone", "osVersion" to "18.3.2.22D82"),
                    includeOriginReferer = false
                ),
                ClientProfile(
                    name = "MWEB",
                    clientIdHeader = "2",
                    version = "2.20250101.00.00",
                    userAgent = MediaUrlResolver.MOBILE_UA,
                    extraClientFields = mapOf("osName" to "Android", "osVersion" to "14"),
                    includeOriginReferer = true
                ),
                ClientProfile(
                    name = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                    clientIdHeader = "85",
                    version = "2.0",
                    userAgent = MediaUrlResolver.DESKTOP_UA,
                    extraClientFields = emptyMap(),
                    includeThirdParty = true,
                    includeOriginReferer = true
                )
            )

            for (profile in clients) {
                val payload = buildPlayerPayload(videoId, profile, visitorData)
                val headers = buildMap {
                    put("X-YouTube-Client-Name", profile.clientIdHeader)
                    put("X-YouTube-Client-Version", profile.version)
                    put("Origin", "https://www.youtube.com")
                    if (!visitorData.isNullOrBlank()) put("X-Goog-Visitor-Id", visitorData)
                }
                val endpoint = "https://www.youtube.com/youtubei/v1/player?key=$apiKey&prettyPrint=false"
                val jsonText = postJson(endpoint, payload, profile.userAgent, headers) ?: continue
                val parsed = parsePlayerJson(
                    jsonText = jsonText,
                    fallbackTitle = title,
                    fallbackAuthor = author,
                    fallbackThumb = thumb,
                    pageUrl = url,
                    requestUa = profile.userAgent,
                    includeRefererHeader = profile.includeOriginReferer,
                    isSafePublicTarget = isSafePublicTarget
                )
                title = parsed.title
                author = parsed.author
                thumb = parsed.thumb
                parsed.items.forEach { items.putIfAbsent(it.mediaUrl + "|" + (it.audioCompanionUrl.orEmpty()), it) }
                // Stop early only once we actually have a progressive (audio+video) MP4 stream
                if (items.values.any { it.kind == MediaKind.VIDEO && it.audioCompanionUrl == null }) break
            }
        }

        // 4. Fallback: inspect ytInitialPlayerResponse embedded directly in watch HTML
        if (items.values.none { it.kind == MediaKind.VIDEO } && html.isNotBlank()) {
            MediaUrlResolver.extractBalancedJson(html, "ytInitialPlayerResponse =")?.let { embeddedJson ->
                val parsed = parsePlayerJson(
                    jsonText = embeddedJson,
                    fallbackTitle = title,
                    fallbackAuthor = author,
                    fallbackThumb = thumb,
                    pageUrl = url,
                    requestUa = MediaUrlResolver.DESKTOP_UA,
                    includeRefererHeader = true,
                    isSafePublicTarget = isSafePublicTarget
                )
                title = parsed.title
                author = parsed.author
                thumb = parsed.thumb
                parsed.items.forEach { items.putIfAbsent(it.mediaUrl + "|" + (it.audioCompanionUrl.orEmpty()), it) }
            }
        }

        if (items.isNotEmpty()) {
            // Sort: progressive/muxed VIDEO first (highest quality first), then adaptive VIDEO, then AUDIO last
            val sorted = items.values.sortedWith(
                compareBy<DownloadableMedia> {
                    when {
                        it.kind == MediaKind.VIDEO && it.audioCompanionUrl == null -> 0
                        it.kind == MediaKind.VIDEO -> 1
                        else -> 2
                    }
                }.thenByDescending { parseQualityScore(it.qualityLabel) }
            ).distinctBy { "${it.kind}_${it.qualityLabel}_${it.audioCompanionUrl != null}" }

            return@withContext ResolveResult.Success(
                pageTitle = title.take(100),
                author = author,
                thumbnailUrl = thumb,
                platform = SocialPlatform.YOUTUBE,
                pageUrl = url,
                items = sorted
            )
        }

        ResolveResult.NeedsBrowser(
            url = url,
            platform = SocialPlatform.YOUTUBE,
            title = title,
            thumbnailUrl = thumb,
            reason = "YouTube encrypted or restricted direct download links for this video. Tap Open in Smart Browser to play and capture it live."
        )
    }

    private data class ClientProfile(
        val name: String,
        val clientIdHeader: String,
        val version: String,
        val userAgent: String,
        val extraClientFields: Map<String, Any>,
        val includeThirdParty: Boolean = false,
        val includeOriginReferer: Boolean = false
    )

    private fun buildPlayerPayload(videoId: String, profile: ClientProfile, visitorData: String?): String {
        val clientObj = JSONObject().apply {
            put("clientName", profile.name)
            put("clientVersion", profile.version)
            put("hl", "en")
            put("gl", "US")
            if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
            profile.extraClientFields.forEach { (k, v) -> put(k, v) }
        }
        val contextObj = JSONObject().apply {
            put("client", clientObj)
            if (profile.includeThirdParty) {
                put("thirdParty", JSONObject().put("embedUrl", "https://www.youtube.com/"))
            }
        }
        return JSONObject().apply {
            put("context", contextObj)
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }.toString()
    }

    internal data class ParsedPlayer(
        val title: String,
        val author: String,
        val thumb: String,
        val items: List<DownloadableMedia>
    )

    companion object {
        internal fun parsePlayerJson(
            jsonText: String,
            fallbackTitle: String,
            fallbackAuthor: String,
            fallbackThumb: String,
            pageUrl: String,
            requestUa: String,
            includeRefererHeader: Boolean,
            isSafePublicTarget: (String) -> Boolean
        ): ParsedPlayer {
            var title = fallbackTitle
            var author = fallbackAuthor
            var thumb = fallbackThumb
            val out = mutableListOf<DownloadableMedia>()

            runCatching {
                val root = JSONObject(jsonText)
                val details = root.optJSONObject("videoDetails")
                if (details != null) {
                    if (title == "YouTube Video") title = details.optString("title").ifBlank { title }
                    if (author.isBlank()) author = details.optString("author")
                    val thumbs = details.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                    if (thumbs != null && thumbs.length() > 0 && thumb.isBlank()) {
                        thumb = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url").orEmpty()
                    }
                }
                val streaming = root.optJSONObject("streamingData") ?: return@runCatching
                val headers = buildMap {
                    put("User-Agent", requestUa)
                    if (includeRefererHeader) put("Referer", "https://www.youtube.com/")
                }

                // 1. Progressive combined audio+video streams (best for direct MP4 Gallery save)
                val progressive = streaming.optJSONArray("formats")
                if (progressive != null) {
                    for (i in 0 until progressive.length()) {
                        val f = progressive.optJSONObject(i) ?: continue
                        val directUrl = f.optString("url").trim()
                        if (directUrl.isBlank() || !isSafePublicTarget(directUrl)) continue
                        val mime = f.optString("mimeType").substringBefore(';').trim().ifBlank { "video/mp4" }
                        val quality = f.optString("qualityLabel").ifBlank { f.optString("quality").ifBlank { "MP4" } }
                        val size = f.optString("contentLength").toLongOrNull() ?: -1L
                        out.add(
                            DownloadableMedia(
                                id = MediaUrlResolver.shortHash(directUrl),
                                title = title,
                                mediaUrl = directUrl,
                                thumbnailUrl = thumb,
                                mimeType = mime,
                                qualityLabel = "$quality Video",
                                formatLabel = if (mime.contains("webm")) "WEBM" else "MP4",
                                kind = MediaKind.VIDEO,
                                sizeBytesEstimate = size,
                                headers = headers,
                                platform = SocialPlatform.YOUTUBE,
                                pageUrl = pageUrl
                            )
                        )
                    }
                }

                // 2. Adaptive video & audio streams (so YouTube Shorts / HD videos work even when `formats` is empty!)
                val adaptive = streaming.optJSONArray("adaptiveFormats")
                var bestAudioMp4Url: String? = null
                var bestAudioMp4Bitrate = -1
                var bestAudioAnyUrl: String? = null
                var bestAudioAnyMime: String? = null
                var bestAudioAnySize = -1L

                data class AdaptiveVideo(
                    val url: String,
                    val mime: String,
                    val codecs: String,
                    val height: Int,
                    val qualityLabel: String,
                    val sizeBytes: Long
                )
                val adaptiveVideos = mutableListOf<AdaptiveVideo>()

                if (adaptive != null) {
                    for (i in 0 until adaptive.length()) {
                        val f = adaptive.optJSONObject(i) ?: continue
                        val directUrl = f.optString("url").trim()
                        if (directUrl.isBlank() || !isSafePublicTarget(directUrl)) continue
                        val rawMime = f.optString("mimeType").lowercase(Locale.ROOT)
                        val baseMime = rawMime.substringBefore(';').trim()
                        val codecs = rawMime.substringAfter("codecs=", "").trim('"', ' ')
                        val size = f.optString("contentLength").toLongOrNull() ?: -1L

                        if (baseMime == "audio/mp4" || baseMime == "audio/webm") {
                            val bitrate = f.optInt("bitrate", 0)
                            if (baseMime == "audio/mp4" && bitrate > bestAudioMp4Bitrate) {
                                bestAudioMp4Bitrate = bitrate
                                bestAudioMp4Url = directUrl
                            }
                            if (bestAudioAnyUrl == null || baseMime == "audio/mp4") {
                                bestAudioAnyUrl = directUrl
                                bestAudioAnyMime = baseMime
                                bestAudioAnySize = size
                            }
                        } else if (baseMime == "video/mp4" || baseMime == "video/webm") {
                            val height = f.optInt("height", 0)
                            val label = f.optString("qualityLabel").ifBlank { if (height > 0) "${height}p" else "HD" }
                            adaptiveVideos.add(AdaptiveVideo(directUrl, baseMime, codecs, height, label, size))
                        }
                    }
                }

                // Prefer H.264/AVC1 MP4 adaptive streams (best Android Gallery & MediaMuxer compatibility), capped up to 1080p
                val mp4AvcVideos = adaptiveVideos
                    .filter { it.mime == "video/mp4" && (it.codecs.contains("avc1") || it.codecs.isBlank()) }
                    .sortedByDescending { it.height }
                val fallbackVideos = adaptiveVideos
                    .filterNot { it in mp4AvcVideos }
                    .sortedByDescending { it.height }

                val chosenVideos = (mp4AvcVideos.ifEmpty { fallbackVideos })
                    .filter { it.height <= 1080 || mp4AvcVideos.isEmpty() }
                    .distinctBy { it.qualityLabel }
                    .take(4)

                chosenVideos.forEach { v ->
                    val canMuxWithM4a = v.mime == "video/mp4" && bestAudioMp4Url != null
                    out.add(
                        DownloadableMedia(
                            id = MediaUrlResolver.shortHash(v.url),
                            title = title,
                            mediaUrl = v.url,
                            thumbnailUrl = thumb,
                            mimeType = v.mime,
                            qualityLabel = if (canMuxWithM4a) "${v.qualityLabel} Video + Audio" else "${v.qualityLabel} Video",
                            formatLabel = if (v.mime == "video/webm") "WEBM" else "MP4",
                            kind = MediaKind.VIDEO,
                            sizeBytesEstimate = v.sizeBytes,
                            headers = headers,
                            platform = SocialPlatform.YOUTUBE,
                            pageUrl = pageUrl,
                            audioCompanionUrl = if (canMuxWithM4a) bestAudioMp4Url else null,
                            audioCompanionMime = if (canMuxWithM4a) "audio/mp4" else null
                        )
                    )
                }

                if (bestAudioAnyUrl != null && bestAudioAnyMime != null) {
                    out.add(
                        DownloadableMedia(
                            id = MediaUrlResolver.shortHash(bestAudioAnyUrl),
                            title = "${title}_audio",
                            mediaUrl = bestAudioAnyUrl,
                            thumbnailUrl = thumb,
                            mimeType = bestAudioAnyMime,
                            qualityLabel = "Audio Only",
                            formatLabel = if (bestAudioAnyMime == "audio/mp4") "M4A" else "WEBM",
                            kind = MediaKind.AUDIO,
                            sizeBytesEstimate = bestAudioAnySize,
                            headers = headers,
                            platform = SocialPlatform.YOUTUBE,
                            pageUrl = pageUrl
                        )
                    )
                }
            }
            return ParsedPlayer(title, author, thumb, out)
        }

        private fun parseQualityScore(label: String): Int =
            Regex("""(\d{3,4})p""").find(label)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0

        fun extractVideoId(url: String): String? {
            val patterns = listOf(
                Regex("""youtube\.com/shorts/([A-Za-z0-9_-]{11})""", RegexOption.IGNORE_CASE),
                Regex("""youtube\.com/live/([A-Za-z0-9_-]{11})""", RegexOption.IGNORE_CASE),
                Regex("""youtube\.com/embed/([A-Za-z0-9_-]{11})""", RegexOption.IGNORE_CASE),
                Regex("""youtu\.be/([A-Za-z0-9_-]{11})""", RegexOption.IGNORE_CASE),
                Regex("""[?&]v=([A-Za-z0-9_-]{11})""", RegexOption.IGNORE_CASE)
            )
            for (p in patterns) {
                p.find(url)?.groupValues?.getOrNull(1)?.let { return it }
            }
            return null
        }

        fun decodeQueryParamUrl(raw: String): String? =
            runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull()
    }
}
