package com.example.data

import android.net.Uri

enum class MediaTab {
    ALL_VIDEOS,
    CONTINUE_WATCHING,
    RECENT,
    FAVORITES,
    PLAYLISTS
}

enum class MainDestination {
    VIDEOS,
    PHOTOS,
    AUDIO,
    DOWNLOADER,
    CAMERA,
    EDITOR,
    WALLPAPERS,
    FOLDERS,
    SHARE,
    PRIVATE,
    SETTINGS
}

enum class MusicTab {
    ALL_SONGS,
    ARTISTS,
    ALBUMS,
    FOLDERS,
    PLAYLISTS,
    RECENT,
    FAVORITES
}

enum class RepeatModeOption {
    OFF,
    ALL,
    ONE
}

enum class MusicSortField {
    TITLE,
    ARTIST,
    ALBUM,
    DURATION,
    DATE,
    SIZE
}

enum class SortField {
    NAME,
    DATE,
    DURATION,
    SIZE
}

enum class SortDirection {
    ASC,
    DESC
}

enum class PlaybackEngine {
    AUTO,
    MEDIA3,
    LIBVLC
}

enum class DecoderMode {
    AUTO,
    HARDWARE,
    SOFTWARE
}

enum class AspectRatioMode {
    FIT,
    FILL,
    ZOOM_CROP,
    RATIO_16_9,
    RATIO_4_3,
    ORIGINAL
}

enum class AppThemeMode {
    DARK,
    LIGHT,
    SYSTEM
}

enum class AppLanguage(val code: String) {
    ENGLISH("en"),
    URDU("ur")
}

data class SubtitleStyleConfig(
    val sizeSp: Float = 18f,
    val colorHex: Long = 0xFFFFFFFFL,
    val bottomPaddingDp: Float = 48f,
    val delayMs: Long = 0L
)

data class MediaItemModel(
    val id: String,
    val uriString: String,
    val title: String,
    val fileName: String,
    val folderName: String,
    val folderPath: String,
    val mimeType: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateAddedSec: Long,
    val dateModifiedSec: Long,
    val width: Int = 0,
    val height: Int = 0,
    val isVideo: Boolean = true,
    val artist: String = "",
    val album: String = "",
    val albumArtUri: String? = null,
    val lastPositionMs: Long = 0L,
    val lastPlayedAt: Long = 0L,
    val isFavorite: Boolean = false,
    val isPrivate: Boolean = false,
    val playCount: Int = 0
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

    val extension: String
        get() = fileName.substringAfterLast('.', "").uppercase()

    val progressFraction: Float
        get() = if (durationMs > 0L && lastPositionMs > 0L) {
            (lastPositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
}

data class FolderGroup(
    val name: String,
    val path: String,
    val itemCount: Int,
    val totalSizeBytes: Long,
    val latestModifiedSec: Long,
    val thumbnailUri: String?
)

data class MediaDetailsInfo(
    val title: String,
    val fileName: String,
    val uri: String,
    val folder: String,
    val mimeType: String,
    val fileSizeFormatted: String,
    val durationFormatted: String,
    val resolution: String,
    val frameRate: String,
    val bitrate: String,
    val videoCodec: String,
    val audioCodec: String,
    val rotation: String,
    val dateModified: String
)

data class TrackOption(
    val id: String,
    val label: String,
    val language: String,
    val isSelected: Boolean,
    val groupIndex: Int = -1,
    val trackIndex: Int = -1,
    val vlcTrackId: Int = -1
)

data class SubtitleCue(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

data class PlaylistWithCount(
    val id: Long,
    val name: String,
    val createdAt: Long,
    val itemCount: Int,
    val itemUris: List<String>
)

data class AppSettings(
    val defaultEngine: PlaybackEngine = PlaybackEngine.AUTO,
    val decoderMode: DecoderMode = DecoderMode.AUTO,
    val defaultSpeed: Float = 1.0f,
    val gesturesEnabled: Boolean = true,
    val horizontalSeekGestureEnabled: Boolean = true,
    val brightnessGestureEnabled: Boolean = true,
    val volumeGestureEnabled: Boolean = true,
    val doubleTapSeekGestureEnabled: Boolean = true,
    val doubleTapCenterPlayPauseEnabled: Boolean = true,
    val pinchZoomGestureEnabled: Boolean = true,
    val twoFingerSpeedGestureEnabled: Boolean = false,
    val doubleTapSkipSeconds: Int = 10,
    val seekPreviewThumbnailEnabled: Boolean = true,
    val backgroundPlaybackEnabled: Boolean = true,
    val autoPipEnabled: Boolean = true,
    val themeMode: AppThemeMode = AppThemeMode.DARK,
    val language: AppLanguage = AppLanguage.ENGLISH,
    val subtitleStyle: SubtitleStyleConfig = SubtitleStyleConfig(),
    val isGridLayout: Boolean = false,
    val sortField: SortField = SortField.DATE,
    val sortDirection: SortDirection = SortDirection.DESC,
    val volumeBoostPercent: Int = 100,
    val volumeBoostGestureEnabled: Boolean = true,
    val updateRepo: String = ""
)

data class PlayerUiState(
    val currentItem: MediaItemModel? = null,
    val queue: List<MediaItemModel> = emptyList(),
    val currentIndex: Int = -1,
    val activeEngine: PlaybackEngine = PlaybackEngine.MEDIA3,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val isSeekable: Boolean = true,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val aspectRatio: AspectRatioMode = AspectRatioMode.FIT,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val videoTracks: List<TrackOption> = emptyList(),
    val detectedContainerInfo: String? = null,
    val activeDecoderLabel: String = "",
    val diagnosticLog: String = "",
    val isCapturingScreenshot: Boolean = false,
    val isProprietaryWrapperWarning: Boolean = false,
    val audioTracks: List<TrackOption> = emptyList(),
    val subtitleTracks: List<TrackOption> = emptyList(),
    val audioDelayMs: Long = 0L,
    val volumeBoostPercent: Int = 100,
    val isMuted: Boolean = false,
    val audioLimiterActive: Boolean = false,
    val externalSubtitleName: String? = null,
    val externalSubtitleUri: String? = null,
    val activeSubtitleText: String? = null,
    val subtitlesEnabled: Boolean = true,
    val errorMessage: String? = null,
    val statusNotice: String? = null,
    val sleepTimerRemainingSec: Int = 0,
    val isAudioOnlyMode: Boolean = false,
    val isFloatingMiniMode: Boolean = false,
    val isPlayerScreenOpen: Boolean = false,
    val isFullMusicPlayerOpen: Boolean = false,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatModeOption = RepeatModeOption.OFF
)
