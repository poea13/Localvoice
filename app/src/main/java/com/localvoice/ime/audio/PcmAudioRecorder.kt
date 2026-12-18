package com.localvoice.ime.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

data class AudioVisualFrame(
    val level: Float,
    val low: Float,
    val mid: Float,
    val high: Float
)

class PcmAudioRecorder {

    companion object {
        const val SAMPLE_RATE = 16000
        const val MAX_DURATION_MS = 60_000L
        private const val MIN_SAMPLES = 3200 // 200ms
        private const val VISUAL_CHUNK_SAMPLES = 480 // 30ms (~33Hz)
        private const val ALPHA_LOW = 0.14f
        private const val ALPHA_MID = 0.48f

        fun computeAudioVisualFrame(buf: ShortArray, len: Int): AudioVisualFrame {
            if (len <= 0) return AudioVisualFrame(0f, 0f, 0f, 0f)
            var sumSqAll = 0.0
            var sumSqLow = 0.0
            var sumSqMid = 0.0
            var sumSqHigh = 0.0
            var lpLow = 0f
            var lpMid = 0f

            for (i in 0 until len) {
                val x = buf[i] / 32768f
                lpLow += ALPHA_LOW * (x - lpLow)
                lpMid += ALPHA_MID * (x - lpMid)
                val bandLow = lpLow
                val bandMid = lpMid - lpLow
                val bandHigh = x - lpMid

                sumSqAll += (x * x).toDouble()
                sumSqLow += (bandLow * bandLow).toDouble()
                sumSqMid += (bandMid * bandMid).toDouble()
                sumSqHigh += (bandHigh * bandHigh).toDouble()
            }

            return AudioVisualFrame(
                level = rmsToVisual(sqrt(sumSqAll / len).toFloat()),
                low = rmsToVisual(sqrt(sumSqLow / len).toFloat()),
                mid = rmsToVisual(sqrt(sumSqMid / len).toFloat()),
                high = rmsToVisual(sqrt(sumSqHigh / len).toFloat())
            )
        }

        private fun rmsToVisual(rms: Float): Float {
            val db = 20f * log10((rms + 1e-6f).toDouble()).toFloat()
            val norm = ((db + 48f) / 38f).coerceIn(0f, 1f)
            return norm.toDouble().pow(0.85).toFloat().coerceIn(0f, 1f)
        }
    }

    private var audioRecord: AudioRecord? = null
    private var captureJob: Job? = null
    private val isRecordingFlag = AtomicBoolean(false)
    private val samplesLock = Any()
    private var samplesBuffer = ShortArray(SAMPLE_RATE * 10)
    private var sampleCount = 0
    private var startTimeMs = 0L

    val isRecording: Boolean
        get() = isRecordingFlag.get()

    @SuppressLint("MissingPermission")
    fun start(
        scope: CoroutineScope,
        onLevel: (Float) -> Unit,
        onElapsedMs: (Long) -> Unit,
        onAutoStopped: (ShortArray) -> Unit,
        onError: (String) -> Unit,
        skipInitialRecordMs: Long = 0L,
        onSpectrum: ((AudioVisualFrame) -> Unit)? = null
    ): Boolean {
        if (isRecordingFlag.get()) return false

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            onError("设备不支持 16kHz 单声道录音")
            return false
        }

