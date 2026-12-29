package com.example.camera

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import com.example.data.db.AppDao
import com.example.data.db.MediaRecordEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext

/**
 * Manages recorded videos stored in MediaStore under WAQAS VIDEO RECORDINGS
 * (Movies/WAQAS VIDEO RECORDINGS, DCIM/WAQAS VIDEO RECORDINGS, or Downloads/WAQAS VIDEO RECORDINGS).
 * Nothing is ever uploaded to any server.
 */
class CameraRepository(
    private val context: Context,
    private val appDao: AppDao
) {
    private val scannedItems = MutableStateFlow<List<RecordedMediaItem>>(emptyList())

    val recordings: Flow<List<RecordedMediaItem>> = combine(
        scannedItems,
        appDao.observeAllRecords()
    ) { items, dbRecords ->
        val favMap = dbRecords.associate { it.uriString to it.isFavorite }
        items.map { item ->
            item.copy(isFavorite = favMap[item.uriString] == true)
        }
    }

    suspend fun refreshRecordings() = withContext(Dispatchers.IO) {
        val result = mutableListOf<RecordedMediaItem>()
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }

        val projection = buildList {
            add(MediaStore.Video.Media._ID)
            add(MediaStore.Video.Media.DISPLAY_NAME)
            add(MediaStore.Video.Media.TITLE)
            add(MediaStore.Video.Media.DURATION)
            add(MediaStore.Video.Media.SIZE)
            add(MediaStore.Video.Media.WIDTH)
            add(MediaStore.Video.Media.HEIGHT)
            add(MediaStore.Video.Media.DATE_ADDED)
            add(MediaStore.Video.Media.MIME_TYPE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Video.Media.RELATIVE_PATH)
                add(MediaStore.Video.Media.IS_PENDING)
            } else {
                @Suppress("DEPRECATION")
                add(MediaStore.Video.Media.DATA)
            }
        }.toTypedArray()

        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
        } else {
            @Suppress("DEPRECATION")
            "${MediaStore.Video.Media.DATA} LIKE ?"
        }
        val selectionArgs = arrayOf("%$WAQAS_RECORDINGS_FOLDER%")
        val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC"

        runCatching {
            context.contentResolver.query(
                collection,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.TITLE)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val widthCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
                val heightCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
                val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
                } else {
                    @Suppress("DEPRECATION")
                    cursor.getColumnIndex(MediaStore.Video.Media.DATA)
                }
                val pendingCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Video.Media.IS_PENDING)
                } else -1

                while (cursor.moveToNext()) {
                    if (pendingCol >= 0 && cursor.getInt(pendingCol) == 1) continue
                    val id = cursor.getLong(idCol)
                    val displayName = cursor.getString(nameCol) ?: "recording_$id.mp4"
                    val title = cursor.getString(titleCol) ?: displayName.substringBeforeLast('.')
                    val durationMs = cursor.getLong(durCol).coerceAtLeast(0L)
                    val sizeBytes = cursor.getLong(sizeCol).coerceAtLeast(0L)
                    val width = cursor.getInt(widthCol).coerceAtLeast(0)
                    val height = cursor.getInt(heightCol).coerceAtLeast(0)
                    val dateAdded = cursor.getLong(dateCol).coerceAtLeast(0L)
                    val mime = cursor.getString(mimeCol) ?: "video/mp4"
                    val folder = if (pathCol >= 0) cursor.getString(pathCol) ?: WAQAS_RECORDINGS_FOLDER else WAQAS_RECORDINGS_FOLDER
                    val uri = ContentUris.withAppendedId(collection, id)
                    result.add(
                        RecordedMediaItem(
                            id = id,
                            uriString = uri.toString(),
                            displayName = displayName,
                            title = title,
                            durationMs = durationMs,
                            sizeBytes = sizeBytes,
                            width = width,
                            height = height,
                            dateAddedSec = dateAdded,
                            mimeType = mime,
                            folderPath = folder
                        )
                    )
                }
            }
        }
        scannedItems.value = result
    }

    suspend fun toggleFavorite(item: RecordedMediaItem) = withContext(Dispatchers.IO) {
        val existing = appDao.getRecord(item.uriString)
        val newFav = !item.isFavorite
        if (existing != null) {
            appDao.setFavorite(item.uriString, newFav)
        } else {
            appDao.upsertRecord(
                MediaRecordEntity(
                    uriString = item.uriString,
                    title = item.title,
                    fileName = item.displayName,
                    folderName = WAQAS_RECORDINGS_FOLDER,
                    mimeType = item.mimeType,
                    durationMs = item.durationMs,
                    sizeBytes = item.sizeBytes,
                    isVideo = true,
                    width = item.width,
                    height = item.height,
                    isFavorite = newFav
                )
            )
        }
    }

    suspend fun renameRecording(item: RecordedMediaItem, newName: String): Result<String> =
        withContext(Dispatchers.IO) {
            val trimmed = newName.trim().ifBlank {
                return@withContext Result.failure(IllegalArgumentException("Name cannot be empty"))
            }
            val ext = item.displayName.substringAfterLast('.', "mp4")
            val finalName = if (trimmed.contains('.')) trimmed else "$trimmed.$ext"
            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, finalName)
                }
                val rows = context.contentResolver.update(item.uri, values, null, null)
                if (rows <= 0) {
                    error("Android prevented renaming this file.")
                }
                refreshRecordings()
                finalName
            }
        }

    suspend fun deleteDirectlyOrRequireApproval(item: RecordedMediaItem): Boolean =
        withContext(Dispatchers.IO) {
            val deleted = runCatching {
                context.contentResolver.delete(item.uri, null, null) > 0
            }.getOrDefault(false)
            if (deleted) {
                appDao.deleteRecord(item.uriString)
                refreshRecordings()
            }
            deleted
        }
}
