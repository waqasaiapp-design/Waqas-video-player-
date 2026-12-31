package com.example.player

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.example.data.PlaybackEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.Locale

data class InspectedVideoTrack(
    val index: Int,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val frameRate: Float,
    val durationMs: Long,
    val profile: Int = -1,
    val profileLabel: String = "",
    val bitrate: Int = 0,
    val decoderSupported: Boolean = true
) {
    val label: String
        get() {
            val codec = mimeType.substringAfter('/').uppercase(Locale.US)
            val prof = if (profileLabel.isNotBlank()) " ($profileLabel)" else ""
            val res = if (width > 0 && height > 0) "${width}×${height}" else ""
            val fps = if (frameRate > 0f) "${String.format(Locale.US, "%.1f", frameRate)}fps" else ""
            val support = if (!decoderSupported) "[No HW/OS Codec]" else ""
            return listOf("$codec$prof", res, fps, support).filter { it.isNotBlank() }.joinToString(" · ")
        }
}

data class InspectedAudioTrack(
    val index: Int,
    val mimeType: String,
    val channelCount: Int,
    val sampleRate: Int,
    val bitrate: Int = 0,
    val decoderSupported: Boolean = true
) {
    val label: String
        get() {
            val codec = mimeType.substringAfter('/').uppercase(Locale.US)
            val ch = if (channelCount > 0) "${channelCount}ch" else ""
            val hz = if (sampleRate > 0) "${sampleRate / 1000}kHz" else ""
            val support = if (!decoderSupported) "[LibVLC Required]" else ""
            return listOf(codec, ch, hz, support).filter { it.isNotBlank() }.joinToString(" ")
        }
}

data class MediaInspectionReport(
    val isPlayableContainer: Boolean,
    val errorReason: String? = null,
    val detectedContainer: String = "Unknown",
    val videoTracks: List<InspectedVideoTrack> = emptyList(),
    val audioTracks: List<InspectedAudioTrack> = emptyList(),
    val audioCodecSummary: String = "",
    val hasPlayitSignature: Boolean = false,
    val hasMultipleVideoTracks: Boolean = false,
    val recommendedVideoTrackIndex: Int = -1,
    val embeddedContainer: EmbeddedContainerMatch? = null,
    val hasProprietaryBox: Boolean = false,
    val proprietaryBoxTags: List<String> = emptyList(),
    val hasTrailingData: Boolean = false,
    val looksLikePlayitDecoyOnly: Boolean = false,
    val uriScheme: String = "",
    val fileSizeBytes: Long = 0L,
    val accessError: String? = null,
    val resolvedReadablePath: String? = null,
    val diagnosticSummary: String = "",
    val recommendedEngine: PlaybackEngine = PlaybackEngine.MEDIA3
)

/**
 * Inspects actual file bytes (magic headers, NOT just file extension), MediaExtractor tracks
 * (video/audio codecs, profile, resolution, fps, bitrate), and device MediaCodecList decoder
 * availability to route each file to the strongest playback engine and produce accurate diagnostics.
 */
object MediaFileInspector {

    private val libVlcPreferredContainers = setOf(
        "AVI", "FLV", "WMV/ASF", "MPEG-TS", "MPEG-PS", "RMVB", "VOB", "OGV", "DIVX"
    )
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
    private val media3WeakAudioMimes = setOf(
        "audio/ac3",
        "audio/eac3",
        "audio/eac3-joc",
        "audio/vnd.dts",
        "audio/vnd.dts.hd",
        "audio/true-hd",
        "audio/x-ms-wma",
        "audio/mpeg-L2",
        "audio/mp2",
        "audio/x-ape",
        "audio/alac"
    )

