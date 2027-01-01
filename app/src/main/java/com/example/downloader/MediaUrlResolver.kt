package com.example.downloader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

internal data class HttpTextResult(
    val body: String,
    val finalUrl: String,
    val cookies: String
)

class MediaUrlResolver(
    private val allowPrivateHostsForTesting: Boolean = false,
    private val cookieProvider: (String) -> String = { "" }
) {

    private data class CachedResolve(
        val result: ResolveResult.Success,
        val cachedAtMs: Long
    )

    private val resolveCache = ConcurrentHashMap<String, CachedResolve>()

    private val youTubeResolver = YouTubeInnerTubeResolver(
        fetchPage = { url, ua, referer ->
            val ytCookies = mergeCookies("CONSENT=YES+cb", cookieProvider(url))
            fetchTextWithMeta(
                url = url,
                userAgent = ua,
                referer = referer,
                timeoutMs = FAST_HTTP_TIMEOUT_MS,
                initialCookies = ytCookies
            )
        },
        postJson = { url, body, ua, extra ->
            postJson(url, body, userAgent = ua, extraHeaders = extra, timeoutMs = FAST_HTTP_TIMEOUT_MS)
        },
        isSafePublicTarget = ::isSafePublicTarget,
        probeUrl = ::probeMediaStatus
    )

    suspend fun resolve(rawInput: String, bypassCache: Boolean = false): ResolveResult = withContext(Dispatchers.IO) {
        val extracted = extractSafeHttpUrl(rawInput)
            ?: return@withContext ResolveResult.Error(
                message = "Please paste a valid http/https link from YouTube, TikTok, Facebook, Instagram, or a direct media URL."
            )

        val initialPlatform = detectPlatform(extracted)
        if (!isSafePublicTarget(extracted)) {
            return@withContext ResolveResult.Error(
                message = "Private or local network addresses are blocked for security.",
                targetUrl = extracted,
                platform = initialPlatform
            )
        }

        if (!bypassCache) {
            val cached = resolveCache[extracted]
            if (cached != null && (System.currentTimeMillis() - cached.cachedAtMs) < RESOLVE_CACHE_TTL_MS) {
                return@withContext cached.result
            }
        }

        val outcome = withTimeoutOrNull(GLOBAL_RESOLVE_TIMEOUT_MS) {
            // 1. Check direct media URL only when URL looks like a direct file or unknown web target
            //    (skips wasted 4-7s HEAD round-trip on YouTube/TikTok/Instagram/Facebook links).
            if (shouldProbeDirectMedia(extracted, initialPlatform)) {
                directMediaProbe(extracted, initialPlatform)?.let { return@withTimeoutOrNull it }
            }

            // 2. Follow short-link redirects only when URL is a shortener, share link, or generic WEB URL
            val resolvedUrl = if (needsRedirectResolution(extracted, initialPlatform)) {
                resolveRedirectsViaGet(extracted)
            } else {
                extracted
            }
            val platform = detectPlatform(resolvedUrl).let {
                if (it == SocialPlatform.WEB && initialPlatform != SocialPlatform.WEB) initialPlatform else it
            }

            if (resolvedUrl != extracted && shouldProbeDirectMedia(resolvedUrl, platform)) {
                directMediaProbe(resolvedUrl, platform)?.let { return@withTimeoutOrNull it }
            }

            when (platform) {
                SocialPlatform.TIKTOK -> resolveTikTok(resolvedUrl = resolvedUrl, originalUrl = extracted)
                SocialPlatform.INSTAGRAM -> resolveInstagram(resolvedUrl = resolvedUrl, originalUrl = extracted)
                SocialPlatform.FACEBOOK -> resolveFacebook(resolvedUrl = resolvedUrl, originalUrl = extracted)
                SocialPlatform.YOUTUBE -> youTubeResolver.resolve(resolvedUrl)
                SocialPlatform.DIRECT, SocialPlatform.WEB -> resolveGenericPage(resolvedUrl, platform)
            }
        } ?: ResolveResult.NeedsBrowser(
            url = extracted,
            platform = initialPlatform,
            reason = "Link analysis timed out on this connection. Open in Smart Browser to play and save faster."
        )

        if (outcome is ResolveResult.Success) {
            resolveCache[extracted] = CachedResolve(outcome, System.currentTimeMillis())
        }
        outcome
    }

    private fun shouldProbeDirectMedia(url: String, platform: SocialPlatform): Boolean {
        if (platform == SocialPlatform.DIRECT || platform == SocialPlatform.WEB) return true
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
        val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext in DIRECT_MEDIA_EXTENSIONS
    }

    private fun directMediaProbe(url: String, platform: SocialPlatform): ResolveResult.Success? {
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
        val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val knownExtKind = when (ext) {
            "mp4", "mkv", "webm", "mov", "m4v", "avi", "3gp" -> MediaKind.VIDEO
            "mp3", "m4a", "aac", "ogg", "wav", "flac" -> MediaKind.AUDIO
            "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "avif" -> MediaKind.PHOTO
            else -> null
        }

        val probe = probeHeaders(url)
        val contentType = probe.contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
        val kindFromMime = when {
            contentType.startsWith("video/") -> MediaKind.VIDEO
            contentType.startsWith("audio/") -> MediaKind.AUDIO
            contentType.startsWith("image/") -> MediaKind.PHOTO
            else -> null
        }

        val finalKind = kindFromMime ?: knownExtKind ?: return null
        val mime = when {
            contentType.startsWith("video/") || contentType.startsWith("audio/") || contentType.startsWith("image/") -> contentType
            finalKind == MediaKind.VIDEO -> guessMimeFromExt(ext, "video/mp4")
            finalKind == MediaKind.AUDIO -> guessMimeFromExt(ext, "audio/mpeg")
            else -> guessMimeFromExt(ext, "image/jpeg")
        }
        val fileBase = path.substringAfterLast('/').substringBeforeLast('.').ifBlank { "media_${shortHash(url)}" }
        val formatLabel = when (finalKind) {
            MediaKind.VIDEO -> ext.ifBlank { "MP4" }.uppercase(Locale.US)
            MediaKind.AUDIO -> ext.ifBlank { "MP3" }.uppercase(Locale.US)
            MediaKind.PHOTO -> "PHOTO"
        }

        return ResolveResult.Success(
            pageTitle = sanitizeFileName(fileBase, fallback = "media"),
            author = runCatching { URI(url).host.orEmpty() }.getOrDefault(""),
            thumbnailUrl = if (finalKind == MediaKind.PHOTO) url else "",
            platform = if (platform == SocialPlatform.WEB) SocialPlatform.DIRECT else platform,
            pageUrl = url,
            items = listOf(
                DownloadableMedia(
                    id = shortHash(url),
                    title = sanitizeFileName(fileBase, fallback = "media"),
                    mediaUrl = probe.finalUrl.ifBlank { url },
                    thumbnailUrl = if (finalKind == MediaKind.PHOTO) url else "",
                    mimeType = mime,
                    qualityLabel = when (finalKind) {
                        MediaKind.VIDEO -> "Original Video"
                        MediaKind.AUDIO -> "Original Audio"
                        MediaKind.PHOTO -> "Original Image"
                    },
                    formatLabel = formatLabel,
                    kind = finalKind,
                    sizeBytesEstimate = probe.contentLength,
                    headers = mapOf("User-Agent" to DESKTOP_UA),
                    platform = if (platform == SocialPlatform.WEB) SocialPlatform.DIRECT else platform,
                    pageUrl = url
                )
            )
        )
    }

    private suspend fun resolveTikTok(resolvedUrl: String, originalUrl: String): ResolveResult = supervisorScope {
        // Build clean, deduplicated candidate URLs (canonical first if video ID is known, short URL fallback)
        var videoId = extractTikTokVideoId(resolvedUrl) ?: extractTikTokVideoId(originalUrl)
        val cleanResolved = if (videoId != null && resolvedUrl.contains("/video/", ignoreCase = true)) {
            resolvedUrl.substringBefore('?').substringBefore('#')
        } else {
            resolvedUrl
        }
        val candidatesToQuery = buildList {
            add(cleanResolved)
            if (originalUrl != cleanResolved && originalUrl != resolvedUrl) add(originalUrl)
            if (videoId != null) {
                val canonical = "https://www.tiktok.com/video/$videoId"
                if (canonical !in this) add(canonical)
            }
        }.distinct()

        // Wave 1: Query TikWM, LoveTik, and (when ID known) AwemeFeed IN PARALLEL so whichever responds first wins immediately!
        val primaryCandidate = candidatesToQuery.first()
        resolveTikTokParallelWave(primaryCandidate, videoId, cleanResolved)?.let { return@supervisorScope it }

        // Wave 2: If initial candidate failed and we have an alternate URL, race TikWM + LoveTik on it
        val altCandidate = candidatesToQuery.getOrNull(1)
        if (altCandidate != null) {
            resolveTikTokParallelWave(altCandidate, null, cleanResolved)?.let { return@supervisorScope it }
        }

        // Wave 3: Fast HTML fallback (embed + resolved page in parallel) for canonical ID discovery or inline data
        val htmlTargets = buildList {
            if (videoId != null) add("https://www.tiktok.com/embed/v2/$videoId" to DESKTOP_UA)
            add(cleanResolved to MOBILE_UA)
            add(cleanResolved to DESKTOP_UA)
            if (originalUrl != cleanResolved) add(originalUrl to MOBILE_UA)
        }.distinct().take(3)

        val htmlResults = htmlTargets.map { (target, ua) ->
            async {
                val cookies = cookieProvider(target)
                fetchTextWithMeta(
                    url = target,
                    userAgent = ua,
                    referer = "https://www.tiktok.com/",
                    timeoutMs = FAST_HTTP_TIMEOUT_MS,
                    initialCookies = cookies
                )?.let { ua to it }
            }
        }.awaitAll().filterNotNull()

        for ((ua, res) in htmlResults) {
            val html = res.body
            if (html.isBlank()) continue
            if (videoId == null) {
                val discoveredUrl = extractTikTokCanonicalFromHtml(html)
                val discoveredId = discoveredUrl?.let(::extractTikTokVideoId) ?: extractTikTokVideoIdFromHtml(html)
                if (discoveredId != null) {
                    videoId = discoveredId
                    val canonicalUrl = discoveredUrl ?: "https://www.tiktok.com/video/$discoveredId"
                    resolveTikTokParallelWave(canonicalUrl, discoveredId, canonicalUrl)?.let { return@supervisorScope it }
                }
            }
            parseTikTokHtml(html, ua, res.cookies, cleanResolved)?.let { return@supervisorScope it }
        }

        ResolveResult.NeedsBrowser(
            url = resolvedUrl,
            platform = SocialPlatform.TIKTOK,
            reason = "TikTok blocked automatic extraction for this link. Open it in Smart Browser to play and capture the video directly."
        )
    }

    private suspend fun resolveTikTokParallelWave(
        candidateUrl: String,
        videoId: String?,
        pageUrl: String
    ): ResolveResult.Success? = supervisorScope {
        val tasks: List<suspend () -> ResolveResult.Success?> = buildList {
            add {
                when (val res = resolveTikTokViaTikWm(candidateUrl)) {
                    is TikWmOutcome.Success -> res.result
                    TikWmOutcome.RateLimited -> {
                        kotlinx.coroutines.delay(1_150L)
                        (resolveTikTokViaTikWmGet(candidateUrl, hd = false) as? TikWmOutcome.Success)?.result
                    }
                    TikWmOutcome.Failed -> null
                }
            }
            add { resolveTikTokViaLoveTik(candidateUrl) }
            if (videoId != null) {
                add { resolveTikTokViaAwemeFeed(videoId, pageUrl) }
            }
        }
        val channel = Channel<ResolveResult.Success?>(tasks.size)
        val jobs = tasks.map { block ->
            launch {
                val res = runCatching { block() }.getOrNull()
                channel.trySend(res)
            }
        }
        try {
            var bestResult: ResolveResult.Success? = null
            var graceDeadlineMs = 0L
            var received = 0
            while (received < tasks.size) {
                val res = if (bestResult == null) {
                    channel.receive()
                } else {
                    val remaining = graceDeadlineMs - System.currentTimeMillis()
                    if (remaining <= 0L) break
                    var timedOut = true
                    val next = withTimeoutOrNull(remaining) {
                        val item = channel.receive()
                        timedOut = false
                        item
                    }
                    if (timedOut) break
                    next
                }
                received++
                if (res != null && res.items.isNotEmpty()) {
                    if (bestResult == null) {
                        bestResult = res
                        graceDeadlineMs = System.currentTimeMillis() + 650L
                    } else {
                        bestResult = mergeTikTokResultsPreferDirectCdn(bestResult, res)
                    }
                    val topVideo = bestResult.items.firstOrNull { it.kind == MediaKind.VIDEO }
                    val isSlowProxyOnly = topVideo != null && isSlowTikTokProxyUrl(topVideo.mediaUrl)
                    if (!isSlowProxyOnly) {
                        return@supervisorScope bestResult
                    }
                }
            }
            bestResult
        } finally {
            jobs.forEach { it.cancel() }
            channel.close()
        }
    }

    private fun parseTikTokHtml(
        html: String,
        ua: String,
        cookies: String,
        pageUrl: String
    ): ResolveResult.Success? {
        val title = extractMetaContent(html, "og:title")
            ?: extractJsonString(html, "desc")
            ?: extractTitleTag(html)
            ?: "TikTok Video"
        val thumb = extractMetaContent(html, "og:image")?.let(::decodeEscapes).orEmpty()

        val videoCandidates = linkedSetOf<String>()
        extractMetaContent(html, "og:video:secure_url")?.let { videoCandidates.add(decodeEscapes(it)) }
        extractMetaContent(html, "og:video")?.let { videoCandidates.add(decodeEscapes(it)) }
        extractAllJsonUrls(html, listOf("playAddr", "downloadAddr", "play_addr")).forEach { videoCandidates.add(it) }

        listOf("__UNIVERSAL_DATA_FOR_REHYDRATION__", "SIGI_STATE").forEach { marker ->
            extractBalancedJson(html, marker)?.let { blob ->
                extractAllJsonUrls(blob, listOf("playAddr", "downloadAddr", "UrlList")).forEach { videoCandidates.add(it) }
            }
        }
        extractRegexMatches(html, """<video[^>]+src=["']([^"']+)["']""")
            .map(::decodeEscapes)
            .forEach { videoCandidates.add(it) }

        val headers = buildMap {
            put("User-Agent", ua)
            put("Referer", "https://www.tiktok.com/")
            if (cookies.isNotBlank()) put("Cookie", cookies)
        }

        val found = videoCandidates
            .filter(::isSafePublicTarget)
            .filterNot {
                val lower = it.lowercase(Locale.ROOT)
                lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp")
            }
            .mapIndexed { idx, mediaUrl ->
                DownloadableMedia(
                    id = shortHash(mediaUrl),
                    title = title,
                    mediaUrl = mediaUrl,
                    thumbnailUrl = thumb,
                    mimeType = "video/mp4",
                    qualityLabel = if (idx == 0) "HD Video" else "Video Option ${idx + 1}",
                    formatLabel = "MP4",
                    kind = MediaKind.VIDEO,
                    headers = headers,
                    platform = SocialPlatform.TIKTOK,
                    pageUrl = pageUrl
                )
            }

        if (found.isEmpty()) return null
        return ResolveResult.Success(
            pageTitle = title.take(100),
            thumbnailUrl = thumb,
            platform = SocialPlatform.TIKTOK,
            pageUrl = pageUrl,
            items = found
        )
    }

    private suspend fun resolveTikTokViaAwemeFeed(videoId: String, pageUrl: String): ResolveResult.Success? = coroutineScope {
        val hosts = listOf(
            "https://api16-normal-c-useast1a.tiktokv.com/aweme/v1/feed/?aweme_id=$videoId",
            "https://api22-normal-c-useast2a.tiktokv.com/aweme/v1/feed/?aweme_id=$videoId",
            "https://api16-normal-c-useast2a.tiktokv.com/aweme/v1/feed/?aweme_id=$videoId"
        )
        val appUa = "com.zhiliaoapp.musically/2023501030 (Linux; U; Android 14; en_US; Pixel 8; Build/UQ1A.240205.002)"
        val results = hosts.map { apiUrl ->
            async {
                runCatching {
                    val jsonText = fetchTextWithMeta(
                        url = apiUrl,
                        userAgent = appUa,
                        acceptLanguage = "en-US,en;q=0.9",
                        timeoutMs = FAST_HTTP_TIMEOUT_MS,
                        extraHeaders = mapOf("Accept" to "application/json")
                    )?.body ?: return@runCatching null
                    val root = JSONObject(jsonText)
                    val list = root.optJSONArray("aweme_list") ?: return@runCatching null
                    if (list.length() == 0) return@runCatching null
                    val aweme = (0 until list.length())
                        .mapNotNull { list.optJSONObject(it) }
                        .firstOrNull { it.optString("aweme_id") == videoId }
                        ?: list.optJSONObject(0)
                        ?: return@runCatching null
                    val title = aweme.optString("desc").ifBlank { "TikTok Video" }.take(100)
                    val author = aweme.optJSONObject("author")?.optString("nickname").orEmpty()
                    val videoObj = aweme.optJSONObject("video")
                    val cover = videoObj?.optJSONObject("cover")?.optJSONArray("url_list")?.optString(0).orEmpty()
                    val headers = mapOf("User-Agent" to appUa, "Referer" to "https://www.tiktok.com/")

                    val items = mutableListOf<DownloadableMedia>()

                    val imgArray = aweme.optJSONObject("image_post_info")?.optJSONArray("images")
                    if (imgArray != null && imgArray.length() > 0) {
                        for (i in 0 until imgArray.length()) {
                            val imgUrl = imgArray.optJSONObject(i)
                                ?.optJSONObject("display_image")
                                ?.optJSONArray("url_list")
                                ?.optString(0)
                                ?.trim()
                                .orEmpty()
                            if (isSafePublicTarget(imgUrl)) {
                                items.add(
                                    DownloadableMedia(
                                        id = shortHash(imgUrl),
                                        title = "${title}_photo_${i + 1}",
                                        mediaUrl = imgUrl,
                                        thumbnailUrl = imgUrl,
                                        mimeType = "image/jpeg",
                                        qualityLabel = "Photo ${i + 1} of ${imgArray.length()}",
                                        formatLabel = "PHOTO",
                                        kind = MediaKind.PHOTO,
                                        headers = headers,
                                        platform = SocialPlatform.TIKTOK,
                                        pageUrl = pageUrl
                                    )
                                )
                            }
                        }
                    }

                    val videoUrlCandidates = linkedSetOf<String>()
                    videoObj?.optJSONObject("play_addr")?.optJSONArray("url_list")?.let { arr ->
                        for (i in 0 until arr.length()) arr.optString(i).trim().takeIf(::isSafePublicTarget)?.let(videoUrlCandidates::add)
                    }
                    videoObj?.optJSONObject("download_addr")?.optJSONArray("url_list")?.let { arr ->
                        for (i in 0 until arr.length()) arr.optString(i).trim().takeIf(::isSafePublicTarget)?.let(videoUrlCandidates::add)
                    }
                    videoUrlCandidates.firstOrNull()?.let { u ->
                        items.add(
                            DownloadableMedia(
                                id = shortHash(u),
                                title = title,
                                mediaUrl = u,
                                thumbnailUrl = cover,
                                mimeType = "video/mp4",
                                qualityLabel = "HD No Watermark",
                                formatLabel = "MP4",
                                kind = MediaKind.VIDEO,
                                headers = headers,
                                platform = SocialPlatform.TIKTOK,
                                pageUrl = pageUrl
                            )
                        )
                    }

                    val musicUrl = aweme.optJSONObject("music")?.optJSONObject("play_url")?.optJSONArray("url_list")?.optString(0).orEmpty()
                    if (isSafePublicTarget(musicUrl)) {
                        items.add(
                            DownloadableMedia(
                                id = shortHash(musicUrl),
                                title = "${title}_audio",
                                mediaUrl = musicUrl,
                                thumbnailUrl = cover,
                                mimeType = "audio/mpeg",
                                qualityLabel = "Original Audio",
                                formatLabel = "MP3",
                                kind = MediaKind.AUDIO,
                                headers = headers,
                                platform = SocialPlatform.TIKTOK,
                                pageUrl = pageUrl
                            )
                        )
                    }
                    if (items.isEmpty()) null else ResolveResult.Success(
                        pageTitle = title,
                        author = author,
                        thumbnailUrl = cover,
                        platform = SocialPlatform.TIKTOK,
                        pageUrl = pageUrl,
                        items = items
                    )
                }.getOrNull()
            }
        }.awaitAll()
        results.firstOrNull { it != null && it.items.isNotEmpty() }
    }

    private sealed class TikWmOutcome {
        data class Success(val result: ResolveResult.Success) : TikWmOutcome()
        data object RateLimited : TikWmOutcome()
        data object Failed : TikWmOutcome()
    }

    private suspend fun resolveTikTokViaTikWm(url: String): TikWmOutcome = coroutineScope {
        val postJob = async { resolveTikTokViaTikWmPost(url, hd = true) }
        val postOutcome = postJob.await()
        if (postOutcome !is TikWmOutcome.Failed) return@coroutineScope postOutcome
        resolveTikTokViaTikWmGet(url, hd = false)
    }

    private fun resolveTikTokViaTikWmGet(url: String, hd: Boolean = true): TikWmOutcome {
        return runCatching {
            val encoded = URLEncoder.encode(url, "UTF-8")
            val hdParam = if (hd) "1" else "0"
            val apiUrl = "https://www.tikwm.com/api/?url=$encoded&hd=$hdParam"
            val jsonText = fetchTextWithMeta(
                url = apiUrl,
                userAgent = DESKTOP_UA,
                referer = "https://www.tikwm.com/",
                timeoutMs = FAST_HTTP_TIMEOUT_MS
            )?.body ?: return TikWmOutcome.Failed
            classifyTikWmResponse(jsonText, url)
        }.getOrDefault(TikWmOutcome.Failed)
    }

    private fun resolveTikTokViaTikWmPost(url: String, hd: Boolean = true): TikWmOutcome {
        return runCatching {
            val encoded = URLEncoder.encode(url, "UTF-8")
            val hdParam = if (hd) "1" else "0"
            val jsonText = postForm(
                url = "https://www.tikwm.com/api/",
                formBody = "url=$encoded&hd=$hdParam",
                userAgent = DESKTOP_UA,
                referer = "https://www.tikwm.com/",
                timeoutMs = FAST_HTTP_TIMEOUT_MS
            ) ?: return TikWmOutcome.Failed
            classifyTikWmResponse(jsonText, url)
        }.getOrDefault(TikWmOutcome.Failed)
    }

    private fun classifyTikWmResponse(jsonText: String, pageUrl: String): TikWmOutcome {
        val success = parseTikWmResponse(jsonText, pageUrl)
        if (success != null) return TikWmOutcome.Success(success)
        val msg = runCatching { JSONObject(jsonText).optString("msg").lowercase(Locale.ROOT) }.getOrDefault("")
        return if (msg.contains("limit") || msg.contains("second") || msg.contains("too fast") || msg.contains("429")) {
            TikWmOutcome.RateLimited
        } else {
            TikWmOutcome.Failed
        }
    }

    private fun resolveTikTokViaLoveTik(url: String): ResolveResult.Success? {
        return runCatching {
            val encoded = URLEncoder.encode(url, "UTF-8")
            val jsonText = postForm(
                url = "https://lovetik.com/api/ajax/search",
                formBody = "query=$encoded",
                userAgent = DESKTOP_UA,
                referer = "https://lovetik.com/",
                timeoutMs = FAST_HTTP_TIMEOUT_MS,
                extraHeaders = mapOf("Origin" to "https://lovetik.com", "X-Requested-With" to "XMLHttpRequest")
            ) ?: return null
            parseLoveTikResponse(jsonText, url, ::isSafePublicTarget)
        }.getOrNull()
    }

    private fun parseTikWmResponse(jsonText: String, pageUrl: String): ResolveResult.Success? {
        val root = JSONObject(jsonText)
        if (root.optInt("code", -1) != 0) return null
        val data = root.optJSONObject("data") ?: return null

        val title = data.optString("title").ifBlank { "TikTok Media" }.take(100)
        val author = data.optJSONObject("author")?.optString("nickname").orEmpty()
            .ifBlank { data.optJSONObject("author")?.optString("unique_id").orEmpty() }
        val cover = normalizeTikWmUrl(data.optString("cover").ifBlank { data.optString("origin_cover") })
        val headers = mapOf("User-Agent" to DESKTOP_UA, "Referer" to "https://www.tikwm.com/")

        val items = mutableListOf<DownloadableMedia>()

        // Photo carousel support
        val images = data.optJSONArray("images")
        if (images != null && images.length() > 0) {
            for (i in 0 until images.length()) {
                val imgUrl = normalizeTikWmUrl(images.optString(i))
                if (isSafePublicTarget(imgUrl)) {
                    items.add(
                        DownloadableMedia(
                            id = shortHash(imgUrl),
                            title = "${title}_photo_${i + 1}",
                            mediaUrl = imgUrl,
                            thumbnailUrl = imgUrl,
                            mimeType = "image/jpeg",
                            qualityLabel = "Photo ${i + 1} of ${images.length()}",
                            formatLabel = "PHOTO",
                            kind = MediaKind.PHOTO,
                            headers = headers,
                            platform = SocialPlatform.TIKTOK,
                            pageUrl = pageUrl
                        )
                    )
                }
            }
        }

        // Video streams (HD no-watermark, standard no-watermark, watermarked)
        val hdPlay = normalizeTikWmUrl(data.optString("hdplay"))
        val play = normalizeTikWmUrl(data.optString("play"))
        val wmPlay = normalizeTikWmUrl(data.optString("wmplay"))
        val hdSize = data.optLong("hd_size", -1L)
        val stdSize = data.optLong("size", -1L)

        if (isSafePublicTarget(hdPlay)) {
            items.add(
                DownloadableMedia(
                    id = shortHash(hdPlay),
                    title = title,
                    mediaUrl = hdPlay,
                    thumbnailUrl = cover,
                    mimeType = "video/mp4",
                    qualityLabel = "HD No Watermark",
                    formatLabel = "MP4",
                    kind = MediaKind.VIDEO,
                    sizeBytesEstimate = hdSize,
                    headers = headers,
                    platform = SocialPlatform.TIKTOK,
                    pageUrl = pageUrl
                )
            )
        }
        if (isSafePublicTarget(play) && play != hdPlay) {
            items.add(
                DownloadableMedia(
                    id = shortHash(play),
                    title = title,
                    mediaUrl = play,
                    thumbnailUrl = cover,
                    mimeType = "video/mp4",
                    qualityLabel = "Standard No Watermark",
                    formatLabel = "MP4",
                    kind = MediaKind.VIDEO,
                    sizeBytesEstimate = stdSize,
                    headers = headers,
                    platform = SocialPlatform.TIKTOK,
                    pageUrl = pageUrl
                )
            )
        }
        if (isSafePublicTarget(wmPlay) && items.none { it.kind == MediaKind.VIDEO }) {
            items.add(
                DownloadableMedia(
                    id = shortHash(wmPlay),
                    title = title,
                    mediaUrl = wmPlay,
                    thumbnailUrl = cover,
                    mimeType = "video/mp4",
                    qualityLabel = "Watermarked Video",
                    formatLabel = "MP4",
                    kind = MediaKind.VIDEO,
                    headers = headers,
                    platform = SocialPlatform.TIKTOK,
                    pageUrl = pageUrl
                )
            )
        }

        // Original sound / MP3
        val music = normalizeTikWmUrl(data.optString("music"))
        if (isSafePublicTarget(music)) {
            items.add(
                DownloadableMedia(
                    id = shortHash(music),
                    title = "${title}_audio",
                    mediaUrl = music,
                    thumbnailUrl = cover,
                    mimeType = "audio/mpeg",
                    qualityLabel = "Original Audio",
                    formatLabel = "MP3",
                    kind = MediaKind.AUDIO,
                    headers = headers,
                    platform = SocialPlatform.TIKTOK,
                    pageUrl = pageUrl
                )
            )
        }

        if (items.isEmpty()) return null
        return ResolveResult.Success(
            pageTitle = title,
            author = author,
            thumbnailUrl = cover,
            platform = SocialPlatform.TIKTOK,
            pageUrl = pageUrl,
            items = items
        )
    }

    private suspend fun resolveInstagram(resolvedUrl: String, originalUrl: String): ResolveResult = coroutineScope {
        val shortcode = extractInstagramShortcode(resolvedUrl) ?: extractInstagramShortcode(originalUrl)
        val isLikelyVideoUrl = resolvedUrl.contains("/reel/", ignoreCase = true) ||
            resolvedUrl.contains("/reels/", ignoreCase = true) ||
            resolvedUrl.contains("/tv/", ignoreCase = true) ||
            originalUrl.contains("/reel/", ignoreCase = true) ||
            originalUrl.contains("/reels/", ignoreCase = true) ||
            originalUrl.contains("/share/r/", ignoreCase = true) ||
            originalUrl.contains("/share/reel/", ignoreCase = true)

        val urlsToTry = buildList {
            if (shortcode != null) {
                add("https://www.instagram.com/reel/$shortcode/embed/" to false)
                add("https://www.instagram.com/p/$shortcode/embed/captioned/" to false)
            }
            add(resolvedUrl to false)
            if (originalUrl != resolvedUrl) add(originalUrl to false)
            if (shortcode != null) {
                add("https://www.instagram.com/p/$shortcode/?__a=1&__d=dis" to true)
            }
        }.distinctBy { it.first }

        val foundVideos = linkedSetOf<String>()
        val foundPhotos = linkedSetOf<String>()
        var title = "Instagram Media"
        var thumb = ""
        var capturedCookies = cookieProvider("https://www.instagram.com/")
        var csrfToken = extractCookieValue(capturedCookies, "csrftoken")
        var lsdToken = ""
        var detectedVideoFlag = isLikelyVideoUrl
        var mediaId = ""

        val igApiHeaders = mapOf(
            "X-IG-App-ID" to "936619743392459",
            "X-Requested-With" to "XMLHttpRequest",
            "Accept" to "application/json,text/html,*/*"
        )

        fun scanInstagramPayload(rawBody: String) {
            extractMetaContent(rawBody, "og:title")?.let { if (it.isNotBlank()) title = it }
            extractMetaContent(rawBody, "og:image")?.let {
                val decoded = decodeEscapes(it)
                if (thumb.isBlank() && isSafePublicTarget(decoded)) thumb = decoded
            }

            if (rawBody.contains(""""is_video":true""") ||
                rawBody.contains("""\"is_video\":true""") ||
                rawBody.contains("EmbedVideo") ||
                rawBody.contains("video_duration") ||
                rawBody.contains("video_dash_manifest")
            ) {
                detectedVideoFlag = true
            }

            if (csrfToken.isBlank()) {
                csrfToken = extractJsonString(rawBody, "csrf_token").orEmpty()
            }
            if (lsdToken.isBlank()) {
                lsdToken = Regex("""["']LSD["']\s*,\s*\[\]\s*,\s*\{\s*["']token["']\s*:\s*["']([^"']+)["']""")
                    .find(rawBody)?.groupValues?.getOrNull(1).orEmpty()
            }
            if (mediaId.isBlank()) {
                mediaId = Regex(""""(?:media_id|mediaId|pk)"\s*:\s*"?(\d{10,25})"?""")
                    .find(rawBody)?.groupValues?.getOrNull(1).orEmpty()
            }

            // OpenGraph videos
            extractMetaContent(rawBody, "og:video:secure_url")?.let { foundVideos.add(decodeEscapes(it)) }
            extractMetaContent(rawBody, "og:video")?.let { foundVideos.add(decodeEscapes(it)) }

            // JSON video/photo payloads (also handle double-escaped JSON inside embed <script> blocks)
            val normalizedHtml = if (
                rawBody.contains("""\"video_url\"""") ||
                rawBody.contains("""\"video_versions\"""") ||
                rawBody.contains("""\"playable_url\"""") ||
                rawBody.contains("""\"browser_native_""")
            ) {
                rawBody.replace("""\"""", "\"").replace("""\\\/""", "/").replace("""\\/""", "/")
            } else rawBody

            extractAllJsonUrls(
                normalizedHtml,
                listOf(
                    "video_url",
                    "contentUrl",
                    "playable_url_quality_hd",
                    "playable_url",
                    "browser_native_hd_url",
                    "browser_native_sd_url",
                    "playback_url"
                )
            ).forEach { foundVideos.add(it) }
            extractVersionedMediaUrls(normalizedHtml, "video_versions").forEach { foundVideos.add(it) }
            extractAllJsonUrls(normalizedHtml, listOf("display_url")).forEach { foundPhotos.add(it) }
            extractVersionedMediaUrls(normalizedHtml, "image_versions2").forEach { foundPhotos.add(it) }

            // Extract video <BaseURL> from DASH manifest when exposed in embed/GraphQL JSON
            extractDashVideoUrls(normalizedHtml).forEach { foundVideos.add(it) }

            // Direct <video src>, <source src>, CDN mp4 script URLs, and EmbeddedMediaImage <img> tags
            extractRegexMatches(normalizedHtml, """<video[^>]+src=["']([^"']+)["']""")
                .map(::decodeEscapes)
                .forEach { foundVideos.add(it) }
            extractRegexMatches(normalizedHtml, """<source[^>]+src=["']([^"']+\.mp4[^"']*)["']""")
                .map(::decodeEscapes)
                .forEach { foundVideos.add(it) }
            extractRegexMatches(normalizedHtml, """(https?:\\?/\\?/[^"'\s<>]*(?:cdninstagram\.com|fbcdn\.net)[^"'\s<>]*\.mp4[^"'\s<>]*)""")
                .map(::decodeEscapes)
                .forEach { foundVideos.add(it) }
            extractRegexMatches(normalizedHtml, """class=["']EmbeddedMediaImage["'][^>]*src=["']([^"']+)["']""")
                .map(::decodeEscapes)
                .forEach { foundPhotos.add(it) }
            extractRegexMatches(normalizedHtml, """src=["']([^"']+)["'][^>]*class=["']EmbeddedMediaImage["']""")
                .map(::decodeEscapes)
                .forEach { foundPhotos.add(it) }
        }

        // Batch 1: Fetch primary embed endpoints in parallel for fast response
        val fastBatch = urlsToTry.take(2)
        val fastResponses = fastBatch.map { (target, isApiEndpoint) ->
            async {
                fetchTextWithMeta(
                    url = target,
                    userAgent = DESKTOP_UA,
                    referer = "https://www.instagram.com/",
                    acceptLanguage = "en-US,en;q=0.9",
                    timeoutMs = FAST_HTTP_TIMEOUT_MS,
                    extraHeaders = if (isApiEndpoint) igApiHeaders else emptyMap(),
                    initialCookies = capturedCookies
                )
            }
        }.awaitAll().filterNotNull()

        fastResponses.forEach { res ->
            if (res.cookies.isNotBlank()) {
                capturedCookies = mergeCookies(capturedCookies, res.cookies)
                val c = extractCookieValue(capturedCookies, "csrftoken")
                if (c.isNotBlank()) csrfToken = c
            }
            scanInstagramPayload(res.body)
        }

        // Batch 2: Remaining URLs only if no video yet
        if (foundVideos.isEmpty()) {
            for ((target, isApiEndpoint) in urlsToTry.drop(2)) {
                val res = fetchTextWithMeta(
                    url = target,
                    userAgent = DESKTOP_UA,
                    referer = "https://www.instagram.com/",
                    acceptLanguage = "en-US,en;q=0.9",
                    timeoutMs = FAST_HTTP_TIMEOUT_MS,
                    extraHeaders = if (isApiEndpoint) igApiHeaders else emptyMap(),
                    initialCookies = capturedCookies
                ) ?: continue
                if (res.cookies.isNotBlank()) {
                    capturedCookies = mergeCookies(capturedCookies, res.cookies)
                    val c = extractCookieValue(capturedCookies, "csrftoken")
                    if (c.isNotBlank()) csrfToken = c
                }
                scanInstagramPayload(res.body)
                if (foundVideos.isNotEmpty()) break
            }
        }

        // Modern Polaris GraphQL POST fallback using captured csrftoken + lsd
        if (foundVideos.isEmpty() && shortcode != null) {
            val gqlVars = URLEncoder.encode(
                """{"shortcode":"$shortcode","fetch_tagged_user_count":null,"hoisted_comment_id":null,"hoisted_reply_id":null}""",
                "UTF-8"
            )
            val formBody = buildString {
                append("av=0&__d=www&__user=0&__a=1")
                if (lsdToken.isNotBlank()) append("&lsd=${URLEncoder.encode(lsdToken, "UTF-8")}")
                append("&variables=$gqlVars&doc_id=8845758582119845")
            }
            val gqlHeaders = buildMap {
                put("X-IG-App-ID", "936619743392459")
                put("X-ASBD-ID", "129477")
                put("Origin", "https://www.instagram.com")
                if (csrfToken.isNotBlank()) put("X-CSRFToken", csrfToken)
                if (lsdToken.isNotBlank()) put("X-FB-LSD", lsdToken)
                if (capturedCookies.isNotBlank()) put("Cookie", capturedCookies)
            }
            val gqlResponses = listOf("https://www.instagram.com/graphql/query", "https://www.instagram.com/api/graphql")
                .map { endpoint ->
                    async {
                        postForm(
                            url = endpoint,
                            formBody = formBody,
                            userAgent = DESKTOP_UA,
                            referer = "https://www.instagram.com/p/$shortcode/",
                            timeoutMs = FAST_HTTP_TIMEOUT_MS,
                            extraHeaders = gqlHeaders
                        )
                    }
                }.awaitAll().filterNotNull()
            gqlResponses.forEach { scanInstagramPayload(it) }
        }

        // Media ID v1 info fallback when media_id was discovered
        if (foundVideos.isEmpty() && mediaId.isNotBlank()) {
            val infoRes = fetchTextWithMeta(
                url = "https://i.instagram.com/api/v1/media/$mediaId/info/",
                userAgent = "Instagram 275.0.0.27.98 Android (33/13; 420dpi; 1080x2400; Google; Pixel 7; panther; qcom; en_US; 458229237)",
                referer = "https://www.instagram.com/",
                timeoutMs = FAST_HTTP_TIMEOUT_MS,
                extraHeaders = mapOf("X-IG-App-ID" to "936619743392459"),
                initialCookies = capturedCookies
            )
            if (infoRes != null) scanInstagramPayload(infoRes.body)
        }

        val items = mutableListOf<DownloadableMedia>()
        val headers = buildMap {
            put("User-Agent", DESKTOP_UA)
            put("Referer", "https://www.instagram.com/")
            if (capturedCookies.isNotBlank()) put("Cookie", capturedCookies)
        }

        foundVideos.filter(::isSafePublicTarget).forEachIndexed { idx, mediaUrl ->
            items.add(
                DownloadableMedia(
                    id = shortHash(mediaUrl),
                    title = if (foundVideos.size > 1) "${title}_${idx + 1}" else title,
                    mediaUrl = mediaUrl,
                    thumbnailUrl = thumb,
                    mimeType = "video/mp4",
                    qualityLabel = if (idx == 0) "HD Video / Reel" else "Video ${idx + 1}",
                    formatLabel = "MP4",
                    kind = MediaKind.VIDEO,
                    headers = headers,
                    platform = SocialPlatform.INSTAGRAM,
                    pageUrl = resolvedUrl
                )
            )
        }

        // Never treat a Reel/Video cover thumbnail as the post result when no video URL was found!
        if (items.isEmpty() && detectedVideoFlag) {
            return@coroutineScope ResolveResult.NeedsBrowser(
                url = resolvedUrl,
                platform = SocialPlatform.INSTAGRAM,
                title = title,
                thumbnailUrl = thumb,
                reason = "Instagram hid this Reel/video behind login or dynamic playback. Tap Open in Smart Browser to play and capture the real MP4 video."
            )
        }

        val cleanedPhotos = foundPhotos
            .filter(::isSafePublicTarget)
            .filterNot {
                it.contains("static.cdninstagram.com") ||
                    it.contains("rsrc.php") ||
                    it.contains("s150x150") ||
                    it.contains("s100x100") ||
                    // Avoid showing a single Reel's cover thumbnail as an extra photo alongside its video
                    (foundVideos.isNotEmpty() && foundPhotos.size == 1 && it == thumb)
            }
        cleanedPhotos.forEachIndexed { idx, imgUrl ->
            items.add(
                DownloadableMedia(
                    id = shortHash(imgUrl),
                    title = if (cleanedPhotos.size > 1) "${title}_photo_${idx + 1}" else "${title}_photo",
                    mediaUrl = imgUrl,
                    thumbnailUrl = imgUrl,
                    mimeType = "image/jpeg",
                    qualityLabel = if (cleanedPhotos.size > 1) "Photo ${idx + 1} of ${cleanedPhotos.size}" else "HD Photo",
                    formatLabel = "PHOTO",
                    kind = MediaKind.PHOTO,
                    headers = headers,
                    platform = SocialPlatform.INSTAGRAM,
                    pageUrl = resolvedUrl
                )
            )
        }

        if (items.isEmpty() && isSafePublicTarget(thumb) && !thumb.contains("static.cdninstagram.com")) {
            items.add(
                DownloadableMedia(
                    id = shortHash(thumb),
                    title = "${title}_photo",
                    mediaUrl = thumb,
                    thumbnailUrl = thumb,
                    mimeType = "image/jpeg",
                    qualityLabel = "Post Photo",
                    formatLabel = "PHOTO",
                    kind = MediaKind.PHOTO,
                    headers = headers,
                    platform = SocialPlatform.INSTAGRAM,
                    pageUrl = resolvedUrl
                )
            )
        }

        if (items.isNotEmpty()) {
            return@coroutineScope ResolveResult.Success(
                pageTitle = title.take(100),
                thumbnailUrl = thumb.ifBlank { items.first().thumbnailUrl },
                platform = SocialPlatform.INSTAGRAM,
                pageUrl = resolvedUrl,
                items = items
            )
        }

        ResolveResult.NeedsBrowser(
            url = resolvedUrl,
            platform = SocialPlatform.INSTAGRAM,
            title = title,
            thumbnailUrl = thumb,
            reason = "Instagram requested login or blocked automatic extraction for this post. Open it in Smart Browser (sign in if private) to capture the real video or photos."
        )
    }

    private suspend fun resolveFacebook(resolvedUrl: String, originalUrl: String): ResolveResult = coroutineScope {
        val normalized = resolvedUrl
            .replace("://m.facebook.com/", "://www.facebook.com/")
            .replace("://mbasic.facebook.com/", "://www.facebook.com/")
        val mbasic = normalized.replace("://www.facebook.com/", "://mbasic.facebook.com/")
        val encodedHref = runCatching { URLEncoder.encode(normalized, "UTF-8") }.getOrDefault("")
        val embedUrl = if (encodedHref.isNotBlank()) {
            "https://www.facebook.com/plugins/video.php?href=$encodedHref&show_text=false"
        } else null

        val primaryTargets = buildList {
            if (embedUrl != null) add(embedUrl to DESKTOP_UA)
            add(normalized to DESKTOP_UA)
        }.distinctBy { it.first }
        val fallbackTargets = buildList {
            add(mbasic to MOBILE_UA)
            if (originalUrl != normalized) add(originalUrl to DESKTOP_UA)
        }.distinctBy { it.first }

        val fbInitialCookies = cookieProvider("https://www.facebook.com/")

        fun extractFacebookResult(res: HttpTextResult, ua: String): ResolveResult.Success? {
            val html = res.body
            val title = extractMetaContent(html, "og:title")
                ?: extractTitleTag(html)
                ?: "Facebook Video"
            val thumb = extractMetaContent(html, "og:image")?.let(::decodeEscapes).orEmpty()

            val hdUrls = linkedSetOf<String>()
            val sdUrls = linkedSetOf<String>()

            extractAllJsonUrls(html, listOf("browser_native_hd_url", "playable_url_quality_hd", "hd_src_no_ratelimit", "hd_src"))
                .forEach { hdUrls.add(it) }
            extractAllJsonUrls(html, listOf("browser_native_sd_url", "playable_url", "sd_src_no_ratelimit", "sd_src"))
                .forEach { sdUrls.add(it) }

            extractMetaContent(html, "og:video:secure_url")?.let { sdUrls.add(decodeEscapes(it)) }
            extractMetaContent(html, "og:video")?.let { sdUrls.add(decodeEscapes(it)) }

            extractRegexMatches(html, """/video_redirect/\?src=([^"'&\s]+)""")
                .mapNotNull { runCatching { URLDecoder.decode(decodeEscapes(it), "UTF-8") }.getOrNull() }
                .forEach { sdUrls.add(it) }

            val headers = buildMap {
                put("User-Agent", ua)
                put("Referer", "https://www.facebook.com/")
                if (res.cookies.isNotBlank()) put("Cookie", res.cookies)
            }
            val items = mutableListOf<DownloadableMedia>()

            hdUrls.filter(::isSafePublicTarget).firstOrNull()?.let { hd ->
                items.add(
                    DownloadableMedia(
                        id = shortHash(hd),
                        title = title,
                        mediaUrl = hd,
                        thumbnailUrl = thumb,
                        mimeType = "video/mp4",
                        qualityLabel = "HD Video",
                        formatLabel = "MP4",
                        kind = MediaKind.VIDEO,
                        headers = headers,
                        platform = SocialPlatform.FACEBOOK,
                        pageUrl = resolvedUrl
                    )
                )
            }
            sdUrls.filter(::isSafePublicTarget).filterNot { it in hdUrls }.firstOrNull()?.let { sd ->
                items.add(
                    DownloadableMedia(
                        id = shortHash(sd),
                        title = title,
                        mediaUrl = sd,
                        thumbnailUrl = thumb,
                        mimeType = "video/mp4",
                        qualityLabel = "SD Video",
                        formatLabel = "MP4",
                        kind = MediaKind.VIDEO,
                        headers = headers,
                        platform = SocialPlatform.FACEBOOK,
                        pageUrl = resolvedUrl
                    )
                )
            }

            return if (items.isNotEmpty()) {
                ResolveResult.Success(
                    pageTitle = title.take(100),
                    thumbnailUrl = thumb,
                    platform = SocialPlatform.FACEBOOK,
                    pageUrl = resolvedUrl,
                    items = items
                )
            } else null
        }

        // Fetch embed & normalized watch page concurrently first
        val primaryResults = primaryTargets.map { (target, ua) ->
            async {
                fetchTextWithMeta(
                    url = target,
                    userAgent = ua,
                    referer = "https://www.facebook.com/",
                    acceptLanguage = "en-US,en;q=0.9",
                    timeoutMs = FAST_HTTP_TIMEOUT_MS,
                    initialCookies = fbInitialCookies
                )?.let { extractFacebookResult(it, ua) }
            }
        }.awaitAll()
        primaryResults.firstOrNull { it != null }?.let { return@coroutineScope it }

        // Fallback to mbasic & original URL in parallel
        val fallbackResults = fallbackTargets.map { (target, ua) ->
            async {
                fetchTextWithMeta(
                    url = target,
                    userAgent = ua,
                    referer = "https://www.facebook.com/",
                    acceptLanguage = "en-US,en;q=0.9",
                    timeoutMs = FAST_HTTP_TIMEOUT_MS,
                    initialCookies = fbInitialCookies
                )?.let { extractFacebookResult(it, ua) }
            }
        }.awaitAll()
        fallbackResults.firstOrNull { it != null }?.let { return@coroutineScope it }

        ResolveResult.NeedsBrowser(
            url = resolvedUrl,
            platform = SocialPlatform.FACEBOOK,
            reason = "Facebook required JavaScript or login for this video. Open it in Smart Browser and tap play so the sniffer captures the real MP4 stream."
        )
    }

    private fun resolveGenericPage(url: String, platform: SocialPlatform): ResolveResult {
        val res = fetchTextWithMeta(url, userAgent = DESKTOP_UA)
        val html = res?.body.orEmpty()
        if (html.isBlank()) {
            return ResolveResult.Error(
                message = "Unable to load this link. Check your internet connection or open it in Smart Browser.",
                targetUrl = url,
                platform = platform
            )
        }

        val title = extractMetaContent(html, "og:title")
            ?: extractTitleTag(html)
            ?: "Web Media"
        val thumb = extractMetaContent(html, "og:image")?.let(::decodeEscapes).orEmpty()
        val foundVideos = linkedSetOf<String>()
        val foundPhotos = linkedSetOf<String>()

        extractMetaContent(html, "og:video:secure_url")?.let { foundVideos.add(resolveRelativeUrl(url, decodeEscapes(it))) }
        extractMetaContent(html, "og:video")?.let { foundVideos.add(resolveRelativeUrl(url, decodeEscapes(it))) }
        extractRegexMatches(html, """<video[^>]+src=["']([^"']+)["']""")
            .forEach { foundVideos.add(resolveRelativeUrl(url, decodeEscapes(it))) }
        extractRegexMatches(html, """<source[^>]+src=["']([^"']+\.(?:mp4|webm|mov|m4v|mkv)[^"']*)["']""")
            .forEach { foundVideos.add(resolveRelativeUrl(url, decodeEscapes(it))) }

        if (isSafePublicTarget(thumb)) {
            foundPhotos.add(thumb)
        }

        val items = mutableListOf<DownloadableMedia>()
        val headers = buildMap {
            put("User-Agent", DESKTOP_UA)
            put("Referer", url)
            res?.cookies?.takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
        }
        foundVideos.filter(::isSafePublicTarget).forEachIndexed { idx, mediaUrl ->
            items.add(
                DownloadableMedia(
                    id = shortHash(mediaUrl),
                    title = title,
                    mediaUrl = mediaUrl,
                    thumbnailUrl = thumb,
                    mimeType = "video/mp4",
                    qualityLabel = if (idx == 0) "Detected Video" else "Video ${idx + 1}",
                    formatLabel = "MP4",
                    kind = MediaKind.VIDEO,
                    headers = headers,
                    platform = platform,
                    pageUrl = url
                )
            )
        }
        if (items.isEmpty()) {
            foundPhotos.filter(::isSafePublicTarget).forEach { imgUrl ->
                items.add(
                    DownloadableMedia(
                        id = shortHash(imgUrl),
                        title = "${title}_photo",
                        mediaUrl = imgUrl,
                        thumbnailUrl = imgUrl,
                        mimeType = "image/jpeg",
                        qualityLabel = "Page Image",
                        formatLabel = "PHOTO",
                        kind = MediaKind.PHOTO,
                        headers = headers,
                        platform = platform,
                        pageUrl = url
                    )
                )
            }
        }

        return if (items.isNotEmpty()) {
            ResolveResult.Success(
                pageTitle = title.take(100),
                thumbnailUrl = thumb,
                platform = platform,
                pageUrl = url,
                items = items
            )
        } else {
            ResolveResult.NeedsBrowser(
                url = url,
                platform = platform,
                title = title,
                reason = "No direct video was found in the page HTML. Open it in Smart Browser and play the video to capture it live."
            )
        }
    }

    private fun resolveRedirectsViaGet(url: String, maxHops: Int = 5): String {
        var current = url
        repeat(maxHops) {
            if (!isSafePublicTarget(current)) return current
            val conn = runCatching { (URL(current).openConnection() as HttpURLConnection) }.getOrNull() ?: return current
            try {
                conn.instanceFollowRedirects = false
                conn.requestMethod = "GET"
                conn.connectTimeout = 4_500
                conn.readTimeout = 4_500
                conn.setRequestProperty("User-Agent", MOBILE_UA)
                conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                conn.setRequestProperty("Sec-Fetch-Dest", "document")
                conn.setRequestProperty("Sec-Fetch-Mode", "navigate")
                conn.setRequestProperty("Sec-Fetch-Site", "none")

                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: return current
                    val next = resolveRelativeUrl(current, loc)
                    val lowerNext = next.lowercase(Locale.ROOT)
                    if (!isSafePublicTarget(next) || next == current) return current
                    // Do not replace a clean share URL with a login wall or captcha page
                    if (lowerNext.contains("/login") || lowerNext.contains("/verify") ||
                        lowerNext.contains("captcha") || lowerNext.contains("/checkpoint")
                    ) {
                        return current
                    }
                    current = next
                } else {
                    return current
                }
            } catch (_: Throwable) {
                return current
            } finally {
                conn.disconnect()
            }
        }
        return current
    }

    private data class ProbeInfo(
        val contentType: String = "",
        val contentLength: Long = -1L,
        val finalUrl: String = ""
    )

    private fun probeHeaders(url: String): ProbeInfo {
        if (!isSafePublicTarget(url)) return ProbeInfo()
        val conn = runCatching { (URL(url).openConnection() as HttpURLConnection) }.getOrNull() ?: return ProbeInfo()
        return try {
            conn.instanceFollowRedirects = true
            conn.requestMethod = "HEAD"
            conn.connectTimeout = 4_000
            conn.readTimeout = 4_000
            conn.setRequestProperty("User-Agent", DESKTOP_UA)
            val code = conn.responseCode
            if (code in 200..299) {
                ProbeInfo(
                    contentType = conn.contentType.orEmpty(),
                    contentLength = conn.contentLengthLong,
                    finalUrl = conn.url?.toString().orEmpty()
                )
            } else {
                ProbeInfo()
            }
        } catch (_: Throwable) {
            ProbeInfo()
        } finally {
            conn.disconnect()
        }
    }

    internal fun fetchTextWithMeta(
        url: String,
        userAgent: String,
        referer: String? = null,
        acceptLanguage: String = "en-US,en;q=0.9",
        timeoutMs: Int = FAST_HTTP_TIMEOUT_MS,
        extraHeaders: Map<String, String> = emptyMap(),
        initialCookies: String = ""
    ): HttpTextResult? {
        var current = url
        val cookieJar = linkedMapOf<String, String>()
        if (initialCookies.isNotBlank()) {
            parseCookieStringIntoJar(initialCookies, cookieJar)
        }
        repeat(6) {
            if (!isSafePublicTarget(current)) return null
            val conn = runCatching { (URL(current).openConnection() as HttpURLConnection) }.getOrNull() ?: return null
            try {
                conn.instanceFollowRedirects = false
                conn.requestMethod = "GET"
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.setRequestProperty("User-Agent", userAgent)
                conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8")
                conn.setRequestProperty("Accept-Language", acceptLanguage)
                conn.setRequestProperty("Sec-Fetch-Dest", "document")
                conn.setRequestProperty("Sec-Fetch-Mode", "navigate")
                conn.setRequestProperty("Sec-Fetch-Site", if (referer != null) "same-origin" else "none")
                if (!referer.isNullOrBlank()) conn.setRequestProperty("Referer", referer)
                extraHeaders.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                if (cookieJar.isNotEmpty()) {
                    conn.setRequestProperty("Cookie", cookieJar.entries.joinToString("; ") { "${it.key}=${it.value}" })
                }

                val code = conn.responseCode
                collectCookies(conn, cookieJar)
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: return null
                    current = resolveRelativeUrl(current, loc)
                    return@repeat
                }
                if (code !in 200..299) return null
                val body = readLimitedUtf8(conn)
                return HttpTextResult(
                    body = body,
                    finalUrl = current,
                    cookies = cookieJar.entries.joinToString("; ") { "${it.key}=${it.value}" }
                )
            } catch (_: Throwable) {
                return null
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    private fun postForm(
        url: String,
        formBody: String,
        userAgent: String,
        referer: String? = null,
        timeoutMs: Int = FAST_HTTP_TIMEOUT_MS,
        extraHeaders: Map<String, String> = emptyMap()
    ): String? {
        if (!isSafePublicTarget(url)) return null
        val conn = runCatching { (URL(url).openConnection() as HttpURLConnection) }.getOrNull() ?: return null
        return try {
            val bytes = formBody.toByteArray(Charsets.UTF_8)
            conn.instanceFollowRedirects = true
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("User-Agent", userAgent)
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            conn.setRequestProperty("Accept", "application/json,text/plain,*/*")
            if (!referer.isNullOrBlank()) conn.setRequestProperty("Referer", referer)
            extraHeaders.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            if (conn.responseCode in 200..299) readLimitedUtf8(conn) else null
        } catch (_: Throwable) {
            null
        } finally {
            conn.disconnect()
        }
    }

    internal fun postJson(
        url: String,
        jsonBody: String,
        userAgent: String,
        extraHeaders: Map<String, String> = emptyMap(),
        timeoutMs: Int = FAST_HTTP_TIMEOUT_MS
    ): String? {
        if (!isSafePublicTarget(url)) return null
        val conn = runCatching { (URL(url).openConnection() as HttpURLConnection) }.getOrNull() ?: return null
        return try {
            val bytes = jsonBody.toByteArray(Charsets.UTF_8)
            conn.instanceFollowRedirects = true
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("User-Agent", userAgent)
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            conn.setRequestProperty("Accept", "application/json,*/*")
            extraHeaders.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            if (conn.responseCode in 200..299) readLimitedUtf8(conn) else null
        } catch (_: Throwable) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun collectCookies(conn: HttpURLConnection, jar: MutableMap<String, String>) {
        val setCookies = conn.headerFields.entries
            .filter { it.key != null && it.key.equals("Set-Cookie", ignoreCase = true) }
            .flatMap { it.value }
        for (raw in setCookies) {
            parseCookieStringIntoJar(raw.substringBefore(';'), jar)
        }
    }

    private fun parseCookieStringIntoJar(rawCookies: String, jar: MutableMap<String, String>) {
        rawCookies.split(';').forEach { part ->
            val trimmed = part.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx > 0) {
                val name = trimmed.substring(0, eqIdx).trim()
                val value = trimmed.substring(eqIdx + 1).trim()
                if (name.isNotEmpty() && value.isNotEmpty()) jar[name] = value
            }
        }
    }

    private fun readLimitedUtf8(conn: HttpURLConnection, maxChars: Int = 1_600_000): String =
        conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            val sb = StringBuilder()
            val buf = CharArray(8192)
            var total = 0
            while (total < maxChars) {
                val n = reader.read(buf)
                if (n <= 0) break
                sb.appendRange(buf, 0, n)
                total += n
            }
            sb.toString()
        }

    internal fun probeMediaStatus(url: String, headers: Map<String, String>): Int {
        var current = url
        repeat(4) {
            if (!isSafePublicTarget(current)) return 403
            val conn = runCatching { (URL(current).openConnection() as HttpURLConnection) }.getOrNull() ?: return -1
            try {
                conn.instanceFollowRedirects = false
                conn.requestMethod = "GET"
                conn.connectTimeout = 3_500
                conn.readTimeout = 4_000
                conn.setRequestProperty("User-Agent", headers["User-Agent"] ?: DESKTOP_UA)
                conn.setRequestProperty("Accept", "*/*")
                conn.setRequestProperty("Accept-Encoding", "identity")
                headers.forEach { (k, v) ->
                    if (!k.equals("User-Agent", ignoreCase = true) &&
                        !k.equals("Range", ignoreCase = true) &&
                        !k.equals("Accept-Encoding", ignoreCase = true)
                    ) {
                        conn.setRequestProperty(k, v)
                    }
                }
                conn.setRequestProperty("Range", "bytes=0-1023")
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: return -1
                    current = resolveRelativeUrl(current, loc)
                    return@repeat
                }
                return code
            } catch (_: Throwable) {
                return -1
            } finally {
                conn.disconnect()
            }
        }
        return -1
    }

    fun isSafePublicTarget(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.lowercase(Locale.ROOT)?.trim() ?: return false
        if (host.isBlank()) return false
        if (allowPrivateHostsForTesting) return true
        if (host == "localhost" || host.endsWith(".local")) return false
        return runCatching {
            val addr = InetAddress.getByName(host)
            !(addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress)
        }.getOrDefault(false)
    }

    companion object {
        internal const val FAST_HTTP_TIMEOUT_MS = 6_000
        private const val GLOBAL_RESOLVE_TIMEOUT_MS = 22_000L
        private const val RESOLVE_CACHE_TTL_MS = 90_000L
        private val DIRECT_MEDIA_EXTENSIONS = setOf(
            "mp4", "mkv", "webm", "mov", "m4v", "avi", "3gp",
            "mp3", "m4a", "aac", "ogg", "wav", "flac",
            "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "avif"
        )

        internal fun needsRedirectResolution(url: String, platform: SocialPlatform): Boolean {
            if (platform == SocialPlatform.WEB) return true
            if (platform == SocialPlatform.DIRECT) return false
            val lower = url.lowercase(Locale.ROOT)
            return when (platform) {
                SocialPlatform.TIKTOK -> extractTikTokVideoId(url) == null ||
                    lower.contains("vt.tiktok.com") || lower.contains("vm.tiktok.com") || lower.contains("/t/")
                SocialPlatform.YOUTUBE -> YouTubeInnerTubeResolver.extractVideoId(url) == null ||
                    lower.contains("youtu.be/")
                SocialPlatform.INSTAGRAM -> lower.contains("/share/") || lower.contains("instagr.am") ||
                    extractInstagramShortcode(url) == null
                SocialPlatform.FACEBOOK -> lower.contains("fb.watch") || lower.contains("fb.com") ||
                    lower.contains("/share/") || lower.contains("l.facebook.com")
                SocialPlatform.DIRECT, SocialPlatform.WEB -> false
            }
        }

        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        private val URL_REGEX = Pattern.compile("""https?://[^\s<>"'\]\)]+""", Pattern.CASE_INSENSITIVE)

        fun extractSafeHttpUrl(rawInput: String): String? {
            val trimmed = rawInput.trim()
            if (trimmed.isEmpty()) return null
            val matcher = URL_REGEX.matcher(trimmed)
            val candidate = if (matcher.find()) {
                matcher.group().trimEnd('.', ',', ';', ')', ']')
            } else if (!trimmed.contains(' ') && trimmed.contains('.') && !trimmed.contains("://")) {
                "https://$trimmed"
            } else {
                return null
            }
            val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
            if (scheme != "http" && scheme != "https") return null
            return if (!uri.host.isNullOrBlank()) candidate else null
        }

        fun detectPlatform(url: String): SocialPlatform {
            val host = runCatching { URI(url).host.orEmpty() }.getOrDefault("").lowercase(Locale.ROOT)
            return when {
                host.contains("youtube.com") || host.contains("youtu.be") -> SocialPlatform.YOUTUBE
                host.contains("tiktok.com") -> SocialPlatform.TIKTOK
                host.contains("facebook.com") || host.contains("fb.watch") || host == "fb.com" || host.endsWith(".fb.com") ->
                    SocialPlatform.FACEBOOK
                host.contains("instagram.com") || host.contains("instagr.am") -> SocialPlatform.INSTAGRAM
                else -> {
                    val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("").lowercase(Locale.ROOT)
                    val ext = path.substringAfterLast('.', "")
                    if (ext in setOf("mp4", "mkv", "webm", "mov", "m4v", "mp3", "m4a", "jpg", "jpeg", "png", "webp", "gif", "heic")) {
                        SocialPlatform.DIRECT
                    } else {
                        SocialPlatform.WEB
                    }
                }
            }
        }

        fun extractInstagramShortcode(url: String): String? {
            val regex = Regex("""instagram\.com/(?:share/)?(?:reel|reels|r|p|tv)/([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
            return regex.find(url)?.groupValues?.getOrNull(1)
        }

        fun extractTikTokVideoId(url: String): String? {
            val patterns = listOf(
                Regex("""tiktok\.com/@[^/]+/(?:video|photo)/(\d+)""", RegexOption.IGNORE_CASE),
                Regex("""tiktok\.com/(?:video|photo)/(\d+)""", RegexOption.IGNORE_CASE),
                Regex("""tiktok\.com/i18n/share/video/(\d+)""", RegexOption.IGNORE_CASE),
                Regex("""tiktok\.com/v/(\d+)""", RegexOption.IGNORE_CASE),
                Regex("""tiktok\.com/embed/(?:v2/)?(\d+)""", RegexOption.IGNORE_CASE),
                Regex("""[?&]item_id=(\d+)""", RegexOption.IGNORE_CASE)
            )
            for (p in patterns) {
                p.find(url)?.groupValues?.getOrNull(1)?.let { return it }
            }
            return null
        }

        internal fun extractTikTokCanonicalFromHtml(html: String): String? {
            val canonical = Regex("""<link[^>]+rel=["']canonical["'][^>]+href=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)?.let(::decodeEscapes)
            if (canonical != null && canonical.contains("tiktok.com", ignoreCase = true) && extractTikTokVideoId(canonical) != null) {
                return canonical
            }
            val refresh = Regex("""http-equiv=["']refresh["'][^>]+content=["'][^"']*url=([^"'\s]+)""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)?.let(::decodeEscapes)
            if (refresh != null && refresh.contains("tiktok.com", ignoreCase = true) && extractTikTokVideoId(refresh) != null) {
                return refresh
            }
            val ogUrl = Regex("""property=["']og:url["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)?.let(::decodeEscapes)
            if (ogUrl != null && ogUrl.contains("tiktok.com", ignoreCase = true) && extractTikTokVideoId(ogUrl) != null) {
                return ogUrl
            }
            return null
        }

        internal fun extractTikTokVideoIdFromHtml(html: String): String? {
            val patterns = listOf(
                Regex(""""itemId"\s*:\s*"(\d{15,22})""""),
                Regex(""""aweme_id"\s*:\s*"(\d{15,22})""""),
                Regex("""/@[^/"']+/video/(\d{15,22})"""),
                Regex("""/@[^/"']+/photo/(\d{15,22})""")
            )
            for (p in patterns) {
                p.find(html)?.groupValues?.getOrNull(1)?.let { return it }
            }
            return null
        }

        internal fun parseLoveTikResponse(
            jsonText: String,
            pageUrl: String,
            isSafe: (String) -> Boolean
        ): ResolveResult.Success? {
            val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
            if (!root.optString("status").equals("ok", ignoreCase = true)) return null
            val title = root.optString("desc").ifBlank { "TikTok Video" }.take(100)
            val author = root.optString("author_name").ifBlank { root.optString("author") }
            val cover = root.optString("cover").trim()
            val headers = mapOf("User-Agent" to DESKTOP_UA, "Referer" to "https://lovetik.com/")
            val items = mutableListOf<DownloadableMedia>()

            val links = root.optJSONArray("links")
            if (links != null) {
                for (i in 0 until links.length()) {
                    val obj = links.optJSONObject(i) ?: continue
                    val rawUrl = obj.optString("a").trim()
                    if (rawUrl.isBlank() || !isSafe(rawUrl)) continue
                    val label = obj.optString("t").replace(Regex("<[^>]+>"), "").trim()
                    val lowerLabel = label.lowercase(Locale.ROOT)
                    when {
                        lowerLabel.contains("mp3") || lowerLabel.contains("audio") -> {
                            items.add(
                                DownloadableMedia(
                                    id = shortHash(rawUrl),
                                    title = "${title}_audio",
                                    mediaUrl = rawUrl,
                                    thumbnailUrl = cover,
                                    mimeType = "audio/mpeg",
                                    qualityLabel = "Original Audio",
                                    formatLabel = "MP3",
                                    kind = MediaKind.AUDIO,
                                    headers = headers,
                                    platform = SocialPlatform.TIKTOK,
                                    pageUrl = pageUrl
                                )
                            )
                        }
                        lowerLabel.contains("image") || lowerLabel.contains("photo") -> {
                            items.add(
                                DownloadableMedia(
                                    id = shortHash(rawUrl),
                                    title = "${title}_photo_${i + 1}",
                                    mediaUrl = rawUrl,
                                    thumbnailUrl = rawUrl,
                                    mimeType = "image/jpeg",
                                    qualityLabel = label.ifBlank { "Photo" },
                                    formatLabel = "PHOTO",
                                    kind = MediaKind.PHOTO,
                                    headers = headers,
                                    platform = SocialPlatform.TIKTOK,
                                    pageUrl = pageUrl
                                )
                            )
                        }
                        else -> {
                            val quality = when {
                                lowerLabel.contains("hd") -> "HD No Watermark"
                                lowerLabel.contains("watermark") && !lowerLabel.contains("no") && !lowerLabel.contains("without") -> "Watermarked Video"
                                else -> "No Watermark MP4"
                            }
                            items.add(
                                DownloadableMedia(
                                    id = shortHash(rawUrl),
                                    title = title,
                                    mediaUrl = rawUrl,
                                    thumbnailUrl = cover,
                                    mimeType = "video/mp4",
                                    qualityLabel = quality,
                                    formatLabel = "MP4",
                                    kind = MediaKind.VIDEO,
                                    headers = headers,
                                    platform = SocialPlatform.TIKTOK,
                                    pageUrl = pageUrl
                                )
                            )
                        }
                    }
                }
            }
            if (items.isEmpty()) return null
            val ordered = items.sortedBy {
                when {
                    it.kind == MediaKind.VIDEO && it.qualityLabel.contains("HD") -> 0
                    it.kind == MediaKind.VIDEO && !it.qualityLabel.contains("Watermarked") -> 1
                    it.kind == MediaKind.VIDEO -> 2
                    it.kind == MediaKind.PHOTO -> 3
                    else -> 4
                }
            }.distinctBy { it.mediaUrl }
            return ResolveResult.Success(
                pageTitle = title,
                author = author,
                thumbnailUrl = cover,
                platform = SocialPlatform.TIKTOK,
                pageUrl = pageUrl,
                items = ordered
            )
        }

        internal fun normalizeTikWmUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            return when {
                trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
                trimmed.startsWith("//") -> "https:$trimmed"
                trimmed.startsWith("/") -> "https://www.tikwm.com$trimmed"
                else -> trimmed
            }
        }

        fun decodeEscapes(raw: String): String {
            var s = raw
            repeat(2) {
                s = s.replace("""\\\/""", "/")
                s = s.replace("""\\/""", "/")
                s = s.replace("""\/""", "/")
                s = s.replace("""\\u0026""", "&")
                s = s.replace("""\u0026""", "&")
                s = s.replace("""\u0025""", "%")
                s = s.replace("""\u003d""", "=")
                s = s.replace("""\u003D""", "=")
                s = s.replace("""\u002F""", "/")
                s = s.replace("""\u002f""", "/")
                s = s.replace("""\"""", "\"")
            }
            s = s.replace("&amp;", "&")
            s = s.replace("&#x2F;", "/")
            s = s.replace("&#x3D;", "=")
            s = s.replace("&#038;", "&")
            return s.trim().trim('"', '\\')
        }

        fun sanitizeFileName(raw: String, fallback: String = "media"): String {
            val cleaned = raw
                .replace(Regex("""[\\/:*?"<>|\r\n\t]+"""), "_")
                .replace("..", "_")
                .replace(Regex("""\s+"""), " ")
                .trim(' ', '.', '_')
                .take(72)
            return cleaned.ifBlank { fallback }
        }

        fun guessMimeFromExt(ext: String, fallback: String): String = when (ext.lowercase(Locale.ROOT)) {
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "ogg" -> "audio/ogg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "jpg", "jpeg" -> "image/jpeg"
            else -> fallback
        }

        fun extFromMime(mime: String, kind: MediaKind): String {
            val clean = mime.substringBefore(';').trim().lowercase(Locale.ROOT)
            return when (clean) {
                "video/webm" -> "webm"
                "video/x-matroska" -> "mkv"
                "video/quicktime" -> "mov"
                "video/mp4" -> "mp4"
                "audio/mpeg" -> "mp3"
                "audio/mp4", "audio/x-m4a" -> "m4a"
                "audio/aac" -> "aac"
                "audio/ogg" -> "ogg"
                "image/png" -> "png"
                "image/webp" -> "webp"
                "image/gif" -> "gif"
                "image/heic" -> "heic"
                "image/heif" -> "heif"
                "image/jpeg", "image/jpg" -> "jpg"
                else -> when (kind) {
                    MediaKind.VIDEO -> "mp4"
                    MediaKind.AUDIO -> "mp3"
                    MediaKind.PHOTO -> "jpg"
                }
            }
        }

        fun shortHash(value: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            return digest.take(6).joinToString("") { "%02x".format(it) }
        }

        private fun resolveRelativeUrl(base: String, target: String): String =
            runCatching { URI(base).resolve(target).toString() }.getOrDefault(target)

        private fun extractMetaContent(html: String, property: String): String? {
            val escaped = Regex.escape(property)
            val p1 = Regex("""<meta[^>]+(?:property|name)=["']$escaped["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            val p2 = Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']$escaped["']""", RegexOption.IGNORE_CASE)
            return (p1.find(html)?.groupValues?.getOrNull(1) ?: p2.find(html)?.groupValues?.getOrNull(1))
                ?.let(::decodeEscapes)
                ?.takeIf { it.isNotBlank() }
        }

        private fun extractTitleTag(html: String): String? =
            Regex("""<title[^>]*>([^<]+)</title>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)?.let(::decodeEscapes)?.takeIf { it.isNotBlank() }

        private fun extractJsonString(html: String, key: String): String? {
            val escaped = Regex.escape(key)
            val r = Regex(""""$escaped"\s*:\s*"((?:\\.|[^"\\])*)"""")
            return r.find(html)?.groupValues?.getOrNull(1)?.let(::decodeEscapes)?.takeIf { it.isNotBlank() }
        }

        private fun extractAllJsonUrls(html: String, keys: List<String>): List<String> {
            val results = linkedSetOf<String>()
            for (key in keys) {
                val escaped = Regex.escape(key)
                val r = Regex(""""$escaped"\s*:\s*"((?:\\.|[^"\\])+)"""")
                r.findAll(html).forEach { m ->
                    val decoded = decodeEscapes(m.groupValues[1])
                    if (decoded.startsWith("http://") || decoded.startsWith("https://")) {
                        results.add(decoded)
                    }
                }
            }
            return results.toList()
        }

        private fun extractVersionedMediaUrls(html: String, containerKey: String): List<String> {
            val results = linkedSetOf<String>()
            val marker = """"$containerKey""""
            val urlRegex = Regex(""""url"\s*:\s*"((?:\\.|[^"\\])+)"""")
            var searchFrom = 0
            while (searchFrom < html.length) {
                val idx = html.indexOf(marker, searchFrom)
                if (idx < 0) break
                val colonIdx = html.indexOf(':', idx + marker.length)
                if (colonIdx < 0) break
                val arrayStart = html.indexOf('[', colonIdx)
                if (arrayStart < 0 || arrayStart - colonIdx > 48) {
                    searchFrom = idx + marker.length
                    continue
                }
                var depth = 0
                var inStr = false
                var esc = false
                var arrayEnd = -1
                for (i in arrayStart until minOf(html.length, arrayStart + 16_000)) {
                    val c = html[i]
                    if (inStr) {
                        if (esc) esc = false
                        else if (c == '\\') esc = true
                        else if (c == '"') inStr = false
                    } else {
                        when (c) {
                            '"' -> inStr = true
                            '[' -> depth++
                            ']' -> {
                                depth--
                                if (depth == 0) {
                                    arrayEnd = i
                                    break
                                }
                            }
                        }
                    }
                }
                if (arrayEnd > arrayStart) {
                    val slice = html.substring(arrayStart, arrayEnd + 1)
                    urlRegex.findAll(slice).forEach { m ->
                        val decoded = decodeEscapes(m.groupValues[1])
                        if (decoded.startsWith("http://") || decoded.startsWith("https://")) {
                            results.add(decoded)
                        }
                    }
                    searchFrom = arrayEnd + 1
                } else {
                    searchFrom = idx + marker.length
                }
            }
            return results.toList()
        }

        internal fun extractCookieValue(cookieHeader: String, name: String): String {
            if (cookieHeader.isBlank() || name.isBlank()) return ""
            return cookieHeader.split(';')
                .map { it.trim() }
                .firstOrNull { it.startsWith("$name=") }
                ?.substringAfter('=')
                ?.trim()
                .orEmpty()
        }

        internal fun mergeCookies(existing: String, incoming: String): String {
            val map = linkedMapOf<String, String>()
            for (source in listOf(existing, incoming)) {
                source.split(';').forEach { part ->
                    val trimmed = part.trim()
                    val eqIdx = trimmed.indexOf('=')
                    if (eqIdx > 0) {
                        val k = trimmed.substring(0, eqIdx).trim()
                        val v = trimmed.substring(eqIdx + 1).trim()
                        if (k.isNotEmpty() && v.isNotEmpty()) map[k] = v
                    }
                }
            }
            return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        internal fun extractDashVideoUrls(raw: String): List<String> {
            if (!raw.contains("AdaptationSet") && !raw.contains("BaseURL")) return emptyList()
            val normalized = raw
                .replace("""\u003C""", "<")
                .replace("""\u003c""", "<")
                .replace("""\u003E""", ">")
                .replace("""\u003e""", ">")
                .replace("""\u0026""", "&")
                .replace("""\/""", "/")
                .replace("""\"""", "\"")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")

            val adaptationRegex = Regex("""<AdaptationSet\b[^>]*>.*?</AdaptationSet>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            val repRegex = Regex("""<Representation\b([^>]*)>(.*?)</Representation>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            val baseUrlRegex = Regex("""<BaseURL[^>]*>\s*(https?://[^<\s]+)\s*</BaseURL>""", RegexOption.IGNORE_CASE)
            val heightRegex = Regex("""\bheight=["'](\d+)["']""", RegexOption.IGNORE_CASE)
            val bandwidthRegex = Regex("""\bbandwidth=["'](\d+)["']""", RegexOption.IGNORE_CASE)

            val ranked = mutableListOf<Triple<Int, Int, String>>()
            adaptationRegex.findAll(normalized).forEach { setMatch ->
                val block = setMatch.value
                val isVideoSet = block.contains("""contentType="video"""", ignoreCase = true) ||
                    block.contains("""contentType='video'""", ignoreCase = true) ||
                    block.contains("""mimeType="video/""", ignoreCase = true) ||
                    block.contains("""mimeType='video/""", ignoreCase = true)
                if (!isVideoSet) return@forEach

                repRegex.findAll(block).forEach { repMatch ->
                    val attrs = repMatch.groupValues[1]
                    val body = repMatch.groupValues[2]
                    val url = baseUrlRegex.find(body)?.groupValues?.getOrNull(1)?.let(::decodeEscapes) ?: return@forEach
                    val h = heightRegex.find(attrs)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                    val bw = bandwidthRegex.find(attrs)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                    ranked.add(Triple(h, bw, url))
                }
            }
            return ranked
                .sortedWith(compareByDescending<Triple<Int, Int, String>> { it.first }.thenByDescending { it.second })
                .map { it.third }
                .distinct()
        }

        private fun extractRegexMatches(html: String, pattern: String): List<String> =
            Regex(pattern, RegexOption.IGNORE_CASE)
                .findAll(html)
                .mapNotNull { it.groupValues.getOrNull(1) }
                .toList()

        internal fun extractBalancedJson(source: String, marker: String): String? {
            val idx = source.indexOf(marker)
            if (idx < 0) return null
            val start = source.indexOf('{', idx + marker.length)
            if (start < 0) return null
            var depth = 0
            var inString = false
            var escape = false
            for (i in start until source.length) {
                val ch = source[i]
                if (inString) {
                    if (escape) {
                        escape = false
                    } else if (ch == '\\') {
                        escape = true
                    } else if (ch == '"') {
                        inString = false
                    }
                } else {
                    when (ch) {
                        '"' -> inString = true
                        '{' -> depth++
                        '}' -> {
                            depth--
                            if (depth == 0) {
                                return source.substring(start, i + 1)
                            }
                        }
                    }
                }
            }
            return null
        }

        fun isYouTubeMediaHost(rawUrl: String): Boolean {
            val host = runCatching { URI(rawUrl.trim()).host?.lowercase(Locale.ROOT) }.getOrNull() ?: return false
            return host == "googlevideo.com" ||
                host.endsWith(".googlevideo.com") ||
                host == "youtube.com" ||
                host.endsWith(".youtube.com") ||
                host == "youtu.be"
        }

        fun appendRangeQueryParam(rawUrl: String, start: Long, endInclusive: Long): String {
            val cleaned = rawUrl
                .replace(Regex("""([?&])range=[^&]*&?""", RegexOption.IGNORE_CASE), "$1")
                .trimEnd('&', '?')
            val sep = if (cleaned.contains('?')) '&' else '?'
            return "$cleaned${sep}range=$start-$endInclusive"
        }

        internal fun isSlowTikTokProxyUrl(rawUrl: String): Boolean {
            val host = runCatching { URI(rawUrl.trim()).host?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
            return host == "tikwm.com" || host.endsWith(".tikwm.com")
        }

        internal fun mergeTikTokResultsPreferDirectCdn(
            first: ResolveResult.Success,
            second: ResolveResult.Success
        ): ResolveResult.Success {
            val combined = (first.items + second.items)
                .distinctBy { it.mediaUrl }
                .sortedWith(
                    compareBy<DownloadableMedia> {
                        when (it.kind) {
                            MediaKind.VIDEO -> 0
                            MediaKind.PHOTO -> 1
                            MediaKind.AUDIO -> 2
                        }
                    }.thenBy {
                        if (isSlowTikTokProxyUrl(it.mediaUrl)) 1 else 0
                    }.thenBy {
                        val q = it.qualityLabel.lowercase(Locale.ROOT)
                        when {
                            q.contains("hd") && !q.contains("watermarked") -> 0
                            !q.contains("watermarked") -> 1
                            else -> 2
                        }
                    }
                )
            return first.copy(
                pageTitle = first.pageTitle.ifBlank { second.pageTitle },
                author = first.author.ifBlank { second.author },
                thumbnailUrl = first.thumbnailUrl.ifBlank { second.thumbnailUrl },
                items = combined
            )
        }
    }
}
