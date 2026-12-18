package com.localvoice.ime.asr

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.localvoice.ime.audio.PcmAudioRecorder
import com.localvoice.ime.audio.WavEncoder
import com.localvoice.ime.data.AsrProfile
import com.localvoice.ime.data.LocalModelType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 基于 sherpa-onnx 的纯本地离线语音识别引擎，单实例缓存已加载的 Recognizer。
 */
object LocalSherpaAsrEngine {

    private val mutex = Mutex()
    private var cachedKey: String? = null
    private var recognizer: OfflineRecognizer? = null

    private val senseVoiceTagRegex = Regex("<\\|[^|>]+\\|>")

    suspend fun transcribe(
        pcm: ShortArray,
        profile: AsrProfile,
        modelManager: LocalModelManager
    ): Result<String> = withContext(Dispatchers.Default) {
        mutex.withLock {
            try {
                val resolved = modelManager.findModel(profile.useLocalModelType)
                    ?: return@withContext Result.failure(
                        IllegalStateException("尚未就绪本地 ${profile.useLocalModelType.displayName} 模型，请先在设置页下载或导入。")
                    )

                val language = profile.language.trim()
                val cacheKey = "${resolved.type.name}|${resolved.primaryModelPath}|${resolved.secondaryModelPath}|${resolved.tokensPath}|$language"

                if (recognizer == null || cachedKey != cacheKey) {
                    recognizer?.release()
                    recognizer = null
                    cachedKey = null

                    val modelConfig = buildModelConfig(resolved, language)
                    val recConfig = OfflineRecognizerConfig(
                        featConfig = FeatureConfig(
                            sampleRate = PcmAudioRecorder.SAMPLE_RATE,
                            featureDim = 80
                        ),
                        modelConfig = modelConfig,
                        decodingMethod = "greedy_search"
                    )
                    recognizer = OfflineRecognizer(assetManager = null, config = recConfig)
                    cachedKey = cacheKey
                }

                val activeRecognizer = recognizer
                    ?: return@withContext Result.failure(IllegalStateException("本地识别器初始化失败"))

                val floatSamples = WavEncoder.pcm16ToFloatArray(pcm)
                var textResult = ""
                activeRecognizer.createStream().use { stream ->
                    stream.acceptWaveform(floatSamples, PcmAudioRecorder.SAMPLE_RATE)
                    activeRecognizer.decode(stream)
                    textResult = activeRecognizer.getResult(stream).text
                }
                val cleaned = cleanTranscript(textResult)
                Result.success(cleaned)
            } catch (e: Throwable) {
                Result.failure(e)
            }
        }
    }

    suspend fun release() {
        mutex.withLock {
            recognizer?.release()
            recognizer = null
            cachedKey = null
        }
    }

    private fun buildModelConfig(resolved: ResolvedLocalModel, language: String): OfflineModelConfig {
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        return when (resolved.type) {
            LocalModelType.SENSE_VOICE -> OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(
                    model = resolved.primaryModelPath,
                    language = language,
                    useInverseTextNormalization = true
                ),
                tokens = resolved.tokensPath,
                numThreads = threads,
                debug = false,
                provider = "cpu"
            )

            LocalModelType.PARAFORMER -> OfflineModelConfig(
                paraformer = OfflineParaformerModelConfig(
                    model = resolved.primaryModelPath
                ),
                tokens = resolved.tokensPath,
                numThreads = threads,
                debug = false,
                provider = "cpu"
            )

            LocalModelType.WHISPER -> OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = resolved.primaryModelPath,
                    decoder = resolved.secondaryModelPath,
                    language = language.ifBlank { "zh" },
                    task = "transcribe"
                ),
                tokens = resolved.tokensPath,
                numThreads = threads,
                debug = false,
                provider = "cpu"
            )
        }
    }

    internal fun cleanTranscript(raw: String): String {
        return raw.replace(senseVoiceTagRegex, "").trim()
    }
}
