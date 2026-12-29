package com.example.downloader

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.db.AppDao
import com.example.data.db.DownloadEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DownloaderUiState(
    val selectedTab: DownloaderTab = DownloaderTab.HOME,
    val urlInput: String = "",
    val isInspecting: Boolean = false,
    val inspectionResult: LinkInspectionResult? = null,
    val selectedFormatId: String? = null,
    val customFileName: String = "",
    val selectedSaveLocation: DownloadSaveLocation = DownloadSaveLocation.MOVIES,
    val settings: DownloadSettings = DownloadSettings(),
    val pendingDelete: DownloadEntity? = null,
    val toastMessage: String? = null
)

class DownloaderViewModel(
    private val app: Application,
    private val dao: AppDao,
    private val onLibraryRefreshNeeded: () -> Unit
) : ViewModel() {

    val engine = VideoDownloadEngine(app, dao, onLibraryRefreshNeeded)

    private val _uiState = MutableStateFlow(DownloaderUiState())
    val uiState: StateFlow<DownloaderUiState> = _uiState.asStateFlow()

    val downloads: StateFlow<List<DownloadEntity>> = dao.observeDownloads()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val storageStatus: StateFlow<StorageStatus> = engine.storageStatus

    init {
        engine.onDownloadCompleted = { completed ->
            val folder = if (completed.saveLocation == DownloadSaveLocation.MOVIES.name) {
                "Movies/WAQAS VIDEO DOWNLOADS"
            } else {
                "Downloads/WAQAS VIDEO DOWNLOADS"
            }
            showToast("Saved to $folder: ${completed.fileName}")
        }
        viewModelScope.launch {
            downloads.collect { list ->
                engine.syncQueue(list)
            }
        }
    }

    fun handleSharedText(rawSharedText: String) {
        val extracted = LinkInspector.extractNormalizedUrl(rawSharedText)
        if (extracted.isBlank()) return
        _uiState.update {
            it.copy(
                selectedTab = DownloaderTab.HOME,
                urlInput = extracted,
                inspectionResult = null
            )
        }
        analyzeUrl()
    }

    fun selectTab(tab: DownloaderTab) {
        engine.refreshStorage()
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun updateUrlInput(url: String) {
        _uiState.update {
            it.copy(
                urlInput = url,
                inspectionResult = if (url.isBlank()) null else it.inspectionResult
            )
        }
    }

    fun updateCustomFileName(name: String) {
        _uiState.update { it.copy(customFileName = name) }
    }

    fun selectSaveLocation(loc: DownloadSaveLocation) {
        _uiState.update { it.copy(selectedSaveLocation = loc) }
    }

    fun selectFormat(id: String) {
        _uiState.update { state ->
            val downloadable = state.inspectionResult as? LinkInspectionResult.Downloadable
            val picked = downloadable?.options?.firstOrNull { it.id == id }
            val updatedName = if (picked != null && state.customFileName.isNotBlank()) {
                val base = state.customFileName.substringBeforeLast('.')
                "$base.${picked.formatLabel.lowercase()}"
            } else {
                state.customFileName
            }
            state.copy(selectedFormatId = id, customFileName = updatedName)
        }
    }

    fun analyzeUrl() {
        val url = _uiState.value.urlInput.trim()
        if (url.isBlank()) {
            showToast("Paste a video or audio link first")
            return
        }
        _uiState.update { it.copy(isInspecting = true, inspectionResult = null) }
        viewModelScope.launch {
            val result = LinkInspector.inspectUrl(url)
            _uiState.update { state ->
                when (result) {
                    is LinkInspectionResult.Downloadable -> state.copy(
                        isInspecting = false,
                        inspectionResult = result,
                        selectedFormatId = result.options.firstOrNull()?.id,
                        customFileName = result.suggestedFileName
                    )
                    else -> state.copy(
                        isInspecting = false,
                        inspectionResult = result
                    )
                }
            }
        }
    }

    fun startSelectedDownload() {
        val state = _uiState.value
        val result = state.inspectionResult as? LinkInspectionResult.Downloadable ?: return
        val option = result.options.firstOrNull { it.id == state.selectedFormatId }
            ?: result.options.firstOrNull()
            ?: return
        val fileName = state.customFileName.ifBlank { result.suggestedFileName }
        engine.maxConcurrent = state.settings.maxConcurrentDownloads
        engine.autoScanToLibrary = state.settings.autoScanToLibrary
        engine.enqueue(
            option = option,
            platform = result.platform,
            originalPageUrl = result.originalUrl,
            fileName = fileName,
            saveLocation = state.selectedSaveLocation
        ).onSuccess {
            _uiState.update {
                it.copy(
                    inspectionResult = null,
                    urlInput = "",
                    customFileName = "",
                    selectedTab = DownloaderTab.ACTIVE,
                    toastMessage = "Queued for download: $fileName"
                )
            }
        }.onFailure { err ->
            showToast(err.localizedMessage ?: "Cannot start download")
        }
    }

    fun dismissInspection() {
        _uiState.update { it.copy(inspectionResult = null) }
    }

    fun pauseDownload(id: String) = engine.pause(id)
    fun resumeDownload(id: String) = engine.resume(id)
    fun retryDownload(id: String) = engine.retry(id)
    fun cancelDownload(id: String) = engine.cancel(id)

    fun requestDelete(entity: DownloadEntity) {
        _uiState.update { it.copy(pendingDelete = entity) }
    }

    fun dismissDelete() {
        _uiState.update { it.copy(pendingDelete = null) }
    }

    fun confirmDelete(deleteFileToo: Boolean) {
        val target = _uiState.value.pendingDelete ?: return
        _uiState.update { it.copy(pendingDelete = null) }
        engine.deleteRecordAndFile(target, deleteFileToo)
        showToast(if (deleteFileToo) "Download and file deleted" else "Removed from history")
    }

    fun clearFinishedHistory() {
        viewModelScope.launch {
            dao.clearFinishedDownloads()
            showToast("Finished history cleared")
        }
    }

    fun updateSettings(settings: DownloadSettings) {
        engine.maxConcurrent = settings.maxConcurrentDownloads
        engine.autoScanToLibrary = settings.autoScanToLibrary
        _uiState.update {
            it.copy(
                settings = settings,
                selectedSaveLocation = settings.defaultLocation
            )
        }
    }

    fun showToast(msg: String) {
        _uiState.update { it.copy(toastMessage = msg) }
    }

    fun clearToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    class Factory(
        private val app: Application,
        private val dao: AppDao,
        private val onLibraryRefreshNeeded: () -> Unit
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return DownloaderViewModel(app, dao, onLibraryRefreshNeeded) as T
        }
    }
}
