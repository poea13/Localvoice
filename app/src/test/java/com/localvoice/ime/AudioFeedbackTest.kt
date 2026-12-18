package com.localvoice.ime

import com.localvoice.ime.audio.PcmAudioRecorder
import com.localvoice.ime.audio.VoiceCuePlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

class AudioFeedbackTest {

    @Test
    fun computeAudioVisualFrame_silenceIsZero() {
        val silence = ShortArray(480)
        val frame = PcmAudioRecorder.computeAudioVisualFrame(silence, silence.size)
        assertEquals(0f, frame.level, 0.001f)
        assertEquals(0f, frame.low, 0.001f)
        assertEquals(0f, frame.mid, 0.001f)
        assertEquals(0f, frame.high, 0.001f)
    }

    @Test
    fun computeAudioVisualFrame_distinguishesLowAndHighFrequencies() {
        val sampleRate = PcmAudioRecorder.SAMPLE_RATE
        val lowWave = ShortArray(480) { i ->
            (sin(2.0 * PI * 300.0 * i / sampleRate) * 12000.0).roundToInt().toShort()
        }
        val lowFrame = PcmAudioRecorder.computeAudioVisualFrame(lowWave, lowWave.size)
        assertTrue("Expected noticeable level for 300Hz", lowFrame.level > 0.3f)
        assertTrue("Expected low > high for 300Hz", lowFrame.low > lowFrame.high)

        val highWave = ShortArray(480) { i ->
            (sin(2.0 * PI * 2500.0 * i / sampleRate) * 12000.0).roundToInt().toShort()
        }
        val highFrame = PcmAudioRecorder.computeAudioVisualFrame(highWave, highWave.size)
        assertTrue("Expected noticeable level for 2500Hz", highFrame.level > 0.3f)
        assertTrue("Expected high > low for 2500Hz", highFrame.high > highFrame.low)
    }

    @Test
    fun generateGeminiChimePcm_hasSmoothEdgesAndValidAmplitude() {
        val pcm = VoiceCuePlayer.generateGeminiChimePcm(
            notes = listOf(
                VoiceCuePlayer.ChimeNote(0, 344.0, 349.23, 8, 135, 0.44f, 0.55f),
                VoiceCuePlayer.ChimeNote(36, 518.0, 523.25, 8, 130, 0.48f, 0.70f),
                VoiceCuePlayer.ChimeNote(72, 652.0, 659.25, 9, 125, 0.50f, 0.85f),
                VoiceCuePlayer.ChimeNote(102, 868.0, 880.00, 10, 115, 0.46f, 1.00f)
            ),
            totalDurationMs = 230,
            sampleRate = VoiceCuePlayer.CUE_SAMPLE_RATE,
            gain = 0.78f
        )
        assertTrue("Chime PCM should be > 10000 samples at 48kHz", pcm.size > 10000)
        assertTrue("Start edge should fade from ~0", abs(pcm.first().toInt()) < 50)
        assertTrue("End edge should fade to ~0", abs(pcm.last().toInt()) < 50)
        val maxAbs = pcm.maxOf { abs(it.toInt()) }
        assertTrue("Peak should be rich and within Int16 bounds", maxAbs in 12000..31000)
    }

    @Test
    fun computeCompensatedTrackVolume_attenuatesLoudAlarmAndBoostsQuietAlarm() {
        val vMax = VoiceCuePlayer.computeCompensatedTrackVolume(15, 15)
        val vMid = VoiceCuePlayer.computeCompensatedTrackVolume(11, 15)
        val vLow = VoiceCuePlayer.computeCompensatedTrackVolume(1, 15)

        assertEquals(0.26f, vMax, 0.01f)
        assertTrue("Mid-high stream volume should attenuate moderately", vMid in 0.30f..0.42f)
        assertTrue("Lower stream volume should receive higher compensation", vMid > vMax)
        assertEquals(1.0f, vLow, 0.001f)
    }
}
