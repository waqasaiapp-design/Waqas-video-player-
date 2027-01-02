package com.example.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.AppLanguage
import com.example.data.AppSettings
import com.example.data.AppThemeMode
import com.example.data.DecoderMode
import com.example.data.FolderGroup
import com.example.data.MainDestination
import com.example.data.MediaDetailsInfo
import com.example.data.MediaItemModel
import com.example.data.MediaRepository
import com.example.data.MediaTab
import com.example.data.PlaybackEngine
import com.example.data.PlayerUiState
import com.example.data.PlaylistWithCount
import com.example.data.SettingsDataStore
import com.example.data.SortDirection
import com.example.data.SortField
import com.example.data.SubtitleStyleConfig
import com.example.player.PlaybackController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LibraryUiState(
    val destination: MainDestination = MainDestination.VIDEOS,
    val selectedTab: MediaTab = MediaTab.ALL_VIDEOS,
    val selectedFolder: FolderGroup? = null,
    val selectedPlaylist: PlaylistWithCount? = null,
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val hasMediaPermission: Boolean = false,
    val isPrivateUnlocked: Boolean = false,
    val toastMessage: String? = null,
    val infoDialogDetails: MediaDetailsInfo? = null,
    val activeItemForDialog: MediaItemModel? = null,
    val showSortSheet: Boolean = false,
    val showRenameDialog: Boolean = false,
    val showDeleteDialog: Boolean = false,
    val showCreatePlaylistDialog: Boolean = false,
    val showAddToPlaylistDialog: Boolean = false,
    val showInfoDialog: Boolean = false
)

