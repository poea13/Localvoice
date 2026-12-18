package com.localvoice.ime.data

enum class PrivacyMode(val title: String, val shortTag: String, val description: String) {
    STRICT_LOCAL(
        title = "纯本地离线（严禁联网）",
        shortTag = "纯本地",
        description = "严格阻断一切语音和文本网络请求，仅使用设备端离线模型。"
    ),
    LAN_ONLY(
        title = "仅允许局域网（本机/内网服务器）",
        shortTag = "仅局域网",
        description = "仅放行 localhost、192.168.x.x、10.x.x.x、172.16-31.x.x 等局域网地址。"
    ),
    CUSTOM_API(
        title = "允许自定义 API / 大模型",
        shortTag = "自定义API",
        description = "允许将语音或转写文本发送至您自行配置的外部接口或大模型。"
    )
}

enum class AsrProviderType(val displayName: String) {
    LOCAL_SHERPA("本地离线模型 (sherpa-onnx)"),
    OPENAI_WHISPER_API("Whisper 兼容接口 (/audio/transcriptions)"),
    OPENAI_AUDIO_LLM("多模态大模型 (OpenAI Audio Chat)"),
    GEMINI_AUDIO_LLM("多模态大模型 (Gemini Audio)")
}

enum class LocalModelType(val displayName: String) {
    SENSE_VOICE("SenseVoice (中英粤日韩+标点)"),
    PARAFORMER("Paraformer"),
    FIRE_RED_ASR("FireRedASR2 中英 (496MB)"),
    QWEN3_ASR("Qwen3-ASR 0.6B LLM (838MB)"),
    WHISPER("Whisper ONNX")
}

data class AsrProfile(
    val id: String,
    val name: String,
    val type: AsrProviderType,
    val baseUrl: String = "",
    val model: String = "",
    val language: String = "",
    val prompt: String = "",
    val useLocalModelType: LocalModelType = LocalModelType.SENSE_VOICE
)

data class LlmProfile(
    val id: String,
    val name: String,
    val baseUrl: String,
    val model: String,
    val temperature: Float = 0.2f,
    val enabled: Boolean = false
)

enum class PolishMode(val title: String, val shortTag: String, val defaultPrompt: String) {
    RAW(
        title = "直出原文",
        shortTag = "原文",
        defaultPrompt = ""
    ),
    CLEAN(
        title = "轻量润色（去口癖/修标点）",
        shortTag = "润色",
        defaultPrompt = "你是语音输入法文本整理助手。请保留说话人原意与口吻，去除多余语气词（如嗯、啊、那个）、修正明显同音错别字并补全自然标点。不要扩写、不要解释，只输出整理后的文本。"
    ),
    FORMAL(
        title = "精简书面语",
        shortTag = "书面",
        defaultPrompt = "你是语音输入法编辑助手。请将这段口语转写为精炼、清晰、得体的书面表达，保持原意不增删事实，只输出最终文本。"
    ),
    TRANSLATE_EN(
        title = "直接转写为自然英文",
        shortTag = "译英文",
        defaultPrompt = "Translate the user's speech transcript into natural, idiomatic English. Output only the translated text without quotes or explanations."
    ),
    CUSTOM(
        title = "自定义提示词",
        shortTag = "自定义",
        defaultPrompt = "请整理并修正以下语音转写文本，只输出最终结果："
    )
}

enum class ThemeMode {
    DARK,
    LIGHT,
    SYSTEM
}

