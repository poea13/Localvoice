package com.localvoice.ime.i18n

import android.content.Context
import android.net.Uri
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.localvoice.ime.data.PolishMode
import com.localvoice.ime.data.PrivacyMode
import com.localvoice.ime.security.EndpointScope
import com.localvoice.ime.security.NetworkPolicyGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

data class LanguagePackMeta(
    val code: String,
    val name: String,
    val isBuiltIn: Boolean
)

data class ParsedLanguagePack(
    val code: String,
    val name: String,
    val strings: Map<String, String>
)

object UiI18n {

    @Volatile
    private var currentCode: String = "zh-CN"

    @Volatile
    private var currentCustomStrings: Map<String, String> = emptyMap()

    fun reload(context: Context, langCode: String) {
        currentCode = langCode.ifBlank { "zh-CN" }
        currentCustomStrings = if (currentCode == "zh-CN" || currentCode == "en") {
            emptyMap()
        } else {
            LanguagePackManager(context).loadCustomStrings(currentCode)
        }
    }

    fun currentLanguage(): String = currentCode

    fun t(key: String, vararg args: Any): String {
        return resolveText(currentCode, currentCustomStrings, key, *args)
    }

    val PROTECTED_SECURITY_KEYS: Set<String> = setOf(
        "section_privacy",
        "privacy_local_short",
        "privacy_lan_short",
        "privacy_api_short",
        "privacy_local_desc",
        "privacy_lan_desc",
        "privacy_api_desc",
        "privacy_switched",
        "scope_local",
        "scope_lan",
        "scope_external",
        "scope_invalid",
        "ime_hint_sensitive_ok",
        "ime_hint_sensitive_block"
    )

    internal fun extractFormatPlaceholders(template: String): List<String>? {
        val result = mutableListOf<String>()
        var i = 0
        while (i < template.length) {
            if (template[i] == '%') {
                if (i + 1 >= template.length) return null
                when (val next = template[i + 1]) {
                    '%' -> i += 2
                    's', 'd' -> {
                        result.add("%$next")
                        i += 2
                    }
                    else -> return null
                }
            } else {
                i++
            }
        }
        return result
    }

    internal fun isSafeTranslationValue(key: String, candidate: String): Boolean {
        if (key in PROTECTED_SECURITY_KEYS) return false
        if (candidate.isBlank() || candidate.length > 512) return false
        val ref = enStrings[key] ?: zhStrings[key] ?: return false
        val expected = extractFormatPlaceholders(ref) ?: return false
        val actual = extractFormatPlaceholders(candidate) ?: return false
        return actual == expected
    }

    fun resolveText(
        langCode: String,
        customStrings: Map<String, String>,
        key: String,
        vararg args: Any
    ): String {
        val safeCustom = if (key !in PROTECTED_SECURITY_KEYS) {
            customStrings[key]?.takeIf { isSafeTranslationValue(key, it) }
        } else {
            null
        }
        val template = safeCustom
            ?: when (langCode) {
                "en" -> enStrings[key]
                "zh-CN" -> zhStrings[key]
                else -> enStrings[key] ?: zhStrings[key]
            }
            ?: enStrings[key]
            ?: zhStrings[key]
            ?: key

        return if (args.isEmpty()) {
            template
        } else {
            try {
                String.format(Locale.US, template, *args)
            } catch (_: Throwable) {
                template
            }
        }
    }

    fun privacyShort(mode: PrivacyMode): String = when (mode) {
        PrivacyMode.STRICT_LOCAL -> t("privacy_local_short")
        PrivacyMode.LAN_ONLY -> t("privacy_lan_short")
        PrivacyMode.CUSTOM_API -> t("privacy_api_short")
    }

    fun privacyDesc(mode: PrivacyMode): String = when (mode) {
        PrivacyMode.STRICT_LOCAL -> t("privacy_local_desc")
        PrivacyMode.LAN_ONLY -> t("privacy_lan_desc")
        PrivacyMode.CUSTOM_API -> t("privacy_api_desc")
    }

