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
    private val isSafePublicTarget: (String) -> Boolean,
    private val probeUrl: (url: String, headers: Map<String, String>) -> Int = { _, _ -> 200 }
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

        // 2. Fetch watch HTML (with embed fallback) to discover live INNERTUBE_API_KEY & VISITOR_DATA
        val watchUrl = if (videoId != null) "https://www.youtube.com/watch?v=$videoId&bpctr=9999999999&has_verified=1" else url
        var html = fetchPage(watchUrl, MediaUrlResolver.DESKTOP_UA, "https://www.youtube.com/")?.body.orEmpty()
        var apiKey = Regex(""""INNERTUBE_API_KEY"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
        var visitorData = Regex(""""VISITOR_DATA"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.getOrNull(1)

        if (videoId != null && apiKey.isNullOrBlank()) {
            val embedHtml = fetchPage(
                "https://www.youtube.com/embed/$videoId",
                MediaUrlResolver.DESKTOP_UA,
                "https://www.youtube.com/"
            )?.body.orEmpty()
            if (embedHtml.isNotBlank()) {
                if (html.isBlank()) html = embedHtml
                apiKey = Regex(""""INNERTUBE_API_KEY"\s*:\s*"([^"]+)"""").find(embedHtml)?.groupValues?.getOrNull(1)
                if (visitorData.isNullOrBlank()) {
                    visitorData = Regex(""""VISITOR_DATA"\s*:\s*"([^"]+)"""").find(embedHtml)?.groupValues?.getOrNull(1)
                }
            }
        }

        val verifiedItems = linkedMapOf<String, DownloadableMedia>()
        val unverifiedItems = linkedMapOf<String, DownloadableMedia>()
        var sawBlocked403 = false
        val isMusicUrl = url.lowercase(Locale.ROOT).contains("music.youtube.com")

        fun evaluateParsedCandidate(parsed: ParsedPlayer) {
            if (parsed.items.isEmpty()) return
            title = parsed.title
            author = parsed.author
            thumb = parsed.thumb

            val rankedVideos = parsed.items
                .filter { it.kind == MediaKind.VIDEO }
                .sortedWith(
                    compareBy<DownloadableMedia> {
                        when {
                            it.audioCompanionUrl == null && !it.qualityLabel.contains("No Audio") -> 0
                            it.audioCompanionUrl != null -> 1
                            else -> 2
                        }
                    }.thenByDescending { parseQualityScore(it.qualityLabel) }
                )

            // Probe top candidates (best muxable/adaptive + best progressive if available) so we never return a 403-blocked client!
            val toProbe = buildList {
                rankedVideos.firstOrNull()?.let { add(it) }
                rankedVideos.firstOrNull { it.audioCompanionUrl == null && !it.qualityLabel.contains("No Audio") }
                    ?.let { prog -> if (none { it.mediaUrl == prog.mediaUrl }) add(prog) }
                rankedVideos.firstOrNull { it.mediaUrl !in map { m -> m.mediaUrl } && parseQualityScore(it.qualityLabel) in 360..720 }
                    ?.let { add(it) }
            }.take(3)

            var anyClientVideoVerified = false
            val verifiedUrls = hashSetOf<String>()
            val blockedUrls = hashSetOf<String>()

            for (candidate in toProbe) {
                val videoCode = probeUrl(candidate.mediaUrl, candidate.headers)
                if (videoCode in 200..299) {
                    val companionUrl = candidate.audioCompanionUrl
                    if (companionUrl != null) {
                        val audioCode = probeUrl(companionUrl, candidate.headers)
                        if (audioCode in 200..299) {
                            verifiedItems.putIfAbsent(candidate.mediaUrl + "|" + companionUrl, candidate)
                            verifiedUrls.add(candidate.mediaUrl)
                            anyClientVideoVerified = true
                        } else if (audioCode == 403 || audioCode == 401 || audioCode == 410) {
                            sawBlocked403 = true
                            // Still keep video-only as lower-priority fallback only if we didn't find a better audio pair
                            unverifiedItems.putIfAbsent(candidate.mediaUrl + "|" + companionUrl, candidate)
                        } else {
                            verifiedItems.putIfAbsent(candidate.mediaUrl + "|" + companionUrl, candidate)
                            verifiedUrls.add(candidate.mediaUrl)
                            anyClientVideoVerified = true
                        }
                    } else {
                        verifiedItems.putIfAbsent(candidate.mediaUrl + "|", candidate)
                        verifiedUrls.add(candidate.mediaUrl)
                        anyClientVideoVerified = true
                    }
                } else if (videoCode == 403 || videoCode == 401 || videoCode == 410) {
                    sawBlocked403 = true
                    blockedUrls.add(candidate.mediaUrl)
                } else {
                    // Transient/timeout (-1): keep only as unverified fallback
                    unverifiedItems.putIfAbsent(candidate.mediaUrl + "|" + candidate.audioCompanionUrl.orEmpty(), candidate)
                }
            }

            // Include remaining non-blocked streams from a verified client (e.g., 720p/480p/Audio Only)
            if (anyClientVideoVerified) {
                parsed.items.forEach { item ->
                    if (item.mediaUrl in blockedUrls) return@forEach
                    val key = item.mediaUrl + "|" + item.audioCompanionUrl.orEmpty()
                    if (item.mediaUrl in verifiedUrls || item.kind == MediaKind.AUDIO) {
                        verifiedItems.putIfAbsent(key, item)
                    } else {
                        unverifiedItems.putIfAbsent(key, item)
                    }
                }
            } else if (isMusicUrl) {
                parsed.items.filter { it.kind == MediaKind.AUDIO }.forEach { audio ->
                    val code = probeUrl(audio.mediaUrl, audio.headers)
                    if (code in 200..299) {
                        verifiedItems.putIfAbsent(audio.mediaUrl + "|", audio)
                    } else if (code == 403 || code == 401 || code == 410) {
                        sawBlocked403 = true
                    } else {
                        unverifiedItems.putIfAbsent(audio.mediaUrl + "|", audio)
                    }
                }
            }
        }

        // 3. Try InnerTube /youtubei/v1/player across multiple official client profiles
        //    Order prioritizes clients most likely to yield non-403 direct googlevideo.com URLs.
        if (videoId != null && !apiKey.isNullOrBlank()) {
            val clients = listOf(
                ClientProfile(
                    name = "ANDROID_VR",
                    clientIdHeader = "28",
                    version = "1.61.48",
                    userAgent = "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                    extraClientFields = mapOf("deviceMake" to "Oculus", "deviceModel" to "Quest 3", "osName" to "Android", "osVersion" to "12L", "androidSdkVersion" to 32),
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
                    name = "ANDROID",
                    clientIdHeader = "3",
                    version = "20.10.38",
                    userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
                    extraClientFields = mapOf("androidSdkVersion" to 34, "osName" to "Android", "osVersion" to "14"),
                    includeOriginReferer = false
                ),
                ClientProfile(
                    name = "ANDROID_CREATOR",
                    clientIdHeader = "14",
                    version = "23.47.101",
                    userAgent = "com.google.android.apps.youtube.creator/23.47.101 (Linux; U; Android 14) gzip",
                    extraClientFields = mapOf("androidSdkVersion" to 34, "osName" to "Android", "osVersion" to "14"),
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
                    name = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                    clientIdHeader = "85",
                    version = "2.0",
                    userAgent = MediaUrlResolver.DESKTOP_UA,
                    extraClientFields = emptyMap(),
                    includeThirdParty = true,
                    includeOriginReferer = false
                ),
                ClientProfile(
                    name = "WEB_EMBEDDED_PLAYER",
                    clientIdHeader = "56",
                    version = "1.20250101.00.00",
                    userAgent = MediaUrlResolver.DESKTOP_UA,
                    extraClientFields = emptyMap(),
                    includeThirdParty = true,
                    includeOriginReferer = true
                ),
                ClientProfile(
                    name = "MWEB",
                    clientIdHeader = "2",
                    version = "2.20250101.00.00",
                    userAgent = MediaUrlResolver.MOBILE_UA,
                    extraClientFields = mapOf("osName" to "Android", "osVersion" to "14"),
                    includeOriginReferer = true
                )
            )

            for (profile in clients) {
                val payload = buildPlayerPayload(videoId, profile, visitorData)
                val headers = buildMap {
                    put("X-YouTube-Client-Name", profile.clientIdHeader)
                    put("X-YouTube-Client-Version", profile.version)
                    if (profile.includeOriginReferer) {
                        put("Origin", "https://www.youtube.com")
                        put("Referer", "https://www.youtube.com/")
                    }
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
                evaluateParsedCandidate(parsed)
                // Stop early only once we have a PROBE-VERIFIED progressive MP4 or muxable Video+Audio pair
                if (verifiedItems.values.any {
                        it.kind == MediaKind.VIDEO &&
                            (it.audioCompanionUrl != null || !it.qualityLabel.contains("No Audio"))
                    }
                ) {
                    break
                }
            }
        }

        // 4. Fallback: inspect ytInitialPlayerResponse embedded directly in watch HTML
        if (verifiedItems.values.none { it.kind == MediaKind.VIDEO } && html.isNotBlank()) {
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
                evaluateParsedCandidate(parsed)
            }
        }

        val combined = if (verifiedItems.isNotEmpty()) {
            // Only keep verified items (plus any non-blocked backup options AFTER verified items)
            linkedMapOf<String, DownloadableMedia>().apply {
                putAll(verifiedItems)
            }
        } else {
            unverifiedItems
        }

        val hasAnyVideo = combined.values.any { it.kind == MediaKind.VIDEO }

        if (combined.isNotEmpty() && (hasAnyVideo || isMusicUrl)) {
            // Sort: progressive MP4 first, then muxable adaptive VIDEO+AUDIO, then video-only, then AUDIO last
            val sorted = combined.values.sortedWith(
                compareBy<DownloadableMedia> {
                    when {
                        it.kind == MediaKind.VIDEO && it.audioCompanionUrl == null && !it.qualityLabel.contains("No Audio") -> 0
                        it.kind == MediaKind.VIDEO && it.audioCompanionUrl != null -> 1
                        it.kind == MediaKind.VIDEO -> 2
                        else -> 3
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

        val reason = if (sawBlocked403) {
            "YouTube blocked direct downloads (HTTP 403) for this video. Tap Open in Smart Browser to play and capture the live video stream."
        } else {
            "YouTube encrypted or restricted direct video streams for this link. Tap Open in Smart Browser to play and capture the video live."
        }

        ResolveResult.NeedsBrowser(
            url = url,
            platform = SocialPlatform.YOUTUBE,
            title = title,
            thumbnailUrl = thumb,
            reason = reason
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
                val playability = root.optJSONObject("playabilityStatus")?.optString("status").orEmpty()
                if (playability.isNotBlank() && !playability.equals("OK", ignoreCase = true)) {
                    return@runCatching
                }
                val streaming = root.optJSONObject("streamingData") ?: return@runCatching
                val headers = buildMap {
                    put("User-Agent", requestUa)
                    if (includeRefererHeader) {
                        put("Referer", "https://www.youtube.com/")
                        put("Origin", "https://www.youtube.com")
                    }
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
                    val width: Int,
                    val height: Int,
                    val shortSide: Int,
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
                            val width = f.optInt("width", 0)
                            val height = f.optInt("height", 0)
                            val shortSide = when {
                                width > 0 && height > 0 -> minOf(width, height)
                                height > 0 -> height
                                else -> width
                            }
                            val label = f.optString("qualityLabel").ifBlank {
                                if (shortSide > 0) "${shortSide}p" else "HD"
                            }
                            adaptiveVideos.add(AdaptiveVideo(directUrl, baseMime, codecs, width, height, shortSide, label, size))
                        }
                    }
                }

                // Prefer H.264/AVC1 MP4 adaptive streams (best Android Gallery & MediaMuxer compatibility), capped at 1080p short side (handles portrait Shorts 1080x1920!)
                val mp4AvcVideos = adaptiveVideos
                    .filter { it.mime == "video/mp4" && (it.codecs.contains("avc1") || it.codecs.isBlank()) }
                    .sortedByDescending { it.shortSide }
                val fallbackVideos = adaptiveVideos
                    .filterNot { it in mp4AvcVideos }
                    .sortedByDescending { it.shortSide }

                val orderedVideos = mp4AvcVideos.ifEmpty { fallbackVideos }
                val chosenVideos = orderedVideos
                    .filter { it.shortSide <= 1080 }
                    .ifEmpty { orderedVideos }
                    .distinctBy { it.qualityLabel }
                    .take(4)

                chosenVideos.forEach { v ->
                    val muxCompatibleCodec = v.codecs.contains("avc1") ||
                        v.codecs.contains("hev1") ||
                        v.codecs.contains("hvc1") ||
                        v.codecs.isBlank()
                    val canMuxWithM4a = v.mime == "video/mp4" && bestAudioMp4Url != null && muxCompatibleCodec
                    out.add(
                        DownloadableMedia(
                            id = MediaUrlResolver.shortHash(v.url),
                            title = title,
                            mediaUrl = v.url,
                            thumbnailUrl = thumb,
                            mimeType = v.mime,
                            qualityLabel = if (canMuxWithM4a) {
                                "${v.qualityLabel} Video + Audio"
                            } else {
                                "${v.qualityLabel} Video (No Audio)"
                            },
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
                Regex("""youtube\.com/v/([A-Za-z0-9_-]{11})""", RegexOption.IGNORE_CASE),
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
