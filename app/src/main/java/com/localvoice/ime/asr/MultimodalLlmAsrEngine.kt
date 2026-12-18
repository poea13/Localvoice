package com.localvoice.ime.asr

import android.util.Base64
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.localvoice.ime.audio.PcmAudioRecorder
import com.localvoice.ime.audio.WavEncoder
import com.localvoice.ime.data.AsrProfile
import com.localvoice.ime.data.AsrProviderType
import com.localvoice.ime.data.PrivacyMode
import com.localvoice.ime.security.NetworkPolicyGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class MultimodalLlmAsrEngine {

    private val client = NetworkPolicyGuard.createApiOkHttpClient(15, 60, 60)
    private val gson = Gson()

    suspend fun transcribe(
        pcm: ShortArray,
        profile: AsrProfile,
        apiKey: String,
        privacyMode: PrivacyMode
    ): Result<String> = withContext(Dispatchers.IO) {
        when (profile.type) {
            AsrProviderType.OPENAI_AUDIO_LLM -> callOpenAiAudio(pcm, profile, apiKey, privacyMode)
            AsrProviderType.GEMINI_AUDIO_LLM -> callGeminiAudio(pcm, profile, apiKey, privacyMode)
            else -> Result.failure(IllegalArgumentException("不支持的多模态语音引擎类型：${profile.type}"))
        }
    }

    private fun callOpenAiAudio(
        pcm: ShortArray,
        profile: AsrProfile,
        apiKey: String,
        privacyMode: PrivacyMode
    ): Result<String> {
        val base = profile.baseUrl.trim().trimEnd('/')
        val endpoint = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        val policy = NetworkPolicyGuard.validateUrl(endpoint, privacyMode)
        if (!policy.allowed) return Result.failure(SecurityException(policy.reason))

        val wavBytes = WavEncoder.pcm16ToWav(pcm, PcmAudioRecorder.SAMPLE_RATE)
        val b64 = try {
            Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        } finally {
            wavBytes.fill(0)
        }
        val isDashScope = isDashScopeEndpoint(endpoint)
        val audioData = formatAudioData(b64, endpoint)
        val prompt = if (isDashScope) {
            profile.prompt.trim()
        } else {
            profile.prompt.ifBlank {
                "请准确将这段语音转写为文字并补全自然标点，只输出转写文本本身。"
            }
        }

        val payload = JsonObject().apply {
            addProperty("model", profile.model.ifBlank { "gpt-4o-mini-audio-preview" })
            addProperty("temperature", 0.1)
            if (isDashScope) {
                addProperty("stream", false)
            }
            add("messages", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("role", "user")
                    add("content", JsonArray().apply {
                        if (prompt.isNotEmpty()) {
                            add(JsonObject().apply {
                                addProperty("type", "text")
                                addProperty("text", prompt)
                            })
                        }
                        add(JsonObject().apply {
                            addProperty("type", "input_audio")
                            add("input_audio", JsonObject().apply {
                                addProperty("data", audioData)
                                addProperty("format", "wav")
                            })
                        })
                    })
                })
            })
        }

        return try {
            val req = Request.Builder()
                .url(endpoint)
                .apply {
                    if (apiKey.isNotBlank()) addHeader("Authorization", "Bearer $apiKey")
                }
                .post(gson.toJson(payload).toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val safeMsg = NetworkPolicyGuard.sanitizeError(raw.take(200), apiKey)
                    return Result.failure(IllegalStateException("OpenAI Audio 错误 HTTP ${resp.code}: $safeMsg"))
                }
                val root = gson.fromJson(raw, JsonObject::class.java)
                val content = root.getAsJsonArray("choices")
                    ?.firstOrNull()?.asJsonObject
                    ?.getAsJsonObject("message")
                    ?.get("content")?.asString?.trim().orEmpty()
                Result.success(content)
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException(NetworkPolicyGuard.sanitizeError(e.message, apiKey), e))
        }
    }

    private fun callGeminiAudio(
        pcm: ShortArray,
        profile: AsrProfile,
        apiKey: String,
        privacyMode: PrivacyMode
    ): Result<String> {
        val base = profile.baseUrl.trim().ifBlank { "https://generativelanguage.googleapis.com/v1beta" }.trimEnd('/')
        val model = profile.model.trim().ifBlank { "gemini-2.5-flash" }
        val endpointNoKey = "$base/models/$model:generateContent"
        val policy = NetworkPolicyGuard.validateUrl(endpointNoKey, privacyMode)
        if (!policy.allowed) return Result.failure(SecurityException(policy.reason))

        if (apiKey.isBlank()) {
            return Result.failure(IllegalArgumentException("Gemini Audio 接口需要填写 API Key"))
        }

        val wavBytes = WavEncoder.pcm16ToWav(pcm, PcmAudioRecorder.SAMPLE_RATE)
        val b64 = try {
            Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        } finally {
            wavBytes.fill(0)
        }
        val prompt = profile.prompt.ifBlank {
            "请准确将这段语音转写为文字并补全自然标点，只输出转写文本本身。"
        }

        val payload = JsonObject().apply {
            add("contents", JsonArray().apply {
                add(JsonObject().apply {
                    add("parts", JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("text", prompt)
                        })
                        add(JsonObject().apply {
                            add("inline_data", JsonObject().apply {
                                addProperty("mime_type", "audio/wav")
                                addProperty("data", b64)
                            })
                        })
                    })
                })
            })
            add("generationConfig", JsonObject().apply {
                addProperty("temperature", 0.1)
                if (model.contains("2.5")) {
                    add("thinkingConfig", JsonObject().apply {
                        addProperty("thinkingBudget", 0)
                    })
                }
            })
        }

        return try {
            val req = Request.Builder()
                .url(endpointNoKey)
                .addHeader("x-goog-api-key", apiKey)
                .post(gson.toJson(payload).toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val safeMsg = NetworkPolicyGuard.sanitizeError(raw.take(200), apiKey)
                    return Result.failure(IllegalStateException("Gemini Audio 错误 HTTP ${resp.code}: $safeMsg"))
                }
                val root = gson.fromJson(raw, JsonObject::class.java)
                val parts = root.getAsJsonArray("candidates")
                    ?.firstOrNull()?.asJsonObject
                    ?.getAsJsonObject("content")
                    ?.getAsJsonArray("parts")
                val text = parts
                    ?.filter { it.asJsonObject.get("thought")?.asBoolean != true }
                    ?.joinToString("") {
                        it.asJsonObject.get("text")?.asString.orEmpty()
                    }?.trim().orEmpty()
                Result.success(text)
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException(NetworkPolicyGuard.sanitizeError(e.message, apiKey), e))
        }
    }

    companion object {
        internal fun isDashScopeEndpoint(endpoint: String): Boolean {
            val lower = endpoint.lowercase()
            return lower.contains("dashscope.aliyuncs.com") || lower.contains("aliyuncs.com")
        }

        internal fun formatAudioData(base64Wav: String, endpoint: String): String {
            return if (isDashScopeEndpoint(endpoint)) {
                "data:audio/wav;base64,$base64Wav"
            } else {
                base64Wav
            }
        }
    }
}
