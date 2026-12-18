package com.localvoice.ime.asr

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.localvoice.ime.audio.PcmAudioRecorder
import com.localvoice.ime.audio.WavEncoder
import com.localvoice.ime.data.AsrProfile
import com.localvoice.ime.data.PrivacyMode
import com.localvoice.ime.security.NetworkPolicyGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class OpenAiWhisperAsrEngine {

    private val client = NetworkPolicyGuard.createApiOkHttpClient(15, 60, 60)
    private val gson = Gson()

    suspend fun transcribe(
        pcm: ShortArray,
        profile: AsrProfile,
        apiKey: String,
        privacyMode: PrivacyMode
    ): Result<String> = withContext(Dispatchers.IO) {
        val endpoint = normalizeTranscriptionsUrl(profile.baseUrl)
        val policy = NetworkPolicyGuard.validateUrl(endpoint, privacyMode)
        if (!policy.allowed) {
            return@withContext Result.failure(SecurityException(policy.reason))
        }

        var wavBytes: ByteArray? = null
        try {
            val encodedWav = WavEncoder.pcm16ToWav(pcm, PcmAudioRecorder.SAMPLE_RATE)
            wavBytes = encodedWav
            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    "speech.wav",
                    encodedWav.toRequestBody("audio/wav".toMediaType())
                )
                .addFormDataPart("model", profile.model.ifBlank { "whisper-1" })
                .apply {
                    if (profile.language.isNotBlank()) {
                        addFormDataPart("language", profile.language.trim())
                    }
                    if (profile.prompt.isNotBlank()) {
                        addFormDataPart("prompt", profile.prompt.trim())
                    }
                }
                .build()

            val reqBuilder = Request.Builder()
                .url(endpoint)
                .post(multipart)

            if (apiKey.isNotBlank()) {
                reqBuilder.addHeader("Authorization", "Bearer $apiKey")
            }

            client.newCall(reqBuilder.build()).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val safeMsg = NetworkPolicyGuard.sanitizeError(extractErrorMessage(rawBody), apiKey)
                    return@withContext Result.failure(
                        IllegalStateException("ASR 接口返回错误 HTTP ${response.code}: $safeMsg")
                    )
                }
                val text = parseTranscript(rawBody)
                Result.success(text)
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException(NetworkPolicyGuard.sanitizeError(e.message, apiKey), e))
        } finally {
            wavBytes?.fill(0)
        }
    }

    private fun normalizeTranscriptionsUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        if (trimmed.endsWith("/audio/transcriptions")) return trimmed
        return "$trimmed/audio/transcriptions"
    }

    private fun parseTranscript(rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.startsWith("{")) {
            return try {
                val obj = gson.fromJson(trimmed, JsonObject::class.java)
                obj.get("text")?.asString?.trim().orEmpty()
            } catch (_: Exception) {
                trimmed
            }
        }
        return trimmed
    }

    private fun extractErrorMessage(body: String): String {
        if (body.isBlank()) return "无详情"
        return try {
            val obj = gson.fromJson(body, JsonObject::class.java)
            obj.getAsJsonObject("error")?.get("message")?.asString
                ?: obj.get("message")?.asString
                ?: body.take(180)
        } catch (_: Exception) {
            body.take(180)
        }
    }
}