data class AppConfig(
    val privacyMode: PrivacyMode = PrivacyMode.STRICT_LOCAL,
    val activeAsrProfileId: String = "local_sensevoice",
    val asrProfiles: List<AsrProfile> = defaultAsrProfiles(),
    val llmProfile: LlmProfile = defaultLlmProfile(),
    val polishMode: PolishMode = PolishMode.RAW,
    val customPolishPrompt: String = PolishMode.CUSTOM.defaultPrompt,
    val saveHistory: Boolean = true,
    val senseVoiceDownloadUrl: String = DEFAULT_SENSEVOICE_URL,
    val paraformerDownloadUrl: String = MODELSCOPE_PARAFORMER_BASE_URL,
    val fireRedDownloadUrl: String = MODELSCOPE_FIRERED_URL,
    val qwen3DownloadUrl: String = MODELSCOPE_QWEN3_URL,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val uiLanguage: String = "zh-CN",
    val disableClipboardHistory: Boolean = true,
    val enableSoundCues: Boolean = true
) {
    fun isClipboardHistoryEnabled(): Boolean = !disableClipboardHistory
    fun activeAsrProfile(): AsrProfile {
        return asrProfiles.firstOrNull { it.id == activeAsrProfileId }
            ?: asrProfiles.firstOrNull()
            ?: defaultAsrProfiles().first()
    }

    fun withPrivacyMode(mode: PrivacyMode): AppConfig {
        if (mode != PrivacyMode.STRICT_LOCAL) {
            return copy(privacyMode = mode)
        }
        val currentActive = activeAsrProfile()
        if (currentActive.type == AsrProviderType.LOCAL_SHERPA) {
            return copy(privacyMode = mode)
        }
        val existingLocal = asrProfiles.firstOrNull { it.type == AsrProviderType.LOCAL_SHERPA }
        return if (existingLocal != null) {
            copy(privacyMode = mode, activeAsrProfileId = existingLocal.id)
        } else {
            val fallbackLocal = defaultAsrProfiles().first()
            copy(
                privacyMode = mode,
                activeAsrProfileId = fallbackLocal.id,
                asrProfiles = listOf(fallbackLocal) + asrProfiles
            )
        }
    }

    companion object {
        const val DEFAULT_SENSEVOICE_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09.tar.bz2"
        const val MODELSCOPE_SENSEVOICE_BASE_URL =
            "https://modelscope.cn/models/poloniumrock/SenseVoiceSmallOnnx/resolve/master/"
        const val DEFAULT_PARAFORMER_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-paraformer-zh-int8-2025-10-07.tar.bz2"
        const val MODELSCOPE_PARAFORMER_BASE_URL =
            "https://modelscope.cn/models/pengzhendong/sherpa-onnx-paraformer-zh/resolve/master/"
        const val DEFAULT_FIRERED_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25.tar.bz2"
        const val MODELSCOPE_FIRERED_URL =
            "https://modelscope.cn/models/zyaztec/sherpa-onnx-fire-red-asr2-ctc-zh-en-int8-2026-02-25/resolve/master/sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25.tar.bz2"
        const val DEFAULT_QWEN3_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25.tar.bz2"
        const val MODELSCOPE_QWEN3_URL =
            "https://modelscope.cn/models/adaada88/sherpa-onnx-qwen3-asr-0.6b-int8/resolve/master/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25.tar.bz2"

        fun defaultAsrProfiles(): List<AsrProfile> = listOf(
            AsrProfile(
                id = "local_sensevoice",
                name = "本地 SenseVoice 离线引擎",
                type = AsrProviderType.LOCAL_SHERPA,
                language = "",
                useLocalModelType = LocalModelType.SENSE_VOICE
            )
        )

        fun defaultParaformerAsrProfile(): AsrProfile = AsrProfile(
            id = "local_paraformer",
            name = "本地 Paraformer 中英混说",
            type = AsrProviderType.LOCAL_SHERPA,
            language = "",
            useLocalModelType = LocalModelType.PARAFORMER
        )

        fun defaultFireRedAsrProfile(): AsrProfile = AsrProfile(
            id = "local_firered",
            name = "本地 FireRedASR2 中英",
            type = AsrProviderType.LOCAL_SHERPA,
            language = "",
            useLocalModelType = LocalModelType.FIRE_RED_ASR
        )

        fun defaultQwen3AsrProfile(): AsrProfile = AsrProfile(
            id = "local_qwen3",
            name = "本地 Qwen3-ASR 0.6B",
            type = AsrProviderType.LOCAL_SHERPA,
            language = "",
            useLocalModelType = LocalModelType.QWEN3_ASR
        )

        fun defaultLlmProfile(): LlmProfile = LlmProfile(
            id = "llm_default",
            name = "局域网 Ollama",
            baseUrl = "http://192.168.1.100:11434/v1",
            model = "qwen2.5:7b",
            temperature = 0.2f,
            enabled = false
        )
    }
}

data class HistoryEntry(
    val id: String,
    val timestampMs: Long,
    val rawText: String,
    val finalText: String,
    val asrName: String,
    val polishMode: PolishMode,
    val asrMs: Long,
    val llmMs: Long
)

data class ClipboardEntry(
    val id: String,
    val text: String,
    val timestampMs: Long,
    val pinned: Boolean = false
)

object PresetTemplates {
    data class AsrPreset(
        val label: String,
        val name: String,
        val type: AsrProviderType,
        val baseUrl: String,
        val model: String,
        val language: String,
        val prompt: String = ""
    )

    data class LlmPreset(
        val label: String,
        val name: String,
        val baseUrl: String,
        val model: String
    )

