package com.example.downloader

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.db.AppDao
import com.example.data.db.DownloadEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class MediaDownloadEngine(
    private val context: Context,
    private val dao: AppDao,
    private val allowPrivateHostsForTesting: Boolean = false,
    private val cookieProvider: (String) -> String = { "" }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val requestHeadersById = ConcurrentHashMap<String, Map<String, String>>()
    private val companionAudioById = ConcurrentHashMap<String, Pair<String, String>>()
    private val resolver = MediaUrlResolver(
        allowPrivateHostsForTesting = allowPrivateHostsForTesting,
        cookieProvider = cookieProvider
    )

    private val _completedEvents = MutableSharedFlow<DownloadCompletedEvent>(extraBufferCapacity = 16)
    val completedEvents: SharedFlow<DownloadCompletedEvent> = _completedEvents.asSharedFlow()

    val tasksFlow: Flow<List<DownloadTask>> = dao.observeDownloads().map { list ->
        list.map { it.toTask() }
    }

    suspend fun enqueue(item: DownloadableMedia): String {
        val ext = MediaUrlResolver.extFromMime(item.mimeType, item.kind)
        val baseName = MediaUrlResolver.sanitizeFileName(item.title, fallback = "${item.platform.name.lowercase()}_${System.currentTimeMillis()}")
        val finalFileName = if (baseName.endsWith(".$ext", ignoreCase = true)) baseName else "$baseName.$ext"
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val saveBucket = when (item.kind) {
            MediaKind.PHOTO -> "PICTURES"
            MediaKind.AUDIO -> "MUSIC"
            MediaKind.VIDEO -> "MOVIES"
        }

        val entity = DownloadEntity(
            id = id,
            sourceUrl = item.mediaUrl,
            originalPageUrl = item.pageUrl.ifBlank { item.mediaUrl },
            platform = item.platform.name,
            fileName = finalFileName,
            mimeType = item.mimeType,
            formatLabel = item.formatLabel,
            qualityLabel = item.qualityLabel,
            isAudioOnly = item.kind == MediaKind.AUDIO,
            saveLocation = saveBucket,
            totalBytes = item.sizeBytesEstimate.coerceAtLeast(0L),
            downloadedBytes = 0L,
            supportsRangeResume = false,
            status = DownloadTaskStatus.QUEUED.name,
            createdAtMs = now,
            updatedAtMs = now
        )
        requestHeadersById[id] = item.headers
        if (!item.audioCompanionUrl.isNullOrBlank()) {
            companionAudioById[id] = item.audioCompanionUrl to (item.audioCompanionMime ?: "audio/mp4")
        }
        dao.upsertDownload(entity)
        startJob(id)
        return id
    }

    fun pause(id: String) {
        scope.launch {
            activeJobs.remove(id)?.cancel()
            val current = dao.getDownload(id) ?: return@launch
            if (current.status == DownloadTaskStatus.DOWNLOADING.name || current.status == DownloadTaskStatus.QUEUED.name) {
                dao.upsertDownload(
                    current.copy(
                        status = DownloadTaskStatus.PAUSED.name,
                        speedBytesPerSec = 0L,
                        etaSeconds = -1L,
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
            }
            maybeStopForegroundService()
        }
    }

    fun resume(id: String) {
        scope.launch {
            val current = dao.getDownload(id) ?: return@launch
            if (current.status == DownloadTaskStatus.COMPLETED.name) return@launch
            dao.upsertDownload(
                current.copy(
                    status = DownloadTaskStatus.QUEUED.name,
                    errorMessage = null,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            startJob(id)
        }
    }

    fun cancel(id: String) {
        scope.launch {
            activeJobs.remove(id)?.cancel()
            tempFileFor(id).delete()
            val current = dao.getDownload(id) ?: return@launch
            dao.upsertDownload(
                current.copy(
                    status = DownloadTaskStatus.CANCELLED.name,
                    speedBytesPerSec = 0L,
                    etaSeconds = -1L,
                    errorMessage = null,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            maybeStopForegroundService()
        }
    }

    fun delete(id: String) {
        scope.launch {
            activeJobs.remove(id)?.cancel()
            tempFileFor(id).delete()
            requestHeadersById.remove(id)
            companionAudioById.remove(id)
            dao.deleteDownload(id)
            maybeStopForegroundService()
        }
    }

    fun clearFinished() {
        scope.launch {
            dao.clearFinishedDownloads()
        }
    }

    private fun startJob(id: String) {
        if (activeJobs.containsKey(id)) return
        ensureForegroundService()
        val job = scope.launch {
            try {
                executeDownload(id)
            } catch (_: CancellationException) {
                // Paused or cancelled cleanly
            } catch (err: Throwable) {
                Log.w(TAG, "Download $id failed: ${err.javaClass.simpleName}: ${err.message}")
                val existing = dao.getDownload(id)
                if (existing != null && existing.status != DownloadTaskStatus.CANCELLED.name && existing.status != DownloadTaskStatus.PAUSED.name) {
                    dao.upsertDownload(
                        existing.copy(
                            status = DownloadTaskStatus.FAILED.name,
                            speedBytesPerSec = 0L,
                            etaSeconds = -1L,
                            errorMessage = err.message ?: "Download failed. Please retry.",
                            updatedAtMs = System.currentTimeMillis()
                        )
                    )
                }
            } finally {
                activeJobs.remove(id)
                maybeStopForegroundService()
            }
        }
        activeJobs[id] = job
    }

    internal sealed class StreamAttempt {
        data class Downloaded(
            val downloadedBytes: Long,
            val totalBytes: Long,
            val resolvedMime: String,
            val kind: MediaKind,
            val usedHeaders: Map<String, String>
        ) : StreamAttempt()

        data class Failed(val httpCode: Int, val message: String) : StreamAttempt()
    }

    private suspend fun executeDownload(id: String) {
        var entity = dao.getDownload(id) ?: return
        val tempFile = tempFileFor(id)
        tempFile.parentFile?.mkdirs()

        val initialUrl = entity.sourceUrl
        if (!resolver.isSafePublicTarget(initialUrl)) {
            throw IllegalArgumentException("Blocked unsafe download URL.")
        }

        val baseHeaders = requestHeadersById[id].orEmpty()
        var currentEntity = entity
        var usedHeaders = baseHeaders
        var attempt = attemptStreamWithFallbacks(
            urlToFetch = initialUrl,
            baseHeaders = baseHeaders,
            entity = currentEntity,
            tempFile = tempFile,
            allowResume = tempFile.exists() && tempFile.length() > 0L
        )

        // If HTTP 403/401/410 or truncated/incomplete stream (e.g., YouTube throttling or expired signed URL),
        // automatically re-resolve originalPageUrl and try fresh verified candidates (including lower-res/progressive MP4)!
        if (attempt is StreamAttempt.Failed &&
            attempt.httpCode in setOf(401, 403, 410, HTTP_INCOMPLETE) &&
            currentEntity.originalPageUrl.isNotBlank() &&
            resolver.isSafePublicTarget(currentEntity.originalPageUrl) &&
            (currentEntity.originalPageUrl != initialUrl ||
                MediaUrlResolver.isYouTubeMediaHost(currentEntity.originalPageUrl))
        ) {
            val reResolved = runCatching { resolver.resolve(currentEntity.originalPageUrl, bypassCache = true) }.getOrNull()
            if (reResolved is ResolveResult.Success && reResolved.items.isNotEmpty()) {
                val targetKind = when {
                    currentEntity.saveLocation == "PICTURES" || currentEntity.mimeType.startsWith("image/") -> MediaKind.PHOTO
                    currentEntity.isAudioOnly || currentEntity.mimeType.startsWith("audio/") -> MediaKind.AUDIO
                    else -> MediaKind.VIDEO
                }
                val desiredScore = parseQualityScore(currentEntity.qualityLabel)
                val candidates = reResolved.items
                    .filter { it.kind == targetKind }
                    .ifEmpty { reResolved.items.filter { it.kind == MediaKind.VIDEO }.ifEmpty { reResolved.items } }
                    .sortedWith(
                        compareBy<DownloadableMedia> {
                            when {
                                it.kind == MediaKind.VIDEO && desiredScore > 0 && parseQualityScore(it.qualityLabel) == desiredScore -> 0
                                it.kind == MediaKind.VIDEO && it.audioCompanionUrl == null && !it.qualityLabel.contains("No Audio") -> 1
                                it.kind == MediaKind.VIDEO && it.audioCompanionUrl != null -> 2
                                it.kind == MediaKind.VIDEO -> 3
                                else -> 4
                            }
                        }.thenByDescending { parseQualityScore(it.qualityLabel) }
                    )
                    .distinctBy { it.mediaUrl }
                    .take(4)

                for (cand in candidates) {
                    if (!resolver.isSafePublicTarget(cand.mediaUrl)) continue
                    tempFile.delete()
                    requestHeadersById[id] = cand.headers
                    if (!cand.audioCompanionUrl.isNullOrBlank()) {
                        companionAudioById[id] = cand.audioCompanionUrl to (cand.audioCompanionMime ?: "audio/mp4")
                    } else {
                        companionAudioById.remove(id)
                    }
                    currentEntity = currentEntity.copy(
                        sourceUrl = cand.mediaUrl,
                        mimeType = cand.mimeType,
                        formatLabel = cand.formatLabel,
                        qualityLabel = cand.qualityLabel,
                        totalBytes = cand.sizeBytesEstimate.coerceAtLeast(0L),
                        downloadedBytes = 0L,
                        errorMessage = null,
                        updatedAtMs = System.currentTimeMillis()
                    )
                    dao.upsertDownload(currentEntity)
                    usedHeaders = cand.headers
                    attempt = attemptStreamWithFallbacks(
                        urlToFetch = cand.mediaUrl,
                        baseHeaders = cand.headers,
                        entity = currentEntity,
                        tempFile = tempFile,
                        allowResume = false
                    )
                    if (attempt is StreamAttempt.Downloaded) break
                }
            }
        }

        if (attempt is StreamAttempt.Failed) {
            val isYouTube = currentEntity.platform.equals(SocialPlatform.YOUTUBE.name, ignoreCase = true) ||
                MediaUrlResolver.isYouTubeMediaHost(currentEntity.sourceUrl) ||
                MediaUrlResolver.isYouTubeMediaHost(currentEntity.originalPageUrl)
            if (attempt.httpCode == 403 && isYouTube) {
                throw IllegalStateException("YouTube blocked direct download (HTTP 403). Open in Smart Browser to play and save this video.")
            }
            if (attempt.httpCode == HTTP_INCOMPLETE) {
                throw IllegalStateException(attempt.message.ifBlank { "Download stopped before finishing. Tap Retry to resume." })
            }
            throw IllegalStateException(attempt.message)
        }

        val success = attempt as StreamAttempt.Downloaded
        if (tempFile.length() <= 0L) {
            throw IllegalStateException("Downloaded file is empty.")
        }

        var fileToPersist = tempFile
        var audioTmp: File? = null
        var muxedTmp: File? = null
        val companionAudio = companionAudioById[id]
        if (companionAudio != null && success.kind == MediaKind.VIDEO && success.resolvedMime.startsWith("video/mp4")) {
            audioTmp = File(context.cacheDir, "waqas_downloads_tmp/${id}_audio.part")
            muxedTmp = File(context.cacheDir, "waqas_downloads_tmp/${id}_muxed.mp4")
            val audioDownloaded = downloadSidecarAudio(companionAudio.first, usedHeaders, audioTmp)
            if (audioDownloaded && muxVideoAndAudio(tempFile, audioTmp, muxedTmp) && muxedTmp.length() > 0L) {
                fileToPersist = muxedTmp
            }
        }

        val (savedUri, savedPath) = persistToMediaStore(fileToPersist, currentEntity.fileName, success.resolvedMime, success.kind)
        val finalSize = fileToPersist.length().coerceAtLeast(success.downloadedBytes)
        tempFile.delete()
        audioTmp?.delete()
        muxedTmp?.delete()
        requestHeadersById.remove(id)
        companionAudioById.remove(id)

        val done = currentEntity.copy(
            downloadedBytes = finalSize,
            totalBytes = finalSize,
            mimeType = success.resolvedMime,
            status = DownloadTaskStatus.COMPLETED.name,
            speedBytesPerSec = 0L,
            etaSeconds = 0L,
            savedUriString = savedUri,
            savedAbsolutePath = savedPath,
            errorMessage = null,
            updatedAtMs = System.currentTimeMillis()
        )
        dao.upsertDownload(done)
        _completedEvents.tryEmit(
            DownloadCompletedEvent(
                id = id,
                fileName = currentEntity.fileName,
                kind = success.kind,
                savedUriString = savedUri
            )
        )
    }

    private suspend fun attemptStreamWithFallbacks(
        urlToFetch: String,
        baseHeaders: Map<String, String>,
        entity: DownloadEntity,
        tempFile: File,
        allowResume: Boolean
    ): StreamAttempt {
        val isYouTubeHost = MediaUrlResolver.isYouTubeMediaHost(urlToFetch)
        val headerVariants = if (isYouTubeHost) {
            buildYouTubeHeaderVariants(baseHeaders)
        } else {
            listOf(baseHeaders)
        }

        var lastFailed = StreamAttempt.Failed(0, "Download failed. Please retry.")
        var resumeFromExisting = allowResume && tempFile.exists() && tempFile.length() > 0L

        for (headers in headerVariants) {
            var stalledRetries = 0
            var beforeAttemptBytes = if (resumeFromExisting && tempFile.exists()) tempFile.length() else 0L

            while (stalledRetries < MAX_RESUME_RETRIES) {
                coroutineContext.ensureActive()
                val res = attemptDirectDownload(urlToFetch, headers, entity, tempFile, resumeFromExisting)
                if (res is StreamAttempt.Downloaded) return res
                lastFailed = res as StreamAttempt.Failed

                // Handle HTTP 416 Range Not Satisfiable by clearing stale partial file and restarting cleanly from byte 0
                if (lastFailed.httpCode == 416 && resumeFromExisting) {
                    tempFile.delete()
                    resumeFromExisting = false
                    beforeAttemptBytes = 0L
                    continue
                }

                // If the stream made progress before dropping/truncating (e.g., YouTube cut connection at 16 MB),
                // keep the partial file and auto-resume from the exact byte offset!
                if (lastFailed.httpCode == HTTP_INCOMPLETE && tempFile.exists() && tempFile.length() > 0L) {
                    resumeFromExisting = true
                    val nowBytes = tempFile.length()
                    if (nowBytes > beforeAttemptBytes) {
                        beforeAttemptBytes = nowBytes
                        stalledRetries = 0
                    } else {
                        stalledRetries++
                    }
                    delay(400L * (stalledRetries + 1))
                    continue
                }

                break
            }

            // If a direct attempt hit 403/401/400/incomplete after saving partial bytes on YouTube,
            // keep the partial file only when resuming chunked below; otherwise iterate next header variant.
            if (lastFailed.httpCode !in setOf(400, 401, 403, HTTP_INCOMPLETE)) {
                break
            }
            if (tempFile.exists() && tempFile.length() > 0L && lastFailed.httpCode == HTTP_INCOMPLETE) {
                resumeFromExisting = true
            }
        }

        // For YouTube googlevideo.com streams returning 403 or stopping partway through (e.g. 16 MB cap),
        // use resilient 2 MB chunked &range= (and HTTP Range header fallback) download continuing from partial bytes if present.
        if (isYouTubeHost && lastFailed.httpCode in setOf(403, HTTP_INCOMPLETE)) {
            val chunkHeaderCandidates = buildYouTubeHeaderVariants(baseHeaders)
                .take(4)
                .distinct()
            val canContinueFromPartial = tempFile.exists() && tempFile.length() > 0L
            for (useQueryParam in listOf(true, false)) {
                for (chHeaders in chunkHeaderCandidates) {
                    coroutineContext.ensureActive()
                    val startOffset = if (canContinueFromPartial && tempFile.exists() && tempFile.length() > 0L) {
                        tempFile.length()
                    } else {
                        0L
                    }
                    val chunked = attemptYouTubeChunkedDownload(
                        baseUrl = urlToFetch,
                        headers = chHeaders,
                        initialEntity = entity,
                        destFile = tempFile,
                        initialOffset = startOffset,
                        useRangeQueryParam = useQueryParam
                    )
                    if (chunked is StreamAttempt.Downloaded) return chunked
                    lastFailed = chunked as StreamAttempt.Failed
                    // If server rejected the first chunk with 403 on an empty file, try next variant quickly.
                    if (lastFailed.httpCode !in setOf(400, 401, 403, HTTP_INCOMPLETE)) {
                        return lastFailed
                    }
                }
            }
        }

        return lastFailed
    }

    private suspend fun attemptDirectDownload(
        urlToFetch: String,
        headers: Map<String, String>,
        initialEntity: DownloadEntity,
        tempFile: File,
        tryResume: Boolean
    ): StreamAttempt {
        val existingBytes = if (tryResume && tempFile.exists()) tempFile.length() else 0L
        var entity = initialEntity
        val urlClen = parseContentLengthFromUrl(urlToFetch)
        val conn = openConnectionFollowingRedirects(urlToFetch, headers, existingBytes)
        try {
            val code = conn.responseCode
            val contentType = conn.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            if (code !in 200..299) {
                return StreamAttempt.Failed(code, "Server returned HTTP $code")
            }
            // Prevent saving an HTML error/login page as a fake video or photo
            if (contentType == "text/html" || contentType == "application/xhtml+xml") {
                return StreamAttempt.Failed(
                    200,
                    "Link returned a web page instead of a media file. Open in Smart Browser to play and capture it."
                )
            }

            val isPartial = code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L
            val contentRangeTotal = parseTotalFromContentRange(conn.getHeaderField("Content-Range"))
            val acceptRanges = conn.getHeaderField("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true || isPartial
            val serverLen = conn.contentLengthLong
            val totalBytes = resolveExpectedTotalBytes(
                contentRangeTotal = contentRangeTotal,
                contentLength = if (isPartial && serverLen > 0L) existingBytes + serverLen else serverLen,
                urlClen = urlClen,
                entityTotal = entity.totalBytes
            )
            val startOffset = if (isPartial) existingBytes else 0L
            val resolvedMime = when {
                contentType.startsWith("video/") || contentType.startsWith("image/") || contentType.startsWith("audio/") -> contentType
                else -> entity.mimeType
            }

            val kind = when {
                resolvedMime.startsWith("image/") || entity.saveLocation == "PICTURES" -> MediaKind.PHOTO
                resolvedMime.startsWith("audio/") || entity.isAudioOnly -> MediaKind.AUDIO
                else -> MediaKind.VIDEO
            }

            entity = entity.copy(
                mimeType = resolvedMime,
                totalBytes = totalBytes.coerceAtLeast(0L),
                downloadedBytes = startOffset,
                supportsRangeResume = acceptRanges,
                status = DownloadTaskStatus.DOWNLOADING.name,
                errorMessage = null,
                updatedAtMs = System.currentTimeMillis()
            )
            dao.upsertDownload(entity)

            var downloaded = startOffset
            val buffer = ByteArray(32 * 1024)
            var lastTickMs = System.currentTimeMillis()
            var bytesSinceTick = 0L
            var streamError: Throwable? = null

            try {
                conn.inputStream.use { input ->
                    FileOutputStream(tempFile, isPartial).use { output ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            bytesSinceTick += read

                            val now = System.currentTimeMillis()
                            val elapsed = now - lastTickMs
                            if (elapsed >= 300L) {
                                val speed = if (elapsed > 0L) (bytesSinceTick * 1000L) / elapsed else 0L
                                val eta = if (speed > 0L && totalBytes > downloaded) {
                                    (totalBytes - downloaded) / speed
                                } else -1L
                                entity = entity.copy(
                                    downloadedBytes = downloaded,
                                    totalBytes = maxOf(totalBytes, downloaded),
                                    speedBytesPerSec = speed,
                                    etaSeconds = eta,
                                    updatedAtMs = now
                                )
                                dao.upsertDownload(entity)
                                lastTickMs = now
                                bytesSinceTick = 0L
                            }
                        }
                        output.fd.sync()
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                streamError = err
                Log.w(TAG, "Direct stream interrupted at $downloaded/$totalBytes bytes: ${err.javaClass.simpleName}: ${err.message}")
            }

            if (streamError != null) {
                return StreamAttempt.Failed(
                    HTTP_INCOMPLETE,
                    "Connection interrupted at ${formatByteSize(downloaded)}${if (totalBytes > 0L) " of ${formatByteSize(totalBytes)}" else ""}. Tap Retry to resume."
                )
            }

            // NEVER mark a partial/truncated download as COMPLETED when totalBytes is known!
            if (totalBytes > 0L && !isDownloadComplete(downloaded, totalBytes)) {
                Log.w(TAG, "Direct download stopped early at $downloaded / $totalBytes bytes.")
                return StreamAttempt.Failed(
                    HTTP_INCOMPLETE,
                    "Download stopped at ${formatByteSize(downloaded)} of ${formatByteSize(totalBytes)}. Tap Retry to resume."
                )
            }

            // If server responded 206 with unknown totalBytes, we still don't know if more bytes remain.
            if (code == HttpURLConnection.HTTP_PARTIAL && totalBytes <= 0L && serverLen > 0L) {
                return StreamAttempt.Failed(
                    HTTP_INCOMPLETE,
                    "Server sent only a partial video segment (${formatByteSize(downloaded)}). Tap Retry to resume."
                )
            }

            return if (tempFile.length() > 0L) {
                StreamAttempt.Downloaded(
                    downloadedBytes = downloaded,
                    totalBytes = maxOf(totalBytes, downloaded),
                    resolvedMime = resolvedMime,
                    kind = kind,
                    usedHeaders = headers
                )
            } else {
                StreamAttempt.Failed(0, "Downloaded file is empty.")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            return if (tempFile.exists() && tempFile.length() > 0L) {
                StreamAttempt.Failed(
                    HTTP_INCOMPLETE,
                    "Network error after ${formatByteSize(tempFile.length())}: ${err.message ?: "connection dropped"}"
                )
            } else {
                StreamAttempt.Failed(0, err.message ?: "Network error during download.")
            }
        } finally {
            conn.disconnect()
        }
    }

    internal suspend fun attemptYouTubeChunkedDownload(
        baseUrl: String,
        headers: Map<String, String>,
        initialEntity: DownloadEntity,
        destFile: File,
        initialOffset: Long = 0L,
        useRangeQueryParam: Boolean = true,
        chunkSizeBytes: Long = YOUTUBE_CHUNK_SIZE_BYTES
    ): StreamAttempt {
        val urlClen = parseContentLengthFromUrl(baseUrl)
        var total = resolveExpectedTotalBytes(
            contentRangeTotal = -1L,
            contentLength = -1L,
            urlClen = urlClen,
            entityTotal = initialEntity.totalBytes
        )
        var offset = initialOffset.coerceAtLeast(0L)
        if (total > 0L && offset > total) {
            // Stale larger file; restart cleanly
            destFile.delete()
            offset = 0L
        }
        var resolvedMime = initialEntity.mimeType
        var entity = initialEntity
        var lastTickMs = System.currentTimeMillis()
        var bytesSinceTick = 0L
        val buffer = ByteArray(32 * 1024)
        var consecutiveChunkFailures = 0
        var finishedCleanly = false
        var lastHttpCode = 403
        var lastErrorMsg = "Server returned HTTP 403"

        val kind = when {
            resolvedMime.startsWith("image/") || entity.saveLocation == "PICTURES" -> MediaKind.PHOTO
            resolvedMime.startsWith("audio/") || entity.isAudioOnly -> MediaKind.AUDIO
            else -> MediaKind.VIDEO
        }

        val append = offset > 0L && destFile.exists() && destFile.length() == offset
        if (!append) {
            offset = 0L
        }

        FileOutputStream(destFile, append).use { output ->
            while (true) {
                coroutineContext.ensureActive()
                if (total > 0L && offset >= total) {
                    finishedCleanly = true
                    break
                }
                val endInclusive = if (total > 0L) {
                    minOf(offset + chunkSizeBytes - 1L, total - 1L)
                } else {
                    offset + chunkSizeBytes - 1L
                }
                if (endInclusive < offset) {
                    finishedCleanly = total > 0L && offset >= total
                    break
                }

                val expectedChunkLen = endInclusive - offset + 1L
                val chunkUrl = if (useRangeQueryParam) {
                    MediaUrlResolver.appendRangeQueryParam(baseUrl, offset, endInclusive)
                } else {
                    baseUrl
                }
                val rangeHeader = if (useRangeQueryParam) null else "bytes=$offset-$endInclusive"
                var conn: HttpURLConnection? = null
                var chunkBytes = 0L
                var chunkSucceeded = false

                try {
                    conn = openConnectionFollowingRedirects(chunkUrl, headers, 0L, rangeHeader)
                    val code = conn.responseCode
                    lastHttpCode = code

                    if (code == 416) {
                        // Range Not Satisfiable: only complete if we already received bytes and total is unknown or reached.
                        if (offset > 0L && (total <= 0L || offset >= total)) {
                            finishedCleanly = true
                            break
                        }
                        lastErrorMsg = "Server returned HTTP 416 at byte $offset"
                        break
                    }

                    if (code !in 200..299) {
                        lastErrorMsg = "Server returned HTTP $code"
                        consecutiveChunkFailures++
                        if (consecutiveChunkFailures >= MAX_CHUNK_RETRIES) {
                            break
                        }
                        delay(CHUNK_RETRY_BASE_MS * consecutiveChunkFailures)
                        continue
                    }

                    val ct = conn.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                    if (ct == "text/html" || ct == "application/xhtml+xml") {
                        return StreamAttempt.Failed(200, "Link returned a web page instead of a media file.")
                    }
                    if (offset == 0L && (ct.startsWith("video/") || ct.startsWith("audio/"))) {
                        resolvedMime = ct
                    }
                    val crTotal = parseTotalFromContentRange(conn.getHeaderField("Content-Range"))
                    if (crTotal > 0L && (total <= 0L || crTotal > total)) {
                        total = crTotal
                    }
                    val chunkLenHeader = conn.contentLengthLong

                    conn.inputStream.use { input ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            chunkBytes += read
                            offset += read
                            bytesSinceTick += read
                            val now = System.currentTimeMillis()
                            val elapsed = now - lastTickMs
                            if (elapsed >= 300L) {
                                val speed = if (elapsed > 0L) (bytesSinceTick * 1000L) / elapsed else 0L
                                val eta = if (speed > 0L && total > offset) (total - offset) / speed else -1L
                                entity = entity.copy(
                                    downloadedBytes = offset,
                                    totalBytes = maxOf(total, offset),
                                    mimeType = resolvedMime,
                                    speedBytesPerSec = speed,
                                    etaSeconds = eta,
                                    status = DownloadTaskStatus.DOWNLOADING.name,
                                    updatedAtMs = now
                                )
                                dao.upsertDownload(entity)
                                lastTickMs = now
                                bytesSinceTick = 0L
                            }
                        }
                    }

                    // Did we make progress on this chunk?
                    if (chunkBytes > 0L) {
                        consecutiveChunkFailures = 0
                        chunkSucceeded = true
                    }

                    if (total > 0L && offset >= total) {
                        finishedCleanly = true
                        break
                    }

                    // If total is still unknown and server cleanly sent less than a full chunk (tail of file), stop cleanly.
                    if (total <= 0L && chunkBytes in 1 until expectedChunkLen &&
                        (chunkLenHeader <= 0L || chunkBytes == chunkLenHeader) &&
                        code == HttpURLConnection.HTTP_PARTIAL &&
                        conn.getHeaderField("Content-Range") == null
                    ) {
                        finishedCleanly = true
                        break
                    }

                    // If total is unknown and server sent a short 200 OK matching Content-Length, we reached EOF.
                    if (total <= 0L && chunkBytes > 0L && chunkBytes < expectedChunkLen &&
                        chunkLenHeader == chunkBytes && code == HttpURLConnection.HTTP_OK
                    ) {
                        finishedCleanly = true
                        break
                    }

                    if (!chunkSucceeded) {
                        consecutiveChunkFailures++
                        if (consecutiveChunkFailures >= MAX_CHUNK_RETRIES) {
                            lastErrorMsg = "Download stalled at ${formatByteSize(offset)}"
                            break
                        }
                        delay(CHUNK_RETRY_BASE_MS * consecutiveChunkFailures)
                    }
                    // Otherwise, if chunkBytes < expectedChunkLen while total > offset, simply loop and request the remaining bytes starting at the new `offset`!
                } catch (ce: CancellationException) {
                    output.fd.sync()
                    throw ce
                } catch (err: Throwable) {
                    Log.w(TAG, "Chunk failed at offset=$offset/$total: ${err.javaClass.simpleName}: ${err.message}")
                    if (chunkBytes > 0L) {
                        consecutiveChunkFailures = 0
                    } else {
                        consecutiveChunkFailures++
                    }
                    lastErrorMsg = err.message ?: "Connection interrupted"
                    if (consecutiveChunkFailures >= MAX_CHUNK_RETRIES) {
                        break
                    }
                    delay(CHUNK_RETRY_BASE_MS * consecutiveChunkFailures)
                } finally {
                    conn?.disconnect()
                }
            }
            output.fd.sync()
        }

        // Strict completeness check: NEVER report a truncated YouTube file (like 16.0 MB of a 80 MB video) as COMPLETED!
        val complete = finishedCleanly && destFile.length() > 0L && isDownloadComplete(offset, total)
        return if (complete) {
            StreamAttempt.Downloaded(
                downloadedBytes = offset,
                totalBytes = maxOf(total, offset),
                resolvedMime = resolvedMime,
                kind = kind,
                usedHeaders = headers
            )
        } else if (offset > 0L) {
            StreamAttempt.Failed(
                HTTP_INCOMPLETE,
                "Download stopped at ${formatByteSize(offset)}${if (total > 0L) " of ${formatByteSize(total)}" else ""} ($lastErrorMsg). Tap Retry to resume."
            )
        } else {
            StreamAttempt.Failed(lastHttpCode, lastErrorMsg)
        }
    }

    private fun openConnectionFollowingRedirects(
        startUrl: String,
        headers: Map<String, String>,
        rangeOffset: Long,
        explicitRangeHeader: String? = null
    ): HttpURLConnection {
        var current = startUrl
        val startHost = runCatching { URL(startUrl).host.lowercase() }.getOrDefault("")
        repeat(6) {
            if (!resolver.isSafePublicTarget(current)) {
                throw IllegalArgumentException("Blocked unsafe redirect target.")
            }
            val currentHost = runCatching { URL(current).host.lowercase() }.getOrDefault("")
            val sameDomain = currentHost == startHost ||
                currentHost.endsWith(".$startHost") ||
                startHost.endsWith(".$currentHost")
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.requestMethod = "GET"
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", headers["User-Agent"] ?: MediaUrlResolver.DESKTOP_UA)
            conn.setRequestProperty("Accept", "*/*")
            conn.setRequestProperty("Accept-Encoding", "identity")
            headers.forEach { (k, v) ->
                if (k.equals("User-Agent", ignoreCase = true) ||
                    k.equals("Range", ignoreCase = true) ||
                    k.equals("Accept-Encoding", ignoreCase = true)
                ) return@forEach
                if (k.equals("Cookie", ignoreCase = true) && !sameDomain) return@forEach
                conn.setRequestProperty(k, v)
            }
            when {
                !explicitRangeHeader.isNullOrBlank() -> conn.setRequestProperty("Range", explicitRangeHeader)
                rangeOffset > 0L -> conn.setRequestProperty("Range", "bytes=$rangeOffset-")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Broken redirect response.")
                current = URL(URL(current), loc).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects.")
    }

    private fun downloadSidecarAudio(
        audioUrl: String,
        headers: Map<String, String>,
        destFile: File
    ): Boolean {
        if (!resolver.isSafePublicTarget(audioUrl)) return false
        val isYouTube = MediaUrlResolver.isYouTubeMediaHost(audioUrl)
        val expectedTotal = parseContentLengthFromUrl(audioUrl)
        val candidates = if (isYouTube) buildYouTubeHeaderVariants(headers) else listOf(headers)
        for (h in candidates) {
            val ok = runCatching {
                val conn = openConnectionFollowingRedirects(audioUrl, h, 0L)
                try {
                    if (conn.responseCode !in 200..299) return@runCatching false
                    val ct = conn.contentType?.lowercase().orEmpty()
                    if (ct.startsWith("text/html")) return@runCatching false
                    val total = resolveExpectedTotalBytes(
                        contentRangeTotal = parseTotalFromContentRange(conn.getHeaderField("Content-Range")),
                        contentLength = conn.contentLengthLong,
                        urlClen = expectedTotal,
                        entityTotal = -1L
                    )
                    conn.inputStream.use { input ->
                        FileOutputStream(destFile, false).use { out ->
                            input.copyTo(out, 32 * 1024)
                            out.fd.sync()
                        }
                    }
                    destFile.length() > 0L && isDownloadComplete(destFile.length(), total)
                } finally {
                    conn.disconnect()
                }
            }.getOrDefault(false)
            if (ok) return true
        }
        if (isYouTube) {
            // Resilient 2 MB chunked audio fallback with NO 16 MB hard cap!
            for (h in candidates.take(3)) {
                val chunkedOk = runCatching {
                    var offset = 0L
                    var total = expectedTotal
                    val chunkSize = YOUTUBE_CHUNK_SIZE_BYTES
                    var failures = 0
                    val buf = ByteArray(32 * 1024)
                    val completedLoop = FileOutputStream(destFile, false).use { out ->
                        while (true) {
                            if (total > 0L && offset >= total) return@use true
                            val end = if (total > 0L) minOf(offset + chunkSize - 1L, total - 1L) else offset + chunkSize - 1L
                            val chunkUrl = MediaUrlResolver.appendRangeQueryParam(audioUrl, offset, end)
                            val conn = openConnectionFollowingRedirects(chunkUrl, h, 0L)
                            try {
                                val code = conn.responseCode
                                if (code == 416 && offset > 0L && (total <= 0L || offset >= total)) return@use true
                                if (code !in 200..299) {
                                    failures++
                                    if (failures >= MAX_CHUNK_RETRIES) return@use false
                                    Thread.sleep(CHUNK_RETRY_BASE_MS * failures)
                                    continue
                                }
                                val crTotal = parseTotalFromContentRange(conn.getHeaderField("Content-Range"))
                                if (crTotal > 0L && crTotal > total) total = crTotal
                                var chunkBytes = 0L
                                conn.inputStream.use { input ->
                                    while (true) {
                                        val r = input.read(buf)
                                        if (r <= 0) break
                                        out.write(buf, 0, r)
                                        chunkBytes += r
                                        offset += r
                                    }
                                }
                                if (chunkBytes > 0L) {
                                    failures = 0
                                } else {
                                    failures++
                                    if (failures >= MAX_CHUNK_RETRIES) return@use false
                                }
                                if (total > 0L && offset >= total) return@use true
                                if (total <= 0L && chunkBytes in 1 until (end - (offset - chunkBytes) + 1L)) {
                                    return@use true
                                }
                            } finally {
                                conn.disconnect()
                            }
                        }
                        @Suppress("UNREACHABLE_CODE")
                        false
                    }
                    completedLoop && destFile.length() > 0L && isDownloadComplete(destFile.length(), total)
                }.getOrDefault(false)
                if (chunkedOk) return true
            }
        }
        return false
    }

    private fun muxVideoAndAudio(videoFile: File, audioFile: File, outputFile: File): Boolean {
        var videoExtractor: MediaExtractor? = null
        var audioExtractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        return try {
            videoExtractor = MediaExtractor().apply { setDataSource(videoFile.absolutePath) }
            audioExtractor = MediaExtractor().apply { setDataSource(audioFile.absolutePath) }

            val videoTrackIdx = (0 until videoExtractor.trackCount).firstOrNull { idx ->
                videoExtractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: return false
            val audioTrackIdx = (0 until audioExtractor.trackCount).firstOrNull { idx ->
                audioExtractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return false

            videoExtractor.selectTrack(videoTrackIdx)
            audioExtractor.selectTrack(audioTrackIdx)

            val videoFormat = videoExtractor.getTrackFormat(videoTrackIdx)
            val audioFormat = audioExtractor.getTrackFormat(audioTrackIdx)

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outVideoTrack = muxer.addTrack(videoFormat)
            val outAudioTrack = muxer.addTrack(audioFormat)
            muxer.start()

            val buffer = ByteBuffer.allocate(1024 * 1024)
            val info = MediaCodec.BufferInfo()

            while (true) {
                buffer.clear()
                val sampleSize = videoExtractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                info.offset = 0
                info.size = sampleSize
                info.presentationTimeUs = videoExtractor.sampleTime.coerceAtLeast(0L)
                info.flags = if ((videoExtractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else 0
                muxer.writeSampleData(outVideoTrack, buffer, info)
                videoExtractor.advance()
            }

            while (true) {
                buffer.clear()
                val sampleSize = audioExtractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                info.offset = 0
                info.size = sampleSize
                info.presentationTimeUs = audioExtractor.sampleTime.coerceAtLeast(0L)
                info.flags = if ((audioExtractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else 0
                muxer.writeSampleData(outAudioTrack, buffer, info)
                audioExtractor.advance()
            }

            muxer.stop()
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Muxing video+audio failed: ${t.javaClass.simpleName}: ${t.message}")
            runCatching { outputFile.delete() }
            false
        } finally {
            runCatching { videoExtractor?.release() }
            runCatching { audioExtractor?.release() }
            runCatching { muxer?.release() }
        }
    }

    private fun persistToMediaStore(
        source: File,
        fileName: String,
        mimeType: String,
        kind: MediaKind
    ): Pair<String, String> {
        val folder = "WAQAS DOWNLOADS"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val (collection, relativeDir) = when (kind) {
                MediaKind.PHOTO -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_PICTURES}/$folder"
                MediaKind.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_MUSIC}/$folder"
                MediaKind.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_MOVIES}/$folder"
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(collection, values)
                ?: throw IllegalStateException("Could not create MediaStore entry.")
            context.contentResolver.openOutputStream(uri)?.use { out ->
                FileInputStream(source).use { input -> input.copyTo(out, 32 * 1024) }
            } ?: throw IllegalStateException("Could not open MediaStore output stream.")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            return uri.toString() to "$relativeDir/$fileName"
        }

        // Fallback for Android 7–9
        val baseDir = when (kind) {
            MediaKind.PHOTO -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
            MediaKind.AUDIO -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
            MediaKind.VIDEO -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
        }
        val targetDir = File(baseDir, folder).apply { mkdirs() }
        var dest = File(targetDir, fileName)
        if (dest.exists()) {
            val stem = fileName.substringBeforeLast('.')
            val ext = fileName.substringAfterLast('.', "")
            dest = File(targetDir, "${stem}_${System.currentTimeMillis()}.$ext")
        }
        FileInputStream(source).use { input ->
            FileOutputStream(dest).use { out -> input.copyTo(out, 32 * 1024) }
        }
        runCatching {
            MediaScannerConnection.scanFile(context, arrayOf(dest.absolutePath), arrayOf(mimeType), null)
        }
        return Uri.fromFile(dest).toString() to dest.absolutePath
    }

    private fun tempFileFor(id: String): File {
        val dir = File(context.cacheDir, "waqas_downloads_tmp")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "$id.part")
    }

    private fun ensureForegroundService() {
        runCatching {
            val intent = Intent(context, DownloadForegroundService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }
    }

    private fun maybeStopForegroundService() {
        if (activeJobs.isEmpty()) {
            runCatching {
                context.stopService(Intent(context, DownloadForegroundService::class.java))
            }
        }
    }

    companion object {
        private const val TAG = "MediaDownloadEngine"
        internal const val HTTP_INCOMPLETE = -2
        internal const val YOUTUBE_CHUNK_SIZE_BYTES = 2L * 1024L * 1024L
        private const val MAX_RESUME_RETRIES = 4
        private const val MAX_CHUNK_RETRIES = 4
        private const val CHUNK_RETRY_BASE_MS = 500L
        private const val ANDROID_VR_UA =
            "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"

        internal fun parseQualityScore(label: String): Int =
            Regex("""(\d{3,4})p""").find(label)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0

        internal fun parseContentLengthFromUrl(rawUrl: String): Long =
            Regex("""[?&]clen=(\d+)""", RegexOption.IGNORE_CASE)
                .find(rawUrl)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: -1L

        internal fun parseTotalFromContentRange(header: String?): Long {
            if (header.isNullOrBlank()) return -1L
            val totalPart = header.substringAfterLast('/', "").trim()
            return if (totalPart == "*") -1L else totalPart.toLongOrNull()?.takeIf { it > 0L } ?: -1L
        }

        internal fun resolveExpectedTotalBytes(
            contentRangeTotal: Long,
            contentLength: Long,
            urlClen: Long,
            entityTotal: Long
        ): Long = when {
            contentRangeTotal > 0L -> contentRangeTotal
            contentLength > 0L -> contentLength
            urlClen > 0L -> urlClen
            entityTotal > 0L -> entityTotal
            else -> -1L
        }

        internal fun isDownloadComplete(downloadedBytes: Long, expectedTotalBytes: Long): Boolean {
            if (downloadedBytes <= 0L) return false
            if (expectedTotalBytes <= 0L) return true
            return downloadedBytes >= expectedTotalBytes
        }

        internal fun buildYouTubeHeaderVariants(baseHeaders: Map<String, String>): List<Map<String, String>> {
            val baseUa = baseHeaders["User-Agent"].takeIf { !it.isNullOrBlank() } ?: ANDROID_VR_UA
            val stripped = baseHeaders.filterKeys {
                !it.equals("Referer", ignoreCase = true) && !it.equals("Origin", ignoreCase = true)
            }
            val withYtOrigin = stripped.toMutableMap().apply {
                put("User-Agent", baseUa)
                put("Referer", "https://www.youtube.com/")
                put("Origin", "https://www.youtube.com")
            }
            val vrProfile = mapOf("User-Agent" to ANDROID_VR_UA)
            val mobileWebProfile = mapOf(
                "User-Agent" to MediaUrlResolver.MOBILE_UA,
                "Referer" to "https://www.youtube.com/",
                "Origin" to "https://www.youtube.com"
            )
            return listOf(baseHeaders, stripped, withYtOrigin, vrProfile, mobileWebProfile).distinct()
        }
    }
}
