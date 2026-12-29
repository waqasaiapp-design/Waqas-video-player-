package com.example.downloader

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.example.data.db.AppDao
import com.example.data.db.DownloadEntity
import com.example.share.ShareCrypto
import com.example.share.formatSpeed
import com.example.share.formatTransferSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Real queued HTTP(S) media download engine:
 * - Storage space check via StatFs (checked accurately before enqueueing)
 * - Synchronized max-concurrency queue preventing duplicate active jobs
 * - Real-time progress, percentage, speed (B/s), ETA
 * - True Pause & Resume via HTTP Range headers (206 Partial Content) & `.part` files
 * - Interrupted download recovery on app start
 * - Strict integrity validation: rejects HTML/JSON error pages, 0-byte, and truncated files
 * - Safe MediaStore save (`Movies/WAQAS VIDEO DOWNLOADS`) with `IS_PENDING` cleanup on failure
 * - Never fabricates progress or falsely marks an unsaved/corrupt link as completed
 */
class VideoDownloadEngine(
    private val context: Context,
    private val dao: AppDao,
    private val onLibraryRefreshNeeded: () -> Unit,
    internal val allowLoopbackForTesting: Boolean = false
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queueLock = Any()
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val pauseFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val cancelFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val partDir: File by lazy {
        File(context.cacheDir, "waqas_downloads").apply { mkdirs() }
    }

    @Volatile
    var maxConcurrent: Int = 2

    @Volatile
    var autoScanToLibrary: Boolean = true

    @Volatile
    var onDownloadCompleted: ((DownloadEntity) -> Unit)? = null

    private val _storageStatus = MutableStateFlow(StorageStatus())
    val storageStatus: StateFlow<StorageStatus> = _storageStatus.asStateFlow()

    init {
        DownloadForegroundService.onCancelAllRequested = { cancelAllActive() }
        recoverInterruptedDownloads()
    }

    private fun recoverInterruptedDownloads() {
        scope.launch {
            runCatching {
                val all = dao.getAllDownloads()
                all.filter { it.status == DownloadStatus.DOWNLOADING.name }.forEach { stale ->
                    val hasActive = synchronized(queueLock) { activeJobs.containsKey(stale.id) }
                    if (!hasActive) {
                        val partLen = File(partDir, "${stale.id}.part").takeIf { it.exists() }?.length()
                            ?: stale.downloadedBytes
                        dao.upsertDownload(
                            stale.copy(
                                status = DownloadStatus.PAUSED.name,
                                downloadedBytes = partLen,
                                speedBytesPerSec = 0L,
                                etaSeconds = -1L,
                                errorMessage = "Interrupted — tap Resume to continue",
                                updatedAtMs = System.currentTimeMillis()
                            )
                        )
                    }
                }
            }
        }
    }

    fun readStorageStatus(): StorageStatus {
        return runCatching {
            val target = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
            val stat = StatFs(target.absolutePath)
            StorageStatus(
                freeBytes = stat.availableBytes,
                totalBytes = stat.totalBytes
            )
        }.getOrDefault(StorageStatus())
    }

    fun refreshStorage() {
        scope.launch {
            _storageStatus.value = readStorageStatus()
        }
    }

    fun enqueue(
        option: DownloadFormatOption,
        platform: DownloaderPlatform,
        originalPageUrl: String,
        fileName: String,
        saveLocation: DownloadSaveLocation
    ): Result<String> {
        if (!LinkInspector.isSafeRemoteUrl(option.url, allowLoopbackForTesting)) {
            return Result.failure(IllegalArgumentException("Unsupported or unsafe download URL."))
        }
        val currentStorage = readStorageStatus()
        _storageStatus.value = currentStorage
        val free = currentStorage.freeBytes
        if (option.sizeBytes > 0L && free > 0L && option.sizeBytes + (50L * 1024L * 1024L) > free) {
            return Result.failure(
                IllegalStateException(
                    "Not enough storage space. Need ${formatTransferSize(option.sizeBytes)}, available ${formatTransferSize(free)}."
                )
            )
        }
        val safeName = ensureMediaExtension(ShareCrypto.sanitizeFileName(fileName), option.mimeType, option.isAudioOnly)
        val id = "dl_${System.currentTimeMillis()}_${ShareCrypto.generateShortId().take(6)}"
        val entity = DownloadEntity(
            id = id,
            sourceUrl = option.url,
            originalPageUrl = originalPageUrl,
            platform = platform.name,
            fileName = safeName,
            mimeType = option.mimeType,
            formatLabel = option.formatLabel,
            qualityLabel = option.resolutionLabel,
            isAudioOnly = option.isAudioOnly,
            saveLocation = saveLocation.name,
            totalBytes = option.sizeBytes,
            downloadedBytes = 0L,
            supportsRangeResume = option.supportsRangeResume,
            status = DownloadStatus.QUEUED.name
        )
        scope.launch {
            dao.upsertDownload(entity)
            pumpQueue()
        }
        return Result.success(id)
    }

    fun pause(id: String) {
        pauseFlags[id]?.set(true)
        scope.launch {
            val existing = dao.getDownload(id) ?: return@launch
            if (existing.status == DownloadStatus.QUEUED.name || existing.status == DownloadStatus.DOWNLOADING.name) {
                val partLen = File(partDir, "$id.part").takeIf { it.exists() }?.length()
                    ?: existing.downloadedBytes
                dao.upsertDownload(
                    existing.copy(
                        status = DownloadStatus.PAUSED.name,
                        downloadedBytes = partLen,
                        speedBytesPerSec = 0L,
                        etaSeconds = -1L,
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
            }
            val job = synchronized(queueLock) { activeJobs.remove(id) }
            job?.cancel()
            updateNotificationOrStop()
            pumpQueue()
        }
    }

    fun resume(id: String) {
        scope.launch {
            val existing = dao.getDownload(id) ?: return@launch
            if (existing.status == DownloadStatus.PAUSED.name ||
                existing.status == DownloadStatus.FAILED.name ||
                existing.status == DownloadStatus.CANCELLED.name
            ) {
                dao.upsertDownload(
                    existing.copy(
                        status = DownloadStatus.QUEUED.name,
                        errorMessage = null,
                        speedBytesPerSec = 0L,
                        etaSeconds = -1L,
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
                pumpQueue()
            }
        }
    }

    fun retry(id: String) = resume(id)

    fun cancel(id: String) {
        cancelFlags[id]?.set(true)
        pauseFlags[id]?.set(false)
        scope.launch {
            val existing = dao.getDownload(id) ?: return@launch
            dao.upsertDownload(
                existing.copy(
                    status = DownloadStatus.CANCELLED.name,
                    speedBytesPerSec = 0L,
                    etaSeconds = -1L,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            File(partDir, "$id.part").delete()
            val job = synchronized(queueLock) { activeJobs.remove(id) }
            job?.cancel()
            updateNotificationOrStop()
            pumpQueue()
        }
    }

    fun cancelAllActive() {
        val ids = synchronized(queueLock) { activeJobs.keys.toList() }
        ids.forEach { cancel(it) }
        DownloadForegroundService.stop(context)
    }

    fun deleteRecordAndFile(entity: DownloadEntity, deleteFileToo: Boolean) {
        scope.launch {
            cancelFlags[entity.id]?.set(true)
            val job = synchronized(queueLock) { activeJobs.remove(entity.id) }
            job?.cancel()
            File(partDir, "${entity.id}.part").delete()
            if (deleteFileToo) {
                if (entity.savedUriString.startsWith("content://")) {
                    runCatching { context.contentResolver.delete(Uri.parse(entity.savedUriString), null, null) }
                } else if (entity.savedUriString.startsWith("file://")) {
                    runCatching { Uri.parse(entity.savedUriString).path?.let { File(it).delete() } }
                }
                if (entity.savedAbsolutePath.isNotBlank()) {
                    runCatching { File(entity.savedAbsolutePath).delete() }
                }
                onLibraryRefreshNeeded()
            }
            dao.deleteDownload(entity.id)
        }
    }

    private fun pumpQueue() {
        scope.launch {
            val list = runCatching { dao.getAllDownloads() }.getOrDefault(emptyList())
            syncQueue(list)
        }
    }

    /**
     * Synchronized queue dispatcher preventing duplicate concurrent jobs for the same item.
     */
    fun syncQueue(currentList: List<DownloadEntity>) {
        val toStart = synchronized(queueLock) {
            val slotsFree = maxConcurrent.coerceIn(1, 3) - activeJobs.size
            if (slotsFree <= 0) return
            currentList
                .filter { it.status == DownloadStatus.QUEUED.name && !activeJobs.containsKey(it.id) }
                .sortedBy { it.createdAtMs }
                .take(slotsFree)
        }
        toStart.forEach { entity -> startJob(entity) }
    }

    private fun startJob(initial: DownloadEntity) {
        val pauseFlag = AtomicBoolean(false)
        val cancelFlag = AtomicBoolean(false)

        synchronized(queueLock) {
            if (activeJobs.containsKey(initial.id)) return
            pauseFlags[initial.id] = pauseFlag
            cancelFlags[initial.id] = cancelFlag

            val job = scope.launch {
                runDownloadJob(initial, pauseFlag, cancelFlag)
            }
            activeJobs[initial.id] = job
        }
    }

    private suspend fun runDownloadJob(
        initial: DownloadEntity,
        pauseFlag: AtomicBoolean,
        cancelFlag: AtomicBoolean
    ) {
        var conn: HttpURLConnection? = null
        var raf: RandomAccessFile? = null
        val partFile = File(partDir, "${initial.id}.part")
        try {
            val resumeOffset = if (initial.supportsRangeResume && partFile.exists() && partFile.length() > 0L) {
                partFile.length()
            } else {
                if (partFile.exists()) partFile.delete()
                0L
            }

            dao.upsertDownload(
                initial.copy(
                    status = DownloadStatus.DOWNLOADING.name,
                    downloadedBytes = resumeOffset,
                    errorMessage = null,
                    speedBytesPerSec = 0L,
                    etaSeconds = -1L,
                    updatedAtMs = System.currentTimeMillis()
                )
            )

            var (openedConn, code) = openWithRedirects(initial.sourceUrl, resumeOffset)
            conn = openedConn
            var effectiveResumeOffset = resumeOffset

            // Recover from stale `.part` file when server returns HTTP 416
            if (code == 416 && effectiveResumeOffset > 0L) {
                runCatching { conn.disconnect() }
                if (partFile.exists()) partFile.delete()
                effectiveResumeOffset = 0L
                val retry = openWithRedirects(initial.sourceUrl, 0L)
                conn = retry.first
                code = retry.second
            }

            if (code == 401 || code == 403) {
                throw IllegalStateException("Access denied (HTTP $code). This video requires authorization or downloads are disabled.")
            }
            if (code == 404 || code == 410) {
                throw IllegalStateException("Video unavailable or link expired (HTTP $code).")
            }
            if (code !in 200..299 && code != 206) {
                throw IllegalStateException("Server returned HTTP $code.")
            }

            val respContentType = conn.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            val respDisposition = conn.getHeaderField("Content-Disposition").orEmpty()
            if (isRejectedErrorContentType(respContentType, respDisposition)) {
                throw IllegalStateException(
                    "Server returned a web page/error ($respContentType) instead of a downloadable media file."
                )
            }

            val isResumed = code == 206 && effectiveResumeOffset > 0L
            val actualStartOffset = if (isResumed) effectiveResumeOffset else {
                if (partFile.exists()) partFile.delete()
                0L
            }

            val contentRangeTotal = conn.getHeaderField("Content-Range")
                ?.takeIf { it.contains("/") }
                ?.substringAfterLast('/')
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
            val totalBytes = when {
                contentRangeTotal != null -> contentRangeTotal
                isResumed && initial.totalBytes > 0L -> initial.totalBytes
                conn.contentLengthLong > 0L -> actualStartOffset + conn.contentLengthLong
                else -> initial.totalBytes
            }
            val serverSupportsRange = conn.getHeaderField("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true ||
                code == 206 || initial.supportsRangeResume

            // If Content-Type was missing on inspection, update with actual MIME type
            val effectiveMimeType = when {
                respContentType.startsWith("video/") || respContentType.startsWith("audio/") -> respContentType
                initial.mimeType.isNotBlank() -> initial.mimeType
                initial.isAudioOnly -> "audio/mpeg"
                else -> "video/mp4"
            }

            raf = RandomAccessFile(partFile, "rw")
            raf.seek(actualStartOffset)

            var downloaded = actualStartOffset
            var lastTickMs = System.currentTimeMillis()
            var lastSnapshot = downloaded
            val buf = ByteArray(64 * 1024)

            conn.inputStream.use { input ->
                while (true) {
                    if (cancelFlag.get()) {
                        partFile.delete()
                        dao.upsertDownload(
                            initial.copy(
                                status = DownloadStatus.CANCELLED.name,
                                downloadedBytes = downloaded,
                                totalBytes = totalBytes,
                                speedBytesPerSec = 0L,
                                etaSeconds = -1L,
                                updatedAtMs = System.currentTimeMillis()
                            )
                        )
                        return
                    }
                    if (pauseFlag.get()) {
                        raf.fd.sync()
                        dao.upsertDownload(
                            initial.copy(
                                status = DownloadStatus.PAUSED.name,
                                downloadedBytes = downloaded,
                                totalBytes = totalBytes,
                                supportsRangeResume = serverSupportsRange,
                                speedBytesPerSec = 0L,
                                etaSeconds = -1L,
                                updatedAtMs = System.currentTimeMillis()
                            )
                        )
                        return
                    }

                    val read = input.read(buf)
                    if (read <= 0) break
                    raf.write(buf, 0, read)
                    downloaded += read

                    val now = System.currentTimeMillis()
                    if (now - lastTickMs >= 400L) {
                        val dBytes = (downloaded - lastSnapshot).coerceAtLeast(0L)
                        val dSec = ((now - lastTickMs) / 1000.0).coerceAtLeast(0.05)
                        val speed = (dBytes / dSec).toLong()
                        val rem = if (totalBytes > 0L) (totalBytes - downloaded).coerceAtLeast(0L) else -1L
                        val eta = if (speed > 0L && rem >= 0L) rem / speed else -1L
                        lastTickMs = now
                        lastSnapshot = downloaded

                        dao.upsertDownload(
                            initial.copy(
                                mimeType = effectiveMimeType,
                                status = DownloadStatus.DOWNLOADING.name,
                                downloadedBytes = downloaded,
                                totalBytes = totalBytes,
                                supportsRangeResume = serverSupportsRange,
                                speedBytesPerSec = speed,
                                etaSeconds = eta,
                                updatedAtMs = now
                            )
                        )
                        val pct = if (totalBytes > 0L) ((downloaded * 100L) / totalBytes).toInt() else -1
                        DownloadForegroundService.update(
                            context,
                            "Downloading ${initial.fileName}",
                            "${if (pct >= 0) "$pct% · " else ""}${formatSpeed(speed)} · ${formatTransferSize(downloaded)}" +
                                if (totalBytes > 0L) " / ${formatTransferSize(totalBytes)}" else "",
                            pct
                        )
                    }
                }
            }

            raf.fd.sync()
            raf.close()
            raf = null

            // Double-check flags before committing completion
            if (cancelFlag.get()) {
                partFile.delete()
                return
            }
            if (pauseFlag.get()) return

            // Strict integrity validation — NEVER falsely mark empty, HTML, or truncated files as COMPLETED
            val finalSize = partFile.length()
            if (finalSize <= 0L) {
                partFile.delete()
                throw IOException("Downloaded file is empty (0 bytes).")
            }
            if (totalBytes > 0L && finalSize < totalBytes) {
                throw IOException(
                    "Download incomplete (${formatTransferSize(finalSize)} / ${formatTransferSize(totalBytes)}). Tap Retry to continue."
                )
            }
            if (isLikelyHtmlOrJsonError(partFile)) {
                partFile.delete()
                throw IOException(
                    "Server returned an HTML/JSON error page instead of a valid video file. Download blocked or link expired."
                )
            }

            val saveLoc = runCatching { DownloadSaveLocation.valueOf(initial.saveLocation) }
                .getOrDefault(DownloadSaveLocation.MOVIES)
            val entityWithMime = initial.copy(mimeType = effectiveMimeType)
            val (savedUri, savedPath) = publishFileToStorage(partFile, entityWithMime, saveLoc)
            partFile.delete()

            val completedEntity = entityWithMime.copy(
                status = DownloadStatus.COMPLETED.name,
                downloadedBytes = finalSize,
                totalBytes = maxOf(totalBytes, finalSize),
                supportsRangeResume = serverSupportsRange,
                speedBytesPerSec = 0L,
                etaSeconds = 0L,
                savedUriString = savedUri,
                savedAbsolutePath = savedPath,
                errorMessage = null,
                updatedAtMs = System.currentTimeMillis()
            )
            dao.upsertDownload(completedEntity)
            onDownloadCompleted?.invoke(completedEntity)
            if (autoScanToLibrary) {
                onLibraryRefreshNeeded()
            }
        } catch (err: Throwable) {
            if (!pauseFlag.get() && !cancelFlag.get()) {
                val safeErr = err.localizedMessage?.takeIf { it.isNotBlank() } ?: "Download interrupted"
                dao.upsertDownload(
                    initial.copy(
                        status = DownloadStatus.FAILED.name,
                        downloadedBytes = partFile.length().coerceAtLeast(0L),
                        speedBytesPerSec = 0L,
                        etaSeconds = -1L,
                        errorMessage = safeErr,
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
            }
        } finally {
            runCatching { raf?.close() }
            runCatching { conn?.disconnect() }
            synchronized(queueLock) {
                activeJobs.remove(initial.id)
                pauseFlags.remove(initial.id)
                cancelFlags.remove(initial.id)
            }
            refreshStorage()
            updateNotificationOrStop()
            pumpQueue()
        }
    }

    private fun updateNotificationOrStop() {
        val empty = synchronized(queueLock) { activeJobs.isEmpty() }
        if (empty) {
            DownloadForegroundService.stop(context)
        }
    }

    private fun publishFileToStorage(
        partFile: File,
        entity: DownloadEntity,
        location: DownloadSaveLocation
    ): Pair<String, String> {
        val baseDirName = when {
            entity.isAudioOnly -> Environment.DIRECTORY_MUSIC
            location == DownloadSaveLocation.MOVIES -> Environment.DIRECTORY_MOVIES
            else -> Environment.DIRECTORY_DOWNLOADS
        }
        val relPath = "$baseDirName/${location.subFolder}"
        val finalName = ensureMediaExtension(entity.fileName, entity.mimeType, entity.isAudioOnly)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = when {
                entity.isAudioOnly -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                location == DownloadSaveLocation.MOVIES -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
            }
            var pendingUri: Uri? = null
            val result = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, finalName)
                    put(MediaStore.MediaColumns.MIME_TYPE, entity.mimeType.ifBlank { if (entity.isAudioOnly) "audio/mpeg" else "video/mp4" })
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val itemUri = context.contentResolver.insert(collection, values)
                    ?: throw IllegalStateException("MediaStore insert returned null")
                pendingUri = itemUri
                var written = 0L
                context.contentResolver.openOutputStream(itemUri)?.use { out ->
                    FileInputStream(partFile).use { input ->
                        written = input.copyTo(out, 64 * 1024)
                    }
                    out.flush()
                } ?: throw IllegalStateException("Unable to open MediaStore output stream")
                if (written <= 0L) {
                    throw IOException("Failed to write downloaded bytes to Gallery/MediaStore.")
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                context.contentResolver.update(itemUri, values, null, null)
                pendingUri = null
                itemUri.toString() to "$relPath/$finalName"
            }
            if (result.isSuccess) return result.getOrThrow()
            // Clean up any abandoned IS_PENDING entry so Gallery never shows a broken video
            pendingUri?.let { orphan ->
                runCatching { context.contentResolver.delete(orphan, null, null) }
            }
        }

        // Fallback to app-specific external media folder
        val dir = File(context.getExternalFilesDir(baseDirName) ?: context.filesDir, location.subFolder).apply { mkdirs() }
        var target = File(dir, finalName)
        if (target.exists()) {
            val base = finalName.substringBeforeLast('.')
            val ext = finalName.substringAfterLast('.', "")
            target = File(dir, if (ext.isNotBlank()) "${base}_${System.currentTimeMillis()}.$ext" else "${base}_${System.currentTimeMillis()}")
        }
        var written = 0L
        FileInputStream(partFile).use { input ->
            FileOutputStream(target).use { out ->
                written = input.copyTo(out, 64 * 1024)
                out.flush()
            }
        }
        if (written <= 0L || !target.exists() || target.length() <= 0L) {
            target.delete()
            throw IOException("Failed to save downloaded video file to storage.")
        }
        runCatching {
            MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(entity.mimeType), null)
        }
        return target.toURI().toString() to target.absolutePath
    }

    private fun openWithRedirects(startUrl: String, resumeOffset: Long): Pair<HttpURLConnection, Int> {
        var currentUrl = LinkInspector.unwrapRedirectWrapper(startUrl)
        var hops = 0
        while (hops < 10) {
            if (!LinkInspector.isSafeRemoteUrl(currentUrl, allowLoopbackForTesting)) {
                throw SecurityException("Blocked unsafe redirect URL while downloading file")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "WaqasVideoPlayer/1.3.1")
                if (resumeOffset > 0L) {
                    setRequestProperty("Range", "bytes=$resumeOffset-")
                }
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) {
                    throw IllegalStateException("Server redirected without a target URL (HTTP $code)")
                }
                currentUrl = LinkInspector.unwrapRedirectWrapper(URL(URL(currentUrl), loc).toString())
                hops++
                continue
            }
            return conn to code
        }
        throw IllegalStateException("Too many HTTP redirects while downloading file")
    }

    companion object {
        internal fun isRejectedErrorContentType(contentType: String, disposition: String): Boolean {
            if (disposition.contains("attachment", ignoreCase = true) && contentType == "application/octet-stream") {
                return false
            }
            val ct = contentType.lowercase()
            return ct == "text/html" ||
                ct == "application/xhtml+xml" ||
                ct == "application/json" ||
                ct == "text/xml" ||
                ct == "application/xml" ||
                ct.contains("mpegurl") ||
                ct.contains("dash+xml")
        }

        internal fun isLikelyHtmlOrJsonError(file: File): Boolean {
            if (!file.exists() || file.length() == 0L) return true
            return runCatching {
                val head = ByteArray(minOf(512, file.length().toInt()))
                FileInputStream(file).use { it.read(head) }
                val text = String(head, Charsets.UTF_8).trimStart().lowercase()
                text.startsWith("<!doctype html") ||
                    text.startsWith("<html") ||
                    text.startsWith("<?xml") ||
                    (text.startsWith("{") && (text.contains("\"error\"") || text.contains("\"status\"") || text.contains("\"message\"")))
            }.getOrDefault(false)
        }

        internal fun ensureMediaExtension(rawName: String, mimeType: String, isAudioOnly: Boolean): String {
            val clean = rawName.trim().ifBlank { if (isAudioOnly) "waqas_audio" else "waqas_video" }
            val knownExts = setOf("mp4", "webm", "mov", "mkv", "m4v", "3gp", "avi", "ts", "mp3", "m4a", "aac", "wav", "flac", "ogg", "opus")
            val currentExt = clean.substringAfterLast('.', "").lowercase()
            if (currentExt in knownExts) return clean
            val mimeExt = MimeTypeMap.getSingleton()
                .getExtensionFromMimeType(mimeType.substringBefore(';').trim().lowercase())
                .orEmpty()
            val chosenExt = when {
                mimeExt.isNotBlank() && mimeExt in knownExts -> mimeExt
                isAudioOnly -> "mp3"
                else -> "mp4"
            }
            return "$clean.$chosenExt"
        }
    }
}