    fun polishTitle(mode: PolishMode): String = when (mode) {
        PolishMode.RAW -> t("polish_raw_title")
        PolishMode.CLEAN -> t("polish_clean_title")
        PolishMode.FORMAL -> t("polish_formal_title")
        PolishMode.TRANSLATE_EN -> t("polish_en_title")
        PolishMode.CUSTOM -> t("polish_custom_title")
    }

    fun polishShort(mode: PolishMode): String = when (mode) {
        PolishMode.RAW -> t("polish_raw_short")
        PolishMode.CLEAN -> t("polish_clean_short")
        PolishMode.FORMAL -> t("polish_formal_short")
        PolishMode.TRANSLATE_EN -> t("polish_en_short")
        PolishMode.CUSTOM -> t("polish_custom_short")
    }

    fun endpointScopeLabel(scope: EndpointScope): String = when (scope) {
        EndpointScope.LOCAL_DEVICE -> t("scope_local")
        EndpointScope.LAN -> t("scope_lan")
        EndpointScope.EXTERNAL -> t("scope_external")
        EndpointScope.INVALID -> t("scope_invalid")
    }

    val zhStrings: Map<String, String> = mapOf(
        "app_subtitle" to "隐私优先语音输入法",
        "tab_voice" to "声核",
        "tab_engines" to "引擎",
        "tab_settings" to "偏好",
        "setup_banner_title" to "开始前请先完成授权与启用",
        "copied" to "已复制到剪贴板",

        "section_hero" to "语音光核",
        "section_appearance" to "外观与界面语言",
        "section_privacy" to "数据隐私防火墙",
        "section_local_model" to "离线模型管理",
        "section_asr_engines" to "语音识别引擎",
        "section_llm_polish" to "大模型润色",
        "section_ime_setup" to "系统输入法与权限",
        "section_history" to "本地转写历史",

        "label_theme" to "界面主题",
        "theme_dark" to "深空黑",
        "theme_light" to "凝霜白",
        "theme_system" to "跟随系统",

        "label_language" to "显示语言",
        "btn_manage_lang_packs" to "语言包",
        "lang_pack_dialog_title" to "管理多语种界面包",
        "lang_pack_url_hint" to "语言包 JSON 地址 (https://...)",
        "btn_download_pack" to "下载并切换",
        "btn_import_pack" to "导入 .json",
        "btn_export_pack_tpl" to "复制英文模板",
        "lang_pack_installed_title" to "已安装语言：",
        "lang_pack_switched" to "已切换语言：%s",
        "lang_pack_deleted" to "已删除语言包：%s",

        "orb_tap_test" to "点击试说",
        "orb_tap_stop" to "点击停止",
        "orb_recognizing" to "识别中",
        "orb_hold_speak" to "按住说话",
        "orb_listening" to "聆听中",
        "orb_release_cancel" to "松手取消",
        "orb_tap_done" to "点击完成",

        "test_hint_idle" to "点击上方光球试说，完成后结果将显示在这里。",
        "test_hint_listening" to "正在聆听，再次点击光球结束并识别。",
        "test_hint_too_short" to "说话时间太短，请重试。",
        "sandbox_hint" to "点击此处调出系统语音键盘体验输入",

        "btn_mic_perm" to "麦克风权限",
        "btn_enable_ime" to "启用输入法",
        "btn_pick_ime" to "设为默认",

        "setup_mic_ok" to "麦克风权限已授权",
        "setup_mic_no" to "麦克风权限未授权",
        "setup_ime_ok" to "系统输入法已启用",
        "setup_ime_no" to "系统输入法未启用",
        "setup_def_ok" to "已设为系统默认输入法",
        "setup_def_other" to "当前默认：其他输入法（可随时切换）",

        "privacy_local_short" to "纯本地",
        "privacy_lan_short" to "仅局域网",
        "privacy_api_short" to "自定义API",
        "privacy_local_desc" to "严格阻断一切语音与文本网络请求，仅运行手机端离线模型。",
        "privacy_lan_desc" to "仅放行 localhost、192.168.x.x、10.x.x.x、172.16-31.x.x 等局域网地址。",
        "privacy_api_desc" to "允许将语音或转写文本发送至您自行配置的 HTTPS 接口或大模型。",
        "privacy_switched" to "已切换隐私模式：%s",
        "scope_local" to "本机离线",
        "scope_lan" to "局域网",
        "scope_external" to "外部接口",
        "scope_invalid" to "无效地址",
        "strict_local_download_title" to "当前为纯本地模式",
        "strict_local_download_msg" to "纯本地模式已阻断所有语音与文本外发。本次操作仅下载离线文件，不会上传任何个人数据，是否继续？",
        "btn_continue_download" to "确认下载",

        "local_tab_sensevoice" to "SenseVoice · 多语种",
        "local_tab_paraformer" to "Paraformer · 中英混说",
        "local_tab_firered" to "FireRed2 · 496M",
        "local_tab_qwen3" to "Qwen3 LLM · 838M",
        "source_modelscope" to "国内魔搭源",
        "source_github" to "海外 GitHub",
        "source_switched_ms" to "已切换为魔搭国内直连源",
        "source_switched_gh" to "已切换为 GitHub 官方源",
        "model_url_hint" to "模型地址（支持魔搭直连或 .tar.bz2）",
        "btn_download_model" to "下载模型",
        "btn_import_model" to "导入",
        "btn_delete_model" to "删除",
        "model_ready" to "SenseVoice 已就绪（%s MB）\n%s",
        "model_missing" to "尚未检测到本地 SenseVoice 模型，请直接下载或通过 adb 推入：\n%s",
        "model_ready_named" to "%s 已就绪（%s MB）\n%s",
        "model_missing_named" to "%s 尚未下载，点击上方下载或 adb push 到：\n%s",
        "local_switched_model" to "已切换至本地 %s",
        "model_download_done" to "下载完成，模型已就绪",
        "model_download_done_verified" to "下载完成，SHA-256 校验通过（%s…）",
        "model_download_done_unverified" to "下载完成（自定义未验证源，SHA-256: %s…）",

        "btn_add_asr" to "添加自定义 API / 多模态大模型",
        "asr_active_badge" to "当前",
        "asr_btn_enabled" to "已启用",
        "asr_btn_use" to "设为默认",
        "asr_btn_edit" to "编辑",
        "asr_btn_delete" to "删除",

        "label_polish_style" to "润色风格",
        "polish_raw_title" to "直出原文",
        "polish_raw_short" to "原文",
        "polish_clean_title" to "轻量润色（去口癖/修标点）",
        "polish_clean_short" to "润色",
        "polish_formal_title" to "精简书面语",
        "polish_formal_short" to "书面",
        "polish_en_title" to "直接转写为自然英文",
        "polish_en_short" to "译英文",
        "polish_custom_title" to "自定义提示词",
        "polish_custom_short" to "自定义",
        "llm_custom_prompt_hint" to "自定义润色 System Prompt",
        "llm_base_url_hint" to "LLM Base URL（如 https://api.deepseek.com/v1）",
        "llm_model_hint" to "模型名称（如 deepseek-chat / qwen2.5:7b）",
        "llm_key_hint" to "LLM API Key（硬件加密；Ollama 可留空）",
        "key_saved_masked_hint" to "已硬件加密保存（%s），留空则保持不变",
        "btn_save_llm" to "保存配置",
        "btn_test_llm" to "测试连通性",
        "llm_test_running" to "正在测试连通性与响应延迟…",
        "llm_test_ok_header" to "连通性通过 · HTTP %d · 延迟 %d ms",
        "llm_test_fail_header" to "连通性失败 · 耗时 %d ms",
        "llm_test_meta" to "节点：%s（%s） · 模型：%s",
        "llm_test_tokens" to " · Tokens：%d",
        "llm_test_sample_in" to "基准输入：%s",
        "llm_test_sample_out" to "润色输出：%s",

        "btn_export_history" to "复制 JSON",
        "btn_clear_history" to "清空",
        "history_empty" to "暂无本地转写记录，全部仅保存在本机。",
        "history_count_preview" to "共 %d 条记录，展示最近 %d 条",
        "section_clipboard" to "剪贴板快捷记录（仅前台、加密且 1 小时过期）",
        "section_sound_cues" to "按住/松开语音提示音（独立通道，不受媒体/系统静音影响）",
        "clipboard_enabled_notice" to "已开启剪贴板记录：仅键盘显示时读取，已过滤敏感串，1 小时自动过期",

        "ime_clip_paste_prefix" to "粘贴：%s",
        "ime_clip_title" to "剪贴板历史 · 仅本机",
        "ime_clip_empty" to "暂无复制记录。复制文字后打开输入法即可快捷粘贴。",
        "ime_clip_back" to "返回语音",
        "ime_clip_clear" to "清空",
        "ime_clip_pasted" to "已粘贴剪贴板内容",

        "ime_hint_ready" to "按住光球松手识别 · 轻点持续录音",
        "ime_hint_need_perm" to "需要麦克风权限才能语音输入",
        "ime_hint_need_model" to "本地模型尚未就绪，点击右上角设置下载",
        "ime_hint_recording" to "正在录音 %s · 上滑取消",
        "ime_hint_handsfree" to "持续录音 %s · 点击光球结束",
        "ime_hint_cancel" to "松开手指即可取消本段录音",
        "ime_hint_cancelled" to "已取消录音",
        "ime_hint_too_short" to "说话时间太短，请再试一次",
        "ime_hint_committed" to "已上屏 (%s)",
        "ime_hint_sensitive_ok" to "已上屏（隐私框免历史/免外传）",
        "ime_hint_sensitive_block" to "密码框已禁止外部 API，请切回纯本地模型",
        "ime_btn_grant" to "去授权",
        "ime_btn_undo" to "撤回",
        "ime_key_send" to "发送",
        "ime_key_search" to "搜索",
        "ime_key_done" to "完成",
        "ime_key_go" to "前往",
        "ime_key_next" to "下一项",
        "ime_key_newline" to "换行"
    )

