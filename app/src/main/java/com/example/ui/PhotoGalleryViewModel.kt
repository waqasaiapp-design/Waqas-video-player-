package com.example.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.GalleryTab
import com.example.data.PhotoAlbum
import com.example.data.PhotoItem
import com.example.data.PhotoRepository
import com.example.data.buildPhotoAlbums
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PhotoGalleryUiState(
    val isGalleryOpen: Boolean = false,
    val selectedTab: GalleryTab = GalleryTab.PHOTOS,
    val selectedAlbum: PhotoAlbum? = null,
    val hasPhotoPermission: Boolean = false,
    val isPartialAccess: Boolean = false,
    val selectedUris: Set<String> = emptySet(),
    val isMultiSelectActive: Boolean = false,
    val viewerPhotos: List<PhotoItem> = emptyList(),
    val viewerStartIndex: Int = -1,
    val isViewerOpen: Boolean = false,
    val pendingDeletePhotos: List<PhotoItem> = emptyList(),
    val showDeleteDialog: Boolean = false,
    val toastMessage: String? = null
)

class PhotoGalleryViewModel(
    private val photoRepository: PhotoRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(PhotoGalleryUiState())
    val uiState: StateFlow<PhotoGalleryUiState> = _uiState.asStateFlow()

    val isScanning: StateFlow<Boolean> = photoRepository.isScanning

    val allPhotos: StateFlow<List<PhotoItem>> = photoRepository.allPhotosFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val favoritePhotos: StateFlow<List<PhotoItem>> = photoRepository.allPhotosFlow
        .map { list -> list.filter { it.isFavorite } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val albums: StateFlow<List<PhotoAlbum>> = photoRepository.allPhotosFlow
        .map { list -> buildPhotoAlbums(list) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun openGallery() {
        _uiState.update {
            it.copy(
                isGalleryOpen = true,
                selectedAlbum = null,
                isMultiSelectActive = false,
                selectedUris = emptySet()
            )
        }
        if (_uiState.value.hasPhotoPermission) {
            refreshPhotos()
        }
    }

    fun closeGallery() {
        _uiState.update {
            it.copy(
                isGalleryOpen = false,
                isViewerOpen = false,
                selectedAlbum = null,
                isMultiSelectActive = false,
                selectedUris = emptySet(),
                showDeleteDialog = false,
                pendingDeletePhotos = emptyList()
            )
        }
    }

    fun onPermissionChanged(granted: Boolean, isPartial: Boolean = false) {
        val wasGranted = _uiState.value.hasPhotoPermission
        val wasPartial = _uiState.value.isPartialAccess
        _uiState.update {
            it.copy(
                hasPhotoPermission = granted,
                isPartialAccess = granted && isPartial
            )
        }
        if (granted && (!wasGranted || (wasPartial && !isPartial) || allPhotos.value.isEmpty())) {
            refreshPhotos()
        }
    }

    fun refreshPhotos() {
        viewModelScope.launch {
            photoRepository.refreshPhotos()
        }
    }

    fun selectTab(tab: GalleryTab) {
        _uiState.update {
            it.copy(
                selectedTab = tab,
                selectedAlbum = null,
                isMultiSelectActive = false,
                selectedUris = emptySet()
            )
        }
    }

    fun openAlbum(album: PhotoAlbum?) {
        _uiState.update {
            it.copy(
                selectedAlbum = album,
                isMultiSelectActive = false,
                selectedUris = emptySet()
            )
        }
    }

    fun toggleSelection(photo: PhotoItem) {
        _uiState.update { state ->
            val next = state.selectedUris.toMutableSet()
            if (photo.uriString in next) next.remove(photo.uriString) else next.add(photo.uriString)
            state.copy(
                selectedUris = next,
                isMultiSelectActive = next.isNotEmpty()
            )
        }
    }

    fun selectAll(photos: List<PhotoItem>) {
        _uiState.update {
            it.copy(
                selectedUris = photos.map { p -> p.uriString }.toSet(),
                isMultiSelectActive = photos.isNotEmpty()
            )
        }
    }

    fun clearSelection() {
        _uiState.update {
            it.copy(selectedUris = emptySet(), isMultiSelectActive = false)
        }
    }

    fun openViewer(photos: List<PhotoItem>, startIndex: Int) {
        if (photos.isEmpty() || startIndex !in photos.indices) return
        _uiState.update {
            it.copy(
                viewerPhotos = photos,
                viewerStartIndex = startIndex,
                isViewerOpen = true
            )
        }
    }

    fun closeViewer() {
        _uiState.update { it.copy(isViewerOpen = false) }
    }

    fun toggleFavorite(photo: PhotoItem) {
        viewModelScope.launch {
            photoRepository.toggleFavorite(photo)
            _uiState.update { state ->
                val updatedViewer = state.viewerPhotos.map { item ->
                    if (item.uriString == photo.uriString) item.copy(isFavorite = !photo.isFavorite) else item
                }
                state.copy(
                    viewerPhotos = updatedViewer,
                    toastMessage = if (photo.isFavorite) "Removed from Favorites" else "Added to Favorites"
                )
            }
        }
    }

    fun favoriteSelected(photos: List<PhotoItem>) {
        if (photos.isEmpty()) return
        val shouldFav = photos.any { !it.isFavorite }
        viewModelScope.launch {
            photoRepository.setFavorites(photos, shouldFav)
            _uiState.update {
                it.copy(
                    isMultiSelectActive = false,
                    selectedUris = emptySet(),
                    toastMessage = if (shouldFav) {
                        "Added ${photos.size} to Favorites"
                    } else {
                        "Removed ${photos.size} from Favorites"
                    }
                )
            }
        }
    }

    fun requestDelete(photos: List<PhotoItem>) {
        if (photos.isEmpty()) return
        _uiState.update {
            it.copy(pendingDeletePhotos = photos, showDeleteDialog = true)
        }
    }

    fun dismissDeleteDialog() {
        _uiState.update {
            it.copy(showDeleteDialog = false, pendingDeletePhotos = emptyList())
        }
    }

    fun confirmDelete(onNeedSystemApproval: (List<PhotoItem>) -> Unit) {
        val targets = _uiState.value.pendingDeletePhotos
        dismissDeleteDialog()
        if (targets.isEmpty()) return
        viewModelScope.launch {
            photoRepository.deletePhotos(targets)
                .onSuccess { count ->
                    handleAfterDelete(targets, "Deleted $count photo(s)")
                }
                .onFailure {
                    onNeedSystemApproval(targets)
                }
        }
    }

    fun onSystemDeleteCompleted(targets: List<PhotoItem>) {
        viewModelScope.launch {
            photoRepository.onExternalDeleteSuccess(targets)
            handleAfterDelete(targets, "Deleted ${targets.size} photo(s)")
        }
    }

    private fun handleAfterDelete(targets: List<PhotoItem>, message: String) {
        val deletedUris = targets.map { it.uriString }.toSet()
        _uiState.update { state ->
            val remainingViewer = state.viewerPhotos.filterNot { it.uriString in deletedUris }
            state.copy(
                selectedUris = emptySet(),
                isMultiSelectActive = false,
                viewerPhotos = remainingViewer,
                isViewerOpen = if (remainingViewer.isEmpty()) false else state.isViewerOpen,
                toastMessage = message
            )
        }
    }

    fun clearToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    fun showToast(msg: String) {
        _uiState.update { it.copy(toastMessage = msg) }
    }

    class Factory(private val photoRepository: PhotoRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return PhotoGalleryViewModel(photoRepository) as T
        }
    }
}
