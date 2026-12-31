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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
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
    private val allowPrivateHostsForTesting: Boolean = false
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val requestHeadersById = ConcurrentHashMap<String, Map<String, String>>()
    private val companionAudioById = ConcurrentHashMap<String, Pair<String, String>>()
    private val resolver = MediaUrlResolver(allowPrivateHostsForTesting = allowPrivateHostsForTesting)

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

    private suspend fun executeDownload(id: String) {
        var entity = dao.getDownload(id) ?: return
        val tempFile = tempFileFor(id)
        tempFile.parentFile?.mkdirs()

        val existingBytes = if (tempFile.exists()) tempFile.length() else 0L
        var urlToFetch = entity.sourceUrl
        if (!resolver.isSafePublicTarget(urlToFetch)) {
            throw IllegalArgumentException("Blocked unsafe download URL.")
        }

        val headers = requestHeadersById[id].orEmpty()
        val conn = openConnectionFollowingRedirects(urlToFetch, headers, existingBytes)
        try {
            val code = conn.responseCode
            val contentType = conn.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("Server returned HTTP $code")
            }
            // Prevent saving an HTML error/login page as a fake video or photo
            if (contentType == "text/html" || contentType == "application/xhtml+xml") {
                throw IllegalStateException("Link returned a web page instead of a media file. Open in Smart Browser to play and capture it.")
            }

            val isPartial = code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L
            val acceptRanges = conn.getHeaderField("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true || isPartial
            val serverLen = conn.contentLengthLong
            val totalBytes = when {
                isPartial && serverLen > 0L -> existingBytes + serverLen
                serverLen > 0L -> serverLen
                else -> entity.totalBytes
            }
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

            conn.inputStream.use { input ->
                FileOutputStream(tempFile, isPartial).use { output ->
                    while (true) {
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

            if (tempFile.length() <= 0L) {
                throw IllegalStateException("Downloaded file is empty.")
            }

            var fileToPersist = tempFile
            var audioTmp: File? = null
            var muxedTmp: File? = null
            val companionAudio = companionAudioById[id]
            if (companionAudio != null && kind == MediaKind.VIDEO && resolvedMime.startsWith("video/mp4")) {
                audioTmp = File(context.cacheDir, "waqas_downloads_tmp/${id}_audio.part")
                muxedTmp = File(context.cacheDir, "waqas_downloads_tmp/${id}_muxed.mp4")
                val audioDownloaded = downloadSidecarAudio(companionAudio.first, headers, audioTmp)
                if (audioDownloaded && muxVideoAndAudio(tempFile, audioTmp, muxedTmp) && muxedTmp.length() > 0L) {
                    fileToPersist = muxedTmp
                }
            }

            val (savedUri, savedPath) = persistToMediaStore(fileToPersist, entity.fileName, resolvedMime, kind)
            val finalSize = fileToPersist.length().coerceAtLeast(downloaded)
            tempFile.delete()
            audioTmp?.delete()
            muxedTmp?.delete()
            requestHeadersById.remove(id)
            companionAudioById.remove(id)

            val done = entity.copy(
                downloadedBytes = finalSize,
                totalBytes = finalSize,
                mimeType = resolvedMime,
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
                    fileName = entity.fileName,
                    kind = kind,
                    savedUriString = savedUri
                )
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun openConnectionFollowingRedirects(
        startUrl: String,
        headers: Map<String, String>,
        rangeOffset: Long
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
            conn.readTimeout = 25_000
            conn.setRequestProperty("User-Agent", headers["User-Agent"] ?: MediaUrlResolver.DESKTOP_UA)
            conn.setRequestProperty("Accept", "*/*")
            headers.forEach { (k, v) ->
                if (k.equals("User-Agent", ignoreCase = true) || k.equals("Range", ignoreCase = true)) return@forEach
                if (k.equals("Cookie", ignoreCase = true) && !sameDomain) return@forEach
                conn.setRequestProperty(k, v)
            }
            if (rangeOffset > 0L) {
                conn.setRequestProperty("Range", "bytes=$rangeOffset-")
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
    ): Boolean = runCatching {
        if (!resolver.isSafePublicTarget(audioUrl)) return false
        val conn = openConnectionFollowingRedirects(audioUrl, headers, 0L)
        try {
            if (conn.responseCode !in 200..299) return false
            val ct = conn.contentType?.lowercase().orEmpty()
            if (ct.startsWith("text/html")) return false
            conn.inputStream.use { input ->
                FileOutputStream(destFile, false).use { out ->
                    input.copyTo(out, 32 * 1024)
                    out.fd.sync()
                }
            }
            destFile.length() > 0L
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(false)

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
    }
}
