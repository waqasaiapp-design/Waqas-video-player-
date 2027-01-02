package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.editor.EditorAspectRatio
import com.example.editor.EditorExportEngine
import com.example.editor.EditorFilterPreset
import com.example.editor.EditorMath
import com.example.editor.EditorOverlayText
import com.example.editor.EditorSticker
import com.example.editor.PhotoEditState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EditorEngineTest {

    @Test
    fun editorMath_clampsTrimFormatsTimestampsAndCalculatesEvenCanvasSizes() {
        assertEquals("00:05.3", EditorMath.formatTimestamp(5_340L))
        assertEquals("02:15.0", EditorMath.formatTimestamp(135_000L))
        assertEquals("1:01:02", EditorMath.formatTimestamp(3_662_000L))

        val (s1, e1) = EditorMath.clampTrimRange(-100L, 999_000L, 10_000L)
        assertEquals(0L, s1)
        assertEquals(10_000L, e1)

        val (s2, e2) = EditorMath.clampTrimRange(9_800L, 9_900L, 10_000L, minDurationMs = 500L)
        assertEquals(9_500L, s2)
        assertEquals(10_000L, e2)

        val (w916, h916) = EditorMath.computeCanvasSize(1920, 1080, EditorAspectRatio.REELS_9_16, maxDimension = 1280)
        assertEquals(0, w916 % 2)
        assertEquals(0, h916 % 2)
        assertTrue(h916 > w916)
        assertTrue(h916 <= 1280)

        val (w11, h11) = EditorMath.computeCanvasSize(1600, 900, EditorAspectRatio.SQUARE_1_1, maxDimension = 1080)
        assertEquals(w11, h11)
        assertEquals(1080, w11)

        assertEquals(270, EditorMath.normalizeRotation(-90))
        assertEquals(90, EditorMath.normalizeRotation(450))
        assertEquals(5_000L, EditorMath.effectiveSpeedAdjustedDurationMs(10_000L, 2.0f))
        assertEquals(20_000L, EditorMath.effectiveSpeedAdjustedDurationMs(10_000L, 0.5f))
    }

    @Test
    fun colorMatrix_producesNeutralIdentityForOriginalAndDesaturatedForBW() {
        val identity = EditorMath.buildColorMatrixValues(
            filter = EditorFilterPreset.ORIGINAL,
            brightness = 0f,
            contrast = 1f,
            saturation = 1f
        )
        assertEquals(20, identity.size)
        assertEquals(1f, identity[0], 0.001f)
        assertEquals(1f, identity[6], 0.001f)
        assertEquals(1f, identity[12], 0.001f)
        assertEquals(0f, identity[4], 0.001f)

        val bw = EditorMath.buildColorMatrixValues(
            filter = EditorFilterPreset.BW,
            brightness = 0f,
            contrast = 1f,
            saturation = 1f
        )
        // Grayscale weights produce equal R/G/B contribution across channels
        assertTrue(bw[0] > 0f && bw[1] > 0f && bw[2] > 0f)
    }

    @Test
    fun photoEditor_rendersRealEditedBitmapWithRatioRotationFilterTextAndStickers() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = EditorExportEngine(context)
        val source = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(255, 80, 40))
        }
        val state = PhotoEditState(
            aspectRatio = EditorAspectRatio.SQUARE_1_1,
            canvasColorArgb = 0xFF000000L,
            framePaddingFraction = 0.05f,
            filter = EditorFilterPreset.BW,
            brightness = 0.05f,
            contrast = 1.15f,
            rotationDegrees = 90,
            flipHorizontal = true,
            textOverlay = EditorOverlayText(text = "WAQAS", showPillBackground = true),
            stickers = listOf(EditorSticker(id = "s1", emoji = "🔥"))
        )
        val output = engine.renderEditedPhotoBitmap(source, state, maxOutputSize = 512)
        try {
            assertEquals(output.width, output.height)
            assertTrue(output.width <= 512)
            assertTrue(output.width > 0)
            // Center pixel must now be grayscale (R == G == B) because BW filter was applied!
            val centerPixel = output.getPixel(output.width / 2, output.height / 2)
            assertEquals(Color.red(centerPixel), Color.green(centerPixel))
            assertEquals(Color.green(centerPixel), Color.blue(centerPixel))
            // Corner pixel inside canvas border matches canvas black
            val corner = output.getPixel(2, 2)
            assertEquals(0, Color.red(corner))
            assertEquals(0, Color.green(corner))
            assertEquals(0, Color.blue(corner))
        } finally {
            output.recycle()
            source.recycle()
        }
    }
}
