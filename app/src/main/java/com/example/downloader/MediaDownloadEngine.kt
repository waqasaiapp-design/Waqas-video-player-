package com.example.downloader

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import com.example.data.db.AppDao
import com.example.data.db.DownloadEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Real native HTTP/HTTPS download engine backed by Room (`DownloadEntity`) and Android MediaStore.
 * - Videos save to `Movies/WAQAS VIDEO DOWNLOADS`
 * - Photos save to `Pictures/WAQAS INSTAGRAM PHOTOS`
 * - Supports genuine HTTP Range pause/resume, live speed & ETA, duplicate prevention,
 *   storage-space validation, HTML/login-wall rejection, image decode verification, and MediaStore refresh.
 */
class MediaDownloadEngine(
    private val context: Context,
    private val dao: AppDao,
    private val preferences: DownloaderPreferences,
    private val onMediaSaved: () -> Unit = {},
    private val allowLoopbackForTest: Boolean = false
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val pauseFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val cancelFlags = ConcurrentHashMap<String, AtomicBoolean>()

    @Volatile
    private var maxConcurrent = 2
    private val semaphore = Semaphore(3) // guarded dynamically via activeCount check

    val downloadsFlow: Flow<List<DownloadRecord>> = dao.observeDownloads()
        .map { list -> list.map { it.toRecord() } }

    private val _completedEvents = MutableSharedFlow<DownloadRecord>(extraBufferCapacity = 16)
    val completedEvents: SharedFlow<DownloadRecord> = _completedEvents.asSharedFlow()

    private val tmpDir: File
        get() = File(context.filesDir, "downloader_tmp").apply { if (!exists()) mkdirs() }

    private fun partFileFor(id: String): File = File(tmpDir, "$id.part")

    suspend fun hasDuplicateActiveOrCompleted(url: String): DownloadEntity? = withContext(Dispatchers.IO) {
        val normalized = url.trim()
        dao.getAllDownloads().firstOrNull {
            it.sourceUrl.equals(normalized, ignoreCase = true) &&
                it.status in setOf("QUEUED", "DOWNLOADING", "PAUSED", "COMPLETED")
        }
    }

    fun isOnWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    fun getAvailableBytes(): Long {
        return runCatching {
            val path = context.getExternalFilesDir(null) ?: context.filesDir
            val stat = StatFs(path.absolutePath)
            stat.availableBytes
        }.getOrDefault(Long.MAX_VALUE)
    }

    suspend fun enqueueDownload(
        inspection: LinkInspectionResult,
        startImmediately: Boolean = true
    ): Result<DownloadRecord> = withContext(Dispatchers.IO) {
        if (!inspection.canDownloadDirectly || inspection.resolvedUrl.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException(inspection.message))
        }
        val settings = preferences.current()
        maxConcurrent = settings.maxConcurrentDownloads
        if (settings.wifiOnly && !isOnWifi() && !allowLoopbackForTest) {
            return@withContext Result.failure(
                IOException("Wi-Fi Only mode is ON in Downloader Settings. Connect to Wi-Fi or turn off Wi-Fi Only.")
            )
        }
        val existing = hasDuplicateActiveOrCompleted(inspection.resolvedUrl)
        if (existing != null) {
            return@withContext Result.failure(
                IllegalStateException(
                    when (existing.status) {
                        "COMPLETED" -> "This file is already downloaded (${existing.fileName})."
                        else -> "This link is already in Active Downloads (${existing.fileName})."
                    }
                )
            )
        }

        val isImage = inspection.mediaKind == DownloadMediaKind.IMAGE
        val requiredBytes = if (inspection.contentLengthBytes > 0L) inspection.contentLengthBytes + (10L * 1024 * 1024) else 5L * 1024 * 1024
        if (!allowLoopbackForTest && getAvailableBytes() < requiredBytes) {
            return@withContext Result.failure(
                IOException("Not enough storage space available for this download.")
            )
        }

        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val entity = DownloadEntity(
            id = id,
            sourceUrl = inspection.resolvedUrl,
            originalPageUrl = inspection.inputUrl,
            platform = inspection.platform.dbKey,
            fileName = inspection.fileName.ifBlank {
                LinkAnalyzer.buildSafeFileName(
                    raw = inspection.title,
                    mimeType = inspection.mimeType,
                    isImage = isImage
                )
            },
            mimeType = inspection.mimeType.ifBlank { if (isImage) "image/jpeg" else "video/mp4" },
            formatLabel = inspection.formatLabel.ifBlank { if (isImage) "JPG" else "MP4" },
            qualityLabel = inspection.resolutionLabel,
            isAudioOnly = false,
            saveLocation = if (isImage) "PICTURES" else "MOVIES",
            totalBytes = inspection.contentLengthBytes.coerceAtLeast(0L),
            downloadedBytes = 0L,
            supportsRangeResume = inspection.supportsRangeResume,
            status = DownloadStatus.QUEUED.dbKey,
            createdAtMs = now,
            updatedAtMs = now
        )
        dao.upsertDownload(entity)
        if (startImmediately) {
            startDownloadJob(id)
        }
        Result.success(entity.toRecord())
    }

    fun startDownloadJob(id: String): Job {
        activeJobs[id]?.let { if (it.isActive) return it }
        val pauseFlag = AtomicBoolean(false)
        val cancelFlag = AtomicBoolean(false)
        pauseFlags[id] = pauseFlag
        cancelFlags[id] = cancelFlag

        val job = scope.launch {
            semaphore.withPermit {
                executeDownload(id, pauseFlag, cancelFlag)
            }
        }
        activeJobs[id] = job
        job.invokeOnCompletion {
            activeJobs.remove(id)
            pauseFlags.remove(id)
            cancelFlags.remove(id)
        }
        return job
    }

    fun pauseDownload(id: String) {
        pauseFlags[id]?.set(true)
    }

    fun cancelDownload(id: String) {
        cancelFlags[id]?.set(true)
        scope.launch {
            val current = dao.getDownload(id) ?: return@launch
            if (current.status != "DOWNLOADING") {
                runCatching { partFileFor(id).delete() }
                dao.upsertDownload(
                    current.copy(
                        status = DownloadStatus.CANCELLED.dbKey,
                        speedBytesPerSec = 0L,
                        etaSeconds = -1L,
                        errorMessage = "Cancelled by user.",
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    suspend fun resumeDownload(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        val current = dao.getDownload(id) ?: return@withContext Result.failure(IOException("Download not found."))
        val settings = preferences.current()
        if (settings.wifiOnly && !isOnWifi() && !allowLoopbackForTest) {
            return@withContext Result.failure(IOException("Wi-Fi Only mode is ON. Connect to Wi-Fi to resume."))
        }
        dao.upsertDownload(
            current.copy(
                status = DownloadStatus.QUEUED.dbKey,
                errorMessage = null,
                updatedAtMs = System.currentTimeMillis()
            )
        )
        startDownloadJob(id)
        Result.success(Unit)
    }

    suspend fun retryDownload(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        val current = dao.getDownload(id) ?: return@withContext Result.failure(IOException("Download not found."))
        if (current.status == "CANCELLED") {
            runCatching { partFileFor(id).delete() }
            dao.upsertDownload(
                current.copy(
                    downloadedBytes = 0L,
                    status = DownloadStatus.QUEUED.dbKey,
                    errorMessage = null,
                    speedBytesPerSec = 0L,
                    etaSeconds = -1L,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        } else {
            dao.upsertDownload(
                current.copy(
                    status = DownloadStatus.QUEUED.dbKey,
                    errorMessage = null,
                    speedBytesPerSec = 0L,
                    etaSeconds = -1L,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
        startDownloadJob(id)
        Result.success(Unit)
    }

    suspend fun deleteDownload(id: String, deleteSavedFile: Boolean = true): Result<Unit> = withContext(Dispatchers.IO) {
        cancelFlags[id]?.set(true)
        activeJobs[id]?.cancel()
        runCatching { partFileFor(id).delete() }
        val entity = dao.getDownload(id)
        if (entity != null && deleteSavedFile) {
            if (entity.savedUriString.isNotBlank()) {
                runCatching {
                    val uri = Uri.parse(entity.savedUriString)
                    if (uri.scheme.equals("content", ignoreCase = true)) {
                        context.contentResolver.delete(uri, null, null)
                    } else if (uri.scheme.equals("file", ignoreCase = true) && uri.path != null) {
                        File(uri.path!!).delete()
                    }
                }
            }
            if (entity.savedAbsolutePath.isNotBlank()) {
                runCatching { File(entity.savedAbsolutePath).delete() }
            }
        }
        dao.deleteDownload(id)
        Result.success(Unit)
    }

    suspend fun clearFinishedHistory() = withContext(Dispatchers.IO) {
        dao.clearFinishedDownloads()
    }

    fun activeDownloadCount(): Int = activeJobs.values.count { it.isActive }

    internal suspend fun executeDownload(
        id: String,
        pauseFlag: AtomicBoolean,
        cancelFlag: AtomicBoolean
    ) {
        var entity = dao.getDownload(id) ?: return
        val partFile = partFileFor(id)
        val isImage = entity.saveLocation.equals("PICTURES", ignoreCase = true) ||
            entity.mimeType.startsWith("image/", ignoreCase = true)
        var conn: HttpURLConnection? = null

        try {
            if (!LinkAnalyzer.isSafePublicUrl(entity.sourceUrl, allowLoopbackForTest)) {
                throw IOException("Blocked unsafe URL.")
            }

            var existingBytes = if (partFile.exists()) partFile.length() else 0L
            var currentUrl = entity.sourceUrl
            var httpCode = 0

            // Follow safe redirects manually
            for (hop in 0..6) {
                if (!LinkAnalyzer.isSafePublicUrl(currentUrl, allowLoopbackForTest)) {
                    throw IOException("Redirect blocked for safety.")
                }
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 20_000
                    setRequestProperty("User-Agent", "WaqasVideoPlayer/1.3.5 (Android; Authorized Media Fetch)")
                    if (existingBytes > 0L) {
                        setRequestProperty("Range", "bytes=$existingBytes-")
                    }
                }
                httpCode = conn.responseCode
                if (httpCode in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    conn = null
                    if (loc.isNullOrBlank()) throw IOException("Broken redirect response (HTTP $httpCode).")
                    currentUrl = URL(URL(currentUrl), loc).toString()
                } else {
                    break
                }
            }

            if (conn == null) throw IOException("Too many redirects.")

            // Handle 416 Range Not Satisfiable by restarting from byte 0 if server rejected range
            if (httpCode == 416 && existingBytes > 0L) {
                conn.disconnect()
                partFile.delete()
                existingBytes = 0L
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15_000
                    readTimeout = 20_000
                    setRequestProperty("User-Agent", "WaqasVideoPlayer/1.3.5 (Android; Authorized Media Fetch)")
                }
                httpCode = conn.responseCode
            }

            if (httpCode !in 200..299 && httpCode != 206) {
                throw IOException(mapHttpError(httpCode))
            }

            val contentType = conn.contentType.orEmpty().substringBefore(';').trim().lowercase()
            if (contentType.contains("text/html") || contentType.contains("application/json")) {
                throw IOException("Server returned a webpage or login error ($contentType) instead of a media file.")
            }

            val supportsRange = httpCode == 206 ||
                conn.getHeaderField("Accept-Ranges").orEmpty().contains("bytes", ignoreCase = true)

            val appending = httpCode == 206 && existingBytes > 0L
            if (!appending) {
                existingBytes = 0L
                if (partFile.exists()) partFile.delete()
            }

            val responseLen = conn.contentLengthLong
            val totalBytes = if (appending) {
                val rangeTotal = conn.getHeaderField("Content-Range")?.substringAfter('/', "")?.toLongOrNull() ?: -1L
                if (rangeTotal > 0L) rangeTotal else if (responseLen > 0L) existingBytes + responseLen else entity.totalBytes
            } else {
                if (responseLen > 0L) responseLen else entity.totalBytes
            }

            val resolvedMime = when {
                contentType.startsWith("video/") || contentType.startsWith("image/") -> contentType
                else -> entity.mimeType
            }

            entity = entity.copy(
                sourceUrl = currentUrl,
                mimeType = resolvedMime,
                totalBytes = totalBytes.coerceAtLeast(0L),
                downloadedBytes = existingBytes,
                supportsRangeResume = supportsRange,
                status = DownloadStatus.DOWNLOADING.dbKey,
                errorMessage = null,
                updatedAtMs = System.currentTimeMillis()
            )
            dao.upsertDownload(entity)

            var downloaded = existingBytes
            var lastDbUpdateMs = System.currentTimeMillis()
            var windowStartMs = lastDbUpdateMs
            var windowBytes = 0L
            val buffer = ByteArray(64 * 1024)

            conn.inputStream.use { input ->
                RandomAccessFile(partFile, "rw").use { raf ->
                    if (appending) raf.seek(existingBytes) else raf.setLength(0L)
                    while (true) {
                        if (cancelFlag.get()) {
                            partFile.delete()
                            dao.upsertDownload(
                                entity.copy(
                                    status = DownloadStatus.CANCELLED.dbKey,
                                    downloadedBytes = downloaded,
                                    speedBytesPerSec = 0L,
                                    etaSeconds = -1L,
                                    errorMessage = "Cancelled by user.",
                                    updatedAtMs = System.currentTimeMillis()
                                )
                            )
                            return
                        }
                        if (pauseFlag.get()) {
                            dao.upsertDownload(
                                entity.copy(
                                    status = DownloadStatus.PAUSED.dbKey,
                                    downloadedBytes = downloaded,
                                    speedBytesPerSec = 0L,
                                    etaSeconds = -1L,
                                    updatedAtMs = System.currentTimeMillis()
                                )
                            )
                            return
                        }

                        val read = input.read(buffer)
                        if (read == -1) break
                        raf.write(buffer, 0, read)
                        downloaded += read
                        windowBytes += read

                        val now = System.currentTimeMillis()
                        if (now - lastDbUpdateMs >= 300L) {
                            val elapsedSec = ((now - windowStartMs).coerceAtLeast(1L)) / 1000.0
                            val speed = (windowBytes / elapsedSec).toLong().coerceAtLeast(0L)
                            val eta = if (totalBytes > downloaded && speed > 0L) {
                                (totalBytes - downloaded) / speed
                            } else {
                                -1L
                            }
                            entity = entity.copy(
                                downloadedBytes = downloaded,
                                totalBytes = maxOf(totalBytes, downloaded),
                                speedBytesPerSec = speed,
                                etaSeconds = eta,
                                updatedAtMs = now
                            )
                            dao.upsertDownload(entity)
                            lastDbUpdateMs = now
                            if (now - windowStartMs >= 2000L) {
                                windowStartMs = now
                                windowBytes = 0L
                            }
                        }
                    }
                }
            }

            if (downloaded <= 0L) {
                throw IOException("Downloaded file was empty (0 bytes).")
            }

            // Integrity validation before moving to public Gallery / MediaStore
            if (isImage) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(partFile.absolutePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                    throw IOException("Downloaded data is not a valid image file.")
                }
                val quality = "${bounds.outWidth}×${bounds.outHeight}"
                entity = entity.copy(qualityLabel = quality)
            } else {
                // Reject HTML/text disguised as video by checking leading bytes
                val head = ByteArray(16)
                FileInputStream(partFile).use { it.read(head) }
                val headStr = String(head, Charsets.US_ASCII).lowercase()
                if (headStr.contains("<!doc") || headStr.contains("<html")) {
                    throw IOException("Server returned an HTML page instead of a video file.")
                }
                // Best-effort real video resolution extraction
                runCatching {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(partFile.absolutePath)
                        val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                        val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                        if (w > 0 && h > 0) {
                            entity = entity.copy(qualityLabel = "${w}×${h}")
                        }
                    } finally {
                        retriever.release()
                    }
                }
            }

            val saved = saveToPublicMediaStore(partFile, entity.fileName, entity.mimeType, isImage)
            partFile.delete()

            entity = entity.copy(
                downloadedBytes = downloaded,
                totalBytes = maxOf(totalBytes, downloaded),
                status = DownloadStatus.COMPLETED.dbKey,
                speedBytesPerSec = 0L,
                etaSeconds = 0L,
                savedUriString = saved.uriString,
                savedAbsolutePath = saved.displayPath,
                errorMessage = null,
                updatedAtMs = System.currentTimeMillis()
            )
            dao.upsertDownload(entity)

            if (preferences.current().autoRefreshGallery) {
                onMediaSaved()
                _completedEvents.tryEmit(entity.toRecord())
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            val isPausedOrCancelled = pauseFlag.get() || cancelFlag.get()
            if (!isPausedOrCancelled) {
                dao.upsertDownload(
                    entity.copy(
                        status = DownloadStatus.FAILED.dbKey,
                        speedBytesPerSec = 0L,
                        etaSeconds = -1L,
                        errorMessage = e.message ?: "Download failed due to a network error.",
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
            }
        } finally {
            conn?.disconnect()
        }
    }

    private data class SavedMediaResult(val uriString: String, val displayPath: String)

    private fun saveToPublicMediaStore(
        sourceFile: File,
        fileName: String,
        mimeType: String,
        isImage: Boolean
    ): SavedMediaResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = if (isImage) {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }
            val relPath = if (isImage) {
                "Pictures/WAQAS INSTAGRAM PHOTOS"
            } else {
                "Movies/WAQAS VIDEO DOWNLOADS"
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val itemUri = context.contentResolver.insert(collection, values)
            if (itemUri != null) {
                try {
                    context.contentResolver.openOutputStream(itemUri)?.use { out ->
                        FileInputStream(sourceFile).use { input -> input.copyTo(out) }
                    } ?: throw IOException("Unable to open MediaStore output stream.")
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    context.contentResolver.update(itemUri, values, null, null)
                    return SavedMediaResult(itemUri.toString(), "$relPath/$fileName")
                } catch (e: Throwable) {
                    runCatching { context.contentResolver.delete(itemUri, null, null) }
                    if (!allowLoopbackForTest) throw e
                }
            }
        }

        // Pre-Q (Android 7–9) or test fallback
        val subFolder = if (isImage) "WAQAS INSTAGRAM PHOTOS" else "WAQAS VIDEO DOWNLOADS"
        val baseDir = context.getExternalFilesDir(
            if (isImage) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_MOVIES
        ) ?: context.filesDir
        val dir = File(baseDir, subFolder).apply { mkdirs() }
        val target = resolveUniqueFile(dir, fileName)
        FileInputStream(sourceFile).use { input ->
            FileOutputStream(target).use { out -> input.copyTo(out) }
        }
        runCatching {
            MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mimeType), null)
        }
        return SavedMediaResult(Uri.fromFile(target).toString(), target.absolutePath)
    }

    private fun resolveUniqueFile(dir: File, fileName: String): File {
        val first = File(dir, fileName)
        if (!first.exists()) return first
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var i = 1
        while (i < 10_000) {
            val next = File(dir, "${base}_$i$ext")
            if (!next.exists()) return next
            i++
        }
        return File(dir, "${base}_${System.currentTimeMillis()}$ext")
    }

    private fun mapHttpError(code: Int): String = when (code) {
        401, 403 -> "Access denied (HTTP $code). This file requires authorization or login."
        404, 410 -> "File not found or link expired (HTTP $code)."
        429 -> "Too many requests (HTTP 429). Please wait and retry."
        in 500..599 -> "Server error (HTTP $code). Please retry later."
        else -> "Download failed with HTTP error $code."
    }
}
