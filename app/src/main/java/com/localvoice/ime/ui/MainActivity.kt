package com.localvoice.ime.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.localvoice.ime.R
import com.localvoice.ime.asr.LocalModelManager
import com.localvoice.ime.asr.LocalSherpaAsrEngine
import com.localvoice.ime.asr.TranscriptionPipeline
import com.localvoice.ime.audio.PcmAudioRecorder
import com.localvoice.ime.audio.VoiceCuePlayer
import com.localvoice.ime.data.AppConfig
import com.localvoice.ime.data.AsrProviderType
import com.localvoice.ime.data.ConfigRepository
import com.localvoice.ime.data.HistoryRepository
import com.localvoice.ime.data.LocalModelType
import com.localvoice.ime.data.PolishMode
import com.localvoice.ime.data.PresetTemplates
import com.localvoice.ime.data.PrivacyMode
import com.localvoice.ime.data.ThemeMode
import com.localvoice.ime.databinding.ActivityMainBinding
import com.localvoice.ime.i18n.LanguagePackManager
import com.localvoice.ime.i18n.UiI18n
import com.localvoice.ime.ime.LiquidPrismOrbView
import com.localvoice.ime.ime.VoiceImeService
import com.localvoice.ime.llm.LlmPostProcessor
import com.localvoice.ime.security.NetworkPolicyGuard
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private enum class MainTab { VOICE, ENGINES, SETTINGS }

    private lateinit var binding: ActivityMainBinding
    private lateinit var configRepo: ConfigRepository
    private lateinit var historyRepo: HistoryRepository
    private lateinit var modelManager: LocalModelManager
    private lateinit var langPackManager: LanguagePackManager
    private lateinit var pipeline: TranscriptionPipeline
    private lateinit var cuePlayer: VoiceCuePlayer
    private val llmProcessor = LlmPostProcessor()
    private val recorder = PcmAudioRecorder()

    private var activeTab = MainTab.VOICE
    private var selectedLocalModelTab = LocalModelType.SENSE_VOICE
    private var isTestingVoice = false
    private var suppressUiListeners = false
    private var lastTranscriptOnly = ""
    private var langDialogStatusView: TextView? = null
    private var langDialogListContainer: LinearLayout? = null
    private val softEaseInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        toast(if (granted) UiI18n.t("setup_mic_ok") else UiI18n.t("setup_mic_no"))
        refreshSetupStatus()
    }

    private val importModelLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) importSelectedModelFiles(uris)
    }

    private val importLangPackLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val res = langPackManager.importLanguagePackFromUri(uri)
            res.onSuccess { meta ->
                configRepo.updateConfig { it.copy(uiLanguage = meta.code) }
                UiI18n.reload(this@MainActivity, meta.code)
                langDialogStatusView?.text = UiI18n.t("lang_pack_switched", meta.name)
                refreshLanguagePackDialogList()
                applyLocalizedTexts()
            }.onFailure { err ->
                langDialogStatusView?.text = err.message ?: "Import failed"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        configRepo = ConfigRepository(this)
        langPackManager = LanguagePackManager(this)
        val initialConfig = configRepo.loadConfig()
        val initialAsr = initialConfig.activeAsrProfile()
        if (initialAsr.type == AsrProviderType.LOCAL_SHERPA) {
            selectedLocalModelTab = initialAsr.useLocalModelType
        }
        UiI18n.reload(this, initialConfig.uiLanguage)
        applyNightMode(initialConfig.themeMode)

        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (savedInstanceState != null) {
            val savedName = savedInstanceState.getString(KEY_ACTIVE_TAB)
            activeTab = MainTab.entries.firstOrNull { it.name == savedName } ?: MainTab.VOICE
        }

        historyRepo = HistoryRepository(this)
        modelManager = LocalModelManager(this)
        pipeline = TranscriptionPipeline(this)
        cuePlayer = VoiceCuePlayer(this)

        setupNavigation()
        setupQuickActions()
        setupAppearanceSection()
        setupPrivacySection()
        setupTestVoiceBox()
        setupLocalModelSection()
        setupAsrProfilesSection()
        setupLlmSection()
        setupHistorySection()
        attachInteractiveMotion()

        renderAll()
        switchTab(activeTab, animate = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_ACTIVE_TAB, activeTab.name)
    }

    override fun onResume() {
        super.onResume()
        val cfg = configRepo.loadConfig()
        UiI18n.reload(this, cfg.uiLanguage)
        updatePrivacySegment(cfg.privacyMode)
        updateHeaderPrivacyBadge(cfg.privacyMode)
        binding.tvPrivacyDesc.text = UiI18n.privacyDesc(cfg.privacyMode)
        renderPolishModeChips(cfg.polishMode)
        renderAsrProfiles()
        refreshSetupStatus()
        refreshLocalModelStatus()
        refreshHistoryPreview()
        updateHeroSummary()
    }

    override fun onDestroy() {
        recorder.cancel()
        cuePlayer.release()
        super.onDestroy()
    }

    private fun attachInteractiveMotion() {
        val controls = listOf(
            binding.pillHeaderPrivacy,
            binding.navTabVoice,
            binding.navTabEngines,
            binding.navTabSettings,
            binding.btnBannerMic,
            binding.btnBannerIme,
            binding.btnBannerDefault,
            binding.btnCopyResult,
            binding.btnRequestMic,
            binding.btnEnableIme,
            binding.btnPickIme,
            binding.btnDownloadModel,
            binding.btnImportModel,
            binding.btnDeleteModel,
            binding.btnAddAsrProfile,
            binding.btnSaveLlm,
            binding.btnTestLlm,
            binding.btnExportHistory,
            binding.btnClearHistory,
            binding.btnManageLangPacks
        )
        controls.forEach { MotionFeedback.attachPressScale(it) }
    }

    private fun setupNavigation() {
        binding.navTabVoice.setOnClickListener { switchTab(MainTab.VOICE, animate = true) }
        binding.navTabEngines.setOnClickListener { switchTab(MainTab.ENGINES, animate = true) }
        binding.navTabSettings.setOnClickListener { switchTab(MainTab.SETTINGS, animate = true) }
        binding.pillHeaderPrivacy.setOnClickListener { cyclePrivacyModeFromHeader() }
        binding.pillHeaderPrivacy.setOnLongClickListener {
            switchTab(MainTab.SETTINGS, animate = true)
            true
        }
    }

    private fun cyclePrivacyModeFromHeader() {
        val current = configRepo.loadConfig().privacyMode
        val next = when (current) {
            PrivacyMode.STRICT_LOCAL -> PrivacyMode.LAN_ONLY
            PrivacyMode.LAN_ONLY -> PrivacyMode.CUSTOM_API
            PrivacyMode.CUSTOM_API -> PrivacyMode.STRICT_LOCAL
        }
        selectPrivacyMode(next)
        binding.pillHeaderPrivacy.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (!MotionFeedback.isReducedMotion(this)) {
            binding.pillHeaderPrivacy.animate().cancel()
            binding.pillHeaderPrivacy.alpha = 0.65f
            binding.pillHeaderPrivacy.animate()
                .alpha(1f)
                .setDuration(180L)
                .setInterpolator(softEaseInterpolator)
                .start()
        }
        toast(UiI18n.t("privacy_switched", UiI18n.privacyShort(next)))
    }

    private fun switchTab(tab: MainTab, animate: Boolean) {
        val previousTab = activeTab
        val pageMap = mapOf(
            MainTab.VOICE to binding.pageVoice,
            MainTab.ENGINES to binding.pageEngines,
            MainTab.SETTINGS to binding.pageSettings
        )
        if (animate && tab == previousTab) {
            pageMap[tab]?.smoothScrollTo(0, 0)
            return
        }

        activeTab = tab
        styleNavTab(binding.navTabVoice, binding.ivTabVoice, binding.tvTabVoice, tab == MainTab.VOICE)
        styleNavTab(binding.navTabEngines, binding.ivTabEngines, binding.tvTabEngines, tab == MainTab.ENGINES)
        styleNavTab(binding.navTabSettings, binding.ivTabSettings, binding.tvTabSettings, tab == MainTab.SETTINGS)

        val reduced = MotionFeedback.isReducedMotion(this)
        if (!animate || reduced) {
            for ((t, page) in pageMap) {
                page.animate().cancel()
                if (t == tab) {
                    page.visibility = View.VISIBLE
                    page.alpha = 1f
                    page.translationX = 0f
                    page.translationY = 0f
                } else {
                    page.visibility = View.GONE
                    page.alpha = 1f
                    page.translationX = 0f
                    page.translationY = 0f
                }
            }
            return
        }

        val direction = if (tab.ordinal > previousTab.ordinal) 1f else -1f
        val shiftPx = 14f * resources.displayMetrics.density

        for ((_, page) in pageMap) {
            page.animate().cancel()
        }

        for ((t, page) in pageMap) {
            when (t) {
                tab -> {
                    page.bringToFront()
                    page.visibility = View.VISIBLE
                    page.alpha = 0f
                    page.translationY = 0f
                    page.translationX = direction * shiftPx
                    page.animate()
                        .alpha(1f)
                        .translationX(0f)
                        .setDuration(260L)
                        .setInterpolator(softEaseInterpolator)
                        .withLayer()
                        .start()
                }
                previousTab -> {
                    if (page.visibility == View.VISIBLE) {
                        page.animate()
                            .alpha(0f)
                            .translationX(-direction * shiftPx * 0.65f)
                            .setDuration(190L)
                            .setInterpolator(softEaseInterpolator)
                            .withLayer()
                            .withEndAction {
                                if (activeTab != t) {
                                    page.visibility = View.GONE
                                    page.alpha = 1f
                                    page.translationX = 0f
                                }
                            }
                            .start()
                    } else {
                        page.visibility = View.GONE
                    }
                }
                else -> {
                    page.visibility = View.GONE
                    page.alpha = 1f
                    page.translationX = 0f
                    page.translationY = 0f
                }
            }
        }
    }

    private fun styleNavTab(container: LinearLayout, icon: ImageView, label: TextView, selected: Boolean) {
        if (selected) {
            container.setBackgroundResource(R.drawable.bg_nav_item_active)
            icon.setColorFilter(ContextCompat.getColor(this, R.color.prism_cyan))
            label.setTextColor(ContextCompat.getColor(this, R.color.prism_text_primary))
            label.setTypeface(null, Typeface.BOLD)
        } else {
            container.background = null
            icon.setColorFilter(ContextCompat.getColor(this, R.color.prism_text_secondary))
            label.setTextColor(ContextCompat.getColor(this, R.color.prism_text_secondary))
            label.setTypeface(null, Typeface.NORMAL)
        }
    }

    private fun applyNightMode(mode: ThemeMode) {
        val target = when (mode) {
            ThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
            ThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            ThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        if (AppCompatDelegate.getDefaultNightMode() != target) {
            AppCompatDelegate.setDefaultNightMode(target)
        }
    }

    private fun isLightResolved(): Boolean {
        return when (configRepo.loadConfig().themeMode) {
            ThemeMode.LIGHT -> true
            ThemeMode.DARK -> false
            ThemeMode.SYSTEM ->
                (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) !=
                    Configuration.UI_MODE_NIGHT_YES
        }
    }

    private fun setupQuickActions() {
        val onMic = View.OnClickListener { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
        val onIme = View.OnClickListener { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        val onPick = View.OnClickListener {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showInputMethodPicker()
        }
        binding.btnRequestMic.setOnClickListener(onMic)
        binding.btnBannerMic.setOnClickListener(onMic)
        binding.btnEnableIme.setOnClickListener(onIme)
        binding.btnBannerIme.setOnClickListener(onIme)
        binding.btnPickIme.setOnClickListener(onPick)
        binding.btnBannerDefault.setOnClickListener(onPick)
    }

    private fun setupAppearanceSection() {
        binding.segThemeDark.setOnClickListener { selectThemeMode(ThemeMode.DARK) }
        binding.segThemeLight.setOnClickListener { selectThemeMode(ThemeMode.LIGHT) }
        binding.segThemeSystem.setOnClickListener { selectThemeMode(ThemeMode.SYSTEM) }
        binding.btnManageLangPacks.setOnClickListener { showLanguagePackDialog() }
    }

    private fun selectThemeMode(mode: ThemeMode) {
        val current = configRepo.loadConfig().themeMode
        if (current == mode) return
        configRepo.updateConfig { it.copy(themeMode = mode) }
        updateThemeSegment(mode)
        applyNightMode(mode)
    }

    private fun updateThemeSegment(mode: ThemeMode) {
        styleSegmentItem(binding.segThemeDark, mode == ThemeMode.DARK)
        styleSegmentItem(binding.segThemeLight, mode == ThemeMode.LIGHT)
        styleSegmentItem(binding.segThemeSystem, mode == ThemeMode.SYSTEM)
    }

    private fun renderLanguageChips(activeCode: String) {
        binding.containerLanguageChips.removeAllViews()
        val packs = langPackManager.listInstalledPacks()
        val padH = (14 * resources.displayMetrics.density).toInt()
        val padV = (7 * resources.displayMetrics.density).toInt()
        for (pack in packs) {
            val selected = pack.code == activeCode
            val tv = TextView(this).apply {
                text = pack.name
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(padH, padV, padH, padV)
                setOnClickListener {
                    configRepo.updateConfig { it.copy(uiLanguage = pack.code) }
                    UiI18n.reload(this@MainActivity, pack.code)
                    applyLocalizedTexts()
                    toast(UiI18n.t("lang_pack_switched", pack.name))
                }
            }
            styleSegmentItem(tv, selected)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            binding.containerLanguageChips.addView(tv, lp)
        }
    }

    private fun showLanguagePackDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_language_packs, null)
        val containerInstalled = view.findViewById<LinearLayout>(R.id.containerInstalledPacks)
        val etUrl = view.findViewById<EditText>(R.id.etLangPackUrl)
        val btnDownload = view.findViewById<MaterialButton>(R.id.btnDownloadLangPack)
        val btnImport = view.findViewById<MaterialButton>(R.id.btnImportLangPack)
        val btnTemplate = view.findViewById<MaterialButton>(R.id.btnExportLangTemplate)
        val tvStatus = view.findViewById<TextView>(R.id.tvLangPackStatus)
        val tvLabel = view.findViewById<TextView>(R.id.tvLangPackInstalledLabel)

        tvLabel.text = UiI18n.t("lang_pack_installed_title")
        etUrl.hint = UiI18n.t("lang_pack_url_hint")
        btnDownload.text = UiI18n.t("btn_download_pack")
        btnImport.text = UiI18n.t("btn_import_pack")
        btnTemplate.text = UiI18n.t("btn_export_pack_tpl")

        langDialogStatusView = tvStatus
        langDialogListContainer = containerInstalled
        refreshLanguagePackDialogList()

        btnDownload.setOnClickListener {
            val url = etUrl.text?.toString()?.trim().orEmpty()
            if (url.isEmpty()) return@setOnClickListener
            confirmDownloadIfStrictLocal {
                btnDownload.isEnabled = false
                tvStatus.text = "..."
                lifecycleScope.launch {
                    val res = langPackManager.downloadLanguagePack(url)
                    btnDownload.isEnabled = true
                    res.onSuccess { meta ->
                        configRepo.updateConfig { it.copy(uiLanguage = meta.code) }
                        UiI18n.reload(this@MainActivity, meta.code)
                        tvStatus.text = UiI18n.t("lang_pack_switched", meta.name)
                        refreshLanguagePackDialogList()
                        applyLocalizedTexts()
                    }.onFailure { err ->
                        tvStatus.text = err.message ?: "Download failed"
                    }
                }
            }
        }

        btnImport.setOnClickListener {
            importLangPackLauncher.launch(arrayOf("application/json", "*/*"))
        }

        btnTemplate.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("LocalVoiceLangTemplate", langPackManager.exportTemplateJson()))
            tvStatus.text = UiI18n.t("copied")
        }

        MaterialAlertDialogBuilder(this, R.style.Theme_LocalVoiceIME_Dialog)
            .setTitle(UiI18n.t("lang_pack_dialog_title"))
            .setView(view)
            .setPositiveButton("OK", null)
            .setOnDismissListener {
                langDialogStatusView = null
                langDialogListContainer = null
            }
            .show()
    }

    private fun refreshLanguagePackDialogList() {
        val container = langDialogListContainer ?: return
        container.removeAllViews()
        val activeCode = configRepo.loadConfig().uiLanguage
        for (pack in langPackManager.listInstalledPacks()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val pv = (6 * resources.displayMetrics.density).toInt()
                setPadding(0, pv, 0, pv)
            }
            val tv = TextView(this).apply {
                text = (if (pack.code == activeCode) "● " else "○ ") + "${pack.name} (${pack.code})"
                textSize = 14f
                setTextColor(
                    ContextCompat.getColor(
                        context,
                        if (pack.code == activeCode) R.color.prism_cyan else R.color.prism_text_primary
                    )
                )
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    configRepo.updateConfig { it.copy(uiLanguage = pack.code) }
                    UiI18n.reload(this@MainActivity, pack.code)
                    refreshLanguagePackDialogList()
                    applyLocalizedTexts()
                }
            }
            row.addView(tv)
            if (!pack.isBuiltIn) {
                val btnDel = TextView(this).apply {
                    text = UiI18n.t("asr_btn_delete")
                    textSize = 13f
                    setTextColor(ContextCompat.getColor(context, R.color.prism_coral))
                    setPadding(16, 4, 4, 4)
                    setOnClickListener {
                        langPackManager.deletePack(pack.code)
                        if (configRepo.loadConfig().uiLanguage == pack.code) {
                            configRepo.updateConfig { it.copy(uiLanguage = "zh-CN") }
                            UiI18n.reload(this@MainActivity, "zh-CN")
                        }
                        langDialogStatusView?.text = UiI18n.t("lang_pack_deleted", pack.name)
                        refreshLanguagePackDialogList()
                        applyLocalizedTexts()
                    }
                }
                row.addView(btnDel)
            }
            container.addView(row)
        }
    }

    private fun setupPrivacySection() {
        binding.segPrivacyLocal.setOnClickListener { selectPrivacyMode(PrivacyMode.STRICT_LOCAL) }
        binding.segPrivacyLan.setOnClickListener { selectPrivacyMode(PrivacyMode.LAN_ONLY) }
        binding.segPrivacyApi.setOnClickListener { selectPrivacyMode(PrivacyMode.CUSTOM_API) }
    }

    private fun selectPrivacyMode(mode: PrivacyMode) {
        configRepo.updateConfig { it.withPrivacyMode(mode) }
        updatePrivacySegment(mode)
        updateHeaderPrivacyBadge(mode)
        binding.tvPrivacyDesc.text = UiI18n.privacyDesc(mode)
        renderAsrProfiles()
        updateHeroSummary()
    }

    private fun updatePrivacySegment(mode: PrivacyMode) {
        styleSegmentItem(binding.segPrivacyLocal, mode == PrivacyMode.STRICT_LOCAL, R.color.prism_emerald)
        styleSegmentItem(binding.segPrivacyLan, mode == PrivacyMode.LAN_ONLY, R.color.prism_cyan)
        styleSegmentItem(binding.segPrivacyApi, mode == PrivacyMode.CUSTOM_API, R.color.prism_amber)
    }

    private fun updateHeaderPrivacyBadge(mode: PrivacyMode) {
        val colorRes = when (mode) {
            PrivacyMode.STRICT_LOCAL -> R.color.prism_emerald
            PrivacyMode.LAN_ONLY -> R.color.prism_cyan
            PrivacyMode.CUSTOM_API -> R.color.prism_amber
        }
        val tint = ContextCompat.getColor(this, colorRes)
        binding.tvHeaderPrivacy.text = UiI18n.privacyShort(mode)
        binding.tvHeaderPrivacy.setTextColor(tint)
        binding.ivHeaderShield.setColorFilter(tint)
    }

    private fun setupTestVoiceBox() {
        val isLight = isLightResolved()
        binding.orbTestVoice.setLightTheme(isLight)
        binding.heroWaveformView.setLightTheme(isLight)
        binding.orbTestVoice.setState(LiquidPrismOrbView.OrbState.IDLE)
        binding.orbTestVoice.setLabel(UiI18n.t("orb_tap_test"))

        binding.btnCopyResult.setOnClickListener {
            val content = lastTranscriptOnly.ifBlank { binding.tvTestResult.text?.toString().orEmpty() }
            if (content.isBlank()) return@setOnClickListener
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("LocalVoiceTranscript", content))
            toast(UiI18n.t("copied"))
        }

        binding.orbTestVoice.setOnClickListener {
            if (isTestingVoice) return@setOnClickListener
            if (!hasMicPermission()) {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                return@setOnClickListener
            }
            if (!recorder.isRecording) {
                val cfg = configRepo.loadConfig()
                binding.orbTestVoice.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                val playedCue = cuePlayer.playStart(cfg.enableSoundCues)
                val started = recorder.start(
                    scope = lifecycleScope,
                    onLevel = {},
                    onElapsedMs = { ms ->
                        val sec = String.format(Locale.US, "%.1fs", ms / 1000.0)
                        binding.tvHeroLatency.text = sec
                    },
                    onAutoStopped = { pcm ->
                        binding.orbTestVoice.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        cuePlayer.playStop(configRepo.loadConfig().enableSoundCues)
                        runTestPipeline(pcm)
                    },
                    onError = { msg ->
                        binding.heroWaveformView.setRecordingActive(false)
                        binding.orbTestVoice.setState(LiquidPrismOrbView.OrbState.IDLE)
                        binding.orbTestVoice.setLabel(UiI18n.t("orb_tap_test"))
                        binding.tvTestResult.text = msg
                    },
                    skipInitialRecordMs = if (playedCue) 165L else 0L,
                    onSpectrum = { frame ->
                        binding.orbTestVoice.updateSpectrum(frame.low, frame.mid, frame.high, frame.level)
                        binding.heroWaveformView.updateSpectrum(frame.low, frame.mid, frame.high, frame.level)
                    }
                )
                if (started) {
                    binding.heroWaveformView.setRecordingActive(true)
                    binding.orbTestVoice.setState(LiquidPrismOrbView.OrbState.LISTENING)
                    binding.orbTestVoice.setLabel(UiI18n.t("orb_tap_stop"))
                    binding.tvTestResult.text = UiI18n.t("test_hint_listening")
                }
            } else {
                lifecycleScope.launch {
                    val pcm = recorder.stopAndGetPcm()
                    binding.heroWaveformView.setRecordingActive(false)
                    binding.orbTestVoice.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    cuePlayer.playStop(configRepo.loadConfig().enableSoundCues)
                    runTestPipeline(pcm)
                }
            }
        }
    }

    private fun runTestPipeline(pcm: ShortArray) {
        if (!recorder.hasMinimumSpeech(pcm)) {
            binding.heroWaveformView.setRecordingActive(false)
            binding.orbTestVoice.setState(LiquidPrismOrbView.OrbState.IDLE)
            binding.orbTestVoice.setLabel(UiI18n.t("orb_tap_test"))
            binding.tvHeroLatency.text = UiI18n.t("section_hero")
            binding.tvTestResult.text = UiI18n.t("test_hint_too_short")
            return
        }
        isTestingVoice = true
        binding.orbTestVoice.isEnabled = false
        binding.orbTestVoice.setState(LiquidPrismOrbView.OrbState.PROCESSING)
        binding.orbTestVoice.setLabel(UiI18n.t("orb_recognizing"))

        lifecycleScope.launch {
            val res = pipeline.process(pcm) { stage ->
                binding.tvTestResult.text = stage
            }
            isTestingVoice = false
            binding.orbTestVoice.isEnabled = true
            binding.orbTestVoice.setState(LiquidPrismOrbView.OrbState.IDLE)
            binding.orbTestVoice.setLabel(UiI18n.t("orb_tap_test"))

            res.onSuccess { out ->
                lastTranscriptOnly = out.finalText
                val costTag = if (out.llmMs > 0) "${out.asrMs} + ${out.llmMs} ms" else "${out.asrMs} ms"
                binding.tvHeroLatency.text = "${out.endpointScope.label} · $costTag"
                val msg = buildString {
                    append(out.finalText.ifBlank { "(empty)" })
                    if (out.rawText != out.finalText && out.rawText.isNotBlank()) {
                        append("\n\nASR: ").append(out.rawText)
                    }
                    out.warning?.let { append("\n").append(it) }
                }
                binding.tvTestResult.text = msg
                refreshHistoryPreview()
            }.onFailure { err ->
                lastTranscriptOnly = ""
                binding.tvHeroLatency.text = UiI18n.t("section_hero")
                binding.tvTestResult.text = err.message ?: "Failed"
            }
        }
    }

    private fun updateHeroSummary() {
        val cfg = configRepo.loadConfig()
        val activeAsr = cfg.activeAsrProfile()
        val summary = if (cfg.llmProfile.enabled && cfg.polishMode != PolishMode.RAW) {
            "${activeAsr.name} · ${UiI18n.polishShort(cfg.polishMode)}"
        } else {
            activeAsr.name
        }
        binding.tvHeroEngineSummary.text = summary
    }

    private fun setupLocalModelSection() {
        binding.segLocalSenseVoice.setOnClickListener {
            selectLocalModelTab(LocalModelType.SENSE_VOICE)
        }
        binding.segLocalParaformer.setOnClickListener {
            selectLocalModelTab(LocalModelType.PARAFORMER)
        }
        binding.segLocalFireRed.setOnClickListener {
            selectLocalModelTab(LocalModelType.FIRE_RED_ASR)
        }
        binding.segLocalQwen3.setOnClickListener {
            selectLocalModelTab(LocalModelType.QWEN3_ASR)
        }

        binding.btnSourceModelScope.setOnClickListener {
            val url = when (selectedLocalModelTab) {
                LocalModelType.PARAFORMER -> AppConfig.MODELSCOPE_PARAFORMER_BASE_URL
                else -> AppConfig.MODELSCOPE_SENSEVOICE_BASE_URL
            }
            binding.etModelDownloadUrl.setText(url)
            saveModelDownloadUrl(selectedLocalModelTab, url)
            updateDownloadSourceSegment(url)
            toast(UiI18n.t("source_switched_ms"))
        }

        binding.btnSourceGithub.setOnClickListener {
            val url = when (selectedLocalModelTab) {
                LocalModelType.PARAFORMER -> AppConfig.DEFAULT_PARAFORMER_URL
                LocalModelType.FIRE_RED_ASR -> AppConfig.DEFAULT_FIRERED_URL
                LocalModelType.QWEN3_ASR -> AppConfig.DEFAULT_QWEN3_URL
                else -> AppConfig.DEFAULT_SENSEVOICE_URL
            }
            binding.etModelDownloadUrl.setText(url)
            saveModelDownloadUrl(selectedLocalModelTab, url)
            updateDownloadSourceSegment(url)
            toast(UiI18n.t("source_switched_gh"))
        }

        binding.etModelDownloadUrl.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!suppressUiListeners) {
                    updateDownloadSourceSegment(s?.toString().orEmpty())
                }
            }
        })

        binding.btnDownloadModel.setOnClickListener {
            val url = binding.etModelDownloadUrl.text?.toString()?.trim().orEmpty()
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                toast(UiI18n.t("model_url_hint"))
                return@setOnClickListener
            }
            val targetType = selectedLocalModelTab
            confirmDownloadIfStrictLocal {
                saveModelDownloadUrl(targetType, url)
                binding.btnDownloadModel.isEnabled = false
                binding.btnImportModel.isEnabled = false
                binding.progressModel.visibility = View.VISIBLE
                binding.tvModelProgress.visibility = View.VISIBLE

                lifecycleScope.launch {
                    val result = modelManager.downloadLocalModel(targetType, url) { pct, msg ->
                        binding.progressModel.progress = pct
                        binding.tvModelProgress.text = msg
                    }
                    binding.btnDownloadModel.isEnabled = true
                    binding.btnImportModel.isEnabled = true
                    result.onSuccess { resolved ->
                        LocalSherpaAsrEngine.release()
                        ensureAndActivateLocalProfile(targetType)
                        renderAsrProfiles()
                        updateHeroSummary()
                        val fp = resolved.modelSha256?.take(12).orEmpty()
                        binding.tvModelProgress.text = if (resolved.verifiedHash && fp.isNotEmpty()) {
                            UiI18n.t("model_download_done_verified", fp)
                        } else if (fp.isNotEmpty()) {
                            UiI18n.t("model_download_done_unverified", fp)
                        } else {
                            UiI18n.t("model_download_done")
                        }
                        refreshLocalModelStatus()
                    }.onFailure { err ->
                        binding.tvModelProgress.text = err.message ?: "Download failed"
                    }
                }
            }
        }

        binding.btnImportModel.setOnClickListener {
            importModelLauncher.launch(arrayOf("*/*"))
        }

        binding.btnDeleteModel.setOnClickListener {
            val targetType = selectedLocalModelTab
            val label = localModelLabel(targetType)
            MaterialAlertDialogBuilder(this, R.style.Theme_LocalVoiceIME_Dialog)
                .setTitle(UiI18n.t("btn_delete_model"))
                .setMessage(label)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(UiI18n.t("btn_delete_model")) { _, _ ->
                    lifecycleScope.launch {
                        LocalSherpaAsrEngine.release()
                        modelManager.deleteLocalModel(targetType)
                        if (targetType != LocalModelType.SENSE_VOICE) {
                            val removedId = localProfileId(targetType)
                            configRepo.updateConfig { cfg ->
                                val filtered = cfg.asrProfiles.filterNot { it.id == removedId }
                                    .ifEmpty { AppConfig.defaultAsrProfiles() }
                                val nextActive = if (cfg.activeAsrProfileId == removedId) {
                                    filtered.first().id
                                } else {
                                    cfg.activeAsrProfileId
                                }
                                cfg.copy(asrProfiles = filtered, activeAsrProfileId = nextActive)
                            }
                            renderAsrProfiles()
                            updateHeroSummary()
                        }
                        refreshLocalModelStatus()
                    }
                }
                .show()
        }
    }

    private fun localModelLabel(type: LocalModelType): String = when (type) {
        LocalModelType.SENSE_VOICE -> "SenseVoice"
        LocalModelType.PARAFORMER -> "Paraformer"
        LocalModelType.FIRE_RED_ASR -> "FireRedASR2"
        LocalModelType.QWEN3_ASR -> "Qwen3-ASR 0.6B"
        LocalModelType.WHISPER -> "Whisper"
    }

    private fun localProfileId(type: LocalModelType): String = when (type) {
        LocalModelType.SENSE_VOICE -> "local_sensevoice"
        LocalModelType.PARAFORMER -> "local_paraformer"
        LocalModelType.FIRE_RED_ASR -> "local_firered"
        LocalModelType.QWEN3_ASR -> "local_qwen3"
        LocalModelType.WHISPER -> "local_sensevoice"
    }

    private fun localModelUrl(cfg: AppConfig, type: LocalModelType): String = when (type) {
        LocalModelType.SENSE_VOICE -> cfg.senseVoiceDownloadUrl
        LocalModelType.PARAFORMER -> cfg.paraformerDownloadUrl
        LocalModelType.FIRE_RED_ASR -> cfg.fireRedDownloadUrl
        LocalModelType.QWEN3_ASR -> cfg.qwen3DownloadUrl
        LocalModelType.WHISPER -> cfg.senseVoiceDownloadUrl
    }

    private fun saveModelDownloadUrl(type: LocalModelType, url: String) {
        configRepo.updateConfig { cfg ->
            when (type) {
                LocalModelType.PARAFORMER -> cfg.copy(paraformerDownloadUrl = url)
                LocalModelType.FIRE_RED_ASR -> cfg.copy(fireRedDownloadUrl = url)
                LocalModelType.QWEN3_ASR -> cfg.copy(qwen3DownloadUrl = url)
                else -> cfg.copy(senseVoiceDownloadUrl = url)
            }
        }
    }

    private fun ensureAndActivateLocalProfile(type: LocalModelType) {
        configRepo.updateConfig { cfg ->
            val existing = cfg.asrProfiles.firstOrNull {
                it.type == AsrProviderType.LOCAL_SHERPA && it.useLocalModelType == type
            }
            if (existing != null) {
                cfg.copy(activeAsrProfileId = existing.id)
            } else {
                val newProfile = when (type) {
                    LocalModelType.PARAFORMER -> AppConfig.defaultParaformerAsrProfile()
                    LocalModelType.FIRE_RED_ASR -> AppConfig.defaultFireRedAsrProfile()
                    LocalModelType.QWEN3_ASR -> AppConfig.defaultQwen3AsrProfile()
                    LocalModelType.SENSE_VOICE, LocalModelType.WHISPER -> AppConfig.defaultAsrProfiles().first()
                }
                cfg.copy(
                    asrProfiles = cfg.asrProfiles + newProfile,
                    activeAsrProfileId = newProfile.id
                )
            }
        }
    }

    private fun selectLocalModelTab(type: LocalModelType) {
        selectedLocalModelTab = type
        updateLocalModelTabSegment()
        val cfg = configRepo.loadConfig()
        val url = localModelUrl(cfg, type)
        suppressUiListeners = true
        binding.etModelDownloadUrl.setText(url)
        suppressUiListeners = false
        updateDownloadSourceSegment(url)
        refreshLocalModelStatus()

        if (modelManager.findModel(type) != null) {
            ensureAndActivateLocalProfile(type)
            renderAsrProfiles()
            updateHeroSummary()
            toast(UiI18n.t("local_switched_model", localModelLabel(type)))
        }
    }

    private fun updateLocalModelTabSegment() {
        styleSegmentItem(binding.segLocalSenseVoice, selectedLocalModelTab == LocalModelType.SENSE_VOICE, R.color.prism_cyan)
        styleSegmentItem(binding.segLocalParaformer, selectedLocalModelTab == LocalModelType.PARAFORMER, R.color.prism_cyan)
        styleSegmentItem(binding.segLocalFireRed, selectedLocalModelTab == LocalModelType.FIRE_RED_ASR, R.color.prism_cyan)
        styleSegmentItem(binding.segLocalQwen3, selectedLocalModelTab == LocalModelType.QWEN3_ASR, R.color.prism_cyan)
    }

    private fun updateDownloadSourceSegment(url: String) {
        val hasModelScope = selectedLocalModelTab == LocalModelType.SENSE_VOICE ||
            selectedLocalModelTab == LocalModelType.PARAFORMER
        binding.btnSourceModelScope.visibility = if (hasModelScope) View.VISIBLE else View.GONE
        val lower = url.trim().lowercase(Locale.US)
        val isModelScope = hasModelScope && lower.contains("modelscope.cn")
        val isGithub = lower.contains("github.com") || !hasModelScope
        styleSegmentItem(binding.btnSourceModelScope, isModelScope, R.color.prism_cyan)
        styleSegmentItem(binding.btnSourceGithub, isGithub && !isModelScope, R.color.prism_cyan)
    }

    private fun importSelectedModelFiles(uris: List<Uri>) {
        val targetType = selectedLocalModelTab
        binding.progressModel.visibility = View.VISIBLE
        binding.progressModel.isIndeterminate = true
        binding.tvModelProgress.visibility = View.VISIBLE
        lifecycleScope.launch {
            val logs = mutableListOf<String>()
            for (uri in uris) {
                val name = resolveDisplayName(uri)
                val r = modelManager.importModelFromUri(targetType, uri, name) { msg ->
                    binding.tvModelProgress.text = msg
                }
                r.onSuccess { logs.add(it) }
                    .onFailure { logs.add("$name: ${it.message}") }
            }
            LocalSherpaAsrEngine.release()
            binding.progressModel.isIndeterminate = false
            binding.progressModel.visibility = View.GONE
            binding.tvModelProgress.text = logs.joinToString("\n")
            if (modelManager.findModel(targetType) != null) {
                ensureAndActivateLocalProfile(targetType)
                renderAsrProfiles()
                updateHeroSummary()
            }
            refreshLocalModelStatus()
        }
    }

    private fun confirmDownloadIfStrictLocal(onConfirmed: () -> Unit) {
        if (configRepo.loadConfig().privacyMode != PrivacyMode.STRICT_LOCAL) {
            onConfirmed()
            return
        }
        MaterialAlertDialogBuilder(this, R.style.Theme_LocalVoiceIME_Dialog)
            .setTitle(UiI18n.t("strict_local_download_title"))
            .setMessage(UiI18n.t("strict_local_download_msg"))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(UiI18n.t("btn_continue_download")) { _, _ -> onConfirmed() }
            .show()
    }

    private fun setupAsrProfilesSection() {
        binding.btnAddAsrProfile.setOnClickListener {
            ProfileDialogs.showAsrProfileDialog(this, null, null) { profile, key ->
                configRepo.upsertAsrProfile(profile, key)
                renderAsrProfiles()
                updateHeroSummary()
                toast(profile.name)
            }
        }
    }

    private fun setupLlmSection() {
        binding.switchLlmEnabled.setOnCheckedChangeListener { _, isChecked ->
            if (!suppressUiListeners) {
                val current = configRepo.loadConfig()
                configRepo.saveLlmProfile(current.llmProfile.copy(enabled = isChecked))
                updateHeroSummary()
            }
        }

        val padH = (12 * resources.displayMetrics.density).toInt()
        val padV = (7 * resources.displayMetrics.density).toInt()
        for (preset in PresetTemplates.llmPresets) {
            val chip = TextView(this).apply {
                text = preset.label
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.prism_text_primary))
                setBackgroundResource(R.drawable.bg_prism_input_box)
                setPadding(padH, padV, padH, padV)
                setOnClickListener {
                    binding.etLlmBaseUrl.setText(preset.baseUrl)
                    binding.etLlmModel.setText(preset.model)
                }
                MotionFeedback.attachPressScale(this)
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (8 * resources.displayMetrics.density).toInt() }
            binding.containerLlmPresets.addView(chip, lp)
        }

        binding.btnSaveLlm.setOnClickListener {
            saveLlmInputsFromUi()
            updateHeroSummary()
            toast("✓")
        }

        binding.btnTestLlm.setOnClickListener {
            val cfg = saveLlmInputsFromUi()
            val key = configRepo.keyStore.getKey(cfg.llmProfile.id)
            binding.btnTestLlm.isEnabled = false
            binding.btnTestLlm.alpha = 0.55f
            binding.tvLlmTestResult.visibility = View.VISIBLE
            binding.tvLlmTestResult.setTextColor(ContextCompat.getColor(this, R.color.prism_text_secondary))
            binding.tvLlmTestResult.text = UiI18n.t("llm_test_running")
            val startedNs = System.nanoTime()

            lifecycleScope.launch {
                try {
                    val result = llmProcessor.testConnection(cfg.llmProfile, key, cfg.privacyMode)
                    result.onSuccess { res ->
                        val modelLabel = res.modelResponded ?: res.modelRequested
                        val scopeLabel = UiI18n.endpointScopeLabel(res.endpointScope)
                        val headerLine = UiI18n.t("llm_test_ok_header", res.httpCode, res.latencyMs)
                        val metaLine = buildString {
                            append(UiI18n.t("llm_test_meta", res.endpointHost, scopeLabel, modelLabel))
                            res.totalTokens?.let { append(UiI18n.t("llm_test_tokens", it)) }
                        }
                        val inLine = UiI18n.t("llm_test_sample_in", res.sampleInput)
                        val outLine = UiI18n.t("llm_test_sample_out", res.sampleOutput)

                        val sb = SpannableStringBuilder()
                        appendColoredLine(sb, headerLine, R.color.prism_emerald, bold = true)
                        sb.append("\n")
                        appendColoredLine(sb, metaLine, R.color.prism_text_secondary, bold = false)
                        sb.append("\n")
                        appendColoredLine(sb, inLine, R.color.prism_text_secondary, bold = false)
                        sb.append("\n")
                        appendColoredLine(sb, outLine, R.color.prism_text_primary, bold = false)
                        binding.tvLlmTestResult.text = sb
                    }.onFailure { err ->
                        val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
                        val headerLine = UiI18n.t("llm_test_fail_header", elapsedMs)
                        val detailLine = err.message ?: "Failed"

                        val sb = SpannableStringBuilder()
                        appendColoredLine(sb, headerLine, R.color.prism_coral, bold = true)
                        sb.append("\n")
                        appendColoredLine(sb, detailLine, R.color.prism_text_secondary, bold = false)
                        binding.tvLlmTestResult.text = sb
                    }
                } finally {
                    binding.btnTestLlm.isEnabled = true
                    binding.btnTestLlm.alpha = 1f
                }
            }
        }
    }

    private fun appendColoredLine(
        sb: SpannableStringBuilder,
        text: String,
        colorRes: Int,
        bold: Boolean
    ) {
        val start = sb.length
        sb.append(text)
        val end = sb.length
        sb.setSpan(
            ForegroundColorSpan(ContextCompat.getColor(this, colorRes)),
            start,
            end,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        if (bold) {
            sb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun renderPolishModeChips(selectedMode: PolishMode) {
        binding.containerPolishModes.removeAllViews()
        val padH = (12 * resources.displayMetrics.density).toInt()
        val padV = (7 * resources.displayMetrics.density).toInt()
        for (mode in PolishMode.entries) {
            val isSelected = mode == selectedMode
            val tv = TextView(this).apply {
                text = UiI18n.polishShort(mode)
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(padH, padV, padH, padV)
                setOnClickListener {
                    configRepo.updateConfig { it.copy(polishMode = mode) }
                    binding.etCustomPrompt.visibility =
                        if (mode == PolishMode.CUSTOM) View.VISIBLE else View.GONE
                    renderPolishModeChips(mode)
                    updateHeroSummary()
                }
            }
            styleSegmentItem(tv, isSelected, R.color.prism_cyan)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            binding.containerPolishModes.addView(tv, lp)
        }
    }

    private fun saveLlmInputsFromUi(): AppConfig {
        val current = configRepo.loadConfig()
        val updatedLlm = current.llmProfile.copy(
            baseUrl = binding.etLlmBaseUrl.text?.toString()?.trim().orEmpty(),
            model = binding.etLlmModel.text?.toString()?.trim().orEmpty(),
            enabled = binding.switchLlmEnabled.isChecked
        )
        val typedKey = binding.etLlmApiKey.text?.toString()?.trim().orEmpty()
        configRepo.saveLlmProfile(updatedLlm, typedKey.ifEmpty { null })
        if (typedKey.isNotEmpty()) {
            refreshLlmKeyHint(updatedLlm.id)
        }
        val customPrompt = binding.etCustomPrompt.text?.toString()?.trim().orEmpty()
        return configRepo.updateConfig {
            it.copy(customPolishPrompt = customPrompt.ifBlank { PolishMode.CUSTOM.defaultPrompt })
        }
    }

    private fun refreshLlmKeyHint(profileId: String) {
        val mask = configRepo.keyStore.getMaskedKeyHint(profileId)
        binding.etLlmApiKey.setText("")
        binding.etLlmApiKey.hint = if (mask != null) {
            UiI18n.t("key_saved_masked_hint", mask)
        } else {
            UiI18n.t("llm_key_hint")
        }
    }

    private fun setupHistorySection() {
        binding.switchSaveHistory.setOnCheckedChangeListener { _, isChecked ->
            if (!suppressUiListeners) {
                configRepo.updateConfig { it.copy(saveHistory = isChecked) }
            }
        }
        binding.switchClipboardHistory.setOnCheckedChangeListener { _, isChecked ->
            if (!suppressUiListeners) {
                configRepo.updateConfig { it.copy(disableClipboardHistory = !isChecked) }
                if (isChecked) {
                    toast(UiI18n.t("clipboard_enabled_notice"))
                }
            }
        }
        binding.switchSoundCues.setOnCheckedChangeListener { _, isChecked ->
            if (!suppressUiListeners) {
                configRepo.updateConfig { it.copy(enableSoundCues = isChecked) }
            }
        }
        binding.btnExportHistory.setOnClickListener {
            val json = historyRepo.exportAsJson()
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("LocalVoiceHistory", json)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                clip.description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
            cm.setPrimaryClip(clip)
            toast(UiI18n.t("copied"))
        }
        binding.btnClearHistory.setOnClickListener {
            historyRepo.clear()
            refreshHistoryPreview()
        }
    }

    private fun renderAll() {
        val cfg = configRepo.loadConfig()
        suppressUiListeners = true

        binding.etModelDownloadUrl.setText(localModelUrl(cfg, selectedLocalModelTab))
        binding.switchLlmEnabled.isChecked = cfg.llmProfile.enabled
        binding.etCustomPrompt.setText(cfg.customPolishPrompt)
        binding.etCustomPrompt.visibility =
            if (cfg.polishMode == PolishMode.CUSTOM) View.VISIBLE else View.GONE
        binding.etLlmBaseUrl.setText(cfg.llmProfile.baseUrl)
        binding.etLlmModel.setText(cfg.llmProfile.model)
        refreshLlmKeyHint(cfg.llmProfile.id)
        binding.switchSaveHistory.isChecked = cfg.saveHistory
        binding.switchClipboardHistory.isChecked = cfg.isClipboardHistoryEnabled()
        binding.switchSoundCues.isChecked = cfg.enableSoundCues

        suppressUiListeners = false

        applyLocalizedTexts()
    }

    private fun applyLocalizedTexts() {
        val cfg = configRepo.loadConfig()

        binding.tvAppSubtitle.text = UiI18n.t("app_subtitle")
        binding.tvTabVoice.text = UiI18n.t("tab_voice")
        binding.tvTabEngines.text = UiI18n.t("tab_engines")
        binding.tvTabSettings.text = UiI18n.t("tab_settings")

        binding.tvSetupBannerTitle.text = UiI18n.t("setup_banner_title")
        binding.btnBannerMic.text = UiI18n.t("btn_mic_perm")
        binding.btnBannerIme.text = UiI18n.t("btn_enable_ime")
        binding.btnBannerDefault.text = UiI18n.t("btn_pick_ime")

        binding.tvSectionAppearance.text = UiI18n.t("section_appearance")
        binding.tvSectionPrivacy.text = UiI18n.t("section_privacy")
        binding.tvSectionLocalModel.text = UiI18n.t("section_local_model")
        binding.tvSectionAsrEngines.text = UiI18n.t("section_asr_engines")
        binding.tvAddAsrLabel.text = UiI18n.t("btn_add_asr")
        binding.tvSectionLlm.text = UiI18n.t("section_llm_polish")
        binding.tvSectionImeSetup.text = UiI18n.t("section_ime_setup")
        binding.tvSectionHistory.text = UiI18n.t("section_history")
        binding.tvClipboardToggleLabel.text = UiI18n.t("section_clipboard")
        binding.tvSoundCuesToggleLabel.text = UiI18n.t("section_sound_cues")

        binding.tvLabelTheme.text = UiI18n.t("label_theme")
        binding.segThemeDark.text = UiI18n.t("theme_dark")
        binding.segThemeLight.text = UiI18n.t("theme_light")
        binding.segThemeSystem.text = UiI18n.t("theme_system")
        updateThemeSegment(cfg.themeMode)

        binding.tvLabelLanguage.text = UiI18n.t("label_language")
        binding.btnManageLangPacks.text = UiI18n.t("btn_manage_lang_packs")
        renderLanguageChips(cfg.uiLanguage)

        if (!recorder.isRecording && !isTestingVoice) {
            binding.orbTestVoice.setLabel(UiI18n.t("orb_tap_test"))
            binding.tvHeroLatency.text = UiI18n.t("section_hero")
            binding.tvTestResult.text = UiI18n.t("test_hint_idle")
        }
        binding.etSandboxInput.hint = UiI18n.t("sandbox_hint")
        binding.btnRequestMic.text = UiI18n.t("btn_mic_perm")
        binding.btnEnableIme.text = UiI18n.t("btn_enable_ime")
        binding.btnPickIme.text = UiI18n.t("btn_pick_ime")

        binding.segPrivacyLocal.text = UiI18n.t("privacy_local_short")
        binding.segPrivacyLan.text = UiI18n.t("privacy_lan_short")
        binding.segPrivacyApi.text = UiI18n.t("privacy_api_short")
        updatePrivacySegment(cfg.privacyMode)
        updateHeaderPrivacyBadge(cfg.privacyMode)
        binding.tvPrivacyDesc.text = UiI18n.privacyDesc(cfg.privacyMode)

        binding.segLocalSenseVoice.text = UiI18n.t("local_tab_sensevoice")
        binding.segLocalParaformer.text = UiI18n.t("local_tab_paraformer")
        binding.segLocalFireRed.text = UiI18n.t("local_tab_firered")
        binding.segLocalQwen3.text = UiI18n.t("local_tab_qwen3")
        updateLocalModelTabSegment()
        binding.btnSourceModelScope.text = UiI18n.t("source_modelscope")
        binding.btnSourceGithub.text = UiI18n.t("source_github")
        updateDownloadSourceSegment(binding.etModelDownloadUrl.text?.toString().orEmpty())
        binding.etModelDownloadUrl.hint = UiI18n.t("model_url_hint")
        binding.btnDownloadModel.text = UiI18n.t("btn_download_model")
        binding.btnImportModel.text = UiI18n.t("btn_import_model")

        binding.tvLabelPolishStyle.text = UiI18n.t("label_polish_style")
        renderPolishModeChips(cfg.polishMode)
        binding.etCustomPrompt.hint = UiI18n.t("llm_custom_prompt_hint")
        binding.etLlmBaseUrl.hint = UiI18n.t("llm_base_url_hint")
        binding.etLlmModel.hint = UiI18n.t("llm_model_hint")
        refreshLlmKeyHint(cfg.llmProfile.id)
        binding.btnSaveLlm.text = UiI18n.t("btn_save_llm")
        binding.btnTestLlm.text = UiI18n.t("btn_test_llm")

        binding.btnExportHistory.text = UiI18n.t("btn_export_history")
        binding.btnClearHistory.text = UiI18n.t("btn_clear_history")

        updateHeroSummary()
        refreshSetupStatus()
        refreshLocalModelStatus()
        renderAsrProfiles()
        refreshHistoryPreview()
    }

    private fun styleSegmentItem(
        view: TextView,
        selected: Boolean,
        activeColorRes: Int = R.color.prism_text_primary
    ) {
        if (selected) {
            view.setBackgroundResource(R.drawable.bg_apple_segment_selected)
            view.setTextColor(ContextCompat.getColor(this, activeColorRes))
            view.setTypeface(null, Typeface.BOLD)
        } else {
            view.background = null
            view.setTextColor(ContextCompat.getColor(this, R.color.prism_text_secondary))
            view.setTypeface(null, Typeface.NORMAL)
        }
    }

    private fun refreshSetupStatus() {
        val hasMic = hasMicPermission()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val expectedComponent = ComponentName(this, VoiceImeService::class.java)
        val isEnabled = imm?.enabledInputMethodList?.any {
            it.component == expectedComponent || it.packageName == packageName
        } == true
        val defaultIme = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        val isDefault = defaultIme?.contains(packageName) == true

        // 首屏仅在权限或启用未就绪时展示紧凑引导条
        val needsSetup = !hasMic || !isEnabled
        binding.cardSetupBanner.visibility = if (needsSetup) View.VISIBLE else View.GONE
        binding.btnBannerMic.visibility = if (hasMic) View.GONE else View.VISIBLE
        binding.btnBannerIme.visibility = if (isEnabled) View.GONE else View.VISIBLE

        val statusText = buildString {
            append(if (hasMic) UiI18n.t("setup_mic_ok") else UiI18n.t("setup_mic_no"))
            append("\n")
            append(if (isEnabled) UiI18n.t("setup_ime_ok") else UiI18n.t("setup_ime_no"))
            append("\n")
            append(if (isDefault) UiI18n.t("setup_def_ok") else UiI18n.t("setup_def_other"))
        }
        binding.tvSetupStatus.text = statusText
    }

    private fun refreshLocalModelStatus() {
        val targetType = selectedLocalModelTab
        val label = localModelLabel(targetType)
        val resolved = modelManager.findModel(targetType)
        if (resolved != null) {
            val mb = String.format(Locale.US, "%.1f", resolved.totalBytes / (1024.0 * 1024.0))
            binding.ivLocalModelIcon.setImageResource(R.drawable.ic_check_circle)
            binding.ivLocalModelIcon.setColorFilter(ContextCompat.getColor(this, R.color.prism_emerald))
            binding.tvLocalModelStatus.text =
                UiI18n.t("model_ready_named", label, mb, resolved.modelDir.absolutePath)
            binding.btnDeleteModel.isEnabled = true
            binding.btnDeleteModel.alpha = 1f
        } else {
            binding.ivLocalModelIcon.setImageResource(R.drawable.ic_alert_circle)
            binding.ivLocalModelIcon.setColorFilter(ContextCompat.getColor(this, R.color.prism_amber))
            binding.tvLocalModelStatus.text =
                UiI18n.t("model_missing_named", label, modelManager.modelDir(targetType).absolutePath)
            binding.btnDeleteModel.isEnabled = false
            binding.btnDeleteModel.alpha = 0.45f
        }
    }

    private fun renderAsrProfiles() {
        val cfg = configRepo.loadConfig()
        binding.containerAsrProfiles.removeAllViews()
        val dp = resources.displayMetrics.density
        val padH = (16 * dp).toInt()
        val padV = (13 * dp).toInt()

        cfg.asrProfiles.forEachIndexed { index, profile ->
            val isActive = profile.id == cfg.activeAsrProfileId

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(padH, padV, padH, padV)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    if (!isActive) {
                        configRepo.updateConfig { it.copy(activeAsrProfileId = profile.id) }
                        renderAsrProfiles()
                        updateHeroSummary()
                    }
                }
            }

            val checkIcon = ImageView(this).apply {
                val sz = (20 * dp).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = (12 * dp).toInt() }
                setImageResource(R.drawable.ic_check_circle)
                val color = if (isActive) {
                    ContextCompat.getColor(context, R.color.prism_cyan)
                } else {
                    ContextCompat.getColor(context, R.color.prism_card_stroke)
                }
                setColorFilter(color)
            }

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val scopeTag = if (profile.type == AsrProviderType.LOCAL_SHERPA) {
                UiI18n.t("privacy_local_short")
            } else {
                NetworkPolicyGuard.classifyEndpoint(profile.baseUrl).label
            }

            val titleView = TextView(this).apply {
                text = profile.name
                textSize = 14f
                setTextColor(
                    ContextCompat.getColor(
                        context,
                        if (isActive) R.color.prism_text_primary else R.color.prism_text_secondary
                    )
                )
                setTypeface(null, if (isActive) Typeface.BOLD else Typeface.NORMAL)
            }
            val subView = TextView(this).apply {
                text = if (profile.type == AsrProviderType.LOCAL_SHERPA) {
                    "$scopeTag · ${profile.useLocalModelType.displayName}"
                } else {
                    "$scopeTag · ${profile.model}"
                }
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.prism_text_muted))
            }
            textCol.addView(titleView)
            textCol.addView(subView)

            val btnEdit = ImageButton(this).apply {
                val sz = (36 * dp).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz)
                background = null
                setImageResource(R.drawable.ic_edit)
                setColorFilter(ContextCompat.getColor(context, R.color.prism_text_secondary))
                contentDescription = UiI18n.t("asr_btn_edit")
                setOnClickListener {
                    val keyMask = configRepo.keyStore.getMaskedKeyHint(profile.id)
                    ProfileDialogs.showAsrProfileDialog(this@MainActivity, profile, keyMask) { updated, newKey ->
                        configRepo.upsertAsrProfile(updated, newKey)
                        renderAsrProfiles()
                        updateHeroSummary()
                    }
                }
                MotionFeedback.attachPressScale(this)
            }

            row.addView(checkIcon)
            row.addView(textCol)
            row.addView(btnEdit)

            if (profile.id != "local_sensevoice" && cfg.asrProfiles.size > 1) {
                val btnDel = ImageButton(this).apply {
                    val sz = (36 * dp).toInt()
                    layoutParams = LinearLayout.LayoutParams(sz, sz)
                    background = null
                    setImageResource(R.drawable.ic_trash)
                    setColorFilter(ContextCompat.getColor(context, R.color.prism_coral))
                    contentDescription = UiI18n.t("asr_btn_delete")
                    setOnClickListener {
                        configRepo.deleteAsrProfile(profile.id)
                        renderAsrProfiles()
                        updateHeroSummary()
                    }
                    MotionFeedback.attachPressScale(this)
                }
                row.addView(btnDel)
            }

            binding.containerAsrProfiles.addView(row)

            if (index < cfg.asrProfiles.lastIndex) {
                val divider = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        (1 * dp).toInt().coerceAtLeast(1)
                    ).apply {
                        marginStart = (48 * dp).toInt()
                        marginEnd = padH
                    }
                    setBackgroundColor(ContextCompat.getColor(context, R.color.prism_card_stroke))
                }
                binding.containerAsrProfiles.addView(divider)
            }
        }
    }

    private fun refreshHistoryPreview() {
        val list = historyRepo.getEntries()
        if (list.isEmpty()) {
            binding.tvHistoryPreview.text = UiI18n.t("history_empty")
            return
        }
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        val preview = list.take(5).joinToString("\n\n") { item ->
            "${fmt.format(Date(item.timestampMs))} · ${item.asrName} (${item.asrMs} ms)\n${item.finalText}"
        }
        val header = UiI18n.t("history_count_preview", list.size, minOf(5, list.size))
        binding.tvHistoryPreview.text = "$header\n\n$preview"
    }

    private fun resolveDisplayName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                return cursor.getString(idx) ?: "unknown"
            }
        }
        return uri.lastPathSegment ?: "unknown"
    }

    private fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val KEY_ACTIVE_TAB = "active_tab"
    }
}
