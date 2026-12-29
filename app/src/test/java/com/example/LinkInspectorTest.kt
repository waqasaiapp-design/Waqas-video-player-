package com.example

import com.example.downloader.DownloadSaveLocation
import com.example.downloader.DownloaderPlatform
import com.example.downloader.LinkInspectionResult
import com.example.downloader.LinkInspector
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
    fun detectsTikTokAndFacebookLinks() {
        assertEquals(
            DownloaderPlatform.TIKTOK,
            LinkInspector.detectPlatform("https://vt.tiktok.com/ZStjtBhPg/")
        )
        assertEquals(
            DownloaderPlatform.TIKTOK,
            LinkInspector.detectPlatform("https://www.tiktok.com/@user/video/123456")
        )
        assertEquals(
            DownloaderPlatform.FACEBOOK,
            LinkInspector.detectPlatform("https://fb.watch/abcd123/")
        )
        assertEquals(
            DownloaderPlatform.FACEBOOK,
            LinkInspector.detectPlatform("https://www.facebook.com/share/r/1HraNC9f8S/")
        )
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
    fun rejectsEmptyAndInvalidUrlsCleanly() = runTest {
        val emptyResult = LinkInspector.inspectUrl("   ")
        assertTrue(emptyResult is LinkInspectionResult.Error)

        val ftpResult = LinkInspector.inspectUrl("ftp://example.com/video.mp4")
        assertTrue(ftpResult is LinkInspectionResult.Error)

        val badDomain = LinkInspector.inspectUrl("https://notadomain/video.mp4")
        assertTrue(badDomain is LinkInspectionResult.Error)
    }

    @Test
    fun saveLocationMatchesRequiredFolderName() {
        assertEquals("WAQAS VIDEO DOWNLOADS", DownloadSaveLocation.MOVIES.subFolder)
        assertEquals("Movies / WAQAS VIDEO DOWNLOADS", DownloadSaveLocation.MOVIES.label)
    }
}
