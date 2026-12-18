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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 零外部音频资源依赖的轻量提示音合成播放器：
 * 提炼温暖丝绒电子垫音色指纹（220–400Hz 低中频暖音域、100ms 呼吸渐入、微失谐双声部与两级 950Hz 暖低通），
 * 搭配原创 Dmaj9/A -> D5/A 和弦走向，通过独立音频通道 + 轻柔自适应音量播放。
 */
class VoiceCuePlayer(context: Context) {

    data class ChimeNote(
        val startMs: Int,
        val startFreqHz: Double,
        val endFreqHz: Double,
        val attackMs: Int,
        val decayMs: Int,
        val weight: Float,
        val shimmer: Float = 1.0f
    )

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "LocalVoiceCuePlayer").apply { isDaemon = true }
    }
    private val activeTrack = AtomicReference<AudioTrack?>(null)
    private val cueSequence = AtomicLong(0L)

    // 按住/开始：原创温暖开放和弦 Dmaj9/A 轻柔呼吸浮起 (340ms)
    private val startCuePcm by lazy {
        generateGeminiChimePcm(
            notes = listOf(
                ChimeNote(0, 220.00, 220.00, attackMs = 95, decayMs = 160, weight = 0.78f, shimmer = 1.0f),
                ChimeNote(10, 293.66, 293.66, attackMs = 100, decayMs = 155, weight = 0.62f, shimmer = 1.0f),
                ChimeNote(25, 329.63, 329.63, attackMs = 105, decayMs = 165, weight = 0.85f, shimmer = 1.0f),
                ChimeNote(45, 364.00, 369.99, attackMs = 105, decayMs = 150, weight = 0.42f, shimmer = 1.0f)
            ),
            totalDurationMs = 340,
            sampleRate = CUE_SAMPLE_RATE,
            gain = 0.30f
        )
    }

    // 松开/完成：原创温暖归位和弦 D5/A 轻柔呼气落定 (300ms)
    private val stopCuePcm by lazy {
        generateGeminiChimePcm(
            notes = listOf(
                ChimeNote(0, 293.66, 293.66, attackMs = 95, decayMs = 145, weight = 0.88f, shimmer = 0.9f),
                ChimeNote(0, 220.00, 220.00, attackMs = 100, decayMs = 145, weight = 0.82f, shimmer = 0.9f),
                ChimeNote(0, 329.63, 293.66, attackMs = 85, decayMs = 120, weight = 0.32f, shimmer = 0.8f)
            ),
            totalDurationMs = 300,
            sampleRate = CUE_SAMPLE_RATE,
            gain = 0.28f
        )
    }

    // 上滑取消：低柔收敛和弦 (240ms)
    private val cancelCuePcm by lazy {
        generateGeminiChimePcm(
            notes = listOf(
                ChimeNote(0, 196.00, 196.00, attackMs = 80, decayMs = 115, weight = 0.85f, shimmer = 0.7f),
                ChimeNote(0, 246.94, 220.00, attackMs = 80, decayMs = 110, weight = 0.55f, shimmer = 0.7f)
            ),
            totalDurationMs = 240,
            sampleRate = CUE_SAMPLE_RATE,
            gain = 0.24f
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
        val am = audioManager ?: return AudioAttributes.USAGE_ALARM to 0.26f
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
         * 根据当前通道音量计算亲密轻柔档自适应音轨增益。
         */
        fun computeCompensatedTrackVolume(streamVol: Int, maxVol: Int): Float {
            val safeMax = maxVol.coerceAtLeast(1).toFloat()
            val ratio = (streamVol.coerceAtLeast(1) / safeMax).coerceIn(0.08f, 1f)
            return (0.18f / ratio).coerceIn(0.14f, 0.85f)
        }

        /**
         * 合成丝绒暖垫和弦提示音（Warm Velvet Pad）：
         * 连续相位滑音（85ms）+ 微失谐双声部（+0.45Hz * 0.22）+ 基频与 6% 二/三次空灵泛音
         * + 100ms 呼吸渐入 + 极轻空间延音（+24ms * 0.12）+ 两级级联暖声低通（alpha=0.12）。
         */
        fun generateGeminiChimePcm(
            notes: List<ChimeNote>,
            totalDurationMs: Int,
            sampleRate: Int = CUE_SAMPLE_RATE,
            gain: Float = 0.30f
        ): ShortArray {
            val totalSamples = ((sampleRate.toLong() * totalDurationMs.coerceAtLeast(20)) / 1000L).toInt().coerceAtLeast(1)
            val dry = DoubleArray(totalSamples)

            for (note in notes) {
                val startSample = ((note.startMs.toLong() * sampleRate) / 1000L).toInt().coerceIn(0, totalSamples)
                if (startSample >= totalSamples) continue
                val attackSamples = ((note.attackMs.toLong() * sampleRate) / 1000L).toInt().coerceAtLeast(1)
                val decaySec = (note.decayMs.coerceAtLeast(1) / 1000.0)
                val harmDecaySec = (decaySec * 0.55).coerceAtLeast(0.02)

                var phase = 0.0
                var detunePhase = 0.0
                for (i in startSample until totalSamples) {
                    val localSample = i - startSample
                    val localT = localSample.toDouble() / sampleRate.toDouble()
                    val instFreq = note.endFreqHz + (note.startFreqHz - note.endFreqHz) * exp(-localT / 0.085)
                    phase += 2.0 * PI * instFreq / sampleRate.toDouble()
                    detunePhase += 2.0 * PI * (instFreq + 0.45) / sampleRate.toDouble()

                    val attEnv = if (localSample < attackSamples) {
                        0.5 * (1.0 - cos(PI * localSample / attackSamples.toDouble()))
                    } else {
                        1.0
                    }
                    val decEnv = exp(-localT / decaySec)
                    val harmEnv = exp(-localT / harmDecaySec)

                    val warmCore = (sin(phase) + sin(detunePhase) * 0.22) / 1.22
                    val airyHarmonics = (sin(2.0 * phase) * 0.06 + sin(3.0 * phase) * 0.06) *
                        note.shimmer * harmEnv
                    dry[i] += note.weight * attEnv * (warmCore * decEnv + airyHarmonics)
                }
            }

            var peak = 0.0
            for (v in dry) {
                val a = abs(v)
                if (a > peak) peak = a
            }
            val norm = maxOf(1.0, peak)

            val tap1 = ((sampleRate.toLong() * 24L) / 1000L).toInt().coerceAtLeast(1)
            val fadeInSamples = ((sampleRate.toLong() * 12L) / 1000L).toInt().coerceAtLeast(1)
            val fadeOutSamples = ((sampleRate.toLong() * 45L) / 1000L).toInt().coerceAtLeast(1)
            val clampedGain = gain.coerceIn(0f, 1.0f).toDouble()

            val out = ShortArray(totalSamples)
            var lp1 = 0.0
            var lp2 = 0.0
            for (i in 0 until totalSamples) {
                var sampleSum = dry[i] / norm
                if (i >= tap1) sampleSum += (dry[i - tap1] / norm) * 0.12

                // 两级级联暖声低通滤波 (~950Hz 柔和滚降)
                lp1 += 0.12 * (sampleSum - lp1)
                lp2 += 0.12 * (lp1 - lp2)

                var env = 1.0
                if (i < fadeInSamples) {
                    env *= 0.5 * (1.0 - cos(PI * i / fadeInSamples.toDouble()))
                }
                if (i >= totalSamples - fadeOutSamples) {
                    val rem = totalSamples - 1 - i
                    env *= 0.5 * (1.0 - cos(PI * rem / fadeOutSamples.toDouble()))
                }
                val finalSample = (lp2 * clampedGain * env).coerceIn(-1.0, 1.0)
                out[i] = (finalSample * 32767.0)
                    .roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
            }
            return out
        }
    }
}
