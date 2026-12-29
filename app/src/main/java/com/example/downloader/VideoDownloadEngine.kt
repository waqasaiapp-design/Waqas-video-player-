package com.example.downloader

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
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
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Real queued HTTP(S) media download engine:
 * - Storage space check via StatFs
 * - Configurable max concurrent queue
 * - Real-time progress, speed (B/s), ETA
 * - True Pause & Resume via HTTP Range headers when supported
 * - Interrupted download recovery using `.part` files
 * - Saves to Movies/WaqasDownloads or Downloads/WaqasDownloads & scans into MediaStore
 * - Never uploads files anywhere, never fabricates progress
 */
class VideoDownloadEngine(
    private val context: Context,
    private val dao: AppDao,
    private val onLibraryRefreshNeeded: () -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val pauseFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val cancelFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val partDir: File by lazy {
        File(context.cacheDir, "waqas_downloads").apply { mkdirs() }
    }

    @Volatile
    var maxConcurrent: Int = 2

    private val _storageStatus = MutableStateFlow(StorageStatus())
    val storageStatus: StateFlow<StorageStatus> = _storageStatus.asStateFlow()

    init {
        DownloadForegroundService.onCancelAllRequested = { cancelAllActive() }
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
        refreshStorage()
        val free = _storageStatus.value.freeBytes
        if (option.sizeBytes > 0L && free > 0L && option.sizeBytes + (50L * 1024L * 1024L) > free) {
            return Result.failure(
                IllegalStateException(
                    "Not enough storage space. Need ${formatTransferSize(option.sizeBytes)}, available ${formatTransferSize(free)}."
                )
            )
        }
        val safeName = ShareCrypto.sanitizeFileName(fileName)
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
                dao.upsertDownload(existing.copy(status = DownloadStatus.PAUSED.name, speedBytesPerSec = 0L, updatedAtMs = System.currentTimeMillis()))
            }
            activeJobs[id]?.cancel()
            activeJobs.remove(id)
            updateNotificationOrStop()
            pumpQueue()
        }
    }

    fun resume(id: String) {
        scope.launch {
            val existing = dao.getDownload(id) ?: return@launch
            if (existing.status == DownloadStatus.PAUSED.name || existing.status == DownloadStatus.FAILED.name || existing.status == DownloadStatus.CANCELLED.name) {
                dao.upsertDownload(existing.copy(status = DownloadStatus.QUEUED.name, errorMessage = null, updatedAtMs = System.currentTimeMillis()))
                pumpQueue()
            }
        }
    }

    fun cancel(id: String) {
        cancelFlags[id]?.set(true)
        pauseFlags[id]?.set(false)
        scope.launch {
            val existing = dao.getDownload(id) ?: return@launch
            dao.upsertDownload(existing.copy(status = DownloadStatus.CANCELLED.name, speedBytesPerSec = 0L, updatedAtMs = System.currentTimeMillis()))
            File(partDir, "$id.part").delete()
            activeJobs[id]?.cancel()
            activeJobs.remove(id)
            updateNotificationOrStop()
            pumpQueue()
        }
    }

    fun cancelAllActive() {
        activeJobs.keys.toList().forEach { cancel(it) }
        DownloadForegroundService.stop(context)
    }

    fun deleteRecordAndFile(entity: DownloadEntity, deleteFileToo: Boolean) {
        scope.launch {
            cancelFlags[entity.id]?.set(true)
            activeJobs[entity.id]?.cancel()
            activeJobs.remove(entity.id)
            File(partDir, "${entity.id}.part").delete()
            if (deleteFileToo) {
                if (entity.savedUriString.isNotBlank()) {
                    runCatching { context.contentResolver.delete(android.net.Uri.parse(entity.savedUriString), null, null) }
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
     * Called by ViewModel whenever downloads list updates or a new item is enqueued,
     * keeping queue concurrency synchronized with Room source of truth.
     */
    fun syncQueue(currentList: List<DownloadEntity>) {
        val slotsFree = maxConcurrent.coerceIn(1, 3) - activeJobs.size
        if (slotsFree <= 0) return
        currentList
            .filter { it.status == DownloadStatus.QUEUED.name && !activeJobs.containsKey(it.id) }
            .sortedBy { it.createdAtMs }
            .take(slotsFree)
            .forEach { entity ->
                startJob(entity)
            }
    }

    private fun startJob(initial: DownloadEntity) {
        val pauseFlag = AtomicBoolean(false)
        val cancelFlag = AtomicBoolean(false)
        pauseFlags[initial.id] = pauseFlag
        cancelFlags[initial.id] = cancelFlag

        val job = scope.launch {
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
                        updatedAtMs = System.currentTimeMillis()
                    )
                )

                var (openedConn, code) = openWithRedirects(initial.sourceUrl, resumeOffset)
                conn = openedConn
                var effectiveResumeOffset = resumeOffset

                // Handle stale .part file when server file changed or .part already reached end
                if (code == 416 && effectiveResumeOffset > 0L) {
                    runCatching { conn?.disconnect() }
                    if (partFile.exists()) partFile.delete()
                    effectiveResumeOffset = 0L
                    val retry = openWithRedirects(initial.sourceUrl, 0L)
                    conn = retry.first
                    code = retry.second
                }

                if (code !in 200..299 && code != 206) {
                    throw IllegalStateException("Server returned HTTP $code")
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
                                    updatedAtMs = System.currentTimeMillis()
                                )
                            )
                            return@launch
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
                                    updatedAtMs = System.currentTimeMillis()
                                )
                            )
                            return@launch
                        }

                        val read = input.read(buf)
                        if (read <= 0) break
                        raf.write(buf, 0, read)
                        downloaded += read

                        val now = System.currentTimeMillis()
                        if (now - lastTickMs >= 450L) {
                            val dBytes = (downloaded - lastSnapshot).coerceAtLeast(0L)
                            val dSec = ((now - lastTickMs) / 1000.0).coerceAtLeast(0.05)
                            val speed = (dBytes / dSec).toLong()
                            val rem = if (totalBytes > 0L) (totalBytes - downloaded).coerceAtLeast(0L) else -1L
                            val eta = if (speed > 0L && rem >= 0L) rem / speed else -1L
                            lastTickMs = now
                            lastSnapshot = downloaded

                            dao.upsertDownload(
                                initial.copy(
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
                                "${formatSpeed(speed)} · ${formatTransferSize(downloaded)}" +
                                    if (totalBytes > 0L) " / ${formatTransferSize(totalBytes)}" else "",
                                pct
                            )
                        }
                    }
                }

                raf.fd.sync()
                raf.close()
                raf = null

                // Publish file into Movies/WaqasDownloads or Downloads/WaqasDownloads
                val saveLoc = runCatching { DownloadSaveLocation.valueOf(initial.saveLocation) }
                    .getOrDefault(DownloadSaveLocation.MOVIES)
                val (savedUri, savedPath) = publishFileToStorage(partFile, initial, saveLoc)
                partFile.delete()

                dao.upsertDownload(
                    initial.copy(
                        status = DownloadStatus.COMPLETED.name,
                        downloadedBytes = if (totalBytes > 0L) totalBytes else downloaded,
                        totalBytes = if (totalBytes > 0L) totalBytes else downloaded,
                        supportsRangeResume = serverSupportsRange,
                        speedBytesPerSec = 0L,
                        etaSeconds = 0L,
                        savedUriString = savedUri,
                        savedAbsolutePath = savedPath,
                        errorMessage = null,
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
                onLibraryRefreshNeeded()
            } catch (err: Throwable) {
                if (!pauseFlag.get() && !cancelFlag.get()) {
                    dao.upsertDownload(
                        initial.copy(
                            status = DownloadStatus.FAILED.name,
                            downloadedBytes = partFile.length().coerceAtLeast(0L),
                            speedBytesPerSec = 0L,
                            errorMessage = err.localizedMessage ?: "Download interrupted",
                            updatedAtMs = System.currentTimeMillis()
                        )
                    )
                }
            } finally {
                runCatching { raf?.close() }
                runCatching { conn?.disconnect() }
                activeJobs.remove(initial.id)
                pauseFlags.remove(initial.id)
                cancelFlags.remove(initial.id)
                refreshStorage()
                updateNotificationOrStop()
                pumpQueue()
            }
        }
        activeJobs[initial.id] = job
    }

    private fun updateNotificationOrStop() {
        if (activeJobs.isEmpty()) {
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

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = when {
                entity.isAudioOnly -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                location == DownloadSaveLocation.MOVIES -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
            }
            val result = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, entity.fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, entity.mimeType.ifBlank { "video/mp4" })
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val itemUri = context.contentResolver.insert(collection, values)
                    ?: throw IllegalStateException("MediaStore insert returned null")
                context.contentResolver.openOutputStream(itemUri)?.use { out ->
                    FileInputStream(partFile).use { it.copyTo(out, 64 * 1024) }
                } ?: throw IllegalStateException("Unable to open output stream")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                context.contentResolver.update(itemUri, values, null, null)
                itemUri.toString() to "$relPath/${entity.fileName}"
            }
            if (result.isSuccess) return result.getOrThrow()
        }

        // Fallback to app-specific external media folder
        val dir = File(context.getExternalFilesDir(baseDirName), location.subFolder).apply { mkdirs() }
        val target = File(dir, entity.fileName)
        FileInputStream(partFile).use { input ->
            FileOutputStream(target).use { out -> input.copyTo(out, 64 * 1024) }
        }
        runCatching {
            MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(entity.mimeType), null)
        }
        return target.toURI().toString() to target.absolutePath
    }

    private fun openWithRedirects(startUrl: String, resumeOffset: Long): Pair<HttpURLConnection, Int> {
        var currentUrl = startUrl
        var hops = 0
        while (hops < 6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "WaqasVideoPlayer/1.3")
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
                currentUrl = URL(URL(currentUrl), loc).toString()
                hops++
                continue
            }
            return conn to code
        }
        throw IllegalStateException("Too many HTTP redirects while downloading file")
    }
}
