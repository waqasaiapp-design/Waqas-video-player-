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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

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
        // re-resolve originalPageUrl with bypassCache=true and RESUME from existing partial bytes whenever
        // a matching-format/itag fresh URL is available — never wiping 15 MB back to 0 unless switching formats!
        var refreshRound = 0
        while (attempt is StreamAttempt.Failed &&
            attempt.httpCode in setOf(401, 403, 410, HTTP_INCOMPLETE) &&
            refreshRound < MAX_URL_REFRESH_ROUNDS &&
            currentEntity.originalPageUrl.isNotBlank() &&
            resolver.isSafePublicTarget(currentEntity.originalPageUrl) &&
            (currentEntity.originalPageUrl != initialUrl ||
                MediaUrlResolver.isYouTubeMediaHost(currentEntity.originalPageUrl))
        ) {
            refreshRound++
            dao.getDownload(id)?.totalBytes?.let { latestTotal ->
                if (latestTotal > currentEntity.totalBytes) {
                    currentEntity = currentEntity.copy(totalBytes = latestTotal)
                }
            }
            val beforeRoundBytes = if (tempFile.exists()) tempFile.length() else 0L
            val reResolved = runCatching { resolver.resolve(currentEntity.originalPageUrl, bypassCache = true) }.getOrNull()
            if (reResolved !is ResolveResult.Success || reResolved.items.isEmpty()) break

            val targetKind = when {
                currentEntity.saveLocation == "PICTURES" || currentEntity.mimeType.startsWith("image/") -> MediaKind.PHOTO
                currentEntity.isAudioOnly || currentEntity.mimeType.startsWith("audio/") -> MediaKind.AUDIO
                else -> MediaKind.VIDEO
            }
            val desiredScore = parseQualityScore(currentEntity.qualityLabel)
            val orderedCandidates = reResolved.items
                .filter { it.kind == targetKind }
                .ifEmpty { reResolved.items.filter { it.kind == MediaKind.VIDEO }.ifEmpty { reResolved.items } }
                .sortedWith(
                    compareBy<DownloadableMedia> {
                        when {
                            canResumeWithFreshCandidate(currentEntity, it, beforeRoundBytes) -> 0
                            it.kind == MediaKind.VIDEO && desiredScore > 0 && parseQualityScore(it.qualityLabel) == desiredScore -> 1
                            it.kind == MediaKind.VIDEO && it.audioCompanionUrl == null && !it.qualityLabel.contains("No Audio") -> 2
                            it.kind == MediaKind.VIDEO && it.audioCompanionUrl != null -> 3
                            it.kind == MediaKind.VIDEO -> 4
                            else -> 5
                        }
                    }.thenByDescending { parseQualityScore(it.qualityLabel) }
                )
                .distinctBy { it.mediaUrl }
                .take(4)

            val resumableCandidates = orderedCandidates.filter { canResumeWithFreshCandidate(currentEntity, it, beforeRoundBytes) }
            val fallbackCandidates = if (refreshRound == 1) {
                orderedCandidates.filterNot { canResumeWithFreshCandidate(currentEntity, it, beforeRoundBytes) }
            } else {
                emptyList()
            }

            var madeProgressInRound = false

            // Pass 1: Try matching-format fresh URLs WHILE PRESERVING tempFile so 15 MB continues to 30+ MB -> 100%!
            for (cand in resumableCandidates) {
                if (!resolver.isSafePublicTarget(cand.mediaUrl)) continue
                val currentPartial = if (tempFile.exists()) tempFile.length() else 0L
                val preservedTotal = maxOf(currentEntity.totalBytes, cand.sizeBytesEstimate, currentPartial)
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
                    totalBytes = preservedTotal.coerceAtLeast(0L),
                    downloadedBytes = currentPartial,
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
                    allowResume = currentPartial > 0L
                )
                if (attempt is StreamAttempt.Downloaded) break
                val afterCandBytes = if (tempFile.exists()) tempFile.length() else 0L
                if (afterCandBytes > beforeRoundBytes) {
                    madeProgressInRound = true
                }
            }

            if (attempt is StreamAttempt.Downloaded) break
            // If we downloaded additional bytes (e.g. 15 MB -> 30 MB), loop again for another fresh URL without resetting to 0!
            if (madeProgressInRound) continue

            // Pass 2 (only if same-format resume couldn't advance): switch to a different fallback format/quality cleanly.
            if (fallbackCandidates.isNotEmpty()) {
                for (cand in fallbackCandidates) {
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
            break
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

        // For YouTube googlevideo.com streams, start DIRECTLY with 1.5 MB chunked &range= requests instead of
        // an open-ended GET so we bypass YouTube's single-stream ~15 MB throttle/cutoff completely!
        if (isYouTubeHost) {
            val chunkHeaderCandidates = headerVariants.take(4).distinct()
            for (useQueryParam in listOf(true, false)) {
                for (chHeaders in chunkHeaderCandidates) {
                    coroutineContext.ensureActive()
                    val startOffset = if ((resumeFromExisting || (tempFile.exists() && tempFile.length() > 0L)) &&
                        tempFile.exists() && tempFile.length() > 0L
                    ) {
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
                    if (tempFile.exists() && tempFile.length() > 0L) {
                        resumeFromExisting = true
                    }
                }
            }
            // Only try open direct stream as last resort if chunked got 0 bytes total
            if (!tempFile.exists() || tempFile.length() == 0L) {
                val direct = attemptDirectDownload(urlToFetch, headerVariants.first(), entity, tempFile, false)
                if (direct is StreamAttempt.Downloaded) return direct
                lastFailed = direct as StreamAttempt.Failed
            }
            return lastFailed
        }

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

                if (lastFailed.httpCode == HTTP_INCOMPLETE && tempFile.exists() && tempFile.length() > 0L) {
                    resumeFromExisting = true
                    val nowBytes = tempFile.length()
                    if (nowBytes > beforeAttemptBytes) {
                        beforeAttemptBytes = nowBytes
                        stalledRetries = 0
                    } else {
                        stalledRetries++
                    }
                    delay(350L * (stalledRetries + 1))
                    continue
                }

                break
            }

            if (lastFailed.httpCode !in setOf(400, 401, 403, HTTP_INCOMPLETE)) {
                break
            }
            if (tempFile.exists() && tempFile.length() > 0L && lastFailed.httpCode == HTTP_INCOMPLETE) {
                resumeFromExisting = true
            }
        }

        return lastFailed
    }

    internal suspend fun attemptDirectDownload(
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
            val resolvedMime = when {
                contentType.startsWith("video/") || contentType.startsWith("image/") || contentType.startsWith("audio/") -> contentType
                else -> entity.mimeType
            }

            val kind = when {
                resolvedMime.startsWith("image/") || entity.saveLocation == "PICTURES" -> MediaKind.PHOTO
                resolvedMime.startsWith("audio/") || entity.isAudioOnly -> MediaKind.AUDIO
                else -> MediaKind.VIDEO
            }

            // Never wipe an existing YouTube partial file when server responds 200 OK instead of 206!
            if (existingBytes > 0L && !isPartial) {
                if (totalBytes > 0L && existingBytes >= totalBytes && tempFile.length() >= totalBytes) {
                    return StreamAttempt.Downloaded(
                        downloadedBytes = existingBytes,
                        totalBytes = totalBytes,
                        resolvedMime = resolvedMime,
                        kind = kind,
                        usedHeaders = headers
                    )
                }
                if (MediaUrlResolver.isYouTubeMediaHost(urlToFetch)) {
                    return StreamAttempt.Failed(
                        HTTP_INCOMPLETE,
                        "Server ignored Range resume at ${formatByteSize(existingBytes)}."
                    )
                }
            }

            val startOffset = if (isPartial) existingBytes else 0L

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

            // Accelerate large TikTok / IG / FB / Direct videos (>= 1.5 MB) with 3 parallel connections when supported
            if (startOffset == 0L &&
                !MediaUrlResolver.isYouTubeMediaHost(urlToFetch) &&
                acceptRanges &&
                totalBytes >= MULTI_SEGMENT_MIN_BYTES &&
                (kind == MediaKind.VIDEO || kind == MediaKind.AUDIO)
            ) {
                val multiAttempt = executeMultiSegmentDownload(
                    initialConn = conn,
                    urlToFetch = urlToFetch,
                    headers = headers,
                    initialEntity = entity,
                    tempFile = tempFile,
                    totalBytes = totalBytes,
                    resolvedMime = resolvedMime,
                    kind = kind
                )
                if (multiAttempt != null) {
                    return multiAttempt
                }
            }

            var downloaded = startOffset
            val buffer = ByteArray(IO_BUFFER_BYTES)
            var lastTickMs = System.currentTimeMillis()
            var bytesSinceTick = 0L
            var streamError: Throwable? = null

            try {
                BufferedInputStream(conn.inputStream, IO_BUFFER_BYTES).use { input ->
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
                            if (elapsed >= PROGRESS_TICK_MS) {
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

    internal suspend fun executeMultiSegmentDownload(
        initialConn: HttpURLConnection,
        urlToFetch: String,
        headers: Map<String, String>,
        initialEntity: DownloadEntity,
        tempFile: File,
        totalBytes: Long,
        resolvedMime: String,
        kind: MediaKind
    ): StreamAttempt? = coroutineScope {
        val seg1Start = totalBytes / 3L
        val seg2Start = (totalBytes * 2L) / 3L
        if (seg1Start <= 0L || seg2Start <= seg1Start || totalBytes - seg2Start <= 0L) {
            return@coroutineScope null
        }

        // Ensure target file exists & is empty before workers open independent RandomAccessFile handles
        FileOutputStream(tempFile, false).close()

        val totalWritten = AtomicLong(0L)
        val worker1Handshake = CompletableDeferred<Boolean>()
        var entity = initialEntity

        val progressJob = launch {
            var lastTickMs = System.currentTimeMillis()
            var lastBytes = 0L
            while (isActive) {
                delay(PROGRESS_TICK_MS)
                val now = System.currentTimeMillis()
                val cur = totalWritten.get().coerceAtMost(totalBytes)
                val elapsed = now - lastTickMs
                val delta = (cur - lastBytes).coerceAtLeast(0L)
                val speed = if (elapsed > 0L) (delta * 1000L) / elapsed else 0L
                val eta = if (speed > 0L && totalBytes > cur) (totalBytes - cur) / speed else -1L
                entity = entity.copy(
                    downloadedBytes = cur,
                    totalBytes = totalBytes,
                    speedBytesPerSec = speed,
                    etaSeconds = eta,
                    updatedAtMs = now
                )
                dao.upsertDownload(entity)
                lastTickMs = now
                lastBytes = cur
            }
        }

        val worker0 = async {
            runCatching {
                var pos = 0L
                var splitConfirmed: Boolean? = null
                val buf = ByteArray(IO_BUFFER_BYTES)
                BufferedInputStream(initialConn.inputStream, IO_BUFFER_BYTES).use { input ->
                    RandomAccessFile(tempFile, "rw").use { raf ->
                        raf.seek(0L)
                        while (true) {
                            coroutineContext.ensureActive()
                            if (splitConfirmed == null && worker1Handshake.isCompleted) {
                                splitConfirmed = runCatching { worker1Handshake.await() }.getOrDefault(false)
                            }
                            if (splitConfirmed == true && pos >= seg1Start) {
                                break
                            }
                            val maxToRead = if (splitConfirmed == true || pos < seg1Start) {
                                minOf(buf.size.toLong(), seg1Start - pos).toInt().coerceAtLeast(0)
                            } else {
                                buf.size
                            }
                            if (maxToRead == 0) {
                                // Reached seg1Start while Worker 1 handshake is still deciding; wait for handshake
                                val confirmed = runCatching { worker1Handshake.await() }.getOrDefault(false)
                                splitConfirmed = confirmed
                                if (confirmed) break
                                continue
                            }
                            val n = input.read(buf, 0, maxToRead)
                            if (n <= 0) break
                            raf.write(buf, 0, n)
                            pos += n
                            totalWritten.addAndGet(n.toLong())
                        }
                        raf.fd.sync()
                    }
                }
                val confirmed = splitConfirmed ?: runCatching { worker1Handshake.await() }.getOrDefault(false)
                val targetEnd = if (confirmed) seg1Start else totalBytes
                if (pos < targetEnd) {
                    downloadRangeSegment(
                        url = urlToFetch,
                        headers = headers,
                        destFile = tempFile,
                        startOffset = pos,
                        endInclusive = targetEnd - 1L,
                        totalWritten = totalWritten
                    )
                } else {
                    true
                }
            }.getOrElse { err ->
                if (err is CancellationException) throw err
                false
            }
        }

        val worker1 = async {
            var c: HttpURLConnection? = null
            var handshakeAccepted = false
            try {
                c = openConnectionFollowingRedirects(
                    urlToFetch,
                    headers,
                    0L,
                    explicitRangeHeader = "bytes=$seg1Start-${seg2Start - 1L}"
                )
                val code = c.responseCode
                val crStart = parseStartFromContentRange(c.getHeaderField("Content-Range"))
                val expectedLen = seg2Start - seg1Start
                val valid206 = code == HttpURLConnection.HTTP_PARTIAL &&
                    (crStart == seg1Start || (crStart < 0L && c.contentLengthLong == expectedLen))
                if (!valid206) {
                    worker1Handshake.complete(false)
                    return@async true
                }
                handshakeAccepted = true
                worker1Handshake.complete(true)
                val got = streamConnectionToSegment(
                    conn = c,
                    destFile = tempFile,
                    startOffset = seg1Start,
                    expectedBytes = expectedLen,
                    totalWritten = totalWritten
                )
                if (got < expectedLen) {
                    downloadRangeSegment(
                        url = urlToFetch,
                        headers = headers,
                        destFile = tempFile,
                        startOffset = seg1Start + got,
                        endInclusive = seg2Start - 1L,
                        totalWritten = totalWritten
                    )
                } else {
                    true
                }
            } catch (ce: CancellationException) {
                worker1Handshake.complete(false)
                throw ce
            } catch (_: Throwable) {
                worker1Handshake.complete(false)
                !handshakeAccepted
            } finally {
                c?.disconnect()
            }
        }

        val worker2 = async {
            val confirmed = runCatching { worker1Handshake.await() }.getOrDefault(false)
            if (!confirmed) return@async true
            downloadRangeSegment(
                url = urlToFetch,
                headers = headers,
                destFile = tempFile,
                startOffset = seg2Start,
                endInclusive = totalBytes - 1L,
                totalWritten = totalWritten
            )
        }

        val results = try {
            listOf(worker0, worker1, worker2).awaitAll()
        } finally {
            progressJob.cancel()
        }

        val w0Ok = results[0]
        val w1Ok = results[1]
        val w2Ok = results[2]
        val fileLen = tempFile.length()

        if (w0Ok && w1Ok && w2Ok && fileLen >= totalBytes) {
            return@coroutineScope StreamAttempt.Downloaded(
                downloadedBytes = totalBytes,
                totalBytes = totalBytes,
                resolvedMime = resolvedMime,
                kind = kind,
                usedHeaders = headers
            )
        }

        // Avoid leaving a sparse multi-segment file with holes if parallel workers failed midway
        val usedParallel = runCatching { worker1Handshake.await() }.getOrDefault(false)
        if (usedParallel) {
            tempFile.delete()
        }
        val safePartial = if (tempFile.exists()) tempFile.length() else 0L
        if (safePartial > 0L) {
            StreamAttempt.Failed(
                HTTP_INCOMPLETE,
                "Multi-stream download stopped at ${formatByteSize(safePartial)} of ${formatByteSize(totalBytes)}."
            )
        } else {
            StreamAttempt.Failed(HTTP_INCOMPLETE, "Multi-stream download interrupted.")
        }
    }

    private suspend fun streamConnectionToSegment(
        conn: HttpURLConnection,
        destFile: File,
        startOffset: Long,
        expectedBytes: Long,
        totalWritten: AtomicLong
    ): Long {
        var written = 0L
        val buf = ByteArray(IO_BUFFER_BYTES)
        BufferedInputStream(conn.inputStream, IO_BUFFER_BYTES).use { input ->
            RandomAccessFile(destFile, "rw").use { raf ->
                raf.seek(startOffset)
                while (written < expectedBytes) {
                    coroutineContext.ensureActive()
                    val toRead = minOf(buf.size.toLong(), expectedBytes - written).toInt()
                    val n = input.read(buf, 0, toRead)
                    if (n <= 0) break
                    raf.write(buf, 0, n)
                    written += n
                    totalWritten.addAndGet(n.toLong())
                }
                raf.fd.sync()
            }
        }
        return written
    }

    private suspend fun downloadRangeSegment(
        url: String,
        headers: Map<String, String>,
        destFile: File,
        startOffset: Long,
        endInclusive: Long,
        totalWritten: AtomicLong
    ): Boolean {
        var cursor = startOffset
        var retries = 0
        while (cursor <= endInclusive && retries < 3) {
            coroutineContext.ensureActive()
            var conn: HttpURLConnection? = null
            var delta = 0L
            try {
                conn = openConnectionFollowingRedirects(
                    url,
                    headers,
                    0L,
                    explicitRangeHeader = "bytes=$cursor-$endInclusive"
                )
                val code = conn.responseCode
                val crStart = parseStartFromContentRange(conn.getHeaderField("Content-Range"))
                if (code != HttpURLConnection.HTTP_PARTIAL || (crStart >= 0L && crStart != cursor)) {
                    retries++
                    delay(300L * retries)
                    continue
                }
                val expected = endInclusive - cursor + 1L
                delta = streamConnectionToSegment(conn, destFile, cursor, expected, totalWritten)
                cursor += delta
                if (cursor > endInclusive) return true
                retries = if (delta > 0L) 0 else retries + 1
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                retries++
                delay(300L * retries)
            } finally {
                conn?.disconnect()
            }
        }
        return cursor > endInclusive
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
        val buffer = ByteArray(IO_BUFFER_BYTES)
        var consecutiveChunkFailures = 0
        var activeChunkSize = chunkSizeBytes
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
                    minOf(offset + activeChunkSize - 1L, total - 1L)
                } else {
                    offset + activeChunkSize - 1L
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
                val chunkHeaders = if (consecutiveChunkFailures > 0) {
                    headers + ("Connection" to "close")
                } else {
                    headers
                }
                var conn: HttpURLConnection? = null
                var chunkBytes = 0L
                var chunkSucceeded = false

                try {
                    conn = openConnectionFollowingRedirects(chunkUrl, chunkHeaders, 0L, rangeHeader)
                    val code = conn.responseCode
                    lastHttpCode = code

                    if (code == 416) {
                        if (offset > 0L && (total <= 0L || offset >= total)) {
                            finishedCleanly = true
                            break
                        }
                        lastErrorMsg = "Server returned HTTP 416 at byte $offset"
                        break
                    }

                    // If using HTTP Range: header past byte 0 and server ignored Range (200 OK full file), abort before corrupting destFile
                    if (!useRangeQueryParam && offset > 0L && code == HttpURLConnection.HTTP_OK) {
                        lastErrorMsg = "Server ignored Range header at byte $offset"
                        break
                    }

                    if (code !in 200..299) {
                        lastErrorMsg = "Server returned HTTP $code"
                        consecutiveChunkFailures++
                        // Fail fast on persistent 403/401/410 so fallback header / fresh signed URL runs without wasting time
                        val maxRetriesForCode = if (code in setOf(401, 403, 410)) 2 else MAX_CHUNK_RETRIES
                        if (consecutiveChunkFailures >= maxRetriesForCode) {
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

                    BufferedInputStream(conn.inputStream, IO_BUFFER_BYTES).use { input ->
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
                            if (elapsed >= PROGRESS_TICK_MS) {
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

                    if (chunkBytes > 0L) {
                        consecutiveChunkFailures = 0
                        chunkSucceeded = true
                    }

                    if (total > 0L && offset >= total) {
                        finishedCleanly = true
                        break
                    }

                    if (total <= 0L && chunkBytes in 1 until expectedChunkLen &&
                        (chunkLenHeader <= 0L || chunkBytes == chunkLenHeader) &&
                        code == HttpURLConnection.HTTP_PARTIAL &&
                        conn.getHeaderField("Content-Range") == null
                    ) {
                        finishedCleanly = true
                        break
                    }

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
                } catch (ce: CancellationException) {
                    output.fd.sync()
                    throw ce
                } catch (err: Throwable) {
                    Log.w(TAG, "Chunk failed at offset=$offset/$total: ${err.javaClass.simpleName}: ${err.message}")
                    if (chunkBytes > 0L) {
                        consecutiveChunkFailures = 0
                        activeChunkSize = maxOf(512L * 1024L, activeChunkSize / 2L)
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
                            input.copyTo(out, IO_BUFFER_BYTES)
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
            // Resilient chunked audio fallback with NO 16 MB hard cap!
            for (h in candidates.take(3)) {
                val chunkedOk = runCatching {
                    var offset = 0L
                    var total = expectedTotal
                    val chunkSize = YOUTUBE_CHUNK_SIZE_BYTES
                    var failures = 0
                    val buf = ByteArray(IO_BUFFER_BYTES)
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
        internal const val YOUTUBE_CHUNK_SIZE_BYTES = 1536L * 1024L
        internal const val MULTI_SEGMENT_MIN_BYTES = 1536L * 1024L
        private const val IO_BUFFER_BYTES = 128 * 1024
        private const val PROGRESS_TICK_MS = 500L
        private const val MAX_RESUME_RETRIES = 4
        private const val MAX_CHUNK_RETRIES = 4
        private const val MAX_URL_REFRESH_ROUNDS = 5
        private const val CHUNK_RETRY_BASE_MS = 400L
        private const val ANDROID_VR_UA =
            "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"

        internal fun parseQualityScore(label: String): Int =
            Regex("""(\d{3,4})p""").find(label)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0

        internal fun extractItag(rawUrl: String): String? =
            Regex("""[?&]itag=(\d+)""", RegexOption.IGNORE_CASE)
                .find(rawUrl)?.groupValues?.getOrNull(1)

        internal fun canResumeWithFreshCandidate(
            currentEntity: DownloadEntity,
            candidate: DownloadableMedia,
            partialBytes: Long
        ): Boolean {
            if (partialBytes <= 0L) return false
            val entityTotal = currentEntity.totalBytes
            val candTotal = candidate.sizeBytesEstimate
            if (entityTotal > 0L && candTotal > 0L && entityTotal != candTotal) return false
            if (entityTotal > 0L && partialBytes >= entityTotal) return false

            val currentItag = extractItag(currentEntity.sourceUrl)
            val candItag = extractItag(candidate.mediaUrl)
            if (currentItag != null && candItag != null) {
                return currentItag == candItag
            }
            return candidate.mimeType == currentEntity.mimeType &&
                candidate.qualityLabel == currentEntity.qualityLabel &&
                entityTotal > 0L &&
                (candTotal == entityTotal || candTotal <= 0L)
        }

        internal fun parseContentLengthFromUrl(rawUrl: String): Long =
            Regex("""[?&]clen=(\d+)""", RegexOption.IGNORE_CASE)
                .find(rawUrl)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: -1L

        internal fun parseTotalFromContentRange(header: String?): Long {
            if (header.isNullOrBlank()) return -1L
            val totalPart = header.substringAfterLast('/', "").trim()
            return if (totalPart == "*") -1L else totalPart.toLongOrNull()?.takeIf { it > 0L } ?: -1L
        }

        internal fun parseStartFromContentRange(header: String?): Long {
            if (header.isNullOrBlank()) return -1L
            return Regex("""bytes\s+(\d+)-""", RegexOption.IGNORE_CASE)
                .find(header)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: -1L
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
