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
    private var pendingStartInFlight = false

    private val managerListener: (CameraRecorderManager.CameraManagerCallback) -> Unit = { event ->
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
                        photoCaptureAvailable = event.photoCaptureAvailable,
                        isInitializingPreview = false
                    )
                }
            }
            is CameraRecorderManager.CameraManagerCallback.PreviewStateChanged -> {
                _uiState.update {
                    it.copy(
                        isInitializingPreview = event.isInitializing,
                        isPreviewStreaming = if (event.isInitializing) false else it.isPreviewStreaming
                    )
                }
            }
            is CameraRecorderManager.CameraManagerCallback.RecordingProgress -> {
                pendingStartInFlight = false
                _uiState.update {
                    it.copy(
                        recordingState = event.state,
                        elapsedMs = event.elapsedMs,
                        recordedBytes = event.recordedBytes,
                        isBackgroundActive = manager.isBackgroundRecordingActive
                    )
                }
            }
            is CameraRecorderManager.CameraManagerCallback.RecordingFinalized -> {
                pendingStartInFlight = false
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
                pendingStartInFlight = false
                _uiState.update {
                    it.copy(
                        recordingState = if (it.recordingState == RecordingState.PREPARING) RecordingState.IDLE else it.recordingState,
                        isInitializingPreview = false,
                        isBackgroundActive = manager.isBackgroundRecordingActive,
                        errorMessage = event.message
                    )
                }
            }
        }
    }

    val manager: CameraRecorderManager = CameraRecordingService.attachedManager
        ?.takeIf { it.isBackgroundRecordingActive }
        ?.also { existing -> existing.setStateListener(managerListener) }
        ?: CameraRecorderManager(app, managerListener)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _ownerAuthState.value = ownerAuthManager.loadState()
        }
        if (manager.isBackgroundRecordingActive) {
            _uiState.update {
                it.copy(
                    recordingState = manager.recordingState,
                    elapsedMs = manager.lastElapsedMs,
                    recordedBytes = manager.lastBytesRecorded,
                    selectedResolution = manager.currentResolution,
                    isBackgroundActive = true
                )
            }
        }
        CameraRecordingService.onStopRequested = {
            stopRecordingFromNotification()
        }
        CameraRecordingService.onServiceReady = { service, audioAllowed ->
            if (pendingStartInFlight) {
                pendingStartInFlight = false
                if (pendingStartWithAudio && !audioAllowed) {
                    _uiState.update {
                        it.copy(noticeMessage = "Recording video without audio (Android restricted microphone service).")
                    }
                }
                manager.startRecording(
                    withAudio = pendingStartWithAudio && audioAllowed,
                    serviceOwner = service
                )
                _uiState.update {
                    it.copy(isBackgroundActive = manager.isBackgroundRecordingActive)
                }
            }
        }
        CameraRecordingService.onForegroundDenied = { reason ->
            if (pendingStartInFlight) {
                pendingStartInFlight = false
                _uiState.update {
                    it.copy(
                        isBackgroundActive = false,
                        noticeMessage = "Recording in foreground mode ($reason)"
                    )
                }
                manager.startRecording(withAudio = pendingStartWithAudio, serviceOwner = null)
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

    fun openCameraScreen() {
        viewModelScope.launch(Dispatchers.IO) {
            _ownerAuthState.value = ownerAuthManager.loadState()
        }
        val bgRecording = manager.isBackgroundRecordingActive
        _uiState.update {
            it.copy(
                isScreenOpen = true,
                isUnlocked = false,
                isShowingRecordings = false,
                isBackgroundActive = bgRecording,
                recordingState = if (bgRecording) manager.recordingState else it.recordingState,
                elapsedMs = if (bgRecording) manager.lastElapsedMs else it.elapsedMs,
                recordedBytes = if (bgRecording) manager.lastBytesRecorded else it.recordedBytes,
                isPreviewStreaming = false,
                errorMessage = null
            )
        }
    }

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

    fun lockCameraAccess() {
        pendingStartInFlight = false
        val bgRecording = manager.isBackgroundRecordingActive
        _uiState.update {
            it.copy(
                isUnlocked = false,
                isShowingRecordings = false,
                isBackgroundActive = bgRecording,
                isPreviewStreaming = false,
                isInitializingPreview = false
            )
        }
        manager.detachPreviewOnly()
        viewModelScope.launch(Dispatchers.IO) {
            _ownerAuthState.value = ownerAuthManager.markLocked()
        }
    }

    fun closeCameraScreen() {
        pendingStartInFlight = false
        val keepRecordingInBackground = manager.isBackgroundRecordingActive
        if (keepRecordingInBackground) {
            manager.detachPreviewOnly()
        } else {
            manager.releaseAll()
        }
        _uiState.update {
            it.copy(
                isScreenOpen = false,
                isUnlocked = false,
                isShowingRecordings = false,
                isBackgroundActive = keepRecordingInBackground,
                isPreviewStreaming = false,
                isInitializingPreview = false,
                recordingState = if (keepRecordingInBackground) {
                    manager.recordingState
                } else if (it.recordingState == RecordingState.PREPARING) {
                    RecordingState.IDLE
                } else {
                    it.recordingState
                },
                noticeMessage = if (keepRecordingInBackground) {
                    "Recording continues in background. Tap Stop in the notification to save."
                } else {
                    it.noticeMessage
                }
            )
        }
    }

    fun attachPreview(owner: LifecycleOwner, view: PreviewView) {
        val s = _uiState.value
        if (!s.isUnlocked || !s.hasCameraPermission) return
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

    fun onPreviewStreamStateChanged(isStreaming: Boolean) {
        _uiState.update {
            it.copy(
                isPreviewStreaming = isStreaming,
                isInitializingPreview = if (isStreaming) false else it.isInitializingPreview
            )
        }
    }

    fun onPreviewStopped() {
        _uiState.update {
            it.copy(
                isPreviewStreaming = false,
                isInitializingPreview = false,
                isBackgroundActive = manager.isBackgroundRecordingActive
            )
        }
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
        _uiState.update { it.copy(lens = next, torchEnabled = false, errorMessage = null) }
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
        _uiState.update { it.copy(selectedResolution = option, errorMessage = null) }
        rebind()
    }

    fun setFps(option: VideoFpsOption) {
        if (!_uiState.value.isUnlocked) return
        _uiState.update { it.copy(selectedFps = option, errorMessage = null) }
        rebind()
    }

    fun setQualityLevel(level: VideoQualityLevel) {
        if (!_uiState.value.isUnlocked) return
        _uiState.update { it.copy(selectedQualityLevel = level, errorMessage = null) }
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
        if (s.recordingState != RecordingState.IDLE || pendingStartInFlight) return

        val withAudio = s.micEnabled && s.hasAudioPermission
        pendingStartWithAudio = withAudio
        pendingStartInFlight = true
        _uiState.update {
            it.copy(
                recordingState = RecordingState.PREPARING,
                errorMessage = null
            )
        }

        val serviceStarted = CameraRecordingService.start(
            context = app,
            withAudio = withAudio,
            resolutionLabel = s.selectedResolution.shortLabel
        )
        if (!serviceStarted) {
            // Android 14/15/16 blocked startForegroundService; record directly in foreground instead of crashing
            pendingStartInFlight = false
            _uiState.update {
                it.copy(noticeMessage = "Recording in foreground mode.")
            }
            manager.startRecording(withAudio = withAudio)
        }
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
        pendingStartInFlight = false
        manager.stopRecording()
    }

    private fun stopRecordingFromNotification() {
        pendingStartInFlight = false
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
        pendingStartInFlight = false
        CameraRecordingService.onServiceReady = null
        CameraRecordingService.onForegroundDenied = null
        if (manager.isBackgroundRecordingActive) {
            // Keep background/screen-off recording running in CameraRecordingService even if MainActivity exits
            manager.setStateListener(null)
            manager.detachPreviewOnly()
            CameraRecordingService.attachedManager = manager
            val activeMgr = manager
            CameraRecordingService.onStopRequested = { activeMgr.stopRecording() }
        } else {
            CameraRecordingService.onStopRequested = null
            manager.releaseAll()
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
