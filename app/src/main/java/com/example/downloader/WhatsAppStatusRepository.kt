package com.example.downloader

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.ArrayDeque
import java.util.Locale

enum class WhatsAppSource(
    val displayName: String,
    val shortLabel: String,
    val packageName: String,
    val safRelativePath: String,
    val legacyRelativePaths: List<String>
) {
    WHATSAPP(
        displayName = "WhatsApp",
        shortLabel = "WhatsApp",
        packageName = "com.whatsapp",
        safRelativePath = "Android/media/com.whatsapp/WhatsApp/Media/.Statuses",
        legacyRelativePaths = listOf(
            "Android/media/com.whatsapp/WhatsApp/Media/.Statuses",
            "WhatsApp/Media/.Statuses"
        )
    ),
    BUSINESS(
        displayName = "WhatsApp Business",
        shortLabel = "WA Business",
        packageName = "com.whatsapp.w4b",
        safRelativePath = "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/.Statuses",
        legacyRelativePaths = listOf(
            "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/.Statuses",
            "WhatsApp Business/Media/.Statuses"
        )
    )
}

enum class StatusSourceFilter(val label: String) {
    ALL("All"),
    WHATSAPP("WhatsApp"),
    BUSINESS("WA Business")
}

enum class StatusMediaFilter(val label: String) {
    ALL("All"),
    VIDEOS("Videos"),
    PHOTOS("Photos")
}

data class WhatsAppStatusItem(
    val id: String,
    val uri: Uri,
    val fileName: String,
    val mimeType: String,
    val kind: MediaKind,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val source: WhatsAppSource,
    val isSaved: Boolean = false
)

data class SavedStatusResult(
    val uri: Uri,
    val mimeType: String,
    val fileName: String,
    val displayPath: String,
    val kind: MediaKind
)

data class WhatsAppStatusLoadResult(
    val items: List<WhatsAppStatusItem>,
    val connectedSources: Set<WhatsAppSource>,
    val hasLegacyAccess: Boolean,
    val needsFolderPermission: Boolean
)

/**
 * Play-Policy compliant WhatsApp & WhatsApp Business Status reader/saver.
 * Uses Android Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`) with persisted read grants
 * (no `MANAGE_EXTERNAL_STORAGE` required) and legacy direct reads on Android 7–10 when available.
 * Saves selected statuses into public Gallery folders (`Movies/WAQAS Status` or `Pictures/WAQAS Status`).
 */
