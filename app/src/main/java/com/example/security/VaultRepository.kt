package com.example.security

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import javax.crypto.SecretKey

/**
 * Encrypted private vault storing photos and videos inside app-private `noBackupFilesDir`
 * using Android Keystore-backed chunked AES-256-GCM encryption + encrypted metadata index.
 * Zero plaintext files are ever written to public MediaStore or exposed via FileProvider.
 */
class VaultRepository(
    private val context: Context,
    private val vaultRootOverride: File? = null,
    private val keyProvider: () -> SecretKey = { SecurityCrypto.getOrCreateKeystoreMasterKey() }
) {
    private val mutex = Mutex()

    private val vaultRoot: File
        get() = (vaultRootOverride ?: File(context.noBackupFilesDir, "waqas_vault")).apply {
            if (!exists()) mkdirs()
            val nomedia = File(this, ".nomedia")
            if (!nomedia.exists()) runCatching { nomedia.createNewFile() }
        }

    private val photosDir: File
        get() = File(vaultRoot, "photos").apply { if (!exists()) mkdirs() }

    private val videosDir: File
        get() = File(vaultRoot, "videos").apply { if (!exists()) mkdirs() }

    private val streamCacheDir: File
        get() = File(vaultRoot.parentFile ?: context.noBackupFilesDir, "vault_stream").apply {
            if (!exists()) mkdirs()
            val nomedia = File(this, ".nomedia")
            if (!nomedia.exists()) runCatching { nomedia.createNewFile() }
        }

    private val indexFile: File
        get() = File(vaultRoot, "vault_index.enc")

    private val _entries = MutableStateFlow<List<VaultEntry>>(emptyList())
    val entries: StateFlow<List<VaultEntry>> = _entries.asStateFlow()

    suspend fun initializeAndLoad() = withContext(Dispatchers.IO) {
        cleanupTempFiles()
        clearPlaybackTempFiles()
        mutex.withLock {
            _entries.value = readIndexInternal()
        }
    }

    suspend fun cleanupTempFiles() = withContext(Dispatchers.IO) {
        listOf(photosDir, videosDir, vaultRoot).forEach { dir ->
            dir.listFiles()?.forEach { file ->
                if (file.name.endsWith(".tmp")) runCatching { file.delete() }
            }
        }
    }

    fun clearPlaybackTempFiles() {
        runCatching {
            streamCacheDir.listFiles()?.forEach { file ->
                if (file.name != ".nomedia") file.delete()
            }
        }
    }

    suspend fun importMediaUris(
        uris: List<Uri>,
        type: VaultMediaType,
        onProgress: (VaultImportProgress) -> Unit = {}
    ): VaultImportResult = withContext(Dispatchers.IO) {
        val imported = mutableListOf<VaultEntry>()
        val failed = mutableListOf<String>()
        val skippedDuplicates = mutableListOf<String>()
        val deletableOriginals = mutableListOf<String>()
        val unresolvedOriginals = mutableListOf<String>()
        val key = keyProvider()
        val total = uris.size

        uris.forEachIndexed { index, uri ->
            val meta = queryUriMetadata(uri, type)
            val safeName = meta.displayName.ifBlank { "${type.name.lowercase(Locale.US)}_${System.currentTimeMillis()}" }
            val ext = resolveExtension(safeName, meta.mimeType, type)
            val id = UUID.randomUUID().toString()
            val targetDir = if (type == VaultMediaType.PHOTO) photosDir else videosDir
            val encryptedFileName = "$id.wvlt"
            val tmpFile = File(targetDir, "$id.tmp")
            val finalFile = File(targetDir, encryptedFileName)

            onProgress(
                VaultImportProgress(
                    currentFileName = safeName,
                    completedCount = index,
                    totalCount = total,
                    fileFraction = 0f,
                    statusLabel = "Encrypting ($safeName)…"
                )
            )

            try {
                val encryptSummary = context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        SecurityCrypto.encryptStream(
                            input = input,
                            output = output,
                            key = key,
                            expectedTotalBytes = meta.sizeBytes,
                            onProgress = { read, totalBytes ->
                                val frac = if (totalBytes > 0L) (read.toFloat() / totalBytes).coerceIn(0f, 0.85f) else 0.5f
                                onProgress(
                                    VaultImportProgress(
                                        currentFileName = safeName,
                                        completedCount = index,
                                        totalCount = total,
                                        fileFraction = frac,
                                        statusLabel = "Encrypting ($safeName)…"
                                    )
                                )
                            }
                        )
                    }
                } ?: throw IOException("Unable to read selected file.")

                if (encryptSummary.plaintextBytes <= 0L) {
                    throw IOException("Selected file is empty.")
                }

                // Duplicate detection: skip silently-duplicated files already verified in vault
                val alreadyExists = mutex.withLock {
                    readIndexInternal().any {
                        it.type == type &&
                            it.originalSha256.isNotBlank() &&
                            it.originalSha256 == encryptSummary.sha256Hex
                    }
                }
                if (alreadyExists) {
                    runCatching { tmpFile.delete() }
                    val existingDeleteUri = resolveDeletableMediaStoreUri(
                        uri = uri,
                        type = type,
                        displayName = meta.displayName,
                        sizeBytes = encryptSummary.plaintextBytes
                    )
                    if (existingDeleteUri != null) {
                        val s = existingDeleteUri.toString()
                        if (s !in deletableOriginals) deletableOriginals.add(s)
                    } else {
                        unresolvedOriginals.add(safeName)
                    }
                    skippedDuplicates.add(safeName)
                    return@forEachIndexed
                }

                // Step 2: Verify full authenticated integrity BEFORE finalizing
                onProgress(
                    VaultImportProgress(
                        currentFileName = safeName,
                        completedCount = index,
                        totalCount = total,
                        fileFraction = 0.9f,
                        statusLabel = "Verifying encrypted integrity…"
                    )
                )
                val photoBuffer = if (type == VaultMediaType.PHOTO && encryptSummary.plaintextBytes <= MAX_IN_MEMORY_VERIFY_BYTES) {
                    ByteArrayOutputStream(encryptSummary.plaintextBytes.coerceIn(1024L, MAX_IN_MEMORY_VERIFY_BYTES).toInt())
                } else {
                    null
                }
                val verifySummary = FileInputStream(tmpFile).use { encIn ->
                    SecurityCrypto.decryptStream(input = encIn, output = photoBuffer, key = key)
                }
                if (verifySummary.plaintextBytes != encryptSummary.plaintextBytes ||
                    verifySummary.sha256Hex != encryptSummary.sha256Hex
                ) {
                    throw IOException("Verification checksum mismatch after encryption.")
                }

                var durationMs = 0L
                var width = 0
                var height = 0

                // Verify encrypted photo bytes decode into a real image before offering removal of original
                if (type == VaultMediaType.PHOTO && photoBuffer != null) {
                    val plainBytes = photoBuffer.toByteArray()
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(plainBytes, 0, plainBytes.size, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                        throw IOException("Decrypted photo could not be decoded — keeping original safe.")
                    }
                    width = bounds.outWidth
                    height = bounds.outHeight
                }

                // Atomic finalize
                if (!tmpFile.renameTo(finalFile)) {
                    tmpFile.copyTo(finalFile, overwrite = true)
                    tmpFile.delete()
                }

                if (type == VaultMediaType.VIDEO) {
                    runCatching {
                        val retriever = MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(context, uri)
                            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                            width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                            height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                        } finally {
                            retriever.release()
                        }
                    }
                }

                // Resolve Photo Picker / document URIs to canonical MediaStore URIs so createDeleteRequest works on Android 11–16
                val resolvedDeleteUri = resolveDeletableMediaStoreUri(
                    uri = uri,
                    type = type,
                    displayName = meta.displayName,
                    sizeBytes = encryptSummary.plaintextBytes
                )

                val entry = VaultEntry(
                    id = id,
                    type = type,
                    originalName = safeName,
                    mimeType = meta.mimeType,
                    extension = ext,
                    originalSizeBytes = encryptSummary.plaintextBytes,
                    encryptedFileName = encryptedFileName,
                    originalSha256 = encryptSummary.sha256Hex,
                    addedAtMs = System.currentTimeMillis(),
                    durationMs = durationMs,
                    width = width,
                    height = height,
                    originalUriString = (resolvedDeleteUri ?: uri).toString(),
                    verifiedAtImport = true,
                    originalRelativePath = queryRelativePath(resolvedDeleteUri ?: uri)
                )
                mutex.withLock {
                    val updated = listOf(entry) + readIndexInternal()
                    writeIndexInternal(updated, key)
                    _entries.value = updated
                }
                imported.add(entry)
                if (resolvedDeleteUri != null) {
                    val s = resolvedDeleteUri.toString()
                    if (s !in deletableOriginals) deletableOriginals.add(s)
                } else {
                    unresolvedOriginals.add(safeName)
                }
            } catch (_: Throwable) {
                runCatching { tmpFile.delete() }
                runCatching { finalFile.delete() }
                failed.add(safeName)
            }
        }

        onProgress(
            VaultImportProgress(
                currentFileName = "",
                completedCount = total,
                totalCount = total,
                fileFraction = 1f,
                statusLabel = "Done"
            )
        )
        VaultImportResult(
            imported = imported,
            failedNames = failed,
            originalUrisReadyToDelete = deletableOriginals,
            skippedDuplicates = skippedDuplicates,
            unresolvedOriginals = unresolvedOriginals
        )
    }

    /**
     * Resolves Android Photo Picker (`content://media/picker/...`), `file/<id>`, `downloads/<id>`,
     * or document URIs into canonical `MediaStore.Images.Media` / `MediaStore.Video.Media` URIs
     * accepted by `MediaStore.createDeleteRequest` and `contentResolver.delete`.
     * Returns null when the source cannot be safely mapped (e.g., cloud-only photos).
     */
    fun resolveDeletableMediaStoreUri(
        uri: Uri,
        type: VaultMediaType,
        displayName: String = "",
        sizeBytes: Long = -1L
    ): Uri? {
        if (!uri.scheme.equals("content", ignoreCase = true)) return null
        if (isCanonicalMediaStoreUri(uri)) return uri

        val primaryCollection = mediaCollectionUri(type, includeAllVolumes = false)
        val allVolumesCollection = mediaCollectionUri(type, includeAllVolumes = true)

        // 1. Official Android 10+ resolver for Photo Picker & provider URIs
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val mapped = runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()
            if (mapped != null) {
                if (isCanonicalMediaStoreUri(mapped)) return mapped
                val normalized = normalizeNonCanonicalMediaUri(mapped, type, primaryCollection)
                if (normalized != null) return normalized
            }
        }

        // 1b. Handle `content://media/<volume>/file/<id>` or `downloads/<id>` directly
        if (uri.authority == MediaStore.AUTHORITY) {
            val normalized = normalizeNonCanonicalMediaUri(uri, type, primaryCollection)
            if (normalized != null) return normalized
        }

        // 1c. Photo Picker numeric ID verification (handles OEM ROMs where getMediaUri returns null)
        if (uri.authority == MediaStore.AUTHORITY && uri.path?.contains("/picker/", ignoreCase = true) == true) {
            val candidateId = uri.lastPathSegment?.toLongOrNull()
            if (candidateId != null) {
                val candidateUri = ContentUris.withAppendedId(primaryCollection, candidateId)
                if (verifyCandidateMatchesFile(candidateUri, displayName, sizeBytes)) {
                    return candidateUri
                }
            }
        }

        // 2. DocumentsContract media document URI (`image:123` / `video:123`)
        if (DocumentsContract.isDocumentUri(context, uri) &&
            uri.authority == "com.android.providers.media.documents"
        ) {
            val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull().orEmpty()
            val parts = docId.split(":")
            if (parts.size == 2) {
                val id = parts[1].toLongOrNull()
                if (id != null) {
                    val expectedType = if (type == VaultMediaType.PHOTO) "image" else "video"
                    if (parts[0].equals(expectedType, ignoreCase = true)) {
                        return ContentUris.withAppendedId(primaryCollection, id)
                    }
                }
            }
        }

        // 3. Unique (DISPLAY_NAME, SIZE) match fallback (only accepts an unambiguous single match)
        val collections = listOf(allVolumesCollection, primaryCollection).distinct()
        if (displayName.isNotBlank() && sizeBytes > 0L) {
            for (col in collections) {
                val matched = queryUniqueUriByNameAndSize(col, type, displayName, sizeBytes)
                if (matched != null) return matched
            }
        }

        // 4. Unique SIZE-only match fallback when picker gives a synthetic numeric DISPLAY_NAME (e.g. "10000123.mp4")
        if (sizeBytes > 0L) {
            for (col in collections) {
                val matched = queryUniqueUriBySize(col, type, sizeBytes)
                if (matched != null) return matched
            }
        }
        return null
    }

    private fun verifyCandidateMatchesFile(candidate: Uri, displayName: String, sizeBytes: Long): Boolean {
        return runCatching {
            context.contentResolver.query(
                candidate,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use false
                val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val rowSize = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else -1L
                val rowName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                when {
                    sizeBytes > 0L && rowSize == sizeBytes -> true
                    displayName.isNotBlank() && rowName.equals(displayName, ignoreCase = true) -> true
                    else -> false
                }
            } ?: false
        }.getOrDefault(false)
    }

    private fun queryUniqueUriBySize(
        collection: Uri,
        type: VaultMediaType,
        sizeBytes: Long
    ): Uri? {
        val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.VOLUME_NAME)
        } else {
            arrayOf(MediaStore.MediaColumns._ID)
        }
        return runCatching {
            context.contentResolver.query(
                collection,
                projection,
                "${MediaStore.MediaColumns.SIZE} = ?",
                arrayOf(sizeBytes.toString()),
                null
            )?.use { cursor ->
                if (cursor.count == 1 && cursor.moveToFirst()) {
                    val idIdx = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                    if (idIdx >= 0) {
                        val id = cursor.getLong(idIdx)
                        val targetCollection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            val volIdx = cursor.getColumnIndex(MediaStore.MediaColumns.VOLUME_NAME)
                            val volName = if (volIdx >= 0) cursor.getString(volIdx).orEmpty() else ""
                            if (volName.isNotBlank()) {
                                if (type == VaultMediaType.PHOTO) {
                                    MediaStore.Images.Media.getContentUri(volName)
                                } else {
                                    MediaStore.Video.Media.getContentUri(volName)
                                }
                            } else {
                                mediaCollectionUri(type, includeAllVolumes = false)
                            }
                        } else {
                            collection
                        }
                        ContentUris.withAppendedId(targetCollection, id)
                    } else null
                } else null
            }
        }.getOrNull()
    }

    private fun mediaCollectionUri(type: VaultMediaType, includeAllVolumes: Boolean): Uri {
        val fallback = if (type == VaultMediaType.PHOTO) {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        if (!includeAllVolumes || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return fallback
        return runCatching {
            if (type == VaultMediaType.PHOTO) {
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            }
        }.getOrDefault(fallback)
    }

    private fun normalizeNonCanonicalMediaUri(
        uri: Uri,
        type: VaultMediaType,
        primaryCollection: Uri
    ): Uri? {
        val path = uri.path ?: return null
        if (path.contains("/picker/", ignoreCase = true)) return null
        val id = uri.lastPathSegment?.toLongOrNull() ?: return null
        if (path.contains("/downloads/", ignoreCase = true) || path.contains("/file/", ignoreCase = true)) {
            val candidate = ContentUris.withAppendedId(primaryCollection, id)
            if (mediaStoreUriExists(candidate)) return candidate
            val expectedMediaType = if (type == VaultMediaType.PHOTO) {
                MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
            } else {
                MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
            }
            val matchesType = runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(MediaStore.Files.FileColumns.MEDIA_TYPE)
                        idx >= 0 && cursor.getInt(idx) == expectedMediaType
                    } else false
                } ?: false
            }.getOrDefault(false)
            if (matchesType) return candidate
        }
        return null
    }

    private fun queryUniqueUriByNameAndSize(
        collection: Uri,
        type: VaultMediaType,
        displayName: String,
        sizeBytes: Long
    ): Uri? {
        val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.VOLUME_NAME)
        } else {
            arrayOf(MediaStore.MediaColumns._ID)
        }
        return runCatching {
            context.contentResolver.query(
                collection,
                projection,
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.SIZE} = ?",
                arrayOf(displayName, sizeBytes.toString()),
                null
            )?.use { cursor ->
                if (cursor.count == 1 && cursor.moveToFirst()) {
                    val idIdx = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                    if (idIdx >= 0) {
                        val id = cursor.getLong(idIdx)
                        val targetCollection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            val volIdx = cursor.getColumnIndex(MediaStore.MediaColumns.VOLUME_NAME)
                            val volName = if (volIdx >= 0) cursor.getString(volIdx).orEmpty() else ""
                            if (volName.isNotBlank()) {
                                if (type == VaultMediaType.PHOTO) {
                                    MediaStore.Images.Media.getContentUri(volName)
                                } else {
                                    MediaStore.Video.Media.getContentUri(volName)
                                }
                            } else {
                                mediaCollectionUri(type, includeAllVolumes = false)
                            }
                        } else {
                            collection
                        }
                        ContentUris.withAppendedId(targetCollection, id)
                    } else null
                } else null
            }
        }.getOrNull()
    }

    /**
     * Checks whether a `content://` MediaStore URI currently exists in Gallery (excluding trashed rows on API 30+).
     */
    fun mediaStoreUriExists(uri: Uri): Boolean {
        if (!uri.scheme.equals("content", ignoreCase = true)) return false
        if (uri.authority == MediaStore.AUTHORITY && uri.path?.contains("/picker/", ignoreCase = true) == true) {
            return false
        }
        fun queryWithProjection(projection: Array<String>): Boolean? {
            return runCatching {
                context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && uri.authority == MediaStore.AUTHORITY) {
                        val trashedIdx = cursor.getColumnIndex(MediaStore.MediaColumns.IS_TRASHED)
                        if (trashedIdx >= 0 && !cursor.isNull(trashedIdx) && cursor.getInt(trashedIdx) == 1) {
                            return@use false
                        }
                    }
                    true
                } ?: false
            }.getOrNull()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && uri.authority == MediaStore.AUTHORITY) {
            val withTrashed = queryWithProjection(arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.IS_TRASHED))
            if (withTrashed != null) return withTrashed
        }
        return queryWithProjection(arrayOf(MediaStore.MediaColumns._ID)) ?: false
    }

    /**
     * Queries readable `_DATA` file paths for a list of MediaStore URIs BEFORE deletion
     * so MediaScannerConnection can notify OEM Gallery apps to drop deleted thumbnails immediately.
     */
    fun queryDataPathsForScan(uris: List<Uri>): List<String> {
        val paths = mutableListOf<String>()
        uris.forEach { uri ->
            runCatching {
                @Suppress("DEPRECATION")
                context.contentResolver.query(
                    uri,
                    arrayOf(MediaStore.MediaColumns.DATA),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                        val p = if (idx >= 0) cursor.getString(idx).orEmpty() else ""
                        if (p.isNotBlank()) paths.add(p)
                    }
                }
            }
        }
        return paths.distinct()
    }

    /**
     * Returns the best canonical MediaStore URI for an entry even if `query()` is restricted by Scoped Storage.
     */
    fun resolveBestCanonicalUri(entry: VaultEntry): Uri? {
        val rawUri = entry.originalUriString.takeIf { it.isNotBlank() }
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (rawUri != null && isCanonicalMediaStoreUri(rawUri)) return rawUri
        return if (rawUri != null) {
            resolveDeletableMediaStoreUri(
                uri = rawUri,
                type = entry.type,
                displayName = entry.originalName,
                sizeBytes = entry.originalSizeBytes
            )
        } else if (entry.originalName.isNotBlank() && entry.originalSizeBytes > 0L) {
            queryUniqueUriByNameAndSize(
                collection = mediaCollectionUri(entry.type, includeAllVolumes = true),
                type = entry.type,
                displayName = entry.originalName,
                sizeBytes = entry.originalSizeBytes
            ) ?: queryUniqueUriBySize(
                collection = mediaCollectionUri(entry.type, includeAllVolumes = true),
                type = entry.type,
                sizeBytes = entry.originalSizeBytes
            )
        } else {
            null
        }
    }

    /**
     * Returns the canonical MediaStore URI for an entry's original Gallery file if it still exists.
     */
    fun resolveExistingGalleryUri(entry: VaultEntry): Uri? {
        return resolveBestCanonicalUri(entry)?.takeIf { mediaStoreUriExists(it) }
    }

    fun originalExistsInGallery(entry: VaultEntry): Boolean {
        return resolveExistingGalleryUri(entry) != null
    }

    suspend fun findOriginalsStillInGallery(entries: List<VaultEntry>): Map<String, Uri> =
        withContext(Dispatchers.IO) {
            val result = LinkedHashMap<String, Uri>()
            entries.forEach { entry ->
                val existingUri = resolveExistingGalleryUri(entry)
                if (existingUri != null) {
                    result[entry.id] = existingUri
                }
            }
            result
        }

    fun isCanonicalMediaStoreUri(uri: Uri): Boolean {
        if (!uri.scheme.equals("content", ignoreCase = true)) return false
        if (uri.authority != MediaStore.AUTHORITY) return false
        val path = uri.path ?: return false
        if (path.contains("/picker/", ignoreCase = true)) return false
        val hasValidBucket = path.contains("/images/media/", ignoreCase = true) ||
            path.contains("/video/media/", ignoreCase = true)
        val hasNumericId = uri.lastPathSegment?.toLongOrNull() != null
        return hasValidBucket && hasNumericId
    }

    /**
     * Decrypts a private photo strictly in RAM so zero unencrypted photo bytes ever touch disk.
     */
    suspend fun decryptPhotoBytes(entry: VaultEntry): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(photosDir, entry.encryptedFileName)
            if (!file.exists()) throw IOException("Encrypted photo file not found.")
            val out = ByteArrayOutputStream(entry.originalSizeBytes.coerceIn(1024L, 64L * 1024 * 1024).toInt())
            FileInputStream(file).use { encIn ->
                val summary = SecurityCrypto.decryptStream(encIn, out, keyProvider())
                if (entry.originalSha256.isNotBlank() && summary.sha256Hex != entry.originalSha256) {
                    throw IOException("Photo integrity verification failed.")
                }
            }
            out.toByteArray()
        }
    }

    /**
     * Decrypts a private video into the app-private `noBackupFilesDir/vault_stream` sandbox
     * so Media3 / LibVLC can seek smoothly even on multi-GB files without exposing it to MediaStore.
     */
    suspend fun prepareVideoPlaybackFile(
        entry: VaultEntry,
        onProgress: (Float) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val encFile = File(videosDir, entry.encryptedFileName)
            if (!encFile.exists()) throw IOException("Encrypted video file not found.")
            val outFile = File(streamCacheDir, "${entry.id}.${entry.extension.ifBlank { "mp4" }}")
            if (outFile.exists() && outFile.length() == entry.originalSizeBytes) {
                onProgress(1f)
                return@runCatching outFile
            }
            val total = entry.originalSizeBytes.coerceAtLeast(1L)
            FileInputStream(encFile).use { encIn ->
                FileOutputStream(outFile).use { plainOut ->
                    val summary = SecurityCrypto.decryptStream(encIn, plainOut, keyProvider()) { written ->
                        onProgress((written.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                    }
                    if (entry.originalSha256.isNotBlank() && summary.sha256Hex != entry.originalSha256) {
                        outFile.delete()
                        throw IOException("Video integrity check failed — file may be tampered.")
                    }
                }
            }
            onProgress(1f)
            outFile
        }
    }

    /**
     * Restores an encrypted photo or video back into the user's public Gallery (`Pictures/WAQAS RESTORED`
     * or `Movies/WAQAS RESTORED`) via MediaStore (zero storage permission needed on Android 10–16).
     * Only deletes the private encrypted copy after verifying the restored copy matches SHA-256.
     */
    suspend fun restoreToGallery(
        entry: VaultEntry,
        removeFromVaultAfterRestore: Boolean = true
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val encFile = File(if (entry.type == VaultMediaType.PHOTO) photosDir else videosDir, entry.encryptedFileName)
            if (!encFile.exists()) throw IOException("Encrypted vault file is missing.")
            val key = keyProvider()
            val cleanName = ensureExtension(entry.originalName, entry.extension)

            val restoredPath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val collection = if (entry.type == VaultMediaType.PHOTO) {
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                } else {
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                }
                val fallbackRelPath = if (entry.type == VaultMediaType.PHOTO) {
                    "Pictures/WAQAS RESTORED"
                } else {
                    "Movies/WAQAS RESTORED"
                }
                val safeOriginalRel = sanitizeRelativePathForRestore(entry.originalRelativePath, entry.type)
                val targetRelPath = safeOriginalRel ?: fallbackRelPath

                fun insertAndWrite(relPath: String): String {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, cleanName)
                        put(MediaStore.MediaColumns.MIME_TYPE, entry.mimeType)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val itemUri = context.contentResolver.insert(collection, values)
                        ?: throw IOException("MediaStore could not create restored file.")
                    try {
                        val summary = FileInputStream(encFile).use { encIn ->
                            context.contentResolver.openOutputStream(itemUri)?.use { out ->
                                SecurityCrypto.decryptStream(encIn, out, key)
                            } ?: throw IOException("Unable to open restored file output stream.")
                        }
                        if (entry.originalSha256.isNotBlank() && summary.sha256Hex != entry.originalSha256) {
                            throw IOException("Restored checksum mismatch — keeping private copy safe.")
                        }
                        values.clear()
                        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                        values.put(MediaStore.MediaColumns.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
                        context.contentResolver.update(itemUri, values, null, null)
                        runCatching {
                            context.contentResolver.notifyChange(itemUri, null)
                            context.contentResolver.notifyChange(collection, null)
                        }
                        runCatching {
                            @Suppress("DEPRECATION")
                            context.contentResolver.query(
                                itemUri,
                                arrayOf(MediaStore.MediaColumns.DATA),
                                null,
                                null,
                                null
                            )?.use { cursor ->
                                if (cursor.moveToFirst()) {
                                    val dataIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                                    val filePath = if (dataIdx >= 0) cursor.getString(dataIdx).orEmpty() else ""
                                    if (filePath.isNotBlank()) {
                                        MediaScannerConnection.scanFile(
                                            context,
                                            arrayOf(filePath),
                                            arrayOf(entry.mimeType),
                                            null
                                        )
                                    }
                                }
                            }
                        }
                        return "$relPath$cleanName"
                    } catch (e: Throwable) {
                        runCatching { context.contentResolver.delete(itemUri, null, null) }
                        throw e
                    }
                }

                val normalizedTarget = if (targetRelPath.endsWith('/')) targetRelPath else "$targetRelPath/"
                runCatching {
                    insertAndWrite(normalizedTarget)
                }.getOrElse { firstErr ->
                    if (safeOriginalRel != null) {
                        val fallbackNormalized = "$fallbackRelPath/"
                        insertAndWrite(fallbackNormalized)
                    } else {
                        throw firstErr
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                val publicDir = File(
                    Environment.getExternalStoragePublicDirectory(
                        if (entry.type == VaultMediaType.PHOTO) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_MOVIES
                    ),
                    "WAQAS RESTORED"
                )
                val dir = if (runCatching { publicDir.mkdirs(); publicDir.canWrite() }.getOrDefault(false)) {
                    publicDir
                } else {
                    val baseDir = context.getExternalFilesDir(
                        if (entry.type == VaultMediaType.PHOTO) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_MOVIES
                    ) ?: context.filesDir
                    File(baseDir, "WAQAS RESTORED").apply { mkdirs() }
                }
                val target = resolveUniqueFile(dir, cleanName)
                val summary = FileInputStream(encFile).use { encIn ->
                    FileOutputStream(target).use { out ->
                        SecurityCrypto.decryptStream(encIn, out, key)
                    }
                }
                if (entry.originalSha256.isNotBlank() && summary.sha256Hex != entry.originalSha256) {
                    target.delete()
                    throw IOException("Restored checksum mismatch — keeping private copy safe.")
                }
                runCatching {
                    MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(entry.mimeType), null)
                }
                target.absolutePath
            }

            if (removeFromVaultAfterRestore) {
                deleteEntry(entry)
            }
            restoredPath
        }
    }

    suspend fun deleteEntry(entry: VaultEntry): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(if (entry.type == VaultMediaType.PHOTO) photosDir else videosDir, entry.encryptedFileName)
            if (file.exists()) file.delete()
            // Remove any temp playback cache copy for this entry
            streamCacheDir.listFiles()?.forEach { f ->
                if (f.name.startsWith(entry.id)) runCatching { f.delete() }
            }
            mutex.withLock {
                val updated = readIndexInternal().filterNot { it.id == entry.id }
                writeIndexInternal(updated, keyProvider())
                _entries.value = updated
            }
        }
    }

    private fun readIndexInternal(): List<VaultEntry> {
        if (!indexFile.exists()) return emptyList()
        return runCatching {
            val encrypted = indexFile.readBytes()
            val plain = SecurityCrypto.decryptSmallBytes(encrypted, keyProvider())
            val arr = JSONArray(String(plain, Charsets.UTF_8))
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val type = runCatching { VaultMediaType.valueOf(obj.getString("type")) }
                        .getOrDefault(VaultMediaType.PHOTO)
                    val encName = obj.getString("encryptedFileName")
                    val target = File(if (type == VaultMediaType.PHOTO) photosDir else videosDir, encName)
                    if (!target.exists()) continue
                    add(
                        VaultEntry(
                            id = obj.getString("id"),
                            type = type,
                            originalName = obj.optString("originalName", encName),
                            mimeType = obj.optString("mimeType", if (type == VaultMediaType.PHOTO) "image/jpeg" else "video/mp4"),
                            extension = obj.optString("extension", if (type == VaultMediaType.PHOTO) "jpg" else "mp4"),
                            originalSizeBytes = obj.optLong("originalSizeBytes", 0L),
                            encryptedFileName = encName,
                            originalSha256 = obj.optString("originalSha256", ""),
                            addedAtMs = obj.optLong("addedAtMs", 0L),
                            durationMs = obj.optLong("durationMs", 0L),
                            width = obj.optInt("width", 0),
                            height = obj.optInt("height", 0),
                            originalUriString = obj.optString("originalUriString", ""),
                            verifiedAtImport = obj.optBoolean("verifiedAtImport", true),
                            originalRelativePath = obj.optString("originalRelativePath", "")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun writeIndexInternal(entries: List<VaultEntry>, key: SecretKey) {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("id", e.id)
                    put("type", e.type.name)
                    put("originalName", e.originalName)
                    put("mimeType", e.mimeType)
                    put("extension", e.extension)
                    put("originalSizeBytes", e.originalSizeBytes)
                    put("encryptedFileName", e.encryptedFileName)
                    put("originalSha256", e.originalSha256)
                    put("addedAtMs", e.addedAtMs)
                    put("durationMs", e.durationMs)
                    put("width", e.width)
                    put("height", e.height)
                    put("originalUriString", e.originalUriString)
                    put("verifiedAtImport", e.verifiedAtImport)
                    put("originalRelativePath", e.originalRelativePath)
                }
            )
        }
        val encrypted = SecurityCrypto.encryptSmallBytes(arr.toString().toByteArray(Charsets.UTF_8), key)
        val tmp = File(vaultRoot, "vault_index.tmp")
        tmp.writeBytes(encrypted)
        if (!tmp.renameTo(indexFile)) {
            tmp.copyTo(indexFile, overwrite = true)
            tmp.delete()
        }
    }

    private data class UriMeta(val displayName: String, val sizeBytes: Long, val mimeType: String)

    private fun queryUriMetadata(uri: Uri, type: VaultMediaType): UriMeta {
        var name = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        var size = -1L
        val mime = context.contentResolver.getType(uri)
            ?: if (type == VaultMediaType.PHOTO) "image/jpeg" else "video/mp4"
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
                    if (nameIdx >= 0) name = cursor.getString(nameIdx).orEmpty().ifBlank { name }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        }
        return UriMeta(name, size, mime)
    }

    private fun queryRelativePath(uri: Uri): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return ""
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.RELATIVE_PATH),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                    if (idx >= 0) cursor.getString(idx).orEmpty().trim() else ""
                } else ""
            }.orEmpty()
        }.getOrDefault("")
    }

    private fun sanitizeRelativePathForRestore(raw: String, type: VaultMediaType): String? {
        val trimmed = raw.trim().trimStart('/')
        if (trimmed.isEmpty() || trimmed.contains("..")) return null
        val allowedRoots = if (type == VaultMediaType.PHOTO) {
            listOf("DCIM/", "Pictures/")
        } else {
            listOf("DCIM/", "Movies/")
        }
        val normalized = if (trimmed.endsWith('/')) trimmed else "$trimmed/"
        return if (allowedRoots.any { normalized.startsWith(it, ignoreCase = true) }) normalized else null
    }

    private fun resolveExtension(name: String, mimeType: String, type: VaultMediaType): String {
        val fromName = name.substringAfterLast('.', "").lowercase(Locale.US)
        if (fromName.length in 2..5 && fromName.all { it.isLetterOrDigit() }) return fromName
        return when (mimeType.lowercase(Locale.US)) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/heic", "image/heif" -> "heic"
            "video/x-matroska" -> "mkv"
            "video/webm" -> "webm"
            "video/quicktime" -> "mov"
            "video/x-msvideo" -> "avi"
            else -> if (type == VaultMediaType.PHOTO) "jpg" else "mp4"
        }
    }

    private fun ensureExtension(name: String, ext: String): String {
        if (ext.isBlank()) return name
        return if (name.endsWith(".$ext", ignoreCase = true)) name else "$name.$ext"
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

    companion object {
        private const val MAX_IN_MEMORY_VERIFY_BYTES = 64L * 1024L * 1024L
    }

    /**
     * Test helper allowing direct encryption of an arbitrary stream without requiring ContentResolver.
     */
    internal fun encryptBytesForTest(
        id: String,
        bytes: ByteArray,
        type: VaultMediaType,
        name: String,
        mimeType: String,
        extension: String
    ): VaultEntry {
        val key = keyProvider()
        val targetDir = if (type == VaultMediaType.PHOTO) photosDir else videosDir
        val encName = "$id.wvlt"
        val outFile = File(targetDir, encName)
        val summary = FileOutputStream(outFile).use { out ->
            SecurityCrypto.encryptStream(ByteArrayInputStream(bytes), out, key, bytes.size.toLong())
        }
        val entry = VaultEntry(
            id = id,
            type = type,
            originalName = name,
            mimeType = mimeType,
            extension = extension,
            originalSizeBytes = summary.plaintextBytes,
            encryptedFileName = encName,
            originalSha256 = summary.sha256Hex,
            addedAtMs = System.currentTimeMillis()
        )
        val updated = listOf(entry) + readIndexInternal()
        writeIndexInternal(updated, key)
        _entries.value = updated
        return entry
    }
}
