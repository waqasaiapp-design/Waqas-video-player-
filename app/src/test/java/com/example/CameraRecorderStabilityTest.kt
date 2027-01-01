package com.example

import android.app.Application
import android.content.Intent
import android.graphics.drawable.VectorDrawable
import android.util.Range
import androidx.camera.core.CameraState
import androidx.camera.video.Quality
import androidx.camera.video.VideoRecordEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.content.ContextCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.camera.CameraRecorderManager
import com.example.camera.CameraRecordingService
import com.example.camera.CameraUiState
import com.example.camera.CameraViewModel
import com.example.camera.RecordingState
import com.example.camera.VideoFpsOption
import com.example.camera.VideoQualityLevel
import com.example.camera.VideoResolutionOption
import com.example.data.db.AppDatabase
import com.example.security.BiometricCapabilityStatus
import com.example.security.OwnerAuthState
import com.example.security.OwnerVerifyResult
import com.example.ui.screens.CameraRecorderScreen
import com.example.ui.screens.lockcenter.OwnerLockScreen
import com.example.ui.theme.WaqasPlayerTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CameraRecorderStabilityTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        CameraRecordingService.onStopRequested = null
        CameraRecordingService.onServiceReady = null
        CameraRecordingService.onForegroundDenied = null
        CameraRecordingService.attachedManager = null
    }

    @After
    fun tearDown() {
        CameraRecordingService.onStopRequested = null
        CameraRecordingService.onServiceReady = null
        CameraRecordingService.onForegroundDenied = null
        CameraRecordingService.attachedManager = null
        db.close()
    }

    @Test
    fun `camera notification icon is a valid monochrome vector drawable`() {
        val drawable = ContextCompat.getDrawable(app, R.drawable.ic_notif_camera)
        assertNotNull("ic_notif_camera drawable must exist", drawable)
        assertTrue(
            "Notification smallIcon must be a VectorDrawable, not a layer-list/JPEG (got ${drawable?.javaClass?.simpleName})",
            drawable is VectorDrawable
        )
    }

    @Test
    fun `CameraRecordingService builds valid ongoing notification with stop action`() {
        val controller = Robolectric.buildService(CameraRecordingService::class.java).create()
        val service = controller.get()

        val activeNotif = service.buildNotification(
            isPaused = false,
            elapsedMs = 12_000L,
            resolutionLabel = "1080p"
        )
        assertEquals(R.drawable.ic_notif_camera, activeNotif.smallIcon.resId)
        assertEquals(1, activeNotif.actions?.size ?: 0)
        assertTrue(
            "Active recording notification must be ongoing",
            (activeNotif.flags and android.app.Notification.FLAG_ONGOING_EVENT) != 0
        )

        val pausedNotif = service.buildNotification(
            isPaused = true,
            elapsedMs = 25_000L,
            resolutionLabel = "720p"
        )
        assertEquals(R.drawable.ic_notif_camera, pausedNotif.smallIcon.resId)
        assertEquals(
            app.getString(R.string.camera_notif_paused),
            pausedNotif.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()
        )

        val savingNotif = service.buildNotification(
            isPaused = true,
            elapsedMs = 30_000L,
            resolutionLabel = "1080p",
            isFinalizing = true
        )
        assertEquals(
            app.getString(R.string.camera_notif_saving),
            savingNotif.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()
        )
        assertEquals(0, savingNotif.actions?.size ?: 0)

        controller.destroy()
    }

    @Test
    fun `CameraRecordingService denies start gracefully when camera permission missing`() {
        var deniedReason: String? = null
        var readyCalled = false
        CameraRecordingService.onForegroundDenied = { deniedReason = it }
        CameraRecordingService.onServiceReady = { _, _ -> readyCalled = true }

        val controller = Robolectric.buildService(CameraRecordingService::class.java).create()
        val startIntent = Intent(app, CameraRecordingService::class.java).apply {
            action = CameraRecordingService.ACTION_START
            putExtra(CameraRecordingService.EXTRA_WITH_AUDIO, true)
            putExtra(CameraRecordingService.EXTRA_RESOLUTION, "1080p")
        }
        controller.get().onStartCommand(startIntent, 0, 1)

        assertFalse("onServiceReady must not run without CAMERA permission", readyCalled)
        assertNotNull("onForegroundDenied should report clear permission reason", deniedReason)
        assertFalse(CameraRecordingService.isServiceRunning.value)

        controller.destroy()
    }

    @Test
    fun `CameraRecordingService stop action invokes callback cleanly`() {
        var stopCalled = false
        CameraRecordingService.onStopRequested = { stopCalled = true }

        val controller = Robolectric.buildService(CameraRecordingService::class.java).create()
        val stopIntent = Intent(app, CameraRecordingService::class.java).apply {
            action = CameraRecordingService.ACTION_STOP_RECORDING
        }
        controller.get().onStartCommand(stopIntent, 0, 1)

        assertTrue("ACTION_STOP_RECORDING must trigger onStopRequested", stopCalled)
        controller.destroy()
    }

    @Test
    fun `selectSafeFpsRange never forces unsupported hardware FPS ranges`() {
        val available = listOf(Range(15, 15), Range(15, 30), Range(30, 30))

        assertEquals(Range(30, 30), CameraRecorderManager.selectSafeFpsRange(available, 30))
        assertNull(
            "60fps must NOT be forced when hardware only advertises up to 30fps",
            CameraRecorderManager.selectSafeFpsRange(available, 60)
        )
        assertNull(
            "Empty hardware ranges must return null to use safe CameraX default",
            CameraRecorderManager.selectSafeFpsRange(emptyList(), 30)
        )
        assertEquals(
            Range(15, 30),
            CameraRecorderManager.selectSafeFpsRange(listOf(Range(10, 30), Range(15, 30)), 30)
        )
    }

    @Test
    fun `resolution resolution fallback handles empty and partial capabilities`() {
        val emptyFallback = CameraRecorderManager.resolveSupportedResolutions(emptyList())
        assertTrue(emptyFallback.contains(VideoResolutionOption.HD_720P))
        assertTrue(emptyFallback.contains(VideoResolutionOption.SD_480P))

        val partial = CameraRecorderManager.resolveSupportedResolutions(listOf(Quality.HD, Quality.SD))
        assertEquals(listOf(VideoResolutionOption.HD_720P, VideoResolutionOption.SD_480P), partial)
        assertEquals(
            VideoResolutionOption.HD_720P,
            CameraRecorderManager.resolveBestResolution(partial, VideoResolutionOption.UHD_4K)
        )
        assertEquals(
            VideoResolutionOption.SD_480P,
            CameraRecorderManager.resolveBestResolution(partial, VideoResolutionOption.SD_480P)
        )
    }

    @Test
    fun `bitrate estimation scales with resolution fps and quality`() {
        val hdStd = CameraRecorderManager.estimateBitrate(
            VideoResolutionOption.HD_720P,
            VideoFpsOption.FPS_30,
            VideoQualityLevel.STANDARD
        )
        val fhdHigh = CameraRecorderManager.estimateBitrate(
            VideoResolutionOption.FHD_1080P,
            VideoFpsOption.FPS_30,
            VideoQualityLevel.HIGH
        )
        val fhd60Max = CameraRecorderManager.estimateBitrate(
            VideoResolutionOption.FHD_1080P,
            VideoFpsOption.FPS_60,
            VideoQualityLevel.MAXIMUM
        )
        assertTrue(hdStd > 0)
        assertTrue(fhdHigh > hdStd)
        assertTrue(fhd60Max > fhdHigh)
    }

    @Test
    fun `error descriptions map camera and finalize errors to clear messages`() {
        assertTrue(
            CameraRecorderManager.describeCameraStateError(CameraState.ERROR_CAMERA_IN_USE)
                .contains("another app", ignoreCase = true)
        )
        assertTrue(
            CameraRecorderManager.describeCameraStateError(CameraState.ERROR_STREAM_CONFIG)
                .contains("not supported", ignoreCase = true)
        )
        assertTrue(
            CameraRecorderManager.describeCameraStateError(CameraState.ERROR_CAMERA_DISABLED)
                .contains("disabled", ignoreCase = true)
        )
        assertTrue(
            CameraRecorderManager.describeFinalizeError(
                VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE,
                hasPartialOutput = false
            ).contains("storage", ignoreCase = true)
        )
        assertTrue(
            CameraRecorderManager.describeFinalizeError(
                VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE,
                hasPartialOutput = true
            ).contains("saved", ignoreCase = true)
        )
    }

    @Test
    fun `CameraViewModel stays locked on open and handles denied permissions safely`() {
        val vm = CameraViewModel(
            app = app,
            appDao = db.appDao(),
            onRecordingSavedToLibrary = {}
        )
        vm.updatePermissions(hasCamera = false, hasAudio = false, hasNotifications = false)
        vm.openCameraScreen()

        val state = vm.uiState.value
        assertTrue(state.isScreenOpen)
        assertFalse(state.isUnlocked)
        assertFalse(state.hasCameraPermission)
        assertFalse(state.micEnabled)

        // Calling actions while locked must be harmless no-ops
        vm.startRecording()
        vm.capturePhoto()
        vm.switchCamera()
        assertEquals(RecordingState.IDLE, vm.uiState.value.recordingState)

        vm.closeCameraScreen()
        assertFalse(vm.uiState.value.isScreenOpen)
        assertFalse(vm.uiState.value.isUnlocked)
        assertFalse(vm.uiState.value.isPreviewStreaming)
    }

    @Test
    fun `OwnerLockScreen composes without IllegalArgumentException on icon resources`() {
        composeTestRule.setContent {
            WaqasPlayerTheme {
                OwnerLockScreen(
                    activity = null,
                    ownerState = OwnerAuthState(),
                    biometricCaps = BiometricCapabilityStatus(),
                    fingerprintPrefEnabled = false,
                    facePrefEnabled = false,
                    isVerifying = false,
                    onVerifyPassword = { OwnerVerifyResult.InvalidPassword(1, 0) },
                    onBiometricAuthenticated = { false },
                    onBackPressed = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("owner_lock_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("owner_unlock_button").assertIsDisplayed()
    }

    @Test
    fun `CameraRecorderScreen shows permission rationale when camera permission is denied`() {
        composeTestRule.setContent {
            WaqasPlayerTheme {
                CameraRecorderScreen(
                    uiState = CameraUiState(hasCameraPermission = false, isUnlocked = true, isScreenOpen = true),
                    recordings = emptyList(),
                    onClose = {},
                    onRequestPermissions = {},
                    onAttachPreview = { _, _ -> },
                    onPreviewStopped = {},
                    onStartRecording = {},
                    onPauseOrResume = {},
                    onStopRecording = {},
                    onCapturePhoto = {},
                    onSwitchCamera = {},
                    onToggleTorch = {},
                    onToggleMic = {},
                    onSetZoom = {},
                    onSetResolution = {},
                    onSetFps = {},
                    onSetQualityLevel = {},
                    onSetSaveLocation = {},
                    onShowRecordings = {},
                    onRefreshRecordings = {},
                    onPlayRecording = {},
                    onShareRecording = {},
                    onToggleFavorite = {},
                    onRenameRecording = { _, _ -> },
                    onDeleteRecording = {},
                    onClearMessages = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("camera_grant_perm_btn").assertIsDisplayed()
    }

    @Test
    fun `detachPreviewOnly and releaseAll preserve active background service recording`() {
        assertTrue(CameraRecorderManager.shouldContinueRecordingOnDetach(isRecording = true, boundToBackgroundService = true))
        assertFalse(CameraRecorderManager.shouldContinueRecordingOnDetach(isRecording = true, boundToBackgroundService = false))
        assertFalse(CameraRecorderManager.shouldContinueRecordingOnDetach(isRecording = false, boundToBackgroundService = true))

        val manager = CameraRecorderManager(app, null)
        manager.setStateForTest(
            isStarting = true,
            boundToBackgroundService = true,
            recordingState = RecordingState.RECORDING
        )
        CameraRecordingService.attachedManager = manager

        manager.detachPreviewOnly()
        assertTrue("Background recording must stay active on preview detach/screen off", manager.isBackgroundRecordingActive)
        assertEquals(RecordingState.RECORDING, manager.recordingState)
        assertTrue(CameraRecordingService.attachedManager === manager)

        manager.releaseAll(stopBackgroundRecording = false)
        assertTrue("Background recording must stay active when stopBackgroundRecording=false", manager.isBackgroundRecordingActive)

        manager.releaseAll(stopBackgroundRecording = true)
        assertNull("Explicit releaseAll must detach service manager", CameraRecordingService.attachedManager)
    }

    @Test
    fun `CameraViewModel preserves active background recording when screen closes or locks`() {
        val existingManager = CameraRecorderManager(app, null).apply {
            setStateForTest(
                isStarting = true,
                boundToBackgroundService = true,
                recordingState = RecordingState.RECORDING
            )
        }
        CameraRecordingService.attachedManager = existingManager

        val vm = CameraViewModel(
            app = app,
            appDao = db.appDao(),
            onRecordingSavedToLibrary = {}
        )
        assertTrue(vm.manager === existingManager)
        assertTrue(vm.uiState.value.isBackgroundActive)
        assertEquals(RecordingState.RECORDING, vm.uiState.value.recordingState)

        vm.lockCameraAccess()
        assertTrue(vm.manager.isBackgroundRecordingActive)
        assertTrue(vm.uiState.value.isBackgroundActive)

        vm.closeCameraScreen()
        assertFalse(vm.uiState.value.isScreenOpen)
        assertTrue(vm.manager.isBackgroundRecordingActive)
        assertTrue(vm.uiState.value.isBackgroundActive)
        assertEquals(RecordingState.RECORDING, vm.uiState.value.recordingState)
    }

    @Test
    fun `CameraRecorderScreen shows background and screen-off ready chip while recording`() {
        composeTestRule.setContent {
            WaqasPlayerTheme {
                CameraRecorderScreen(
                    uiState = CameraUiState(
                        hasCameraPermission = true,
                        isUnlocked = true,
                        isScreenOpen = true,
                        isBackgroundActive = true,
                        recordingState = RecordingState.RECORDING,
                        elapsedMs = 5_000L
                    ),
                    recordings = emptyList(),
                    onClose = {},
                    onRequestPermissions = {},
                    onAttachPreview = { _, _ -> },
                    onPreviewStopped = {},
                    onStartRecording = {},
                    onPauseOrResume = {},
                    onStopRecording = {},
                    onCapturePhoto = {},
                    onSwitchCamera = {},
                    onToggleTorch = {},
                    onToggleMic = {},
                    onSetZoom = {},
                    onSetResolution = {},
                    onSetFps = {},
                    onSetQualityLevel = {},
                    onSetSaveLocation = {},
                    onShowRecordings = {},
                    onRefreshRecordings = {},
                    onPlayRecording = {},
                    onShareRecording = {},
                    onToggleFavorite = {},
                    onRenameRecording = { _, _ -> },
                    onDeleteRecording = {},
                    onClearMessages = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("camera_bg_recording_chip").assertIsDisplayed()
    }
}
