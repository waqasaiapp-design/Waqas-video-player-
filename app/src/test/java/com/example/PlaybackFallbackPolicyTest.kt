package com.example

import androidx.media3.common.PlaybackException
import com.example.data.PlaybackEngine
import com.example.player.FallbackDecision
import com.example.player.PlaybackFallbackPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackFallbackPolicyTest {

    @Test
    fun mimeTypeOverride_isClearedForLocalFilesAndPreservedForAdaptiveStreams() {
        assertNull(PlaybackFallbackPolicy.resolveMedia3MimeTypeOverride("video/mp4", "content"))
        assertNull(PlaybackFallbackPolicy.resolveMedia3MimeTypeOverride("video/3gpp", "file"))
        assertNull(PlaybackFallbackPolicy.resolveMedia3MimeTypeOverride("application/octet-stream", "content"))
        assertNull(PlaybackFallbackPolicy.resolveMedia3MimeTypeOverride("video/x-msvideo", "content"))

        assertEquals(
            "application/x-mpegurl",
            PlaybackFallbackPolicy.resolveMedia3MimeTypeOverride("application/x-mpegURL", "https")
        )
        assertEquals(
            "application/dash+xml",
            PlaybackFallbackPolicy.resolveMedia3MimeTypeOverride("application/dash+xml; charset=utf-8", "https")
        )
        assertEquals(
            "video/mp4",
            PlaybackFallbackPolicy.resolveMedia3MimeTypeOverride("video/mp4", "https")
        )
    }

    @Test
    fun media3ErrorChain_fallsBackToLibVlcHwThenSwThenShowsError() {
        val step1 = PlaybackFallbackPolicy.decideAfterMedia3Error(
            manualSelection = false,
            triedVlcHw = false,
            triedVlcSw = false,
            errorCodeName = "ERROR_CODE_DECODER_INIT_FAILED",
            detailedError = "Decoder init failed"
        )
        assertTrue(step1 is FallbackDecision.SwitchEngine)
        assertEquals(PlaybackEngine.LIBVLC, (step1 as FallbackDecision.SwitchEngine).target)
        assertEquals(false, step1.forceSoftware)

        val step2 = PlaybackFallbackPolicy.decideAfterMedia3Error(
            manualSelection = false,
            triedVlcHw = true,
            triedVlcSw = false,
            errorCodeName = "ERROR_CODE_DECODING_FAILED",
            detailedError = "Decode error"
        )
        assertTrue(step2 is FallbackDecision.SwitchEngine)
        assertEquals(PlaybackEngine.LIBVLC, (step2 as FallbackDecision.SwitchEngine).target)
        assertEquals(true, step2.forceSoftware)

        val step3 = PlaybackFallbackPolicy.decideAfterMedia3Error(
            manualSelection = false,
            triedVlcHw = true,
            triedVlcSw = true,
            errorCodeName = "ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED",
            detailedError = "Unrecognized container"
        )
        assertTrue(step3 is FallbackDecision.ShowError)
    }

    @Test
    fun vlcErrorChain_alwaysRetriesSwEvenOnManualSelection() {
        val hwToSw = PlaybackFallbackPolicy.decideAfterVlcError(
            manualSelection = true,
            usingSoftware = false,
            triedVlcSw = false,
            triedMedia3 = true,
            detailedError = "LibVLC HW error"
        )
        assertTrue(hwToSw is FallbackDecision.SwitchEngine)
        assertEquals(PlaybackEngine.LIBVLC, (hwToSw as FallbackDecision.SwitchEngine).target)
        assertEquals(true, hwToSw.forceSoftware)

        val swToMedia3 = PlaybackFallbackPolicy.decideAfterVlcError(
            manualSelection = false,
            usingSoftware = true,
            triedVlcSw = true,
            triedMedia3 = false,
            detailedError = "LibVLC SW error"
        )
        assertTrue(swToMedia3 is FallbackDecision.SwitchEngine)
        assertEquals(PlaybackEngine.MEDIA3, (swToMedia3 as FallbackDecision.SwitchEngine).target)

        val finalErr = PlaybackFallbackPolicy.decideAfterVlcError(
            manualSelection = false,
            usingSoftware = true,
            triedVlcSw = true,
            triedMedia3 = true,
            detailedError = "Both engines failed"
        )
        assertTrue(finalErr is FallbackDecision.ShowError)
    }

    @Test
    fun media3Tracks_fallBackOnUnsupportedVideoAudioOrMissingVideoTrack() {
        val unsupportedVideo = PlaybackFallbackPolicy.decideAfterMedia3Tracks(
            isVideoItem = true,
            isAudioOnlyMode = false,
            manualSelection = false,
            triedVlcHw = false,
            hasVideoGroups = true,
            anyVideoSupported = false,
            hasAudioGroups = true,
            anyAudioSupported = true
        )
        assertEquals(PlaybackEngine.LIBVLC, unsupportedVideo?.target)

        val missingVideoTrack = PlaybackFallbackPolicy.decideAfterMedia3Tracks(
            isVideoItem = true,
            isAudioOnlyMode = false,
            manualSelection = false,
            triedVlcHw = false,
            hasVideoGroups = false,
            anyVideoSupported = false,
            hasAudioGroups = true,
            anyAudioSupported = true
        )
        assertEquals(PlaybackEngine.LIBVLC, missingVideoTrack?.target)

        val unsupportedAudio = PlaybackFallbackPolicy.decideAfterMedia3Tracks(
            isVideoItem = true,
            isAudioOnlyMode = false,
            manualSelection = false,
            triedVlcHw = false,
            hasVideoGroups = true,
            anyVideoSupported = true,
            hasAudioGroups = true,
            anyAudioSupported = false
        )
        assertEquals(PlaybackEngine.LIBVLC, unsupportedAudio?.target)

        val healthy = PlaybackFallbackPolicy.decideAfterMedia3Tracks(
            isVideoItem = true,
            isAudioOnlyMode = false,
            manualSelection = false,
            triedVlcHw = false,
            hasVideoGroups = true,
            anyVideoSupported = true,
            hasAudioGroups = true,
            anyAudioSupported = true
        )
        assertNull(healthy)
    }

    @Test
    fun failureClassifier_reportsAccurateRootCauses() {
        assertTrue(
            PlaybackFallbackPolicy.classifyPlaybackFailure(
                errorCode = PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR
            ).contains("DRM", ignoreCase = true)
        )
        assertTrue(
            PlaybackFallbackPolicy.classifyPlaybackFailure(
                errorCode = PlaybackException.ERROR_CODE_IO_NO_PERMISSION
            ).contains("Permission denied", ignoreCase = true)
        )
        assertTrue(
            PlaybackFallbackPolicy.classifyPlaybackFailure(
                errorCode = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
            ).contains("decoder", ignoreCase = true)
        )
        assertTrue(
            PlaybackFallbackPolicy.classifyPlaybackFailure(
                errorCode = PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                hasPlayitMarker = true
            ).contains("PLAYit", ignoreCase = true)
        )
        assertTrue(
            PlaybackFallbackPolicy.classifyPlaybackFailure(
                errorCode = PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
            ).contains("corrupted", ignoreCase = true)
        )
    }
}
