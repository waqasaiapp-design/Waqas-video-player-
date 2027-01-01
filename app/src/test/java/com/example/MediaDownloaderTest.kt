package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.downloader.BrowserBookmarksStore
import com.example.downloader.BrowserUrlHelper
import com.example.downloader.MediaKind
import com.example.downloader.MediaUrlResolver
import com.example.downloader.ResolveResult
import com.example.downloader.SocialPlatform
import com.example.downloader.YouTubeInnerTubeResolver
import com.example.downloader.formatByteSize
import com.example.downloader.formatEta
import com.example.downloader.formatSpeed
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MediaDownloaderTest {

    @Test
    fun extractSafeHttpUrl_extractsFromSharedCaptionsAndBlocksUnsafeSchemes() {
        assertEquals(
            "https://vt.tiktok.com/ZSY12345/",
            MediaUrlResolver.extractSafeHttpUrl("Watch this amazing clip! https://vt.tiktok.com/ZSY12345/ #fyp")
        )
        assertEquals(
            "https://www.instagram.com/reel/CxY123abc/?igsh=123",
            MediaUrlResolver.extractSafeHttpUrl("https://www.instagram.com/reel/CxY123abc/?igsh=123.")
        )
        assertNull(MediaUrlResolver.extractSafeHttpUrl("file:///etc/passwd"))
        assertNull(MediaUrlResolver.extractSafeHttpUrl("javascript:alert(1)"))
        assertNull(MediaUrlResolver.extractSafeHttpUrl("content://media/external/video/1"))
        assertNull(MediaUrlResolver.extractSafeHttpUrl("not a link at all"))
    }

    @Test
    fun detectPlatform_recognizesAllRequestedPlatforms() {
        assertEquals(SocialPlatform.YOUTUBE, MediaUrlResolver.detectPlatform("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals(SocialPlatform.YOUTUBE, MediaUrlResolver.detectPlatform("https://m.youtube.com/watch?v=abc"))
        assertEquals(SocialPlatform.TIKTOK, MediaUrlResolver.detectPlatform("https://vt.tiktok.com/ZS1234/"))
        assertEquals(SocialPlatform.FACEBOOK, MediaUrlResolver.detectPlatform("https://fb.watch/xyz123/"))
        assertEquals(SocialPlatform.FACEBOOK, MediaUrlResolver.detectPlatform("https://www.facebook.com/share/r/1234/"))
        assertEquals(SocialPlatform.INSTAGRAM, MediaUrlResolver.detectPlatform("https://www.instagram.com/reel/ABC123/"))
        assertEquals(SocialPlatform.INSTAGRAM, MediaUrlResolver.detectPlatform("https://www.instagram.com/p/XYZ789/"))
        assertEquals(SocialPlatform.DIRECT, MediaUrlResolver.detectPlatform("https://cdn.example.com/clip.mp4"))
        assertEquals(SocialPlatform.DIRECT, MediaUrlResolver.detectPlatform("https://cdn.example.com/photo.jpg"))
        assertEquals(SocialPlatform.WEB, MediaUrlResolver.detectPlatform("https://example.com/post/42"))
    }

    @Test
    fun extractInstagramShortcode_handlesReelReelsPostTvAndShareLinks() {
        assertEquals("C9abc_123", MediaUrlResolver.extractInstagramShortcode("https://www.instagram.com/reel/C9abc_123/?igsh=x"))
        assertEquals("C9def-456", MediaUrlResolver.extractInstagramShortcode("https://www.instagram.com/reels/C9def-456/"))
        assertEquals("C9ghi789", MediaUrlResolver.extractInstagramShortcode("https://instagram.com/p/C9ghi789/"))
        assertEquals("C9jkl000", MediaUrlResolver.extractInstagramShortcode("https://www.instagram.com/tv/C9jkl000/"))
        assertEquals("ShareR99", MediaUrlResolver.extractInstagramShortcode("https://www.instagram.com/share/reel/ShareR99/?igsh=abc"))
        assertEquals("ShareShort77", MediaUrlResolver.extractInstagramShortcode("https://www.instagram.com/share/r/ShareShort77/?igsh=xyz"))
        assertEquals("ShareP88", MediaUrlResolver.extractInstagramShortcode("https://www.instagram.com/share/p/ShareP88/"))
        assertNull(MediaUrlResolver.extractInstagramShortcode("https://www.instagram.com/username/"))
    }

    @Test
    fun extractYouTubeAndTikTokIds_andNormalizeTikWmUrls() {
        assertEquals("dQw4w9WgXcQ", YouTubeInnerTubeResolver.extractVideoId("https://youtube.com/shorts/dQw4w9WgXcQ?feature=share"))
        assertEquals("dQw4w9WgXcQ", YouTubeInnerTubeResolver.extractVideoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=5"))
        assertEquals("dQw4w9WgXcQ", YouTubeInnerTubeResolver.extractVideoId("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTubeInnerTubeResolver.extractVideoId("https://www.youtube.com/live/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTubeInnerTubeResolver.extractVideoId("https://www.youtube.com/embed/dQw4w9WgXcQ"))
        assertNull(YouTubeInnerTubeResolver.extractVideoId("https://www.youtube.com/@channel"))

        assertEquals("7401234567890123456", MediaUrlResolver.extractTikTokVideoId("https://www.tiktok.com/@creator/video/7401234567890123456?is_from_webapp=1"))
        assertEquals("7401234567890123456", MediaUrlResolver.extractTikTokVideoId("https://www.tiktok.com/embed/v2/7401234567890123456"))
        assertNull(MediaUrlResolver.extractTikTokVideoId("https://vt.tiktok.com/YSJf418vMu/"))

        assertEquals("https://www.tikwm.com/video/media/play/123.mp4", MediaUrlResolver.normalizeTikWmUrl("/video/media/play/123.mp4"))
        assertEquals("https://cdn.example.com/a.mp4", MediaUrlResolver.normalizeTikWmUrl("//cdn.example.com/a.mp4"))
        assertEquals("https://cdn.example.com/b.mp4", MediaUrlResolver.normalizeTikWmUrl("https://cdn.example.com/b.mp4"))
    }

    @Test
    fun securityChecks_blockLocalAndPrivateTargetsInProductionMode() {
        val prodResolver = MediaUrlResolver(allowPrivateHostsForTesting = false)
        assertFalse(prodResolver.isSafePublicTarget("http://localhost:8080/video.mp4"))
        assertFalse(prodResolver.isSafePublicTarget("http://127.0.0.1/video.mp4"))
        assertFalse(prodResolver.isSafePublicTarget("http://192.168.1.5/video.mp4"))
        assertFalse(prodResolver.isSafePublicTarget("http://10.0.0.1/video.mp4"))
        assertFalse(prodResolver.isSafePublicTarget("file:///sdcard/a.mp4"))
    }

    @Test
    fun sanitizeAndEscapeHelpers_cleanUnsafeNamesAndDecodeJsonUrls() {
        assertEquals("my_video_1", MediaUrlResolver.sanitizeFileName("../my/video:1*?"))
        assertEquals("fallback", MediaUrlResolver.sanitizeFileName("...///", fallback = "fallback"))
        assertEquals(
            "https://cdn.fbcdn.net/v/video.mp4?a=1&b=2",
            MediaUrlResolver.decodeEscapes("""https:\/\/cdn.fbcdn.net\/v\/video.mp4?a=1\u0026b=2""")
        )
        assertEquals(
            "https://scontent.cdninstagram.com/v/reel.mp4?x=1&y=2",
            MediaUrlResolver.decodeEscapes("""https:\\\/\\\/scontent.cdninstagram.com\\\/v\\\/reel.mp4?x=1\\u0026y=2""")
        )
        assertEquals("1.5 MB", formatByteSize((1.5 * 1024 * 1024).toLong()))
        assertEquals("2.0 MB/s", formatSpeed(2L * 1024L * 1024L))
        assertEquals("1m 5s left", formatEta(65L))
    }

    @Test
    fun resolve_handlesRealLocalDirectVideoPhotoAndOpenGraphPage() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        val mp4Bytes = ByteArray(4096) { 0x1A }
        val jpgBytes = ByteArray(2048) { 0x2B }

        server.createContext("/sample.mp4") { exchange ->
            exchange.responseHeaders.add("Content-Type", "video/mp4")
            exchange.sendResponseHeaders(200, mp4Bytes.size.toLong())
            exchange.responseBody.use { it.write(mp4Bytes) }
        }
        server.createContext("/sample.jpg") { exchange ->
            exchange.responseHeaders.add("Content-Type", "image/jpeg")
            exchange.sendResponseHeaders(200, jpgBytes.size.toLong())
            exchange.responseBody.use { it.write(jpgBytes) }
        }
        server.createContext("/page") { exchange ->
            val html = """
                <html><head>
                  <title>Demo Clip</title>
                  <meta property="og:title" content="Demo Real Video" />
                  <meta property="og:video" content="http://127.0.0.1:$port/sample.mp4" />
                  <meta property="og:image" content="http://127.0.0.1:$port/sample.jpg" />
                </head><body>ok</body></html>
            """.trimIndent().toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            exchange.sendResponseHeaders(200, html.size.toLong())
            exchange.responseBody.use { it.write(html) }
        }
        server.start()

        try {
            val resolver = MediaUrlResolver(allowPrivateHostsForTesting = true)

            val videoRes = resolver.resolve("http://127.0.0.1:$port/sample.mp4")
            assertTrue(videoRes is ResolveResult.Success)
            val vSuccess = videoRes as ResolveResult.Success
            assertEquals(MediaKind.VIDEO, vSuccess.items.first().kind)
            assertEquals("video/mp4", vSuccess.items.first().mimeType)

            val photoRes = resolver.resolve("http://127.0.0.1:$port/sample.jpg")
            assertTrue(photoRes is ResolveResult.Success)
            val pSuccess = photoRes as ResolveResult.Success
            assertEquals(MediaKind.PHOTO, pSuccess.items.first().kind)
            assertEquals("image/jpeg", pSuccess.items.first().mimeType)

            val ogRes = resolver.resolve("http://127.0.0.1:$port/page")
            assertTrue(ogRes is ResolveResult.Success)
            val ogSuccess = ogRes as ResolveResult.Success
            assertEquals("Demo Real Video", ogSuccess.pageTitle)
            assertEquals("http://127.0.0.1:$port/sample.mp4", ogSuccess.items.first().mediaUrl)
            assertEquals(MediaKind.VIDEO, ogSuccess.items.first().kind)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun browserUrlHelper_turnsSearchQueriesIntoGoogleSearchAndKeepsUrls() {
        assertEquals(BrowserUrlHelper.HOME_URL, BrowserUrlHelper.resolveBrowserInput("   "))
        assertEquals("https://youtube.com", BrowserUrlHelper.resolveBrowserInput("youtube.com"))
        assertEquals("https://www.tiktok.com/@user", BrowserUrlHelper.resolveBrowserInput("https://www.tiktok.com/@user"))
        assertEquals(
            "https://www.google.com/search?q=funny+cat+videos",
            BrowserUrlHelper.resolveBrowserInput("funny cat videos")
        )
        assertTrue(
            BrowserUrlHelper.resolveBrowserInput("javascript:alert(1)").startsWith("https://www.google.com/search?q=")
        )
        assertEquals("tiktok.com", BrowserUrlHelper.displayHost("https://www.tiktok.com/@demo"))
        assertTrue(BrowserUrlHelper.isSecureUrl("https://google.com"))
        assertFalse(BrowserUrlHelper.isSecureUrl("http://example.com"))
    }

    @Test
    fun browserBookmarksStore_togglesAndPersistsBookmarks() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = BrowserBookmarksStore(context)
        val afterAdd = store.toggleBookmark("YouTube", "https://m.youtube.com/")
        assertEquals(1, afterAdd.size)
        assertEquals("YouTube", store.load().first().title)

        val afterToggleOff = store.toggleBookmark("YouTube", "https://m.youtube.com/")
        assertTrue(afterToggleOff.isEmpty())
    }

    @Test
    fun resolve_followsGetOnlyRedirectAndForwardsCookies() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port

        server.createContext("/short") { exchange ->
            if (exchange.requestMethod.equals("HEAD", ignoreCase = true)) {
                exchange.sendResponseHeaders(405, -1)
            } else {
                exchange.responseHeaders.add("Location", "http://127.0.0.1:$port/final-page")
                exchange.sendResponseHeaders(302, -1)
            }
            exchange.close()
        }
        server.createContext("/final-page") { exchange ->
            val html = """
                <html><head>
                  <meta property="og:title" content="Redirected Video" />
                  <meta property="og:video" content="http://127.0.0.1:$port/clip.mp4" />
                </head><body>ok</body></html>
            """.trimIndent().toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Set-Cookie", "sid=abc123; Path=/; HttpOnly")
            exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            exchange.sendResponseHeaders(200, html.size.toLong())
            exchange.responseBody.use { it.write(html) }
        }
        server.start()

        try {
            val resolver = MediaUrlResolver(allowPrivateHostsForTesting = true)
            val result = resolver.resolve("http://127.0.0.1:$port/short")
            assertTrue(result is ResolveResult.Success)
            val success = result as ResolveResult.Success
            assertEquals("Redirected Video", success.pageTitle)
            assertEquals("http://127.0.0.1:$port/clip.mp4", success.items.first().mediaUrl)
            assertEquals("sid=abc123", success.items.first().headers["Cookie"])
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun youTubeParser_extractsAdaptiveVideoWithAudioCompanionWhenProgressiveFormatsMissing() {
        val sampleJson = """
            {
              "videoDetails": {
                "title": "Demo Short",
                "author": "Creator"
              },
              "streamingData": {
                "adaptiveFormats": [
                  {
                    "url": "https://rr1.googlevideo.com/videoplayback?itag=137",
                    "mimeType": "video/mp4; codecs=\"avc1.640028\"",
                    "height": 1080,
                    "qualityLabel": "1080p",
                    "contentLength": "5242880"
                  },
                  {
                    "url": "https://rr1.googlevideo.com/videoplayback?itag=136",
                    "mimeType": "video/mp4; codecs=\"avc1.4d401f\"",
                    "height": 720,
                    "qualityLabel": "720p",
                    "contentLength": "2621440"
                  },
                  {
                    "url": "https://rr1.googlevideo.com/videoplayback?itag=140",
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "bitrate": 128000,
                    "contentLength": "524288"
                  }
                ]
              }
            }
        """.trimIndent()

        val parsed = YouTubeInnerTubeResolver.parsePlayerJson(
            jsonText = sampleJson,
            fallbackTitle = "YouTube Video",
            fallbackAuthor = "",
            fallbackThumb = "",
            pageUrl = "https://youtube.com/shorts/dQw4w9WgXcQ",
            requestUa = "com.google.android.youtube/20.10.38",
            includeRefererHeader = false,
            isSafePublicTarget = { it.startsWith("https://") }
        )

        val videos = parsed.items.filter { it.kind == MediaKind.VIDEO }
        assertEquals(2, videos.size)
        assertEquals("1080p Video + Audio", videos.first().qualityLabel)
        assertEquals("https://rr1.googlevideo.com/videoplayback?itag=140", videos.first().audioCompanionUrl)
        assertEquals("audio/mp4", videos.first().audioCompanionMime)
        assertFalse(videos.first().headers.containsKey("Referer"))
        assertTrue(parsed.items.any { it.kind == MediaKind.AUDIO })
    }

    @Test
    fun cookieAndDashHelpers_extractHighestQualityVideoFromEscapedManifest() {
        val merged = MediaUrlResolver.mergeCookies("csrftoken=old; sessionid=abc", "csrftoken=new; mid=xyz")
        assertEquals("new", MediaUrlResolver.extractCookieValue(merged, "csrftoken"))
        assertEquals("abc", MediaUrlResolver.extractCookieValue(merged, "sessionid"))
        assertEquals("xyz", MediaUrlResolver.extractCookieValue(merged, "mid"))

        val escapedDash = """
            "video_dash_manifest":"\u003CMPD\u003E\u003CAdaptationSet contentType=\"audio\"\u003E\u003CRepresentation bandwidth=\"128000\"\u003E\u003CBaseURL\u003Ehttps:\/\/cdn.example.com\/audio.mp4\u003C\/BaseURL\u003E\u003C\/Representation\u003E\u003C\/AdaptationSet\u003E\u003CAdaptationSet contentType=\"video\"\u003E\u003CRepresentation height=\"480\" bandwidth=\"500000\"\u003E\u003CBaseURL\u003Ehttps:\/\/cdn.example.com\/sd.mp4?a=1\u0026b=2\u003C\/BaseURL\u003E\u003C\/Representation\u003E\u003CRepresentation height=\"1080\" bandwidth=\"2500000\"\u003E\u003CBaseURL\u003Ehttps:\/\/cdn.example.com\/hd.mp4?a=1\u0026b=2\u003C\/BaseURL\u003E\u003C\/Representation\u003E\u003C\/AdaptationSet\u003E\u003C\/MPD\u003E"
        """.trimIndent()

        val urls = MediaUrlResolver.extractDashVideoUrls(escapedDash)
        assertEquals(2, urls.size)
        assertEquals("https://cdn.example.com/hd.mp4?a=1&b=2", urls.first())
        assertEquals("https://cdn.example.com/sd.mp4?a=1&b=2", urls.last())
    }

    @Test
    fun youTubeResolver_skips403BlockedClientAndSelectsWorking206Client() = runBlocking {
        val watchHtml = """{"INNERTUBE_API_KEY":"fake_key","VISITOR_DATA":"fake_visitor"}"""
        val blockedClientJson = """
            {
              "playabilityStatus": { "status": "OK" },
              "videoDetails": { "title": "Motu Patlu Test", "author": "Kids TV" },
              "streamingData": {
                "adaptiveFormats": [
                  {
                    "url": "https://rr1.googlevideo.com/videoplayback?id=blocked&itag=137",
                    "mimeType": "video/mp4; codecs=\"avc1.640028\"",
                    "height": 1080,
                    "qualityLabel": "1080p",
                    "contentLength": "5242880"
                  },
                  {
                    "url": "https://rr1.googlevideo.com/videoplayback?id=blocked&itag=140",
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "bitrate": 128000
                  }
                ]
              }
            }
        """.trimIndent()
        val workingClientJson = """
            {
              "playabilityStatus": { "status": "OK" },
              "videoDetails": { "title": "Motu Patlu Test", "author": "Kids TV" },
              "streamingData": {
                "formats": [
                  {
                    "url": "https://rr2.googlevideo.com/videoplayback?id=working&itag=18",
                    "mimeType": "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"",
                    "qualityLabel": "360p",
                    "contentLength": "2048000"
                  }
                ]
              }
            }
        """.trimIndent()

        var postCalls = 0
        val ytResolver = YouTubeInnerTubeResolver(
            fetchPage = { url, _, _ ->
                if (url.contains("oembed")) null
                else com.example.downloader.HttpTextResult(watchHtml, url, "")
            },
            postJson = { _, _, _, _ ->
                postCalls++
                if (postCalls == 1) blockedClientJson else workingClientJson
            },
            isSafePublicTarget = { it.startsWith("https://") },
            probeUrl = { url, _ ->
                if (url.contains("id=blocked")) 403 else 206
            }
        )

        val result = ytResolver.resolve("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        assertTrue("Expected Success from fallback client, got $result", result is ResolveResult.Success)
        val ok = result as ResolveResult.Success
        assertEquals(1, ok.items.size)
        assertTrue(ok.items.first().mediaUrl.contains("id=working"))
        assertTrue("Must try a second client after first returned HTTP 403", postCalls >= 2)
    }

    @Test
    fun youTubeResolver_returnsNeedsBrowserWhenAllClientsReturn403_andRejectsUnplayable() = runBlocking {
        val watchHtml = """{"INNERTUBE_API_KEY":"fake_key","VISITOR_DATA":"fake_visitor"}"""
        val blockedClientJson = """
            {
              "playabilityStatus": { "status": "OK" },
              "videoDetails": { "title": "Blocked Clip", "author": "Channel" },
              "streamingData": {
                "adaptiveFormats": [
                  {
                    "url": "https://rr1.googlevideo.com/videoplayback?id=only403&itag=137",
                    "mimeType": "video/mp4; codecs=\"avc1.640028\"",
                    "height": 1080,
                    "qualityLabel": "1080p"
                  },
                  {
                    "url": "https://rr1.googlevideo.com/videoplayback?id=only403&itag=140",
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\""
                  }
                ]
              }
            }
        """.trimIndent()
        val ytResolver = YouTubeInnerTubeResolver(
            fetchPage = { url, _, _ ->
                if (url.contains("oembed")) null
                else com.example.downloader.HttpTextResult(watchHtml, url, "")
            },
            postJson = { _, _, _, _ -> blockedClientJson },
            isSafePublicTarget = { it.startsWith("https://") },
            probeUrl = { _, _ -> 403 }
        )

        val result = ytResolver.resolve("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        assertTrue("Must return NeedsBrowser instead of broken 403 download, got $result", result is ResolveResult.NeedsBrowser)
        assertTrue((result as ResolveResult.NeedsBrowser).reason.contains("403"))

        val unplayableJson = """
            {
              "playabilityStatus": { "status": "LOGIN_REQUIRED" },
              "streamingData": {
                "formats": [
                  { "url": "https://rr1.googlevideo.com/videoplayback?id=login", "mimeType": "video/mp4", "qualityLabel": "360p" }
                ]
              }
            }
        """.trimIndent()
        val parsed = YouTubeInnerTubeResolver.parsePlayerJson(
            jsonText = unplayableJson,
            fallbackTitle = "Test",
            fallbackAuthor = "",
            fallbackThumb = "",
            pageUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            requestUa = "UA",
            includeRefererHeader = false,
            isSafePublicTarget = { true }
        )
        assertTrue("Non-OK playabilityStatus must yield no streams", parsed.items.isEmpty())
    }

    @Test
    fun youTubeHelpers_andRangeGetProbe_handle403And206Properly() {
        assertTrue(MediaUrlResolver.isYouTubeMediaHost("https://rr3---sn-abc.googlevideo.com/videoplayback?itag=137"))
        assertTrue(MediaUrlResolver.isYouTubeMediaHost("https://youtu.be/dQw4w9WgXcQ"))
        assertFalse(MediaUrlResolver.isYouTubeMediaHost("https://scontent.cdninstagram.com/reel.mp4"))

        assertEquals(
            "https://rr1.googlevideo.com/videoplayback?itag=137&range=0-1023",
            MediaUrlResolver.appendRangeQueryParam("https://rr1.googlevideo.com/videoplayback?itag=137&range=50-99", 0, 1023)
        )
        assertEquals(
            5242880L,
            com.example.downloader.MediaDownloadEngine.parseContentLengthFromUrl(
                "https://rr1.googlevideo.com/videoplayback?itag=137&clen=5242880&ei=abc"
            )
        )
        val variants = com.example.downloader.MediaDownloadEngine.buildYouTubeHeaderVariants(
            mapOf("User-Agent" to "TestUA/1.0", "Referer" to "https://www.youtube.com/")
        )
        assertTrue(variants.any { !it.containsKey("Referer") && !it.containsKey("Origin") })
        assertTrue(variants.any { it["Origin"] == "https://www.youtube.com" })

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        server.createContext("/ok") { ex ->
            val data = ByteArray(2048) { 1 }
            ex.responseHeaders.add("Content-Type", "video/mp4")
            ex.sendResponseHeaders(206, data.size.toLong())
            ex.responseBody.use { it.write(data) }
        }
        server.createContext("/blocked") { ex ->
            ex.sendResponseHeaders(403, -1)
            ex.close()
        }
        server.start()
        try {
            val resolver = MediaUrlResolver(allowPrivateHostsForTesting = true)
            assertEquals(206, resolver.probeMediaStatus("http://127.0.0.1:$port/ok", mapOf("User-Agent" to "TestUA")))
            assertEquals(403, resolver.probeMediaStatus("http://127.0.0.1:$port/blocked", mapOf("User-Agent" to "TestUA")))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun tikTokHelpers_extractPhotoAndShareIds_htmlCanonical_andLoveTikResponse() {
        assertEquals("7409998887776665554", MediaUrlResolver.extractTikTokVideoId("https://www.tiktok.com/@creator/photo/7409998887776665554?is_from_webapp=1"))
        assertEquals("7409998887776665554", MediaUrlResolver.extractTikTokVideoId("https://www.tiktok.com/i18n/share/video/7409998887776665554/"))
        assertEquals("7409998887776665554", MediaUrlResolver.extractTikTokVideoId("https://www.tiktok.com/video/7409998887776665554"))
        assertEquals("7409998887776665554", MediaUrlResolver.extractTikTokVideoId("https://m.tiktok.com/share?item_id=7409998887776665554"))

        val htmlCanonical = """<html><head><link rel="canonical" href="https://www.tiktok.com/@demo/video/7401112223334445556" /></head></html>"""
        assertEquals(
            "https://www.tiktok.com/@demo/video/7401112223334445556",
            MediaUrlResolver.extractTikTokCanonicalFromHtml(htmlCanonical)
        )
        val htmlRefresh = """<html><head><meta http-equiv="refresh" content="0;url=https://www.tiktok.com/@demo/video/7401112223334445556" /></head></html>"""
        assertEquals(
            "https://www.tiktok.com/@demo/video/7401112223334445556",
            MediaUrlResolver.extractTikTokCanonicalFromHtml(htmlRefresh)
        )
        val htmlItemId = """<script>{"itemInfo":{"itemStruct":{"itemId":"7401112223334445556"}}}</script>"""
        assertEquals("7401112223334445556", MediaUrlResolver.extractTikTokVideoIdFromHtml(htmlItemId))

        val loveTikJson = """
            {
              "status": "ok",
              "desc": "Funny Cat Clip",
              "author_name": "Cat Lover",
              "cover": "https://p16.tiktokcdn.com/cover.jpg",
              "links": [
                { "t": "<b>MP4</b> (Watermark)", "a": "https://cdn.example.com/wm.mp4" },
                { "t": "<b>MP4</b> HD No Watermark", "a": "https://cdn.example.com/hd.mp4" },
                { "t": "<b>MP3</b> Audio", "a": "https://cdn.example.com/audio.mp3" }
              ]
            }
        """.trimIndent()
        val parsed = MediaUrlResolver.parseLoveTikResponse(loveTikJson, "https://vt.tiktok.com/YSJC/") { it.startsWith("https://") }
        assertTrue(parsed != null)
        assertEquals("Funny Cat Clip", parsed!!.pageTitle)
        assertEquals("Cat Lover", parsed.author)
        assertEquals("https://cdn.example.com/hd.mp4", parsed.items.first().mediaUrl)
        assertEquals("HD No Watermark", parsed.items.first().qualityLabel)
        assertTrue(parsed.items.any { it.kind == MediaKind.AUDIO && it.mediaUrl == "https://cdn.example.com/audio.mp3" })
    }

    @Test
    fun downloadCompletenessHelpers_enforceFullContentRangeAndClenSize() {
        assertEquals(
            83_886_080L,
            com.example.downloader.MediaDownloadEngine.parseTotalFromContentRange("bytes 0-2097151/83886080")
        )
        assertEquals(-1L, com.example.downloader.MediaDownloadEngine.parseTotalFromContentRange("bytes 0-100/*"))
        assertEquals(
            83_886_080L,
            com.example.downloader.MediaDownloadEngine.resolveExpectedTotalBytes(
                contentRangeTotal = 83_886_080L,
                contentLength = 2_097_152L,
                urlClen = 10_000_000L,
                entityTotal = 5_000_000L
            )
        )
        assertEquals(
            10_000_000L,
            com.example.downloader.MediaDownloadEngine.resolveExpectedTotalBytes(
                contentRangeTotal = -1L,
                contentLength = -1L,
                urlClen = 10_000_000L,
                entityTotal = -1L
            )
        )
        assertFalse(com.example.downloader.MediaDownloadEngine.isDownloadComplete(16L * 1024 * 1024, 80L * 1024 * 1024))
        assertFalse(com.example.downloader.MediaDownloadEngine.isDownloadComplete(0L, 100L))
        assertTrue(com.example.downloader.MediaDownloadEngine.isDownloadComplete(80L * 1024 * 1024, 80L * 1024 * 1024))
        assertTrue(com.example.downloader.MediaDownloadEngine.isDownloadComplete(1024L, -1L))
    }

    @Test
    fun chunkedDownload_retriesTransientCutoffAndNeverSavesPartialVideoAsCompleted() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = com.example.data.db.AppDatabase.getInstance(context)
        val engine = com.example.downloader.MediaDownloadEngine(
            context = context,
            dao = db.appDao(),
            allowPrivateHostsForTesting = true
        )

        val fullData = ByteArray(10_000) { idx -> (idx % 251).toByte() }
        val chunkSize = 4_000L
        var transientHit = false

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port

        server.createContext("/flaky") { ex ->
            val rangeParam = Regex("""range=(\d+)-(\d+)""").find(ex.requestURI.rawQuery.orEmpty())
            val start = rangeParam?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val end = (rangeParam?.groupValues?.get(2)?.toIntOrNull() ?: (fullData.size - 1)).coerceAtMost(fullData.size - 1)
            if (start == 4_000 && !transientHit) {
                transientHit = true
                ex.sendResponseHeaders(503, -1)
                ex.close()
                return@createContext
            }
            val slice = fullData.copyOfRange(start, end + 1)
            ex.responseHeaders.add("Content-Type", "video/mp4")
            ex.responseHeaders.add("Content-Range", "bytes $start-$end/${fullData.size}")
            ex.sendResponseHeaders(206, slice.size.toLong())
            ex.responseBody.use { it.write(slice) }
        }

        server.createContext("/cut_at_4000") { ex ->
            val rangeParam = Regex("""range=(\d+)-(\d+)""").find(ex.requestURI.rawQuery.orEmpty())
            val start = rangeParam?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val end = (rangeParam?.groupValues?.get(2)?.toIntOrNull() ?: (fullData.size - 1)).coerceAtMost(fullData.size - 1)
            if (start >= 4_000) {
                ex.sendResponseHeaders(403, -1)
                ex.close()
                return@createContext
            }
            val slice = fullData.copyOfRange(start, end + 1)
            ex.responseHeaders.add("Content-Type", "video/mp4")
            ex.responseHeaders.add("Content-Range", "bytes $start-$end/${fullData.size}")
            ex.sendResponseHeaders(206, slice.size.toLong())
            ex.responseBody.use { it.write(slice) }
        }
        server.start()

        try {
            val flakyDest = java.io.File(context.cacheDir, "test_flaky_full.mp4")
            flakyDest.delete()
            val entity = com.example.data.db.DownloadEntity(
                id = "test_chunked_1",
                sourceUrl = "http://127.0.0.1:$port/flaky?clen=${fullData.size}",
                originalPageUrl = "http://127.0.0.1:$port/flaky",
                platform = "YOUTUBE",
                fileName = "test_flaky.mp4",
                mimeType = "video/mp4",
                formatLabel = "MP4",
                qualityLabel = "1080p Video + Audio",
                isAudioOnly = false,
                saveLocation = "MOVIES",
                totalBytes = fullData.size.toLong(),
                downloadedBytes = 0L,
                supportsRangeResume = true,
                status = "DOWNLOADING",
                createdAtMs = 1L,
                updatedAtMs = 1L
            )
            val okRes = engine.attemptYouTubeChunkedDownload(
                baseUrl = entity.sourceUrl,
                headers = mapOf("User-Agent" to "TestUA"),
                initialEntity = entity,
                destFile = flakyDest,
                chunkSizeBytes = chunkSize
            )
            assertTrue("Expected transient 503 to be retried to full completion, got $okRes", okRes.javaClass.simpleName == "Downloaded")
            assertEquals(fullData.size.toLong(), flakyDest.length())
            assertTrue("Downloaded bytes must match server exactly", fullData.contentEquals(flakyDest.readBytes()))
            flakyDest.delete()

            val cutDest = java.io.File(context.cacheDir, "test_cut.mp4")
            cutDest.delete()
            val cutEntity = entity.copy(
                id = "test_chunked_2",
                sourceUrl = "http://127.0.0.1:$port/cut_at_4000?clen=${fullData.size}"
            )
            val cutRes = engine.attemptYouTubeChunkedDownload(
                baseUrl = cutEntity.sourceUrl,
                headers = mapOf("User-Agent" to "TestUA"),
                initialEntity = cutEntity,
                destFile = cutDest,
                chunkSizeBytes = chunkSize
            )
            assertEquals("Permanent cutoff must return Failed instead of saving partial file!", "Failed", cutRes.javaClass.simpleName)
            assertEquals(4_000L, cutDest.length())
            cutDest.delete()
            Unit
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun needsRedirectResolution_skipsCanonicalUrlsAndUnwrapsShortShareLinks() {
        assertFalse(
            MediaUrlResolver.needsRedirectResolution(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                SocialPlatform.YOUTUBE
            )
        )
        assertFalse(
            MediaUrlResolver.needsRedirectResolution(
                "https://youtube.com/shorts/dQw4w9WgXcQ",
                SocialPlatform.YOUTUBE
            )
        )
        assertFalse(
            MediaUrlResolver.needsRedirectResolution(
                "https://www.tiktok.com/@creator/video/7401234567890123456",
                SocialPlatform.TIKTOK
            )
        )
        assertFalse(
            MediaUrlResolver.needsRedirectResolution(
                "https://www.instagram.com/reel/C9abc_123/",
                SocialPlatform.INSTAGRAM
            )
        )
        assertFalse(
            MediaUrlResolver.needsRedirectResolution(
                "https://www.facebook.com/reel/123456789/",
                SocialPlatform.FACEBOOK
            )
        )
        assertFalse(
            MediaUrlResolver.needsRedirectResolution(
                "https://cdn.example.com/clip.mp4",
                SocialPlatform.DIRECT
            )
        )

        assertTrue(
            MediaUrlResolver.needsRedirectResolution(
                "https://vt.tiktok.com/YSJbRSaMyL/",
                SocialPlatform.TIKTOK
            )
        )
        assertTrue(
            MediaUrlResolver.needsRedirectResolution(
                "https://vm.tiktok.com/ZSY12345/",
                SocialPlatform.TIKTOK
            )
        )
        assertTrue(
            MediaUrlResolver.needsRedirectResolution(
                "https://youtu.be/dQw4w9WgXcQ",
                SocialPlatform.YOUTUBE
            )
        )
        assertTrue(
            MediaUrlResolver.needsRedirectResolution(
                "https://fb.watch/xyz123/",
                SocialPlatform.FACEBOOK
            )
        )
        assertTrue(
            MediaUrlResolver.needsRedirectResolution(
                "https://www.facebook.com/share/r/1234/",
                SocialPlatform.FACEBOOK
            )
        )
        assertTrue(
            MediaUrlResolver.needsRedirectResolution(
                "https://www.instagram.com/share/reel/ShareR99/",
                SocialPlatform.INSTAGRAM
            )
        )
        assertTrue(
            MediaUrlResolver.needsRedirectResolution(
                "https://example.com/post/42",
                SocialPlatform.WEB
            )
        )
    }

    @Test
    fun resolve_usesShortTermCacheAndHonorsBypassCache() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        var getHits = 0
        server.createContext("/cached-page") { ex ->
            if (ex.requestMethod.equals("GET", ignoreCase = true)) {
                getHits++
                val html = """
                    <html><head>
                      <meta property="og:title" content="Cached Clip" />
                      <meta property="og:video" content="http://127.0.0.1:$port/video.mp4" />
                    </head><body>ok</body></html>
                """.trimIndent().toByteArray(Charsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
                ex.sendResponseHeaders(200, html.size.toLong())
                ex.responseBody.use { it.write(html) }
            } else {
                ex.sendResponseHeaders(405, -1)
                ex.close()
            }
        }
        server.start()

        try {
            val resolver = MediaUrlResolver(allowPrivateHostsForTesting = true)
            val targetUrl = "http://127.0.0.1:$port/cached-page"

            val first = resolver.resolve(targetUrl)
            assertTrue(first is ResolveResult.Success)
            val hitsAfterFirst = getHits
            assertTrue(hitsAfterFirst >= 1)

            val second = resolver.resolve(targetUrl)
            assertTrue(second is ResolveResult.Success)
            assertEquals("Repeat resolve should hit cache without extra network requests", hitsAfterFirst, getHits)

            val bypassed = resolver.resolve(targetUrl, bypassCache = true)
            assertTrue(bypassed is ResolveResult.Success)
            assertTrue("bypassCache = true must re-fetch fresh data", getHits > hitsAfterFirst)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun canResumeWithFreshCandidate_preservesPartialBytesForMatchingItagOnly() {
        val currentEntity = com.example.data.db.DownloadEntity(
            id = "yt_partial_1",
            sourceUrl = "https://rr1.googlevideo.com/videoplayback?itag=18&expire=100&clen=45000000",
            originalPageUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            platform = "YOUTUBE",
            fileName = "yt.mp4",
            mimeType = "video/mp4",
            formatLabel = "MP4",
            qualityLabel = "360p Video",
            isAudioOnly = false,
            saveLocation = "MOVIES",
            totalBytes = 45_000_000L,
            downloadedBytes = 15_728_640L,
            supportsRangeResume = true,
            status = "DOWNLOADING",
            createdAtMs = 1L,
            updatedAtMs = 1L
        )
        val sameItagFreshUrl = com.example.downloader.DownloadableMedia(
            id = "cand_same",
            title = "yt",
            mediaUrl = "https://rr2.googlevideo.com/videoplayback?itag=18&expire=999&clen=45000000",
            thumbnailUrl = "",
            mimeType = "video/mp4",
            qualityLabel = "360p Video",
            formatLabel = "MP4",
            kind = MediaKind.VIDEO,
            sizeBytesEstimate = 45_000_000L,
            platform = SocialPlatform.YOUTUBE,
            pageUrl = currentEntity.originalPageUrl
        )
        val differentItagCandidate = sameItagFreshUrl.copy(
            id = "cand_diff",
            mediaUrl = "https://rr2.googlevideo.com/videoplayback?itag=136&expire=999&clen=80000000",
            qualityLabel = "720p Video + Audio",
            sizeBytesEstimate = 80_000_000L
        )

        assertTrue(
            com.example.downloader.MediaDownloadEngine.canResumeWithFreshCandidate(
                currentEntity = currentEntity,
                candidate = sameItagFreshUrl,
                partialBytes = 15_728_640L
            )
        )
        assertFalse(
            com.example.downloader.MediaDownloadEngine.canResumeWithFreshCandidate(
                currentEntity = currentEntity,
                candidate = differentItagCandidate,
                partialBytes = 15_728_640L
            )
        )
        assertFalse(
            com.example.downloader.MediaDownloadEngine.canResumeWithFreshCandidate(
                currentEntity = currentEntity,
                candidate = sameItagFreshUrl,
                partialBytes = 0L
            )
        )
    }

    @Test
    fun chunkedYouTubeResume_andMultiSegmentDirectDownload_produceByteExactFiles() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = com.example.data.db.AppDatabase.getInstance(context)
        val engine = com.example.downloader.MediaDownloadEngine(
            context = context,
            dao = db.appDao(),
            allowPrivateHostsForTesting = true
        )

        // 1. Test multi-segment 3-worker parallel Range download (2.1 MB > MULTI_SEGMENT_MIN_BYTES)
        val bigData = ByteArray(2_100_000) { idx -> ((idx * 7 + 13) % 251).toByte() }
        val rangeRequests = java.util.concurrent.atomic.AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port

        server.createContext("/tiktok_fast.mp4") { ex ->
            val rangeHdr = ex.requestHeaders.getFirst("Range")
            if (rangeHdr != null && rangeHdr.startsWith("bytes=")) {
                rangeRequests.incrementAndGet()
                val parts = rangeHdr.removePrefix("bytes=").split('-')
                val start = parts[0].toInt()
                val end = parts.getOrNull(1)?.takeIf { it.isNotBlank() }?.toInt() ?: (bigData.size - 1)
                val safeEnd = end.coerceAtMost(bigData.size - 1)
                val slice = bigData.copyOfRange(start, safeEnd + 1)
                ex.responseHeaders.add("Content-Type", "video/mp4")
                ex.responseHeaders.add("Accept-Ranges", "bytes")
                ex.responseHeaders.add("Content-Range", "bytes $start-$safeEnd/${bigData.size}")
                ex.sendResponseHeaders(206, slice.size.toLong())
                ex.responseBody.use { it.write(slice) }
            } else {
                ex.responseHeaders.add("Content-Type", "video/mp4")
                ex.responseHeaders.add("Accept-Ranges", "bytes")
                ex.sendResponseHeaders(200, bigData.size.toLong())
                ex.responseBody.use { out ->
                    var pos = 0
                    while (pos < bigData.size) {
                        val n = minOf(65_536, bigData.size - pos)
                        out.write(bigData, pos, n)
                        pos += n
                    }
                }
            }
        }

        // Server that advertises Accept-Ranges but rejects Range with 200 OK (tests safe fallback)
        server.createContext("/tiktok_fallback200.mp4") { ex ->
            ex.responseHeaders.add("Content-Type", "video/mp4")
            ex.responseHeaders.add("Accept-Ranges", "bytes")
            ex.sendResponseHeaders(200, bigData.size.toLong())
            ex.responseBody.use { it.write(bigData) }
        }
        server.start()

        try {
            val fastFile = java.io.File(context.cacheDir, "test_multiseg_fast.mp4")
            fastFile.delete()
            val entity = com.example.data.db.DownloadEntity(
                id = "test_multi_1",
                sourceUrl = "http://127.0.0.1:$port/tiktok_fast.mp4",
                originalPageUrl = "https://vt.tiktok.com/demo",
                platform = "TIKTOK",
                fileName = "tt.mp4",
                mimeType = "video/mp4",
                formatLabel = "MP4",
                qualityLabel = "HD No Watermark",
                isAudioOnly = false,
                saveLocation = "MOVIES",
                totalBytes = bigData.size.toLong(),
                downloadedBytes = 0L,
                supportsRangeResume = false,
                status = "DOWNLOADING",
                createdAtMs = 1L,
                updatedAtMs = 1L
            )
            val res = engine.attemptDirectDownload(
                urlToFetch = entity.sourceUrl,
                headers = mapOf("User-Agent" to "TestUA"),
                initialEntity = entity,
                tempFile = fastFile,
                tryResume = false
            )
            assertEquals("Expected multi-segment download to succeed", "Downloaded", res.javaClass.simpleName)
            assertEquals(bigData.size.toLong(), fastFile.length())
            assertTrue("Multi-segment file bytes must match server byte-for-byte", bigData.contentEquals(fastFile.readBytes()))
            assertTrue("Expected parallel Range workers to execute", rangeRequests.get() >= 2)
            fastFile.delete()

            val fallbackFile = java.io.File(context.cacheDir, "test_multiseg_fallback.mp4")
            fallbackFile.delete()
            val fbEntity = entity.copy(id = "test_multi_2", sourceUrl = "http://127.0.0.1:$port/tiktok_fallback200.mp4")
            val fbRes = engine.attemptDirectDownload(
                urlToFetch = fbEntity.sourceUrl,
                headers = mapOf("User-Agent" to "TestUA"),
                initialEntity = fbEntity,
                tempFile = fallbackFile,
                tryResume = false
            )
            assertEquals("Expected fallback when 206 rejected to still complete", "Downloaded", fbRes.javaClass.simpleName)
            assertTrue("Fallback file bytes must match server byte-for-byte", bigData.contentEquals(fallbackFile.readBytes()))
            fallbackFile.delete()
            Unit
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun tikTokMergeHelper_prioritizesDirectCdnOverSlowTikWmProxy() {
        val proxyItem = com.example.downloader.DownloadableMedia(
            id = "p1",
            title = "TT",
            mediaUrl = "https://www.tikwm.com/video/media/hdplay/123.mp4",
            thumbnailUrl = "",
            mimeType = "video/mp4",
            qualityLabel = "HD No Watermark",
            formatLabel = "MP4",
            kind = MediaKind.VIDEO,
            platform = SocialPlatform.TIKTOK,
            pageUrl = "https://vt.tiktok.com/abc"
        )
        val directCdnItem = proxyItem.copy(
            id = "d1",
            mediaUrl = "https://v16-webapp-prime.tiktokcdn.com/video/tos/123.mp4"
        )
        val proxyResult = ResolveResult.Success(
            pageTitle = "TT",
            platform = SocialPlatform.TIKTOK,
            pageUrl = "https://vt.tiktok.com/abc",
            items = listOf(proxyItem)
        )
        val directResult = ResolveResult.Success(
            pageTitle = "TT",
            platform = SocialPlatform.TIKTOK,
            pageUrl = "https://vt.tiktok.com/abc",
            items = listOf(directCdnItem)
        )

        val merged = MediaUrlResolver.mergeTikTokResultsPreferDirectCdn(proxyResult, directResult)
        assertEquals(2, merged.items.size)
        assertEquals(directCdnItem.mediaUrl, merged.items.first().mediaUrl)
        assertTrue(MediaUrlResolver.isSlowTikTokProxyUrl(proxyItem.mediaUrl))
        assertFalse(MediaUrlResolver.isSlowTikTokProxyUrl(directCdnItem.mediaUrl))
    }
}
