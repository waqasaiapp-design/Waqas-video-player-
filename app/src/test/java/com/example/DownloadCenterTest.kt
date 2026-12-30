package com.example

import android.content.Context
import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.downloader.DownloadMediaKind
import com.example.downloader.DownloadPlatform
import com.example.downloader.DownloadStatus
import com.example.downloader.DownloaderPreferences
import com.example.downloader.LinkAnalyzer
import com.example.downloader.MediaDownloadEngine
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DownloadCenterTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var prefs: DownloaderPreferences
    private lateinit var server: HttpServer
    private lateinit var validPngBytes: ByteArray
    private val fakeMp4Bytes = ByteArray(128 * 1024) { i ->
        when (i) {
            4 -> 'f'.code.toByte()
            5 -> 't'.code.toByte()
            6 -> 'y'.code.toByte()
            7 -> 'p'.code.toByte()
            else -> (i % 251).toByte()
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefs = DownloaderPreferences(context)

        val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        validPngBytes = out.toByteArray()

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/video.mp4") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            exchange.responseHeaders.add("Content-Type", "video/mp4")
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            exchange.responseHeaders.add("Content-Disposition", "attachment; filename=\"sample_clip.mp4\"")
            if (range != null && range.startsWith("bytes=")) {
                val parts = range.removePrefix("bytes=").split("-")
                val start = parts[0].toIntOrNull() ?: 0
                val end = parts.getOrNull(1)?.toIntOrNull()?.coerceAtMost(fakeMp4Bytes.lastIndex) ?: fakeMp4Bytes.lastIndex
                val slice = fakeMp4Bytes.copyOfRange(start, end + 1)
                exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${fakeMp4Bytes.size}")
                if (exchange.requestMethod == "HEAD") {
                    exchange.responseHeaders.add("Content-Length", slice.size.toString())
                    exchange.sendResponseHeaders(206, -1)
                    exchange.close()
                } else {
                    exchange.sendResponseHeaders(206, slice.size.toLong())
                    exchange.responseBody.use { it.write(slice) }
                }
            } else {
                if (exchange.requestMethod == "HEAD") {
                    exchange.responseHeaders.add("Content-Length", fakeMp4Bytes.size.toString())
                    exchange.sendResponseHeaders(200, -1)
                    exchange.close()
                } else {
                    exchange.sendResponseHeaders(200, fakeMp4Bytes.size.toLong())
                    exchange.responseBody.use { it.write(fakeMp4Bytes) }
                }
            }
        }
        server.createContext("/photo.png") { exchange ->
            exchange.responseHeaders.add("Content-Type", "image/png")
            if (exchange.requestMethod == "HEAD") {
                exchange.responseHeaders.add("Content-Length", validPngBytes.size.toString())
                exchange.sendResponseHeaders(200, -1)
                exchange.close()
            } else {
                exchange.sendResponseHeaders(200, validPngBytes.size.toLong())
                exchange.responseBody.use { it.write(validPngBytes) }
            }
        }
        server.createContext("/login_wall.mp4") { exchange ->
            val html = "<!DOCTYPE html><html><body>Login Required</body></html>".toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            exchange.sendResponseHeaders(200, html.size.toLong())
            exchange.responseBody.use { it.write(html) }
        }
        server.createContext("/forbidden.mp4") { exchange ->
            exchange.sendResponseHeaders(403, -1)
            exchange.close()
        }
        server.createContext("/not_found.mp4") { exchange ->
            exchange.sendResponseHeaders(404, -1)
            exchange.close()
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
        db.close()
    }

    private fun baseUrl(): String = "http://127.0.0.1:${server.address.port}"

    @Test
    fun linkAnalyzer_normalizesAndDetectsAllPlatformsAndBlocksLocalhost() {
        val extracted = LinkAnalyzer.normalizeUrl("Check this out! https://vm.tiktok.com/ZM12345/ cool")
        assertEquals("https://vm.tiktok.com/ZM12345/", extracted)
        assertNull(LinkAnalyzer.normalizeUrl("not a link at all"))

        assertEquals(DownloadPlatform.TIKTOK, LinkAnalyzer.detectPlatform("https://www.tiktok.com/@user/video/123"))
        assertEquals(DownloadPlatform.FACEBOOK, LinkAnalyzer.detectPlatform("https://fb.watch/abc123/"))
        assertEquals(DownloadPlatform.INSTAGRAM_VIDEO, LinkAnalyzer.detectPlatform("https://www.instagram.com/reel/XYZ/"))
        assertEquals(DownloadPlatform.INSTAGRAM_PHOTO, LinkAnalyzer.detectPlatform("https://www.instagram.com/p/XYZ/", preferPhotoMode = true))
        assertEquals(DownloadPlatform.YOUTUBE, LinkAnalyzer.detectPlatform("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals(DownloadPlatform.DIRECT_VIDEO, LinkAnalyzer.detectPlatform("https://cdn.example.com/movie.mp4"))
        assertEquals(DownloadPlatform.DIRECT_IMAGE, LinkAnalyzer.detectPlatform("https://cdn.example.com/pic.jpg"))
        assertEquals(DownloadPlatform.INSTAGRAM_PHOTO, LinkAnalyzer.detectPlatform("https://scontent.cdninstagram.com/v/photo.jpg"))

        assertFalse(LinkAnalyzer.isSafePublicUrl("http://127.0.0.1:8080/video.mp4", allowLoopbackForTest = false))
        assertFalse(LinkAnalyzer.isSafePublicUrl("http://localhost/video.mp4", allowLoopbackForTest = false))
        assertEquals("clip.mp4", LinkAnalyzer.extractFileNameFromDisposition("attachment; filename=\"clip.mp4\""))
        assertEquals("video/mp4", LinkAnalyzer.inferMimeFromUrl("https://example.com/a/b/test.mp4"))
        assertEquals("image/png", LinkAnalyzer.inferMimeFromUrl("https://example.com/a/b/test.png"))
    }

    @Test
    fun realHttpEngine_downloadsVideoAndImagePreventsDuplicatesAndRejectsHtmlLoginWall() = runBlocking {
        var refreshedCount = 0
        val engine = MediaDownloadEngine(
            context = context,
            dao = db.appDao(),
            preferences = prefs,
            onMediaSaved = { refreshedCount++ },
            allowLoopbackForTest = true
        )

        // 1. Inspect & download real video stream
        val videoInspect = LinkAnalyzer.inspectLink("${baseUrl()}/video.mp4", allowLoopbackForTest = true)
        assertTrue(videoInspect.canDownloadDirectly)
        assertEquals(DownloadMediaKind.VIDEO, videoInspect.mediaKind)
        assertTrue(videoInspect.supportsRangeResume)
        assertEquals("sample_clip.mp4", videoInspect.fileName)
        assertEquals(fakeMp4Bytes.size.toLong(), videoInspect.contentLengthBytes)

        val enqVideo = engine.enqueueDownload(videoInspect, startImmediately = false).getOrThrow()
        engine.executeDownload(enqVideo.id, AtomicBoolean(false), AtomicBoolean(false))

        val savedVideo = db.appDao().getDownload(enqVideo.id)
        assertNotNull(savedVideo)
        assertEquals(DownloadStatus.COMPLETED.dbKey, savedVideo!!.status)
        assertEquals(fakeMp4Bytes.size.toLong(), savedVideo.downloadedBytes)
        assertTrue(savedVideo.savedAbsolutePath.contains("WAQAS VIDEO DOWNLOADS"))

        // 2. Duplicate URL is blocked honestly
        val dupResult = engine.enqueueDownload(videoInspect, startImmediately = false)
        assertTrue(dupResult.isFailure)

        // 3. Inspect & download real image in Instagram Photos mode
        val imgInspect = LinkAnalyzer.inspectLink("${baseUrl()}/photo.png", preferPhotoMode = true, allowLoopbackForTest = true)
        assertTrue(imgInspect.canDownloadDirectly)
        assertEquals(DownloadMediaKind.IMAGE, imgInspect.mediaKind)
        assertEquals(DownloadPlatform.INSTAGRAM_PHOTO, imgInspect.platform)

        val enqImg = engine.enqueueDownload(imgInspect, startImmediately = false).getOrThrow()
        engine.executeDownload(enqImg.id, AtomicBoolean(false), AtomicBoolean(false))

        val savedImg = db.appDao().getDownload(enqImg.id)
        assertNotNull(savedImg)
        assertEquals(DownloadStatus.COMPLETED.dbKey, savedImg!!.status)
        assertEquals("8×8", savedImg.qualityLabel)
        assertTrue(savedImg.savedAbsolutePath.contains("WAQAS INSTAGRAM PHOTOS"))
        assertEquals(2, refreshedCount)

        // Verify saved image bytes match exactly when written to file fallback
        if (savedImg.savedUriString.startsWith("file://")) {
            val path = android.net.Uri.parse(savedImg.savedUriString).path!!
            assertArrayEquals(validPngBytes, File(path).readBytes())
        }

        // 4. HTML login wall disguised as .mp4 must NEVER claim success
        val htmlInspect = LinkAnalyzer.inspectLink("${baseUrl()}/login_wall.mp4", allowLoopbackForTest = true)
        assertFalse(htmlInspect.canDownloadDirectly)

        // 5. HTTP 403 & 404 must fail with honest messages
        val forbidden = LinkAnalyzer.inspectLink("${baseUrl()}/forbidden.mp4", allowLoopbackForTest = true)
        assertFalse(forbidden.canDownloadDirectly)
        assertTrue(forbidden.message.contains("403"))

        val notFound = LinkAnalyzer.inspectLink("${baseUrl()}/not_found.mp4", allowLoopbackForTest = true)
        assertFalse(notFound.canDownloadDirectly)
        assertTrue(notFound.message.contains("404"))
    }

    @Test
    fun realHttpEngine_resumesPartialDownloadViaHttp206Range() = runBlocking {
        val engine = MediaDownloadEngine(
            context = context,
            dao = db.appDao(),
            preferences = prefs,
            allowLoopbackForTest = true
        )
        val inspect = LinkAnalyzer.inspectLink("${baseUrl()}/video.mp4", allowLoopbackForTest = true)
        assertTrue(inspect.supportsRangeResume)
        val enqueued = engine.enqueueDownload(inspect, startImmediately = false).getOrThrow()

        // Seed first 40 KB into .part file as if user paused mid-download
        val tmpDir = File(context.filesDir, "downloader_tmp").apply { mkdirs() }
        val partFile = File(tmpDir, "${enqueued.id}.part")
        val splitPoint = 40 * 1024
        partFile.writeBytes(fakeMp4Bytes.copyOfRange(0, splitPoint))

        engine.executeDownload(enqueued.id, AtomicBoolean(false), AtomicBoolean(false))

        val completed = db.appDao().getDownload(enqueued.id)
        assertNotNull(completed)
        assertEquals(DownloadStatus.COMPLETED.dbKey, completed!!.status)
        assertEquals(fakeMp4Bytes.size.toLong(), completed.downloadedBytes)
        assertFalse("Temp .part file should be cleaned up after completion", partFile.exists())
        if (completed.savedUriString.startsWith("file://")) {
            val savedPath = android.net.Uri.parse(completed.savedUriString).path!!
            assertArrayEquals(fakeMp4Bytes, File(savedPath).readBytes())
        }
    }
}
