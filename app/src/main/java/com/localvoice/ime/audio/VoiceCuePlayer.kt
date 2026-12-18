package com.localvoice.ime.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 零外部音频资源依赖的轻量提示音合成播放器：
 * 优先使用独立于媒体/系统/铃声/静音的 USAGE_ALARM 通道（不可归零，若异常 <= 0 则回落 USAGE_ASSISTANCE_ACCESSIBILITY），
 * 并结合自适应音量补偿与 48kHz MODE_STREAM 播放，确保关闭媒体和系统声音时依然柔和清晰可闻。
 */
class VoiceCuePlayer(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "LocalVoiceCuePlayer").apply { isDaemon = true }
    }
    private val activeTrack = AtomicReference<AudioTrack?>(null)
    private val cueSequence = AtomicLong(0L)

    private val startCuePcm by lazy {
        generateDualTonePcm(
            sampleRate = CUE_SAMPLE_RATE,
            freq1 = 587.33,
            dur1Ms = 50,
            freq2 = 880.0,
            dur2Ms = 55,
            gain = 0.72f
        )
    }

    private val stopCuePcm by lazy {
        generateDualTonePcm(
            sampleRate = CUE_SAMPLE_RATE,
            freq1 = 783.99,
            dur1Ms = 48,
            freq2 = 523.25,
            dur2Ms = 55,
            gain = 0.66f
        )
    }

    private val cancelCuePcm by lazy {
        generateDualTonePcm(
            sampleRate = CUE_SAMPLE_RATE,
            freq1 = 392.0,
            dur1Ms = 45,
            freq2 = 261.63,
            dur2Ms = 55,
            gain = 0.58f
        )
    }

    fun playStart(enabled: Boolean): Boolean = playCue(enabled, startCuePcm)

    fun playStop(enabled: Boolean): Boolean = playCue(enabled, stopCuePcm)

    fun playCancel(enabled: Boolean): Boolean = playCue(enabled, cancelCuePcm)

    private fun playCue(enabled: Boolean, pcm: ShortArray): Boolean {
        if (!enabled || executor.isShutdown) return false

        val seq = cueSequence.incrementAndGet()
        executor.execute {
            if (cueSequence.get() == seq) {
                playPcmSync(pcm, seq)
            }
        }
        return true
    }

    private fun resolveChannelAndVolume(): Pair<Int, Float> {
        val am = audioManager ?: return AudioAttributes.USAGE_ALARM to 0.35f
        val alarmVol = try {
            am.getStreamVolume(AudioManager.STREAM_ALARM)
        } catch (_: Exception) {
            1
        }
        val alarmMax = try {
            am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        } catch (_: Exception) {
            15
        }
        if (alarmVol > 0) {
            return AudioAttributes.USAGE_ALARM to computeCompensatedTrackVolume(alarmVol, alarmMax)
        }

        val accVol = try {
            am.getStreamVolume(AudioManager.STREAM_ACCESSIBILITY)
        } catch (_: Exception) {
            1
        }
        val accMax = try {
            am.getStreamMaxVolume(AudioManager.STREAM_ACCESSIBILITY)
        } catch (_: Exception) {
            15
        }
        return AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY to computeCompensatedTrackVolume(accVol, accMax)
    }

    private fun playPcmSync(pcm: ShortArray, seq: Long) {
        if (pcm.isEmpty()) return
        releaseActiveTrack()

        val (usage, trackVolume) = resolveChannelAndVolume()
        val minBuf = AudioTrack.getMinBufferSize(
            CUE_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)
        val bufferSize = maxOf(minBuf, 4096)

        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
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
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufferSize)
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

        activeTrack.set(track)
        try {
            track.setVolume(trackVolume)
            track.play()
            track.write(pcm, 0, pcm.size)
            val tail = ShortArray(CUE_SAMPLE_RATE / 20) // 50ms silence tail
            track.write(tail, 0, tail.size)

            val totalMs = ((pcm.size + tail.size) * 1000L) / CUE_SAMPLE_RATE
            val deadline = System.currentTimeMillis() + totalMs + 25L
            while (System.currentTimeMillis() < deadline && cueSequence.get() == seq) {
                Thread.sleep(15L)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: Exception) {
        } finally {
            activeTrack.compareAndSet(track, null)
            try {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.stop()
                }
            } catch (_: Exception) {
            }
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
                old.pause()
                old.flush()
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
        cueSequence.incrementAndGet()
        releaseActiveTrack()
        executor.shutdownNow()
    }

    companion object {
        const val CUE_SAMPLE_RATE = 48000

        /**
         * 根据当前通道音量计算反向补偿音轨增益：高音量时衰减保持柔和克制，低音量时适当抬升确保听清。
         */
        fun computeCompensatedTrackVolume(streamVol: Int, maxVol: Int): Float {
            val safeMax = maxVol.coerceAtLeast(1).toFloat()
            val ratio = (streamVol.coerceAtLeast(1) / safeMax).coerceIn(0.08f, 1f)
            return (0.26f / ratio).coerceIn(0.20f, 1.0f)
        }

        /**
         * 合成双音阶提示音（基频 + 轻柔二次/三次谐波 + Hann 淡入淡出包络，消除启停爆音）。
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
            val gap = ((sampleRate.toLong() * 10L) / 1000L).toInt().coerceAtLeast(1)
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
                val rawWave = sin(2.0 * PI * freqHz * t) * 0.78 +
                    sin(2.0 * PI * freqHz * 2.0 * t) * 0.16 +
                    sin(2.0 * PI * freqHz * 3.0 * t) * 0.06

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
