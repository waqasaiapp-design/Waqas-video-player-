package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppSettings
import com.example.data.PlaybackEngine
import com.example.data.PlayerUiState
import com.example.data.SettingsDataStore
import com.example.data.formatDuration
import com.example.player.PlaybackFallbackPolicy
import com.example.player.SeekGestureMath
import com.example.player.SeekGestureMath.DragAxis
import com.example.player.SeekGestureMath.SkipDurationOption
import com.example.player.SeekGestureMath.TapRegion
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SeekSystemTest {

    // 1. Horizontal swipe right moves forward smoothly anchored to drag start
    @Test
    fun swipeRight_movesForwardAnchoredToDragStart() {
        val calc = SeekGestureMath.calculateSwipeSeekTarget(
            dragStartPosMs = 60_000L,
            durationMs = 600_000L, // 10 min -> 120s range
            accumulatedDragPx = 270f, // 25% of 1080px -> +30s
            screenWidthPx = 1080f
        )
        assertEquals(90_000L, calc.targetMs)
        assertEquals(30_000L, calc.deltaMs)
        assertEquals(0.15f, calc.fraction, 0.001f)
        assertEquals("+30s", SeekGestureMath.formatSeekDelta(calc.deltaMs))
    }

    // 2. Horizontal swipe left moves backward and clamps cleanly at 0:00
    @Test
    fun swipeLeft_movesBackwardAndClampsAtZero() {
        val normal = SeekGestureMath.calculateSwipeSeekTarget(
            dragStartPosMs = 120_000L,
            durationMs = 600_000L,
            accumulatedDragPx = -540f, // -50% -> -60s
            screenWidthPx = 1080f
        )
        assertEquals(60_000L, normal.targetMs)
        assertEquals(-60_000L, normal.deltaMs)
        assertEquals("-1:00", SeekGestureMath.formatSeekDelta(normal.deltaMs))

        val clamped = SeekGestureMath.calculateSwipeSeekTarget(
            dragStartPosMs = 10_000L,
            durationMs = 600_000L,
            accumulatedDragPx = -540f,
            screenWidthPx = 1080f
        )
        assertEquals(0L, clamped.targetMs)
        assertEquals(-10_000L, clamped.deltaMs)
    }

    // 3. Double-tap right region classifies correctly and stacks cumulative skip (5/10/15/30s)
    @Test
    fun doubleTapRight_classifiesAndStacksCumulativeSkip() {
        assertEquals(TapRegion.RIGHT_FORWARD, SeekGestureMath.classifyDoubleTapRegion(900f, 1080f))
        assertEquals(TapRegion.RIGHT_FORWARD, SeekGestureMath.classifyDoubleTapRegion(714f, 1080f))

        assertEquals(10, SeekGestureMath.calculateCumulativeDoubleTapSeconds(0, 10, true))
        assertEquals(20, SeekGestureMath.calculateCumulativeDoubleTapSeconds(10, 10, true))
        assertEquals(30, SeekGestureMath.calculateCumulativeDoubleTapSeconds(20, 10, true))

        // Reset on direction reversal
        assertEquals(15, SeekGestureMath.calculateCumulativeDoubleTapSeconds(-15, 15, true))

        // Supported skip intervals
        assertEquals(SkipDurationOption.SEC_5, SkipDurationOption.fromSeconds(5))
        assertEquals(SkipDurationOption.SEC_10, SkipDurationOption.fromSeconds(10))
        assertEquals(SkipDurationOption.SEC_15, SkipDurationOption.fromSeconds(15))
        assertEquals(SkipDurationOption.SEC_30, SkipDurationOption.fromSeconds(30))
        assertEquals(SkipDurationOption.SEC_10, SkipDurationOption.fromSeconds(99))
    }

    // 4. Double-tap left region classifies correctly and stacks cumulative rewind
    @Test
    fun doubleTapLeft_classifiesAndStacksCumulativeRewind() {
        assertEquals(TapRegion.LEFT_REWIND, SeekGestureMath.classifyDoubleTapRegion(100f, 1080f))
        assertEquals(TapRegion.LEFT_REWIND, SeekGestureMath.classifyDoubleTapRegion(360f, 1080f))

        assertEquals(-10, SeekGestureMath.calculateCumulativeDoubleTapSeconds(0, 10, false))
        assertEquals(-20, SeekGestureMath.calculateCumulativeDoubleTapSeconds(-10, 10, false))
        assertEquals(-30, SeekGestureMath.calculateCumulativeDoubleTapSeconds(-20, 10, false))
        assertEquals(-5, SeekGestureMath.calculateCumulativeDoubleTapSeconds(15, 5, false))
    }

    // 5. Center double-tap classifies as Play/Pause
    @Test
    fun doubleTapCenter_classifiesPlayPauseRegion() {
        assertEquals(TapRegion.CENTER_PLAY_PAUSE, SeekGestureMath.classifyDoubleTapRegion(540f, 1080f))
        assertEquals(TapRegion.CENTER_PLAY_PAUSE, SeekGestureMath.classifyDoubleTapRegion(400f, 1080f))
        assertEquals(TapRegion.CENTER_PLAY_PAUSE, SeekGestureMath.classifyDoubleTapRegion(700f, 1080f))
    }

    // 6. Seek preview updates continuously without jitter across multi-step drag
    @Test
    fun seekPreview_updatesContinuouslyWithoutDrift() {
        val duration = 1_200_000L // 20 min
        val start = 300_000L // 5:00
        val step1 = SeekGestureMath.calculateSwipeSeekTarget(start, duration, 108f, 1080f) // +12s
        val step2 = SeekGestureMath.calculateSwipeSeekTarget(start, duration, 216f, 1080f) // +24s
        val step3 = SeekGestureMath.calculateSwipeSeekTarget(start, duration, 54f, 1080f)  // +6s

        assertEquals(312_000L, step1.targetMs)
        assertEquals("+12s", SeekGestureMath.formatSeekDelta(step1.deltaMs))
        assertEquals("05:12", formatDuration(step1.targetMs))

        assertEquals(324_000L, step2.targetMs)
        assertEquals("+24s", SeekGestureMath.formatSeekDelta(step2.deltaMs))

        // Dragging back left accurately reverses relative to start
        assertEquals(306_000L, step3.targetMs)
        assertEquals("+6s", SeekGestureMath.formatSeekDelta(step3.deltaMs))
    }

    // 7. Timeline seek bar clamping and end-of-file safety margin prevent accidental skip-to-next
    @Test
    fun seekBarClamping_protectsEndMarginAndZeroFloor() {
        assertEquals(599_850L, SeekGestureMath.safeSeekMax(600_000L))
        assertEquals(1_500L, SeekGestureMath.safeSeekMax(1_500L))
        assertEquals(599_850L, SeekGestureMath.clampSeekTarget(650_000L, 600_000L, isSeekable = true))
        assertEquals(0L, SeekGestureMath.clampSeekTarget(-5_000L, 600_000L, isSeekable = true))
        assertNull(SeekGestureMath.clampSeekTarget(30_000L, 600_000L, isSeekable = false))
    }

    // 8. Brightness & volume vertical gestures never conflict with horizontal seek & honor toggles
    @Test
    fun axisLock_preventsVerticalAndHorizontalConflictAndHonorsToggles() {
        // Horizontal drag -> HORIZONTAL_SEEK
        assertEquals(
            DragAxis.HORIZONTAL_SEEK,
            SeekGestureMath.classifyDragAxis(totalDx = 80f, totalDy = 12f, startX = 200f, screenWidthPx = 1080f)
        )
        // Left vertical drag -> BRIGHTNESS
        assertEquals(
            DragAxis.VERTICAL_LEFT_BRIGHTNESS,
            SeekGestureMath.classifyDragAxis(totalDx = 8f, totalDy = -90f, startX = 200f, screenWidthPx = 1080f)
        )
        // Right vertical drag -> VOLUME
        assertEquals(
            DragAxis.VERTICAL_RIGHT_VOLUME,
            SeekGestureMath.classifyDragAxis(totalDx = 8f, totalDy = -90f, startX = 850f, screenWidthPx = 1080f)
        )
        // Below touch slop -> NONE
        assertEquals(
            DragAxis.NONE,
            SeekGestureMath.classifyDragAxis(totalDx = 10f, totalDy = 8f, startX = 500f, screenWidthPx = 1080f)
        )
        // Independent disables
        assertEquals(
            DragAxis.NONE,
            SeekGestureMath.classifyDragAxis(
                totalDx = 80f, totalDy = 0f, startX = 200f, screenWidthPx = 1080f,
                horizontalSeekEnabled = false
            )
        )
        assertEquals(
            DragAxis.NONE,
            SeekGestureMath.classifyDragAxis(
                totalDx = 0f, totalDy = -80f, startX = 200f, screenWidthPx = 1080f,
                brightnessEnabled = false
            )
        )
        assertEquals(
            DragAxis.NONE,
            SeekGestureMath.classifyDragAxis(
                totalDx = 0f, totalDy = -80f, startX = 850f, screenWidthPx = 1080f,
                volumeEnabled = false
            )
        )
    }

    // 9. Media3 seek guard prevents bouncing back to previous position or 0:00
    @Test
    fun seekGuard_blocksStaleMedia3TicksAndAcceptsSettledPosition() {
        val now = 10_000L
        val guardUntil = now + 950L
        // User scrubbing -> always block engine tick
        assertFalse(
            SeekGestureMath.shouldAcceptEnginePositionTick(
                reportedPosMs = 5_000L,
                guardTargetMs = 120_000L,
                guardUntilMs = 0L,
                nowMs = now,
                isUserScrubbing = true
            )
        )
        // Immediately after seeking to 120s, stale tick at 5s or 0s is rejected
        assertFalse(
            SeekGestureMath.shouldAcceptEnginePositionTick(
                reportedPosMs = 0L,
                guardTargetMs = 120_000L,
                guardUntilMs = guardUntil,
                nowMs = now + 150L,
                isUserScrubbing = false
            )
        )
        assertFalse(
            SeekGestureMath.shouldAcceptEnginePositionTick(
                reportedPosMs = 30_000L,
                guardTargetMs = 120_000L,
                guardUntilMs = guardUntil,
                nowMs = now + 200L,
                isUserScrubbing = false
            )
        )
        // Keyframe-snapped tick within tolerance (2.5s) is accepted
        assertTrue(
            SeekGestureMath.shouldAcceptEnginePositionTick(
                reportedPosMs = 118_500L,
                guardTargetMs = 120_000L,
                guardUntilMs = guardUntil,
                nowMs = now + 250L,
                isUserScrubbing = false
            )
        )
        // After guard expires, engine ticks are accepted normally
        assertTrue(
            SeekGestureMath.shouldAcceptEnginePositionTick(
                reportedPosMs = 125_000L,
                guardTargetMs = 120_000L,
                guardUntilMs = guardUntil,
                nowMs = guardUntil + 10L,
                isUserScrubbing = false
            )
        )
    }

    // 10. LibVLC non-seekable streams reject seek target cleanly while seekable updates state
    @Test
    fun libVlcSeekablePolicy_respectsNonSeekableAndPreservesDefaults() {
        val defaultState = PlayerUiState()
        assertTrue(defaultState.isSeekable)
        assertEquals(0L, defaultState.bufferedPositionMs)

        // Non-seekable live stream must return null target
        assertNull(SeekGestureMath.clampSeekTarget(45_000L, durationMs = 0L, isSeekable = false))
        // Seekable VOD with unknown length still allows safe non-negative clamp
        assertEquals(45_000L, SeekGestureMath.clampSeekTarget(45_000L, durationMs = 0L, isSeekable = true))
    }

    // 11. Adaptive swipe range scales cleanly for short and long videos
    @Test
    fun adaptiveSwipeRange_scalesForShortMediumAndLongVideos() {
        assertEquals(30_000L, SeekGestureMath.fullScreenSwipeRangeMs(30_000L))
        assertEquals(60_000L, SeekGestureMath.fullScreenSwipeRangeMs(90_000L))
        assertEquals(60_000L, SeekGestureMath.fullScreenSwipeRangeMs(120_000L))
        assertEquals(120_000L, SeekGestureMath.fullScreenSwipeRangeMs(900_000L))
        assertEquals(180_000L, SeekGestureMath.fullScreenSwipeRangeMs(7_200_000L)) // 2h movie

        // Short 40s video: full swipe moves at most 40s (clamped safely)
        val shortCalc = SeekGestureMath.calculateSwipeSeekTarget(0L, 40_000L, 1080f, 1080f)
        assertEquals(39_850L, shortCalc.targetMs)

        // 2-hour movie: half-screen swipe right moves +90s (1:30)
        val longCalc = SeekGestureMath.calculateSwipeSeekTarget(3_600_000L, 7_200_000L, 540f, 1080f)
        assertEquals(3_690_000L, longCalc.targetMs)
        assertEquals("+1:30", SeekGestureMath.formatSeekDelta(longCalc.deltaMs))
    }

    // 12. Format compatibility & mime handling across MP4/MKV/AVI/HLS/DASH + DataStore persistence
    @Test
    fun multiFormatCompatibilityAndGestureSettingsPersistence() = runTest {
        // Verify local MP4/MKV/AVI/FLV don't receive forced mime overrides that break container probing
        listOf("video/mp4", "video/x-matroska", "video/x-msvideo", "video/x-flv").forEach { mime ->
            assertNull(PlaybackFallbackPolicy.resolveMedia3MimeTypeOverride(mime, "content"))
        }
        // Adaptive streams keep exact normalized mime type
        assertEquals(
            "application/x-mpegurl",
            PlaybackFallbackPolicy.resolveMedia3MimeTypeOverride("application/x-mpegURL", "https")
        )

        val defaults = AppSettings()
        assertTrue(defaults.horizontalSeekGestureEnabled)
        assertTrue(defaults.brightnessGestureEnabled)
        assertTrue(defaults.volumeGestureEnabled)
        assertTrue(defaults.doubleTapSeekGestureEnabled)
        assertTrue(defaults.doubleTapCenterPlayPauseEnabled)
        assertTrue(defaults.pinchZoomGestureEnabled)
        assertFalse(defaults.twoFingerSpeedGestureEnabled)
        assertEquals(10, defaults.doubleTapSkipSeconds)
        assertTrue(defaults.seekPreviewThumbnailEnabled)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsDataStore(context)
        store.setDoubleTapSkipSeconds(15)
        store.setHorizontalSeekGestureEnabled(false)
        store.setTwoFingerSpeedGestureEnabled(true)
        store.setSeekPreviewThumbnailEnabled(false)

        val loaded = store.settingsFlow.first()
        assertEquals(15, loaded.doubleTapSkipSeconds)
        assertFalse(loaded.horizontalSeekGestureEnabled)
        assertTrue(loaded.twoFingerSpeedGestureEnabled)
        assertFalse(loaded.seekPreviewThumbnailEnabled)
        // Restore defaults cleanly for shared test state
        store.setDoubleTapSkipSeconds(10)
        store.setHorizontalSeekGestureEnabled(true)
        store.setTwoFingerSpeedGestureEnabled(false)
        store.setSeekPreviewThumbnailEnabled(true)
    }

    // 13. Portrait & landscape scaling + two-finger speed swipe calculation
    @Test
    fun portraitAndLandscapeScaling_andTwoFingerSpeedBounds() {
        val portrait = SeekGestureMath.calculateSwipeSeekTarget(
            dragStartPosMs = 100_000L,
            durationMs = 600_000L,
            accumulatedDragPx = 540f, // half of 1080px portrait width
            screenWidthPx = 1080f
        )
        val landscape = SeekGestureMath.calculateSwipeSeekTarget(
            dragStartPosMs = 100_000L,
            durationMs = 600_000L,
            accumulatedDragPx = 1200f, // half of 2400px landscape width
            screenWidthPx = 2400f
        )
        assertEquals(portrait.targetMs, landscape.targetMs)
        assertEquals(160_000L, landscape.targetMs)

        // Tap regions remain proportional in landscape
        assertEquals(TapRegion.LEFT_REWIND, SeekGestureMath.classifyDoubleTapRegion(400f, 2400f))
        assertEquals(TapRegion.CENTER_PLAY_PAUSE, SeekGestureMath.classifyDoubleTapRegion(1200f, 2400f))
        assertEquals(TapRegion.RIGHT_FORWARD, SeekGestureMath.classifyDoubleTapRegion(2000f, 2400f))

        // Two-finger vertical speed swipe clamps cleanly to 0.25x..4.0x in 0.05x steps
        val faster = SeekGestureMath.calculateTwoFingerSpeed(1.0f, -300f, 1080f)
        assertTrue(faster > 1.0f && faster <= 4.0f)
        val clampedHigh = SeekGestureMath.calculateTwoFingerSpeed(3.8f, -900f, 1080f)
        assertEquals(4.0f, clampedHigh, 0.001f)
        val clampedLow = SeekGestureMath.calculateTwoFingerSpeed(0.5f, 900f, 1080f)
        assertEquals(0.25f, clampedLow, 0.001f)
        assertNotNull(PlaybackEngine.MEDIA3)
        assertNotNull(PlaybackEngine.LIBVLC)
    }
}
