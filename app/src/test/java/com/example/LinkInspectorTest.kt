package com.example

import com.example.downloader.DownloadSaveLocation
import com.example.downloader.DownloaderPlatform
import com.example.downloader.LinkContentKind
import com.example.downloader.LinkInspectionResult
import com.example.downloader.LinkInspector
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LinkInspectorTest {

    @Test
    fun detectsAndNormalizesYouTubeLinks() {
        assertEquals(
            DownloaderPlatform.YOUTUBE,
            LinkInspector.detectPlatform("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        )
        assertEquals(
            DownloaderPlatform.YOUTUBE,
            LinkInspector.detectPlatform("https://youtu.be/dQw4w9WgXcQ?si=abc")
        )
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            LinkInspector.normalizePlatformUrl("https://youtu.be/dQw4w9WgXcQ?si=abc", DownloaderPlatform.YOUTUBE)
        )
        assertEquals(
            "https://www.youtube.com/watch?v=abc123XYZ",
            LinkInspector.normalizePlatformUrl("https://www.youtube.com/shorts/abc123XYZ?feature=share", DownloaderPlatform.YOUTUBE)
        )
    }

    @Test
    fun detectsTikTokAndFacebookLinksAndKinds() {
        assertEquals(
            DownloaderPlatform.TIKTOK,
            LinkInspector.detectPlatform("https://vt.tiktok.com/ZStjtBhPg/")
        )
        assertEquals(
            LinkContentKind.TIKTOK_SHARE_LINK,
            LinkInspector.detectContentKind("https://vt.tiktok.com/ZStjtBhPg/", DownloaderPlatform.TIKTOK)
        )
        assertEquals(
            DownloaderPlatform.TIKTOK,
            LinkInspector.detectPlatform("https://www.tiktok.com/@user/video/123456")
        )
        assertEquals(
            LinkContentKind.TIKTOK_VIDEO,
            LinkInspector.detectContentKind("https://www.tiktok.com/@user/video/123456", DownloaderPlatform.TIKTOK)
        )
        assertEquals(
            LinkContentKind.TIKTOK_PHOTO,
            LinkInspector.detectContentKind("https://www.tiktok.com/@user/photo/999", DownloaderPlatform.TIKTOK)
        )
        assertEquals(
            DownloaderPlatform.FACEBOOK,
            LinkInspector.detectPlatform("https://fb.watch/abcd123/")
        )
        assertEquals(
            LinkContentKind.FACEBOOK_VIDEO,
            LinkInspector.detectContentKind("https://fb.watch/abcd123/", DownloaderPlatform.FACEBOOK)
        )
        assertEquals(
            DownloaderPlatform.FACEBOOK,
            LinkInspector.detectPlatform("https://www.facebook.com/share/r/1HraNC9f8S/")
        )
        assertEquals(
            LinkContentKind.FACEBOOK_REEL,
            LinkInspector.detectContentKind("https://www.facebook.com/share/r/1HraNC9f8S/", DownloaderPlatform.FACEBOOK)
        )
        assertEquals(
            "https://www.facebook.com/reel/1234567890/",
            LinkInspector.normalizePlatformUrl("https://www.facebook.com/reel/1234567890/?mibextid=abc", DownloaderPlatform.FACEBOOK)
        )
        assertEquals(
            "https://www.tiktok.com/@creator/video/7654321",
            LinkInspector.normalizePlatformUrl("https://www.tiktok.com/@creator/video/7654321?is_from_webapp=1", DownloaderPlatform.TIKTOK)
        )
    }

    @Test
    fun unwrapsFacebookOutboundRedirectLinks() {
        val wrapped = "https://l.facebook.com/l.php?u=https%3A%2F%2Fcdn.example.com%2Fauthorized.mp4&h=AT0"
        assertEquals("https://cdn.example.com/authorized.mp4", LinkInspector.extractNormalizedUrl(wrapped))
    }

    @Test
    fun extractsUrlsFromCaptionsAndBareDomains() {
        assertEquals(
            "https://vt.tiktok.com/ZStjtBhPg/",
            LinkInspector.extractNormalizedUrl("Watch this video https://vt.tiktok.com/ZStjtBhPg/ amazing!")
        )
        assertEquals(
            "https://example.com/sample.mp4",
            LinkInspector.extractNormalizedUrl("example.com/sample.mp4")
        )
    }

    @Test
    fun rejectsEmptyInvalidAndPrivateNetworkUrls() = runTest {
        assertTrue(LinkInspector.inspectUrl("   ") is LinkInspectionResult.Error)
        assertTrue(LinkInspector.inspectUrl("ftp://example.com/video.mp4") is LinkInspectionResult.Error)
        assertTrue(LinkInspector.inspectUrl("javascript:alert(1)") is LinkInspectionResult.Error)
        assertTrue(LinkInspector.inspectUrl("https://notadomain/video.mp4") is LinkInspectionResult.Error)
        assertFalse(LinkInspector.isSafeRemoteUrl("http://127.0.0.1/video.mp4"))
        assertFalse(LinkInspector.isSafeRemoteUrl("http://localhost:8080/video.mp4"))
        assertFalse(LinkInspector.isSafeRemoteUrl("http://192.168.1.10/video.mp4"))
        assertFalse(LinkInspector.isSafeRemoteUrl("http://169.254.169.254/latest/meta-data/"))
    }

    @Test
    fun resolvesRedirectsAndExtractsAuthorizedOgVideoMp4() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        val fakeMp4 = byteArrayOf(0x00, 0x00, 0x00, 0x18) + "ftypmp42".toByteArray() + ByteArray(64)

        try {
            server.createContext("/share-redirect") { ex ->
                ex.responseHeaders.add("Location", "http://127.0.0.1:$port/public-page")
                ex.sendResponseHeaders(302, -1)
                ex.close()
            }
            server.createContext("/public-page") { ex ->
                val html = """
                    <html><head>
                    <meta property="og:title" content="Demo Creator Clip" />
                    <meta property="og:video:secure_url" content="http://127.0.0.1:$port/media/clip.mp4" />
                    </head><body>ok</body></html>
                """.trimIndent().toByteArray()
                ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
                ex.sendResponseHeaders(200, if (ex.requestMethod == "HEAD") -1 else html.size.toLong())
                if (ex.requestMethod != "HEAD") ex.responseBody.write(html)
                ex.close()
            }
            server.createContext("/media/clip.mp4") { ex ->
                ex.responseHeaders.add("Content-Type", "video/mp4")
                ex.responseHeaders.add("Accept-Ranges", "bytes")
                ex.responseHeaders.add("Content-Length", fakeMp4.size.toString())
                if (ex.requestMethod == "HEAD") {
                    ex.sendResponseHeaders(200, -1)
                } else {
                    ex.sendResponseHeaders(200, fakeMp4.size.toLong())
                    ex.responseBody.write(fakeMp4)
                }
                ex.close()
            }
            server.createContext("/login-wall") { ex ->
                ex.responseHeaders.add("Location", "http://127.0.0.1:$port/login/?next=reel")
                ex.sendResponseHeaders(302, -1)
                ex.close()
            }
            server.createContext("/login/") { ex ->
                val body = "<html><title>Log in</title></html>".toByteArray()
                ex.responseHeaders.add("Content-Type", "text/html")
                ex.sendResponseHeaders(200, if (ex.requestMethod == "HEAD") -1 else body.size.toLong())
                if (ex.requestMethod != "HEAD") ex.responseBody.write(body)
                ex.close()
            }
            server.createContext("/manifest.m3u8") { ex ->
                ex.responseHeaders.add("Content-Type", "application/vnd.apple.mpegurl")
                ex.sendResponseHeaders(200, -1)
                ex.close()
            }
            server.createContext("/gone") { ex ->
                ex.sendResponseHeaders(404, -1)
                ex.close()
            }
            server.start()

            // 1. Redirect -> HTML with authorized og:video MP4 -> Downloadable!
            val ogResult = LinkInspector.inspectUrlInternal(
                "http://127.0.0.1:$port/share-redirect",
                allowLoopbackForTesting = true
            )
            assertTrue("Expected Downloadable, got $ogResult", ogResult is LinkInspectionResult.Downloadable)
            val dl = ogResult as LinkInspectionResult.Downloadable
            assertEquals("Demo Creator Clip.mp4", dl.suggestedFileName)
            assertEquals("MP4", dl.options.first().formatLabel)
            assertTrue(dl.options.first().supportsRangeResume)
            assertEquals(1, dl.redirectHops)

            // 2. Login wall redirect detected accurately
            assertTrue(LinkInspector.isLoginUrl("https://www.facebook.com/login/?next=https://www.facebook.com/reel/123"))
            assertTrue(LinkInspector.isLoginUrl("https://www.facebook.com/checkpoint/"))

            // 3. HLS manifest rejected honestly
            val hlsResult = LinkInspector.inspectUrlInternal(
                "http://127.0.0.1:$port/manifest.m3u8",
                allowLoopbackForTesting = true
            )
            assertTrue(hlsResult is LinkInspectionResult.Error)
            assertEquals(LinkContentKind.STREAMING_MANIFEST, (hlsResult as LinkInspectionResult.Error).contentKind)

            // 4. 404 unavailable link reported clearly
            val goneResult = LinkInspector.inspectUrlInternal(
                "http://127.0.0.1:$port/gone",
                allowLoopbackForTesting = true
            )
            assertTrue(goneResult is LinkInspectionResult.Error)
            assertEquals(404, (goneResult as LinkInspectionResult.Error).httpStatus)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun saveLocationMatchesRequiredFolderName() {
        assertEquals("WAQAS VIDEO DOWNLOADS", DownloadSaveLocation.MOVIES.subFolder)
        assertEquals("Movies / WAQAS VIDEO DOWNLOADS", DownloadSaveLocation.MOVIES.label)
    }
}
