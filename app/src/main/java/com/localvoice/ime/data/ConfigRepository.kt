package com.localvoice.ime.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.GsonBuilder

class ConfigRepository(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson: Gson = GsonBuilder().create()
    val keyStore = SecureKeyStore(context)

    fun loadConfig(): AppConfig {
        val raw = prefs.getString(KEY_CONFIG_JSON, null) ?: return AppConfig()
        return try {
            val parsed = gson.fromJson(raw, AppConfig::class.java) ?: return AppConfig()
            val profiles = if (parsed.asrProfiles.isNullOrEmpty()) {
                AppConfig.defaultAsrProfiles()
            } else {
                parsed.asrProfiles
            }
            val activeId = if (profiles.any { it.id == parsed.activeAsrProfileId }) {
                parsed.activeAsrProfileId
            } else {
                profiles.first().id
            }
            val safeTheme: ThemeMode = (parsed.themeMode as ThemeMode?) ?: ThemeMode.DARK
            val safeLang: String = (parsed.uiLanguage as String?)?.ifBlank { "zh-CN" } ?: "zh-CN"
            val safeDisableClipboard = if (raw.contains("\"disableClipboardHistory\"")) {
                parsed.disableClipboardHistory
            } else {
                true
            }
            val safeEnableSoundCues = if (raw.contains("\"enableSoundCues\"")) {
                parsed.enableSoundCues
            } else {
                true
            }
            val safeParaformerUrl: String = (parsed.paraformerDownloadUrl as String?)
                ?.ifBlank { AppConfig.MODELSCOPE_PARAFORMER_BASE_URL }
                ?: AppConfig.MODELSCOPE_PARAFORMER_BASE_URL
            val safeFireRedUrl: String = (parsed.fireRedDownloadUrl as String?)
                ?.ifBlank { AppConfig.MODELSCOPE_FIRERED_URL }
                ?: AppConfig.MODELSCOPE_FIRERED_URL
            val safeQwen3Url: String = (parsed.qwen3DownloadUrl as String?)
                ?.ifBlank { AppConfig.MODELSCOPE_QWEN3_URL }
                ?: AppConfig.MODELSCOPE_QWEN3_URL
            parsed.copy(
                asrProfiles = profiles,
                activeAsrProfileId = activeId,
                llmProfile = parsed.llmProfile ?: AppConfig.defaultLlmProfile(),
                senseVoiceDownloadUrl = parsed.senseVoiceDownloadUrl.ifBlank { AppConfig.DEFAULT_SENSEVOICE_URL },
                paraformerDownloadUrl = safeParaformerUrl,
                fireRedDownloadUrl = safeFireRedUrl,
                qwen3DownloadUrl = safeQwen3Url,
                themeMode = safeTheme,
                uiLanguage = safeLang,
                disableClipboardHistory = safeDisableClipboard,
                enableSoundCues = safeEnableSoundCues
            )
        } catch (_: Exception) {
            AppConfig()
        }
    }

    fun saveConfig(config: AppConfig) {
        prefs.edit().putString(KEY_CONFIG_JSON, gson.toJson(config)).apply()
    }

    fun updateConfig(transform: (AppConfig) -> AppConfig): AppConfig {
        val next = transform(loadConfig())
        saveConfig(next)
        return next
    }

    fun upsertAsrProfile(profile: AsrProfile, apiKey: String? = null): AppConfig {
        if (apiKey != null) {
            keyStore.saveKey(profile.id, apiKey)
        }
        return updateConfig { current ->
            val mutable = current.asrProfiles.toMutableList()
            val idx = mutable.indexOfFirst { it.id == profile.id }
            if (idx >= 0) {
                mutable[idx] = profile
            } else {
                mutable.add(profile)
            }
            current.copy(asrProfiles = mutable)
        }
    }

    fun deleteAsrProfile(profileId: String): AppConfig {
        keyStore.deleteKey(profileId)
        return updateConfig { current ->
            val remaining = current.asrProfiles.filterNot { it.id == profileId }
                .ifEmpty { AppConfig.defaultAsrProfiles() }
            val nextActive = if (remaining.any { it.id == current.activeAsrProfileId }) {
                current.activeAsrProfileId
            } else {
                remaining.first().id
            }
            current.copy(asrProfiles = remaining, activeAsrProfileId = nextActive)
        }
    }

    fun saveLlmProfile(profile: LlmProfile, apiKey: String? = null): AppConfig {
        if (apiKey != null) {
            keyStore.saveKey(profile.id, apiKey)
        }
        return updateConfig { it.copy(llmProfile = profile) }
    }

    companion object {
        private const val PREFS_NAME = "local_voice_ime_config"
        private const val KEY_CONFIG_JSON = "app_config_v1"
    }
}