        val bufferSize = maxOf(minBuf * 2, SAMPLE_RATE / 2)
        val recorder = createRecorder(bufferSize)
        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder?.release()
            onError("麦克风初始化失败，请检查录音权限")
            return false
        }

        synchronized(samplesLock) {
            samplesBuffer = ShortArray(SAMPLE_RATE * 10)
            sampleCount = 0
        }

        audioRecord = recorder
        startTimeMs = System.currentTimeMillis()
        isRecordingFlag.set(true)

        try {
            recorder.startRecording()
        } catch (e: Exception) {
            isRecordingFlag.set(false)
            recorder.release()
            audioRecord = null
            onError("无法启动录音：${e.message}")
            return false
        }

        captureJob = scope.launch(Dispatchers.IO) {
            val readBuf = ShortArray(VISUAL_CHUNK_SAMPLES) // 30ms chunks
            val skipInitialSamples = ((skipInitialRecordMs.coerceAtLeast(0L) * SAMPLE_RATE) / 1000L).toInt()
            var totalReadSamples = 0
            var autoStopTriggered = false
            try {
                while (isActive && isRecordingFlag.get()) {
                    val read = recorder.read(readBuf, 0, readBuf.size)
                    if (read > 0) {
                        val chunkStart = totalReadSamples
                        totalReadSamples += read
                        val frame = if (chunkStart < skipInitialSamples) {
                            if (totalReadSamples > skipInitialSamples) {
                                val offset = skipInitialSamples - chunkStart
                                val keep = read - offset
                                if (keep > 0) {
                                    appendSamplesRange(readBuf, offset, keep)
                                }
                            }
                            AudioVisualFrame(0f, 0f, 0f, 0f)
                        } else {
                            appendSamples(readBuf, read)
                            computeAudioVisualFrame(readBuf, read)
                        }
                        val elapsed = System.currentTimeMillis() - startTimeMs
                        withContext(Dispatchers.Main) {
                            if (isRecordingFlag.get()) {
                                onLevel(frame.level)
                                onSpectrum?.invoke(frame)
                                onElapsedMs(elapsed)
                            }
                        }
                        if (elapsed >= MAX_DURATION_MS) {
                            autoStopTriggered = true
                            break
                        }
                    } else if (read < 0) {
                        break
                    }
                }
            } finally {
                if (autoStopTriggered && isRecordingFlag.compareAndSet(true, false)) {
                    releaseRecorderQuietly()
                    val captured = snapshotSamples()
                    withContext(Dispatchers.Main) {
                        onAutoStopped(captured)
                    }
                }
            }
        }
        return true
    }

    suspend fun stopAndGetPcm(): ShortArray {
        isRecordingFlag.set(false)
        captureJob?.join()
        captureJob = null
        releaseRecorderQuietly()
        return snapshotSamples()
    }

    fun cancel() {
        isRecordingFlag.set(false)
        captureJob?.cancel()
        captureJob = null
        releaseRecorderQuietly()
        synchronized(samplesLock) {
            samplesBuffer.fill(0)
            sampleCount = 0
        }
    }

    fun hasMinimumSpeech(samples: ShortArray): Boolean = samples.size >= MIN_SAMPLES

    private fun createRecorder(bufferSize: Int): AudioRecord? {
        val sources = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            try {
                val rec = AudioRecord(
                    source,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    return rec
                }
                rec.release()
            } catch (_: SecurityException) {
                return null
            } catch (_: Exception) {
                // try next source
            }
        }
        return null
    }

    private fun appendSamples(chunk: ShortArray, count: Int) {
        appendSamplesRange(chunk, 0, count)
    }

    private fun appendSamplesRange(chunk: ShortArray, offset: Int, count: Int) {
        if (count <= 0) return
        synchronized(samplesLock) {
            val needed = sampleCount + count
            if (needed > samplesBuffer.size) {
                val newCap = maxOf(samplesBuffer.size * 2, needed + SAMPLE_RATE * 5)
                samplesBuffer = samplesBuffer.copyOf(newCap)
            }
            System.arraycopy(chunk, offset, samplesBuffer, sampleCount, count)
            sampleCount += count
        }
    }

    private fun snapshotSamples(): ShortArray {
        synchronized(samplesLock) {
            val result = samplesBuffer.copyOf(sampleCount)
            samplesBuffer.fill(0)
            sampleCount = 0
            return result
        }
    }

    private fun releaseRecorderQuietly() {
        val rec = audioRecord
        audioRecord = null
        if (rec != null) {
            try {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            } catch (_: Exception) {
            }
            try {
                rec.release()
            } catch (_: Exception) {
            }
        }
    }
}
