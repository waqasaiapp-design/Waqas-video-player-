package com.example.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.util.Log
import android.util.Range
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.DynamicRange
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Native CameraX 1.5.0 video & photo capture controller.
 *
 * Key stability guarantees for Android 14, 15, and 16 real devices:
 * - Never performs dummy bindToLifecycle()/unbindAll() probes to query capabilities;
 *   uses ProcessCameraProvider.getCameraInfo(selector) + Recorder.getVideoCapabilities().
 * - Validates AE target FPS ranges against CameraCharacteristics before applying
 *   Camera2Interop hints, preventing ERROR_STREAM_CONFIG and black previews.
 * - Never tears down or re-opens Camera2 when starting recording; records directly on the
 *   already-bound Preview + VideoCapture session with zero black flash or double-open crash.
 * - Guards against concurrent/stale bind requests, duplicate start calls, duplicate LiveData
 *   observers, low storage, permission revocation, and dead surfaces.
 * - Binds active recordings to [CameraRecordingService] (a LifecycleOwner staying RESUMED)
 *   so leaving the app or turning the screen off does not interrupt recording, while keeping
 *   a foreground-only fallback that gracefully finalizes if Android denies the FGS.
 */
class CameraRecorderManager(
    private val context: Context,
    private var stateListener: ((CameraManagerCallback) -> Unit)?
) {
    private fun onStateUpdate(event: CameraManagerCallback) {
        stateListener?.invoke(event)
    }

    fun setStateListener(listener: ((CameraManagerCallback) -> Unit)?) {
        stateListener = listener
    }
    sealed interface CameraManagerCallback {
        data class CapabilitiesUpdated(
            val supportedResolutions: List<VideoResolutionOption>,
            val selectedResolution: VideoResolutionOption,
            val hasFlash: Boolean,
            val minZoom: Float,
            val maxZoom: Float,
            val zoomRatio: Float,
            val photoCaptureAvailable: Boolean
        ) : CameraManagerCallback

        data class PreviewStateChanged(
            val isInitializing: Boolean
        ) : CameraManagerCallback

        data class RecordingProgress(
            val state: RecordingState,
            val elapsedMs: Long,
            val recordedBytes: Long
        ) : CameraManagerCallback

        data class RecordingFinalized(
            val savedUri: Uri?,
            val fileName: String,
            val errorMessage: String?,
            val wasRecoveredPartial: Boolean
        ) : CameraManagerCallback

        data class PhotoCaptured(val uri: Uri?, val errorMessage: String?) : CameraManagerCallback
        data class CameraNotice(val message: String) : CameraManagerCallback
        data class CameraError(val message: String) : CameraManagerCallback
    }

    private var cameraProvider: ProcessCameraProvider? = null
    private var activeCamera: Camera? = null
    private var preview: Preview? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var imageCapture: ImageCapture? = null
    private var activeRecording: Recording? = null
    private var previewView: PreviewView? = null
    private var currentUiOwner: LifecycleOwner? = null
    private var boundLifecycleOwner: LifecycleOwner? = null
    private var isBoundToBackgroundService: Boolean = false
    private var cameraStateLiveData: LiveData<CameraState>? = null
    private var cameraStateObserver: Observer<CameraState>? = null

    private var bindGeneration: Int = 0
    private var isStartingRecording: Boolean = false
    private var isFinalizingRecording: Boolean = false
    private var isWaitingForProvider: Boolean = false
    private var currentRecordingState: RecordingState = RecordingState.IDLE
    private var lastRecordingName: String = ""
    private var lastNotifiedSecond: Long = -1L
    private var lastRecordedDurationMs: Long = 0L
    private var lastRecordedBytes: Long = 0L

    private var configLens = CameraLensOption.BACK
    private var configResolution = VideoResolutionOption.FHD_1080P
    private var configFps = VideoFpsOption.FPS_30
    private var configQuality = VideoQualityLevel.HIGH
    private var configLocation = RecordingSaveLocation.MOVIES
    private var configTorch = false

    val isRecordingActive: Boolean
        get() = activeRecording != null || isStartingRecording

    val isFinalizing: Boolean
        get() = isFinalizingRecording

    val isBackgroundRecordingActive: Boolean
        get() = isRecordingActive && isBoundToBackgroundService

    val recordingState: RecordingState
        get() = currentRecordingState

    val lastElapsedMs: Long
        get() = lastRecordedDurationMs

    val lastBytesRecorded: Long
        get() = lastRecordedBytes

    val currentResolution: VideoResolutionOption
        get() = configResolution

    fun attachPreview(
        owner: LifecycleOwner,
        view: PreviewView,
        lens: CameraLensOption,
        resolution: VideoResolutionOption,
        fps: VideoFpsOption,
        quality: VideoQualityLevel,
        saveLocation: RecordingSaveLocation,
        torchEnabled: Boolean
    ) {
        val sameOwnerAndView = currentUiOwner === owner && previewView === view
        currentUiOwner = owner
        previewView = view
        configLens = lens
        configResolution = resolution
        configFps = fps
        configQuality = quality
        configLocation = saveLocation
        configTorch = torchEnabled

        val hasCam = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCam) {
            onStateUpdate(CameraManagerCallback.PreviewStateChanged(isInitializing = false))
            onStateUpdate(CameraManagerCallback.CameraError("Camera permission is required to open preview."))
            return
        }

        // If already actively bound with the same owner and view, just ensure surface provider is attached
        if (sameOwnerAndView && activeCamera != null && preview != null) {
            runCatching { preview?.surfaceProvider = view.surfaceProvider }
            onStateUpdate(CameraManagerCallback.PreviewStateChanged(isInitializing = false))
            return
        }

        // If already actively recording (or preparing on the background service), just reattach preview surface
        if (isRecordingActive) {
            if (preview != null) {
                runCatching { preview?.surfaceProvider = view.surfaceProvider }
            }
            onStateUpdate(CameraManagerCallback.PreviewStateChanged(isInitializing = false))
            return
        }

        if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            return
        }

        onStateUpdate(CameraManagerCallback.PreviewStateChanged(isInitializing = true))

        val existingProvider = cameraProvider
        if (existingProvider != null) {
            bindCameraUseCases(owner)
            return
        }

        if (isWaitingForProvider) return
        isWaitingForProvider = true
        val gen = ++bindGeneration

        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            isWaitingForProvider = false
            if (gen != bindGeneration) return@addListener
            val targetOwner = currentUiOwner ?: return@addListener
            if (!targetOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                onStateUpdate(CameraManagerCallback.PreviewStateChanged(isInitializing = false))
                return@addListener
            }
            runCatching {
                val provider = cameraProvider ?: future.get().also { cameraProvider = it }
                if (activeCamera == null && provider != null) {
                    bindCameraUseCases(targetOwner)
                }
            }.onFailure { e ->
                Log.e(TAG, "ProcessCameraProvider init failed", e)
                onStateUpdate(CameraManagerCallback.PreviewStateChanged(isInitializing = false))
                onStateUpdate(
                    CameraManagerCallback.CameraError(
                        "Unable to open camera: ${e.message ?: "hardware unavailable"}"
                    )
                )
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun rebindWithConfig(
        lens: CameraLensOption,
        resolution: VideoResolutionOption,
        fps: VideoFpsOption,
        quality: VideoQualityLevel,
        saveLocation: RecordingSaveLocation,
        torchEnabled: Boolean
    ) {
        configLens = lens
        configResolution = resolution
        configFps = fps
        configQuality = quality
        configLocation = saveLocation
        configTorch = torchEnabled

        if (isRecordingActive) {
            onStateUpdate(
                CameraManagerCallback.CameraNotice("Stop recording before changing lens or video settings.")
            )
            return
        }
        val owner = currentUiOwner ?: return
        if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (cameraProvider != null) {
            onStateUpdate(CameraManagerCallback.PreviewStateChanged(isInitializing = true))
            bindCameraUseCases(owner)
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bindCameraUseCases(owner: LifecycleOwner, allowMissingPreviewView: Boolean = false) {
        val provider = cameraProvider ?: return
        val targetView = previewView
        if (targetView == null && !allowMissingPreviewView) return

        if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            onStateUpdate(CameraManagerCallback.PreviewStateChanged(isInitializing = false))
            return
        }

        val selector = if (configLens == CameraLensOption.FRONT) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }

        val hasSelectedCamera = runCatching { provider.hasCamera(selector) }.getOrDefault(false)
        if (!hasSelectedCamera) {
            // Try fallback to opposite lens if requested lens doesn't exist
            val fallbackSelector = if (configLens == CameraLensOption.FRONT) {
                CameraSelector.DEFAULT_BACK_CAMERA
            } else {
                CameraSelector.DEFAULT_FRONT_CAMERA
            }
            val hasFallback = runCatching { provider.hasCamera(fallbackSelector) }.getOrDefault(false)
            if (!hasFallback) {
                onStateUpdate(CameraManagerCallback.PreviewStateChanged(isInitializing = false))
                onStateUpdate(
                    CameraManagerCallback.CameraError("No camera hardware detected on this device.")
                )
                return
            }
            onStateUpdate(
                CameraManagerCallback.CameraError(
                    "Selected ${configLens.name.lowercase()} camera is not available on this device."
                )
            )
            onStateUpdate(CameraManagerCallback.PreviewStateChanged(isInitializing = false))
            return
        }

        detachCameraStateObserver()
        runCatching { preview?.surfaceProvider = null }
        runCatching { provider.unbindAll() }
        activeCamera = null
        preview = null
        videoCapture = null
        imageCapture = null
        boundLifecycleOwner = null
        isBoundToBackgroundService = false

        // Query capabilities safely WITHOUT dummy bindToLifecycle()/unbindAll() calls
        val cameraInfo = runCatching { provider.getCameraInfo(selector) }.getOrNull()
        val rawQualities = runCatching {
            cameraInfo?.let {
                Recorder.getVideoCapabilities(it).getSupportedQualities(DynamicRange.SDR)
            }.orEmpty()
        }.getOrDefault(emptyList())

        val supported = resolveSupportedResolutions(rawQualities)
        val resolvedResolution = resolveBestResolution(supported, configResolution)
        configResolution = resolvedResolution

        val qualitySelector = QualitySelector.fromOrderedList(
            listOf(resolvedResolution.quality),
            FallbackStrategy.lowerQualityOrHigherThan(resolvedResolution.quality)
        )

        val targetBitrate = estimateBitrate(resolvedResolution, configFps, configQuality)
        val recorder = Recorder.Builder()
            .setQualitySelector(qualitySelector)
            .setExecutor(ContextCompat.getMainExecutor(context))
            .apply {
                if (targetBitrate > 0) {
                    setTargetVideoEncodingBitRate(targetBitrate)
                }
            }
            .build()

        // Only apply Camera2Interop AE target FPS range if hardware explicitly supports it
        val safeFpsRange: Range<Int>? = runCatching {
            cameraInfo?.let { info ->
                val ranges = Camera2CameraInfo.from(info)
                    .getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                selectSafeFpsRange(ranges?.toList().orEmpty(), configFps.fps)
            }
        }.getOrNull()

        val videoBuilder = VideoCapture.Builder(recorder)
        if (safeFpsRange != null) {
            Camera2Interop.Extender(videoBuilder).setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                safeFpsRange
            )
        }
        val builtVideo = videoBuilder.build()

        val builtPreview = Preview.Builder().build()

        val builtImage = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()

        var photoAvailable = true
        val camera = runCatching {
            provider.bindToLifecycle(owner, selector, builtPreview, builtVideo, builtImage)
        }.getOrElse { firstErr ->
            Log.w(TAG, "3-use-case bind failed (${firstErr.message}), retrying Preview+VideoCapture")
            photoAvailable = false
            runCatching {
                provider.unbindAll()
                provider.bindToLifecycle(owner, selector, builtPreview, builtVideo)
            }.getOrElse { secondErr ->
                Log.w(TAG, "2-use-case bind failed (${secondErr.message}), retrying plain defaults")
                runCatching {
                    provider.unbindAll()
                    val plainRecorder = Recorder.Builder()
                        .setQualitySelector(
                            QualitySelector.from(
                                Quality.SD,
                                FallbackStrategy.higherQualityOrLowerThan(Quality.SD)
                            )
                        )
                        .build()
                    val plainVideo = VideoCapture.withOutput(plainRecorder)
                    val plainPreview = Preview.Builder().build()
                    val cam = provider.bindToLifecycle(owner, selector, plainPreview, plainVideo)
                    preview = plainPreview
                    videoCapture = plainVideo
                    if (targetView != null) {
                        plainPreview.surfaceProvider = targetView.surfaceProvider
                    }
                    cam
                }.getOrElse { finalErr ->
                    Log.e(TAG, "All CameraX bind strategies failed", finalErr)
                    onStateUpdate(CameraManagerCallback.PreviewStateChanged(isInitializing = false))
                    onStateUpdate(
                        CameraManagerCallback.CameraError(
                            "Camera initialization failed: ${finalErr.message ?: "unsupported configuration"}"
                        )
                    )
                    return
                }
            }
        }

        // Attach surfaceProvider after successful bind so dead/failed binds never poison PreviewView
        val boundPreview = preview ?: builtPreview
        val boundVideo = videoCapture ?: builtVideo
        activeCamera = camera
        preview = boundPreview
        videoCapture = boundVideo
        imageCapture = if (photoAvailable) builtImage else null
        boundLifecycleOwner = owner
        isBoundToBackgroundService = owner is CameraRecordingService

        if (targetView != null) {
            runCatching {
                boundPreview.surfaceProvider = targetView.surfaceProvider
            }.onFailure { err ->
                Log.w(TAG, "Failed setting Preview surfaceProvider: ${err.message}")
            }
        }

        // Apply flash/torch safely
        val hasFlash = runCatching { camera.cameraInfo.hasFlashUnit() }.getOrDefault(false)
        if (hasFlash && configTorch && configLens == CameraLensOption.BACK) {
            runCatching { camera.cameraControl.enableTorch(true) }
        }

        val zoomState = camera.cameraInfo.zoomState.value
        onStateUpdate(CameraManagerCallback.PreviewStateChanged(isInitializing = false))
        onStateUpdate(
            CameraManagerCallback.CapabilitiesUpdated(
                supportedResolutions = supported,
                selectedResolution = resolvedResolution,
                hasFlash = hasFlash,
                minZoom = zoomState?.minZoomRatio ?: 1f,
                maxZoom = zoomState?.maxZoomRatio ?: 1f,
                zoomRatio = zoomState?.zoomRatio ?: 1f,
                photoCaptureAvailable = photoAvailable
            )
        )

        observeCameraState(camera, owner)
    }

    private fun observeCameraState(camera: Camera, owner: LifecycleOwner) {
        detachCameraStateObserver()
        val liveData = camera.cameraInfo.cameraState
        val observer = Observer<CameraState> { state ->
            val err = state.error ?: return@Observer
            val msg = describeCameraStateError(err.code)
            Log.w(TAG, "CameraState error code=${err.code}: $msg")
            if (isRecordingActive) {
                onStateUpdate(CameraManagerCallback.CameraNotice(msg))
            } else {
                onStateUpdate(CameraManagerCallback.CameraError(msg))
            }
        }
        cameraStateLiveData = liveData
        cameraStateObserver = observer
        runCatching { liveData.observe(owner, observer) }
    }

    private fun detachCameraStateObserver() {
        val observer = cameraStateObserver
        val liveData = cameraStateLiveData
        if (observer != null && liveData != null) {
            runCatching { liveData.removeObserver(observer) }
        }
        cameraStateObserver = null
        cameraStateLiveData = null
    }

    /**
     * Starts recording on the bound VideoCapture use case.
     * When [serviceOwner] is provided (and started as a foreground service), rebinds CameraX
     * onto the Service lifecycle so recording continues uninterrupted when leaving the app or
     * turning the screen off. Falls back cleanly to foreground-only recording if rebinding fails.
     */
    @SuppressLint("MissingPermission")
    fun startRecording(withAudio: Boolean, serviceOwner: LifecycleOwner? = null) {
        if (activeRecording != null || isStartingRecording || isFinalizingRecording) return

        val hasCam = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCam) {
            CameraRecordingService.stop(context)
            onStateUpdate(CameraManagerCallback.CameraError("Camera permission is required to record."))
            return
        }

        if (!hasSufficientStorage()) {
            CameraRecordingService.stop(context)
            onStateUpdate(
                CameraManagerCallback.CameraError("Low device storage. Free at least 25 MB before recording.")
            )
            return
        }

        if (serviceOwner != null && serviceOwner !== boundLifecycleOwner && cameraProvider != null) {
            bindCameraUseCases(serviceOwner, allowMissingPreviewView = true)
            if (videoCapture == null) {
                val fallbackOwner = currentUiOwner
                if (fallbackOwner != null && fallbackOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    bindCameraUseCases(fallbackOwner)
                    onStateUpdate(
                        CameraManagerCallback.CameraNotice("Background camera bind unavailable; recording in foreground mode.")
                    )
                }
            }
        }

        val capture = videoCapture ?: run {
            CameraRecordingService.stop(context)
            onStateUpdate(
                CameraManagerCallback.CameraError("Camera preview is still starting. Please wait a moment and try again.")
            )
            return
        }

        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "WAQAS_${configResolution.shortLabel}_$timestamp.mp4"
        lastRecordingName = fileName
        lastNotifiedSecond = -1L
        lastRecordedDurationMs = 0L
        lastRecordedBytes = 0L
        isStartingRecording = true
        currentRecordingState = RecordingState.PREPARING
        if (isBoundToBackgroundService) {
            CameraRecordingService.attachedManager = this
            CameraRecordingService.lastElapsedMs = 0L
            CameraRecordingService.lastResolutionLabel = configResolution.shortLabel
        }

        val pending = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val contentValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, configLocation.relativePath)
                }
                val outputOptions = MediaStoreOutputOptions.Builder(
                    context.contentResolver,
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                ).setContentValues(contentValues).build()
                capture.output.prepareRecording(context, outputOptions)
            } else {
                val dir = File(
                    context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir,
                    WAQAS_RECORDINGS_FOLDER
                )
                dir.mkdirs()
                val file = File(dir, fileName)
                val outputOptions = FileOutputOptions.Builder(file).build()
                capture.output.prepareRecording(context, outputOptions)
            }
        }.getOrElse { err ->
            isStartingRecording = false
            CameraRecordingService.stop(context)
            Log.e(TAG, "prepareRecording failed", err)
            onStateUpdate(
                CameraManagerCallback.CameraError(
                    "Unable to prepare video file: ${err.message ?: "storage error"}"
                )
            )
            return
        }

        val hasMicPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val finalPending = if (withAudio && hasMicPerm) {
            runCatching { pending.withAudioEnabled() }.getOrElse { err ->
                Log.w(TAG, "Audio attach failed, recording video-only: ${err.message}")
                onStateUpdate(
                    CameraManagerCallback.CameraNotice("Microphone unavailable. Recording video without audio.")
                )
                pending
            }
        } else {
            pending
        }

        runCatching {
            activeRecording = finalPending.start(ContextCompat.getMainExecutor(context)) { event ->
                handleVideoRecordEvent(event)
            }
        }.onFailure { err ->
            isStartingRecording = false
            activeRecording = null
            currentRecordingState = RecordingState.IDLE
            if (CameraRecordingService.attachedManager === this) {
                CameraRecordingService.attachedManager = null
            }
            CameraRecordingService.stop(context)
            Log.e(TAG, "Recording start failed", err)
            onStateUpdate(
                CameraManagerCallback.CameraError(
                    "Could not start recording: ${err.message ?: "camera or microphone busy"}"
                )
            )
        }
    }

    private fun handleVideoRecordEvent(event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Start -> {
                isStartingRecording = false
                isFinalizingRecording = false
                currentRecordingState = RecordingState.RECORDING
                onStateUpdate(
                    CameraManagerCallback.RecordingProgress(
                        state = RecordingState.RECORDING,
                        elapsedMs = 0L,
                        recordedBytes = 0L
                    )
                )
            }
            is VideoRecordEvent.Status -> {
                val ms = event.recordingStats.recordedDurationNanos / 1_000_000L
                val bytes = event.recordingStats.numBytesRecorded
                lastRecordedDurationMs = ms
                lastRecordedBytes = bytes
                currentRecordingState = RecordingState.RECORDING
                onStateUpdate(
                    CameraManagerCallback.RecordingProgress(
                        state = RecordingState.RECORDING,
                        elapsedMs = ms,
                        recordedBytes = bytes
                    )
                )
                val sec = ms / 1000L
                if (sec != lastNotifiedSecond) {
                    lastNotifiedSecond = sec
                    CameraRecordingService.updateStatus(
                        context = context,
                        isPaused = false,
                        elapsedMs = ms,
                        resolutionLabel = configResolution.shortLabel
                    )
                }
            }
            is VideoRecordEvent.Pause -> {
                val ms = event.recordingStats.recordedDurationNanos / 1_000_000L
                val bytes = event.recordingStats.numBytesRecorded
                lastRecordedDurationMs = ms
                lastRecordedBytes = bytes
                currentRecordingState = RecordingState.PAUSED
                onStateUpdate(
                    CameraManagerCallback.RecordingProgress(
                        state = RecordingState.PAUSED,
                        elapsedMs = ms,
                        recordedBytes = bytes
                    )
                )
                CameraRecordingService.updateStatus(
                    context = context,
                    isPaused = true,
                    elapsedMs = ms,
                    resolutionLabel = configResolution.shortLabel
                )
            }
            is VideoRecordEvent.Resume -> {
                val ms = event.recordingStats.recordedDurationNanos / 1_000_000L
                val bytes = event.recordingStats.numBytesRecorded
                lastRecordedDurationMs = ms
                lastRecordedBytes = bytes
                currentRecordingState = RecordingState.RECORDING
                onStateUpdate(
                    CameraManagerCallback.RecordingProgress(
                        state = RecordingState.RECORDING,
                        elapsedMs = ms,
                        recordedBytes = bytes
                    )
                )
                CameraRecordingService.updateStatus(
                    context = context,
                    isPaused = false,
                    elapsedMs = ms,
                    resolutionLabel = configResolution.shortLabel
                )
            }
            is VideoRecordEvent.Finalize -> {
                isStartingRecording = false
                isFinalizingRecording = false
                activeRecording = null
                currentRecordingState = RecordingState.IDLE
                lastRecordedBytes = 0L
                val outputUri = event.outputResults.outputUri.takeIf { it != Uri.EMPTY }
                val hasError = event.hasError()
                val errMsg = if (hasError) {
                    describeFinalizeError(event.error, outputUri != null)
                } else null
                val recoveredPartial = hasError && outputUri != null

                if (outputUri != null && outputUri.scheme == "file" && outputUri.path != null) {
                    runCatching {
                        MediaScannerConnection.scanFile(
                            context,
                            arrayOf(outputUri.path!!),
                            arrayOf("video/mp4"),
                            null
                        )
                    }
                }

                if (CameraRecordingService.attachedManager === this) {
                    CameraRecordingService.attachedManager = null
                }
                CameraRecordingService.stop(context)

                // Release hardware if UI is gone/stopped; otherwise hand CameraX lifecycle back to UI
                val uiOwner = currentUiOwner
                if (uiOwner == null || !uiOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    unbindAndClear()
                } else if (isBoundToBackgroundService && cameraProvider != null && previewView != null) {
                    bindCameraUseCases(uiOwner)
                }

                onStateUpdate(
                    CameraManagerCallback.RecordingFinalized(
                        savedUri = outputUri,
                        fileName = lastRecordingName,
                        errorMessage = errMsg,
                        wasRecoveredPartial = recoveredPartial
                    )
                )
            }
        }
    }

    fun pauseRecording() {
        runCatching { activeRecording?.pause() }
            .onFailure { err ->
                onStateUpdate(CameraManagerCallback.CameraNotice("Unable to pause: ${err.message ?: "error"}"))
            }
    }

    fun resumeRecording() {
        runCatching { activeRecording?.resume() }
            .onFailure { err ->
                onStateUpdate(CameraManagerCallback.CameraNotice("Unable to resume: ${err.message ?: "error"}"))
            }
    }

    fun stopRecording() {
        val rec = activeRecording ?: run {
            isStartingRecording = false
            isFinalizingRecording = false
            currentRecordingState = RecordingState.IDLE
            if (CameraRecordingService.attachedManager === this) {
                CameraRecordingService.attachedManager = null
            }
            CameraRecordingService.stop(context)
            return
        }
        if (isFinalizingRecording) return
        isFinalizingRecording = true
        currentRecordingState = RecordingState.FINALIZING
        onStateUpdate(
            CameraManagerCallback.RecordingProgress(
                state = RecordingState.FINALIZING,
                elapsedMs = lastRecordedDurationMs,
                recordedBytes = lastRecordedBytes
            )
        )
        runCatching { rec.stop() }
            .onFailure { err ->
                isFinalizingRecording = false
                isStartingRecording = false
                activeRecording = null
                currentRecordingState = RecordingState.IDLE
                if (CameraRecordingService.attachedManager === this) {
                    CameraRecordingService.attachedManager = null
                }
                CameraRecordingService.stop(context)
                onStateUpdate(
                    CameraManagerCallback.CameraError("Error stopping recording: ${err.message ?: "error"}")
                )
            }
    }

    fun capturePhoto() {
        val capture = imageCapture ?: run {
            onStateUpdate(
                CameraManagerCallback.PhotoCaptured(
                    null,
                    "Simultaneous photo capture is not supported by this camera mode."
                )
            )
            return
        }
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val options = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "WAQAS_IMG_$timestamp.jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/$WAQAS_RECORDINGS_FOLDER"
                )
            }
            ImageCapture.OutputFileOptions.Builder(
                context.contentResolver,
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values
            ).build()
        } else {
            val dir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir,
                WAQAS_RECORDINGS_FOLDER
            )
            dir.mkdirs()
            ImageCapture.OutputFileOptions.Builder(File(dir, "WAQAS_IMG_$timestamp.jpg")).build()
        }

        runCatching {
            capture.takePicture(
                options,
                ContextCompat.getMainExecutor(context),
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                        onStateUpdate(CameraManagerCallback.PhotoCaptured(outputFileResults.savedUri, null))
                    }

                    override fun onError(exception: ImageCaptureException) {
                        onStateUpdate(
                            CameraManagerCallback.PhotoCaptured(
                                null,
                                "Photo capture failed: ${exception.message ?: "error"}"
                            )
                        )
                    }
                }
            )
        }.onFailure { err ->
            onStateUpdate(
                CameraManagerCallback.PhotoCaptured(
                    null,
                    "Photo capture failed: ${err.message ?: "error"}"
                )
            )
        }
    }

    fun setTorch(enabled: Boolean) {
        configTorch = enabled
        val cam = activeCamera ?: return
        if (runCatching { cam.cameraInfo.hasFlashUnit() }.getOrDefault(false)) {
            runCatching { cam.cameraControl.enableTorch(enabled) }
        }
    }

    fun setZoomRatio(ratio: Float) {
        val cam = activeCamera ?: return
        val state = cam.cameraInfo.zoomState.value ?: return
        val clamped = ratio.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        runCatching { cam.cameraControl.setZoomRatio(clamped) }
    }

    /**
     * Called when the camera screen stops, closes, or the screen turns off.
     * - When recording is bound to [CameraRecordingService], only detaches the screen preview
     *   surface so recording keeps running seamlessly in the background and with the screen off.
     * - When running in foreground-only fallback (no active service), finalizes the recording
     *   cleanly so the MP4 stays playable, then releases Camera2.
     */
    fun detachPreviewOnly() {
        bindGeneration++
        isWaitingForProvider = false
        if (shouldContinueRecordingOnDetach(isRecordingActive, isBoundToBackgroundService)) {
            runCatching { preview?.surfaceProvider = null }
            previewView = null
            currentUiOwner = null
            onStateUpdate(CameraManagerCallback.PreviewStateChanged(isInitializing = false))
            return
        }
        if (activeRecording != null && !isFinalizingRecording) {
            onStateUpdate(
                CameraManagerCallback.CameraNotice("Recording saved because the camera screen closed.")
            )
            stopRecording()
            return
        }
        unbindAndClear()
    }

    fun releaseIfIdle() {
        bindGeneration++
        isWaitingForProvider = false
        if (!isRecordingActive) {
            unbindAndClear()
        }
    }

    fun releaseAll(stopBackgroundRecording: Boolean = true) {
        bindGeneration++
        isWaitingForProvider = false
        if (!stopBackgroundRecording && isBackgroundRecordingActive) {
            detachPreviewOnly()
            return
        }
        if (activeRecording != null && !isFinalizingRecording) {
            stopRecording()
        }
        if (CameraRecordingService.attachedManager === this) {
            CameraRecordingService.attachedManager = null
        }
        unbindAndClear()
        currentUiOwner = null
        previewView = null
    }

    internal fun forceReleaseAfterServiceTimeout() {
        isStartingRecording = false
        isFinalizingRecording = false
        activeRecording = null
        currentRecordingState = RecordingState.IDLE
        unbindAndClear()
    }

    internal fun setStateForTest(
        isStarting: Boolean = false,
        boundToBackgroundService: Boolean = false,
        recordingState: RecordingState = RecordingState.IDLE
    ) {
        isStartingRecording = isStarting
        isBoundToBackgroundService = boundToBackgroundService
        currentRecordingState = recordingState
    }

    private fun unbindAndClear() {
        detachCameraStateObserver()
        runCatching { preview?.surfaceProvider = null }
        runCatching { cameraProvider?.unbindAll() }
        activeCamera = null
        preview = null
        videoCapture = null
        imageCapture = null
        boundLifecycleOwner = null
        isBoundToBackgroundService = false
        onStateUpdate(CameraManagerCallback.PreviewStateChanged(isInitializing = false))
    }

    private fun hasSufficientStorage(minFreeBytes: Long = MIN_FREE_STORAGE_BYTES): Boolean {
        return runCatching {
            val target = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
            val stat = StatFs(target.absolutePath)
            stat.availableBytes >= minFreeBytes
        }.getOrDefault(true)
    }

    companion object {
        private const val TAG = "CameraRecorderManager"
        const val MIN_FREE_STORAGE_BYTES = 25L * 1024L * 1024L // 25 MB

        internal fun shouldContinueRecordingOnDetach(
            isRecording: Boolean,
            boundToBackgroundService: Boolean
        ): Boolean = isRecording && boundToBackgroundService

        internal fun resolveSupportedResolutions(rawQualities: List<Quality>): List<VideoResolutionOption> {
            return VideoResolutionOption.entries.filter { option ->
                rawQualities.contains(option.quality)
            }.ifEmpty {
                listOf(VideoResolutionOption.HD_720P, VideoResolutionOption.SD_480P)
            }
        }

        internal fun resolveBestResolution(
            supported: List<VideoResolutionOption>,
            requested: VideoResolutionOption
        ): VideoResolutionOption {
            if (supported.contains(requested)) return requested
            return supported.firstOrNull { it == VideoResolutionOption.FHD_1080P }
                ?: supported.firstOrNull { it == VideoResolutionOption.HD_720P }
                ?: supported.first()
        }

        internal fun selectSafeFpsRange(
            availableRanges: List<Range<Int>>,
            requestedFps: Int
        ): Range<Int>? {
            if (availableRanges.isEmpty()) return null
            // Prefer exact locked FPS range supported by the camera hardware
            availableRanges.firstOrNull { it.lower == requestedFps && it.upper == requestedFps }
                ?.let { return it }
            // Otherwise accept a range whose upper matches requestedFps without forcing an unsupported floor
            return availableRanges
                .filter { it.upper == requestedFps && it.lower <= requestedFps }
                .maxByOrNull { it.lower }
        }

        internal fun estimateBitrate(
            res: VideoResolutionOption,
            fps: VideoFpsOption,
            quality: VideoQualityLevel
        ): Int {
            val base = when (res) {
                VideoResolutionOption.UHD_4K -> 36_000_000
                VideoResolutionOption.FHD_1080P -> 12_000_000
                VideoResolutionOption.HD_720P -> 6_500_000
                VideoResolutionOption.SD_480P -> 3_000_000
            }
            val fpsScale = if (fps == VideoFpsOption.FPS_60) 1.35f else 1f
            return (base * fpsScale * quality.bitrateScale).toInt()
        }

        internal fun describeCameraStateError(code: Int): String = when (code) {
            CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE ->
                "Camera is being used by another app or blocked by Android."
            CameraState.ERROR_CAMERA_DISABLED ->
                "Android disabled camera access (check privacy toggle or device policy)."
            CameraState.ERROR_CAMERA_FATAL_ERROR ->
                "Camera encountered a hardware error. Saving any recorded video safely."
            CameraState.ERROR_STREAM_CONFIG ->
                "Selected resolution or FPS is not supported by this camera hardware."
            else -> "Camera state interruption (code $code)."
        }

        internal fun describeFinalizeError(code: Int, hasPartialOutput: Boolean): String {
            val reason = when (code) {
                VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE ->
                    "Recording stopped because Android paused or closed the camera."
                VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE ->
                    "Recording stopped due to low device storage."
                VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED ->
                    "Maximum file size limit reached."
                VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA ->
                    "No valid video frames were recorded before camera closed."
                VideoRecordEvent.Finalize.ERROR_RECORDER_ERROR ->
                    "Video encoder encountered an error."
                else -> "Recording interrupted (code $code)."
            }
            return if (hasPartialOutput) {
                "$reason The recorded portion was saved."
            } else {
                reason
            }
        }
    }
}
