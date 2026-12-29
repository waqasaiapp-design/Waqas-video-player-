package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDao
import com.example.data.db.DownloadEntity
import com.example.data.db.MediaRecordEntity
import com.example.data.db.PhotoFavoriteEntity
import com.example.data.db.PlaylistEntity
import com.example.data.db.PlaylistItemEntity
import com.example.data.db.TransferHistoryEntity
import com.example.downloader.DownloadFormatOption
import com.example.downloader.DownloadSaveLocation
import com.example.downloader.DownloadStatus
import com.example.downloader.DownloaderPlatform
import com.example.downloader.VideoDownloadEngine
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class VideoDownloadEngineTest {

    private class FakeAppDao : AppDao {
        private val map = ConcurrentHashMap<String, DownloadEntity>()
        private val flow = MutableStateFlow<List<DownloadEntity>>(emptyList())

        override fun observeAllRecords(): Flow<List<MediaRecordEntity>> = emptyFlow()
        override suspend fun getRecord(uriString: String): MediaRecordEntity? = null
        override suspend fun upsertRecord(record: MediaRecordEntity) {}
        override suspend fun updatePlaybackProgress(uriString: String, positionMs: Long, durationMs: Long, playedAt: Long) {}
        override suspend fun setFavorite(uriString: String, favorite: Boolean) {}
        override suspend fun setPrivate(uriString: String, isPrivate: Boolean) {}
        override suspend fun clearPlaybackHistory() {}
        override suspend fun deleteRecord(uriString: String) {}
        override fun observePlaylists(): Flow<List<PlaylistEntity>> = emptyFlow()
        override fun observeAllPlaylistItems(): Flow<List<PlaylistItemEntity>> = emptyFlow()
        override suspend fun insertPlaylist(playlist: PlaylistEntity): Long = 0L
        override suspend fun deletePlaylist(playlistId: Long) {}
        override suspend fun renamePlaylist(playlistId: Long, newName: String) {}
        override suspend fun insertPlaylistItem(item: PlaylistItemEntity) {}
        override suspend fun removePlaylistItem(playlistId: Long, uriString: String) {}
        override fun observeFavoritePhotoUris(): Flow<List<String>> = emptyFlow()
        override suspend fun addPhotoFavorite(entity: PhotoFavoriteEntity) {}
        override suspend fun removePhotoFavorite(uriString: String) {}
        override fun observeTransferHistory(): Flow<List<TransferHistoryEntity>> = emptyFlow()
        override suspend fun insertTransferHistory(entry: TransferHistoryEntity): Long = 0L
        override suspend fun deleteTransferHistory(id: Long) {}
        override suspend fun clearTransferHistory() {}

        override fun observeDownloads(): Flow<List<DownloadEntity>> = flow
        override suspend fun getAllDownloads(): List<DownloadEntity> = map.values.sortedBy { it.createdAtMs }
        override suspend fun getDownload(id: String): DownloadEntity? = map[id]
        override suspend fun upsertDownload(entity: DownloadEntity) {
            map[entity.id] = entity
            flow.value = map.values.sortedByDescending { it.createdAtMs }
        }
        override suspend fun deleteDownload(id: String) {
            map.remove(id)
            flow.value = map.values.sortedByDescending { it.createdAtMs }
        }
        override suspend fun clearFinishedDownloads() {
            map.entries.removeIf {
                it.value.status in setOf("COMPLETED", "FAILED", "CANCELLED")
            }
            flow.value = map.values.sortedByDescending { it.createdAtMs }
        }
    }

    private suspend fun awaitTerminalStatus(dao: FakeAppDao, id: String, timeoutMs: Long = 10_000L): DownloadEntity {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val row = dao.getDownload(id)
            if (row != null && row.status in setOf(
                    DownloadStatus.COMPLETED.name,
                    DownloadStatus.FAILED.name,
                    DownloadStatus.CANCELLED.name
                )
            ) {
                return row
            }
            Thread.sleep(50L)
        }
        return dao.getDownload(id) ?: error("Download $id never inserted")
    }

    @Test
    fun downloadsRealMp4AndRejectsHtmlOrTruncatedResponses() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dao = FakeAppDao()
        var refreshCount = 0
        val engine = VideoDownloadEngine(
            context = context,
            dao = dao,
            onLibraryRefreshNeeded = { refreshCount++ },
            allowLoopbackForTesting = true
        )

        val mp4Payload = byteArrayOf(0x00, 0x00, 0x00, 0x18) + "ftypmp42".toByteArray() + ByteArray(2048) { (it % 127).toByte() }
        val htmlError = "<!DOCTYPE html><html><body>Login required</body></html>".toByteArray()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        try {
            server.createContext("/good.mp4") { ex ->
                ex.responseHeaders.add("Content-Type", "video/mp4")
                ex.responseHeaders.add("Accept-Ranges", "bytes")
                ex.sendResponseHeaders(200, mp4Payload.size.toLong())
                ex.responseBody.use { it.write(mp4Payload) }
            }
            server.createContext("/fake-mp4-is-html.mp4") { ex ->
                ex.responseHeaders.add("Content-Type", "video/mp4")
                ex.sendResponseHeaders(200, htmlError.size.toLong())
                ex.responseBody.use { it.write(htmlError) }
            }
            server.createContext("/truncated.mp4") { ex ->
                ex.responseHeaders.add("Content-Type", "video/mp4")
                ex.sendResponseHeaders(200, (mp4Payload.size * 2).toLong())
                ex.responseBody.use { it.write(mp4Payload.copyOf(256)) }
            }
            server.createContext("/forbidden.mp4") { ex ->
                ex.sendResponseHeaders(403, -1)
                ex.close()
            }
            server.start()

            // 1. Authorized valid MP4 succeeds and writes exact bytes
            val goodOpt = DownloadFormatOption(
                id = "opt1",
                url = "http://127.0.0.1:$port/good.mp4",
                label = "Original Video (MP4)",
                resolutionLabel = "Source Quality",
                formatLabel = "MP4",
                mimeType = "video/mp4",
                isAudioOnly = false,
                sizeBytes = mp4Payload.size.toLong(),
                supportsRangeResume = true
            )
            val goodId = engine.enqueue(
                goodOpt,
                DownloaderPlatform.FACEBOOK,
                goodOpt.url,
                "fb_authorized_clip.mp4",
                DownloadSaveLocation.MOVIES
            ).getOrThrow()
            val goodRow = awaitTerminalStatus(dao, goodId)
            assertEquals(DownloadStatus.COMPLETED.name, goodRow.status)
            assertEquals(mp4Payload.size.toLong(), goodRow.downloadedBytes)
            assertTrue(goodRow.savedAbsolutePath.contains("WAQAS VIDEO DOWNLOADS"))
            val savedFile = File(goodRow.savedAbsolutePath)
            assertTrue(savedFile.exists())
            assertArrayEquals(mp4Payload, savedFile.readBytes())
            assertTrue(refreshCount >= 1)

            // 2. HTML error page disguised with video/mp4 Content-Type MUST FAIL
            val htmlOpt = goodOpt.copy(id = "opt2", url = "http://127.0.0.1:$port/fake-mp4-is-html.mp4", sizeBytes = htmlError.size.toLong())
            val htmlId = engine.enqueue(htmlOpt, DownloaderPlatform.TIKTOK, htmlOpt.url, "bad_html.mp4", DownloadSaveLocation.MOVIES).getOrThrow()
            val htmlRow = awaitTerminalStatus(dao, htmlId)
            assertEquals(DownloadStatus.FAILED.name, htmlRow.status)
            assertNotNull(htmlRow.errorMessage)
            assertTrue(htmlRow.errorMessage!!.contains("HTML/JSON", ignoreCase = true))

            // 3. Truncated download MUST FAIL (never falsely COMPLETED)
            val truncOpt = goodOpt.copy(id = "opt3", url = "http://127.0.0.1:$port/truncated.mp4", sizeBytes = (mp4Payload.size * 2).toLong())
            val truncId = engine.enqueue(truncOpt, DownloaderPlatform.DIRECT, truncOpt.url, "trunc.mp4", DownloadSaveLocation.MOVIES).getOrThrow()
            val truncRow = awaitTerminalStatus(dao, truncId)
            assertEquals(DownloadStatus.FAILED.name, truncRow.status)
            assertTrue(truncRow.errorMessage.orEmpty().contains("incomplete", ignoreCase = true))

            // 4. HTTP 403 forbidden MUST FAIL clearly
            val forbOpt = goodOpt.copy(id = "opt4", url = "http://127.0.0.1:$port/forbidden.mp4", sizeBytes = 0L)
            val forbId = engine.enqueue(forbOpt, DownloaderPlatform.FACEBOOK, forbOpt.url, "forb.mp4", DownloadSaveLocation.MOVIES).getOrThrow()
            val forbRow = awaitTerminalStatus(dao, forbId)
            assertEquals(DownloadStatus.FAILED.name, forbRow.status)
            assertTrue(forbRow.errorMessage.orEmpty().contains("403"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun resumesPartialDownloadViaHttpRange206() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dao = FakeAppDao()
        val engine = VideoDownloadEngine(
            context = context,
            dao = dao,
            onLibraryRefreshNeeded = {},
            allowLoopbackForTesting = true
        )

        val payload = byteArrayOf(0x00, 0x00, 0x00, 0x18) + "ftypmp42".toByteArray() + ByteArray(4096) { (it % 97).toByte() }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        var sawRangeHeader = false

        try {
            server.createContext("/resume.mp4") { ex ->
                val range = ex.requestHeaders.getFirst("Range")
                if (range != null && range.startsWith("bytes=")) {
                    sawRangeHeader = true
                    val start = range.removePrefix("bytes=").substringBefore('-').toIntOrNull() ?: 0
                    val slice = payload.copyOfRange(start, payload.size)
                    ex.responseHeaders.add("Content-Type", "video/mp4")
                    ex.responseHeaders.add("Accept-Ranges", "bytes")
                    ex.responseHeaders.add("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                    ex.sendResponseHeaders(206, slice.size.toLong())
                    ex.responseBody.use { it.write(slice) }
                } else {
                    ex.responseHeaders.add("Content-Type", "video/mp4")
                    ex.responseHeaders.add("Accept-Ranges", "bytes")
                    ex.sendResponseHeaders(200, payload.size.toLong())
                    ex.responseBody.use { it.write(payload) }
                }
            }
            server.start()

            // Pre-seed a half-downloaded .part file and resume via engine.resume()
            val dlId = "dl_resume_test"
            val partDir = File(context.cacheDir, "waqas_downloads").apply { mkdirs() }
            File(partDir, "$dlId.part").writeBytes(payload.copyOfRange(0, 1024))
            dao.upsertDownload(
                DownloadEntity(
                    id = dlId,
                    sourceUrl = "http://127.0.0.1:$port/resume.mp4",
                    originalPageUrl = "http://127.0.0.1:$port/resume.mp4",
                    platform = DownloaderPlatform.TIKTOK.name,
                    fileName = "resumed_clip.mp4",
                    mimeType = "video/mp4",
                    formatLabel = "MP4",
                    qualityLabel = "Source Quality",
                    isAudioOnly = false,
                    saveLocation = DownloadSaveLocation.MOVIES.name,
                    totalBytes = payload.size.toLong(),
                    downloadedBytes = 1024L,
                    supportsRangeResume = true,
                    status = DownloadStatus.PAUSED.name
                )
            )
            engine.resume(dlId)
            val result = awaitTerminalStatus(dao, dlId)
            assertEquals(DownloadStatus.COMPLETED.name, result.status)
            assertTrue("Expected server to receive Range header", sawRangeHeader)
            val savedFile = File(result.savedAbsolutePath)
            assertArrayEquals(payload, savedFile.readBytes())
        } finally {
            server.stop(0)
        }
    }
}
