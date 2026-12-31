package com.example

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.data.PlaybackEngine
import com.example.player.MediaFileInspector
import com.example.player.PlaybackFallbackPolicy
import com.example.player.PlayitSmartMuxerHelper
import com.example.player.VideoTrackCandidate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlayitSmartMuxerHelperTest {

    private fun mp4Box(type: String, payload: ByteArray): ByteArray {
        require(type.length == 4)
        val out = ByteBuffer.allocate(8 + payload.size)
        out.putInt(8 + payload.size)
        out.put(type.toByteArray(Charsets.ISO_8859_1))
        out.put(payload)
        return out.array()
    }

    private fun ftypPayload(brand: String = "isom"): ByteArray {
        val out = ByteBuffer.allocate(16)
        out.put(brand.toByteArray(Charsets.ISO_8859_1))
        out.putInt(512)
        out.put("isom".toByteArray(Charsets.ISO_8859_1))
        out.put("mp42".toByteArray(Charsets.ISO_8859_1))
        return out.array()
    }

    @Test
    fun pickBestVideoTrack_beatsSameResolutionStaticDecoyBanner() {
        val decoy = VideoTrackCandidate(
            id = "v0",
            index = 0,
            width = 1280,
            height = 720,
            bitrate = 40_000,
            frameRate = 2f,
            durationMs = 2_700_000L,
            supported = true,
            codecMime = "video/avc"
        )
        val real = VideoTrackCandidate(
            id = "v1",
            index = 1,
            width = 1280,
            height = 720,
            bitrate = 1_400_000,
            frameRate = 30f,
            durationMs = 2_700_000L,
            supported = true,
            codecMime = "video/avc"
        )
        val res = PlayitSmartMuxerHelper.pickBestVideoTrack(listOf(decoy, real))
        assertEquals("v1", res.bestOverall?.id)
        assertEquals("v1", res.bestSupported?.id)
        assertTrue(res.likelyDecoyDetected)
    }

    @Test
    fun pickBestVideoTrack_beatsHigherResolutionLowFpsDecoy() {
        val decoyHd = VideoTrackCandidate(
            id = "v0",
            index = 0,
            width = 1280,
            height = 720,
            bitrate = 30_000,
            frameRate = 1f,
            durationMs = 2_000_000L,
            supported = true
        )
        val realSd = VideoTrackCandidate(
            id = "v1",
            index = 1,
            width = 854,
            height = 480,
            bitrate = 950_000,
            frameRate = 25f,
            durationMs = 2_000_000L,
            supported = true
        )
        val res = PlayitSmartMuxerHelper.pickBestVideoTrack(listOf(decoyHd, realSd))
        assertEquals("v1", res.bestOverall?.id)
        assertEquals("v1", res.bestSupported?.id)
    }

    @Test
    fun pickBestVideoTrack_prefersFullDurationOverShortPromo() {
        val shortPromo = VideoTrackCandidate(
            id = "v0",
            index = 0,
            width = 1280,
            height = 720,
            bitrate = 1_000_000,
            frameRate = 24f,
            durationMs = 10_000L,
            supported = true
        )
        val fullEpisode = VideoTrackCandidate(
            id = "v1",
            index = 1,
            width = 1280,
            height = 720,
            bitrate = 900_000,
            frameRate = 24f,
            durationMs = 2_700_000L,
            supported = true
        )
        val res = PlayitSmartMuxerHelper.pickBestVideoTrack(listOf(shortPromo, fullEpisode))
        assertEquals("v1", res.bestOverall?.id)
        assertTrue(res.likelyDecoyDetected)
    }

    @Test
    fun media3DecoySupportedButRealTrackUnsupported_switchesToLibVlc() {
        val decoy = VideoTrackCandidate(
            id = "v0", index = 0, width = 768, height = 432, bitrate = 35_000, frameRate = 2f, supported = true
        )
        val realHevc10 = VideoTrackCandidate(
            id = "v1", index = 1, width = 1920, height = 1080, bitrate = 2_500_000, frameRate = 30f, supported = false
        )
        val pick = PlayitSmartMuxerHelper.pickBestVideoTrack(listOf(decoy, realHevc10))
        assertEquals("v1", pick.bestOverall?.id)
        assertFalse(pick.bestOverall!!.supported)
        assertEquals("v0", pick.bestSupported?.id)

        val best = pick.bestOverall
        assertNotNull(best)
        val decision = PlaybackFallbackPolicy.decideAfterMedia3Tracks(
            isVideoItem = true,
            isAudioOnlyMode = false,
            manualSelection = false,
            triedVlcHw = false,
            hasVideoGroups = true,
            anyVideoSupported = true,
            hasAudioGroups = true,
            anyAudioSupported = true,
            bestVideoTrackUnsupportedInMedia3 = !best!!.supported
        )
        assertNotNull(decision)
        assertEquals(PlaybackEngine.LIBVLC, decision!!.target)
    }

    @Test
    fun scanFileChannel_detectsCleanMp4WithoutFalsePositives() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "clean_test_${System.nanoTime()}.mp4")
        try {
            val out = ByteArrayOutputStream()
            out.write(mp4Box("ftyp", ftypPayload("isom")))
            out.write(mp4Box("moov", ByteArray(64)))
            out.write(mp4Box("mdat", ByteArray(4096)))
            file.writeBytes(out.toByteArray())

            RandomAccessFile(file, "r").use { raf ->
                val res = PlayitSmartMuxerHelper.scanFileChannelForHiddenContainer(
                    channel = raf.channel,
                    fileSize = file.length(),
                    minEmbeddedBytes = 256L
                )
                assertEquals(1, res.ftypCount)
                assertEquals(1, res.moovCount)
                assertFalse(res.hasProprietaryBox)
                assertFalse(res.hasTrailingData)
                assertNull(res.embeddedContainer)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun scanFileChannel_detectsAndExtractsAppendedSecondaryMp4() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "concat_test_${System.nanoTime()}.mp4")
        var extracted: File? = null
        try {
            val decoy = ByteArrayOutputStream().apply {
                write(mp4Box("ftyp", ftypPayload("mp42")))
                write(mp4Box("moov", ByteArray(32)))
                write(mp4Box("mdat", ByteArray(200)))
            }.toByteArray()
            val realMp4 = ByteArrayOutputStream().apply {
                write(mp4Box("ftyp", ftypPayload("isom")))
                write(mp4Box("moov", ByteArray(64)))
                write(mp4Box("mdat", ByteArray(300_000) { (it % 251).toByte() }))
            }.toByteArray()
            file.writeBytes(decoy + realMp4)

            val match = RandomAccessFile(file, "r").use { raf ->
                val res = PlayitSmartMuxerHelper.scanFileChannelForHiddenContainer(raf.channel, file.length())
                assertEquals(2, res.ftypCount)
                val found = res.embeddedContainer
                assertNotNull(found)
                assertEquals("MP4", found!!.containerType)
                assertEquals(decoy.size.toLong(), found.offset)
                assertEquals(realMp4.size.toLong(), found.length)
                found
            }

            extracted = PlayitSmartMuxerHelper.extractEmbeddedContainer(context, Uri.fromFile(file), match).getOrThrow()
            assertTrue(extracted.exists())
            assertArrayEquals(realMp4, extracted.readBytes())
        } finally {
            extracted?.delete()
            file.delete()
        }
    }

    @Test
    fun scanFileChannel_detectsProprietaryBoxWithEmbeddedMkv() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "plty_mkv_${System.nanoTime()}.mp4")
        try {
            val mkvHeader = byteArrayOf(
                0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x9F.toByte(), 0x42, 0x82.toByte(), 0x88.toByte()
            ) + "matroska".toByteArray(Charsets.ISO_8859_1) + ByteArray(300_000)
            val out = ByteArrayOutputStream().apply {
                write(mp4Box("ftyp", ftypPayload("isom")))
                write(mp4Box("moov", ByteArray(32)))
                write(mp4Box("plty", ByteArray(64) + mkvHeader))
            }
            file.writeBytes(out.toByteArray())

            RandomAccessFile(file, "r").use { raf ->
                val res = PlayitSmartMuxerHelper.scanFileChannelForHiddenContainer(raf.channel, file.length())
                assertTrue(res.hasProprietaryBox)
                assertTrue(res.proprietaryBoxTags.contains("plty"))
                assertNotNull(res.embeddedContainer)
                assertEquals("MKV", res.embeddedContainer!!.containerType)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun containsPlayitMarker_detectsSmartMuxerKeywords() {
        val smart = "metadata: Smart Muxer v2".toByteArray(Charsets.ISO_8859_1)
        assertTrue(MediaFileInspector.containsPlayitMarker(smart, smart.size))
        val compact = "encoder=smartmux-android".toByteArray(Charsets.ISO_8859_1)
        assertTrue(MediaFileInspector.containsPlayitMarker(compact, compact.size))
        val site = "open https://playit.video/get".toByteArray(Charsets.ISO_8859_1)
        assertTrue(MediaFileInspector.containsPlayitMarker(site, site.size))
        val clean = "Lavf60.16.100 standard mp4".toByteArray(Charsets.ISO_8859_1)
        assertFalse(MediaFileInspector.containsPlayitMarker(clean, clean.size))
    }
}
