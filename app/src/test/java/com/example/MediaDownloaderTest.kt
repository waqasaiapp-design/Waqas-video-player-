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
}
