package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.view.SurfaceView
import android.view.TextureView
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.example.player.VideoScreenshotSaver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VideoScreenshotSaverTest {

    @Test
    fun buildScreenshotFileName_sanitizesTitleAndFormatsPosition() {
        val name = VideoScreenshotSaver.buildScreenshotFileName(
            title = "Payitaht: Episode 01/HD?.mp4",
            positionMs = 125_000L,
            timestampMs = 1_700_000_000_000L
        )
        assertTrue(name.startsWith("WAQAS_"))
        assertTrue(name.contains("_02m05s_"))
        assertTrue(name.endsWith(".png"))
        assertTrue(!name.contains('/'))
        assertTrue(!name.contains('?'))
        assertTrue(!name.contains(':'))
    }

    @Test
    fun buildScreenshotFileName_handlesBlankTitleAndNegativePosition() {
        val name = VideoScreenshotSaver.buildScreenshotFileName(
            title = "   ",
            positionMs = -5_000L,
            timestampMs = 1_700_000_000_000L
        )
        assertTrue(name.startsWith("WAQAS_video_00m00s_"))
        assertTrue(name.endsWith(".png"))
    }

    @Test
    fun findTextureAndSurfaceViews_locateNestedVideoSurfaces() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = FrameLayout(context)
        val inner = FrameLayout(context)
        val textureView = TextureView(context)
        val surfaceView = SurfaceView(context)
        inner.addView(textureView)
        inner.addView(surfaceView)
        root.addView(inner)

        assertSame(textureView, VideoScreenshotSaver.findTextureView(root))
        assertSame(surfaceView, VideoScreenshotSaver.findSurfaceView(root))
        assertNull(VideoScreenshotSaver.findTextureView(surfaceView))
        assertNull(VideoScreenshotSaver.findSurfaceView(textureView))
    }

    @Test
    fun saveBitmapToPictures_savesValidPngToWaqasScreenshotsFolder() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bitmap = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.CYAN)

        val result = VideoScreenshotSaver.saveBitmapToPictures(
            context = context,
            bitmap = bitmap,
            fileName = "WAQAS_test_frame_00m01s.png"
        )
        bitmap.recycle()

        assertTrue("Expected save success, got: ${result.exceptionOrNull()}", result.isSuccess)
        val saved = result.getOrNull()
        assertNotNull(saved)
        assertEquals(64, saved!!.width)
        assertEquals(36, saved.height)
        assertTrue(saved.fileName.endsWith(".png"))
        assertTrue(
            "Expected path to include ${VideoScreenshotSaver.SCREENSHOT_SUBFOLDER}, got: ${saved.displayPath}",
            saved.displayPath.contains(VideoScreenshotSaver.SCREENSHOT_SUBFOLDER)
        )
        if (saved.uriString.startsWith("file://")) {
            val f = File(saved.displayPath)
            assertTrue(f.exists() && f.length() > 0L)
        }
    }
}
