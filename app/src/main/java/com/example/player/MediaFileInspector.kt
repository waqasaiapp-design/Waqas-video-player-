package com.example.player

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.example.data.PlaybackEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.Locale

data class InspectedVideoTrack(
    val index: Int,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val frameRate: Float,
    val durationMs: Long
) {
    val label: String
        get() {
            val codec = mimeType.substringAfter('/').uppercase(Locale.US)
            val res = if (width > 0 && height > 0) "${width}×${height}" else ""
            return listOf(codec, res).filter { it.isNotBlank() }.joinToString(" · ")
        }
}

data class MediaInspectionReport(
    val isPlayableContainer: Boolean,
    val errorReason: String? = null,
    val detectedContainer: String = "Unknown",
    val videoTracks: List<InspectedVideoTrack> = emptyList(),
    val audioCodecSummary: String = "",
    val hasPlayitSignature: Boolean = false,
    val hasMultipleVideoTracks: Boolean = false,
    val recommendedEngine: PlaybackEngine = PlaybackEngine.MEDIA3
)

/**
 * Inspects actual file bytes (magic headers, NOT just file extension) and MediaExtractor tracks
 * to catch:
 * - Empty / corrupt files
 * - HTML / XML / JSON error pages saved with a .mp4 extension
 * - Static image files masquerading as video
 * - Multi-video-track containers (e.g. Track 0 low-res promo slide, Track 1 real video)
 * - Proprietary wrapper signatures (e.g. PLAYit promo-slide MP4s)
 * - Non-Media3-friendly containers/codecs that should start directly on LibVLC
 */
object MediaFileInspector {

    private val libVlcPreferredContainers = setOf("AVI", "FLV", "WMV/ASF", "MPEG-TS", "RMVB", "VOB")
    private val media3WeakVideoMimes = setOf(
        "video/mp4v-es",
        "video/x-ms-wmv",
        "video/x-flv",
        "video/divx",
        "video/x-divx",
        "video/x-xvid",
        "video/mpeg",
        "video/mpeg2",
        "video/rmvb",
        "video/x-pn-realvideo"
    )

    fun detectContainerFromBytes(header: ByteArray, length: Int): String {
        if (length <= 0) return "Empty"
        val len = length.coerceAtMost(header.size)

        // Trim leading ASCII whitespace for text checks
        var firstNonWs = 0
        while (firstNonWs < len && header[firstNonWs].toInt().toChar().isWhitespace()) {
            firstNonWs++
        }
        if (firstNonWs < len) {
            val snippet = String(
                header,
                firstNonWs,
                (len - firstNonWs).coerceAtMost(128),
                Charsets.ISO_8859_1
            ).lowercase(Locale.US)
            when {
                snippet.startsWith("<!doctype html") || snippet.startsWith("<html") ||
                    snippet.startsWith("<head") || snippet.startsWith("<script") -> return "HTML"
                snippet.startsWith("<?xml") || snippet.startsWith("<error") -> return "XML"
                snippet.startsWith("{") && snippet.contains("\"error\"") -> return "JSON"
                snippet.startsWith("#extm3u") -> return "HLS"
            }
        }

        // Static image magic bytes
        if (len >= 3 && header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte() && header[2] == 0xFF.toByte()) {
            return "JPEG"
        }
        if (len >= 8 && header[0] == 0x89.toByte() && header[1] == 0x50.toByte() &&
            header[2] == 0x4E.toByte() && header[3] == 0x47.toByte()
        ) return "PNG"
        if (len >= 6 && header[0] == 'G'.code.toByte() && header[1] == 'I'.code.toByte() && header[2] == 'F'.code.toByte()) {
            return "GIF"
        }
        if (len >= 12 && matchesAscii(header, 0, "RIFF") && matchesAscii(header, 8, "WEBP")) {
            return "WEBP"
        }

        // Real video/audio container magic bytes
        if (len >= 12 && matchesAscii(header, 4, "ftyp")) {
            val brand = String(header, 8, 4, Charsets.ISO_8859_1).lowercase(Locale.US)
            return when {
                brand.startsWith("qt") -> "MOV"
                brand.startsWith("3g") -> "3GP"
                brand.startsWith("m4v") -> "M4V"
                else -> "MP4"
            }
        }
        if (len >= 4 && header[0] == 0x1A.toByte() && header[1] == 0x45.toByte() &&
            header[2] == 0xDF.toByte() && header[3] == 0xA3.toByte()
        ) {
            val asText = String(header, 0, len.coerceAtMost(64), Charsets.ISO_8859_1).lowercase(Locale.US)
            return if (asText.contains("webm")) "WebM" else "MKV"
        }
        if (len >= 12 && matchesAscii(header, 0, "RIFF") && matchesAscii(header, 8, "AVI ")) {
            return "AVI"
        }
        if (len >= 3 && matchesAscii(header, 0, "FLV")) {
            return "FLV"
        }
        if (len >= 4 && header[0] == 0x30.toByte() && header[1] == 0x26.toByte() &&
            header[2] == 0xB2.toByte() && header[3] == 0x75.toByte()
        ) return "WMV/ASF"
        if (len >= 377 && header[0] == 0x47.toByte() && header[188] == 0x47.toByte() && header[376] == 0x47.toByte()) {
            return "MPEG-TS"
        }
        if (len >= 4 && matchesAscii(header, 0, "OggS")) return "OGG"
        if (len >= 3 && matchesAscii(header, 0, "ID3")) return "MP3"
        if (len >= 4 && matchesAscii(header, 0, "fLaC")) return "FLAC"
        if (len >= 12 && matchesAscii(header, 0, "RIFF") && matchesAscii(header, 8, "WAVE")) return "WAV"

        return "Unknown"
    }

