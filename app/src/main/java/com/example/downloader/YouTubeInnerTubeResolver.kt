package com.example.downloader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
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

        // 2. Fetch watch page HTML once to discover live INNERTUBE_API_KEY and embedded player JSON
        val watchUrl = if (videoId != null) "https://www.youtube.com/watch?v=$videoId&bpctr=9999999999&has_verified=1" else url
        val html = fetchPage(watchUrl, MediaUrlResolver.DESKTOP_UA, "https://www.youtube.com/")?.body.orEmpty()

        val items = linkedMapOf<String, DownloadableMedia>()
        val apiKey = Regex(""""INNERTUBE_API_KEY"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
        val visitorData = Regex(""""VISITOR_DATA"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)

        // 3. Try InnerTube /youtubei/v1/player using multiple official client profiles
        if (videoId != null && !apiKey.isNullOrBlank()) {
            val clients = listOf(
                ClientProfile(
                    name = "ANDROID_VR",
                    clientIdHeader = "28",
                    version = "1.60.19",
                    userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                    extraClientFields = mapOf("deviceMake" to "Oculus", "deviceModel" to "Quest 3", "osName" to "Android", "osVersion" to "12L", "androidSdkVersion" to 32)
                ),
                ClientProfile(
                    name = "IOS",
                    clientIdHeader = "5",
                    version = "20.10.4",
                    userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                    extraClientFields = mapOf("deviceMake" to "Apple", "deviceModel" to "iPhone16,2", "osName" to "iPhone", "osVersion" to "18.3.2.22D82")
                ),
                ClientProfile(
                    name = "ANDROID",
                    clientIdHeader = "3",
                    version = "20.10.38",
                    userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
                    extraClientFields = mapOf("androidSdkVersion" to 34, "osName" to "Android", "osVersion" to "14")
                ),
                ClientProfile(
                    name = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                    clientIdHeader = "85",
                    version = "2.0",
                    userAgent = MediaUrlResolver.DESKTOP_UA,
                    extraClientFields = mapOf("thirdParty" to null),
                    includeThirdParty = true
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
                    requestUa = profile.userAgent
                )
                title = parsed.title
                author = parsed.author
                thumb = parsed.thumb
                parsed.items.forEach { items.putIfAbsent(it.mediaUrl, it) }
                if (items.values.any { it.kind == MediaKind.VIDEO }) break
            }
        }

        // 4. Fallback: inspect ytInitialPlayerResponse embedded directly in watch HTML
        if (items.isEmpty() && html.isNotBlank()) {
            MediaUrlResolver.extractBalancedJson(html, "ytInitialPlayerResponse =")?.let { embeddedJson ->
                val parsed = parsePlayerJson(
                    jsonText = embeddedJson,
                    fallbackTitle = title,
                    fallbackAuthor = author,
                    fallbackThumb = thumb,
                    pageUrl = url,
                    requestUa = MediaUrlResolver.DESKTOP_UA
                )
                title = parsed.title
                author = parsed.author
                thumb = parsed.thumb
                parsed.items.forEach { items.putIfAbsent(it.mediaUrl, it) }
            }
        }

        if (items.isNotEmpty()) {
            val sorted = items.values.sortedWith(
                compareBy<DownloadableMedia> { if (it.kind == MediaKind.VIDEO) 0 else 1 }
                    .thenByDescending { parseQualityScore(it.qualityLabel) }
            )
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
        val extraClientFields: Map<String, Any?>,
        val includeThirdParty: Boolean = false
    )

    private fun buildPlayerPayload(videoId: String, profile: ClientProfile, visitorData: String?): String {
        val clientObj = JSONObject().apply {
            put("clientName", profile.name)
            put("clientVersion", profile.version)
            put("hl", "en")
            put("gl", "US")
            if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
            profile.extraClientFields.forEach { (k, v) ->
                if (v != null) put(k, v)
            }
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

    private data class ParsedPlayer(
        val title: String,
        val author: String,
        val thumb: String,
        val items: List<DownloadableMedia>
    )

    private fun parsePlayerJson(
        jsonText: String,
        fallbackTitle: String,
        fallbackAuthor: String,
        fallbackThumb: String,
        pageUrl: String,
        requestUa: String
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
            val headers = mapOf("User-Agent" to requestUa, "Referer" to "https://www.youtube.com/")

            // 1. Combined audio+video progressive formats (best for direct MP4 saving to Gallery)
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

            // 2. Direct audio-only M4A fallback when exposed unencrypted
            val adaptive = streaming.optJSONArray("adaptiveFormats")
            if (adaptive != null) {
                var addedAudio = false
                for (i in 0 until adaptive.length()) {
                    val f = adaptive.optJSONObject(i) ?: continue
                    val mime = f.optString("mimeType").substringBefore(';').trim().lowercase(Locale.ROOT)
                    if (!addedAudio && (mime == "audio/mp4" || mime == "audio/webm")) {
                        val directUrl = f.optString("url").trim()
                        if (directUrl.isNotBlank() && isSafePublicTarget(directUrl)) {
                            val size = f.optString("contentLength").toLongOrNull() ?: -1L
                            out.add(
                                DownloadableMedia(
                                    id = MediaUrlResolver.shortHash(directUrl),
                                    title = "${title}_audio",
                                    mediaUrl = directUrl,
                                    thumbnailUrl = thumb,
                                    mimeType = if (mime == "audio/mp4") "audio/mp4" else "audio/webm",
                                    qualityLabel = "Audio Only",
                                    formatLabel = if (mime == "audio/mp4") "M4A" else "WEBM",
                                    kind = MediaKind.AUDIO,
                                    sizeBytesEstimate = size,
                                    headers = headers,
                                    platform = SocialPlatform.YOUTUBE,
                                    pageUrl = pageUrl
                                )
                            )
                            addedAudio = true
                        }
                    }
                }
            }
        }
        return ParsedPlayer(title, author, thumb, out)
    }

    private fun parseQualityScore(label: String): Int =
        Regex("""(\d{3,4})p""").find(label)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0

    companion object {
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