    val enStrings: Map<String, String> = mapOf(
        "app_subtitle" to "Privacy-first voice keyboard",
        "tab_voice" to "Voice",
        "tab_engines" to "Engines",
        "tab_settings" to "Settings",
        "setup_banner_title" to "Complete setup to start dictating",
        "copied" to "Copied to clipboard",

        "section_hero" to "Voice Orb",
        "section_appearance" to "Appearance & Language",
        "section_privacy" to "Privacy Firewall",
        "section_local_model" to "Offline Models",
        "section_asr_engines" to "Speech Engines",
        "section_llm_polish" to "AI Polish",
        "section_ime_setup" to "Keyboard & Permissions",
        "section_history" to "Local History",

        "label_theme" to "Theme",
        "theme_dark" to "Obsidian",
        "theme_light" to "Frost",
        "theme_system" to "System",

        "label_language" to "Language",
        "btn_manage_lang_packs" to "Packs",
        "lang_pack_dialog_title" to "UI Language Packs",
        "lang_pack_url_hint" to "Language Pack JSON URL (https://...)",
        "btn_download_pack" to "Download",
        "btn_import_pack" to "Import .json",
        "btn_export_pack_tpl" to "Copy EN Template",
        "lang_pack_installed_title" to "Installed languages:",
        "lang_pack_switched" to "Switched UI language: %s",
        "lang_pack_deleted" to "Removed language pack: %s",

        "orb_tap_test" to "Tap Test",
        "orb_tap_stop" to "Tap Stop",
        "orb_recognizing" to "Working",
        "orb_hold_speak" to "Hold Speak",
        "orb_listening" to "Listening",
        "orb_release_cancel" to "Release Cancel",
        "orb_tap_done" to "Tap Done",

        "test_hint_idle" to "Tap the orb above to record a test phrase.",
        "test_hint_listening" to "Listening, tap the orb again to transcribe.",
        "test_hint_too_short" to "Speech too short, please try again.",
        "sandbox_hint" to "Tap here to test the system voice keyboard",

        "btn_mic_perm" to "Mic Perm",
        "btn_enable_ime" to "Enable IME",
        "btn_pick_ime" to "Set Default",

        "setup_mic_ok" to "Microphone permission granted",
        "setup_mic_no" to "Microphone permission required",
        "setup_ime_ok" to "System IME enabled",
        "setup_ime_no" to "System IME disabled",
        "setup_def_ok" to "Default keyboard: LocalVoice",
        "setup_def_other" to "Default keyboard: Other",

        "privacy_local_short" to "Local",
        "privacy_lan_short" to "LAN Only",
        "privacy_api_short" to "Custom API",
        "privacy_local_desc" to "Blocks all voice & text network requests. Uses on-device offline models exclusively.",
        "privacy_lan_desc" to "Allows only localhost, 192.168.x.x, 10.x.x.x, and 172.16-31.x.x LAN addresses.",
        "privacy_api_desc" to "Allows sending audio/text to your configured HTTPS API or LLM endpoints.",
        "privacy_switched" to "Privacy mode: %s",
        "scope_local" to "On-Device",
        "scope_lan" to "LAN",
        "scope_external" to "External API",
        "scope_invalid" to "Invalid",
        "strict_local_download_title" to "Strict Local Mode Active",
        "strict_local_download_msg" to "Strict Local blocks all voice and text uploads. This action only downloads offline files without uploading user data. Continue?",
        "btn_continue_download" to "Download Anyway",

        "local_tab_sensevoice" to "SenseVoice · Multi",
        "local_tab_paraformer" to "Paraformer · ZH-EN",
        "local_tab_firered" to "FireRed2 · 496M",
        "local_tab_qwen3" to "Qwen3 LLM · 838M",
        "source_modelscope" to "ModelScope (CN)",
        "source_github" to "GitHub (Global)",
        "source_switched_ms" to "Switched to ModelScope mirror",
        "source_switched_gh" to "Switched to GitHub official release",
        "model_url_hint" to "Model URL (ModelScope direct or .tar.bz2)",
        "btn_download_model" to "Download",
        "btn_import_model" to "Import",
        "btn_delete_model" to "Delete",
        "model_ready" to "SenseVoice Ready (%s MB)\n%s",
        "model_missing" to "Local SenseVoice model not found. Download above or adb push to:\n%s",
        "model_ready_named" to "%s Ready (%s MB)\n%s",
        "model_missing_named" to "%s not downloaded yet. Download above or adb push to:\n%s",
        "local_switched_model" to "Switched to local %s",
        "model_download_done" to "Download complete",
        "model_download_done_verified" to "Downloaded & SHA-256 verified (%s...)",
        "model_download_done_unverified" to "Downloaded (unverified custom source, SHA-256: %s...)",

        "btn_add_asr" to "Add Custom API / Multimodal LLM",
        "asr_active_badge" to "Active",
        "asr_btn_enabled" to "Active",
        "asr_btn_use" to "Use",
        "asr_btn_edit" to "Edit",
        "asr_btn_delete" to "Delete",

        "label_polish_style" to "Polish Style",
        "polish_raw_title" to "Raw Transcript",
        "polish_raw_short" to "Raw",
        "polish_clean_title" to "Clean (Fillers & Punctuation)",
        "polish_clean_short" to "Clean",
        "polish_formal_title" to "Concise Formal",
        "polish_formal_short" to "Formal",
        "polish_en_title" to "Translate to English",
        "polish_en_short" to "To EN",
        "polish_custom_title" to "Custom Prompt",
        "polish_custom_short" to "Custom",
        "llm_custom_prompt_hint" to "Custom Polish System Prompt",
        "llm_base_url_hint" to "LLM Base URL (e.g. https://api.deepseek.com/v1)",
        "llm_model_hint" to "Model ID (e.g. deepseek-chat / qwen2.5:7b)",
        "llm_key_hint" to "LLM API Key (Hardware encrypted; blank for Ollama)",
        "key_saved_masked_hint" to "Encrypted (%s); leave blank to keep",
        "btn_save_llm" to "Save Config",
        "btn_test_llm" to "Test Link",
        "llm_test_running" to "Testing connectivity & latency...",
        "llm_test_ok_header" to "Connected · HTTP %d · %d ms",
        "llm_test_fail_header" to "Connection Failed · %d ms",
        "llm_test_meta" to "Host: %s (%s) · Model: %s",
        "llm_test_tokens" to " · Tokens: %d",
        "llm_test_sample_in" to "Benchmark In: %s",
        "llm_test_sample_out" to "Polished Out: %s",

        "btn_export_history" to "Copy JSON",
        "btn_clear_history" to "Clear",
        "history_empty" to "No local transcripts yet (stored on device only).",
        "history_count_preview" to "%d entries, showing latest %d",
        "section_clipboard" to "Clipboard History (Foreground, Encrypted, 1h TTL)",
        "section_sound_cues" to "Hold/Release Sound Cues (Independent channel)",
        "clipboard_enabled_notice" to "Clipboard history enabled: foreground-only, sensitive strings filtered, 1h expiry",

        "ime_clip_paste_prefix" to "Paste: %s",
        "ime_clip_title" to "Clipboard · On-Device",
        "ime_clip_empty" to "No clipboard items yet. Copy text to paste here quickly.",
        "ime_clip_back" to "Voice",
        "ime_clip_clear" to "Clear",
        "ime_clip_pasted" to "Pasted from clipboard",

        "ime_hint_ready" to "Hold orb to speak · Tap for hands-free",
        "ime_hint_need_perm" to "Microphone permission required",
        "ime_hint_need_model" to "Offline model missing, tap Settings to download",
        "ime_hint_recording" to "Recording %s · Slide up to cancel",
        "ime_hint_handsfree" to "Recording %s · Tap orb to finish",
        "ime_hint_cancel" to "Release finger to cancel recording",
        "ime_hint_cancelled" to "Recording cancelled",
        "ime_hint_too_short" to "Speech too short, try again",
        "ime_hint_committed" to "Inserted (%s)",
        "ime_hint_sensitive_ok" to "Inserted (Privacy field: no history/cloud)",
        "ime_hint_sensitive_block" to "External APIs blocked in password fields; switch to Local",
        "ime_btn_grant" to "Grant",
        "ime_btn_undo" to "Undo",
        "ime_key_send" to "Send",
        "ime_key_search" to "Search",
        "ime_key_done" to "Done",
        "ime_key_go" to "Go",
        "ime_key_next" to "Next",
        "ime_key_newline" to "Return"
    )
}

