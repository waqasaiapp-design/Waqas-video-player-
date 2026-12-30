package com.example.downloader

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DownloaderUiState(
    val activeTab: DownloaderTab = DownloaderTab.HOME,
    val urlInput: String = "",
    val selectedPlatformHint: DownloadPlatform? = null,
    val preferPhotoMode: Boolean = false,
    val detectedPlatform: DownloadPlatform = DownloadPlatform.OTHER,
    val isCheckingLink: Boolean = false,
    val inspectionResult: LinkInspectionResult? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

class DownloaderViewModel(
    application: Application,
    private val engine: MediaDownloadEngine,
    private val preferences: DownloaderPreferences
) : AndroidViewModel(application) {

    private val appContext = application.applicationContext

    private val _uiState = MutableStateFlow(DownloaderUiState())
    val uiState: StateFlow<DownloaderUiState> = _uiState.asStateFlow()

    val downloads: StateFlow<List<DownloadRecord>> = engine.downloadsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val settings: StateFlow<DownloaderSettings> = preferences.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, DownloaderSettings())

    fun selectTab(tab: DownloaderTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun selectPlatformCard(platform: DownloadPlatform) {
        val isPhoto = platform == DownloadPlatform.INSTAGRAM_PHOTO
        _uiState.update {
            it.copy(
                selectedPlatformHint = platform,
                preferPhotoMode = isPhoto,
                detectedPlatform = if (it.urlInput.isBlank()) platform else LinkAnalyzer.detectPlatform(
                    LinkAnalyzer.normalizeUrl(it.urlInput) ?: it.urlInput,
                    isPhoto
                ),
                inspectionResult = null,
                errorMessage = null
            )
        }
    }

    fun updateUrlInput(raw: String, autoOpenHome: Boolean = false) {
        val normalized = LinkAnalyzer.normalizeUrl(raw)
        val isPhoto = _uiState.value.preferPhotoMode
        val detected = if (normalized != null) {
            LinkAnalyzer.detectPlatform(normalized, isPhoto)
        } else if (raw.isBlank()) {
            _uiState.value.selectedPlatformHint ?: DownloadPlatform.OTHER
        } else {
            DownloadPlatform.OTHER
        }
        _uiState.update {
            it.copy(
                activeTab = if (autoOpenHome) DownloaderTab.HOME else it.activeTab,
                urlInput = raw,
                detectedPlatform = detected,
                inspectionResult = null,
                errorMessage = null
            )
        }
    }

    fun clearInput() {
        _uiState.update {
            it.copy(
                urlInput = "",
                detectedPlatform = DownloadPlatform.OTHER,
                selectedPlatformHint = null,
                preferPhotoMode = false,
                inspectionResult = null,
                errorMessage = null
            )
        }
    }

    fun checkLink() {
        val raw = _uiState.value.urlInput.trim()
        if (raw.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Please paste a video or photo link first.") }
            return
        }
        val photoMode = _uiState.value.preferPhotoMode
        viewModelScope.launch {
            _uiState.update {
                it.copy(isCheckingLink = true, inspectionResult = null, errorMessage = null, statusMessage = null)
            }
            val result = LinkAnalyzer.inspectLink(rawInput = raw, preferPhotoMode = photoMode)
            _uiState.update {
                it.copy(
                    isCheckingLink = false,
                    detectedPlatform = result.platform,
                    inspectionResult = result,
                    errorMessage = if (!result.canDownloadDirectly) result.message else null
                )
            }
        }
    }

    fun startDownloadFromPreview() {
        val preview = _uiState.value.inspectionResult
        if (preview == null) {
            _uiState.update { it.copy(errorMessage = "Tap Check Link first to verify this URL.") }
            return
        }
        if (!preview.canDownloadDirectly) {
            _uiState.update { it.copy(errorMessage = preview.message) }
            return
        }
        viewModelScope.launch {
            engine.enqueueDownload(preview, startImmediately = true)
                .onSuccess { record ->
                    DownloadCenterService.startIfNeeded(appContext)
                    _uiState.update {
                        it.copy(
                            activeTab = DownloaderTab.ACTIVE,
                            statusMessage = "Started downloading ${record.fileName}",
                            errorMessage = null
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(errorMessage = err.message ?: "Unable to start download.") }
                }
        }
    }

    fun pauseDownload(id: String) {
        engine.pauseDownload(id)
        _uiState.update { it.copy(statusMessage = "Pausing download…") }
    }

    fun resumeDownload(id: String) {
        viewModelScope.launch {
            engine.resumeDownload(id)
                .onSuccess {
                    DownloadCenterService.startIfNeeded(appContext)
                    _uiState.update { it.copy(statusMessage = "Resuming download…") }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(errorMessage = err.message ?: "Unable to resume.") }
                }
        }
    }

    fun cancelDownload(id: String) {
        engine.cancelDownload(id)
        _uiState.update { it.copy(statusMessage = "Download cancelled.") }
    }

    fun retryDownload(id: String) {
        viewModelScope.launch {
            engine.retryDownload(id)
                .onSuccess {
                    DownloadCenterService.startIfNeeded(appContext)
                    _uiState.update { it.copy(statusMessage = "Retrying download…") }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(errorMessage = err.message ?: "Retry failed.") }
                }
        }
    }

    fun deleteDownload(id: String, deleteFile: Boolean = true) {
        viewModelScope.launch {
            engine.deleteDownload(id, deleteFile)
            _uiState.update {
                it.copy(statusMessage = if (deleteFile) "Removed record and file." else "Removed from history.")
            }
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            engine.clearFinishedHistory()
            _uiState.update { it.copy(statusMessage = "Download history cleared.") }
        }
    }

    fun openOfficialAppOrBrowser(url: String, packageName: String?) {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
        if (!packageName.isNullOrBlank()) {
            val appIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage(packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { appContext.startActivity(appIntent); true }.getOrDefault(false)) return
        }
        val browserIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { appContext.startActivity(browserIntent) }
            .onFailure { _uiState.update { s -> s.copy(errorMessage = "No app available to open this link.") } }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch { preferences.setWifiOnly(enabled) }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch { preferences.setNotificationsEnabled(enabled) }
    }

    fun setAutoRefreshGallery(enabled: Boolean) {
        viewModelScope.launch { preferences.setAutoRefreshGallery(enabled) }
    }

    fun setMaxConcurrent(count: Int) {
        viewModelScope.launch { preferences.setMaxConcurrent(count) }
    }

    fun clearMessages() {
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    class Factory(
        private val application: Application,
        private val engine: MediaDownloadEngine,
        private val preferences: DownloaderPreferences
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return DownloaderViewModel(application, engine, preferences) as T
        }
    }
}
