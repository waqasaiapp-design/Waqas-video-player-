package com.example.downloader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.security.OwnerAuthManager
import com.example.security.OwnerAuthState
import com.example.security.OwnerVerifyResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

data class DownloaderUiState(
    val activeTab: DownloaderTab = DownloaderTab.HOME,
    val urlInput: String = "",
    val isResolving: Boolean = false,
    val resolveResult: ResolveResult? = null,
    val browserUrl: String = BrowserUrlHelper.HOME_URL,
    val browserRequestNonce: Long = 0L,
    val browserTitle: String = "",
    val browserProgress: Int = 0,
    val detectedBrowserMedia: List<DownloadableMedia> = emptyList(),
    val selectedFilter: DownloadFilter = DownloadFilter.ALL,
    val autoDownloadEnabled: Boolean = true,
    val snackbarMessage: String? = null,
    // Permanent owner password lock — applies strictly to DownloaderTab.STATUS only.
    val isStatusUnlocked: Boolean = false,
    val isVerifyingStatusPassword: Boolean = false,
    val statusUnlockedAtMs: Long = 0L,
    val statusAuthState: OwnerAuthState = OwnerAuthState()
)

class DownloaderViewModel(
    private val engine: MediaDownloadEngine,
    private val resolver: MediaUrlResolver = MediaUrlResolver(),
    private val statusAuthManager: OwnerAuthManager? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) : ViewModel() {

    private val _uiState = MutableStateFlow(DownloaderUiState())
    val uiState: StateFlow<DownloaderUiState> = _uiState.asStateFlow()

    val tasks: StateFlow<List<DownloadTask>> = engine.tasksFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private var resolveJob: Job? = null
    private val requestCounter = AtomicLong(0L)

    init {
        refreshStatusAuthState()
    }

    fun selectTab(tab: DownloaderTab) {
        val prev = _uiState.value.activeTab
        if (tab != DownloaderTab.STATUS || prev != DownloaderTab.STATUS) {
            lockStatusAccess()
        }
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun refreshStatusAuthState() {
        val mgr = statusAuthManager ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val loaded = mgr.loadState()
            _uiState.update { it.copy(statusAuthState = loaded) }
        }
    }

    suspend fun verifyStatusPassword(candidate: String): OwnerVerifyResult {
        val mgr = statusAuthManager
            ?: return OwnerVerifyResult.InvalidPassword(failedAttempts = 1, lockoutSeconds = 0)
        _uiState.update { it.copy(isVerifyingStatusPassword = true) }
        return try {
            val (result, state) = withContext(Dispatchers.Default) {
                mgr.verifyPassword(candidate)
            }
            if (result is OwnerVerifyResult.Success) {
                val now = clockMs()
                _uiState.update {
                    it.copy(
                        isStatusUnlocked = true,
                        statusUnlockedAtMs = now,
                        statusAuthState = state
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isStatusUnlocked = false,
                        statusUnlockedAtMs = 0L,
                        statusAuthState = state
                    )
                }
            }
            result
        } finally {
            _uiState.update { it.copy(isVerifyingStatusPassword = false) }
        }
    }

    fun lockStatusAccess() {
        val wasUnlocked = _uiState.value.isStatusUnlocked
        _uiState.update {
            it.copy(
                isStatusUnlocked = false,
                statusUnlockedAtMs = 0L
            )
        }
        val mgr = statusAuthManager ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val updated = if (wasUnlocked) mgr.markLocked(clockMs()) else mgr.loadState()
            _uiState.update { it.copy(statusAuthState = updated) }
        }
    }

    fun checkStatusSessionExpiry(nowMs: Long = clockMs()) {
        val state = _uiState.value
        if (state.isStatusUnlocked) {
            val elapsed = nowMs - state.statusUnlockedAtMs
            if (state.statusUnlockedAtMs <= 0L || elapsed >= STATUS_SESSION_TIMEOUT_MS) {
                lockStatusAccess()
            }
        } else {
            refreshStatusAuthState()
        }
    }

    fun updateUrlInput(text: String) {
        _uiState.update { it.copy(urlInput = text) }
    }

    fun handleIncomingSharedLink(rawText: String) {
        val url = MediaUrlResolver.extractSafeHttpUrl(rawText) ?: rawText.trim()
        if (url.isBlank()) return
        lockStatusAccess()
        _uiState.update {
            it.copy(
                activeTab = DownloaderTab.HOME,
                urlInput = url,
                resolveResult = null
            )
        }
        resolveUrl(url)
    }

    fun resolveUrl(explicitUrl: String? = null) {
        val raw = (explicitUrl ?: _uiState.value.urlInput).trim()
        val target = MediaUrlResolver.extractSafeHttpUrl(raw) ?: raw
        if (target.isEmpty()) {
            _uiState.update {
                it.copy(snackbarMessage = "Paste a video or photo link first.")
            }
            return
        }
        resolveJob?.cancel()
        val reqId = requestCounter.incrementAndGet()
        _uiState.update {
            it.copy(
                urlInput = target,
                isResolving = true,
                resolveResult = null
            )
        }
        resolveJob = viewModelScope.launch {
            val result = resolver.resolve(target)
            if (requestCounter.get() != reqId) return@launch
            _uiState.update {
                it.copy(
                    isResolving = false,
                    resolveResult = result
                )
            }
            if (result is ResolveResult.Success && _uiState.value.autoDownloadEnabled && result.items.isNotEmpty()) {
                val bestVideo = result.items.firstOrNull { it.kind == MediaKind.VIDEO }
                val photos = result.items.filter { it.kind == MediaKind.PHOTO }
                val toEnqueue = when {
                    bestVideo != null -> listOf(bestVideo)
                    photos.isNotEmpty() -> photos
                    else -> emptyList()
                }
                if (toEnqueue.isNotEmpty()) {
                    toEnqueue.forEach { engine.enqueue(it) }
                    val msg = when {
                        bestVideo != null -> "Downloading ${bestVideo.platform.displayName} video to Gallery..."
                        photos.size > 1 -> "Downloading ${photos.size} photos to Gallery..."
                        else -> "Downloading photo to Gallery..."
                    }
                    _uiState.update { it.copy(snackbarMessage = msg) }
                }
            }
        }
    }

    fun setAutoDownloadEnabled(enabled: Boolean) {
        _uiState.update { it.copy(autoDownloadEnabled = enabled) }
    }

    fun clearResult() {
        resolveJob?.cancel()
        requestCounter.incrementAndGet()
        _uiState.update { it.copy(urlInput = "", isResolving = false, resolveResult = null) }
    }

    fun openPlatformInBrowser(platform: SocialPlatform) {
        val target = platform.homeUrl.ifBlank { "https://www.instagram.com/" }
        openUrlInBrowser(target)
    }

    fun openUrlInBrowser(url: String) {
        val safeUrl = MediaUrlResolver.extractSafeHttpUrl(url) ?: return
        lockStatusAccess()
        _uiState.update {
            it.copy(
                activeTab = DownloaderTab.BROWSER,
                browserUrl = safeUrl,
                browserRequestNonce = System.nanoTime(),
                detectedBrowserMedia = emptyList()
            )
        }
    }

    fun updateBrowserMeta(url: String, title: String, progress: Int) {
        _uiState.update { state ->
            val changedPage = url.isNotBlank() && url != state.browserUrl
            state.copy(
                browserUrl = url.ifBlank { state.browserUrl },
                browserTitle = title.ifBlank { state.browserTitle },
                browserProgress = progress.coerceIn(0, 100),
                detectedBrowserMedia = if (changedPage) emptyList() else state.detectedBrowserMedia
            )
        }
    }

    fun onBrowserMediaDetected(item: DownloadableMedia) {
        _uiState.update { state ->
            if (state.detectedBrowserMedia.any { it.mediaUrl == item.mediaUrl }) {
                state
            } else {
                val updated = listOf(item) + state.detectedBrowserMedia
                state.copy(detectedBrowserMedia = updated.take(40))
            }
        }
    }

    fun clearDetectedBrowserMedia() {
        _uiState.update { it.copy(detectedBrowserMedia = emptyList()) }
    }

    fun enqueueDownload(item: DownloadableMedia) {
        viewModelScope.launch {
            engine.enqueue(item)
            val label = when (item.kind) {
                MediaKind.PHOTO -> "Photo download started"
                MediaKind.AUDIO -> "Audio download started"
                MediaKind.VIDEO -> "Video download started"
            }
            _uiState.update { it.copy(snackbarMessage = label) }
        }
    }

    fun enqueueAll(items: List<DownloadableMedia>) {
        if (items.isEmpty()) return
        viewModelScope.launch {
            items.forEach { engine.enqueue(it) }
            _uiState.update {
                it.copy(snackbarMessage = "Added ${items.size} items to download queue")
            }
        }
    }

    fun pauseDownload(id: String) = engine.pause(id)
    fun resumeDownload(id: String) = engine.resume(id)
    fun cancelDownload(id: String) = engine.cancel(id)
    fun deleteTask(id: String) = engine.delete(id)
    fun clearFinished() = engine.clearFinished()

    fun selectFilter(filter: DownloadFilter) {
        _uiState.update { it.copy(selectedFilter = filter) }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun showMessage(msg: String) {
        _uiState.update { it.copy(snackbarMessage = msg) }
    }

    class Factory(
        private val engine: MediaDownloadEngine,
        private val resolver: MediaUrlResolver = MediaUrlResolver(),
        private val statusAuthManager: OwnerAuthManager? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return DownloaderViewModel(engine, resolver, statusAuthManager) as T
        }
    }

    companion object {
        const val STATUS_STATE_FILE_NAME = "waqas_status_owner_auth_state.bin"
        const val STATUS_SESSION_TIMEOUT_MS = 5 * 60 * 1000L
    }
}
