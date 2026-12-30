package com.example

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import com.example.camera.CameraLensOption
import com.example.camera.CameraRecordingService
import com.example.camera.CameraViewModel
import com.example.camera.RecordingSaveLocation
import com.example.camera.VideoFpsOption
import com.example.camera.VideoQualityLevel
import com.example.camera.VideoResolutionOption
import com.example.data.db.AppDatabase
import com.example.security.LockCenterViewModel
import com.example.security.OwnerAuthManager
import com.example.security.OwnerVerifyResult
import com.example.security.SecurityPreferences
import com.example.security.VaultRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Verifies that fixed owner password protection applies STRICTLY and ONLY to the
 * Camera / Video Recording System, leaving the rest of WAQAS VIDEO PLAYER freely accessible.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OwnerAuthSecurityTest {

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

    private fun buildCameraViewModel(stateFile: File, key: SecretKey): CameraViewModel {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getInstance(app)
        return CameraViewModel(
            app = app,
            appDao = db.appDao(),
            onRecordingSavedToLibrary = {},
            ownerAuthManager = OwnerAuthManager(stateFile = stateFile, secretKeyProvider = { key })
        )
    }

    @Test
    fun test01_correctPasswordUnlocksCameraRecording() {
        val key = testAesKey()
        val vm = buildCameraViewModel(File(tempFolder.root, "cam_ok.bin"), key)

        vm.openCameraScreen()
        assertTrue(vm.uiState.value.isScreenOpen)
        assertFalse("Camera must start locked every time it is opened", vm.uiState.value.isUnlocked)

        runBlocking {
            val res = vm.verifyRecordingPassword(configuredOwnerCredential())
            assertTrue(res is OwnerVerifyResult.Success)
        }
        assertTrue(vm.uiState.value.isUnlocked)
    }

    @Test
    fun test02_wrongPasswordRejectedAndDoesNotOpenRecordingInterface() {
        var now = 1_000_000L
        val key = testAesKey()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = AppDatabase.getInstance(app)
        val ownerAuth = OwnerAuthManager(
            stateFile = File(tempFolder.root, "cam_wrong.bin"),
            secretKeyProvider = { key },
            clockMs = { now }
        )
        val vm = CameraViewModel(app, db.appDao(), {}, ownerAuth)

        vm.openCameraScreen()
        runBlocking {
            val r1 = vm.verifyRecordingPassword("wrong")
            assertTrue(r1 is OwnerVerifyResult.InvalidPassword)
            assertFalse(vm.uiState.value.isUnlocked)

            val r2 = vm.verifyRecordingPassword("waqas@097245") // case sensitive
            assertTrue(r2 is OwnerVerifyResult.InvalidPassword)
            assertFalse(vm.uiState.value.isUnlocked)

            val r3 = vm.verifyRecordingPassword("123456")
            assertTrue(r3 is OwnerVerifyResult.InvalidPassword)
            assertEquals(5, (r3 as OwnerVerifyResult.InvalidPassword).lockoutSeconds)
            assertFalse(vm.uiState.value.isUnlocked)

            // Cooldown blocks even correct password until timer ends.
            val locked = vm.verifyRecordingPassword(configuredOwnerCredential())
            assertTrue(locked is OwnerVerifyResult.LockedOut)
            assertFalse(vm.uiState.value.isUnlocked)

            now += 6_000L
            val ok = vm.verifyRecordingPassword(configuredOwnerCredential())
            assertTrue(ok is OwnerVerifyResult.Success)
            assertTrue(vm.uiState.value.isUnlocked)
        }
    }

    @Test
    fun test03_recordingSettingsAndControlsBlockedWhileLocked() {
        val key = testAesKey()
        val vm = buildCameraViewModel(File(tempFolder.root, "cam_controls.bin"), key)
        vm.openCameraScreen()
        assertFalse(vm.uiState.value.isUnlocked)

        val before = vm.uiState.value
        vm.switchCamera()
        vm.toggleMic()
        vm.toggleTorch()
        vm.setZoom(3.0f)
        vm.setResolution(VideoResolutionOption.UHD_4K)
        vm.setFps(VideoFpsOption.FPS_60)
        vm.setQualityLevel(VideoQualityLevel.MAXIMUM)
        vm.setSaveLocation(RecordingSaveLocation.DOWNLOADS)
        vm.setShowRecordings(true)
        vm.startRecording()

        val after = vm.uiState.value
        assertEquals(CameraLensOption.BACK, after.lens)
        assertEquals(before.micEnabled, after.micEnabled)
        assertEquals(before.torchEnabled, after.torchEnabled)
        assertEquals(before.selectedResolution, after.selectedResolution)
        assertEquals(before.selectedFps, after.selectedFps)
        assertEquals(before.selectedQualityLevel, after.selectedQualityLevel)
        assertEquals(before.saveLocation, after.saveLocation)
        assertFalse(after.isShowingRecordings)
    }

    @Test
    fun test04_closingAndReopeningCameraAlwaysPromptsForPasswordAgain() {
        val key = testAesKey()
        val vm = buildCameraViewModel(File(tempFolder.root, "cam_reopen.bin"), key)

        vm.openCameraScreen()
        runBlocking {
            assertTrue(vm.verifyRecordingPassword(configuredOwnerCredential()) is OwnerVerifyResult.Success)
        }
        assertTrue(vm.uiState.value.isUnlocked)

        vm.closeCameraScreen()
        assertFalse(vm.uiState.value.isScreenOpen)
        assertFalse(vm.uiState.value.isUnlocked)

        vm.openCameraScreen()
        assertTrue(vm.uiState.value.isScreenOpen)
        assertFalse("Reopening Camera must require password again", vm.uiState.value.isUnlocked)
    }

    @Test
    fun test05_leavingAppOrScreenOffRelocksCameraWithoutStoppingActiveRecording() {
        val key = testAesKey()
        val vm = buildCameraViewModel(File(tempFolder.root, "cam_bg.bin"), key)

        vm.openCameraScreen()
        runBlocking {
            assertTrue(vm.verifyRecordingPassword(configuredOwnerCredential()) is OwnerVerifyResult.Success)
        }
        assertTrue(vm.uiState.value.isUnlocked)

        var stopCalled = false
        CameraRecordingService.onStopRequested = { stopCalled = true }
        try {
            vm.lockCameraAccess()
            assertFalse("Background/screen-off must relock Camera UI access", vm.uiState.value.isUnlocked)
            assertFalse("Active authorized CameraRecordingService must NOT be interrupted", stopCalled)
        } finally {
            CameraRecordingService.onStopRequested = null
        }
    }

    @Test
    fun test06_restOfAppIsNotLockedByCameraPassword() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val lockVm = LockCenterViewModel(app, SecurityPreferences(app), VaultRepository(app))
        // Default whole-app lock state must be FALSE (Videos, Photos, Music, Downloader, Share open freely).
        assertFalse(
            "LockCenterViewModel must NOT force whole-app lock when only Camera is password-protected",
            lockVm.uiState.value.isAppSelfLocked
        )

        val launch = Intent(Intent.ACTION_VIEW, Uri.parse("content://media/external/video/media/7")).apply {
            type = "video/mp4"
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java, launch).create()
        val activity = controller.get()
        val flags = activity.window.attributes.flags
        // Normal playback / app screens are NOT forced into FLAG_SECURE when Camera & Lock Center are closed.
        assertEquals(0, flags and WindowManager.LayoutParams.FLAG_SECURE)
    }

    @Test
    fun test07_tamperedAuthStateStaysLockedAndPreservesFixedPassword() {
        val key = testAesKey()
        val stateFile = File(tempFolder.root, "cam_tamper.bin")
        var now = 2_000_000L
        val auth = OwnerAuthManager(
            stateFile = stateFile,
            secretKeyProvider = { key },
            clockMs = { now }
        )

        assertTrue(auth.verifyPassword(configuredOwnerCredential()).first is OwnerVerifyResult.Success)
        val raw = stateFile.readBytes()
        raw[raw.lastIndex] = (raw[raw.lastIndex].toInt() xor 0xFF).toByte()
        stateFile.writeBytes(raw)

        val loaded = auth.loadState()
        assertTrue(loaded.tamperDetected)
        assertTrue(loaded.lockoutUntilEpochMs > now)

        now += 31_000L
        val (ok, clean) = auth.verifyPassword(configuredOwnerCredential())
        assertTrue(ok is OwnerVerifyResult.Success)
        assertFalse(clean.tamperDetected)
    }

    @Test
    fun test08_failedAttemptsPersistAcrossRestart() {
        val key = testAesKey()
        val stateFile = File(tempFolder.root, "cam_persist.bin")
        val now = 500_000L

        val first = OwnerAuthManager(stateFile = stateFile, secretKeyProvider = { key }, clockMs = { now })
        first.verifyPassword("x1")
        first.verifyPassword("x2")
        first.verifyPassword("x3")

        val reopened = OwnerAuthManager(stateFile = stateFile, secretKeyProvider = { key }, clockMs = { now })
        val state = reopened.loadState()
        assertEquals(3, state.failedAttempts)
        assertTrue(state.lockoutUntilEpochMs > now)
    }
}
