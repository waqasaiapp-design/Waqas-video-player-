package com.example.wallpapers

enum class WallpaperCategory(
    val id: String,
    val label: String,
    val query: String,
    val defaultSorting: WallpaperSort = WallpaperSort.TOPLIST
) {
    ALL("all", "Trending", "", WallpaperSort.TOPLIST),
    CARS("cars", "Cars", "sports car supercar", WallpaperSort.FAVORITES),
    PHONES("phones", "Mobile Brands", "smartphone wallpaper", WallpaperSort.FAVORITES),
    FLOWERS("flowers", "Flowers", "flower rose blossom", WallpaperSort.FAVORITES),
    BIKES("bikes", "Bikes", "motorcycle superbike", WallpaperSort.FAVORITES),
    NATURE("nature", "Nature", "nature landscape waterfall", WallpaperSort.FAVORITES),
    AMOLED("amoled", "AMOLED Dark", "amoled dark black minimal", WallpaperSort.FAVORITES),
    ISLAMIC("islamic", "Islamic", "mosque islamic architecture", WallpaperSort.FAVORITES),
    SPACE("space", "Space", "galaxy nebula space planet", WallpaperSort.FAVORITES),
    MOUNTAINS("mountains", "Mountains", "mountain sunset peak", WallpaperSort.FAVORITES),
    NEON("neon", "Neon", "abstract neon cyberpunk", WallpaperSort.FAVORITES),
    FAVORITES("favorites", "Saved", "", WallpaperSort.TOPLIST)
}

enum class MobileBrand(
    val id: String,
    val label: String,
    val query: String
) {
    ALL_BRANDS("all_brands", "All Phones", "smartphone minimal wallpaper"),
    SAMSUNG("samsung", "Samsung", "samsung galaxy wallpaper"),
    APPLE("apple", "iPhone", "iphone apple wallpaper"),
    XIAOMI("xiaomi", "Xiaomi / Redmi", "xiaomi redmi miui wallpaper"),
    ONEPLUS("oneplus", "OnePlus", "oneplus oxygenos wallpaper"),
    OPPO("oppo", "Oppo", "oppo coloros wallpaper"),
    VIVO("vivo", "Vivo", "vivo phone wallpaper"),
    REALME("realme", "Realme", "realme phone wallpaper"),
    PIXEL("pixel", "Google Pixel", "google pixel wallpaper"),
    HUAWEI("huawei", "Huawei", "huawei phone wallpaper"),
    MOTOROLA("motorola", "Motorola", "motorola phone wallpaper"),
    NOTHING("nothing", "Nothing", "nothing phone minimal wallpaper")
}

enum class WallpaperSort(val id: String, val label: String, val apiValue: String) {
    TOPLIST("toplist", "Top", "toplist"),
    FAVORITES("favorites", "Popular", "favorites"),
    LATEST("latest", "Latest", "date_added"),
    RANDOM("random", "Shuffle", "random")
}

enum class WallpaperTarget(val label: String) {
    HOME("Home Screen"),
    LOCK("Lock Screen"),
    BOTH("Both Screens")
}

data class WallpaperItem(
    val id: String,
    val fullUrl: String,
    val thumbUrl: String,
    val width: Int = 0,
    val height: Int = 0,
    val resolution: String = "",
    val fileType: String = "image/jpeg",
    val categoryTag: String = "",
    val source: String = "Wallhaven",
    val accentHex: String = "#1B1E28"
) {
    val isPortrait: Boolean
        get() = height > 0 && width > 0 && height >= width
}

data class WallpaperFetchResult(
    val items: List<WallpaperItem>,
    val currentPage: Int,
    val lastPage: Int,
    val total: Int,
    val sourceUsed: String
)

sealed class WallpaperApplyResult {
    data class Success(val target: WallpaperTarget) : WallpaperApplyResult()
    data class Error(val message: String) : WallpaperApplyResult()
}

data class WallpaperUiState(
    val selectedCategory: WallpaperCategory = WallpaperCategory.ALL,
    val selectedBrand: MobileBrand = MobileBrand.ALL_BRANDS,
    val selectedSort: WallpaperSort = WallpaperSort.TOPLIST,
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val items: List<WallpaperItem> = emptyList(),
    val favoriteItems: List<WallpaperItem> = emptyList(),
    val favoriteIds: Set<String> = emptySet(),
    val currentPage: Int = 1,
    val lastPage: Int = 1,
    val totalAvailable: Int = 0,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val errorMessage: String? = null,
    val activeSourceLabel: String = "",
    val selectedPreview: WallpaperItem? = null,
    val applyingTarget: WallpaperTarget? = null,
    val isSavingToGallery: Boolean = false,
    val snackbarMessage: String? = null
) {
    val canLoadMore: Boolean
        get() = selectedCategory != WallpaperCategory.FAVORITES &&
            currentPage < lastPage &&
            !isLoading &&
            !isLoadingMore
}
