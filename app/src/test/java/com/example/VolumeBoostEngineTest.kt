package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.SettingsDataStore
import com.example.player.VolumeBoostEngine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VolumeBoostEngineTest {

    @Test
    fun clampBoostPercent_enforcesBounds() {
        assertEquals(100, VolumeBoostEngine.clampBoostPercent(-20))
        assertEquals(100, VolumeBoostEngine.clampBoostPercent(0))
        assertEquals(100, VolumeBoostEngine.clampBoostPercent(99))
        assertEquals(100, VolumeBoostEngine.clampBoostPercent(100))
        assertEquals(135, VolumeBoostEngine.clampBoostPercent(135))
        assertEquals(200, VolumeBoostEngine.clampBoostPercent(200))
        assertEquals(200, VolumeBoostEngine.clampBoostPercent(250))
        assertEquals(200, VolumeBoostEngine.clampBoostPercent(999))
    }

    @Test
    fun quickLevelsAndConstants_matchSpecification() {
        assertEquals(100, VolumeBoostEngine.MIN_BOOST_PERCENT)
        assertEquals(200, VolumeBoostEngine.MAX_BOOST_PERCENT)
        assertEquals(5, VolumeBoostEngine.STEP_PERCENT)
        assertEquals(listOf(100, 125, 150, 175, 200), VolumeBoostEngine.QUICK_LEVELS)
    }

    @Test
    fun computeGainMillibels_followsLogarithmicCurveAndSoftKneeCap() {
        // With DynamicsProcessing limiter enabled
        assertEquals(0, VolumeBoostEngine.computeGainMillibels(80, limiterActive = true))
        assertEquals(0, VolumeBoostEngine.computeGainMillibels(100, limiterActive = true))
        assertEquals(194, VolumeBoostEngine.computeGainMillibels(125, limiterActive = true))
        assertEquals(352, VolumeBoostEngine.computeGainMillibels(150, limiterActive = true))
        assertEquals(486, VolumeBoostEngine.computeGainMillibels(175, limiterActive = true))
        assertEquals(602, VolumeBoostEngine.computeGainMillibels(200, limiterActive = true))
        assertEquals(602, VolumeBoostEngine.computeGainMillibels(300, limiterActive = true))

        // Without limiter: capped safely at +550 mB (+5.5 dB) to minimize clipping
        assertEquals(0, VolumeBoostEngine.computeGainMillibels(100, limiterActive = false))
        assertEquals(352, VolumeBoostEngine.computeGainMillibels(150, limiterActive = false))
        assertEquals(486, VolumeBoostEngine.computeGainMillibels(175, limiterActive = false))
        assertEquals(550, VolumeBoostEngine.computeGainMillibels(200, limiterActive = false))
    }

    @Test
    fun computeGainDbLabel_formatsCleanly() {
        assertEquals("0.0 dB", VolumeBoostEngine.computeGainDbLabel(100, limiterActive = true))
        assertEquals("+1.9 dB", VolumeBoostEngine.computeGainDbLabel(125, limiterActive = true))
        assertEquals("+3.5 dB", VolumeBoostEngine.computeGainDbLabel(150, limiterActive = true))
        assertEquals("+4.9 dB", VolumeBoostEngine.computeGainDbLabel(175, limiterActive = true))
        assertEquals("+6.0 dB", VolumeBoostEngine.computeGainDbLabel(200, limiterActive = true))
        assertEquals("+5.5 dB", VolumeBoostEngine.computeGainDbLabel(200, limiterActive = false))
    }

    @Test
    fun engineVolumeMapping_handlesBoostAndMuteCorrectly() {
        // LibVLC native volume: 0 when muted, 100..200 clamped otherwise
        assertEquals(0, VolumeBoostEngine.computeLibVlcVolume(100, isMuted = true))
        assertEquals(0, VolumeBoostEngine.computeLibVlcVolume(200, isMuted = true))
        assertEquals(100, VolumeBoostEngine.computeLibVlcVolume(50, isMuted = false))
        assertEquals(100, VolumeBoostEngine.computeLibVlcVolume(100, isMuted = false))
        assertEquals(150, VolumeBoostEngine.computeLibVlcVolume(150, isMuted = false))
        assertEquals(200, VolumeBoostEngine.computeLibVlcVolume(200, isMuted = false))
        assertEquals(200, VolumeBoostEngine.computeLibVlcVolume(275, isMuted = false))

        // Media3 ExoPlayer linear volume: 0f muted, 1f unmuted (boost handled by LoudnessEnhancer)
        assertEquals(0f, VolumeBoostEngine.computeExoVolume(isMuted = true), 0.0001f)
        assertEquals(1f, VolumeBoostEngine.computeExoVolume(isMuted = false), 0.0001f)
    }

    @Test
    fun settingsDataStore_persistsBoostLevelAndGestureToggleAndClamps() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsDataStore(context)

        // Default values
        val initial = store.settingsFlow.first()
        assertEquals(100, initial.volumeBoostPercent)
        assertTrue(initial.volumeBoostGestureEnabled)

        // Save 175%
        store.setVolumeBoostPercent(175)
        assertEquals(175, store.settingsFlow.first().volumeBoostPercent)

        // Out-of-range high clamped to 200
        store.setVolumeBoostPercent(320)
        assertEquals(200, store.settingsFlow.first().volumeBoostPercent)

        // Out-of-range low clamped to 100
        store.setVolumeBoostPercent(40)
        assertEquals(100, store.settingsFlow.first().volumeBoostPercent)

        // Toggle gesture preference off and back on
        store.setVolumeBoostGestureEnabled(false)
        assertFalse(store.settingsFlow.first().volumeBoostGestureEnabled)
        store.setVolumeBoostGestureEnabled(true)
        assertTrue(store.settingsFlow.first().volumeBoostGestureEnabled)
    }
}
