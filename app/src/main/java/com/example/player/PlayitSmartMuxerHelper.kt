package com.example.player

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.StatFs
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale

data class VideoTrackCandidate(
    val id: String,
    val index: Int,
    val groupIndex: Int = -1,
    val trackIndex: Int = -1,
    val vlcTrackId: Int = -1,
    val width: Int = 0,
    val height: Int = 0,
    val bitrate: Int = 0,
    val frameRate: Float = 0f,
    val durationMs: Long = 0L,
    val supported: Boolean = true,
    val codecMime: String = ""
) {
    val pixels: Long get() = width.coerceAtLeast(0).toLong() * height.coerceAtLeast(0).toLong()
}

data class VideoTrackSelectionResult(
    val bestOverall: VideoTrackCandidate?,
    val bestSupported: VideoTrackCandidate?,
    val likelyDecoyDetected: Boolean
)

data class EmbeddedContainerMatch(
    val offset: Long,
    val length: Long,
    val containerType: String, // "MP4", "MKV", "WebM", "MPEG-TS"
    val reason: String
)

data class HiddenContainerScanResult(
    val topLevelBoxes: List<String> = emptyList(),
    val ftypCount: Int = 0,
    val moovCount: Int = 0,
    val proprietaryBoxTags: List<String> = emptyList(),
    val hasTrailingData: Boolean = false,
    val embeddedContainer: EmbeddedContainerMatch? = null
) {
    val hasProprietaryBox: Boolean get() = proprietaryBoxTags.isNotEmpty()
}

/**
 * Pure Kotlin analyzer for multi-track and Smart-Muxer / PLAYit-wrapped media containers.
 * - Scores video tracks using resolution, bitrate, frame rate, and duration so static decoy
 *   "Player doesn't support this video format" tracks never beat the real movie track.
 * - Walks top-level MP4 boxes via FileChannel in O(boxes) without loading files into RAM to
 *   detect proprietary boxes or unencrypted appended/embedded MP4/MKV/MPEG-TS containers.
 */
object PlayitSmartMuxerHelper {

    private const val MIN_EMBEDDED_CONTAINER_BYTES = 256L * 1024L
    private const val MAX_SCAN_SLICE_BYTES = 512 * 1024
    private const val RECOVERED_DIR_NAME = "recovered_media"
    private const val MIN_FREE_SPACE_BUFFER_BYTES = 32L * 1024L * 1024L

    private val standardMp4Boxes = setOf(
        "ftyp", "pdin", "moov", "moof", "mfra", "mdat", "free", "skip", "wide",
        "meta", "meco", "styp", "sidx", "ssix", "prft", "uuid", "udta", "beam",
        "jp2h", "jp2c", "xml ", "bxml", "pitm", "ipro", "iloc", "iinf", "iref"
    )

    private val knownProprietaryBoxes = setOf(
        "play", "plty", "pmux", "smux", "vmdm", "vmux", "xmp4", "pyit", "encv", "plhd"
    )

    private val knownMp4Brands = setOf(
        "isom", "iso2", "iso3", "iso4", "iso5", "iso6", "mp41", "mp42", "avc1",
        "m4v ", "m4a ", "qt  ", "3gp4", "3gp5", "3gp6", "3g2a", "dash", "msdh",
        "f4v ", "hev1", "hvc1", "mp71", "av01"
    )