class MainViewModel(
    private val repository: MediaRepository,
    private val settingsStore: SettingsDataStore,
    val playbackController: PlaybackController
) : ViewModel() {

    private val _uiState = MutableStateFlow(LibraryUiState())
    val uiState: StateFlow<LibraryUiState> = _uiState.asStateFlow()

    val settings: StateFlow<AppSettings> = settingsStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())

    val hasPin: StateFlow<Boolean> = settingsStore.hasPinFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val isScanning: StateFlow<Boolean> = repository.isScanning
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val playerState: StateFlow<PlayerUiState> = playbackController.uiState

    val allVideos: StateFlow<List<MediaItemModel>> =
        combine(repository.allVideosFlow, settings, _uiState) { videos, cfg, ui ->
            val publicVideos = videos.filter { !it.isPrivate }
            val filtered = if (ui.searchQuery.isBlank()) {
                publicVideos
            } else {
                val q = ui.searchQuery.trim()
                publicVideos.filter {
                    it.title.contains(q, ignoreCase = true) ||
                        it.fileName.contains(q, ignoreCase = true) ||
                        it.folderName.contains(q, ignoreCase = true)
                }
            }
            sortMedia(filtered, cfg.sortField, cfg.sortDirection)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val privateVideos: StateFlow<List<MediaItemModel>> =
        combine(repository.allVideosFlow, settings) { videos, cfg ->
            sortMedia(videos.filter { it.isPrivate }, cfg.sortField, cfg.sortDirection)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val continueWatching: StateFlow<List<MediaItemModel>> =
        repository.allVideosFlow.map { videos ->
            videos.filter { !it.isPrivate && it.lastPositionMs > 3_000L && (it.durationMs == 0L || it.lastPositionMs < it.durationMs - 5_000L) }
                .sortedByDescending { it.lastPlayedAt }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentVideos: StateFlow<List<MediaItemModel>> =
        repository.allVideosFlow.map { videos ->
            videos.filter { !it.isPrivate && it.lastPlayedAt > 0L }
                .sortedByDescending { it.lastPlayedAt }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val favoriteVideos: StateFlow<List<MediaItemModel>> =
        repository.allVideosFlow.map { videos ->
            videos.filter { !it.isPrivate && it.isFavorite }
                .sortedBy { it.title.lowercase() }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val folders: StateFlow<List<FolderGroup>> =
        repository.allVideosFlow.map { videos ->
            videos.filter { !it.isPrivate }
                .groupBy { it.folderName }
                .map { (name, items) ->
                    FolderGroup(
                        name = name,
                        path = items.firstOrNull()?.folderPath ?: name,
                        itemCount = items.size,
                        totalSizeBytes = items.sumOf { it.sizeBytes },
                        latestModifiedSec = items.maxOfOrNull { it.dateModifiedSec } ?: 0L,
                        thumbnailUri = items.firstOrNull()?.uriString
                    )
                }
                .sortedByDescending { it.latestModifiedSec }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val audioTracks: StateFlow<List<MediaItemModel>> = repository.allAudioFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val playlists: StateFlow<List<PlaylistWithCount>> = repository.playlistsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun onPermissionStatusChanged(granted: Boolean) {
        val wasGranted = _uiState.value.hasMediaPermission
        _uiState.update { it.copy(hasMediaPermission = granted) }
        if (granted && (!wasGranted || allVideos.value.isEmpty())) {
            refreshLibrary()
        }
    }

    fun refreshLibrary() {
        viewModelScope.launch {
            repository.refreshLibrary()
        }
    }

    fun setDestination(destination: MainDestination) {
        _uiState.update {
            it.copy(
                destination = destination,
                selectedFolder = if (destination != MainDestination.FOLDERS) null else it.selectedFolder,
                selectedPlaylist = if (destination != MainDestination.VIDEOS) null else it.selectedPlaylist
            )
        }
    }

    fun setTab(tab: MediaTab) {
        _uiState.update { it.copy(selectedTab = tab, selectedPlaylist = null) }
    }

    fun openFolder(folder: FolderGroup?) {
        _uiState.update { it.copy(selectedFolder = folder) }
    }

    fun openPlaylist(playlist: PlaylistWithCount?) {
        _uiState.update { it.copy(selectedPlaylist = playlist) }
    }

    fun setSearchActive(active: Boolean) {
        _uiState.update { it.copy(isSearchActive = active, searchQuery = if (active) it.searchQuery else "") }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun playVideo(item: MediaItemModel, queue: List<MediaItemModel>) {
        playbackController.playItem(item = item, queue = queue, audioOnly = false, openPlayerScreen = true)
    }

    fun playAsAudio(item: MediaItemModel, queue: List<MediaItemModel>) {
        playbackController.playItem(item = item, queue = queue, audioOnly = true, openPlayerScreen = false)
        _uiState.update { it.copy(toastMessage = "Playing in background audio") }
    }

    fun playExternalUri(uri: Uri, mimeOverride: String? = null) {
        viewModelScope.launch {
            val item = repository.resolveExternalUri(uri, mimeOverride)
            val library = if (item.isVideo) allVideos.value else audioTracks.value
            val folderSiblings = library.filter {
                (item.folderPath.isNotBlank() && it.folderPath == item.folderPath) ||
                    (item.folderName.isNotBlank() && it.folderName == item.folderName)
            }
            val baseQueue = when {
                folderSiblings.size > 1 -> folderSiblings
                library.size > 1 -> library
                else -> listOf(item)
            }
            val resolvedQueue = if (baseQueue.any { it.uriString == item.uriString }) {
                baseQueue
            } else {
                listOf(item) + baseQueue
            }
            playbackController.playItem(
                item = item,
                queue = resolvedQueue,
                audioOnly = !item.isVideo,
                openPlayerScreen = item.isVideo
            )
            if (!item.isVideo) {
                _uiState.update { it.copy(destination = MainDestination.AUDIO) }
            }
        }
    }

    fun toggleFavorite(item: MediaItemModel) {
        viewModelScope.launch {
            repository.toggleFavorite(item)
            _uiState.update {
                it.copy(toastMessage = if (item.isFavorite) "Removed from Favorites" else "Added to Favorites")
            }
        }
    }

    fun moveToPrivate(item: MediaItemModel) {
        viewModelScope.launch {
            repository.setPrivate(item, true)
            _uiState.update { it.copy(toastMessage = "Moved to Private Folder") }
        }
    }

    fun restoreFromPrivate(item: MediaItemModel) {
        viewModelScope.launch {
            repository.setPrivate(item, false)
            _uiState.update { it.copy(toastMessage = "Restored to library") }
        }
    }

    fun openInfoDialog(item: MediaItemModel) {
        _uiState.update { it.copy(activeItemForDialog = item, showInfoDialog = true, infoDialogDetails = null) }
        viewModelScope.launch {
            val details = repository.getMediaDetails(item)
            _uiState.update { it.copy(infoDialogDetails = details) }
        }
    }

    fun openRenameDialog(item: MediaItemModel) {
        _uiState.update { it.copy(activeItemForDialog = item, showRenameDialog = true) }
    }

    fun openDeleteDialog(item: MediaItemModel) {
        _uiState.update { it.copy(activeItemForDialog = item, showDeleteDialog = true) }
    }

    fun openAddToPlaylistDialog(item: MediaItemModel) {
        _uiState.update { it.copy(activeItemForDialog = item, showAddToPlaylistDialog = true) }
    }

    fun setShowSortSheet(show: Boolean) {
        _uiState.update { it.copy(showSortSheet = show) }
    }

    fun setShowCreatePlaylistDialog(show: Boolean) {
        _uiState.update { it.copy(showCreatePlaylistDialog = show) }
    }

    fun dismissDialogs() {
        _uiState.update {
            it.copy(
                showInfoDialog = false,
                showRenameDialog = false,
                showDeleteDialog = false,
                showAddToPlaylistDialog = false,
                showCreatePlaylistDialog = false,
                showSortSheet = false,
                activeItemForDialog = null
            )
        }
    }

    fun confirmRename(newName: String) {
        val item = _uiState.value.activeItemForDialog ?: return
        dismissDialogs()
        viewModelScope.launch {
            repository.renameMedia(item, newName)
                .onSuccess { renamed -> _uiState.update { it.copy(toastMessage = "Renamed to $renamed") } }
                .onFailure { err -> _uiState.update { it.copy(toastMessage = err.localizedMessage ?: "Rename failed") } }
        }
    }

    fun confirmDelete(onNeedSystemApproval: ((MediaItemModel) -> Unit)? = null) {
        val item = _uiState.value.activeItemForDialog ?: return
        dismissDialogs()
        viewModelScope.launch {
            repository.deleteMedia(item)
                .onSuccess { _uiState.update { it.copy(toastMessage = "File deleted") } }
                .onFailure { err ->
                    if (onNeedSystemApproval != null) {
                        onNeedSystemApproval(item)
                    } else {
                        _uiState.update { it.copy(toastMessage = err.localizedMessage ?: "Delete requires permission") }
                    }
                }
        }
    }

    fun onSystemDeleteCompleted(item: MediaItemModel) {
        viewModelScope.launch {
            repository.onExternalDeleteSuccess(item)
            _uiState.update { it.copy(toastMessage = "File deleted") }
        }
    }

    fun createPlaylist(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val pendingItem = _uiState.value.activeItemForDialog
        dismissDialogs()
        viewModelScope.launch {
            val id = repository.createPlaylist(trimmed)
            if (pendingItem != null) {
                repository.addItemToPlaylist(id, pendingItem)
                _uiState.update { it.copy(toastMessage = "Created '$trimmed' and added media") }
            } else {
                _uiState.update { it.copy(toastMessage = "Playlist '$trimmed' created") }
            }
        }
    }

    fun deletePlaylist(id: Long) {
        viewModelScope.launch {
            repository.deletePlaylist(id)
            if (_uiState.value.selectedPlaylist?.id == id) {
                _uiState.update { it.copy(selectedPlaylist = null) }
            }
        }
    }

    fun addItemToPlaylist(playlistId: Long, item: MediaItemModel) {
        dismissDialogs()
        viewModelScope.launch {
            repository.addItemToPlaylist(playlistId, item)
            _uiState.update { it.copy(toastMessage = "Added to playlist") }
        }
    }

    fun removeItemFromPlaylist(playlistId: Long, uriString: String) {
        viewModelScope.launch {
            repository.removeItemFromPlaylist(playlistId, uriString)
        }
    }

    // PIN vault
    fun savePin(pin: String) {
        viewModelScope.launch {
            settingsStore.savePin(pin)
            _uiState.update { it.copy(isPrivateUnlocked = true, toastMessage = "Private Folder PIN saved") }
        }
    }

    suspend fun verifyPin(pin: String): Boolean {
        val ok = settingsStore.verifyPin(pin)
        if (ok) _uiState.update { it.copy(isPrivateUnlocked = true) }
        return ok
    }

    fun lockPrivateFolder() {
        _uiState.update { it.copy(isPrivateUnlocked = false) }
    }

    // Settings
    fun updateSort(field: SortField, direction: SortDirection) {
        viewModelScope.launch { settingsStore.setSort(field, direction) }
    }

    fun toggleGridLayout() {
        viewModelScope.launch { settingsStore.setGridLayout(!settings.value.isGridLayout) }
    }

    fun setEngine(engine: PlaybackEngine) {
        viewModelScope.launch { settingsStore.setEngine(engine) }
    }

    fun setDecoderMode(mode: DecoderMode) {
        viewModelScope.launch { settingsStore.setDecoderMode(mode) }
    }

    fun setDefaultSpeed(speed: Float) {
        viewModelScope.launch { settingsStore.setDefaultSpeed(speed) }
    }

    fun setGesturesEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setGesturesEnabled(enabled) }
    }

    fun setBackgroundPlayback(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setBackgroundPlaybackEnabled(enabled) }
    }

    fun setAutoPip(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setAutoPipEnabled(enabled) }
    }

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch { settingsStore.setThemeMode(mode) }
    }

    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch { settingsStore.setLanguage(language) }
    }

    fun setSubtitleStyle(style: SubtitleStyleConfig) {
        viewModelScope.launch { settingsStore.setSubtitleStyle(style) }
    }

    fun setUpdateRepo(repo: String) {
        viewModelScope.launch { settingsStore.setUpdateRepo(repo) }
    }

    fun clearHistory() {
        viewModelScope.launch {
            repository.clearHistory()
            _uiState.update { it.copy(toastMessage = "Playback history cleared") }
        }
    }

    private val scrollPositions = mutableMapOf<String, Pair<Int, Int>>()

    fun saveScrollPosition(key: String, index: Int, offset: Int) {
        scrollPositions[key] = index.coerceAtLeast(0) to offset.coerceAtLeast(0)
    }

    fun getScrollPosition(key: String): Pair<Int, Int> {
        return scrollPositions[key] ?: (0 to 0)
    }

    fun clearToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    fun showToast(msg: String) {
        _uiState.update { it.copy(toastMessage = msg) }
    }

    private fun sortMedia(list: List<MediaItemModel>, field: SortField, direction: SortDirection): List<MediaItemModel> {
        val comparator = when (field) {
            SortField.NAME -> compareBy<MediaItemModel> { it.title.lowercase() }
            SortField.DATE -> compareBy<MediaItemModel> { it.dateModifiedSec }
            SortField.DURATION -> compareBy<MediaItemModel> { it.durationMs }
            SortField.SIZE -> compareBy<MediaItemModel> { it.sizeBytes }
        }
        return if (direction == SortDirection.ASC) {
            list.sortedWith(comparator)
        } else {
            list.sortedWith(comparator.reversed())
        }
    }

    class Factory(
        private val repository: MediaRepository,
        private val settingsStore: SettingsDataStore,
        private val playbackController: PlaybackController
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MainViewModel(repository, settingsStore, playbackController) as T
        }
    }
}
