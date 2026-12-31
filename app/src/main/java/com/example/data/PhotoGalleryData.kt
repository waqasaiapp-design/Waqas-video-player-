package com.example.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import com.example.data.db.AppDao
import com.example.data.db.PhotoFavoriteEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

enum class GalleryTab {
    PHOTOS,
    ALBUMS,
    FAVORITES
}

data class PhotoItem(
    val id: Long,
    val uriString: String,
    val displayName: String,
    val albumName: String,
    val albumPath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val dateTakenMs: Long,
    val dateAddedSec: Long,
    val dateModifiedSec: Long,
    val isFavorite: Boolean = false
) {
    val uri: Uri get() = Uri.parse(uriString)

    val effectiveTimestampMs: Long
        get() = when {
            dateTakenMs > 0L -> dateTakenMs
            dateModifiedSec > 0L -> dateModifiedSec * 1000L
            dateAddedSec > 0L -> dateAddedSec * 1000L
            else -> 0L
        }

    val extension: String
        get() = displayName.substringAfterLast('.', "").uppercase(Locale.US)

    val resolutionLabel: String
        get() = if (width > 0 && height > 0) "${width} × ${height}" else "Unknown"
}

data class PhotoAlbum(
    val name: String,
    val path: String,
    val photoCount: Int,
    val latestTimestampMs: Long,
    val coverUri: String?,
    val priorityRank: Int
)

class PhotoScanner(private val context: Context) {

    suspend fun scanPhotos(): List<PhotoItem> = withContext(Dispatchers.IO) {
        val byUri = LinkedHashMap<String, PhotoItem>()
        val collections = resolveImageCollections()

        for (collection in collections) {
            val loaded = queryCollectionSafely(collection, useFullProjection = true)
                ?: queryCollectionSafely(collection, useFullProjection = false)
                ?: emptyList()
            for (item in loaded) {
                byUri.putIfAbsent(item.uriString, item)
            }
        }

        // Deduplicate identical images reported under both VOLUME_EXTERNAL and EXTERNAL_CONTENT_URI
        val deduped = LinkedHashMap<String, PhotoItem>()
        for (item in byUri.values) {
            val key = "${item.id}|${item.displayName}|${item.sizeBytes}"
            deduped.putIfAbsent(key, item)
        }
        deduped.values.sortedByDescending { it.effectiveTimestampMs }
    }