    /**
     * Scores candidate video tracks to reliably pick the REAL video over a static/low-motion
     * "Install PLAYit player" decoy track (even when decoy has equal or higher resolution).
     */
    fun pickBestVideoTrack(candidates: List<VideoTrackCandidate>): VideoTrackSelectionResult {
        if (candidates.isEmpty()) {
            return VideoTrackSelectionResult(null, null, likelyDecoyDetected = false)
        }
        if (candidates.size == 1) {
            val single = candidates.first()
            val decoyLike = isLikelyStaticDecoy(single, maxDurationMs = single.durationMs, maxBitrate = single.bitrate)
            return VideoTrackSelectionResult(
                bestOverall = single,
                bestSupported = single.takeIf { it.supported },
                likelyDecoyDetected = decoyLike
            )
        }

        val maxBitrate = candidates.maxOf { it.bitrate }
        val maxDurationMs = candidates.maxOf { it.durationMs }
        val maxFps = candidates.maxOf { it.frameRate }

        fun score(t: VideoTrackCandidate): Long {
            var s = 0L

            // 1. Frame rate signal: static promo banners are often 1–5 fps vs 20–60 fps real video
            if (maxFps >= 15f && t.frameRate > 0f) {
                s += when {
                    t.frameRate <= 6.0f -> -6_000_000L
                    t.frameRate <= 12.0f -> -2_000_000L
                    else -> 2_000_000L
                }
            }

            // 2. Bitrate signal: static slides compress to ~5–120 kbps vs 300–6000+ kbps real video
            if (maxBitrate > 0 && t.bitrate > 0) {
                val ratio = t.bitrate.toDouble() / maxBitrate.toDouble()
                s += (ratio * 5_000_000.0).toLong()
                if (maxBitrate >= 250_000 && t.bitrate < 140_000) {
                    s -= 5_000_000L
                }
            } else if (maxBitrate >= 250_000 && t.bitrate == 0) {
                // Unknown bitrate gets neutral baseline (don't blindly punish LibVLC if unparsed)
                s += 500_000L
            }

            // 3. Duration signal: short 5–30s promo track vs full episode
            if (maxDurationMs >= 60_000L && t.durationMs > 0L) {
                val ratio = t.durationMs.toDouble() / maxDurationMs.toDouble()
                s += (ratio * 4_000_000.0).toLong()
                if (ratio < 0.25) {
                    s -= 6_000_000L
                }
            }

            // 4. Resolution signal (scaled gently so a 1280×720 static decoy cannot beat 854×480 real video)
            val mpPixels = (t.pixels / 1000L).coerceAtMost(9_000L) // e.g. 1080p = 2073, 720p = 921
            s += mpPixels * 800L

            // 5. Mild tie-breaker favoring later tracks (Track 1+) when scores are completely tied
            // in multi-track wrappers where decoy is typically placed at index 0.
            if (candidates.size > 1 && t.index > 0) {
                s += 100L
            }

            return s
        }

        val bestOverall = candidates.maxByOrNull { score(it) }
        val supportedList = candidates.filter { it.supported }
        val bestSupported = supportedList.maxByOrNull { score(it) }
        val likelyDecoy = candidates.any { isLikelyStaticDecoy(it, maxDurationMs, maxBitrate) }
        return VideoTrackSelectionResult(
            bestOverall = bestOverall,
            bestSupported = bestSupported,
            likelyDecoyDetected = likelyDecoy
        )
    }

    private fun isLikelyStaticDecoy(
        track: VideoTrackCandidate,
        maxDurationMs: Long,
        maxBitrate: Int
    ): Boolean {
        val lowFps = track.frameRate in 0.1f..6.0f
        val tinyBitrate = track.bitrate in 1..120_000 && (maxBitrate <= 0 || maxBitrate >= 250_000)
        val tinyDuration = maxDurationMs >= 60_000L && track.durationMs in 1L..(maxDurationMs / 5L)
        return lowFps || tinyBitrate || tinyDuration
    }

