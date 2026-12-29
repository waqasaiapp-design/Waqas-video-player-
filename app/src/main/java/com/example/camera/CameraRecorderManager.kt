package com.example.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Range
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Native CameraX 1.5.0 video & photo capture controller.
 *
 * Supports:
 * - Front / back camera switching
 * - Real device-supported resolutions (480p SD, 720p HD, 1080p FHD, 4K UHD)
 * - Target FPS hints via Camera2Interop where hardware supports it
 * - Torch / flash toggle & smooth zoom control
 * - Simultaneous photo capture (falls back cleanly if device forbids Preview+Video+Image)
 * - Real Pause / Resume / Stop via CameraX Recording
 * - Transparent foreground-service binding so user-started recording may continue on Home press
 *   whenever Android OS permits continued camera access.
 */
class CameraRecorderManager(
    private val context: Context,
    private val onStateUpdate: (CameraManagerCallback) -> Unit
) {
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
    private var isBoundToService: Boolean = false
    private var lastRecordingName: String = ""
    private var lastNotifiedSecond: Long = -1L

    private var configLens = CameraLensOption.BACK
    private var configResolution = VideoResolutionOption.FHD_1080P
    private var configFps = VideoFpsOption.FPS_30
    private var configQuality = VideoQualityLevel.HIGH
    private var configLocation = RecordingSaveLocation.MOVIES
    private var configTorch = false

    val isRecordingActive: Boolean
        get() = activeRecording != null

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
        currentUiOwner = owner
        previewView = view
        configLens = lens
        configResolution = resolution
        configFps = fps
        configQuality = quality
        configLocation = saveLocation
        configTorch = torchEnabled

        if (isRecordingActive && isBoundToService) {
            // Keep VideoCapture alive on the service lifecycle; simply attach surface if possible
            preview?.surfaceProvider = view.surfaceProvider
            return
        }

        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            runCatching {
                cameraProvider = future.get()
                bindCameraUseCases(owner)
            }.onFailure { e ->
                onStateUpdate(
                    CameraManagerCallback.CameraError(
                        "Unable to open camera: ${e.message ?: "unknown error"}"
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
        if (cameraProvider != null) {
            bindCameraUseCases(owner)
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bindCameraUseCases(owner: LifecycleOwner, keepServiceBinding: Boolean = false) {
        val provider = cameraProvider ?: return
        val selector = if (configLens == CameraLensOption.FRONT) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }

        if (!provider.hasCamera(selector)) {
            onStateUpdate(
                CameraManagerCallback.CameraError(
                    "Selected ${configLens.name.lowercase()} camera is not available on this device."
                )
            )
            return
        }

        provider.unbindAll()

        // Detect exact device-supported qualities for the selected lens
        val cameraInfo = runCatching {
            val tempCamera = provider.bindToLifecycle(owner, selector)
            val info = tempCamera.cameraInfo
            provider.unbindAll()
            info
        }.getOrNull()

        val rawQualities = cameraInfo?.let { QualitySelector.getSupportedQualities(it) }.orEmpty()
        val supported = VideoResolutionOption.entries.filter { option ->
            rawQualities.contains(option.quality)
        }.ifEmpty {
            listOf(VideoResolutionOption.HD_720P, VideoResolutionOption.SD_480P)
        }

        val resolvedResolution = if (supported.contains(configResolution)) {
            configResolution
        } else {
            supported.firstOrNull { it == VideoResolutionOption.FHD_1080P }
                ?: supported.firstOrNull { it == VideoResolutionOption.HD_720P }
                ?: supported.first()
        }
        configResolution = resolvedResolution

        val qualitySelector = QualitySelector.fromOrderedList(
            listOf(resolvedResolution.quality),
            FallbackStrategy.lowerQualityOrHigherThan(resolvedResolution.quality)
        )

        val recorderBuilder = Recorder.Builder()
            .setQualitySelector(qualitySelector)
            .setExecutor(ContextCompat.getMainExecutor(context))

        val targetBitrate = estimateBitrate(resolvedResolution, configFps, configQuality)
        if (targetBitrate > 0) {
            recorderBuilder.setTargetVideoEncodingBitRate(targetBitrate)
        }

        val recorder = recorderBuilder.build()

        val videoBuilder = VideoCapture.Builder(recorder)
        Camera2Interop.Extender(videoBuilder).setCaptureRequestOption(
            CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
            Range(configFps.fps.coerceAtMost(30), configFps.fps)
        )
        val builtVideo = videoBuilder.build()

        val previewBuilder = Preview.Builder()
        val builtPreview = previewBuilder.build().apply {
            previewView?.let { setSurfaceProvider(it.surfaceProvider) }
        }

        val builtImage = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()

        var photoAvailable = true
        val camera = runCatching {
            provider.bindToLifecycle(owner, selector, builtPreview, builtVideo, builtImage)
        }.getOrElse {
            // Fallback for devices that don't support Preview + VideoCapture + ImageCapture together
            photoAvailable = false
            runCatching {
                provider.unbindAll()
                provider.bindToLifecycle(owner, selector, builtPreview, builtVideo)
            }.getOrElse { err ->
                onStateUpdate(
                    CameraManagerCallback.CameraError(
                        "Camera initialization failed: ${err.message ?: "unsupported configuration"}"
                    )
                )
                return
            }
        }

        activeCamera = camera
        preview = builtPreview
        videoCapture = builtVideo
        imageCapture = if (photoAvailable) builtImage else null
        isBoundToService = keepServiceBinding

        // Apply flash/torch safely
        val hasFlash = camera.cameraInfo.hasFlashUnit()
        if (hasFlash && configTorch && configLens == CameraLensOption.BACK) {
            camera.cameraControl.enableTorch(true)
        }

        val zoomState = camera.cameraInfo.zoomState.value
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

        observeCameraState(camera)
    }

    private fun observeCameraState(camera: Camera) {
        val owner = if (isBoundToService) {
            CameraRecordingService.activeService.value ?: currentUiOwner
        } else {
            currentUiOwner
        } ?: return

        camera.cameraInfo.cameraState.observe(owner) { state ->
            val err = state.error ?: return@observe
            val msg = when (err.code) {
                CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE ->
                    "Camera is being used by another app or blocked by Android."
                CameraState.ERROR_CAMERA_DISABLED ->
                    "Android disabled camera access (for example, privacy toggle or background/screen-off restriction)."
                CameraState.ERROR_CAMERA_FATAL_ERROR ->
                    "Camera encountered a hardware error. Saving any recorded video safely."
                CameraState.ERROR_STREAM_CONFIG ->
                    "Selected resolution or FPS is not supported by this camera hardware."
                else -> "Camera state interruption (code ${err.code})."
            }
            if (isRecordingActive) {
                onStateUpdate(CameraManagerCallback.CameraNotice(msg))
            } else {
                onStateUpdate(CameraManagerCallback.CameraError(msg))
            }
        }
    }

    /**
     * Starts user-initiated recording bound to the transparent CameraRecordingService lifecycle
     * so recording may continue if the user presses Home (subject to Android OS rules).
     */
    @SuppressLint("MissingPermission")
    fun startRecording(
        serviceOwner: CameraRecordingService,
        withAudio: Boolean
    ) {
        if (isRecordingActive) return

        val hasCam = ContextCompat.checkSelfPermission(
            context, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCam) {
            onStateUpdate(CameraManagerCallback.CameraError("Camera permission is required to record."))
            return
        }

        // Rebind to the transparent foreground service lifecycle so pressing Home doesn't immediately tear down CameraX
        bindCameraUseCases(serviceOwner, keepServiceBinding = true)

        val capture = videoCapture ?: run {
            onStateUpdate(CameraManagerCallback.CameraError("Video capture is not ready yet."))
            return
        }

        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "WAQAS_${configResolution.shortLabel}_$timestamp.mp4"
        lastRecordingName = fileName
        lastNotifiedSecond = -1L

        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, configLocation.relativePath)
            }
        }

        val outputOptions = MediaStoreOutputOptions.Builder(
            context.contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(contentValues).build()

        var pending = capture.output.prepareRecording(context, outputOptions)
        val hasMicPerm = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (withAudio && hasMicPerm) {
            pending = pending.withAudioEnabled()
        }

        runCatching {
            activeRecording = pending.start(ContextCompat.getMainExecutor(context)) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> {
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
                        activeRecording = null
                        val outputUri = event.outputResults.outputUri.takeIf { it != Uri.EMPTY }
                        val hasError = event.hasError()
                        val errMsg = if (hasError) {
                            describeFinalizeError(event.error, outputUri != null)
                        } else null
                        val recoveredPartial = hasError && outputUri != null

                        if (outputUri != null && outputUri.scheme == "file" && outputUri.path != null) {
                            MediaScannerConnection.scanFile(
                                context,
                                arrayOf(outputUri.path!!),
                                arrayOf("video/mp4"),
                                null
                            )
                        }

                        onStateUpdate(
                            CameraManagerCallback.RecordingFinalized(
                                savedUri = outputUri,
                                fileName = lastRecordingName,
                                errorMessage = errMsg,
                                wasRecoveredPartial = recoveredPartial
                            )
                        )

                        // Safely rebind back to UI lifecycle if still visible
                        CameraRecordingService.stop(context)
                        isBoundToService = false
                        currentUiOwner?.let { uiOwner ->
                            bindCameraUseCases(uiOwner, keepServiceBinding = false)
                        }
                    }
                }
            }
        }.onFailure { err ->
            activeRecording = null
            CameraRecordingService.stop(context)
            onStateUpdate(
                CameraManagerCallback.CameraError(
                    "Could not start recording: ${err.message ?: "unknown error"}"
                )
            )
        }
    }

    fun pauseRecording() {
        runCatching { activeRecording?.pause() }
    }

    fun resumeRecording() {
        runCatching { activeRecording?.resume() }
    }

    fun stopRecording() {
        val rec = activeRecording ?: run {
            CameraRecordingService.stop(context)
            return
        }
        onStateUpdate(
            CameraManagerCallback.RecordingProgress(
                state = RecordingState.FINALIZING,
                elapsedMs = lastNotifiedSecond.coerceAtLeast(0L) * 1000L,
                recordedBytes = 0L
            )
        )
        runCatching { rec.stop() }
    }

    fun capturePhoto() {
        val capture = imageCapture ?: run {
            onStateUpdate(
                CameraManagerCallback.CameraNotice("Simultaneous photo capture is not supported by this camera mode.")
            )
            return
        }
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "WAQAS_IMG_$timestamp.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/$WAQAS_RECORDINGS_FOLDER"
                )
            }
        }
        val options = ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values
        ).build()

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
    }

    fun setTorch(enabled: Boolean) {
        configTorch = enabled
        val cam = activeCamera ?: return
        if (cam.cameraInfo.hasFlashUnit()) {
            cam.cameraControl.enableTorch(enabled)
        }
    }

    fun setZoomRatio(ratio: Float) {
        val cam = activeCamera ?: return
        val state = cam.cameraInfo.zoomState.value ?: return
        val clamped = ratio.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        cam.cameraControl.setZoomRatio(clamped)
    }

    fun detachPreviewOnly() {
        if (isRecordingActive && isBoundToService) {
            // Keep VideoCapture running in the foreground service when user presses Home
            preview?.surfaceProvider = null
        } else {
            runCatching { cameraProvider?.unbindAll() }
            activeCamera = null
        }
    }

    fun releaseIfIdle() {
        if (!isRecordingActive) {
            runCatching { cameraProvider?.unbindAll() }
            activeCamera = null
        }
    }

    private fun estimateBitrate(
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

    private fun describeFinalizeError(code: Int, hasPartialOutput: Boolean): String {
        val reason = when (code) {
            VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE ->
                "Recording stopped because Android paused or blocked camera access (for example, background or screen-off policy)."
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
            "$reason The recorded portion was finalized and saved."
        } else {
            reason
        }
    }
}
