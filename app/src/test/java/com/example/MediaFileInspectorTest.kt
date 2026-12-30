package com.example

import com.example.player.MediaFileInspector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaFileInspectorTest {

    private fun asciiBytes(text: String): ByteArray = text.toByteArray(Charsets.ISO_8859_1)

    @Test
    fun detectsEmptyAndTextErrorResponses() {
        assertEquals("Empty", MediaFileInspector.detectContainerFromBytes(ByteArray(0), 0))

        val html = asciiBytes("   <!DOCTYPE html><html><body>403 Forbidden</body></html>")
        assertEquals("HTML", MediaFileInspector.detectContainerFromBytes(html, html.size))

        val xml = asciiBytes("<?xml version=\"1.0\"?><Error><Code>AccessDenied</Code></Error>")
        assertEquals("XML", MediaFileInspector.detectContainerFromBytes(xml, xml.size))

        val jsonErr = asciiBytes("{\"error\":\"Link expired\"}")
        assertEquals("JSON", MediaFileInspector.detectContainerFromBytes(jsonErr, jsonErr.size))

        val hls = asciiBytes("#EXTM3U\n#EXT-X-VERSION:3\n")
        assertEquals("HLS", MediaFileInspector.detectContainerFromBytes(hls, hls.size))
    }

    @Test
    fun detectsStaticImagesDisguisedAsVideo() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        assertEquals("JPEG", MediaFileInspector.detectContainerFromBytes(jpeg, jpeg.size))

        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        assertEquals("PNG", MediaFileInspector.detectContainerFromBytes(png, png.size))

        val gif = asciiBytes("GIF89a......")
        assertEquals("GIF", MediaFileInspector.detectContainerFromBytes(gif, gif.size))

        val webp = asciiBytes("RIFF1234WEBP")
        assertEquals("WEBP", MediaFileInspector.detectContainerFromBytes(webp, webp.size))
    }

    @Test
    fun detectsAllCommonVideoAndAudioContainers() {
        val mp4 = byteArrayOf(0, 0, 0, 0x18) + asciiBytes("ftypisom")
        assertEquals("MP4", MediaFileInspector.detectContainerFromBytes(mp4, mp4.size))

        val mov = byteArrayOf(0, 0, 0, 0x14) + asciiBytes("ftypqt  ")
        assertEquals("MOV", MediaFileInspector.detectContainerFromBytes(mov, mov.size))

        val gpp = byteArrayOf(0, 0, 0, 0x14) + asciiBytes("ftyp3gp4")
        assertEquals("3GP", MediaFileInspector.detectContainerFromBytes(gpp, gpp.size))

        val m4v = byteArrayOf(0, 0, 0, 0x14) + asciiBytes("ftypM4V ")
        assertEquals("M4V", MediaFileInspector.detectContainerFromBytes(m4v, m4v.size))

        val mkv = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + asciiBytes("matroska")
        assertEquals("MKV", MediaFileInspector.detectContainerFromBytes(mkv, mkv.size))

        val webm = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + asciiBytes("....webm")
        assertEquals("WebM", MediaFileInspector.detectContainerFromBytes(webm, webm.size))

        val avi = asciiBytes("RIFF\u0000\u0000\u0000\u0000AVI LIST")
        assertEquals("AVI", MediaFileInspector.detectContainerFromBytes(avi, avi.size))

        val flv = byteArrayOf('F'.code.toByte(), 'L'.code.toByte(), 'V'.code.toByte(), 1, 5)
        assertEquals("FLV", MediaFileInspector.detectContainerFromBytes(flv, flv.size))

        val wmv = byteArrayOf(0x30, 0x26, 0xB2.toByte(), 0x75, 0x8E.toByte(), 0x66)
        assertEquals("WMV/ASF", MediaFileInspector.detectContainerFromBytes(wmv, wmv.size))

        val ts = ByteArray(377)
        ts[0] = 0x47
        ts[188] = 0x47
        ts[376] = 0x47
        assertEquals("MPEG-TS", MediaFileInspector.detectContainerFromBytes(ts, ts.size))

        val offsetTs = ByteArray(600)
        offsetTs[24] = 0x47
        offsetTs[24 + 188] = 0x47
        offsetTs[24 + 376] = 0x47
        assertEquals("MPEG-TS", MediaFileInspector.detectContainerFromBytes(offsetTs, offsetTs.size))

        val mpegPs = byteArrayOf(0x00, 0x00, 0x01, 0xBA.toByte(), 0x44, 0x00)
        assertEquals("MPEG-PS", MediaFileInspector.detectContainerFromBytes(mpegPs, mpegPs.size))

        val rmvb = asciiBytes(".RMF\u0000\u0000\u0000\u0012")
        assertEquals("RMVB", MediaFileInspector.detectContainerFromBytes(rmvb, rmvb.size))

        val ogv = asciiBytes("OggS\u0000\u0002....theora")
        assertEquals("OGV", MediaFileInspector.detectContainerFromBytes(ogv, ogv.size))

        val ogg = asciiBytes("OggS\u0000")
        assertEquals("OGG", MediaFileInspector.detectContainerFromBytes(ogg, ogg.size))

        val mp3 = asciiBytes("ID3\u0004")
        assertEquals("MP3", MediaFileInspector.detectContainerFromBytes(mp3, mp3.size))

        val flac = asciiBytes("fLaC\u0000")
        assertEquals("FLAC", MediaFileInspector.detectContainerFromBytes(flac, flac.size))

        val wav = asciiBytes("RIFF\u0000\u0000\u0000\u0000WAVE")
        assertEquals("WAV", MediaFileInspector.detectContainerFromBytes(wav, wav.size))

        val unknown = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        assertEquals("Unknown", MediaFileInspector.detectContainerFromBytes(unknown, unknown.size))
    }

    @Test
    fun detectsPlayitWrapperMarkers() {
        val marker1 = asciiBytes("....visit www.playit.app for all format support...")
        assertTrue(MediaFileInspector.containsPlayitMarker(marker1, marker1.size))

        val marker2 = asciiBytes("encoded with PLAYit Player wrapper")
        assertTrue(MediaFileInspector.containsPlayitMarker(marker2, marker2.size))

        val marker3 = asciiBytes("flag: playit_encrypted=true")
        assertTrue(MediaFileInspector.containsPlayitMarker(marker3, marker3.size))

        val clean = asciiBytes("ftypisom...Lavf60.16.100...standard h264 stream")
        assertFalse(MediaFileInspector.containsPlayitMarker(clean, clean.size))

        assertFalse(MediaFileInspector.containsPlayitMarker(ByteArray(0), 0))
    }

    @Test
    fun formatsAvcAndHevcCodecProfiles() {
        assertEquals(
            "Baseline",
            MediaFileInspector.formatProfileLabel("video/avc", android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
        )
        assertEquals(
            "Main",
            MediaFileInspector.formatProfileLabel("video/avc", android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileMain)
        )
        assertEquals(
            "High",
            MediaFileInspector.formatProfileLabel("video/avc", android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
        )
        assertEquals(
            "High 10-bit",
            MediaFileInspector.formatProfileLabel("video/avc", android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10)
        )
        assertEquals(
            "Main 8-bit",
            MediaFileInspector.formatProfileLabel("video/hevc", android.media.MediaCodecInfo.CodecProfileLevel.HEVCProfileMain)
        )
        assertEquals(
            "Main 10-bit",
            MediaFileInspector.formatProfileLabel("video/hevc", android.media.MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
        )
        assertEquals(
            "HDR10",
            MediaFileInspector.formatProfileLabel("video/hevc", android.media.MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10)
        )
        assertEquals("", MediaFileInspector.formatProfileLabel("video/avc", -1))
    }
}