    fun detectContainerFromBytes(header: ByteArray, length: Int): String {
        if (length <= 0) return "Empty"
        val len = length.coerceAtMost(header.size)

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
        // Offset MPEG-TS sync check (some broadcast captures have leading padding before first 0x47)
        if (len >= 564) {
            for (offset in 1..187) {
                if (header[offset] == 0x47.toByte() &&
                    offset + 376 < len &&
                    header[offset + 188] == 0x47.toByte() &&
                    header[offset + 376] == 0x47.toByte()
                ) {
                    return "MPEG-TS"
                }
            }
        }
        // MPEG-PS (.mpg / .mpeg / .vob) pack start code 00 00 01 BA or sequence header 00 00 01 B3
        if (len >= 4 && header[0] == 0x00.toByte() && header[1] == 0x00.toByte() &&
            header[2] == 0x01.toByte() &&
            (header[3] == 0xBA.toByte() || header[3] == 0xB3.toByte())
        ) {
            return "MPEG-PS"
        }
        // RealMedia / RMVB
        if (len >= 4 && matchesAscii(header, 0, ".RMF")) return "RMVB"
        if (len >= 4 && matchesAscii(header, 0, "OggS")) {
            val asText = String(header, 0, len.coerceAtMost(96), Charsets.ISO_8859_1).lowercase(Locale.US)
            return if (asText.contains("theora") || asText.contains("dirac")) "OGV" else "OGG"
        }
        if (len >= 3 && matchesAscii(header, 0, "ID3")) return "MP3"
        if (len >= 4 && matchesAscii(header, 0, "fLaC")) return "FLAC"
        if (len >= 12 && matchesAscii(header, 0, "RIFF") && matchesAscii(header, 8, "WAVE")) return "WAV"

        return "Unknown"
    }

    fun containsPlayitMarker(bytes: ByteArray, length: Int): Boolean {
        if (length <= 0) return false
        val text = String(bytes, 0, length.coerceAtMost(bytes.size), Charsets.ISO_8859_1)
            .lowercase(Locale.US)
        return text.contains("playit.app") ||
            text.contains("playit player") ||
            text.contains("by playit") ||
            text.contains("playit_encrypted") ||
            text.contains("playit.video") ||
            text.contains("smartmux") ||
            text.contains("smart muxer")
    }

    fun formatProfileLabel(mimeType: String, profile: Int): String {
        if (profile < 0) return ""
        return when (mimeType.lowercase(Locale.US)) {
            "video/avc" -> when (profile) {
                MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline -> "Baseline"
                MediaCodecInfo.CodecProfileLevel.AVCProfileMain -> "Main"
                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh -> "High"
                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10 -> "High 10-bit"
                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh422 -> "High 4:2:2"
                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh444 -> "High 4:4:4"
                else -> "Profile $profile"
            }
            "video/hevc" -> when (profile) {
                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain -> "Main 8-bit"
                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 -> "Main 10-bit"
                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 -> "HDR10"
                else -> "Profile $profile"
            }
            else -> "P$profile"
        }
    }