class LanguagePackManager(private val context: Context) {

    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private val client = NetworkPolicyGuard.createSafeDownloadOkHttpClient(15, 30)

    private fun packsDir(): File = File(context.filesDir, "lang_packs").apply { mkdirs() }

    fun listInstalledPacks(): List<LanguagePackMeta> {
        val list = mutableListOf(
            LanguagePackMeta("zh-CN", "简体中文", isBuiltIn = true),
            LanguagePackMeta("en", "English", isBuiltIn = true)
        )
        val files = packsDir().listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: emptyArray()
        for (file in files.sortedBy { it.name }) {
            val code = file.name.removeSuffix(".json")
            if (code == "zh-CN" || code == "en" || !isValidCode(code)) continue
            val parsed = parsePackJson(file.readText(StandardCharsets.UTF_8)).getOrNull()
            if (parsed != null) {
                list.add(LanguagePackMeta(parsed.code, parsed.name, isBuiltIn = false))
            }
        }
        return list
    }

    fun loadCustomStrings(code: String): Map<String, String> {
        if (!isValidCode(code)) return emptyMap()
        val file = File(packsDir(), "$code.json")
        if (!file.exists()) return emptyMap()
        return parsePackJson(file.readText(StandardCharsets.UTF_8))
            .getOrNull()?.strings ?: emptyMap()
    }

