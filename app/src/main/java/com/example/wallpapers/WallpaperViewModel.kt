package com.example.wallpapers

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

class WallpaperViewModel(
    application: Application,
    private val repository: WallpaperRepository = WallpaperRepository(application)
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(WallpaperUiState())
    val uiState: StateFlow<WallpaperUiState> = _uiState.asStateFlow()

    private var fetchJob: Job? = null
    private var searchDebounceJob: Job? = null

    init {
        val saved = repository.loadFavorites()
        _uiState.update {
            it.copy(
                favoriteItems = saved,
                favoriteIds = saved.map { item -> item.id }.toSet()
            )
        }
        loadWallpapers(page = 1, append = false)
    }

    fun selectCategory(category: WallpaperCategory) {
        val prev = _uiState.value
        if (prev.selectedCategory == category && prev.searchQuery.isBlank() && prev.items.isNotEmpty()) return
        _uiState.update {
            it.copy(
                selectedCategory = category,
                selectedSort = category.defaultSorting,
                searchQuery = "",
                isSearchActive = false,
                errorMessage = null
            )
        }
        if (category == WallpaperCategory.FAVORITES) {
            fetchJob?.cancel()
            val favs = _uiState.value.favoriteItems
            _uiState.update {
                it.copy(
                    items = favs,
                    isLoading = false,
                    isLoadingMore = false,
                    currentPage = 1,
                    lastPage = 1,
                    totalAvailable = favs.size,
                    activeSourceLabel = "Saved on Device"
                )
            }
        } else {
            loadWallpapers(page = 1, append = false)
        }
    }

    fun selectBrand(brand: MobileBrand) {
        _uiState.update {
            it.copy(
                selectedCategory = WallpaperCategory.PHONES,
                selectedBrand = brand,
                searchQuery = "",
                errorMessage = null
            )
        }
        loadWallpapers(page = 1, append = false)
    }

    fun selectSort(sort: WallpaperSort) {
        if (_uiState.value.selectedSort == sort && sort != WallpaperSort.RANDOM) return
        _uiState.update { it.copy(selectedSort = sort, errorMessage = null) }
        if (_uiState.value.selectedCategory != WallpaperCategory.FAVORITES) {
            loadWallpapers(page = 1, append = false)
        }
    }

    fun setSearchActive(active: Boolean) {
        _uiState.update {
            if (!active) it.copy(isSearchActive = false, searchQuery = "")
            else it.copy(isSearchActive = true)
        }
        if (!active && _uiState.value.selectedCategory != WallpaperCategory.FAVORITES) {
            loadWallpapers(page = 1, append = false)
        }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        searchDebounceJob?.cancel()
        searchDebounceJob = viewModelScope.launch {
            delay(500L)
            if (query.trim().isEmpty() && _uiState.value.selectedCategory == WallpaperCategory.FAVORITES) {
                val favs = _uiState.value.favoriteItems
                _uiState.update { it.copy(items = favs, totalAvailable = favs.size) }
            } else {
                loadWallpapers(page = 1, append = false)
            }
        }
    }

    fun submitSearch() {
        searchDebounceJob?.cancel()
        loadWallpapers(page = 1, append = false)
    }

    fun refresh() {
        if (_uiState.value.selectedCategory == WallpaperCategory.FAVORITES) {
            val saved = repository.loadFavorites()
            _uiState.update {
                it.copy(
                    favoriteItems = saved,
                    favoriteIds = saved.map { f -> f.id }.toSet(),
                    items = saved,
                    totalAvailable = saved.size
                )
            }
        } else {
            loadWallpapers(page = 1, append = false)
        }
    }

    fun loadMore() {
        val state = _uiState.value
        if (!state.canLoadMore) return
        loadWallpapers(page = state.currentPage + 1, append = true)
    }

    private fun loadWallpapers(page: Int, append: Boolean) {
        val state = _uiState.value
        fetchJob?.cancel()
        _uiState.update {
            it.copy(
                isLoading = !append,
                isLoadingMore = append,
                errorMessage = if (append) it.errorMessage else null,
                items = if (append) it.items else emptyList()
            )
        }
        fetchJob = viewModelScope.launch {
            runCatching {
                repository.fetchWallpapers(
                    category = state.selectedCategory,
                    brand = state.selectedBrand,
                    query = state.searchQuery,
                    sort = state.selectedSort,
                    page = page
                )
            }.onSuccess { result ->
                _uiState.update { current ->
                    val merged = if (append) {
                        val existingIds = current.items.map { item -> item.id }.toSet()
                        current.items + result.items.filterNot { item -> item.id in existingIds }
                    } else {
                        result.items
                    }
                    current.copy(
                        items = merged,
                        currentPage = result.currentPage,
                        lastPage = result.lastPage,
                        totalAvailable = result.total,
                        isLoading = false,
                        isLoadingMore = false,
                        activeSourceLabel = result.sourceUsed,
                        errorMessage = if (merged.isEmpty()) "No wallpapers found. Try another keyword or category." else null
                    )
                }
            }.onFailure {
                _uiState.update { current ->
                    current.copy(
                        isLoading = false,
                        isLoadingMore = false,
                        errorMessage = if (current.items.isEmpty()) {
                            "Unable to load wallpapers. Check your internet connection and tap Retry."
                        } else null,
                        snackbarMessage = if (current.items.isNotEmpty()) "Could not load more wallpapers." else null
                    )
                }
            }
        }
    }

    fun openPreview(item: WallpaperItem) {
        _uiState.update { it.copy(selectedPreview = item, applyingTarget = null) }
    }

    fun closePreview() {
        if (_uiState.value.applyingTarget != null) return
        _uiState.update { it.copy(selectedPreview = null) }
    }

    fun toggleFavorite(item: WallpaperItem) {
        val currentFavs = _uiState.value.favoriteItems
        val exists = currentFavs.any { it.id == item.id }
        val updated = if (exists) {
            currentFavs.filterNot { it.id == item.id }
        } else {
            listOf(item) + currentFavs
        }
        viewModelScope.launch {
            repository.saveFavorites(updated)
        }
        _uiState.update { state ->
            state.copy(
                favoriteItems = updated,
                favoriteIds = updated.map { it.id }.toSet(),
                items = if (state.selectedCategory == WallpaperCategory.FAVORITES && state.searchQuery.isBlank()) {
                    updated
                } else {
                    state.items
                },
                snackbarMessage = if (exists) "Removed from Saved Wallpapers" else "Added to Saved Wallpapers"
            )
        }
    }

    fun applyWallpaper(item: WallpaperItem, target: WallpaperTarget) {
        if (_uiState.value.applyingTarget != null) return
        _uiState.update { it.copy(applyingTarget = target) }
        viewModelScope.launch {
            val result = repository.applyWallpaper(item, target)
            _uiState.update { current ->
                when (result) {
                    is WallpaperApplyResult.Success -> current.copy(
                        applyingTarget = null,
                        snackbarMessage = "${result.target.label} wallpaper applied!"
                    )
                    is WallpaperApplyResult.Error -> current.copy(
                        applyingTarget = null,
                        snackbarMessage = result.message
                    )
                }
            }
        }
    }

    fun saveWallpaperToGallery(item: WallpaperItem, onSaved: (Uri) -> Unit = {}) {
        if (_uiState.value.isSavingToGallery) return
        _uiState.update { it.copy(isSavingToGallery = true) }
        viewModelScope.launch {
            val uri = repository.saveToGallery(item)
            _uiState.update { current ->
                current.copy(
                    isSavingToGallery = false,
                    snackbarMessage = if (uri != null) {
                        "Saved to Gallery (${WallpaperRepository.GALLERY_FOLDER_NAME})"
                    } else {
                        "Failed to save wallpaper."
                    }
                )
            }
            if (uri != null) onSaved(uri)
        }
    }

    fun prepareShareFile(item: WallpaperItem, onReady: (File?) -> Unit) {
        viewModelScope.launch {
            val file = repository.downloadTempShareFile(item)
            if (file == null) {
                _uiState.update { it.copy(snackbarMessage = "Unable to prepare wallpaper for sharing.") }
            }
            onReady(file)
        }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    class Factory(private val application: Application) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return WallpaperViewModel(application) as T
        }
    }
}
