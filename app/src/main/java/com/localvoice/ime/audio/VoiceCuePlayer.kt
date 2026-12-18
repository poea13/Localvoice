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
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

/**
 * 零外部音频资源依赖的轻量提示音合成播放器：
 * 使用 Gemini Live 同款温暖和弦水晶渐变音效（复音叠入 + 连续相位微滑音 + 空间微混响），
 * 通过独立音频通道（USAGE_ALARM，异常时回落 USAGE_ASSISTANCE_ACCESSIBILITY）+ 自适应音量补偿播放，
 * 关闭媒体和系统声音时依然柔和清晰可闻。
 */
class VoiceCuePlayer(context: Context) {

    data class ChimeNote(
        val startMs: Int,
        val startFreqHz: Double,
        val endFreqHz: Double,
        val attackMs: Int,
        val decayMs: Int,
        val weight: Float,
        val shimmer: Float
    )

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "LocalVoiceCuePlayer").apply { isDaemon = true }
    }
    private val activeTrack = AtomicReference<AudioTrack?>(null)
    private val cueSequence = AtomicLong(0L)

    // 按住/开始：重叠上行大九和弦水晶绽放 (F4 -> C5 -> E5 -> A5, 230ms)
    private val startCuePcm by lazy {
        generateGeminiChimePcm(
            notes = listOf(
                ChimeNote(0, 344.0, 349.23, attackMs = 8, decayMs = 135, weight = 0.44f, shimmer = 0.55f),
                ChimeNote(36, 518.0, 523.25, attackMs = 8, decayMs = 130, weight = 0.48f, shimmer = 0.70f),
                ChimeNote(72, 652.0, 659.25, attackMs = 9, decayMs = 125, weight = 0.50f, shimmer = 0.85f),
                ChimeNote(102, 868.0, 880.00, attackMs = 10, decayMs = 115, weight = 0.46f, shimmer = 1.00f)
            ),
            totalDurationMs = 230,
            sampleRate = CUE_SAMPLE_RATE,
            gain = 0.78f
        )
    }

    // 松开/完成：温和下行解决和弦 (G5 -> E5 -> C5 + C4, 205ms)
    private val stopCuePcm by lazy {
        generateGeminiChimePcm(
            notes = listOf(
                ChimeNote(0, 790.0, 783.99, attackMs = 8, decayMs = 115, weight = 0.44f, shimmer = 0.80f),
                ChimeNote(42, 665.0, 659.25, attackMs = 8, decayMs = 115, weight = 0.48f, shimmer = 0.70f),
                ChimeNote(80, 530.0, 523.25, attackMs = 10, decayMs = 120, weight = 0.52f, shimmer = 0.55f),
                ChimeNote(80, 261.63, 261.63, attackMs = 12, decayMs = 120, weight = 0.34f, shimmer = 0.25f)
            ),
            totalDurationMs = 205,
            sampleRate = CUE_SAMPLE_RATE,
            gain = 0.72f
        )
    }

    // 上滑取消：低沉轻落双音 (175ms)
    private val cancelCuePcm by lazy {
        generateGeminiChimePcm(
            notes = listOf(
                ChimeNote(0, 392.0, 370.0, attackMs = 8, decayMs = 95, weight = 0.48f, shimmer = 0.40f),
                ChimeNote(48, 311.13, 293.66, attackMs = 10, decayMs = 105, weight = 0.50f, shimmer = 0.30f)
            ),
            totalDurationMs = 175,
            sampleRate = CUE_SAMPLE_RATE,
            gain = 0.62f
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
         * 合成 Gemini Live 风格复音水晶和弦提示音：
         * 连续相位微滑音 + 快速衰减水晶泛音 + 双抽头低通空间微混响 + tanh 软饱和防削波。
         */
        fun generateGeminiChimePcm(
            notes: List<ChimeNote>,
            totalDurationMs: Int,
            sampleRate: Int = CUE_SAMPLE_RATE,
            gain: Float = 0.78f
        ): ShortArray {
            val totalSamples = ((sampleRate.toLong() * totalDurationMs.coerceAtLeast(20)) / 1000L).toInt().coerceAtLeast(1)
            val dry = DoubleArray(totalSamples)

            for (note in notes) {
                val startSample = ((note.startMs.toLong() * sampleRate) / 1000L).toInt().coerceIn(0, totalSamples)
                if (startSample >= totalSamples) continue
                val attackSamples = ((note.attackMs.toLong() * sampleRate) / 1000L).toInt().coerceAtLeast(1)
                val decaySec = (note.decayMs.coerceAtLeast(1) / 1000.0)
                val shimmerDecaySec = (decaySec * 0.45).coerceAtLeast(0.01)

                var phase = 0.0
                for (i in startSample until totalSamples) {
                    val localSample = i - startSample
                    val localT = localSample.toDouble() / sampleRate.toDouble()
                    val instFreq = note.endFreqHz + (note.startFreqHz - note.endFreqHz) * exp(-localT / 0.025)
                    phase += 2.0 * PI * instFreq / sampleRate.toDouble()

                    val attEnv = if (localSample < attackSamples) {
                        0.5 * (1.0 - cos(PI * localSample / attackSamples.toDouble()))
                    } else {
                        1.0
                    }
                    val decEnv = exp(-localT / decaySec)
                    val harmEnv = exp(-localT / shimmerDecaySec)

                    val fundamental = sin(phase) * decEnv
                    val harmonics = (sin(2.0 * phase) * (note.shimmer * 0.22) +
                        sin(3.0 * phase) * (note.shimmer * 0.08)) * harmEnv
                    dry[i] += note.weight * attEnv * (fundamental + harmonics)
                }
            }

            // 轻柔双抽头低通微混响 (+28ms * 0.20, +56ms * 0.10)
            val tap1 = ((sampleRate.toLong() * 28L) / 1000L).toInt().coerceAtLeast(1)
            val tap2 = ((sampleRate.toLong() * 56L) / 1000L).toInt().coerceAtLeast(1)
            val wet = DoubleArray(totalSamples)
            var lp = 0.0
            for (i in 0 until totalSamples) {
                var reflection = 0.0
                if (i >= tap1) reflection += dry[i - tap1] * 0.20
                if (i >= tap2) reflection += dry[i - tap2] * 0.10
                lp += 0.35 * (reflection - lp)
                wet[i] = dry[i] + lp
            }

            val fadeInSamples = ((sampleRate.toLong() * 3L) / 1000L).toInt().coerceAtLeast(1)
            val fadeOutSamples = ((sampleRate.toLong() * 18L) / 1000L).toInt().coerceAtLeast(1)
            val clampedGain = gain.coerceIn(0f, 1.0f).toDouble()
            val out = ShortArray(totalSamples)

            for (i in 0 until totalSamples) {
                var env = 1.0
                if (i < fadeInSamples) {
                    env *= 0.5 * (1.0 - cos(PI * i / fadeInSamples.toDouble()))
                }
                if (i >= totalSamples - fadeOutSamples) {
                    val rem = totalSamples - 1 - i
                    env *= 0.5 * (1.0 - cos(PI * rem / fadeOutSamples.toDouble()))
                }
                val shaped = tanh(wet[i] * clampedGain * 0.95) * env
                out[i] = (shaped * 32767.0)
                    .roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
            }
            return out
        }
    }
}
