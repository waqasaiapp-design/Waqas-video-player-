package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.downloader.RecoveryMediaType
import com.example.downloader.WhatsAppRecoveryParser
import com.example.downloader.WhatsAppRecoveryRepository
import com.example.downloader.WhatsAppSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WhatsAppRecoveryTest {

    @Test
    fun parser_detectsDeletionNoticesAndIgnoresSystemSummaries() {
        assertTrue(WhatsAppRecoveryParser.isDeletionNoticeText("This message was deleted"))
        assertTrue(WhatsAppRecoveryParser.isDeletionNoticeText("You deleted this message"))
        assertTrue(WhatsAppRecoveryParser.isDeletionNoticeText("یہ پیغام حذف کر دیا گیا"))
        assertTrue(WhatsAppRecoveryParser.isDeletionNoticeText("यह संदेश हटाया गया"))
        assertFalse(WhatsAppRecoveryParser.isDeletionNoticeText("Assalam o Alaikum, kaise ho?"))

        assertTrue(WhatsAppRecoveryParser.isIgnoredNotificationText("3 new messages"))
        assertTrue(WhatsAppRecoveryParser.isIgnoredNotificationText("5 messages from 2 chats"))
        assertTrue(WhatsAppRecoveryParser.isIgnoredNotificationText("Checking for new messages"))
        assertTrue(WhatsAppRecoveryParser.isIgnoredNotificationText("Incoming voice call"))
        assertTrue(WhatsAppRecoveryParser.isIgnoredNotificationText("   "))
        assertFalse(WhatsAppRecoveryParser.isIgnoredNotificationText("Kal milte hain"))
    }

    @Test
    fun parser_infersVideoPhotoVoiceAndAudioTypesSafely() {
        assertEquals(
            RecoveryMediaType.VIDEO,
            WhatsAppRecoveryParser.inferRecoveryMediaType("VID-20270102-WA0001.mp4", null, "WhatsApp Video")
        )
        assertEquals(
            RecoveryMediaType.PHOTO,
            WhatsAppRecoveryParser.inferRecoveryMediaType("IMG-20270102-WA0002.jpg", null, "WhatsApp Images")
        )
        assertEquals(
            RecoveryMediaType.VOICE,
            WhatsAppRecoveryParser.inferRecoveryMediaType("PTT-20270102-WA0003.opus", null, "WhatsApp Voice Notes")
        )
        assertEquals(
            RecoveryMediaType.VOICE,
            WhatsAppRecoveryParser.inferRecoveryMediaType("note.ogg", "audio/ogg", "WhatsApp Voice Notes")
        )
        assertEquals(
            RecoveryMediaType.AUDIO,
            WhatsAppRecoveryParser.inferRecoveryMediaType("song.m4a", null, "WhatsApp Audio")
        )
        assertNull(WhatsAppRecoveryParser.inferRecoveryMediaType(".nomedia", null, "WhatsApp Video"))
        assertNull(WhatsAppRecoveryParser.inferRecoveryMediaType("partial.mp4.tmp", null, "WhatsApp Video"))
    }

    @Test
    fun repository_capturesMessageDeduplicatesMarksDeletedAndPersistsAcrossReload() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempRoot = File(context.cacheDir, "wa_recovery_msg_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val repo = WhatsAppRecoveryRepository(context, rootDirOverride = tempRoot)
            val t0 = 1_700_000_000_000L

            // First message saved
            assertTrue(
                repo.recordIncomingNotification(
                    sourcePackage = WhatsAppSource.WHATSAPP.packageName,
                    sender = "Ali",
                    conversationTitle = "",
                    text = "Secret code is 5588",
                    timestampMs = t0
                )
            )
            // Duplicate within 60s ignored
            assertFalse(
                repo.recordIncomingNotification(
                    sourcePackage = WhatsAppSource.WHATSAPP.packageName,
                    sender = "Ali",
                    conversationTitle = "",
                    text = "Secret code is 5588",
                    timestampMs = t0 + 10_000L
                )
            )
            // Summary notification ignored
            assertFalse(
                repo.recordIncomingNotification(
                    sourcePackage = WhatsAppSource.WHATSAPP.packageName,
                    sender = "WhatsApp",
                    conversationTitle = "",
                    text = "2 new messages",
                    timestampMs = t0 + 15_000L
                )
            )
            // Deletion notice marks the original message as deleted WITHOUT losing text!
            assertTrue(
                repo.recordIncomingNotification(
                    sourcePackage = WhatsAppSource.WHATSAPP.packageName,
                    sender = "Ali",
                    conversationTitle = "",
                    text = "This message was deleted",
                    timestampMs = t0 + 20_000L
                )
            )

            // Reload fresh repository instance pointing at same disk folder
            val reloaded = WhatsAppRecoveryRepository(context, rootDirOverride = tempRoot)
            val saved = reloaded.messages.value
            assertEquals(1, saved.size)
            assertEquals("Secret code is 5588", saved.first().text)
            assertTrue(saved.first().isDeleted)
            assertEquals(t0 + 20_000L, saved.first().deletedAtMs)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun repository_mirrorsVideoPhotoAndVoiceNotesAndDetectsDeletionWhenSourceDisappears() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempRoot = File(context.cacheDir, "wa_recovery_media_test_${System.nanoTime()}").apply { mkdirs() }
        val mockWaMedia = File(tempRoot, "mock_wa_media").apply { mkdirs() }
        val videoDir = File(mockWaMedia, "WhatsApp Video").apply { mkdirs() }
        val imageDir = File(mockWaMedia, "WhatsApp Images").apply { mkdirs() }
        val voiceDateDir = File(mockWaMedia, "WhatsApp Voice Notes/202701").apply { mkdirs() }
        val backupRoot = File(tempRoot, "backup").apply { mkdirs() }

        try {
            val videoFile = File(videoDir, "VID-1.mp4").apply { writeBytes(ByteArray(2048) { 1 }) }
            val imageFile = File(imageDir, "IMG-1.jpg").apply { writeBytes(ByteArray(1024) { 2 }) }
            val voiceFile = File(voiceDateDir, "PTT-1.opus").apply { writeBytes(ByteArray(512) { 3 }) }
            // Ignored helper file
            File(videoDir, ".nomedia").writeText("")

            val repo = WhatsAppRecoveryRepository(context, rootDirOverride = backupRoot)
            val firstSync = repo.syncMediaBackup(
                legacyMediaRootsOverride = mapOf(WhatsAppSource.WHATSAPP to mockWaMedia)
            )
            assertEquals(3, firstSync.newlyBackedUp)
            assertEquals(0, firstSync.newlyMarkedDeleted)
            assertEquals(3, repo.recoveredMedia.value.size)

            // Sender deletes the video AND the voice message from WhatsApp folder
            assertTrue(videoFile.delete())
            assertTrue(voiceFile.delete())

            val secondSync = repo.syncMediaBackup(
                legacyMediaRootsOverride = mapOf(WhatsAppSource.WHATSAPP to mockWaMedia)
            )
            assertEquals(0, secondSync.newlyBackedUp)
            assertEquals(2, secondSync.newlyMarkedDeleted)

            val byType = repo.recoveredMedia.value.associateBy { it.mediaType }
            assertTrue(byType[RecoveryMediaType.VIDEO]!!.wasDeletedFromSource)
            assertTrue(byType[RecoveryMediaType.VOICE]!!.wasDeletedFromSource)
            assertFalse(byType[RecoveryMediaType.PHOTO]!!.wasDeletedFromSource)

            // Backed-up copies MUST still exist and contain the exact original bytes!
            assertTrue(repo.getBackupFile(byType[RecoveryMediaType.VIDEO]!!).exists())
            assertTrue(repo.getBackupFile(byType[RecoveryMediaType.VOICE]!!).exists())
            assertEquals(512L, repo.getBackupFile(byType[RecoveryMediaType.VOICE]!!).length())
            assertTrue(imageFile.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
