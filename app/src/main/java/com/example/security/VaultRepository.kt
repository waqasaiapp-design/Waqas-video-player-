package com.example.security

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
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
        val deletableOriginals = mutableListOf<String>()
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
                val verifySummary = FileInputStream(tmpFile).use { encIn ->
                    SecurityCrypto.decryptStream(input = encIn, output = null, key = key)
                }
                if (verifySummary.plaintextBytes != encryptSummary.plaintextBytes ||
                    verifySummary.sha256Hex != encryptSummary.sha256Hex
                ) {
                    throw IOException("Verification checksum mismatch after encryption.")
                }

                // Atomic finalize
                if (!tmpFile.renameTo(finalFile)) {
                    tmpFile.copyTo(finalFile, overwrite = true)
                    tmpFile.delete()
                }

                var durationMs = 0L
                var width = 0
                var height = 0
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
                    originalUriString = uri.toString(),
                    verifiedAtImport = true
                )
                mutex.withLock {
                    val updated = listOf(entry) + readIndexInternal()
                    writeIndexInternal(updated, key)
                    _entries.value = updated
                }
                imported.add(entry)
                if (uri.scheme.equals("content", ignoreCase = true)) {
                    deletableOriginals.add(uri.toString())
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
        VaultImportResult(imported, failed, deletableOriginals)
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
                val relPath = if (entry.type == VaultMediaType.PHOTO) {
                    "Pictures/WAQAS RESTORED"
                } else {
                    "Movies/WAQAS RESTORED"
                }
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
                    context.contentResolver.update(itemUri, values, null, null)
                    "$relPath/$cleanName"
                } catch (e: Throwable) {
                    runCatching { context.contentResolver.delete(itemUri, null, null) }
                    throw e
                }
            } else {
                val baseDir = context.getExternalFilesDir(
                    if (entry.type == VaultMediaType.PHOTO) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_MOVIES
                ) ?: context.filesDir
                val dir = File(baseDir, "WAQAS RESTORED").apply { mkdirs() }
                val target = File(dir, cleanName)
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
                            verifiedAtImport = obj.optBoolean("verifiedAtImport", true)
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
