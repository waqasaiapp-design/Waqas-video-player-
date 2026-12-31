package com.example.camera

import android.net.Uri
import android.os.Environment
import androidx.camera.video.Quality

const val WAQAS_RECORDINGS_FOLDER = "WAQAS VIDEO RECORDINGS"

enum class CameraLensOption {
    BACK,
    FRONT
}

enum class RecordingState {
    IDLE,
    PREPARING,
    RECORDING,
    PAUSED,
    FINALIZING
}

enum class VideoResolutionOption(
    val quality: Quality,
    val label: String,
    val shortLabel: String
) {
    UHD_4K(Quality.UHD, "4K Ultra HD (2160p)", "4K"),
    FHD_1080P(Quality.FHD, "Full HD (1080p)", "1080p"),
    HD_720P(Quality.HD, "HD (720p)", "720p"),
    SD_480P(Quality.SD, "SD (480p)", "480p")
}

enum class VideoFpsOption(val fps: Int, val label: String) {
    FPS_24(24, "24 fps"),
    FPS_30(30, "30 fps"),
    FPS_60(60, "60 fps")
}

enum class VideoQualityLevel(val label: String, val description: String, val bitrateScale: Float) {
    STANDARD("Standard", "Balanced size & clarity", 0.65f),
    HIGH("High", "Recommended sharp video", 1.0f),
    MAXIMUM("Maximum", "Highest bitrate & detail", 1.35f)
}

enum class RecordingSaveLocation(val label: String, val relativePath: String) {
    MOVIES("Movies/WAQAS VIDEO RECORDINGS", "${Environment.DIRECTORY_MOVIES}/$WAQAS_RECORDINGS_FOLDER"),
    DCIM("DCIM/WAQAS VIDEO RECORDINGS", "${Environment.DIRECTORY_DCIM}/$WAQAS_RECORDINGS_FOLDER"),
    DOWNLOADS("Downloads/WAQAS VIDEO RECORDINGS", "${Environment.DIRECTORY_DOWNLOADS}/$WAQAS_RECORDINGS_FOLDER")
}

data class RecordedMediaItem(
    val id: Long,
    val uriString: String,
    val displayName: String,
    val title: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val dateAddedSec: Long,
    val mimeType: String,
    val folderPath: String,
    val isFavorite: Boolean = false
) {
    val uri: Uri get() = Uri.parse(uriString)

    val resolutionLabel: String
        get() = when {
            width >= 3800 || height >= 2100 -> "4K"
            width >= 2500 || height >= 1400 -> "2K"
            width >= 1900 || height >= 1000 -> "1080p"
            width >= 1200 || height >= 700 -> "720p"
            width >= 800 || height >= 480 -> "480p"
            width > 0 && height > 0 -> "${width}×${height}"
            else -> ""
        }
}

data class CameraUiState(
    val hasCameraPermission: Boolean = false,
    val hasAudioPermission: Boolean = false,
    val hasNotificationPermission: Boolean = true,
    val lens: CameraLensOption = CameraLensOption.BACK,
    val recordingState: RecordingState = RecordingState.IDLE,
    val elapsedMs: Long = 0L,
    val recordedBytes: Long = 0L,
    val micEnabled: Boolean = true,
    val torchEnabled: Boolean = false,
    val hasFlashUnit: Boolean = false,
    val zoomRatio: Float = 1f,
    val minZoomRatio: Float = 1f,
    val maxZoomRatio: Float = 1f,
    val supportedResolutions: List<VideoResolutionOption> = listOf(
        VideoResolutionOption.HD_720P,
        VideoResolutionOption.FHD_1080P
    ),
    val selectedResolution: VideoResolutionOption = VideoResolutionOption.FHD_1080P,
    val selectedFps: VideoFpsOption = VideoFpsOption.FPS_30,
    val selectedQualityLevel: VideoQualityLevel = VideoQualityLevel.HIGH,
    val saveLocation: RecordingSaveLocation = RecordingSaveLocation.MOVIES,
    val photoCaptureAvailable: Boolean = true,
    val isCapturingPhoto: Boolean = false,
    val lastCapturedPhotoUri: String? = null,
    val isShowingRecordings: Boolean = false,
    val isBackgroundActive: Boolean = false,
    val isInitializingPreview: Boolean = false,
    val isPreviewStreaming: Boolean = false,
    val noticeMessage: String? = null,
    val errorMessage: String? = null,
    val isScreenOpen: Boolean = false,
    val isUnlocked: Boolean = false,
    val isVerifyingPassword: Boolean = false
)