    /**
     * Walks top-level MP4/MOV boxes cleanly via FileChannel without reading video payload into RAM.
     * Detects proprietary Smart-Muxer box tags and unencrypted appended/embedded containers.
     */
    fun scanFileChannelForHiddenContainer(
        channel: FileChannel,
        fileSize: Long,
        minEmbeddedBytes: Long = MIN_EMBEDDED_CONTAINER_BYTES
    ): HiddenContainerScanResult {
        if (fileSize < 16L) return HiddenContainerScanResult()

        val boxes = mutableListOf<String>()
        val proprietary = mutableListOf<String>()
        var ftypCount = 0
        var moovCount = 0
        var hasTrailing = false
        var embedded: EmbeddedContainerMatch? = null

        val headerBuf = ByteBuffer.allocate(16)
        var pos = 0L
        var boxIterations = 0
        val maxIterations = 128

        while (pos + 8L <= fileSize && boxIterations < maxIterations) {
            boxIterations++
            headerBuf.clear()
            headerBuf.limit(8)
            channel.position(pos)
            val r = channel.read(headerBuf)
            if (r < 8) {
                hasTrailing = (fileSize - pos) > 16L
                break
            }
            headerBuf.flip()
            val size32 = headerBuf.int.toLong() and 0xFFFFFFFFL
            val typeBytes = ByteArray(4)
            headerBuf.get(typeBytes)
            val type = String(typeBytes, Charsets.ISO_8859_1)
            val lowerType = type.lowercase(Locale.US)

            val isPrintableFourCc = typeBytes.all { b -> val c = b.toInt() and 0xFF; c in 0x20..0x7E }
            if (!isPrintableFourCc) {
                // Non-MP4 bytes right after primary boxes -> scan for appended container!
                hasTrailing = (fileSize - pos) >= 1024L
                if (pos > 0L && (fileSize - pos) >= minEmbeddedBytes) {
                    embedded = scanSliceForContainer(channel, pos, fileSize, minEmbeddedBytes, "appended after MP4 boxes")
                }
                break
            }

            var headerLen = 8L
            val boxSize: Long = when (size32) {
                0L -> fileSize - pos // extends to EOF
                1L -> {
                    if (pos + 16L > fileSize) {
                        hasTrailing = true
                        break
                    }
                    headerBuf.clear()
                    headerBuf.limit(8)
                    val r2 = channel.read(headerBuf)
                    if (r2 < 8) break
                    headerBuf.flip()
                    headerLen = 16L
                    headerBuf.long
                }
                else -> size32
            }

            if (boxSize < headerLen || pos + boxSize > fileSize) {
                hasTrailing = (fileSize - pos) >= 1024L
                if (pos > 0L && (fileSize - pos) >= minEmbeddedBytes) {
                    embedded = scanSliceForContainer(channel, pos, fileSize, minEmbeddedBytes, "after truncated box '$type'")
                }
                break
            }

            if (boxes.size < 24) boxes.add(type)
            when (lowerType) {
                "ftyp" -> {
                    ftypCount++
                    if (ftypCount >= 2 && embedded == null && (fileSize - pos) >= minEmbeddedBytes) {
                        embedded = EmbeddedContainerMatch(
                            offset = pos,
                            length = fileSize - pos,
                            containerType = "MP4",
                            reason = "Secondary MP4 container (ftyp #$ftypCount) found at offset $pos"
                        )
                    }
                }
                "moov" -> moovCount++
            }
            if (lowerType in knownProprietaryBoxes || lowerType !in standardMp4Boxes) {
                if (proprietary.size < 12) proprietary.add(type)
                // Scan start of custom/proprietary box payload for an embedded standard container
                if (embedded == null && boxSize - headerLen >= minEmbeddedBytes) {
                    val found = scanSliceForContainer(
                        channel = channel,
                        startOffset = pos + headerLen,
                        fileEnd = pos + boxSize,
                        minEmbeddedBytes = minEmbeddedBytes,
                        contextHint = "inside box '$type'"
                    )
                    if (found != null) embedded = found
                }
            }

            pos += boxSize
        }

        // If box walk ended early leaving trailing bytes, scan trailing region for embedded video container
        if (embedded == null && pos > 0L && pos < fileSize && (fileSize - pos) >= minEmbeddedBytes) {
            hasTrailing = true
            embedded = scanSliceForContainer(channel, pos, fileSize, minEmbeddedBytes, "trailing data after MP4 EOF")
        }

        return HiddenContainerScanResult(
            topLevelBoxes = boxes,
            ftypCount = ftypCount,
            moovCount = moovCount,
            proprietaryBoxTags = proprietary,
            hasTrailingData = hasTrailing,
            embeddedContainer = embedded
        )
    }

