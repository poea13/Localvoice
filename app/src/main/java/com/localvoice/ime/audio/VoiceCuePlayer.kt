package com.localvoice.ime.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 零外部音频资源依赖的轻量提示音合成播放器：
 * 负责开始/停止/取消录音的清脆提示音，遵循系统响铃模式并在后台线程非阻塞播放。
 */
class VoiceCuePlayer(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "LocalVoiceCuePlayer").apply { isDaemon = true }
    }
    private val activeTrack = AtomicReference<AudioTrack?>(null)

    private val startCuePcm by lazy {
        generateDualTonePcm(
            sampleRate = CUE_SAMPLE_RATE,
            freq1 = 587.33,
            dur1Ms = 38,
            freq2 = 880.0,
            dur2Ms = 42,
            gain = 0.26f
        )
    }

    private val stopCuePcm by lazy {
        generateDualTonePcm(
            sampleRate = CUE_SAMPLE_RATE,
            freq1 = 783.99,
            dur1Ms = 38,
            freq2 = 523.25,
            dur2Ms = 44,
            gain = 0.24f
        )
    }

    private val cancelCuePcm by lazy {
        generateDualTonePcm(
            sampleRate = CUE_SAMPLE_RATE,
            freq1 = 392.0,
            dur1Ms = 36,
            freq2 = 261.63,
            dur2Ms = 44,
            gain = 0.22f
        )
    }

    fun playStart(enabled: Boolean): Boolean = playCue(enabled, startCuePcm)

    fun playStop(enabled: Boolean): Boolean = playCue(enabled, stopCuePcm)

    fun playCancel(enabled: Boolean): Boolean = playCue(enabled, cancelCuePcm)

    private fun playCue(enabled: Boolean, pcm: ShortArray): Boolean {
        if (!enabled) return false
        val mode = audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        if (mode != AudioManager.RINGER_MODE_NORMAL) return false
        if (executor.isShutdown) return false

        executor.execute {
            playPcmSync(pcm)
        }
        return true
    }

    private fun playPcmSync(pcm: ShortArray) {
        if (pcm.isEmpty()) return
        releaseActiveTrack()
        val byteLen = pcm.size * 2
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(CUE_SAMPLE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(byteLen)
                .build()
        } catch (_: Exception) {
            null
        } ?: return

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            try {
                track.release()
            } catch (_: Exception) {
            }
            return
        }

        try {
            track.write(pcm, 0, pcm.size)
            activeTrack.set(track)
            track.play()
        } catch (_: Exception) {
            activeTrack.compareAndSet(track, null)
            try {
                track.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun releaseActiveTrack() {
        val old = activeTrack.getAndSet(null) ?: return
        try {
            if (old.playState == AudioTrack.PLAYSTATE_PLAYING) {
                old.stop()
            }
        } catch (_: Exception) {
        }
        try {
            old.release()
        } catch (_: Exception) {
        }
    }

    fun release() {
        releaseActiveTrack()
        executor.shutdownNow()
    }

    companion object {
        const val CUE_SAMPLE_RATE = 24000

        /**
         * 合成双音阶提示音（基频 + 轻柔二次谐波 + Hann 淡入淡出包络，消除启停爆音）。
         */
        fun generateDualTonePcm(
            sampleRate: Int,
            freq1: Double,
            dur1Ms: Int,
            freq2: Double,
            dur2Ms: Int,
            gain: Float
        ): ShortArray {
            val n1 = ((sampleRate.toLong() * dur1Ms.coerceAtLeast(1)) / 1000L).toInt().coerceAtLeast(1)
            val gap = ((sampleRate.toLong() * 8L) / 1000L).toInt().coerceAtLeast(1)
            val n2 = ((sampleRate.toLong() * dur2Ms.coerceAtLeast(1)) / 1000L).toInt().coerceAtLeast(1)
            val out = ShortArray(n1 + gap + n2)

            writeToneSegment(out, 0, n1, sampleRate, freq1, gain)
            writeToneSegment(out, n1 + gap, n2, sampleRate, freq2, gain)
            return out
        }

        private fun writeToneSegment(
            dst: ShortArray,
            offset: Int,
            count: Int,
            sampleRate: Int,
            freqHz: Double,
            gain: Float
        ) {
            if (count <= 1) return
            val clampedGain = gain.coerceIn(0f, 0.9f)
            val fadeSamples = (count / 4).coerceAtLeast(1)
            for (i in 0 until count) {
                val t = i.toDouble() / sampleRate.toDouble()
                val rawWave = sin(2.0 * PI * freqHz * t) * 0.85 +
                    sin(2.0 * PI * freqHz * 2.0 * t) * 0.15

                val env = when {
                    i < fadeSamples -> 0.5 * (1.0 - cos(PI * i / fadeSamples.toDouble()))
                    i >= count - fadeSamples -> {
                        val rem = count - 1 - i
                        0.5 * (1.0 - cos(PI * rem / fadeSamples.toDouble()))
                    }
                    else -> 1.0
                }
                val sample = (rawWave * env * clampedGain * 32767.0)
                    .roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                dst[offset + i] = sample.toShort()
            }
        }
    }
}
