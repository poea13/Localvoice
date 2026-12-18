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
import kotlin.math.sqrt

class PcmAudioRecorder {

    companion object {
        const val SAMPLE_RATE = 16000
        const val MAX_DURATION_MS = 60_000L
        private const val MIN_SAMPLES = 3200 // 200ms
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
        onError: (String) -> Unit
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
            val readBuf = ShortArray(1600) // 100ms chunks
            var autoStopTriggered = false
            try {
                while (isActive && isRecordingFlag.get()) {
                    val read = recorder.read(readBuf, 0, readBuf.size)
                    if (read > 0) {
                        appendSamples(readBuf, read)
                        val rms = computeNormalizedRms(readBuf, read)
                        val elapsed = System.currentTimeMillis() - startTimeMs
                        withContext(Dispatchers.Main) {
                            if (isRecordingFlag.get()) {
                                onLevel(rms)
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
        synchronized(samplesLock) {
            val needed = sampleCount + count
            if (needed > samplesBuffer.size) {
                val newCap = maxOf(samplesBuffer.size * 2, needed + SAMPLE_RATE * 5)
                samplesBuffer = samplesBuffer.copyOf(newCap)
            }
            System.arraycopy(chunk, 0, samplesBuffer, sampleCount, count)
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

    private fun computeNormalizedRms(buf: ShortArray, len: Int): Float {
        if (len <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until len) {
            val v = buf[i].toDouble() / 32768.0
            sumSq += v * v
        }
        val rms = sqrt(sumSq / len).toFloat()
        // Boost speech dynamic range slightly for smooth UI visualization
        return (rms * 4.5f).coerceIn(0f, 1f)
    }
}