    private fun resolveImageCollections(): List<Uri> {
        val uris = LinkedHashSet<Uri>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { uris.add(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)) }
            runCatching {
                val volumes = MediaStore.getExternalVolumeNames(context)
                for (vol in volumes) {
                    runCatching { uris.add(MediaStore.Images.Media.getContentUri(vol)) }
                }
            }
        }
        uris.add(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        return uris.toList()
    }

    private fun queryCollectionSafely(collection: Uri, useFullProjection: Boolean): List<PhotoItem>? {
        val projection = if (useFullProjection) {
            mutableListOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.WIDTH,
                MediaStore.Images.Media.HEIGHT,
                MediaStore.Images.Media.DATE_TAKEN,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.DATE_MODIFIED,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME
            ).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    add(MediaStore.Images.Media.RELATIVE_PATH)
                }
                @Suppress("DEPRECATION")
                add(MediaStore.Images.Media.DATA)
            }.toTypedArray()
        } else {
            arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.DATE_MODIFIED
            )
        }

        val sortOrder = if (useFullProjection) {
            "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
        } else {
            null
        }

        return try {
            val rows = mutableListOf<PhotoItem>()
            // Query with selection = null so OEM MediaStore rows with null/octet-stream MIME types are never silently dropped.
            context.contentResolver.query(collection, projection, null, null, sortOrder)?.use { cursor ->
                val idCol = cursor.getColumnIndex(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(MediaStore.Images.Media.MIME_TYPE)
                val sizeCol = cursor.getColumnIndex(MediaStore.Images.Media.SIZE)
                val widthCol = cursor.getColumnIndex(MediaStore.Images.Media.WIDTH)
                val heightCol = cursor.getColumnIndex(MediaStore.Images.Media.HEIGHT)
                val takenCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN)
                val addedCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)
                val modCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)
                val bucketCol = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                } else -1
                @Suppress("DEPRECATION")
                val dataCol = cursor.getColumnIndex(MediaStore.Images.Media.DATA)

                if (idCol < 0) return emptyList()

                while (cursor.moveToNext()) {
                    val id = runCatching { cursor.getLong(idCol) }.getOrDefault(-1L)
                    if (id < 0L) continue

                    val relPath = if (relPathCol >= 0) runCatching { cursor.getString(relPathCol) }.getOrNull().orEmpty() else ""
                    val dataPath = if (dataCol >= 0) runCatching { cursor.getString(dataCol) }.getOrNull().orEmpty() else ""
                    val rawName = if (nameCol >= 0) runCatching { cursor.getString(nameCol) }.getOrNull() else null
                    val displayName = rawName?.takeIf { it.isNotBlank() }
                        ?: dataPath.substringAfterLast('/').takeIf { it.isNotBlank() }
                        ?: "Photo_$id"

                    val rawMime = if (mimeCol >= 0) runCatching { cursor.getString(mimeCol) }.getOrNull() else null
                    if (!shouldIncludeMediaRow(rawMime, displayName)) continue

                    val mime = rawMime?.takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT)
                        ?: guessImageMime(displayName)
                    val size = if (sizeCol >= 0) runCatching { cursor.getLong(sizeCol) }.getOrDefault(0L).coerceAtLeast(0L) else 0L
                    val width = if (widthCol >= 0) runCatching { cursor.getInt(widthCol) }.getOrDefault(0).coerceAtLeast(0) else 0
                    val height = if (heightCol >= 0) runCatching { cursor.getInt(heightCol) }.getOrDefault(0).coerceAtLeast(0) else 0
                    val dateTaken = if (takenCol >= 0) runCatching { cursor.getLong(takenCol) }.getOrDefault(0L).coerceAtLeast(0L) else 0L
                    val dateAdded = if (addedCol >= 0) runCatching { cursor.getLong(addedCol) }.getOrDefault(0L).coerceAtLeast(0L) else 0L
                    val dateMod = if (modCol >= 0) runCatching { cursor.getLong(modCol) }.getOrDefault(0L).coerceAtLeast(0L) else 0L
                    val rawBucket = if (bucketCol >= 0) runCatching { cursor.getString(bucketCol) }.getOrNull() else null

                    val albumPath = when {
                        relPath.isNotBlank() -> relPath.trimEnd('/')
                        dataPath.isNotBlank() -> File(dataPath).parent.orEmpty()
                        else -> ""
                    }
                    val albumName = normalizeAlbumName(rawBucket, albumPath)
                    val uri = ContentUris.withAppendedId(collection, id)

                    rows.add(
                        PhotoItem(
                            id = id,
                            uriString = uri.toString(),
                            displayName = displayName,
                            albumName = albumName,
                            albumPath = albumPath.ifBlank { albumName },
                            mimeType = mime,
                            sizeBytes = size,
                            width = width,
                            height = height,
                            dateTakenMs = dateTaken,
                            dateAddedSec = dateAdded,
                            dateModifiedSec = dateMod
                        )
                    )
                }
            }
            rows
        } catch (err: Throwable) {
            Log.w(TAG, "Photo query failed (full=$useFullProjection, uri=$collection): ${err.javaClass.simpleName}: ${err.message}")
            null
        }
    }

    suspend fun deletePhotos(photos: List<PhotoItem>): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            var count = 0
            for (photo in photos) {
                val deleted = context.contentResolver.delete(photo.uri, null, null)
                if (deleted > 0) count++
            }
            if (count == 0 && photos.isNotEmpty()) {
                throw SecurityException("Permission required by Android to delete selected photo(s).")
            }
            count
        }
    }

    private fun normalizeAlbumName(bucket: String?, path: String): String {
        val candidate = bucket?.takeIf { it.isNotBlank() }
            ?: path.substringAfterLast('/', "").takeIf { it.isNotBlank() }
            ?: "Photos"
        val lower = candidate.lowercase(Locale.ROOT)
        val pathLower = path.lowercase(Locale.ROOT)
        return when {
            lower == "camera" || pathLower.contains("dcim/camera") -> "Camera"
            lower.contains("screenshot") || pathLower.contains("screenshots") -> "Screenshots"
            lower.contains("download") -> "Downloads"
            lower.contains("whatsapp") && (lower.contains("image") || pathLower.contains("whatsapp images")) ->
                "WhatsApp Images"
            else -> candidate
        }
    }

    companion object {
        private const val TAG = "PhotoScanner"

        private val allowedExtensions = setOf(
            "jpg", "jpeg", "jpe", "jfif", "pjpeg", "pjp", "png", "webp", "gif",
            "bmp", "heic", "heif", "avif", "dng", "tif", "tiff", "ico",
            "raw", "arw", "cr2", "nef", "orf", "rw2", "svg"
        )
        private val blockedVideoExtensions = setOf(
            "mp4", "mkv", "avi", "mov", "flv", "wmv", "webm", "ts", "m4v",
            "3gp", "m2ts", "mpg", "mpeg", "ogv", "mp3", "m4a", "aac", "wav", "flac", "ogg"
        )

        fun shouldIncludeMediaRow(rawMime: String?, displayName: String?): Boolean {
            val name = displayName.orEmpty().trim()
            if (name.startsWith(".pending-", ignoreCase = true) || name.startsWith(".trashed-", ignoreCase = true)) {
                return false
            }
            val mime = rawMime.orEmpty().trim().lowercase(Locale.ROOT)
            if (mime.startsWith("video/") || mime.startsWith("audio/")) return false

            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (ext in blockedVideoExtensions) return false

            if (mime.startsWith("image/")) return true
            if ((mime.isBlank() || mime == "application/octet-stream") && ext in allowedExtensions) return true
            return false
        }

        private fun guessImageMime(displayName: String): String {
            return when (displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                "heic" -> "image/heic"
                "heif" -> "image/heif"
                "avif" -> "image/avif"
                "bmp" -> "image/bmp"
                "svg" -> "image/svg+xml"
                else -> "image/jpeg"
            }
        }
    }
}

