package com.localvoice.ime

import com.localvoice.ime.audio.WavEncoder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavEncoderTest {

    @Test
    fun pcm16ToWav_writesValidRiffHeaderAndPayload() {
        val pcm = shortArrayOf(0, 1000, -1000, 32767, -32768)
        val wav = WavEncoder.pcm16ToWav(pcm, sampleRate = 16000)

        assertEquals(44 + pcm.size * 2, wav.size)
        assertEquals("RIFF", String(wav.copyOfRange(0, 4), Charsets.US_ASCII))
        assertEquals("WAVE", String(wav.copyOfRange(8, 12), Charsets.US_ASCII))
        assertEquals("fmt ", String(wav.copyOfRange(12, 16), Charsets.US_ASCII))
        assertEquals("data", String(wav.copyOfRange(36, 40), Charsets.US_ASCII))

        val bb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + pcm.size * 2, bb.getInt(4))
        assertEquals(16, bb.getInt(16))
        assertEquals(1.toShort(), bb.getShort(20)) // PCM
        assertEquals(1.toShort(), bb.getShort(22)) // Mono
        assertEquals(16000, bb.getInt(24))
        assertEquals(32000, bb.getInt(28)) // ByteRate
        assertEquals(16.toShort(), bb.getShort(34))
        assertEquals(pcm.size * 2, bb.getInt(40))

        assertEquals(1000.toShort(), bb.getShort(46))
        assertEquals((-1000).toShort(), bb.getShort(48))
    }

    @Test
    fun pcm16ToFloatArray_normalizesToUnitRange() {
        val pcm = shortArrayOf(0, 16384, -32768)
        val floats = WavEncoder.pcm16ToFloatArray(pcm)
        assertArrayEquals(floatArrayOf(0.0f, 0.5f, -1.0f), floats, 1e-5f)
    }
}
