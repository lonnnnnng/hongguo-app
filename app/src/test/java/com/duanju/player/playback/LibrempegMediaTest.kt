package com.duanju.player.playback

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibrempegMediaTest {
    private fun metadata(codec: String, extra: ByteArray) = JSONObject().put("durationUs", 60_000_000)
        .put("tracks", JSONArray().put(JSONObject().put("index", 0).put("codec", codec)
            .put("width", 1920).put("height", 1080).put("rotation", 90).put("sarNum", 2).put("sarDen", 1)
            .put("extra", Base64.getEncoder().encodeToString(extra)))).toString()

    @Test fun bvc2PreservesNalAndDoesNotFeedOpaqueConfigurationToDecoder() {
        val track = LibrempegMedia.parseMetadata(metadata("bvc2", byteArrayOf(1, 2, 3, 4))).tracks.single()
        assertEquals("video/x-bytevc2", track.format.sampleMimeType)
        assertEquals(C.TRACK_TYPE_VIDEO, track.type)
        assertEquals(90, track.format.rotationDegrees)
        assertEquals(2f, track.format.pixelWidthHeightRatio)
        assertTrue(track.format.initializationData.isEmpty())
        val packet = byteArrayOf(0, 0, 0, 2, 17, 18)
        assertSame(packet, LibrempegMedia.annexB(packet, track.nalLength))
    }

    @Test fun hevcConfigurationFromRealContainerPreparesHardwareDecoder() {
        val bytes = javaClass.getResourceAsStream("/media/hevc-cache-fixture.mp4")!!.use { it.readBytes() }
        val type = "hvcC".toByteArray()
        val at = (4 until bytes.size - 4).first { bytes.copyOfRange(it, it + 4).contentEquals(type) }
        val size = java.nio.ByteBuffer.wrap(bytes, at - 4, 4).int
        val extra = bytes.copyOfRange(at + 4, at - 4 + size)
        val track = LibrempegMedia.parseMetadata(metadata("hevc", extra)).tracks.single()
        assertEquals(MimeTypes.VIDEO_H265, track.format.sampleMimeType)
        assertFalse(track.format.initializationData.isEmpty())
        assertEquals(4, track.nalLength)
    }

    @Test fun aacAudioSpecificConfigRemainsAvailableForAudioRenderer() {
        val track = LibrempegMedia.parseMetadata(metadata("aac", byteArrayOf(0x12, 0x10))).tracks.single()
        assertEquals(C.TRACK_TYPE_AUDIO, track.type)
        assertEquals(44100, track.format.sampleRate)
        assertEquals(2, track.format.channelCount)
        assertArrayEquals(byteArrayOf(0x12, 0x10), track.format.initializationData.single())
    }

    @Test fun convertsMultipleNalUnitsAndRejectsTruncation() {
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 17, 18, 0, 0, 0, 1, 19),
            LibrempegMedia.annexB(byteArrayOf(0, 2, 17, 18, 0, 1, 19), 2))
        for (packet in listOf(byteArrayOf(0), byteArrayOf(0, 3, 17), byteArrayOf(0, 0), byteArrayOf(-1, -1))) {
            assertThrows(IOException::class.java) { LibrempegMedia.annexB(packet, 2) }
        }
    }

    @Test fun unsupportedCodecCannotSilentlyBecomeAnAudioOnlySuccess() {
        assertThrows(IOException::class.java) { LibrempegMedia.parseMetadata(metadata("unknown", byteArrayOf())) }
    }
}
