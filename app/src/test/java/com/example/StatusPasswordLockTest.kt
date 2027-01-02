package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.downloader.DownloaderTab
import com.example.downloader.DownloaderViewModel
import com.example.downloader.MediaDownloadEngine
import com.example.security.OwnerAuthManager
import com.example.security.OwnerVerifyResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Verifies permanent owner password protection strictly for Media Downloader > Status.
 * Covers locked-by-default entry, wrong/case-sensitive rejection & lockout, unlock on valid
 * credential, auto-lock on tab switch / background / screen-off / session timeout, separate
 * state file isolation from Camera, and absence of plaintext/reset APIs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StatusPasswordLockTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun testAesKey(): SecretKey {
        val gen = KeyGenerator.getInstance("AES")
        gen.init(256)
        return gen.generateKey()
    }

    private fun configuredOwnerCredential(): String {
        return charArrayOf(
            'W', 'a', 'q', 'a', 's', '@', '0', '9', '7', '2', '4', '5'
        ).concatToString()
    }

    private fun buildDownloaderViewModel(
        stateFile: File,
        key: SecretKey = testAesKey(),
        clockMs: () -> Long = { System.currentTimeMillis() }
    ): DownloaderViewModel {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getInstance(app)
        val engine = MediaDownloadEngine(app, db.appDao())
        val auth = OwnerAuthManager(
            stateFile = stateFile,
            secretKeyProvider = { key },
            clockMs = clockMs
        )
        return DownloaderViewModel(
            engine = engine,
            statusAuthManager = auth,
            clockMs = clockMs
        )
    }

    @Test
    fun test01_statusStartsLockedWithoutPassword() {
        val vm = buildDownloaderViewModel(File(tempFolder.root, "status_start.bin"))
        assertEquals(DownloaderTab.HOME, vm.uiState.value.activeTab)
        assertFalse(vm.uiState.value.isStatusUnlocked)

        vm.selectTab(DownloaderTab.STATUS)
        assertEquals(DownloaderTab.STATUS, vm.uiState.value.activeTab)
        assertFalse("Status must remain locked before password entry", vm.uiState.value.isStatusUnlocked)
    }

    @Test
    fun test02_wrongAndLowercasePasswordsRejectedWithLockoutCooldown() {
        var now = 2_000_000L
        val vm = buildDownloaderViewModel(
            stateFile = File(tempFolder.root, "status_wrong.bin"),
            clockMs = { now }
        )

        vm.selectTab(DownloaderTab.STATUS)
        runBlocking {
            val r1 = vm.verifyStatusPassword("wrong-pass")
            assertTrue(r1 is OwnerVerifyResult.InvalidPassword)
            assertFalse(vm.uiState.value.isStatusUnlocked)

            // Must be strictly case-sensitive
            val r2 = vm.verifyStatusPassword("waqas@097245")
            assertTrue(r2 is OwnerVerifyResult.InvalidPassword)
            assertFalse(vm.uiState.value.isStatusUnlocked)

            // Third failed attempt triggers 5-second lockout
            val r3 = vm.verifyStatusPassword("Waqas@09724")
            assertTrue(r3 is OwnerVerifyResult.InvalidPassword)
            assertEquals(5, (r3 as OwnerVerifyResult.InvalidPassword).lockoutSeconds)
            assertFalse(vm.uiState.value.isStatusUnlocked)

            // Even the exact correct password must be blocked during lockout cooldown
            val blocked = vm.verifyStatusPassword(configuredOwnerCredential())
            assertTrue(blocked is OwnerVerifyResult.LockedOut)
            assertFalse(vm.uiState.value.isStatusUnlocked)

            now += 6_000L
            val ok = vm.verifyStatusPassword(configuredOwnerCredential())
            assertTrue(ok is OwnerVerifyResult.Success)
            assertTrue(vm.uiState.value.isStatusUnlocked)
        }
    }

    @Test
    fun test03_correctPasswordUnlocksAndTabLeaveAutoLocks() {
        val vm = buildDownloaderViewModel(File(tempFolder.root, "status_tabs.bin"))

        vm.selectTab(DownloaderTab.STATUS)
        assertFalse(vm.uiState.value.isStatusUnlocked)

        runBlocking {
            val res = vm.verifyStatusPassword(configuredOwnerCredential())
            assertTrue(res is OwnerVerifyResult.Success)
        }
        assertTrue(vm.uiState.value.isStatusUnlocked)

        // Leaving Status to Queue/Downloads auto-locks immediately
        vm.selectTab(DownloaderTab.DOWNLOADS)
        assertEquals(DownloaderTab.DOWNLOADS, vm.uiState.value.activeTab)
        assertFalse("Leaving Status must auto-lock", vm.uiState.value.isStatusUnlocked)

        // Reopening Status must require authentication again
        vm.selectTab(DownloaderTab.STATUS)
        assertEquals(DownloaderTab.STATUS, vm.uiState.value.activeTab)
        assertFalse("Reopening Status must require password again", vm.uiState.value.isStatusUnlocked)

        // Unlock again and test leaving via Browser and Home
        runBlocking {
            assertTrue(vm.verifyStatusPassword(configuredOwnerCredential()) is OwnerVerifyResult.Success)
        }
        assertTrue(vm.uiState.value.isStatusUnlocked)
        vm.openUrlInBrowser("https://example.com/")
        assertEquals(DownloaderTab.BROWSER, vm.uiState.value.activeTab)
        assertFalse("openUrlInBrowser must auto-lock Status", vm.uiState.value.isStatusUnlocked)

        vm.selectTab(DownloaderTab.STATUS)
        runBlocking {
            assertTrue(vm.verifyStatusPassword(configuredOwnerCredential()) is OwnerVerifyResult.Success)
        }
        assertTrue(vm.uiState.value.isStatusUnlocked)
        vm.handleIncomingSharedLink("https://example.com/video")
        assertEquals(DownloaderTab.HOME, vm.uiState.value.activeTab)
        assertFalse("Incoming shared link leaving Status must auto-lock", vm.uiState.value.isStatusUnlocked)
    }

    @Test
    fun test04_lockStatusAccessAndSessionExpiryRelock() {
        var now = 5_000_000L
        val vm = buildDownloaderViewModel(
            stateFile = File(tempFolder.root, "status_expiry.bin"),
            clockMs = { now }
        )

        vm.selectTab(DownloaderTab.STATUS)
        runBlocking {
            assertTrue(vm.verifyStatusPassword(configuredOwnerCredential()) is OwnerVerifyResult.Success)
        }
        assertTrue(vm.uiState.value.isStatusUnlocked)

        // Before session timeout, remains unlocked
        now += DownloaderViewModel.STATUS_SESSION_TIMEOUT_MS - 1_000L
        vm.checkStatusSessionExpiry(now)
        assertTrue(vm.uiState.value.isStatusUnlocked)

        // At session timeout, auto-locks immediately
        now += 1_000L
        vm.checkStatusSessionExpiry(now)
        assertFalse("Expired security session must auto-lock Status", vm.uiState.value.isStatusUnlocked)

        // Explicit lockStatusAccess (used by onStop, ACTION_SCREEN_OFF, leaving Downloader) locks immediately
        runBlocking {
            assertTrue(vm.verifyStatusPassword(configuredOwnerCredential()) is OwnerVerifyResult.Success)
        }
        assertTrue(vm.uiState.value.isStatusUnlocked)
        vm.lockStatusAccess()
        assertFalse("lockStatusAccess must immediately lock Status", vm.uiState.value.isStatusUnlocked)
    }

    @Test
    fun test05_stateFileIsolatedFromCameraAndNoPlaintextOrResetApi() {
        val statusFile = File(tempFolder.root, DownloaderViewModel.STATUS_STATE_FILE_NAME)
        val cameraFile = File(tempFolder.root, OwnerAuthManager.STATE_FILE_NAME)
        assertNotEquals(
            "Status auth state must not overwrite Camera auth state file",
            cameraFile.name,
            statusFile.name
        )

        val key = testAesKey()
        val auth = OwnerAuthManager(stateFile = statusFile, secretKeyProvider = { key })
        val (res, _) = auth.verifyPassword(configuredOwnerCredential())
        assertTrue(res is OwnerVerifyResult.Success)
        assertTrue(statusFile.exists())

        val rawText = statusFile.readBytes().toString(Charsets.UTF_8)
        assertFalse(
            "Plaintext credential must never appear inside sealed state file",
            rawText.contains(configuredOwnerCredential())
        )

        // Ensure neither DownloaderViewModel nor OwnerAuthManager expose password change/reset/remove methods
        val forbiddenNames = setOf("change", "reset", "remove", "disable", "clearpassword", "updatepassword")
        val vmMethods = DownloaderViewModel::class.java.declaredMethods.map { it.name.lowercase() }
        val authMethods = OwnerAuthManager::class.java.declaredMethods.map { it.name.lowercase() }
        assertTrue(
            "DownloaderViewModel must not expose password change/reset/remove APIs",
            vmMethods.none { m -> m.contains("password") && forbiddenNames.any { m.contains(it) } }
        )
        assertTrue(
            "OwnerAuthManager must not expose password change/reset/remove APIs",
            authMethods.none { m -> forbiddenNames.any { m.contains(it) } }
        )
    }

    @Test
    fun test06_missingAuthManagerFailsClosed() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = DownloaderViewModel(
            engine = MediaDownloadEngine(app, AppDatabase.getInstance(app).appDao()),
            statusAuthManager = null
        )
        vm.selectTab(DownloaderTab.STATUS)
        runBlocking {
            val res = vm.verifyStatusPassword(configuredOwnerCredential())
            assertTrue(res is OwnerVerifyResult.InvalidPassword)
            assertFalse("Missing auth manager must fail closed", vm.uiState.value.isStatusUnlocked)
        }
    }
}
