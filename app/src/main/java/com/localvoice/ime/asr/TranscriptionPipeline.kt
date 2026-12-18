package com.localvoice.ime.asr

import android.content.Context
import com.localvoice.ime.data.AppConfig
import com.localvoice.ime.data.AsrProviderType
import com.localvoice.ime.data.ConfigRepository
import com.localvoice.ime.data.HistoryRepository
import com.localvoice.ime.data.PolishMode
import com.localvoice.ime.llm.LlmPostProcessor
import com.localvoice.ime.security.EndpointScope
import com.localvoice.ime.security.NetworkPolicyGuard

data class PipelineResult(
    val finalText: String,
    val rawText: String,
    val asrMs: Long,
    val llmMs: Long,
    val warning: String? = null,
    val endpointScope: EndpointScope = EndpointScope.LOCAL_DEVICE
)

class TranscriptionPipeline(context: Context) {

    private val appContext = context.applicationContext
    private val configRepo = ConfigRepository(appContext)
    private val historyRepo = HistoryRepository(appContext)
    private val modelManager = LocalModelManager(appContext)
    private val whisperEngine = OpenAiWhisperAsrEngine()
    private val multimodalEngine = MultimodalLlmAsrEngine()
    private val llmProcessor = LlmPostProcessor()

    suspend fun process(
        pcm: ShortArray,
        overrideConfig: AppConfig? = null,
        forceSkipHistory: Boolean = false,
        forceDisableLlm: Boolean = false,
        onStageChange: ((String) -> Unit)? = null
    ): Result<PipelineResult> {
        return try {
            val config = overrideConfig ?: configRepo.loadConfig()
            val asrProfile = config.activeAsrProfile()
            val apiKey = configRepo.keyStore.getKey(asrProfile.id)

            val scope = if (asrProfile.type == AsrProviderType.LOCAL_SHERPA) {
                EndpointScope.LOCAL_DEVICE
            } else {
                NetworkPolicyGuard.classifyEndpoint(asrProfile.baseUrl)
            }

            onStageChange?.invoke("正在识别（${asrProfile.name}）...")
            val asrStart = System.currentTimeMillis()
            val asrResult = when (asrProfile.type) {
                AsrProviderType.LOCAL_SHERPA -> {
                    LocalSherpaAsrEngine.transcribe(pcm, asrProfile, modelManager)
                }
                AsrProviderType.OPENAI_WHISPER_API -> {
                    whisperEngine.transcribe(pcm, asrProfile, apiKey, config.privacyMode)
                }
                AsrProviderType.OPENAI_AUDIO_LLM,
                AsrProviderType.GEMINI_AUDIO_LLM -> {
                    multimodalEngine.transcribe(pcm, asrProfile, apiKey, config.privacyMode)
                }
            }
            val asrMs = System.currentTimeMillis() - asrStart

            val rawText = asrResult.getOrElse { err ->
                return Result.failure(err)
            }.trim()

            if (rawText.isEmpty()) {
                return Result.success(
                    PipelineResult(
                        finalText = "",
                        rawText = "",
                        asrMs = asrMs,
                        llmMs = 0L,
                        warning = "未识别到有效语音内容",
                        endpointScope = scope
                    )
                )
            }

            var finalText = rawText
            var llmMs = 0L
            var warning: String? = null

            val shouldPolish = !forceDisableLlm && config.polishMode != PolishMode.RAW && config.llmProfile.enabled
            if (shouldPolish) {
                onStageChange?.invoke("正在大模型润色（${config.polishMode.shortTag}）...")
                val llmStart = System.currentTimeMillis()
                val llmKey = configRepo.keyStore.getKey(config.llmProfile.id)
                val polishResult = llmProcessor.polish(
                    rawText = rawText,
                    llmProfile = config.llmProfile,
                    apiKey = llmKey,
                    polishMode = config.polishMode,
                    customPrompt = config.customPolishPrompt,
                    privacyMode = config.privacyMode
                )
                llmMs = System.currentTimeMillis() - llmStart

                polishResult.onSuccess { polished ->
                    if (polished.isNotBlank()) {
                        finalText = polished
                    }
                }.onFailure { err ->
                    // LLM 润色失败时自动降级返回 ASR 原文，确保绝不丢字
                    warning = "润色降级（已保留原文）：${err.message}"
                    finalText = rawText
                }
            }

            if (config.saveHistory && !forceSkipHistory) {
                historyRepo.addEntry(
                    rawText = rawText,
                    finalText = finalText,
                    asrName = asrProfile.name,
                    polishMode = if (shouldPolish) config.polishMode else PolishMode.RAW,
                    asrMs = asrMs,
                    llmMs = llmMs
                )
            }

            Result.success(
                PipelineResult(
                    finalText = finalText,
                    rawText = rawText,
                    asrMs = asrMs,
                    llmMs = llmMs,
                    warning = warning,
                    endpointScope = scope
                )
            )
        } finally {
            pcm.fill(0)
        }
    }
}
