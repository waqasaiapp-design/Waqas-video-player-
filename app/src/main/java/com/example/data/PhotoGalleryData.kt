package com.example.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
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

    private val allowedExtensions = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif", "dng"
    )
    private val blockedVideoExtensions = setOf(
        "mp4", "mkv", "avi", "mov", "flv", "wmv", "webm", "ts", "m4v", "3gp", "m2ts", "mpg", "mpeg", "ogv"
    )

    suspend fun scanPhotos(): List<PhotoItem> = withContext(Dispatchers.IO) {
        val results = mutableListOf<PhotoItem>()
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }

        val projection = mutableListOf(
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
            } else {
                @Suppress("DEPRECATION")
                add(MediaStore.Images.Media.DATA)
            }
        }.toTypedArray()

        // Explicitly filter ONLY image/* MIME types so videos are never queried
        val selection = "${MediaStore.Images.Media.MIME_TYPE} LIKE 'image/%'"
        val sortOrder = "${MediaStore.Images.Media.DATE_TAKEN} DESC, ${MediaStore.Images.Media.DATE_MODIFIED} DESC"

        runCatching {
            context.contentResolver.query(collection, projection, selection, null, sortOrder)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                val widthCol = cursor.getColumnIndex(MediaStore.Images.Media.WIDTH)
                val heightCol = cursor.getColumnIndex(MediaStore.Images.Media.HEIGHT)
                val takenCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN)
                val addedCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                val modCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
                val bucketCol = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                } else {
                    @Suppress("DEPRECATION")
                    cursor.getColumnIndex(MediaStore.Images.Media.DATA)
                }

                while (cursor.moveToNext()) {
                    val mime = (cursor.getString(mimeCol) ?: "").lowercase(Locale.ROOT)
                    if (!mime.startsWith("image/") || mime.startsWith("video/")) continue

                    val displayName = cursor.getString(nameCol) ?: continue
                    val ext = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    if (ext in blockedVideoExtensions) continue
                    if (ext.isNotEmpty() && ext !in allowedExtensions && mime != "image/svg+xml") continue

                    val size = cursor.getLong(sizeCol).coerceAtLeast(0L)
                    if (size <= 0L) continue

                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(collection, id)
                    val width = if (widthCol >= 0) cursor.getInt(widthCol).coerceAtLeast(0) else 0
                    val height = if (heightCol >= 0) cursor.getInt(heightCol).coerceAtLeast(0) else 0
                    val dateTaken = if (takenCol >= 0) cursor.getLong(takenCol).coerceAtLeast(0L) else 0L
                    val dateAdded = cursor.getLong(addedCol).coerceAtLeast(0L)
                    val dateMod = cursor.getLong(modCol).coerceAtLeast(0L)
                    val rawPath = if (pathCol >= 0) cursor.getString(pathCol) ?: "" else ""
                    val albumPath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        rawPath.trimEnd('/')
                    } else {
                        File(rawPath).parent ?: ""
                    }
                    val rawBucket = if (bucketCol >= 0) cursor.getString(bucketCol) else null
                    val albumName = normalizeAlbumName(rawBucket, albumPath)

                    results.add(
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
        }
        results.sortedByDescending { it.effectiveTimestampMs }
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
            ?: path.substringAfterLast('/', "Photos")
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
