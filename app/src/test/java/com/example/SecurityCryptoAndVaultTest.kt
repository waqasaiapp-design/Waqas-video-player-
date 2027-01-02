package com.example

import android.app.AppOpsManager
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import com.example.security.AppLockManager
import com.example.security.SecurityCrypto
import com.example.security.SecurityPreferences
import com.example.security.SecuritySettingsState
import com.example.security.VaultMediaType
import com.example.security.VaultRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SecurityCryptoAndVaultTest {

    private fun testAesKey(): SecretKey {
        val gen = KeyGenerator.getInstance("AES")
        gen.init(256, SecureRandom())
        return gen.generateKey()
    }

    @Test
    fun pinHashing_verifiesCorrectAndRejectsWrongAndSupportsLegacyIterations() {
        val modern = SecurityCrypto.hashSecret("246810", SecurityCrypto.PIN_PBKDF2_ITERATIONS)
        assertTrue(SecurityCrypto.verifySecret("246810", modern.saltBase64, modern.hashBase64, modern.iterations))
        assertFalse(SecurityCrypto.verifySecret("246811", modern.saltBase64, modern.hashBase64, modern.iterations))
        assertFalse(SecurityCrypto.verifySecret("", modern.saltBase64, modern.hashBase64, modern.iterations))

        val legacy = SecurityCrypto.hashSecret("1234", SecurityCrypto.LEGACY_PIN_PBKDF2_ITERATIONS)
        assertTrue(SecurityCrypto.verifySecret("1234", legacy.saltBase64, legacy.hashBase64, legacy.iterations))
        assertFalse(SecurityCrypto.verifySecret("9999", legacy.saltBase64, legacy.hashBase64, legacy.iterations))
    }

    @Test
    fun recoveryCode_generatesAndNormalizesProperly() {
        val code = SecurityCrypto.generateRecoveryCode()
        assertEquals(14, code.length) // XXXX-XXXX-XXXX
        assertEquals('-', code[4])
        assertEquals('-', code[9])
        val normalized = SecurityCrypto.normalizeRecoveryCode("  ${code.lowercase()}  ")
        assertEquals(12, normalized.length)
        assertTrue(normalized.all { it in 'A'..'Z' || it in '0'..'9' })
    }

    @Test
    fun chunkedAesGcm_roundTripsMultiChunkLargeStreamAndDetectsTampering() {
        val key = testAesKey()
        // 650 KB across 3 chunks (256 KB + 256 KB + 138 KB)
        val original = ByteArray(650 * 1024).also { SecureRandom().nextBytes(it) }
        val encOut = ByteArrayOutputStream()
        val encSummary = SecurityCrypto.encryptStream(
            input = ByteArrayInputStream(original),
            output = encOut,
            key = key,
            expectedTotalBytes = original.size.toLong()
        )
        assertEquals(original.size.toLong(), encSummary.plaintextBytes)
        assertEquals(3, encSummary.chunkCount)
        val encryptedBytes = encOut.toByteArray()
        assertFalse(original.contentEquals(encryptedBytes))

        val decOut = ByteArrayOutputStream()
        val decSummary = SecurityCrypto.decryptStream(ByteArrayInputStream(encryptedBytes), decOut, key)
        assertEquals(encSummary.sha256Hex, decSummary.sha256Hex)
        assertArrayEquals(original, decOut.toByteArray())

        // Flip 1 byte inside ciphertext -> GCM must reject!
        val tampered = encryptedBytes.copyOf()
        tampered[tampered.size / 2] = (tampered[tampered.size / 2].toInt() xor 0xFF).toByte()
        try {
            SecurityCrypto.decryptStream(ByteArrayInputStream(tampered), ByteArrayOutputStream(), key)
            fail("Expected tampered encrypted stream to fail GCM authentication")
        } catch (_: Throwable) {
            // Expected
        }

        // Truncate before end marker -> must reject!
        val truncated = encryptedBytes.copyOfRange(0, encryptedBytes.size - 16)
        try {
            SecurityCrypto.decryptStream(ByteArrayInputStream(truncated), ByteArrayOutputStream(), key)
            fail("Expected truncated encrypted stream to fail integrity check")
        } catch (_: IOException) {
            // Expected
        }
    }

    @Test
    fun vaultRepository_encryptsPhotoAndVideoAndCleansSandbox() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempRoot = File(context.cacheDir, "vault_unit_test_${System.nanoTime()}").apply { mkdirs() }
        val key = testAesKey()
        val repo = VaultRepository(context, vaultRootOverride = tempRoot, keyProvider = { key })
        try {
            val photoPayload = "FAKE_JPEG_HEADER_SECRET_PHOTO_BYTES_1234567890".toByteArray()
            val photoEntry = repo.encryptBytesForTest(
                id = "photo-1",
                bytes = photoPayload,
                type = VaultMediaType.PHOTO,
                name = "secret.jpg",
                mimeType = "image/jpeg",
                extension = "jpg"
            )
            // Confirm file on disk does NOT contain plaintext
            val rawEncPhoto = File(File(tempRoot, "photos"), photoEntry.encryptedFileName).readBytes()
            assertFalse(String(rawEncPhoto, Charsets.ISO_8859_1).contains("SECRET_PHOTO_BYTES"))

            val decryptedPhoto = repo.decryptPhotoBytes(photoEntry).getOrThrow()
            assertArrayEquals(photoPayload, decryptedPhoto)

            // Video sandbox playback + cleanup
            val videoPayload = ByteArray(300 * 1024).also { SecureRandom().nextBytes(it) }
            val videoEntry = repo.encryptBytesForTest(
                id = "video-1",
                bytes = videoPayload,
                type = VaultMediaType.VIDEO,
                name = "private_clip.mp4",
                mimeType = "video/mp4",
                extension = "mp4"
            )
            val playbackFile = repo.prepareVideoPlaybackFile(videoEntry).getOrThrow()
            assertTrue(playbackFile.exists())
            assertArrayEquals(videoPayload, playbackFile.readBytes())

            repo.clearPlaybackTempFiles()
            assertFalse(playbackFile.exists())

            // Delete removes encrypted file & index entry
            repo.deleteEntry(photoEntry).getOrThrow()
            assertFalse(File(File(tempRoot, "photos"), photoEntry.encryptedFileName).exists())
            assertEquals(1, repo.entries.value.size)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun securityPreferences_lockoutCooldownAndRelockTimeouts() {
        assertEquals(0L, SecurityPreferences.computeLockoutCooldownMs(0))
        assertEquals(0L, SecurityPreferences.computeLockoutCooldownMs(4))
        assertEquals(30_000L, SecurityPreferences.computeLockoutCooldownMs(5))
        assertEquals(60_000L, SecurityPreferences.computeLockoutCooldownMs(8))
        assertEquals(120_000L, SecurityPreferences.computeLockoutCooldownMs(12))

        val base = 1_000_000L
        assertTrue(SecurityPreferences.shouldRelock(base, base + 100L, 0))
        assertFalse(SecurityPreferences.shouldRelock(base, base + 10_000L, 30))
        assertTrue(SecurityPreferences.shouldRelock(base, base + 30_000L, 30))
        assertFalse(SecurityPreferences.shouldRelock(base, base + 59_000L, 60))
        assertTrue(SecurityPreferences.shouldRelock(base, base + 60_000L, 60))
        assertTrue(SecurityPreferences.shouldRelock(base, base + 300_000L, 300))
    }

    @Test
    fun appLockManager_preventsLoopsAndRespectsTimeouts() {
        AppLockManager.clearTemporaryUnlocks()
        val own = "com.aistudio.waqasplayer.wqsvdp"
        val launcher = "com.android.launcher3"
        val locked = setOf("com.whatsapp", "com.android.settings")

        // Never lock self, systemui, launcher, or unlocked apps
        assertFalse(AppLockManager.shouldLockForegroundPackage(own, own, launcher, locked, 30, 10_000L))
        assertFalse(AppLockManager.shouldLockForegroundPackage("com.android.systemui", own, launcher, locked, 30, 10_000L))
        assertFalse(AppLockManager.shouldLockForegroundPackage(launcher, own, launcher, locked, 30, 10_000L))
        assertFalse(AppLockManager.shouldLockForegroundPackage("com.example.unlocked", own, launcher, locked, 30, 10_000L))

        // Locked app triggers lock
        assertTrue(AppLockManager.shouldLockForegroundPackage("com.whatsapp", own, launcher, locked, 30, 10_000L))

        // Once unlocked, stays unlocked while active / inside timeout window
        AppLockManager.markAppUnlocked("com.whatsapp", nowMs = 10_000L)
        AppLockManager.updateLastObservedForeground("com.whatsapp", own, 30)
        assertFalse(AppLockManager.shouldLockForegroundPackage("com.whatsapp", own, launcher, locked, 30, 20_000L))

        // After leaving and exceeding timeout, relocks
        AppLockManager.updateLastObservedForeground(launcher, own, 30)
        assertTrue(AppLockManager.shouldLockForegroundPackage("com.whatsapp", own, launcher, locked, 30, 45_000L))

        // Settings grace period prevents trapping user while granting permissions
        AppLockManager.grantSettingsGracePeriod(durationMs = 20_000L)
        assertFalse(
            AppLockManager.shouldLockForegroundPackage(
                "com.android.settings",
                own,
                launcher,
                locked,
                30,
                System.currentTimeMillis() + 5_000L
            )
        )
    }

    @Test
    fun vaultRepository_resolvesCanonicalMediaStoreUrisAndRejectsUnresolvablePickerUris() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempRoot = File(context.cacheDir, "vault_uri_test_${System.nanoTime()}").apply { mkdirs() }
        val key = testAesKey()
        val repo = VaultRepository(context, vaultRootOverride = tempRoot, keyProvider = { key })
        try {
            val canonicalPhoto = Uri.parse("content://media/external/images/media/42")
            assertEquals(canonicalPhoto, repo.resolveDeletableMediaStoreUri(canonicalPhoto, VaultMediaType.PHOTO))

            val canonicalVideo = Uri.parse("content://media/external_primary/video/media/99")
            assertEquals(canonicalVideo, repo.resolveDeletableMediaStoreUri(canonicalVideo, VaultMediaType.VIDEO))

            val fileUri = Uri.parse("file:///sdcard/DCIM/test.jpg")
            assertNull(repo.resolveDeletableMediaStoreUri(fileUri, VaultMediaType.PHOTO))

            val pickerUri = Uri.parse("content://media/picker/0/com.android.providers.media.photopicker/media/1234")
            // Without a MediaStore row backing it in test, resolver must return null rather than crashing createDeleteRequest
            assertNull(repo.resolveDeletableMediaStoreUri(pickerUri, VaultMediaType.PHOTO, "missing.jpg", 0L))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun vaultRepository_detectsDuplicatesRejectsCorruptPhotoAndSupportsExportCopy() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempRoot = File(context.cacheDir, "vault_import_test_${System.nanoTime()}").apply { mkdirs() }
        val key = testAesKey()
        val repo = VaultRepository(context, vaultRootOverride = tempRoot, keyProvider = { key })
        try {
            // Create a valid 2x2 PNG file
            val bmp = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            val validPngFile = File(tempRoot, "valid.png")
            validPngFile.outputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            val validUri = Uri.fromFile(validPngFile)

            // 1. First import succeeds and marks file:// as unresolved for auto-delete (never silent crash)
            val first = repo.importMediaUris(listOf(validUri), VaultMediaType.PHOTO)
            assertEquals(1, first.imported.size)
            assertEquals(0, first.failedNames.size)
            assertEquals(0, first.skippedDuplicates.size)
            assertEquals(1, first.unresolvedOriginals.size)
            assertTrue(first.originalUrisReadyToDelete.isEmpty())

            // 2. Importing exact same photo again is detected as duplicate
            val duplicate = repo.importMediaUris(listOf(validUri), VaultMediaType.PHOTO)
            assertEquals(0, duplicate.imported.size)
            assertEquals(1, duplicate.skippedDuplicates.size)
            assertEquals(1, repo.entries.value.size)

            // 3. Corrupted non-image bytes must fail verification and leave original untouched
            val corruptFile = File(tempRoot, "corrupt.jpg").apply { writeBytes("NOT_A_REAL_IMAGE".toByteArray()) }
            val corruptRes = repo.importMediaUris(listOf(Uri.fromFile(corruptFile)), VaultMediaType.PHOTO)
            assertEquals(0, corruptRes.imported.size)
            assertEquals(1, corruptRes.failedNames.size)
            assertTrue(corruptFile.exists())

            // 4. Export copy keeps encrypted entry in vault (removeFromVaultAfterRestore = false)
            val entry = first.imported.first()
            val exportResult = repo.restoreToGallery(entry, removeFromVaultAfterRestore = false)
            assertTrue(exportResult.isSuccess)
            assertEquals(1, repo.entries.value.size)
            assertNotNull(repo.decryptPhotoBytes(entry).getOrNull())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun appLockManager_enforcesAllPrerequisitesAndDiagnosesRestrictedSettings() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val completeSettings = SecuritySettingsState(
            hasPin = true,
            appLockServiceEnabled = true,
            lockedAppPackages = setOf("com.whatsapp")
        )

        // True ONLY when every prerequisite + running service is verified
        assertTrue(
            AppLockManager.isEnforcementActive(
                settings = completeSettings,
                hasUsageAccess = true,
                hasOverlayPermission = true,
                serviceRunning = true
            )
        )
        // Missing ANY single item must return false (never claim fake protection!)
        assertFalse(AppLockManager.isEnforcementActive(completeSettings.copy(hasPin = false), true, true, true))
        assertFalse(AppLockManager.isEnforcementActive(completeSettings.copy(appLockServiceEnabled = false), true, true, true))
        assertFalse(AppLockManager.isEnforcementActive(completeSettings.copy(lockedAppPackages = emptySet()), true, true, true))
        assertFalse(AppLockManager.isEnforcementActive(completeSettings, false, true, true))
        assertFalse(AppLockManager.isEnforcementActive(completeSettings, true, false, true))
        assertFalse(AppLockManager.isEnforcementActive(completeSettings, true, true, false))

        // Explicitly simulate Usage Access denied on Android 16 (API 36) for a non-Play sideloaded install
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        Shadows.shadowOf(appOps).setMode(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            context.packageName,
            AppOpsManager.MODE_IGNORED
        )

        val diag = AppLockManager.inspectUsageAccess(context, sdkIntOverride = 36)
        assertFalse(diag.hasUsageAccess)
        assertTrue(diag.isSideloaded)
        assertTrue(diag.requiresRestrictedSettingsGuide)
        assertTrue(diag.summaryMessage.contains("Allow restricted settings", ignoreCase = true))
    }

    @Test
    fun vaultRepository_tracksGalleryPresenceAndRejectsTrashedOrMissingEntries() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempRoot = File(context.cacheDir, "vault_gallery_presence_${System.nanoTime()}").apply { mkdirs() }
        val key = testAesKey()
        val repo = VaultRepository(context, vaultRootOverride = tempRoot, keyProvider = { key })
        try {
            val videoBytes = ByteArray(16 * 1024).also { SecureRandom().nextBytes(it) }
            val missingEntry = repo.encryptBytesForTest(
                id = "vid-missing",
                bytes = videoBytes,
                type = VaultMediaType.VIDEO,
                name = "missing.mp4",
                mimeType = "video/mp4",
                extension = "mp4"
            ).copy(originalUriString = "content://media/external/video/media/999999")

            val fileEntry = repo.encryptBytesForTest(
                id = "vid-file",
                bytes = videoBytes,
                type = VaultMediaType.VIDEO,
                name = "local_only.mp4",
                mimeType = "video/mp4",
                extension = "mp4"
            ).copy(originalUriString = "file:///sdcard/Movies/local_only.mp4")

            val pickerUri = Uri.parse("content://media/picker/0/com.android.providers.media.photopicker/media/55")
            assertFalse(repo.isCanonicalMediaStoreUri(pickerUri))
            assertFalse(repo.mediaStoreUriExists(pickerUri))
            assertFalse(repo.mediaStoreUriExists(Uri.parse("file:///sdcard/Movies/local_only.mp4")))
            assertTrue(repo.isCanonicalMediaStoreUri(Uri.parse("content://media/external/video/media/42")))
            assertFalse(repo.isCanonicalMediaStoreUri(Uri.parse("content://media/external/downloads/42")))

            val remaining = repo.findOriginalsStillInGallery(listOf(missingEntry, fileEntry))
            assertTrue(remaining.isEmpty())
            assertFalse(repo.originalExistsInGallery(missingEntry))
            assertFalse(repo.originalExistsInGallery(fileEntry))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun vaultRepository_restoresVideoToGalleryAndRemovesFromVaultWhenVerified() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempRoot = File(context.cacheDir, "vault_restore_test_${System.nanoTime()}").apply { mkdirs() }
        val key = testAesKey()
        val repo = VaultRepository(context, vaultRootOverride = tempRoot, keyProvider = { key })
        try {
            val payload = ByteArray(128 * 1024).also { SecureRandom().nextBytes(it) }
            val entry = repo.encryptBytesForTest(
                id = "vid-restore",
                bytes = payload,
                type = VaultMediaType.VIDEO,
                name = "clip_to_unlock.mp4",
                mimeType = "video/mp4",
                extension = "mp4"
            )
            assertEquals(1, repo.entries.value.size)

            val encFile = File(File(tempRoot, "videos"), entry.encryptedFileName)
            assertTrue(encFile.exists())

            val result = repo.restoreToGallery(entry, removeFromVaultAfterRestore = true)
            assertTrue("Expected restoreToGallery to succeed: ${result.exceptionOrNull()}", result.isSuccess)
            assertTrue(repo.entries.value.isEmpty())
            assertFalse(encFile.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun vaultRepository_resolveBestCanonicalUriAndScanPaths_handleRestrictedOrMissingRows() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempRoot = File(context.cacheDir, "vault_canonical_fallback_${System.nanoTime()}").apply { mkdirs() }
        val key = testAesKey()
        val repo = VaultRepository(context, vaultRootOverride = tempRoot, keyProvider = { key })
        try {
            val payload = ByteArray(8 * 1024).also { SecureRandom().nextBytes(it) }
            val canonicalUriStr = "content://media/external/video/media/777123"
            val entry = repo.encryptBytesForTest(
                id = "vid-canonical-unqueryable",
                bytes = payload,
                type = VaultMediaType.VIDEO,
                name = "gallery_clip.mp4",
                mimeType = "video/mp4",
                extension = "mp4"
            ).copy(originalUriString = canonicalUriStr)

            // Even when MediaStore query() returns 0 rows (e.g. Scoped Storage / OEM restriction),
            // resolveBestCanonicalUri must preserve the canonical URI so createDeleteRequest can still run.
            assertEquals(Uri.parse(canonicalUriStr), repo.resolveBestCanonicalUri(entry))
            assertNull(repo.resolveExistingGalleryUri(entry))

            // queryDataPathsForScan must safely skip missing/non-existent URIs without throwing.
            val paths = repo.queryDataPathsForScan(
                listOf(Uri.parse(canonicalUriStr), Uri.parse("file:///nonexistent/test.mp4"))
            )
            assertTrue(paths.isEmpty())

            // Non-canonical picker URI with no MediaStore backing returns null rather than crashing.
            val pickerOnly = entry.copy(
                originalUriString = "content://media/picker/0/com.android.providers.media.photopicker/media/98765"
            )
            assertNull(repo.resolveBestCanonicalUri(pickerOnly))
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