    fun containsPlayitMarker(bytes: ByteArray, length: Int): Boolean {
        if (length <= 0) return false
        val text = String(bytes, 0, length.coerceAtMost(bytes.size), Charsets.ISO_8859_1)
            .lowercase(Locale.US)
        return text.contains("playit.app") || text.contains("playit player") ||
            text.contains("by playit") || text.contains("playit_encrypted")
    }

    private fun matchesAscii(buf: ByteArray, offset: Int, token: String): Boolean {
        if (offset + token.length > buf.size) return false
        for (i in token.indices) {
            if (buf[offset + i] != token[i].code.toByte()) return false
        }
        return true
    }

    suspend fun inspect(context: Context, uri: Uri, isVideoExpected: Boolean): MediaInspectionReport =
        withContext(Dispatchers.IO) {
            // Only inspect local/content/file URIs directly
            val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
            if (scheme != "content" && scheme != "file" && scheme.isNotEmpty()) {
                return@withContext MediaInspectionReport(isPlayableContainer = true, detectedContainer = "Stream")
            }

            val header = ByteArray(8192)
            var bytesRead = 0
            val opened = runCatching {
                val stream: InputStream? = if (scheme == "file") {
                    uri.path?.let { java.io.File(it).inputStream() }
                } else {
                    context.contentResolver.openInputStream(uri)
                }
                stream?.use { s ->
                    var total = 0
                    while (total < header.size) {
                        val r = s.read(header, total, header.size - total)
                        if (r <= 0) break
                        total += r
                    }
                    bytesRead = total
                }
            }.isSuccess

            if (!opened && bytesRead == 0) {
                // Might still be readable via MediaExtractor/VLC; allow fallback to engine
                return@withContext MediaInspectionReport(
                    isPlayableContainer = true,
                    detectedContainer = "Unknown",
                    recommendedEngine = PlaybackEngine.MEDIA3
                )
            }

            if (bytesRead == 0) {
                return@withContext MediaInspectionReport(
                    isPlayableContainer = false,
                    detectedContainer = "Empty",
                    errorReason = "This file is empty (0 bytes) or the download did not complete."
                )
            }

            val container = detectContainerFromBytes(header, bytesRead)
            var playitMarker = containsPlayitMarker(header, bytesRead)

            // Many MP4 files store moov/udta/meta boxes at the end of the file after mdat.
            // Check the final 16 KB in O(1) via FileChannel without loading the whole file.
            if (!playitMarker && container in setOf("MP4", "MOV", "M4V", "3GP", "MKV", "WebM")) {
                playitMarker = runCatching {
                    val pfd = if (scheme == "file" && uri.path != null) {
                        android.os.ParcelFileDescriptor.open(
                            java.io.File(uri.path!!),
                            android.os.ParcelFileDescriptor.MODE_READ_ONLY
                        )
                    } else {
                        context.contentResolver.openFileDescriptor(uri, "r")
                    }
                    pfd?.use { descriptor ->
                        java.io.FileInputStream(descriptor.fileDescriptor).use { fis ->
                            val channel = fis.channel
                            val fileSize = channel.size()
                            if (fileSize > header.size) {
                                val tailSize = fileSize.coerceAtMost(16_384L).toInt()
                                val tailStart = (fileSize - tailSize).coerceAtLeast(0L)
                                channel.position(tailStart)
                                val buf = java.nio.ByteBuffer.allocate(tailSize)
                                val read = channel.read(buf)
                                if (read > 0) containsPlayitMarker(buf.array(), read) else false
                            } else {
                                false
                            }
                        }
                    } ?: false
                }.getOrDefault(false)
            }

            when (container) {
                "HTML", "XML", "JSON" -> return@withContext MediaInspectionReport(
                    isPlayableContainer = false,
                    detectedContainer = container,
                    errorReason = "This file is actually a $container webpage/error response instead of a real video file (likely an incomplete or blocked download)."
                )
                "JPEG", "PNG", "GIF", "WEBP" -> if (isVideoExpected) {
                    return@withContext MediaInspectionReport(
                        isPlayableContainer = false,
                        detectedContainer = container,
                        errorReason = "This file is a static $container image, not a playable video."
                    )
                }
            }

            // Inspect tracks with MediaExtractor to find codecs & multiple video tracks
            val videoTracks = mutableListOf<InspectedVideoTrack>()
            val audioCodecs = mutableListOf<String>()
            var extractorFailed = false

            val extractor = MediaExtractor()
            try {
                if (scheme == "file" && uri.path != null) {
                    extractor.setDataSource(uri.path!!)
                } else {
                    extractor.setDataSource(context, uri, null)
                }
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("video/")) {
                        val w = if (fmt.containsKey(MediaFormat.KEY_WIDTH)) fmt.getInteger(MediaFormat.KEY_WIDTH) else 0
                        val h = if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) fmt.getInteger(MediaFormat.KEY_HEIGHT) else 0
                        val fps = if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                            runCatching { fmt.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }
                                .getOrElse { runCatching { fmt.getFloat(MediaFormat.KEY_FRAME_RATE) }.getOrDefault(0f) }
                        } else 0f
                        val durMs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                            fmt.getLong(MediaFormat.KEY_DURATION) / 1000L
                        } else 0L
                        videoTracks.add(InspectedVideoTrack(i, mime, w, h, fps, durMs))
                    } else if (mime.startsWith("audio/")) {
                        audioCodecs.add(mime.substringAfter('/').uppercase(Locale.US))
                    }
                }
            } catch (_: Throwable) {
                extractorFailed = true
            } finally {
                runCatching { extractor.release() }
            }

            val hasMultiVideo = videoTracks.size > 1
            val hasWeakVideoCodec = videoTracks.any { it.mimeType.lowercase(Locale.US) in media3WeakVideoMimes }
            val preferLibVlc = container in libVlcPreferredContainers ||
                extractorFailed ||
                hasWeakVideoCodec ||
                playitMarker ||
                hasMultiVideo

            MediaInspectionReport(
                isPlayableContainer = true,
                detectedContainer = container,
                videoTracks = videoTracks,
                audioCodecSummary = audioCodecs.distinct().joinToString(", "),
                hasPlayitSignature = playitMarker,
                hasMultipleVideoTracks = hasMultiVideo,
                recommendedEngine = if (preferLibVlc) PlaybackEngine.LIBVLC else PlaybackEngine.MEDIA3
            )
        }
}
