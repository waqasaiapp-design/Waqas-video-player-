package com.example.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaFormat
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MediaScanner(private val context: Context) {

    suspend fun scanVideos(): List<MediaItemModel> = withContext(Dispatchers.IO) {
        val results = mutableListOf<MediaItemModel>()
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }

        val projection = mutableListOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.TITLE,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Video.Media.RELATIVE_PATH)
            } else {
                @Suppress("DEPRECATION")
                add(MediaStore.Video.Media.DATA)
            }
        }.toTypedArray()

        val sortOrder = "${MediaStore.Video.Media.DATE_MODIFIED} DESC"

        runCatching {
            context.contentResolver.query(collection, projection, null, null, sortOrder)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val titleCol = cursor.getColumnIndex(MediaStore.Video.Media.TITLE)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val addedCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val modCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
                val widthCol = cursor.getColumnIndex(MediaStore.Video.Media.WIDTH)
                val heightCol = cursor.getColumnIndex(MediaStore.Video.Media.HEIGHT)
                val bucketCol = cursor.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
                } else {
                    @Suppress("DEPRECATION")
                    cursor.getColumnIndex(MediaStore.Video.Media.DATA)
                }

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(collection, id)
                    val displayName = cursor.getString(nameCol) ?: "Video $id"
                    val rawTitle = if (titleCol >= 0) cursor.getString(titleCol) else null
                    val title = if (!rawTitle.isNullOrBlank()) rawTitle else displayName.substringBeforeLast('.')
                    val duration = cursor.getLong(durCol).coerceAtLeast(0L)
                    val size = cursor.getLong(sizeCol).coerceAtLeast(0L)
                    val dateAdded = cursor.getLong(addedCol).coerceAtLeast(0L)
                    val dateMod = cursor.getLong(modCol).coerceAtLeast(0L)
                    val mime = cursor.getString(mimeCol) ?: "video/*"
                    val width = if (widthCol >= 0) cursor.getInt(widthCol) else 0
                    val height = if (heightCol >= 0) cursor.getInt(heightCol) else 0
                    val rawPath = if (relPathCol >= 0) cursor.getString(relPathCol) ?: "" else ""
                    val folderPath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        rawPath.trimEnd('/')
                    } else {
                        File(rawPath).parent ?: ""
                    }
                    val folderName = (if (bucketCol >= 0) cursor.getString(bucketCol) else null)
                        ?.takeIf { it.isNotBlank() }
                        ?: folderPath.substringAfterLast('/', "Internal")

                    if (size <= 0L && duration <= 0L) continue

                    results.add(
                        MediaItemModel(
                            id = "v_$id",
                            uriString = uri.toString(),
                            title = title,
                            fileName = displayName,
                            folderName = folderName,
                            folderPath = folderPath.ifBlank { folderName },
                            mimeType = mime,
                            durationMs = duration,
                            sizeBytes = size,
                            dateAddedSec = dateAdded,
                            dateModifiedSec = dateMod,
                            width = width,
                            height = height,
                            isVideo = true
                        )
                    )
                }
            }
        }
        results
    }

    suspend fun scanAudio(): List<MediaItemModel> = withContext(Dispatchers.IO) {
        val results = mutableListOf<MediaItemModel>()
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val albumArtBase = Uri.parse("content://media/external/audio/albumart")
        val blockedExtensions = setOf(
            "mp4", "mkv", "avi", "mov", "flv", "wmv", "jpg", "jpeg", "png", "webp", "gif", "bmp"
        )

        val projection = mutableListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.MIME_TYPE
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Audio.Media.RELATIVE_PATH)
            } else {
                @Suppress("DEPRECATION")
                add(MediaStore.Audio.Media.DATA)
            }
        }.toTypedArray()

        // Strictly query ONLY audio/* files
        val selection = "${MediaStore.Audio.Media.MIME_TYPE} LIKE 'audio/%'"
        val sortOrder = "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"

        runCatching {
            context.contentResolver.query(collection, projection, selection, null, sortOrder)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val titleCol = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                val albumIdCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val addedCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val modCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                } else {
                    @Suppress("DEPRECATION")
                    cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                }

                while (cursor.moveToNext()) {
                    val mime = (cursor.getString(mimeCol) ?: "").lowercase(Locale.ROOT)
                    if (!mime.startsWith("audio/")) continue
                    val displayName = cursor.getString(nameCol) ?: continue
                    val ext = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    if (ext in blockedExtensions) continue

                    val size = cursor.getLong(sizeCol).coerceAtLeast(0L)
                    if (size <= 0L) continue

                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(collection, id)
                    val rawTitle = if (titleCol >= 0) cursor.getString(titleCol) else null
                    val title = if (!rawTitle.isNullOrBlank()) rawTitle else displayName.substringBeforeLast('.')
                    val artist = (if (artistCol >= 0) cursor.getString(artistCol) else null)
                        ?.takeUnless { it.isBlank() || it == "<unknown>" } ?: "Unknown Artist"
                    val album = (if (albumCol >= 0) cursor.getString(albumCol) else null)
                        ?.takeUnless { it.isBlank() || it == "<unknown>" } ?: "Unknown Album"
                    val albumId = if (albumIdCol >= 0) cursor.getLong(albumIdCol) else -1L
                    val artUri = if (albumId > 0L) ContentUris.withAppendedId(albumArtBase, albumId).toString() else null
                    val duration = cursor.getLong(durCol).coerceAtLeast(0L)
                    val dateAdded = cursor.getLong(addedCol).coerceAtLeast(0L)
                    val dateMod = cursor.getLong(modCol).coerceAtLeast(0L)
                    val rawPath = if (pathCol >= 0) cursor.getString(pathCol) ?: "" else ""
                    val folderPath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        rawPath.trimEnd('/')
                    } else {
                        File(rawPath).parent ?: ""
                    }
                    val folderName = folderPath.substringAfterLast('/', "Music").ifBlank { "Music" }

                    results.add(
                        MediaItemModel(
                            id = "a_$id",
                            uriString = uri.toString(),
                            title = title,
                            fileName = displayName,
                            folderName = folderName,
                            folderPath = folderPath.ifBlank { folderName },
                            mimeType = mime,
                            durationMs = duration,
                            sizeBytes = size,
                            dateAddedSec = dateAdded,
                            dateModifiedSec = dateMod,
                            isVideo = false,
                            artist = artist,
                            album = album,
                            albumArtUri = artUri
                        )
                    )
                }
            }
        }
        results
    }

    suspend fun buildItemFromUri(uri: Uri, mimeOverride: String? = null): MediaItemModel =
        withContext(Dispatchers.IO) {
            var displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "External Media"
            var sizeBytes = 0L

            if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
                runCatching {
                    context.contentResolver.query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                        null,
                        null,
                        null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (nameIdx >= 0) cursor.getString(nameIdx)?.let { displayName = it }
                            if (sizeIdx >= 0) sizeBytes = cursor.getLong(sizeIdx).coerceAtLeast(0L)
                        }
                    }
                }
            } else if (uri.scheme == ContentResolver.SCHEME_FILE) {
                val file = uri.path?.let { File(it) }
                if (file != null && file.exists()) {
                    displayName = file.name
                    sizeBytes = file.length()
                }
            }

            val detectedMime = mimeOverride
                ?: context.contentResolver.getType(uri)
                ?: guessMimeFromName(displayName)
            val isVideo = !detectedMime.startsWith("audio/")

            var duration = 0L
            var width = 0
            var height = 0
            runCatching {
                val retriever = MediaMetadataRetriever()
                retriever.setDataSource(context, uri)
                duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                retriever.release()
            }

            MediaItemModel(
                id = "ext_${uri.hashCode()}",
                uriString = uri.toString(),
                title = displayName.substringBeforeLast('.'),
                fileName = displayName,
                folderName = "External",
                folderPath = uri.scheme ?: "content",
                mimeType = detectedMime,
                durationMs = duration,
                sizeBytes = sizeBytes,
                dateAddedSec = System.currentTimeMillis() / 1000L,
                dateModifiedSec = System.currentTimeMillis() / 1000L,
                width = width,
                height = height,
                isVideo = isVideo
            )
        }

    suspend fun extractDetails(item: MediaItemModel): MediaDetailsInfo = withContext(Dispatchers.IO) {
        var bitrate = "Unknown"
        var rotation = "0°"
        var frameRate = "Unknown"
        var videoCodec = "Unknown"
        var audioCodec = "Unknown"
        var width = item.width
        var height = item.height
        var duration = item.durationMs

        runCatching {
            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(context, item.uri)
            if (duration <= 0L) {
                duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            }
            if (width <= 0) {
                width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            }
            if (height <= 0) {
                height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()?.let { br ->
                bitrate = "${br / 1000} kbps"
            }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.let { rot ->
                rotation = "${rot}°"
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.let { fps ->
                    frameRate = "$fps fps"
                }
            }
            retriever.release()
        }

        runCatching {
            val extractor = MediaExtractor()
            extractor.setDataSource(context, item.uri, null)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && videoCodec == "Unknown") {
                    videoCodec = mime.removePrefix("video/").uppercase()
                    if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        frameRate = "${format.getInteger(MediaFormat.KEY_FRAME_RATE)} fps"
                    }
                } else if (mime.startsWith("audio/") && audioCodec == "Unknown") {
                    audioCodec = mime.removePrefix("audio/").uppercase()
                }
            }
            extractor.release()
        }

        val dateFormat = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())
        val modStr = if (item.dateModifiedSec > 0L) {
            dateFormat.format(Date(item.dateModifiedSec * 1000L))
        } else {
            "Unknown"
        }

        MediaDetailsInfo(
            title = item.title,
            fileName = item.fileName,
            uri = item.uriString,
            folder = item.folderPath,
            mimeType = item.mimeType,
            fileSizeFormatted = formatBytes(item.sizeBytes),
            durationFormatted = formatDuration(duration),
            resolution = if (width > 0 && height > 0) "${width} × ${height}" else "Audio / Unknown",
            frameRate = frameRate,
            bitrate = bitrate,
            videoCodec = videoCodec,
            audioCodec = audioCodec,
            rotation = rotation,
            dateModified = modStr
        )
    }

    suspend fun renameMedia(item: MediaItemModel, newBaseName: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val sanitized = newBaseName.trim().replace(Regex("[/\\\\:*?\"<>|]"), "_")
                require(sanitized.isNotBlank()) { "Invalid file name" }
                val ext = item.fileName.substringAfterLast('.', "")
                val fullNewName = if (ext.isNotBlank() && !sanitized.endsWith(".$ext", ignoreCase = true)) {
                    "$sanitized.$ext"
                } else {
                    sanitized
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fullNewName)
                }
                val updated = context.contentResolver.update(item.uri, values, null, null)
                if (updated <= 0) {
                    throw SecurityException("Permission denied or file cannot be renamed on this storage.")
                }
                fullNewName
            }
        }

    suspend fun deleteMedia(item: MediaItemModel): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val deleted = context.contentResolver.delete(item.uri, null, null)
                if (deleted <= 0) {
                    throw SecurityException("Permission required by Android to delete this file.")
                }
            }
        }

    private fun guessMimeFromName(fileName: String): String {
        return when (fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "avi" -> "video/x-msvideo"
            "mov" -> "video/quicktime"
            "flv" -> "video/x-flv"
            "wmv" -> "video/x-ms-wmv"
            "webm" -> "video/webm"
            "ts", "m2ts" -> "video/mp2t"
            "3gp" -> "video/3gpp"
            "mp3" -> "audio/mpeg"
            "aac", "m4a" -> "audio/mp4"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "ac3" -> "audio/ac3"
            "ogg", "opus" -> "audio/ogg"
            else -> "video/*"
        }
    }
}

fun formatDuration(durationMs: Long): String {
    if (durationMs <= 0L) return "00:00"
    val totalSeconds = durationMs / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unitIdx = 0
    while (value >= 1024.0 && unitIdx < units.lastIndex) {
        value /= 1024.0
        unitIdx++
    }
    return String.format(Locale.US, if (unitIdx <= 1) "%.0f %s" else "%.1f %s", value, units[unitIdx])
}
