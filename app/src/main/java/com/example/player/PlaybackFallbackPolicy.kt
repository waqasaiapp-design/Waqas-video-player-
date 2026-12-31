package com.example.player

import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import com.example.data.PlaybackEngine
import java.util.Locale

sealed interface FallbackDecision {
    data class SwitchEngine(
        val target: PlaybackEngine,
        val forceSoftware: Boolean,
        val notice: String,
        val logReason: String
    ) : FallbackDecision

    data class ShowError(val message: String) : FallbackDecision
}

/**
 * Pure, deterministic dual-engine playback fallback and diagnostic classifier.
 * Guarantees safe progression:
 *   Media3 (HW + OS decoder fallback) -> LibVLC (HW) -> LibVLC (SW) -> Accurate diagnostic error
 * without infinite loops or permanently black screens.
 */
object PlaybackFallbackPolicy {

    /**
     * Never force a wrong/generic MIME type onto Media3 `MediaItem` for local files.
     * Gallery/File Manager apps frequently report `application/octet-stream`, `video/3gpp`,
     * or `video/mp4` for MKV/AVI/FLV/TS files, which disables ExoPlayer's byte sniffer and
     * triggers ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED.
     * Only pass MIME type explicitly for adaptive streaming manifests (HLS / DASH).
     */
    fun resolveMedia3MimeTypeOverride(rawMimeType: String?, scheme: String?): String? {
        val clean = rawMimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (clean == "application/x-mpegurl" || clean == "application/vnd.apple.mpegurl" ||
            clean == "application/dash+xml"
        ) {
            return clean
        }
        // Only trust explicit media mimeType hints on remote streams when not generic
        val isRemote = scheme.equals("http", true) || scheme.equals("https", true)
        if (isRemote && (clean == "video/mp4" || clean == "video/webm" || clean == "video/x-matroska")) {
            return clean
        }
        return null
    }

    fun decideAfterMedia3Error(
        manualSelection: Boolean,
        triedVlcHw: Boolean,
        triedVlcSw: Boolean,
        errorCodeName: String,
        detailedError: String
    ): FallbackDecision {
        if (!manualSelection && !triedVlcHw) {
            return FallbackDecision.SwitchEngine(
                target = PlaybackEngine.LIBVLC,
                forceSoftware = false,
                notice = "Media3 failed ($errorCodeName) · switching to LibVLC…",
                logReason = "Fallback Media3 -> LibVLC (HW): $detailedError"
            )
        }
        if (!manualSelection && !triedVlcSw) {
            return FallbackDecision.SwitchEngine(
                target = PlaybackEngine.LIBVLC,
                forceSoftware = true,
                notice = "Retrying with LibVLC software decoding…",
                logReason = "Fallback Media3 -> LibVLC (SW): $detailedError"
            )
        }
        return FallbackDecision.ShowError(detailedError)
    }

    fun decideAfterVlcError(
        manualSelection: Boolean,
        usingSoftware: Boolean,
        triedVlcSw: Boolean,
        triedMedia3: Boolean,
        detailedError: String
    ): FallbackDecision {
        // Always retry HW -> SW even if user manually selected LibVLC, unless SW already ran
        if (!usingSoftware && !triedVlcSw) {
            return FallbackDecision.SwitchEngine(
                target = PlaybackEngine.LIBVLC,
                forceSoftware = true,
                notice = "LibVLC hardware decoder failed · switching to software decoding…",
                logReason = "Fallback LibVLC (HW) -> LibVLC (SW): $detailedError"
            )
        }
        if (!manualSelection && !triedMedia3) {
            return FallbackDecision.SwitchEngine(
                target = PlaybackEngine.MEDIA3,
                forceSoftware = false,
                notice = "LibVLC failed · trying Media3 engine…",
                logReason = "Fallback LibVLC -> Media3: $detailedError"
            )
        }
        return FallbackDecision.ShowError(detailedError)
    }

