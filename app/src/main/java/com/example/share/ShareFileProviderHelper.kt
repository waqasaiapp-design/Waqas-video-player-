package com.example.share

import android.content.ContentUris
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Real offline scanner & SAF helper for shareable files:
 * - Videos, Photos, Music via MediaStore
 * - Installed Apps (base APK paths where Android permits)
 * - Documents / APKs via MediaStore.Files
 * - Entire folders & arbitrary files via SAF DocumentTree / OpenMultipleDocuments
 */
class ShareFileProviderHelper(private val context: Context) {

    suspend fun scanVideos(): List<ShareableFile> = withContext(Dispatchers.IO) {
        val list = mutableListOf<ShareableFile>()
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.SIZE
        )
        runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
            )?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val mimeIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
                val sizeIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                while (c.moveToNext()) {
                    val id = c.getLong(idIdx)
                    val name = c.getString(nameIdx) ?: continue
                    val size = c.getLong(sizeIdx)
                    val mime = c.getString(mimeIdx) ?: "video/mp4"
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                    list.add(
                        ShareableFile(
                            id = "vid_$id",
                            uriString = uri.toString(),
                            name = name,
                            mimeType = mime,
                            sizeBytes = size,
                            category = ShareCategory.VIDEOS,
                            thumbnailUri = uri.toString()
                        )
                    )
                }
            }
        }
        list
    }

    suspend fun scanPhotos(): List<ShareableFile> = withContext(Dispatchers.IO) {
        val list = mutableListOf<ShareableFile>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.SIZE
        )
        runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.Images.Media.MIME_TYPE} LIKE ?",
                arrayOf("image/%"),
                "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
            )?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val mimeIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                val sizeIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                while (c.moveToNext()) {
                    val id = c.getLong(idIdx)
                    val name = c.getString(nameIdx) ?: continue
                    val size = c.getLong(sizeIdx)
                    val mime = c.getString(mimeIdx) ?: "image/jpeg"
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    list.add(
                        ShareableFile(
                            id = "img_$id",
                            uriString = uri.toString(),
                            name = name,
                            mimeType = mime,
                            sizeBytes = size,
                            category = ShareCategory.PHOTOS,
                            thumbnailUri = uri.toString()
                        )
                    )
                }
            }
        }
        list
    }

    suspend fun scanMusic(): List<ShareableFile> = withContext(Dispatchers.IO) {
        val list = mutableListOf<ShareableFile>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.ALBUM_ID
        )
        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.Audio.Media.MIME_TYPE} LIKE ?",
                arrayOf("audio/%"),
                "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"
            )?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameIdx = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val mimeIdx = c.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                val sizeIdx = c.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val albumIdx = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                while (c.moveToNext()) {
                    val id = c.getLong(idIdx)
                    val name = c.getString(nameIdx) ?: continue
                    val size = c.getLong(sizeIdx)
                    val mime = c.getString(mimeIdx) ?: "audio/mpeg"
                    val albumId = c.getLong(albumIdx)
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    val artUri = if (albumId > 0L) "content://media/external/audio/albumart/$albumId" else null
                    list.add(
                        ShareableFile(
                            id = "aud_$id",
                            uriString = uri.toString(),
                            name = name,
                            mimeType = mime,
                            sizeBytes = size,
                            category = ShareCategory.MUSIC,
                            thumbnailUri = artUri
                        )
                    )
                }
            }
        }
        list
    }

    suspend fun scanInstalledApps(): List<ShareableFile> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val list = mutableListOf<ShareableFile>()
        runCatching {
            val apps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
            }
            apps.filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
                .forEach { info ->
                    val sourceDir = info.sourceDir ?: return@forEach
                    val apkFile = File(sourceDir)
                    if (!apkFile.canRead() || apkFile.length() <= 0L) return@forEach
                    val label = pm.getApplicationLabel(info).toString().trim().ifBlank { info.packageName }
                    val safeName = "${ShareCrypto.sanitizeFileName(label)}.apk"
                    val contentUri = runCatching {
                        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
                    }.getOrElse { Uri.fromFile(apkFile) }
                    val hasSplits = !info.splitSourceDirs.isNullOrEmpty()
                    list.add(
                        ShareableFile(
                            id = "app_${info.packageName}",
                            uriString = contentUri.toString(),
                            name = safeName,
                            mimeType = "application/vnd.android.package-archive",
                            sizeBytes = apkFile.length(),
                            category = ShareCategory.APPS,
                            packageName = info.packageName,
                            isSplitApk = hasSplits
                        )
                    )
                }
        }
        list.sortedBy { it.name.lowercase() }
    }

    suspend fun scanDocumentsAndApks(): List<ShareableFile> = withContext(Dispatchers.IO) {
        val list = mutableListOf<ShareableFile>()
        val allowedExt = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "zip", "rar", "7z", "apk", "csv", "json", "epub")
        val uri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.SIZE
        )
        runCatching {
            context.contentResolver.query(
                uri,
                projection,
                "${MediaStore.Files.FileColumns.SIZE} > 0",
                null,
                "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
            )?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameIdx = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val mimeIdx = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
                val sizeIdx = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                var count = 0
                while (c.moveToNext() && count < 400) {
                    val id = c.getLong(idIdx)
                    val name = c.getString(nameIdx) ?: continue
                    val ext = name.substringAfterLast('.', "").lowercase()
                    if (ext !in allowedExt) continue
                    val size = c.getLong(sizeIdx)
                    val mime = c.getString(mimeIdx)
                        ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                        ?: "application/octet-stream"
                    val itemUri = ContentUris.withAppendedId(uri, id)
                    list.add(
                        ShareableFile(
                            id = "doc_$id",
                            uriString = itemUri.toString(),
                            name = name,
                            mimeType = mime,
                            sizeBytes = size,
                            category = ShareCategory.DOCUMENTS
                        )
                    )
                    count++
                }
            }
        }
        list
    }

    suspend fun resolveSafUris(uris: List<Uri>): List<ShareableFile> = withContext(Dispatchers.IO) {
        uris.mapNotNull { uri -> resolveSingleUri(uri) }
    }

    private fun resolveSingleUri(uri: Uri): ShareableFile? {
        return runCatching {
            var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file_${System.currentTimeMillis()}"
            var size = 0L
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nIdx >= 0) c.getString(nIdx)?.let { name = it }
                    if (sIdx >= 0) size = c.getLong(sIdx)
                }
            }
            val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
            val cat = when {
                mime.startsWith("video/") -> ShareCategory.VIDEOS
                mime.startsWith("image/") -> ShareCategory.PHOTOS
                mime.startsWith("audio/") -> ShareCategory.MUSIC
                name.endsWith(".apk", ignoreCase = true) -> ShareCategory.APPS
                else -> ShareCategory.DOCUMENTS
            }
            ShareableFile(
                id = "saf_${uri.hashCode()}_${System.nanoTime()}",
                uriString = uri.toString(),
                name = name,
                mimeType = mime,
                sizeBytes = size,
                category = cat,
                thumbnailUri = if (cat == ShareCategory.PHOTOS || cat == ShareCategory.VIDEOS) uri.toString() else null
            )
        }.getOrNull()
    }

    /**
     * Recursively enumerates all files inside an SAF DocumentTree folder URI.
     */
    suspend fun resolveFolderTree(treeUri: Uri): List<ShareableFile> = withContext(Dispatchers.IO) {
        val result = mutableListOf<ShareableFile>()
        runCatching {
            val rootDocId = android.provider.DocumentsContract.getTreeDocumentId(treeUri)
            walkTree(treeUri, rootDocId, "", result, maxFiles = 500)
        }
        result
    }

    private fun walkTree(
        treeUri: Uri,
        parentDocId: String,
        relPath: String,
        out: MutableList<ShareableFile>,
        maxFiles: Int
    ) {
        if (out.size >= maxFiles) return
        val childrenUri = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val proj = arrayOf(
            android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE,
            android.provider.DocumentsContract.Document.COLUMN_SIZE
        )
        context.contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
            while (c.moveToNext() && out.size < maxFiles) {
                val docId = c.getString(0) ?: continue
                val name = c.getString(1) ?: "item"
                val mime = c.getString(2) ?: "application/octet-stream"
                val size = c.getLong(3)
                if (mime == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) {
                    val nextPath = if (relPath.isBlank()) name else "$relPath/$name"
                    walkTree(treeUri, docId, nextPath, out, maxFiles)
                } else {
                    val fileUri = android.provider.DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    out.add(
                        ShareableFile(
                            id = "dir_${docId.hashCode()}",
                            uriString = fileUri.toString(),
                            name = name,
                            mimeType = mime,
                            sizeBytes = size,
                            category = ShareCategory.FOLDERS,
                            relativePath = relPath
                        )
                    )
                }
            }
        }
    }
}
