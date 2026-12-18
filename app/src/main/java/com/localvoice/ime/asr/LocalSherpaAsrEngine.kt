package com.localvoice.ime.asr

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineFireRedAsrCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OfflineQwen3AsrModelConfig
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
    private val multiSpaceRegex = Regex("\\s{2,}")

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
                val hotwords = profile.prompt.trim()
                val cacheKey = "${resolved.type.name}|${resolved.primaryModelPath}|${resolved.secondaryModelPath}|${resolved.tertiaryModelPath}|${resolved.tokensPath}|$language|$hotwords"

                if (recognizer == null || cachedKey != cacheKey) {
                    recognizer?.release()
                    recognizer = null
                    cachedKey = null

                    val modelConfig = buildModelConfig(resolved, language, hotwords)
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

                val rawSamples = WavEncoder.pcm16ToFloatArray(pcm)
                // 末尾补 160ms 静音缓冲（16kHz -> 2560 samples），避免松手过快吞掉最后一个词尾音
                val paddedSamples = FloatArray(rawSamples.size + 2560)
                System.arraycopy(rawSamples, 0, paddedSamples, 0, rawSamples.size)
                var textResult = ""
                activeRecognizer.createStream().use { stream ->
                    stream.acceptWaveform(paddedSamples, PcmAudioRecorder.SAMPLE_RATE)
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

    private fun buildModelConfig(
        resolved: ResolvedLocalModel,
        language: String,
        hotwords: String
    ): OfflineModelConfig {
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

            LocalModelType.FIRE_RED_ASR -> OfflineModelConfig(
                fireRedAsrCtc = OfflineFireRedAsrCtcModelConfig(
                    model = resolved.primaryModelPath
                ),
                tokens = resolved.tokensPath,
                numThreads = threads,
                debug = false,
                provider = "cpu"
            )

            LocalModelType.QWEN3_ASR -> OfflineModelConfig(
                qwen3Asr = OfflineQwen3AsrModelConfig(
                    convFrontend = resolved.primaryModelPath,
                    encoder = resolved.secondaryModelPath,
                    decoder = resolved.tertiaryModelPath,
                    tokenizer = resolved.tokensPath,
                    maxTotalLen = 512,
                    maxNewTokens = 128,
                    temperature = 0.0f,
                    topP = 0.8f,
                    seed = 42,
                    hotwords = hotwords
                ),
                tokens = "",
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
        return raw.replace(senseVoiceTagRegex, "")
            .replace(multiSpaceRegex, " ")
            .trim()
    }
}
