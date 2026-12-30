package com.example.camera

import android.app.Application
import android.net.Uri
import androidx.camera.view.PreviewView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.db.AppDao
import com.example.security.OwnerAuthManager
import com.example.security.OwnerAuthState
import com.example.security.OwnerVerifyResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CameraViewModel(
    private val app: Application,
    appDao: AppDao,
    private val onRecordingSavedToLibrary: () -> Unit,
    val ownerAuthManager: OwnerAuthManager = OwnerAuthManager(
        stateFile = OwnerAuthManager.defaultStateFile(app.applicationContext.filesDir)
    )
) : AndroidViewModel(app) {

    private val repository = CameraRepository(app, appDao)
    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    private val _ownerAuthState = MutableStateFlow(OwnerAuthState())
    val ownerAuthState: StateFlow<OwnerAuthState> = _ownerAuthState.asStateFlow()

    val recordings: StateFlow<List<RecordedMediaItem>> = repository.recordings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private var pendingStartWithAudio = false

    val manager: CameraRecorderManager = CameraRecorderManager(app) { event ->
        when (event) {
            is CameraRecorderManager.CameraManagerCallback.CapabilitiesUpdated -> {
                _uiState.update {
                    it.copy(
                        supportedResolutions = event.supportedResolutions,
                        selectedResolution = event.selectedResolution,
                        hasFlashUnit = event.hasFlash,
                        minZoomRatio = event.minZoom,
                        maxZoomRatio = event.maxZoom,
                        zoomRatio = event.zoomRatio,
                        photoCaptureAvailable = event.photoCaptureAvailable
                    )
                }
            }
            is CameraRecorderManager.CameraManagerCallback.RecordingProgress -> {
                _uiState.update {
                    it.copy(
                        recordingState = event.state,
                        elapsedMs = event.elapsedMs,
                        recordedBytes = event.recordedBytes
                    )
                }
            }
            is CameraRecorderManager.CameraManagerCallback.RecordingFinalized -> {
                val msg = when {
                    event.wasRecoveredPartial -> event.errorMessage
                    event.errorMessage != null -> event.errorMessage
                    event.savedUri != null -> "Saved ${event.fileName} to ${_uiState.value.saveLocation.label}"
                    else -> "Recording stopped."
                }
                _uiState.update {
                    it.copy(
                        recordingState = RecordingState.IDLE,
                        elapsedMs = 0L,
                        recordedBytes = 0L,
                        isBackgroundActive = false,
                        noticeMessage = if (event.errorMessage == null || event.wasRecoveredPartial) msg else null,
                        errorMessage = if (event.errorMessage != null && !event.wasRecoveredPartial) msg else null
                    )
                }
                refreshRecordings()
                if (event.savedUri != null) {
                    onRecordingSavedToLibrary()
                }
            }
            is CameraRecorderManager.CameraManagerCallback.PhotoCaptured -> {
                _uiState.update {
                    it.copy(
                        isCapturingPhoto = false,
                        lastCapturedPhotoUri = event.uri?.toString() ?: it.lastCapturedPhotoUri,
                        noticeMessage = if (event.uri != null) "Photo saved to Pictures/$WAQAS_RECORDINGS_FOLDER" else null,
                        errorMessage = event.errorMessage
                    )
                }
            }
            is CameraRecorderManager.CameraManagerCallback.CameraNotice -> {
                _uiState.update { it.copy(noticeMessage = event.message) }
            }
            is CameraRecorderManager.CameraManagerCallback.CameraError -> {
                _uiState.update { it.copy(errorMessage = event.message) }
            }
        }
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _ownerAuthState.value = ownerAuthManager.loadState()
        }
        CameraRecordingService.onStopRequested = {
            stopRecordingFromNotification()
        }
        CameraRecordingService.onServiceReady = { service ->
            if (_uiState.value.recordingState == RecordingState.IDLE) {
                manager.startRecording(service, pendingStartWithAudio)
            }
        }
        CameraRecordingService.onForegroundDenied = { msg ->
            _uiState.update {
                it.copy(
                    recordingState = RecordingState.IDLE,
                    errorMessage = msg
                )
            }
        }
    }

    fun updatePermissions(
        hasCamera: Boolean,
        hasAudio: Boolean,
        hasNotifications: Boolean
    ) {
        _uiState.update {
            it.copy(
                hasCameraPermission = hasCamera,
                hasAudioPermission = hasAudio,
                hasNotificationPermission = hasNotifications,
                micEnabled = if (!hasAudio) false else it.micEnabled
            )
        }
    }

    /**
     * Always locks camera UI access on entry so the fixed owner password is required every time
     * the user opens the Camera / Video Recording section. Does NOT interrupt active recording.
     */
    fun openCameraScreen() {
        viewModelScope.launch(Dispatchers.IO) {
            _ownerAuthState.value = ownerAuthManager.loadState()
        }
        _uiState.update {
            it.copy(
                isScreenOpen = true,
                isUnlocked = false,
                isShowingRecordings = false,
                isBackgroundActive = false
            )
        }
    }

    /**
     * Verifies the fixed owner password strictly for the Camera / Video Recording System.
     * On success, unlocks the recording interface and loads saved recordings.
     */
    suspend fun verifyRecordingPassword(candidate: String): OwnerVerifyResult {
        _uiState.update { it.copy(isVerifyingPassword = true) }
        return try {
            val (result, state) = withContext(Dispatchers.Default) {
                ownerAuthManager.verifyPassword(candidate)
            }
            _ownerAuthState.value = state
            if (result is OwnerVerifyResult.Success) {
                _uiState.update { it.copy(isUnlocked = true) }
                refreshRecordings()
            }
            result
        } finally {
            _uiState.update { it.copy(isVerifyingPassword = false) }
        }
    }

    /**
     * Locks Camera UI access when the user leaves the app or locks the screen.
     * Deliberately leaves any active authorized CameraRecordingService session running.
     */
    fun lockCameraAccess() {
        _uiState.update { it.copy(isUnlocked = false, isShowingRecordings = false) }
        viewModelScope.launch(Dispatchers.IO) {
            _ownerAuthState.value = ownerAuthManager.markLocked()
        }
    }

    fun closeCameraScreen() {
        if (manager.isRecordingActive) {
            _uiState.update {
                it.copy(
                    isScreenOpen = false,
                    isUnlocked = false,
                    isShowingRecordings = false,
                    isBackgroundActive = true,
                    noticeMessage = "CAMERA RECORDING ACTIVE in notification. Tap Stop Recording anytime."
                )
            }
        } else {
            manager.releaseIfIdle()
            _uiState.update {
                it.copy(
                    isScreenOpen = false,
                    isUnlocked = false,
                    isShowingRecordings = false
                )
            }
        }
    }

    fun attachPreview(owner: LifecycleOwner, view: PreviewView) {
        val s = _uiState.value
        if (!s.isUnlocked) return
        manager.attachPreview(
            owner = owner,
            view = view,
            lens = s.lens,
            resolution = s.selectedResolution,
            fps = s.selectedFps,
            quality = s.selectedQualityLevel,
            saveLocation = s.saveLocation,
            torchEnabled = s.torchEnabled
        )
    }

    fun onPreviewStopped() {
        manager.detachPreviewOnly()
    }

    fun switchCamera() {
        val s = _uiState.value
        if (!s.isUnlocked) return
        if (s.recordingState != RecordingState.IDLE) {
            _uiState.update { it.copy(noticeMessage = "Stop recording to switch cameras.") }
            return
        }
        val next = if (s.lens == CameraLensOption.BACK) CameraLensOption.FRONT else CameraLensOption.BACK
        _uiState.update { it.copy(lens = next, torchEnabled = false) }
        rebind()
    }

    fun toggleMic() {
        val s = _uiState.value
        if (!s.isUnlocked) return
        if (s.recordingState != RecordingState.IDLE) {
            _uiState.update { it.copy(noticeMessage = "Microphone setting applies to the next recording.") }
            return
        }
        if (!s.hasAudioPermission && !s.micEnabled) {
            _uiState.update { it.copy(errorMessage = "Allow Microphone permission to record audio.") }
            return
        }
        _uiState.update { it.copy(micEnabled = !it.micEnabled) }
    }

    fun toggleTorch() {
        val s = _uiState.value
        if (!s.isUnlocked) return
        if (!s.hasFlashUnit || s.lens == CameraLensOption.FRONT) {
            _uiState.update { it.copy(noticeMessage = "Flashlight is only available on the rear camera.") }
            return
        }
        val next = !s.torchEnabled
        _uiState.update { it.copy(torchEnabled = next) }
        manager.setTorch(next)
    }

    fun setZoom(ratio: Float) {
        val s = _uiState.value
        if (!s.isUnlocked) return
        val clamped = ratio.coerceIn(s.minZoomRatio, s.maxZoomRatio)
        _uiState.update { it.copy(zoomRatio = clamped) }
        manager.setZoomRatio(clamped)
    }

    fun setResolution(option: VideoResolutionOption) {
        if (!_uiState.value.isUnlocked) return
        _uiState.update { it.copy(selectedResolution = option) }
        rebind()
    }

    fun setFps(option: VideoFpsOption) {
        if (!_uiState.value.isUnlocked) return
        _uiState.update { it.copy(selectedFps = option) }
        rebind()
    }

    fun setQualityLevel(level: VideoQualityLevel) {
        if (!_uiState.value.isUnlocked) return
        _uiState.update { it.copy(selectedQualityLevel = level) }
        rebind()
    }

    fun setSaveLocation(location: RecordingSaveLocation) {
        if (!_uiState.value.isUnlocked) return
        _uiState.update { it.copy(saveLocation = location) }
        rebind()
    }

    private fun rebind() {
        val s = _uiState.value
        if (!s.isUnlocked) return
        manager.rebindWithConfig(
            lens = s.lens,
            resolution = s.selectedResolution,
            fps = s.selectedFps,
            quality = s.selectedQualityLevel,
            saveLocation = s.saveLocation,
            torchEnabled = s.torchEnabled
        )
    }

    fun startRecording() {
        val s = _uiState.value
        if (!s.isUnlocked) return
        if (!s.hasCameraPermission) {
            _uiState.update { it.copy(errorMessage = "Camera permission is required before recording.") }
            return
        }
        if (s.recordingState != RecordingState.IDLE) return

        val withAudio = s.micEnabled && s.hasAudioPermission
        pendingStartWithAudio = withAudio
        CameraRecordingService.start(app, withAudio, s.selectedResolution.shortLabel)
    }

    fun pauseOrResumeRecording() {
        if (!_uiState.value.isUnlocked) return
        when (_uiState.value.recordingState) {
            RecordingState.RECORDING -> manager.pauseRecording()
            RecordingState.PAUSED -> manager.resumeRecording()
            else -> Unit
        }
    }

    fun stopRecording() {
        if (!_uiState.value.isUnlocked) return
        manager.stopRecording()
    }

    private fun stopRecordingFromNotification() {
        // Always allow stopping an active authorized recording from its visible notification.
        manager.stopRecording()
    }

    fun capturePhoto() {
        if (!_uiState.value.isUnlocked) return
        if (!_uiState.value.hasCameraPermission) {
            _uiState.update { it.copy(errorMessage = "Camera permission is required to take a photo.") }
            return
        }
        _uiState.update { it.copy(isCapturingPhoto = true) }
        manager.capturePhoto()
    }

    fun setShowRecordings(show: Boolean) {
        if (!_uiState.value.isUnlocked) return
        _uiState.update { it.copy(isShowingRecordings = show) }
        if (show) refreshRecordings()
    }

    fun refreshRecordings() {
        viewModelScope.launch { repository.refreshRecordings() }
    }

    fun toggleFavorite(item: RecordedMediaItem) {
        if (!_uiState.value.isUnlocked) return
        viewModelScope.launch { repository.toggleFavorite(item) }
    }

    fun renameRecording(item: RecordedMediaItem, newName: String) {
        if (!_uiState.value.isUnlocked) return
        viewModelScope.launch {
            repository.renameRecording(item, newName)
                .onSuccess { finalName ->
                    _uiState.update { it.copy(noticeMessage = "Renamed to $finalName") }
                    onRecordingSavedToLibrary()
                }
                .onFailure { err ->
                    _uiState.update { it.copy(errorMessage = err.message ?: "Rename failed") }
                }
        }
    }

    fun deleteRecording(
        item: RecordedMediaItem,
        onNeedSystemApproval: (Uri, RecordedMediaItem) -> Unit
    ) {
        if (!_uiState.value.isUnlocked) return
        viewModelScope.launch {
            val deleted = repository.deleteDirectlyOrRequireApproval(item)
            if (deleted) {
                _uiState.update { it.copy(noticeMessage = "Deleted ${item.displayName}") }
                onRecordingSavedToLibrary()
            } else {
                onNeedSystemApproval(item.uri, item)
            }
        }
    }

    fun onSystemDeleteCompleted() {
        refreshRecordings()
        onRecordingSavedToLibrary()
        _uiState.update { it.copy(noticeMessage = "Recording deleted") }
    }

    fun clearMessages() {
        _uiState.update { it.copy(noticeMessage = null, errorMessage = null) }
    }

    override fun onCleared() {
        super.onCleared()
        if (!manager.isRecordingActive) {
            manager.releaseIfIdle()
            CameraRecordingService.onStopRequested = null
            CameraRecordingService.onServiceReady = null
            CameraRecordingService.onForegroundDenied = null
        }
    }

    class Factory(
        private val app: Application,
        private val appDao: AppDao,
        private val onRecordingSavedToLibrary: () -> Unit
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return CameraViewModel(app, appDao, onRecordingSavedToLibrary) as T
        }
    }
}