class PhotoRepository(
    private val scanner: PhotoScanner,
    private val dao: AppDao
) {
    private val _rawPhotos = MutableStateFlow<List<PhotoItem>>(emptyList())
    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    val allPhotosFlow: Flow<List<PhotoItem>> =
        combine(_rawPhotos, dao.observeFavoritePhotoUris()) { photos, favUris ->
            val favSet = favUris.toHashSet()
            photos.map { p -> p.copy(isFavorite = p.uriString in favSet) }
        }

    suspend fun refreshPhotos() {
        _isScanning.value = true
        try {
            _rawPhotos.value = scanner.scanPhotos()
        } finally {
            _isScanning.value = false
        }
    }

    suspend fun toggleFavorite(photo: PhotoItem) {
        if (photo.isFavorite) {
            dao.removePhotoFavorite(photo.uriString)
        } else {
            dao.addPhotoFavorite(PhotoFavoriteEntity(uriString = photo.uriString))
        }
    }

    suspend fun setFavorites(photos: List<PhotoItem>, favorite: Boolean) {
        for (p in photos) {
            if (favorite) {
                dao.addPhotoFavorite(PhotoFavoriteEntity(uriString = p.uriString))
            } else {
                dao.removePhotoFavorite(p.uriString)
            }
        }
    }

    suspend fun deletePhotos(photos: List<PhotoItem>): Result<Int> {
        val result = scanner.deletePhotos(photos)
        if (result.isSuccess) {
            for (p in photos) {
                dao.removePhotoFavorite(p.uriString)
            }
            refreshPhotos()
        }
        return result
    }

    suspend fun onExternalDeleteSuccess(photos: List<PhotoItem>) {
        for (p in photos) {
            dao.removePhotoFavorite(p.uriString)
        }
        refreshPhotos()
    }
}

fun buildPhotoAlbums(photos: List<PhotoItem>): List<PhotoAlbum> {
    return photos.groupBy { it.albumName }
        .map { (name, items) ->
            val rank = when (name) {
                "Camera" -> 0
                "Screenshots" -> 1
                "Downloads" -> 2
                "WhatsApp Images" -> 3
                else -> 4
            }
            val latest = items.maxByOrNull { it.effectiveTimestampMs }
            PhotoAlbum(
                name = name,
                path = latest?.albumPath ?: name,
                photoCount = items.size,
                latestTimestampMs = latest?.effectiveTimestampMs ?: 0L,
                coverUri = latest?.uriString,
                priorityRank = rank
            )
        }
        .sortedWith(compareBy<PhotoAlbum> { it.priorityRank }.thenByDescending { it.latestTimestampMs })
}
