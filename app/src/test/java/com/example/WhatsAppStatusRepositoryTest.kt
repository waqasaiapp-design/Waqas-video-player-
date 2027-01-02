package com.example

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.downloader.MediaKind
import com.example.downloader.WhatsAppSource
import com.example.downloader.WhatsAppStatusItem
import com.example.downloader.WhatsAppStatusRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WhatsAppStatusRepositoryTest {

    @Test
    fun statusFileFiltering_acceptsValidMediaAndRejectsHiddenOrTempFiles() {
        assertEquals(MediaKind.VIDEO, WhatsAppStatusRepository.inferStatusKind("abc123.mp4", null))
        assertEquals(MediaKind.VIDEO, WhatsAppStatusRepository.inferStatusKind("clip.3GP", null))
        assertEquals(MediaKind.VIDEO, WhatsAppStatusRepository.inferStatusKind("video_no_ext", "video/mp4"))
        assertEquals(MediaKind.PHOTO, WhatsAppStatusRepository.inferStatusKind("status_img.jpg", null))
        assertEquals(MediaKind.PHOTO, WhatsAppStatusRepository.inferStatusKind("status_img.WEBP", null))
        assertEquals(MediaKind.PHOTO, WhatsAppStatusRepository.inferStatusKind("photo_no_ext", "image/jpeg"))

        assertNull(WhatsAppStatusRepository.inferStatusKind(".nomedia", null))
        assertNull(WhatsAppStatusRepository.inferStatusKind("draft.mp4.tmp", null))
        assertNull(WhatsAppStatusRepository.inferStatusKind("partial.part", null))
        assertNull(WhatsAppStatusRepository.inferStatusKind("notes.txt", "text/plain"))
        assertNull(WhatsAppStatusRepository.inferStatusKind("   ", null))
        assertTrue(WhatsAppStatusRepository.isSupportedStatusFile("friend.png"))
        assertFalse(WhatsAppStatusRepository.isSupportedStatusFile(".nomedia"))
    }

    @Test
    fun statusNamingAndMimeHelpers_sanitizeNamesAndTargetExpectedFolders() {
        val waName = WhatsAppStatusRepository.buildSafeStatusFileName("a:b*c?.mp4", WhatsAppSource.WHATSAPP)
        assertEquals("WA_Status_a_b_c_.mp4", waName)

        val bizName = WhatsAppStatusRepository.buildSafeStatusFileName("clip.mp4", WhatsAppSource.BUSINESS)
        assertEquals("WA_Biz_Status_clip.mp4", bizName)

        assertEquals(
            "WA_Status_existing.mp4",
            WhatsAppStatusRepository.buildSafeStatusFileName("WA_Status_existing.mp4", WhatsAppSource.WHATSAPP)
        )

        assertEquals("video/mp4", WhatsAppStatusRepository.resolveMimeType("a.mp4", "", MediaKind.VIDEO))
        assertEquals("image/webp", WhatsAppStatusRepository.resolveMimeType("a.webp", null, MediaKind.PHOTO))

        val waUri = WhatsAppStatusRepository.buildInitialTreeUri(WhatsAppSource.WHATSAPP).toString()
        assertTrue(waUri.contains("com.whatsapp"))
        assertTrue(waUri.contains(".Statuses"))

        val bizUri = WhatsAppStatusRepository.buildInitialTreeUri(WhatsAppSource.BUSINESS).toString()
        assertTrue(bizUri.contains("com.whatsapp.w4b"))
        assertTrue(bizUri.contains(".Statuses"))

        assertEquals(
            WhatsAppStatusRepository.buildSavedKey("CLIP.MP4", 2048L),
            WhatsAppStatusRepository.buildSavedKey(" clip.mp4 ", 2048L)
        )
    }

    @Test
    fun saveStatusToGallery_copiesFileAndPersistsSavedMarker() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = WhatsAppStatusRepository(context)
        val sourceFile = File(context.cacheDir, "wa_test_status_${System.nanoTime()}.mp4")
        val payload = ByteArray(4096) { (it % 127).toByte() }
        sourceFile.writeBytes(payload)

        try {
            val item = WhatsAppStatusItem(
                id = "WHATSAPP:test_1",
                uri = Uri.fromFile(sourceFile),
                fileName = sourceFile.name,
                mimeType = "video/mp4",
                kind = MediaKind.VIDEO,
                sizeBytes = payload.size.toLong(),
                lastModifiedMs = System.currentTimeMillis(),
                source = WhatsAppSource.WHATSAPP
            )
            val result = repo.saveStatusToGallery(item)
            assertTrue("Expected saveStatusToGallery to succeed: ${result.exceptionOrNull()}", result.isSuccess)
            val saved = result.getOrNull()
            assertNotNull(saved)
            assertTrue(saved!!.displayPath.startsWith("Movies/WAQAS Status/"))
        } finally {
            sourceFile.delete()
        }
    }
}