    fun decideAfterMedia3Tracks(
        isVideoItem: Boolean,
        isAudioOnlyMode: Boolean,
        manualSelection: Boolean,
        triedVlcHw: Boolean,
        hasVideoGroups: Boolean,
        anyVideoSupported: Boolean,
        hasAudioGroups: Boolean,
        anyAudioSupported: Boolean,
        bestVideoTrackUnsupportedInMedia3: Boolean = false
    ): FallbackDecision.SwitchEngine? {
        if (!isVideoItem || isAudioOnlyMode || manualSelection || triedVlcHw) return null
        return when {
            hasVideoGroups && !anyVideoSupported -> FallbackDecision.SwitchEngine(
                target = PlaybackEngine.LIBVLC,
                forceSoftware = false,
                notice = "Unsupported video codec in Media3 · switching to LibVLC…",
                logReason = "Media3 reports all video tracks unsupported -> switching to LibVLC (HW)"
            )
            hasVideoGroups && bestVideoTrackUnsupportedInMedia3 -> FallbackDecision.SwitchEngine(
                target = PlaybackEngine.LIBVLC,
                forceSoftware = false,
                notice = "Main video track needs LibVLC decoder · switching…",
                logReason = "Media3 supports a secondary/decoy track but NOT the best video track -> switching to LibVLC (HW)"
            )
            !hasVideoGroups && hasAudioGroups -> FallbackDecision.SwitchEngine(
                target = PlaybackEngine.LIBVLC,
                forceSoftware = false,
                notice = "No decodable video track in Media3 · switching to LibVLC…",
                logReason = "Media3 found audio but 0 video tracks for video file -> switching to LibVLC (HW)"
            )
            hasAudioGroups && !anyAudioSupported -> FallbackDecision.SwitchEngine(
                target = PlaybackEngine.LIBVLC,
                forceSoftware = false,
                notice = "Unsupported audio codec in Media3 · switching to LibVLC…",
                logReason = "Media3 reports all audio tracks unsupported -> switching to LibVLC (HW)"
            )
            else -> null
        }
    }

    fun classifyPlaybackFailure(
        errorCode: Int,
        causeClassName: String = "",
        rawMessage: String = "",
        hasPlayitMarker: Boolean = false
    ): String {
        val lower = rawMessage.lowercase(Locale.US)
        return when {
            errorCode in 6000..6999 || lower.contains("drm") || lower.contains("encrypted") ->
                "This file is DRM-protected or encrypted and cannot be decoded."
            errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION ||
                causeClassName.contains("SecurityException") ||
                lower.contains("permission denied") ->
                "Permission denied reading this video URI. Re-open it from the File Manager or Gallery."
            errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
                lower.contains("enoent") || lower.contains("not found") ->
                "The video file could not be found (it may have been moved or deleted)."
            errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                causeClassName.contains("UnrecognizedInputFormatException") ->
                if (hasPlayitMarker) {
                    "Unsupported/proprietary container with PLAYit wrapper metadata detected."
                } else {
                    "This container appears corrupted, incomplete, or uses an unrecognized format."
                }
            errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
                errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                "Device hardware/OS decoder rejected this codec profile, bit depth, or resolution."
            else -> rawMessage.ifBlank { "Playback engine failed to decode this media file." }
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    fun describeMedia3Exception(error: PlaybackException, hasPlayitMarker: Boolean = false): String {
        val parts = mutableListOf<String>()
        parts += "Media3 error: ${error.errorCodeName} (${error.errorCode})"

        var cause: Throwable? = error.cause
        var causeClass = cause?.javaClass?.simpleName.orEmpty()
        var depth = 0
        while (cause != null && depth < 4) {
            when (cause) {
                is MediaCodecRenderer.DecoderInitializationException -> {
                    parts += "Decoder init failed: mime=${cause.mimeType ?: "?"}" +
                        (cause.codecInfo?.name?.let { ", codec=$it" } ?: "") +
                        (cause.diagnosticInfo?.let { ", diag=$it" } ?: "")
                }
                is MediaCodecDecoderException -> {
                    parts += "Decoder crash: codec=${cause.codecInfo?.name ?: "?"}, diag=${cause.diagnosticInfo ?: "?"}"
                }
                is UnrecognizedInputFormatException -> {
                    causeClass = "UnrecognizedInputFormatException"
                    parts += "Unrecognized container format (sniffer failed)"
                }
                else -> {
                    cause.localizedMessage?.takeIf { it.isNotBlank() }?.let {
                        parts += "${cause!!.javaClass.simpleName}: $it"
                    }
                }
            }
            cause = cause.cause
            depth++
        }

        val summary = classifyPlaybackFailure(
            errorCode = error.errorCode,
            causeClassName = causeClass,
            rawMessage = parts.joinToString(" | "),
            hasPlayitMarker = hasPlayitMarker
        )
        return "$summary\n${parts.joinToString("\n")}"
    }
}
