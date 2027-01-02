package com.example.wallpapers

import android.app.WallpaperManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.view.WindowManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Fetches real, high-resolution SFW mobile wallpapers from public keyless APIs
 * (Wallhaven v1 primary, Wikimedia Commons automatic fallback), manages local
 * favorites persistence, saves full wallpapers to Pictures/WAQAS WALLPAPERS,
 * and applies center-cropped bitmaps directly to Home Screen, Lock Screen, or Both.
 */
class WallpaperRepository(
    private val context: Context,
    private val favoritesFile: File = File(context.filesDir, FAVORITES_FILE_NAME)
) {

    suspend fun fetchWallpapers(
        category: WallpaperCategory,
        brand: MobileBrand,
        query: String,
        sort: WallpaperSort,
        page: Int = 1
    ): WallpaperFetchResult = withContext(Dispatchers.IO) {
        val effectiveQuery = resolveEffectiveQuery(category, brand, query)
        val safePage = page.coerceAtLeast(1)
        val tagLabel = if (category == WallpaperCategory.PHONES) brand.label else category.label

        // 1. Primary: Wallhaven v1 SFW portrait wallpapers (hundreds/thousands per category, keyless).
        val portraitUrl = buildWallhavenSearchUrl(
            query = effectiveQuery,
            sort = sort,
            page = safePage,
            portraitOnly = true
        )
        val primaryResult = runCatching {
            val raw = httpGetString(portraitUrl)
            parseWallhavenJson(raw, tagLabel)
        }.getOrNull()

        if (primaryResult != null && primaryResult.items.size >= MIN_PORTRAIT_RESULTS) {
            return@withContext primaryResult
        }

        // 2. Retry Wallhaven without strict portrait ratio (especially helpful for niche phone brands).
        val wideUrl = buildWallhavenSearchUrl(
            query = effectiveQuery,
            sort = sort,
            page = safePage,
            portraitOnly = false
        )
        val wideResult = runCatching {
            val raw = httpGetString(wideUrl)
            parseWallhavenJson(raw, tagLabel)
        }.getOrNull()

        if (wideResult != null && wideResult.items.isNotEmpty()) {
            return@withContext wideResult
        }

        // If portrait returned a small valid set, prefer it over failing.
        if (primaryResult != null && primaryResult.items.isNotEmpty()) {
            return@withContext primaryResult
        }

        // 3. Fallback: Wikimedia Commons keyless API (real photography of cars, flowers, phones, etc.).
        val wikiQuery = effectiveQuery.ifBlank { "smartphone wallpaper" }
        val wikiUrl = buildWikimediaSearchUrl(wikiQuery, safePage)
        val wikiRaw = httpGetString(wikiUrl)
        parseWikimediaJson(wikiRaw, safePage, tagLabel)
    }

    suspend fun applyWallpaper(
        item: WallpaperItem,
        target: WallpaperTarget
    ): WallpaperApplyResult = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = downloadImageBytes(item.fullUrl)
            val (screenW, screenH) = currentDisplaySize()
            val decoded = decodeSampledBitmap(bytes, screenW, screenH)
                ?: return@runCatching WallpaperApplyResult.Error("Image decode failed. Please try another wallpaper.")
            val cropped = try {
                centerCropBitmap(decoded, screenW, screenH)
            } finally {
                // Only recycle later if cropped is a separate instance.
            }
            try {
                val manager = WallpaperManager.getInstance(context)
                val flag = when (target) {
                    WallpaperTarget.HOME -> WallpaperManager.FLAG_SYSTEM
                    WallpaperTarget.LOCK -> WallpaperManager.FLAG_LOCK
                    WallpaperTarget.BOTH -> WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    manager.setBitmap(cropped, null, true, flag)
                } else {
                    manager.setBitmap(cropped)
                }
                WallpaperApplyResult.Success(target)
            } finally {
                if (cropped !== decoded && !cropped.isRecycled) cropped.recycle()
                if (!decoded.isRecycled) decoded.recycle()
            }
        }.getOrElse { err ->
            WallpaperApplyResult.Error(
                err.message?.takeIf { it.isNotBlank() } ?: "Unable to set wallpaper. Check internet and try again."
            )
        }
    }

    suspend fun saveToGallery(item: WallpaperItem): Uri? = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = downloadImageBytes(item.fullUrl)
            val ext = when {
                item.fileType.contains("png", ignoreCase = true) -> "png"
                item.fileType.contains("webp", ignoreCase = true) -> "webp"
                else -> "jpg"
            }
            val mime = when (ext) {
                "png" -> "image/png"
                "webp" -> "image/webp"
                else -> "image/jpeg"
            }
            val safeId = item.id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(36)
            val displayName = "WaqasWall_${safeId}_${System.currentTimeMillis()}.$ext"

            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        "${Environment.DIRECTORY_PICTURES}/$GALLERY_FOLDER_NAME"
                    )
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@runCatching null
            resolver.openOutputStream(uri)?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: run {
                resolver.delete(uri, null, null)
                return@runCatching null
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }
            uri
        }.getOrNull()
    }

    suspend fun downloadTempShareFile(item: WallpaperItem): File? = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = downloadImageBytes(item.fullUrl)
            val ext = if (item.fileType.contains("png", ignoreCase = true)) "png" else "jpg"
            val dir = File(context.cacheDir, "shared_wallpapers").apply { mkdirs() }
            val safeId = item.id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(36)
            val file = File(dir, "wallpaper_$safeId.$ext")
            file.writeBytes(bytes)
            file
        }.getOrNull()
    }

    @Synchronized
    fun loadFavorites(): List<WallpaperItem> {
        if (!favoritesFile.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(favoritesFile.readText(Charsets.UTF_8))
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val fullUrl = obj.optString("fullUrl")
                    val thumbUrl = obj.optString("thumbUrl")
                    if (!isSafeHttpsUrl(fullUrl) || !isSafeHttpsUrl(thumbUrl)) continue
                    add(
                        WallpaperItem(
                            id = obj.optString("id"),
                            fullUrl = fullUrl,
                            thumbUrl = thumbUrl,
                            width = obj.optInt("width", 0),
                            height = obj.optInt("height", 0),
                            resolution = obj.optString("resolution"),
                            fileType = obj.optString("fileType", "image/jpeg"),
                            categoryTag = obj.optString("categoryTag"),
                            source = obj.optString("source", "Wallhaven"),
                            accentHex = obj.optString("accentHex", "#1B1E28")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveFavorites(items: List<WallpaperItem>) {
        runCatching {
            favoritesFile.parentFile?.mkdirs()
            val array = JSONArray()
            items.forEach { item ->
                array.put(
                    JSONObject().apply {
                        put("id", item.id)
                        put("fullUrl", item.fullUrl)
                        put("thumbUrl", item.thumbUrl)
                        put("width", item.width)
                        put("height", item.height)
                        put("resolution", item.resolution)
                        put("fileType", item.fileType)
                        put("categoryTag", item.categoryTag)
                        put("source", item.source)
                        put("accentHex", item.accentHex)
                    }
                )
            }
            val tmp = File(favoritesFile.parentFile, "${favoritesFile.name}.tmp")
            tmp.writeText(array.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(favoritesFile)) {
                favoritesFile.writeText(array.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun currentDisplaySize(): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val bounds = wm.currentWindowMetrics.bounds
            val w = bounds.width().coerceIn(720, 2160)
            val h = bounds.height().coerceIn(1280, 3840)
            w to h
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm?.defaultDisplay?.getRealMetrics(dm)
            val w = if (dm.widthPixels > 0) dm.widthPixels.coerceIn(720, 2160) else 1080
            val h = if (dm.heightPixels > 0) dm.heightPixels.coerceIn(1280, 3840) else 2400
            w to h
        }
    }

    private fun httpGetString(urlString: String): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadImageBytes(urlString: String): ByteArray {
        require(isSafeHttpsUrl(urlString)) { "Blocked unsafe wallpaper URL" }
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = IMAGE_READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("Download failed (HTTP $code)")
            }
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_IMAGE_BYTES) {
                        throw IllegalStateException("Wallpaper image is too large")
                    }
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun decodeSampledBitmap(bytes: ByteArray, reqW: Int, reqH: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / sample > reqW * 2 && bounds.outHeight / sample > reqH * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    companion object {
        const val FAVORITES_FILE_NAME = "wallpaper_favorites.json"
        const val GALLERY_FOLDER_NAME = "WAQAS WALLPAPERS"
        private const val MIN_PORTRAIT_RESULTS = 6
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 12_000
        private const val IMAGE_READ_TIMEOUT_MS = 25_000
        private const val MAX_IMAGE_BYTES = 28 * 1024 * 1024
        private const val USER_AGENT = "WaqasVideoPlayer/1.3.8 (Android; WallpaperBrowser)"

        fun resolveEffectiveQuery(
            category: WallpaperCategory,
            brand: MobileBrand,
            rawSearch: String
        ): String {
            val cleaned = rawSearch.trim()
            if (cleaned.isNotEmpty()) return cleaned
            return when (category) {
                WallpaperCategory.PHONES -> brand.query
                WallpaperCategory.FAVORITES -> ""
                else -> category.query
            }
        }

        fun isSafeHttpsUrl(raw: String): Boolean {
            val trimmed = raw.trim()
            return trimmed.startsWith("https://", ignoreCase = true) && trimmed.length > 10
        }

        fun buildWallhavenSearchUrl(
            query: String,
            sort: WallpaperSort,
            page: Int,
            portraitOnly: Boolean
        ): String {
            val params = mutableListOf(
                "categories=110", // General + Anime/Digital (SFW safe)
                "purity=100",     // Strictly SFW only
                "sorting=${sort.apiValue}",
                "order=desc",
                "page=${page.coerceAtLeast(1)}"
            )
            if (sort == WallpaperSort.TOPLIST) {
                params.add("topRange=1M")
            }
            if (portraitOnly) {
                params.add("ratios=portrait,9x16,9x18,10x16")
            }
            if (query.isNotBlank()) {
                params.add("q=" + URLEncoder.encode(query.trim(), Charsets.UTF_8.name()))
            }
            return "https://wallhaven.cc/api/v1/search?" + params.joinToString("&")
        }

        fun buildWikimediaSearchUrl(query: String, page: Int): String {
            val limit = 24
            val offset = ((page - 1).coerceAtLeast(0)) * limit
            val encoded = URLEncoder.encode("$query filetype:bitmap", Charsets.UTF_8.name())
            return "https://commons.wikimedia.org/w/api.php" +
                "?action=query&generator=search&gsrnamespace=6" +
                "&gsrsearch=$encoded&gsrlimit=$limit&gsroffset=$offset" +
                "&prop=imageinfo&iiprop=url|size|mime&iiurlwidth=600&format=json"
        }

        fun parseWallhavenJson(rawJson: String, categoryTag: String = ""): WallpaperFetchResult {
            val root = JSONObject(rawJson)
            val data = root.optJSONArray("data") ?: JSONArray()
            val items = buildList {
                for (i in 0 until data.length()) {
                    val obj = data.optJSONObject(i) ?: continue
                    val id = obj.optString("id").ifBlank { continue }
                    val path = obj.optString("path")
                    val thumbs = obj.optJSONObject("thumbs")
                    val thumb = thumbs?.optString("large")?.takeIf { isSafeHttpsUrl(it) }
                        ?: thumbs?.optString("original")?.takeIf { isSafeHttpsUrl(it) }
                        ?: thumbs?.optString("small")?.takeIf { isSafeHttpsUrl(it) }
                        ?: path
                    if (!isSafeHttpsUrl(path) || !isSafeHttpsUrl(thumb)) continue
                    val width = obj.optInt("dimension_x", 0)
                    val height = obj.optInt("dimension_y", 0)
                    val resolution = obj.optString("resolution")
                        .ifBlank { if (width > 0 && height > 0) "${width}x${height}" else "" }
                    val colors = obj.optJSONArray("colors")
                    val accent = colors?.optString(0)?.takeIf { it.startsWith("#") && it.length == 7 }
                        ?: "#1B1E28"
                    add(
                        WallpaperItem(
                            id = "wh_$id",
                            fullUrl = path,
                            thumbUrl = thumb,
                            width = width,
                            height = height,
                            resolution = resolution,
                            fileType = obj.optString("file_type", "image/jpeg"),
                            categoryTag = categoryTag,
                            source = "Wallhaven",
                            accentHex = accent
                        )
                    )
                }
            }
            val meta = root.optJSONObject("meta")
            val currentPage = meta?.optInt("current_page", 1)?.coerceAtLeast(1) ?: 1
            val lastPage = meta?.optInt("last_page", currentPage)?.coerceAtLeast(currentPage) ?: currentPage
            val total = meta?.optInt("total", items.size)?.coerceAtLeast(items.size) ?: items.size
            return WallpaperFetchResult(
                items = items,
                currentPage = currentPage,
                lastPage = lastPage,
                total = total,
                sourceUsed = "Wallhaven"
            )
        }

        fun parseWikimediaJson(rawJson: String, page: Int, categoryTag: String = ""): WallpaperFetchResult {
            val root = JSONObject(rawJson)
            val pagesObj = root.optJSONObject("query")?.optJSONObject("pages")
            val items = mutableListOf<WallpaperItem>()
            if (pagesObj != null) {
                val keys = pagesObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val pObj = pagesObj.optJSONObject(key) ?: continue
                    val infoArr = pObj.optJSONArray("imageinfo") ?: continue
                    val info = infoArr.optJSONObject(0) ?: continue
                    val mime = info.optString("mime")
                    if (!mime.startsWith("image/") || mime.contains("svg", ignoreCase = true) || mime.contains("gif", ignoreCase = true)) {
                        continue
                    }
                    val fullUrl = info.optString("url")
                    val thumbUrl = info.optString("thumburl").ifBlank { fullUrl }
                    if (!isSafeHttpsUrl(fullUrl) || !isSafeHttpsUrl(thumbUrl)) continue
                    val w = info.optInt("width", 0)
                    val h = info.optInt("height", 0)
                    if (w in 1..499 || h in 1..499) continue
                    val pageId = pObj.optString("pageid").ifBlank { key }
                    items.add(
                        WallpaperItem(
                            id = "wm_$pageId",
                            fullUrl = fullUrl,
                            thumbUrl = thumbUrl,
                            width = w,
                            height = h,
                            resolution = if (w > 0 && h > 0) "${w}x${h}" else "",
                            fileType = mime,
                            categoryTag = categoryTag,
                            source = "Wikimedia",
                            accentHex = "#1E222E"
                        )
                    )
                }
            }
            val hasMore = root.has("continue")
            return WallpaperFetchResult(
                items = items,
                currentPage = page.coerceAtLeast(1),
                lastPage = if (hasMore) page + 1 else page,
                total = if (hasMore) (page + 1) * 24 else items.size,
                sourceUsed = "Wikimedia"
            )
        }

        fun centerCropDimensions(
            srcWidth: Int,
            srcHeight: Int,
            targetWidth: Int,
            targetHeight: Int
        ): Pair<Float, Pair<Float, Float>> {
            val safeSw = srcWidth.coerceAtLeast(1).toFloat()
            val safeSh = srcHeight.coerceAtLeast(1).toFloat()
            val safeTw = targetWidth.coerceAtLeast(1).toFloat()
            val safeTh = targetHeight.coerceAtLeast(1).toFloat()
            val scale = max(safeTw / safeSw, safeTh / safeSh)
            val dx = (safeTw - safeSw * scale) / 2f
            val dy = (safeTh - safeSh * scale) / 2f
            return scale to (dx to dy)
        }

        fun centerCropBitmap(source: Bitmap, targetWidth: Int, targetHeight: Int): Bitmap {
            val outW = targetWidth.coerceAtLeast(1)
            val outH = targetHeight.coerceAtLeast(1)
            if (source.width == outW && source.height == outH) return source
            val (scale, offset) = centerCropDimensions(source.width, source.height, outW, outH)
            val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            val matrix = Matrix().apply {
                setScale(scale, scale)
                postTranslate(offset.first, offset.second)
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(source, matrix, paint)
            return output
        }
    }
}