    private fun scanSliceForContainer(
        channel: FileChannel,
        startOffset: Long,
        fileEnd: Long,
        minEmbeddedBytes: Long,
        contextHint: String
    ): EmbeddedContainerMatch? {
        val available = (fileEnd - startOffset).coerceAtLeast(0L)
        if (available < minEmbeddedBytes) return null
        val scanLen = available.coerceAtMost(MAX_SCAN_SLICE_BYTES.toLong()).toInt()
        val buf = ByteArray(scanLen)
        val bb = ByteBuffer.wrap(buf)
        channel.position(startOffset)
        var totalRead = 0
        while (totalRead < scanLen) {
            val r = channel.read(bb)
            if (r <= 0) break
            totalRead += r
        }
        if (totalRead < 16) return null

        // 1. Secondary MP4/MOV ftyp box with valid brand
        for (i in 0..(totalRead - 16)) {
            if (buf[i + 4] == 'f'.code.toByte() &&
                buf[i + 5] == 't'.code.toByte() &&
                buf[i + 6] == 'y'.code.toByte() &&
                buf[i + 7] == 'p'.code.toByte()
            ) {
                val boxSize = ((buf[i].toInt() and 0xFF) shl 24) or
                    ((buf[i + 1].toInt() and 0xFF) shl 16) or
                    ((buf[i + 2].toInt() and 0xFF) shl 8) or
                    (buf[i + 3].toInt() and 0xFF)
                val brand = String(buf, i + 8, 4, Charsets.ISO_8859_1).lowercase(Locale.US)
                if (boxSize in 16..256 && brand in knownMp4Brands) {
                    val absOffset = startOffset + i
                    val remaining = fileEnd - absOffset
                    if (remaining >= minEmbeddedBytes) {
                        return EmbeddedContainerMatch(
                            offset = absOffset,
                            length = remaining,
                            containerType = "MP4",
                            reason = "Embedded MP4 ($brand) found $contextHint at offset $absOffset"
                        )
                    }
                }
            }
        }

        // 2. Embedded MKV / WebM EBML header
        for (i in 0..(totalRead - 32)) {
            if (buf[i] == 0x1A.toByte() &&
                buf[i + 1] == 0x45.toByte() &&
                buf[i + 2] == 0xDF.toByte() &&
                buf[i + 3] == 0xA3.toByte()
            ) {
                val snippet = String(buf, i, (totalRead - i).coerceAtMost(64), Charsets.ISO_8859_1)
                    .lowercase(Locale.US)
                val isMkv = snippet.contains("matroska")
                val isWebm = snippet.contains("webm")
                if (isMkv || isWebm) {
                    val absOffset = startOffset + i
                    val remaining = fileEnd - absOffset
                    if (remaining >= minEmbeddedBytes) {
                        val type = if (isWebm) "WebM" else "MKV"
                        return EmbeddedContainerMatch(
                            offset = absOffset,
                            length = remaining,
                            containerType = type,
                            reason = "Embedded $type found $contextHint at offset $absOffset"
                        )
                    }
                }
            }
        }

        // 3. Embedded MPEG-TS triple sync (0x47 at i, i+188, i+376)
        if (totalRead >= 377) {
            for (i in 0..(totalRead - 377)) {
                if (buf[i] == 0x47.toByte() &&
                    buf[i + 188] == 0x47.toByte() &&
                    buf[i + 376] == 0x47.toByte()
                ) {
                    val absOffset = startOffset + i
                    val remaining = fileEnd - absOffset
                    if (remaining >= minEmbeddedBytes) {
                        return EmbeddedContainerMatch(
                            offset = absOffset,
                            length = remaining,
                            containerType = "MPEG-TS",
                            reason = "Embedded MPEG-TS found $contextHint at offset $absOffset"
                        )
                    }
                }
            }
        }

        return null
    }

    /**
     * Streams an unencrypted embedded container out of a wrapper file into a safe temp cache file.
     * Never modifies or deletes the user's original file.
     */
    fun extractEmbeddedContainer(
        context: Context,
        sourceUri: Uri,
        match: EmbeddedContainerMatch
    ): Result<File> = runCatching {
        val dir = File(context.cacheDir, RECOVERED_DIR_NAME).apply { mkdirs() }
        pruneRecoveredCache(dir, keepCount = 1)

        val freeBytes = runCatching {
            val fs = StatFs(dir.absolutePath)
            fs.availableBytes
        }.getOrDefault(0L)
        if (freeBytes > 0L && freeBytes < match.length + MIN_FREE_SPACE_BUFFER_BYTES) {
            error("Not enough free cache space to extract embedded video stream (${match.length / (1024 * 1024)} MB needed).")
        }

        val ext = when (match.containerType) {
            "MKV" -> "mkv"
            "WebM" -> "webm"
            "MPEG-TS" -> "ts"
            else -> "mp4"
        }
        val outFile = File(dir, "waqas_recovered_${System.currentTimeMillis()}.$ext")
        val pfd = if (sourceUri.scheme.equals("file", ignoreCase = true) && sourceUri.path != null) {
            ParcelFileDescriptor.open(File(sourceUri.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
        } else {
            context.contentResolver.openFileDescriptor(sourceUri, "r")
        } ?: error("Cannot open source file for embedded stream extraction.")

        pfd.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { fis ->
                FileOutputStream(outFile).use { fos ->
                    val inCh = fis.channel
                    val outCh = fos.channel
                    var remaining = match.length
                    var curPos = match.offset
                    val chunk = 4L * 1024L * 1024L
                    while (remaining > 0L) {
                        val transferred = inCh.transferTo(curPos, remaining.coerceAtMost(chunk), outCh)
                        if (transferred <= 0L) break
                        curPos += transferred
                        remaining -= transferred
                    }
                    outCh.force(false)
                }
            }
        }
        if (outFile.length() < MIN_EMBEDDED_CONTAINER_BYTES.coerceAtMost(match.length)) {
            outFile.delete()
            error("Extracted stream was incomplete.")
        }
        outFile
    }

    fun pruneRecoveredCache(dir: File, keepCount: Int = 0) {
        runCatching {
            val files = dir.listFiles()?.sortedByDescending { it.lastModified() }.orEmpty()
            files.drop(keepCount).forEach { it.delete() }
        }
    }
}