    private fun isDecoderAvailableForFormat(
        mimeType: String,
        width: Int = 0,
        height: Int = 0,
        profile: Int = -1
    ): Boolean {
        if (mimeType.isBlank()) return true
        return runCatching {
            val list = MediaCodecList(MediaCodecList.ALL_CODECS)
            val matchingDecoders = list.codecInfos.filter { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals(mimeType, ignoreCase = true) }
            }
            if (matchingDecoders.isEmpty()) return@runCatching false

            // Check resolution and profile against actual device codec capabilities
            matchingDecoders.any { info ->
                runCatching {
                    val caps = info.getCapabilitiesForType(mimeType)
                    val sizeOk = if (width > 0 && height > 0) {
                        val vCaps = caps.videoCapabilities
                        vCaps == null || vCaps.isSizeSupported(width, height) || vCaps.isSizeSupported(height, width)
                    } else {
                        true
                    }
                    val profileOk = if (profile > 0 && caps.profileLevels.isNotEmpty()) {
                        caps.profileLevels.any { it.profile == profile }
                    } else {
                        true
                    }
                    sizeOk && profileOk
                }.getOrDefault(false)
            }
        }.getOrDefault(true)
    }

    private fun resolveReadableFilePath(context: Context, uri: Uri): String? {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val p = uri.path ?: return null
            return p.takeIf { runCatching { File(it).canRead() }.getOrDefault(false) }
        }
        if (uri.scheme.equals("content", ignoreCase = true)) {
            @Suppress("DEPRECATION")
            val col = MediaStore.MediaColumns.DATA
            return runCatching {
                context.contentResolver.query(uri, arrayOf(col), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val idx = c.getColumnIndex(col)
                        if (idx >= 0) {
                            val path = c.getString(idx)
                            if (!path.isNullOrBlank() && File(path).canRead()) path else null
                        } else null
                    } else null
                }
            }.getOrNull()
        }
        return null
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
            val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
            if (scheme != "content" && scheme != "file" && scheme.isNotEmpty()) {
                return@withContext MediaInspectionReport(
                    isPlayableContainer = true,
                    detectedContainer = "Stream",
                    uriScheme = scheme,
                    diagnosticSummary = "Network stream ($scheme://)"
                )
            }

            val readablePath = resolveReadableFilePath(context, uri)
            val header = ByteArray(8192)
            var bytesRead = 0
            var accessError: String? = null
            var fileSizeBytes = 0L

            val opened = try {
                val stream: InputStream? = if (scheme == "file" && uri.path != null) {
                    val f = File(uri.path!!)
                    fileSizeBytes = f.length()
                    f.inputStream()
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
                true
            } catch (sec: SecurityException) {
                accessError = "Permission denied reading URI (${sec.localizedMessage ?: "no read grant"}). Re-select the file from the file picker."
                false
            } catch (err: Throwable) {
                accessError = err.localizedMessage
                false
            }

            if (!opened && bytesRead == 0) {
                if (accessError != null && accessError.startsWith("Permission denied")) {
                    return@withContext MediaInspectionReport(
                        isPlayableContainer = false,
                        detectedContainer = "Permission Denied",
                        errorReason = accessError,
                        uriScheme = scheme,
                        accessError = accessError,
                        diagnosticSummary = "URI access error ($scheme://): $accessError"
                    )
                }
                return@withContext MediaInspectionReport(
                    isPlayableContainer = true,
                    detectedContainer = "Unknown",
                    uriScheme = scheme,
                    accessError = accessError,
                    resolvedReadablePath = readablePath,
                    diagnosticSummary = "Header unreadable ($scheme://); falling back to LibVLC. Cause: ${accessError ?: "unknown"}",
                    recommendedEngine = PlaybackEngine.LIBVLC
                )
            }

            if (bytesRead == 0) {
                return@withContext MediaInspectionReport(
                    isPlayableContainer = false,
                    detectedContainer = "Empty",
                    uriScheme = scheme,
                    errorReason = "This file is empty (0 bytes) or the download did not complete.",
                    diagnosticSummary = "Container: Empty (0 bytes)"
                )
            }

            val container = detectContainerFromBytes(header, bytesRead)
            var playitMarker = containsPlayitMarker(header, bytesRead)
            var containerScan = HiddenContainerScanResult()

            // Also inspect head/tail bytes and top-level MP4 boxes via FileChannel (O(boxes), zero full-file RAM read)
            if (container in setOf("MP4", "MOV", "M4V", "3GP", "MKV", "WebM")) {
                runCatching {
                    val pfd = if (scheme == "file" && uri.path != null) {
                        ParcelFileDescriptor.open(File(uri.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
                    } else {
                        context.contentResolver.openFileDescriptor(uri, "r")
                    }
                    pfd?.use { descriptor ->
                        FileInputStream(descriptor.fileDescriptor).use { fis ->
                            val channel = fis.channel
                            val sz = channel.size()
                            if (sz > 0L) fileSizeBytes = sz
                            if (container in setOf("MP4", "MOV", "M4V", "3GP") && sz >= 16L) {
                                containerScan = PlayitSmartMuxerHelper.scanFileChannelForHiddenContainer(channel, sz)
                            }
                            if (!playitMarker && sz > header.size) {
                                val headExtra = sz.coerceAtMost(32_768L).toInt()
                                channel.position(0L)
                                val headBuf = ByteBuffer.allocate(headExtra)
                                val headRead = channel.read(headBuf)
                                if (headRead > 0) {
                                    playitMarker = containsPlayitMarker(headBuf.array(), headRead)
                                }
                            }
                            if (!playitMarker && sz > header.size) {
                                val tailSize = sz.coerceAtMost(65_536L).toInt()
                                val tailStart = (sz - tailSize).coerceAtLeast(0L)
                                channel.position(tailStart)
                                val buf = ByteBuffer.allocate(tailSize)
                                val read = channel.read(buf)
                                if (read > 0) {
                                    playitMarker = containsPlayitMarker(buf.array(), read)
                                }
                            }
                        }
                    }
                }
            }

            when (container) {
                "HTML", "XML", "JSON" -> return@withContext MediaInspectionReport(
                    isPlayableContainer = false,
                    detectedContainer = container,
                    uriScheme = scheme,
                    fileSizeBytes = fileSizeBytes,
                    errorReason = "This file is actually a $container webpage/error response instead of a real video file (likely an incomplete or blocked download).",
                    diagnosticSummary = "Invalid container: $container (${fileSizeBytes} bytes)"
                )
                "JPEG", "PNG", "GIF", "WEBP" -> if (isVideoExpected) {
                    return@withContext MediaInspectionReport(
                        isPlayableContainer = false,
                        detectedContainer = container,
                        uriScheme = scheme,
                        fileSizeBytes = fileSizeBytes,
                        errorReason = "This file is a static $container image, not a playable video.",
                        diagnosticSummary = "Invalid container: static $container image"
                    )
                }
            }

            // Inspect codecs, profiles, resolutions, FPS, bitrate, and device decoder support
            val videoTracks = mutableListOf<InspectedVideoTrack>()
            val audioTracks = mutableListOf<InspectedAudioTrack>()
            var extractorFailed = false
            var extractorError: String? = null

            val extractor = MediaExtractor()
            try {
                if (readablePath != null) {
                    extractor.setDataSource(readablePath)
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
                        val profile = if (fmt.containsKey(MediaFormat.KEY_PROFILE)) {
                            runCatching { fmt.getInteger(MediaFormat.KEY_PROFILE) }.getOrDefault(-1)
                        } else -1
                        val bitrate = if (fmt.containsKey(MediaFormat.KEY_BIT_RATE)) {
                            runCatching { fmt.getInteger(MediaFormat.KEY_BIT_RATE) }.getOrDefault(0)
                        } else 0
                        val supported = isDecoderAvailableForFormat(mime, w, h, profile) &&
                            mime.lowercase(Locale.US) !in media3WeakVideoMimes
                        videoTracks.add(
                            InspectedVideoTrack(
                                index = i,
                                mimeType = mime,
                                width = w,
                                height = h,
                                frameRate = fps,
                                durationMs = durMs,
                                profile = profile,
                                profileLabel = formatProfileLabel(mime, profile),
                                bitrate = bitrate,
                                decoderSupported = supported
                            )
                        )
                    } else if (mime.startsWith("audio/")) {
                        val ch = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0
                        val sr = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 0
                        val br = if (fmt.containsKey(MediaFormat.KEY_BIT_RATE)) {
                            runCatching { fmt.getInteger(MediaFormat.KEY_BIT_RATE) }.getOrDefault(0)
                        } else 0
                        val supported = isDecoderAvailableForFormat(mime) &&
                            mime.lowercase(Locale.US) !in media3WeakAudioMimes
                        audioTracks.add(
                            InspectedAudioTrack(
                                index = i,
                                mimeType = mime,
                                channelCount = ch,
                                sampleRate = sr,
                                bitrate = br,
                                decoderSupported = supported
                            )
                        )
                    }
                }
            } catch (err: Throwable) {
                extractorFailed = true
                extractorError = err.localizedMessage ?: err.javaClass.simpleName
            } finally {
                runCatching { extractor.release() }
            }

            val hasMultiVideo = videoTracks.size > 1
            val trackCandidates = videoTracks.map { t ->
                VideoTrackCandidate(
                    id = "idx_${t.index}",
                    index = t.index,
                    width = t.width,
                    height = t.height,
                    bitrate = t.bitrate,
                    frameRate = t.frameRate,
                    durationMs = t.durationMs,
                    supported = t.decoderSupported,
                    codecMime = t.mimeType
                )
            }
            val trackSelection = PlayitSmartMuxerHelper.pickBestVideoTrack(trackCandidates)
            val bestVideoUnsupported = trackSelection.bestOverall != null && !trackSelection.bestOverall.supported
            val hasUnsupportedVideoCodec = videoTracks.any { !it.decoderSupported } || bestVideoUnsupported
            val hasUnsupportedAudioCodec = audioTracks.any { !it.decoderSupported }
            val hasHigh10Bit = videoTracks.any {
                it.profileLabel.contains("10-bit", ignoreCase = true) ||
                    it.profileLabel.contains("4:2:2", ignoreCase = true) ||
                    it.profileLabel.contains("4:4:4", ignoreCase = true)
            }
            val looksLikePlayitDecoyOnly = !hasMultiVideo &&
                containerScan.embeddedContainer == null &&
                (playitMarker || containerScan.hasProprietaryBox)

            val preferLibVlc = container in libVlcPreferredContainers ||
                extractorFailed ||
                hasUnsupportedVideoCodec ||
                hasUnsupportedAudioCodec ||
                hasHigh10Bit ||
                playitMarker ||
                containerScan.hasProprietaryBox ||
                hasMultiVideo

            val summary = buildString {
                append("Container: $container")
                if (fileSizeBytes > 0L) append(" (${fileSizeBytes / 1024} KB)")
                append(" · URI: ${scheme.ifBlank { "raw" }}")
                if (videoTracks.isNotEmpty()) {
                    append("\nVideo (${videoTracks.size}): ${videoTracks.joinToString(" | ") { it.label }}")
                    if (hasMultiVideo && trackSelection.bestOverall != null) {
                        append("\nBest video track: #${trackSelection.bestOverall.index} (${trackSelection.bestOverall.width}×${trackSelection.bestOverall.height})")
                    }
                } else if (extractorFailed) {
                    append("\nMediaExtractor error: ${extractorError ?: "failed"}")
                }
                if (audioTracks.isNotEmpty()) {
                    append("\nAudio (${audioTracks.size}): ${audioTracks.joinToString(" | ") { it.label }}")
                }
                if (playitMarker) {
                    append("\nMarker: PLAYit/Smart-Muxer metadata detected inside file bytes")
                }
                if (containerScan.hasProprietaryBox) {
                    append("\nCustom MP4 boxes: ${containerScan.proprietaryBoxTags.joinToString(", ")}")
                }
                if (containerScan.embeddedContainer != null) {
                    append("\nRecovered stream: ${containerScan.embeddedContainer.reason}")
                } else if (containerScan.hasTrailingData) {
                    append("\nNote: Trailing non-standard data detected after MP4 boxes")
                }
            }

            MediaInspectionReport(
                isPlayableContainer = true,
                detectedContainer = container,
                videoTracks = videoTracks,
                audioTracks = audioTracks,
                audioCodecSummary = audioTracks.map { it.mimeType.substringAfter('/').uppercase(Locale.US) }
                    .distinct().joinToString(", "),
                hasPlayitSignature = playitMarker || containerScan.hasProprietaryBox,
                hasMultipleVideoTracks = hasMultiVideo,
                recommendedVideoTrackIndex = trackSelection.bestOverall?.index ?: -1,
                embeddedContainer = containerScan.embeddedContainer,
                hasProprietaryBox = containerScan.hasProprietaryBox,
                proprietaryBoxTags = containerScan.proprietaryBoxTags,
                hasTrailingData = containerScan.hasTrailingData,
                looksLikePlayitDecoyOnly = looksLikePlayitDecoyOnly,
                uriScheme = scheme,
                fileSizeBytes = fileSizeBytes,
                accessError = accessError,
                resolvedReadablePath = readablePath,
                diagnosticSummary = summary,
                recommendedEngine = if (preferLibVlc) PlaybackEngine.LIBVLC else PlaybackEngine.MEDIA3
            )
        }
}