    val asrPresets: List<AsrPreset> = listOf(
        AsrPreset(
            label = "阿里通义 Qwen3-ASR",
            name = "阿里通义 Qwen3-ASR",
            type = AsrProviderType.OPENAI_AUDIO_LLM,
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            model = "qwen3-asr-flash",
            language = "zh",
            prompt = ""
        ),
        AsrPreset(
            label = "智谱 GLM-ASR",
            name = "智谱 GLM-ASR",
            type = AsrProviderType.OPENAI_WHISPER_API,
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            model = "glm-asr-2512",
            language = "zh"
        ),
        AsrPreset(
            label = "硅基流动 SenseVoice",
            name = "硅基流动 SenseVoiceSmall",
            type = AsrProviderType.OPENAI_WHISPER_API,
            baseUrl = "https://api.siliconflow.cn/v1",
            model = "FunAudioLLM/SenseVoiceSmall",
            language = "zh"
        ),
        AsrPreset(
            label = "硅基流动 TeleSpeech",
            name = "硅基流动 TeleSpeechASR",
            type = AsrProviderType.OPENAI_WHISPER_API,
            baseUrl = "https://api.siliconflow.cn/v1",
            model = "TeleAI/TeleSpeechASR",
            language = "zh"
        ),
        AsrPreset(
            label = "局域网 Faster-Whisper",
            name = "局域网 Faster-Whisper",
            type = AsrProviderType.OPENAI_WHISPER_API,
            baseUrl = "http://192.168.1.100:8000/v1",
            model = "Systran/faster-whisper-large-v3",
            language = "zh"
        ),
        AsrPreset(
            label = "Gemini 2.5 Flash",
            name = "Gemini 2.5 Flash 语音",
            type = AsrProviderType.GEMINI_AUDIO_LLM,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            model = "gemini-2.5-flash",
            language = "zh",
            prompt = "请直接将这段语音精确转写为文字并补全自然标点，只输出转写内容本身。"
        ),
        AsrPreset(
            label = "Gemini 2.5 Flash-Lite",
            name = "Gemini 2.5 Flash-Lite 语音",
            type = AsrProviderType.GEMINI_AUDIO_LLM,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            model = "gemini-2.5-flash-lite",
            language = "zh",
            prompt = "请直接将这段语音精确转写为文字并补全自然标点，只输出转写内容本身。"
        ),
        AsrPreset(
            label = "OpenAI Whisper",
            name = "OpenAI Whisper",
            type = AsrProviderType.OPENAI_WHISPER_API,
            baseUrl = "https://api.openai.com/v1",
            model = "whisper-1",
            language = "zh"
        ),
        AsrPreset(
            label = "OpenAI Audio LLM",
            name = "OpenAI GPT-4o Audio",
            type = AsrProviderType.OPENAI_AUDIO_LLM,
            baseUrl = "https://api.openai.com/v1",
            model = "gpt-4o-mini-audio-preview",
            language = "zh",
            prompt = "请准确将这段语音转写为中文/英文原文，补全标点，不要添加额外解释。"
        ),
        AsrPreset(
            label = "Groq Whisper",
            name = "Groq Whisper Large v3",
            type = AsrProviderType.OPENAI_WHISPER_API,
            baseUrl = "https://api.groq.com/openai/v1",
            model = "whisper-large-v3-turbo",
            language = "zh"
        )
    )

    val llmPresets: List<LlmPreset> = listOf(
        LlmPreset(
            label = "DeepSeek",
            name = "DeepSeek Chat",
            baseUrl = "https://api.deepseek.com/v1",
            model = "deepseek-chat"
        ),
        LlmPreset(
            label = "通义千问 Qwen",
            name = "通义千问 Qwen",
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            model = "qwen-turbo"
        ),
        LlmPreset(
            label = "智谱 GLM-4-Flash",
            name = "智谱 GLM-4-Flash",
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            model = "glm-4-flash"
        ),
        LlmPreset(
            label = "硅基流动 Qwen 开源",
            name = "硅基流动 Qwen 开源",
            baseUrl = "https://api.siliconflow.cn/v1",
            model = "Qwen/Qwen2.5-7B-Instruct"
        ),
        LlmPreset(
            label = "魔搭 ModelScope",
            name = "魔搭 ModelScope",
            baseUrl = "https://api-inference.modelscope.cn/v1",
            model = "Qwen/Qwen2.5-72B-Instruct"
        ),
        LlmPreset(
            label = "Kimi (Moonshot)",
            name = "Kimi (Moonshot)",
            baseUrl = "https://api.moonshot.cn/v1",
            model = "moonshot-v1-8k"
        ),
        LlmPreset(
            label = "局域网 Ollama",
            name = "局域网 Ollama",
            baseUrl = "http://192.168.1.100:11434/v1",
            model = "qwen2.5:7b"
        ),
        LlmPreset(
            label = "局域网 LM Studio",
            name = "局域网 LM Studio",
            baseUrl = "http://192.168.1.100:1234/v1",
            model = "local-model"
        ),
        LlmPreset(
            label = "Gemini 2.5 Flash",
            name = "Gemini 2.5 Flash 润色",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            model = "gemini-2.5-flash"
        ),
        LlmPreset(
            label = "OpenRouter",
            name = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            model = "anthropic/claude-sonnet-4"
        ),
        LlmPreset(
            label = "OpenAI 兼容",
            name = "OpenAI 兼容接口",
            baseUrl = "https://api.openai.com/v1",
            model = "gpt-4o-mini"
        )
    )
}