class WhatsAppStatusRepository(private val context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getSavedTreeUri(source: WhatsAppSource): Uri? {
        val raw = prefs.getString(treeKey(source), null).orEmpty()
        if (raw.isBlank()) return null
        val parsed = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val stillPersisted = context.contentResolver.persistedUriPermissions.any { perm ->
            perm.uri == parsed && perm.isReadPermission
        }
        return if (stillPersisted) parsed else null
    }

    fun getConnectedSources(): Set<WhatsAppSource> {
        return WhatsAppSource.entries.filter { getSavedTreeUri(it) != null }.toSet()
    }

    fun saveTreePermission(source: WhatsAppSource, uri: Uri): Boolean {
        return runCatching {
            val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, takeFlags)
            prefs.edit().putString(treeKey(source), uri.toString()).apply()
            true
        }.getOrDefault(false)
    }

    fun disconnectSource(source: WhatsAppSource) {
        val existing = prefs.getString(treeKey(source), null)
        if (!existing.isNullOrBlank()) {
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    Uri.parse(existing),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
        prefs.edit().remove(treeKey(source)).apply()
    }

    fun createOpenFolderIntent(source: WhatsAppSource): Intent {
        val initialUri = buildInitialTreeUri(source)
        return Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, initialUri)
            }
        }
    }

    suspend fun loadStatuses(sourceFilter: StatusSourceFilter = StatusSourceFilter.ALL): WhatsAppStatusLoadResult =
        withContext(Dispatchers.IO) {
            val savedKeys = getSavedKeys()
            val connected = getConnectedSources()
            val targetSources = when (sourceFilter) {
                StatusSourceFilter.ALL -> WhatsAppSource.entries
                StatusSourceFilter.WHATSAPP -> listOf(WhatsAppSource.WHATSAPP)
                StatusSourceFilter.BUSINESS -> listOf(WhatsAppSource.BUSINESS)
            }

            val collected = LinkedHashMap<String, WhatsAppStatusItem>()
            var foundLegacyDir = false

            for (source in targetSources) {
                val treeUri = getSavedTreeUri(source)
                if (treeUri != null) {
                    val safItems = readStatusesFromTree(treeUri, source, savedKeys)
                    safItems.forEach { item ->
                        collected[item.id] = item
                    }
                }
                // Also inspect legacy direct folders (works on Android 7–10 without SAF prompt)
                val legacyItems = readStatusesFromLegacyFolders(source, savedKeys)
                if (legacyItems.isNotEmpty()) {
                    foundLegacyDir = true
                    legacyItems.forEach { item ->
                        val dedupKey = "${source.name}:${item.fileName}:${item.sizeBytes}"
                        if (collected.values.none { "${it.source.name}:${it.fileName}:${it.sizeBytes}" == dedupKey }) {
                            collected[item.id] = item
                        }
                    }
                } else if (hasReadableLegacyStatusesDir(source)) {
                    foundLegacyDir = true
                }
            }

            val sorted = collected.values.sortedByDescending { it.lastModifiedMs }
            val needsPermission = when (sourceFilter) {
                StatusSourceFilter.ALL -> connected.isEmpty() && !foundLegacyDir
                StatusSourceFilter.WHATSAPP -> WhatsAppSource.WHATSAPP !in connected && !hasReadableLegacyStatusesDir(WhatsAppSource.WHATSAPP)
                StatusSourceFilter.BUSINESS -> WhatsAppSource.BUSINESS !in connected && !hasReadableLegacyStatusesDir(WhatsAppSource.BUSINESS)
            }

            WhatsAppStatusLoadResult(
                items = sorted,
                connectedSources = connected,
                hasLegacyAccess = foundLegacyDir,
                needsFolderPermission = needsPermission
            )
        }

    private fun readStatusesFromTree(
        treeUri: Uri,
        source: WhatsAppSource,
        savedKeys: Set<String>
    ): List<WhatsAppStatusItem> {
        return runCatching {
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val statusFolderDocIds = findStatusFolderDocIds(treeUri, rootDocId, source)
            val targets = if (statusFolderDocIds.isNotEmpty()) statusFolderDocIds else listOf(rootDocId)
            val results = mutableListOf<WhatsAppStatusItem>()
            targets.forEach { folderDocId ->
                results.addAll(listDirectMediaChildren(treeUri, folderDocId, source, savedKeys))
            }
            results
        }.getOrDefault(emptyList())
    }

    /**
     * Walks up to 5 directory levels inside the user-selected SAF tree to locate `.Statuses`
     * even if the user granted a parent folder like `WhatsApp/Media` or `Android/media`.
     */
    private fun findStatusFolderDocIds(
        treeUri: Uri,
        rootDocId: String,
        source: WhatsAppSource
    ): List<String> {
        val lastName = rootDocId.substringAfterLast('/').substringAfterLast(':').trim()
        if (lastName.equals(STATUSES_DIR_NAME, ignoreCase = true)) {
            return listOf(rootDocId)
        }
        val queue = ArrayDeque<Pair<String, Int>>()
        queue.add(rootDocId to 0)
        val matched = mutableListOf<String>()
        var visited = 0
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        while (queue.isNotEmpty() && visited < MAX_SAF_DIRS_SCAN) {
            val (currentDocId, depth) = queue.removeFirst()
            visited++
            if (depth > 4) continue
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, currentDocId)
            runCatching {
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    while (cursor.moveToNext()) {
                        if (idIdx < 0 || nameIdx < 0 || mimeIdx < 0) continue
                        val childId = cursor.getString(idIdx).orEmpty()
                        val childName = cursor.getString(nameIdx).orEmpty()
                        val childMime = cursor.getString(mimeIdx).orEmpty()
                        if (childMime != DocumentsContract.Document.MIME_TYPE_DIR) continue
                        if (childName.equals(STATUSES_DIR_NAME, ignoreCase = true)) {
                            val lowerId = childId.lowercase(Locale.US)
                            val belongsToOther = when (source) {
                                WhatsAppSource.WHATSAPP -> lowerId.contains("com.whatsapp.w4b") || lowerId.contains("whatsapp business")
                                WhatsAppSource.BUSINESS -> lowerId.contains("com.whatsapp/") && !lowerId.contains("w4b")
                            }
                            if (!belongsToOther) {
                                matched.add(childId)
                            }
                        } else if (shouldDescendIntoDir(childName)) {
                            queue.add(childId to (depth + 1))
                        }
                    }
                }
            }
        }
        return matched
    }

    private fun shouldDescendIntoDir(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        return lower == "android" ||
            lower == "media" ||
            lower == "com.whatsapp" ||
            lower == "com.whatsapp.w4b" ||
            lower == "whatsapp" ||
            lower == "whatsapp business" ||
            lower == "statuses" ||
            lower == ".statuses"
    }

    private fun listDirectMediaChildren(
        treeUri: Uri,
        folderDocId: String,
        source: WhatsAppSource,
        savedKeys: Set<String>
    ): List<WhatsAppStatusItem> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, folderDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        val items = mutableListOf<WhatsAppStatusItem>()
        runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                while (cursor.moveToNext()) {
                    if (idIdx < 0 || nameIdx < 0) continue
                    val docId = cursor.getString(idIdx).orEmpty()
                    val name = cursor.getString(nameIdx).orEmpty()
                    val rawMime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                    if (rawMime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                    val modified = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                    val kind = inferStatusKind(name, rawMime) ?: continue
                    if (size <= 0L) continue
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    val mime = resolveMimeType(name, rawMime, kind)
                    val key = buildSavedKey(name, size)
                    items.add(
                        WhatsAppStatusItem(
                            id = "${source.name}:$docId",
                            uri = docUri,
                            fileName = name,
                            mimeType = mime,
                            kind = kind,
                            sizeBytes = size,
                            lastModifiedMs = modified,
                            source = source,
                            isSaved = key in savedKeys
                        )
                    )
                }
            }
        }
        return items
    }

    private fun hasReadableLegacyStatusesDir(source: WhatsAppSource): Boolean {
        @Suppress("DEPRECATION")
        val root = Environment.getExternalStorageDirectory() ?: return false
        return source.legacyRelativePaths.any { rel ->
            val dir = File(root, rel)
            dir.exists() && dir.isDirectory && dir.canRead()
        }
    }

    private fun readStatusesFromLegacyFolders(
        source: WhatsAppSource,
        savedKeys: Set<String>
    ): List<WhatsAppStatusItem> {
        @Suppress("DEPRECATION")
        val root = Environment.getExternalStorageDirectory() ?: return emptyList()
        val items = mutableListOf<WhatsAppStatusItem>()
        source.legacyRelativePaths.forEach { rel ->
            val dir = File(root, rel)
            if (!dir.exists() || !dir.isDirectory || !dir.canRead()) return@forEach
            val files = dir.listFiles() ?: return@forEach
            files.forEach { file ->
                if (!file.isFile || file.length() <= 0L) return@forEach
                val kind = inferStatusKind(file.name, null) ?: return@forEach
                val mime = resolveMimeType(file.name, null, kind)
                val key = buildSavedKey(file.name, file.length())
                items.add(
                    WhatsAppStatusItem(
                        id = "${source.name}:legacy:${file.absolutePath}",
                        uri = Uri.fromFile(file),
                        fileName = file.name,
                        mimeType = mime,
                        kind = kind,
                        sizeBytes = file.length(),
                        lastModifiedMs = file.lastModified(),
                        source = source,
                        isSaved = key in savedKeys
                    )
                )
            }
        }
        return items
    }

    /**
     * Copies a viewed WhatsApp status into the public Gallery (`Movies/WAQAS Status` or `Pictures/WAQAS Status`).
     * Requires zero broad storage permissions on Android 10–16.
     */
    suspend fun saveStatusToGallery(item: WhatsAppStatusItem): Result<SavedStatusResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val safeName = buildSafeStatusFileName(item.fileName, item.source)
                val isPhoto = item.kind == MediaKind.PHOTO
                val relDir = if (isPhoto) "Pictures/WAQAS Status/" else "Movies/WAQAS Status/"

                val savedUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val collection = if (isPhoto) {
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    } else {
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    }
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                        put(MediaStore.MediaColumns.MIME_TYPE, item.mimeType)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val targetUri = context.contentResolver.insert(collection, values)
                        ?: throw IOException("Unable to create file in Gallery.")
                    try {
                        openSourceInputStream(item.uri).use { input ->
                            context.contentResolver.openOutputStream(targetUri)?.use { output ->
                                input.copyTo(output, bufferSize = 64 * 1024)
                            } ?: throw IOException("Unable to write to Gallery.")
                        }
                        values.clear()
                        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                        values.put(MediaStore.MediaColumns.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
                        context.contentResolver.update(targetUri, values, null, null)
                        runCatching {
                            context.contentResolver.notifyChange(targetUri, null)
                            context.contentResolver.notifyChange(collection, null)
                        }
                        runCatching {
                            @Suppress("DEPRECATION")
                            context.contentResolver.query(
                                targetUri,
                                arrayOf(MediaStore.MediaColumns.DATA),
                                null,
                                null,
                                null
                            )?.use { cursor ->
                                if (cursor.moveToFirst()) {
                                    val idx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                                    val path = if (idx >= 0) cursor.getString(idx).orEmpty() else ""
                                    if (path.isNotBlank()) {
                                        MediaScannerConnection.scanFile(
                                            context,
                                            arrayOf(path),
                                            arrayOf(item.mimeType),
                                            null
                                        )
                                    }
                                }
                            }
                        }
                        targetUri
                    } catch (e: Throwable) {
                        runCatching { context.contentResolver.delete(targetUri, null, null) }
                        throw e
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val rootDir = Environment.getExternalStoragePublicDirectory(
                        if (isPhoto) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_MOVIES
                    )
                    val targetDir = File(rootDir, "WAQAS Status").apply { mkdirs() }
                    val targetFile = resolveUniqueFile(targetDir, safeName)
                    openSourceInputStream(item.uri).use { input ->
                        FileOutputStream(targetFile).use { output ->
                            input.copyTo(output, bufferSize = 64 * 1024)
                        }
                    }
                    runCatching {
                        MediaScannerConnection.scanFile(
                            context,
                            arrayOf(targetFile.absolutePath),
                            arrayOf(item.mimeType),
                            null
                        )
                    }
                    Uri.fromFile(targetFile)
                }

                markSavedKey(buildSavedKey(item.fileName, item.sizeBytes))
                SavedStatusResult(
                    uri = savedUri,
                    mimeType = item.mimeType,
                    fileName = safeName,
                    displayPath = "$relDir$safeName",
                    kind = item.kind
                )
            }
        }

    private fun openSourceInputStream(uri: Uri) =
        if (uri.scheme.equals("file", ignoreCase = true)) {
            FileInputStream(File(uri.path ?: throw IOException("Invalid file path.")))
        } else {
            context.contentResolver.openInputStream(uri)
                ?: throw IOException("Unable to open status file.")
        }

    private fun resolveUniqueFile(dir: File, fileName: String): File {
        val candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var index = 1
        while (index < 10_000) {
            val next = File(dir, "${base}_$index$ext")
            if (!next.exists()) return next
            index++
        }
        return File(dir, "${base}_${System.currentTimeMillis()}$ext")
    }

    private fun treeKey(source: WhatsAppSource): String = "saf_tree_uri_${source.name.lowercase(Locale.US)}"

    private fun getSavedKeys(): Set<String> {
        return prefs.getStringSet(KEY_SAVED_STATUSES, emptySet())?.toSet().orEmpty()
    }

    private fun markSavedKey(key: String) {
        val updated = getSavedKeys().toMutableSet()
        updated.add(key)
        // Cap set size so SharedPreferences stays tiny
        val trimmed = if (updated.size > 500) updated.toList().takeLast(500).toSet() else updated
        prefs.edit().putStringSet(KEY_SAVED_STATUSES, trimmed).apply()
    }

    companion object {
        private const val PREFS_NAME = "waqas_whatsapp_status_prefs"
        private const val KEY_SAVED_STATUSES = "saved_status_keys"
        private const val STATUSES_DIR_NAME = ".Statuses"
        private const val MAX_SAF_DIRS_SCAN = 150

        private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "3gp", "mov")
        private val PHOTO_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif")

        fun buildInitialTreeUri(source: WhatsAppSource): Uri {
            val encodedPath = Uri.encode("primary:${source.safRelativePath}")
            return Uri.parse("content://com.android.externalstorage.documents/document/$encodedPath")
        }

        fun inferStatusKind(fileName: String, mimeType: String?): MediaKind? {
            val trimmed = fileName.trim()
            if (trimmed.isEmpty() || trimmed.equals(".nomedia", ignoreCase = true)) return null
            if (trimmed.endsWith(".tmp", ignoreCase = true) || trimmed.endsWith(".part", ignoreCase = true)) {
                return null
            }
            val ext = trimmed.substringAfterLast('.', "").lowercase(Locale.US)
            if (ext in VIDEO_EXTENSIONS) return MediaKind.VIDEO
            if (ext in PHOTO_EXTENSIONS) return MediaKind.PHOTO

            val mime = mimeType?.lowercase(Locale.US).orEmpty()
            return when {
                mime.startsWith("video/") -> MediaKind.VIDEO
                mime.startsWith("image/") -> MediaKind.PHOTO
                else -> null
            }
        }

        fun isSupportedStatusFile(fileName: String, mimeType: String? = null): Boolean {
            return inferStatusKind(fileName, mimeType) != null
        }

        fun resolveMimeType(fileName: String, rawMime: String?, kind: MediaKind): String {
            val mime = rawMime?.trim().orEmpty()
            if (mime.startsWith("video/", ignoreCase = true) || mime.startsWith("image/", ignoreCase = true)) {
                return mime
            }
            return when (fileName.substringAfterLast('.', "").lowercase(Locale.US)) {
                "mp4" -> "video/mp4"
                "mkv" -> "video/x-matroska"
                "webm" -> "video/webm"
                "3gp" -> "video/3gpp"
                "mov" -> "video/quicktime"
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                else -> if (kind == MediaKind.VIDEO) "video/mp4" else "image/jpeg"
            }
        }

        fun buildSafeStatusFileName(originalName: String, source: WhatsAppSource): String {
            val prefix = if (source == WhatsAppSource.BUSINESS) "WA_Biz_Status_" else "WA_Status_"
            val clean = originalName.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")
            val base = clean.ifBlank { "${System.currentTimeMillis()}.mp4" }
            return if (base.startsWith("WA_", ignoreCase = true)) base else "$prefix$base"
        }

        fun buildSavedKey(fileName: String, sizeBytes: Long): String =
            "${fileName.trim().lowercase(Locale.US)}|$sizeBytes"
    }
}
