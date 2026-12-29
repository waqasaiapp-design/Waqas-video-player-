package com.example.player

import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.util.Log
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Real audio amplification & anti-clipping limiter engine for WAQAS VIDEO PLAYER.
 * - Media3 ExoPlayer: Uses Android `LoudnessEnhancer` (100% -> 0 mB up to 200% -> +602 mB)
 *   paired with API 28+ `DynamicsProcessing` soft limiter (threshold -1.5 dB, ratio 8:1)
 *   to prevent harsh speaker clipping and distortion without altering system volume.
 * - LibVLC: Uses LibVLC's native internal audio pre-amp (`mediaPlayer.volume = 0..200`).
 */
class VolumeBoostEngine {

    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var attachedSessionId: Int = 0
    private var limiterActive: Boolean = false

    val isLimiterActive: Boolean
        get() = limiterActive

    fun applyToExoAudioSession(
        audioSessionId: Int,
        boostPercent: Int,
        isMuted: Boolean
    ): Boolean {
        val clamped = clampBoostPercent(boostPercent)
        if (audioSessionId <= 0) {
            releaseAudioEffects()
            return false
        }

        // Re-create effects if audio session changed
        if (audioSessionId != attachedSessionId) {
            releaseAudioEffects()
            attachedSessionId = audioSessionId
        }

        // Disable & release cleanly when muted or reset to normal 100%
        if (isMuted || clamped <= MIN_BOOST_PERCENT) {
            runCatching { loudnessEnhancer?.enabled = false }
            runCatching { dynamicsProcessing?.enabled = false }
            limiterActive = false
            return false
        }

        // Try enabling API 28+ DynamicsProcessing limiter to prevent clipping at high boost levels
        var hasLimiter = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            hasLimiter = runCatching {
                val dp = dynamicsProcessing ?: createSafeLimiter(audioSessionId).also {
                    dynamicsProcessing = it
                }
                dp.enabled = true
                true
            }.onFailure { err ->
                Log.w(TAG, "DynamicsProcessing limiter unavailable: ${err.message}")
                runCatching { dynamicsProcessing?.release() }
                dynamicsProcessing = null
            }.getOrDefault(false)
        }

        val gainMb = computeGainMillibels(clamped, hasLimiter)
        val enhancerApplied = runCatching {
            val le = loudnessEnhancer ?: LoudnessEnhancer(audioSessionId).also {
                loudnessEnhancer = it
            }
            le.setTargetGain(gainMb)
            le.enabled = true
            true
        }.onFailure { err ->
            Log.w(TAG, "LoudnessEnhancer unavailable on session $audioSessionId: ${err.message}")
            runCatching { loudnessEnhancer?.release() }
            loudnessEnhancer = null
        }.getOrDefault(false)

        limiterActive = enhancerApplied && hasLimiter
        return enhancerApplied
    }

    private fun createSafeLimiter(audioSessionId: Int): DynamicsProcessing {
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            /* channelCount = */ 2,
            /* preEqInUse = */ false,
            /* preEqBandCount = */ 0,
            /* mbcInUse = */ false,
            /* mbcBandCount = */ 0,
            /* postEqInUse = */ false,
            /* postEqBandCount = */ 0,
            /* limiterInUse = */ true
        ).build()
        val dp = DynamicsProcessing(0, audioSessionId, config)
        val limiter = DynamicsProcessing.Limiter(
            /* inUse = */ true,
            /* enabled = */ true,
            /* linkGroup = */ 0,
            /* attackTime = */ 2.0f,
            /* releaseTime = */ 60.0f,
            /* ratio = */ 8.0f,
            /* threshold = */ -1.5f,
            /* postGain = */ 0.0f
        )
        dp.setLimiterAllChannelsTo(limiter)
        return dp
    }

    fun releaseAudioEffects() {
        runCatching {
            loudnessEnhancer?.enabled = false
            loudnessEnhancer?.release()
        }
        runCatching {
            dynamicsProcessing?.enabled = false
            dynamicsProcessing?.release()
        }
        loudnessEnhancer = null
        dynamicsProcessing = null
        attachedSessionId = 0
        limiterActive = false
    }

    companion object {
        private const val TAG = "WaqasVolBoost"
        const val MIN_BOOST_PERCENT = 100
        const val MAX_BOOST_PERCENT = 200
        const val STEP_PERCENT = 5
        val QUICK_LEVELS = listOf(100, 125, 150, 175, 200)

        fun clampBoostPercent(percent: Int): Int = percent.coerceIn(MIN_BOOST_PERCENT, MAX_BOOST_PERCENT)

        /**
         * Converts playback boost percentage (100%..200%) to LoudnessEnhancer gain in millibels.
         * - 100% -> 0 mB (no boost)
         * - 125% -> +194 mB (~+1.9 dB)
         * - 150% -> +352 mB (~+3.5 dB)
         * - 175% -> +486 mB (~+4.9 dB)
         * - 200% -> +602 mB (~+6.0 dB) with DynamicsProcessing limiter, or gentle +550 mB cap without limiter.
         */
        fun computeGainMillibels(percent: Int, limiterActive: Boolean = true): Int {
            val clamped = clampBoostPercent(percent)
            if (clamped <= MIN_BOOST_PERCENT) return 0
            val linearGain = clamped / 100.0
            val db = 20.0 * log10(linearGain)
            val rawMb = (db * 100.0).roundToInt()
            // Apply mild soft-knee ceiling when DynamicsProcessing limiter is unavailable
            return if (limiterActive) rawMb else rawMb.coerceAtMost(550)
        }

        fun computeGainDbLabel(percent: Int, limiterActive: Boolean = true): String {
            val mb = computeGainMillibels(percent, limiterActive)
            if (mb == 0) return "0.0 dB"
            return String.format(java.util.Locale.US, "+%.1f dB", mb / 100.0)
        }

        /**
         * Computes LibVLC internal volume (0..200). Never modifies Android system volume.
         */
        fun computeLibVlcVolume(boostPercent: Int, isMuted: Boolean): Int {
            if (isMuted) return 0
            return clampBoostPercent(boostPercent)
        }

        /**
         * Computes Media3 Player linear volume (0f..1f). Boost above 100% is handled via LoudnessEnhancer.
         */
        fun computeExoVolume(isMuted: Boolean): Float = if (isMuted) 0f else 1f
    }
}
