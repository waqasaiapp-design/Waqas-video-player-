package com.example.player

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure, testable seeking & gesture math mirroring MX Player behavior across both
 * Media3 ExoPlayer and LibVLC playback engines.
 */
object SeekGestureMath {

    enum class DragAxis {
        NONE,
        HORIZONTAL_SEEK,
        VERTICAL_LEFT_BRIGHTNESS,
        VERTICAL_RIGHT_VOLUME
    }

    enum class TapRegion {
        LEFT_REWIND,
        CENTER_PLAY_PAUSE,
        RIGHT_FORWARD
    }

    enum class SkipDurationOption(val seconds: Int, val label: String) {
        SEC_5(5, "5s"),
        SEC_10(10, "10s"),
        SEC_15(15, "15s"),
        SEC_30(30, "30s");

        companion object {
            fun fromSeconds(value: Int): SkipDurationOption {
                return entries.firstOrNull { it.seconds == value } ?: SEC_10
            }
        }
    }

    data class SeekPreviewCalc(
        val targetMs: Long,
        val deltaMs: Long,
        val fraction: Float
    )

    /**
     * Adaptive MX Player-style full-screen horizontal drag range:
     * - Short videos (<= 2 min): 60s across screen width for fine precision.
     * - Medium videos (2..30 min): 120s across screen width.
     * - Long videos (> 30 min): 180s across screen width.
     */
    fun fullScreenSwipeRangeMs(durationMs: Long): Long {
        return when {
            durationMs in 1L..120_000L -> minOf(durationMs, 60_000L)
            durationMs <= 1_800_000L -> 120_000L
            else -> 180_000L
        }
    }

    /**
     * Computes target seek timestamp strictly anchored to [dragStartPosMs] so live playback
     * ticks never cause jitter or jump-backs while the finger is moving.
     */
    fun calculateSwipeSeekTarget(
        dragStartPosMs: Long,
        durationMs: Long,
        accumulatedDragPx: Float,
        screenWidthPx: Float
    ): SeekPreviewCalc {
        val safeWidth = screenWidthPx.coerceAtLeast(1f)
        val safeDur = durationMs.coerceAtLeast(0L)
        val rangeMs = fullScreenSwipeRangeMs(safeDur)
        val rawDelta = ((accumulatedDragPx / safeWidth) * rangeMs.toFloat()).toLong()
        val maxTarget = safeSeekMax(safeDur, dragStartPosMs + rawDelta)
        val target = (dragStartPosMs + rawDelta).coerceIn(0L, maxTarget)
        val actualDelta = target - dragStartPosMs
        val fraction = if (safeDur > 0L) {
            (target.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f)
        } else 0f
        return SeekPreviewCalc(targetMs = target, deltaMs = actualDelta, fraction = fraction)
    }

    /**
     * Prevents accidental seeking from vertical gestures and vice versa using dominant-axis
     * hysteresis once the finger moves beyond [slopPx].
     */
    fun classifyDragAxis(
        totalDx: Float,
        totalDy: Float,
        startX: Float,
        screenWidthPx: Float,
        slopPx: Float = 18f,
        horizontalSeekEnabled: Boolean = true,
        brightnessEnabled: Boolean = true,
        volumeEnabled: Boolean = true
    ): DragAxis {
        val adx = abs(totalDx)
        val ady = abs(totalDy)
        if (adx < slopPx && ady < slopPx) return DragAxis.NONE
        return when {
            horizontalSeekEnabled && adx > ady * 1.25f -> DragAxis.HORIZONTAL_SEEK
            ady >= adx * 1.15f -> {
                if (startX < screenWidthPx * 0.5f) {
                    if (brightnessEnabled) DragAxis.VERTICAL_LEFT_BRIGHTNESS else DragAxis.NONE
                } else {
                    if (volumeEnabled) DragAxis.VERTICAL_RIGHT_VOLUME else DragAxis.NONE
                }
            }
            else -> DragAxis.NONE
        }
    }

    fun classifyDoubleTapRegion(tapX: Float, screenWidthPx: Float): TapRegion {
        val safeWidth = screenWidthPx.coerceAtLeast(1f)
        val ratio = tapX / safeWidth
        return when {
            ratio < 0.34f -> TapRegion.LEFT_REWIND
            ratio > 0.66f -> TapRegion.RIGHT_FORWARD
            else -> TapRegion.CENTER_PLAY_PAUSE
        }
    }

    /**
     * Supports stacked MX Player double-tap accumulation (e.g. +10s -> +20s -> +30s).
     * Reversing direction resets the accumulator cleanly to one step.
     */
    fun calculateCumulativeDoubleTapSeconds(
        currentAccumulatedSeconds: Int,
        stepSeconds: Int,
        isForward: Boolean
    ): Int {
        val step = SkipDurationOption.fromSeconds(stepSeconds).seconds
        return if (isForward) {
            if (currentAccumulatedSeconds > 0) currentAccumulatedSeconds + step else step
        } else {
            if (currentAccumulatedSeconds < 0) currentAccumulatedSeconds - step else -step
        }
    }

    fun safeSeekMax(durationMs: Long, fallbackPosMs: Long = 0L): Long {
        if (durationMs <= 0L) return fallbackPosMs.coerceAtLeast(0L)
        // Keep a tiny 150ms safety margin on media > 2s to avoid accidental skip-to-next on drag end.
        return if (durationMs > 2_000L) durationMs - 150L else durationMs
    }

    fun clampSeekTarget(
        targetMs: Long,
        durationMs: Long,
        isSeekable: Boolean
    ): Long? {
        if (!isSeekable) return null
        val max = safeSeekMax(durationMs, targetMs)
        return targetMs.coerceIn(0L, max)
    }

    fun calculateTwoFingerSpeed(
        startSpeed: Float,
        totalDragDeltaY: Float,
        screenHeightPx: Float
    ): Float {
        val safeHeight = screenHeightPx.coerceAtLeast(1f)
        val deltaSpeed = (-totalDragDeltaY / (safeHeight * 0.45f)) * 1.5f
        val raw = (startSpeed + deltaSpeed).coerceIn(0.25f, 4.0f)
        return ((raw * 20f).roundToInt() / 20f).coerceIn(0.25f, 4.0f)
    }

    /**
     * Guards UI timeline position against stale engine ticks emitted immediately after a seek
     * (fixes seek bar jumping back to previous position or 0:00).
     */
    fun shouldAcceptEnginePositionTick(
        reportedPosMs: Long,
        guardTargetMs: Long,
        guardUntilMs: Long,
        nowMs: Long,
        isUserScrubbing: Boolean,
        toleranceMs: Long = 2_500L
    ): Boolean {
        if (isUserScrubbing) return false
        if (guardUntilMs <= 0L || nowMs >= guardUntilMs) return true
        return abs(reportedPosMs - guardTargetMs) <= toleranceMs
    }

    fun formatSeekDelta(deltaMs: Long): String {
        val absSec = abs(deltaMs) / 1000L
        val mins = absSec / 60L
        val secs = absSec % 60L
        val sign = if (deltaMs >= 0L) "+" else "-"
        return if (mins > 0L) {
            String.format("%s%d:%02d", sign, mins, secs)
        } else {
            String.format("%s%ds", sign, secs)
        }
    }
}