    suspend fun downloadLanguagePack(url: String): Result<LanguagePackMeta> = withContext(Dispatchers.IO) {
        val cleaned = url.trim()
        try {
            NetworkPolicyGuard.executeDownloadWithSafeRedirects(client, cleaned).use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException("HTTP ${resp.code}"))
                }
                val body = resp.body ?: return@withContext Result.failure(IllegalStateException("Empty body"))
                if (body.contentLength() > MAX_PACK_BYTES) {
                    return@withContext Result.failure(SecurityException("语言包体积超过 1MB 上限"))
                }
                val jsonText = readStreamLimited(body.byteStream(), MAX_PACK_BYTES)
                saveFromJsonText(jsonText)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun importLanguagePackFromUri(uri: Uri): Result<LanguagePackMeta> = withContext(Dispatchers.IO) {
        try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return@withContext Result.failure(IllegalStateException("无法打开所选语言包文件"))
            stream.use { input ->
                val jsonText = readStreamLimited(input, MAX_PACK_BYTES)
                saveFromJsonText(jsonText)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun deletePack(code: String): Boolean {
        if (code == "zh-CN" || code == "en" || !isValidCode(code)) return false
        val target = File(packsDir(), "$code.json")
        return target.exists() && target.delete()
    }

    fun exportTemplateJson(): String {
        val exportable = UiI18n.enStrings.filterKeys { it !in UiI18n.PROTECTED_SECURITY_KEYS }
        val root = JsonObject().apply {
            addProperty("code", "ja")
            addProperty("name", "日本語")
            add("strings", gson.toJsonTree(exportable))
        }
        return gson.toJson(root)
    }

    private fun saveFromJsonText(jsonText: String): Result<LanguagePackMeta> {
        val parsed = parsePackJson(jsonText).getOrElse { return Result.failure(it) }
        val outFile = File(packsDir(), "${parsed.code}.json")
        val normalized = JsonObject().apply {
            addProperty("code", parsed.code)
            addProperty("name", parsed.name)
            add("strings", gson.toJsonTree(parsed.strings))
        }
        outFile.writeText(gson.toJson(normalized), StandardCharsets.UTF_8)
        return Result.success(LanguagePackMeta(parsed.code, parsed.name, isBuiltIn = false))
    }

    private fun readStreamLimited(input: InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n == -1) break
            total += n
            if (total > maxBytes) {
                throw SecurityException("语言包体积超过 1MB 安全上限")
            }
            out.write(buf, 0, n)
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    companion object {
        private const val MAX_PACK_BYTES = 1024 * 1024
        private val CODE_REGEX = Regex("^[a-zA-Z0-9_-]{2,16}$")

        fun isValidCode(code: String): Boolean = CODE_REGEX.matches(code)

        fun parsePackJson(jsonText: String): Result<ParsedLanguagePack> {
            return try {
                val obj = Gson().fromJson(jsonText, JsonObject::class.java)
                    ?: return Result.failure(IllegalArgumentException("JSON 格式无效"))
                val code = obj.get("code")?.asString?.trim().orEmpty()
                val name = obj.get("name")?.asString?.trim().orEmpty()
                if (!isValidCode(code) || code == "zh-CN" || code == "en") {
                    return Result.failure(
                        IllegalArgumentException("语言代码无效：$code（需 2~16 位字母/数字/_/-，且不能覆盖内置 zh-CN/en）")
                    )
                }
                if (name.isEmpty()) {
                    return Result.failure(IllegalArgumentException("缺少语言名称 name 字段"))
                }
                val strObj = obj.getAsJsonObject("strings")
                    ?: return Result.failure(IllegalArgumentException("缺少 strings 翻译对象"))
                val map = mutableMapOf<String, String>()
                for ((k, v) in strObj.entrySet()) {
                    if (v.isJsonPrimitive) {
                        val candidate = v.asString
                        if (UiI18n.isSafeTranslationValue(k, candidate)) {
                            map[k] = candidate
                        }
                    }
                }
                if (map.isEmpty()) {
                    return Result.failure(IllegalArgumentException("strings 中没有通过安全校验的翻译条目"))
                }
                Result.success(ParsedLanguagePack(code, name, map))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }
}
