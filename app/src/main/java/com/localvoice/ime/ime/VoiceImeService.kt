package com.localvoice.ime.ime

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.localvoice.ime.R
import com.localvoice.ime.asr.LocalModelManager
import com.localvoice.ime.asr.TranscriptionPipeline
import com.localvoice.ime.audio.PcmAudioRecorder
import com.localvoice.ime.audio.VoiceCuePlayer
import com.localvoice.ime.data.AsrProviderType
import com.localvoice.ime.data.ClipboardHistoryRepository
import com.localvoice.ime.data.ConfigRepository
import com.localvoice.ime.data.PolishMode
import com.localvoice.ime.data.PrivacyMode
import com.localvoice.ime.data.ThemeMode
import com.localvoice.ime.i18n.UiI18n
import com.localvoice.ime.ui.MainActivity
import com.localvoice.ime.ui.MotionFeedback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

class VoiceImeService : InputMethodService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var configRepo: ConfigRepository
    private lateinit var clipboardRepo: ClipboardHistoryRepository
    private lateinit var modelManager: LocalModelManager
    private lateinit var pipeline: TranscriptionPipeline
    private lateinit var cuePlayer: VoiceCuePlayer
    private val recorder = PcmAudioRecorder()

    private var clipboardManager: ClipboardManager? = null
    private val clipChangeListener = ClipboardManager.OnPrimaryClipChangedListener {
        syncSystemClipboard(showSuggestionIfNew = true)
    }

    private var rootView: View? = null
    private var btnSwitchPrivacy: View? = null
    private var ivPrivacyShield: ImageView? = null
    private var tvPrivacyBadge: TextView? = null
    private var btnSwitchAsr: View? = null
    private var tvAsrName: TextView? = null
    private var btnSwitchPolish: TextView? = null
    private var btnToggleClipboard: ImageButton? = null

    private var panelVoiceStage: View? = null
    private var panelClipboardHistory: View? = null
    private var barClipSuggestion: View? = null
    private var tvClipSuggestion: TextView? = null
    private var tvClipPanelTitle: TextView? = null
    private var btnClearClips: TextView? = null
    private var btnBackToVoice: TextView? = null
    private var containerClipItems: LinearLayout? = null

    private var tvImeStatus: TextView? = null
    private var btnGrantAudio: TextView? = null
    private var tvImeUndo: TextView? = null
    private var waveformView: WaveformView? = null
    private var btnVoiceMic: LiquidPrismOrbView? = null
    private var btnEnter: TextView? = null

    private var inflatedNightMode: Boolean? = null
    private var isTranscribing = false
    private var handsFreeLocked = false
    private var touchDownTime = 0L
    private var touchStartY = 0f
    private var cancelGesture = false
    private var startedOnDown = false

    private var lastCommittedLength = 0
    private var deleteRepeatJob: Job? = null

    private var activeSuggestionText: String? = null
    private var lastHandledClipText: String? = null
    private var isClipboardDrawerOpen = false
    private var clipListenerRegistered = false

    override fun onCreate() {
        super.onCreate()
        configRepo = ConfigRepository(this)
        clipboardRepo = ClipboardHistoryRepository(this)
        modelManager = LocalModelManager(this)
        pipeline = TranscriptionPipeline(this)
        cuePlayer = VoiceCuePlayer(this)
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    }

    override fun onDestroy() {
        unregisterClipListener()
        recorder.cancel()
        cuePlayer.release()
        deleteRepeatJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun registerClipListener() {
        if (!clipListenerRegistered) {
            clipboardManager?.addPrimaryClipChangedListener(clipChangeListener)
            clipListenerRegistered = true
        }
    }

    private fun unregisterClipListener() {
        if (clipListenerRegistered) {
            clipboardManager?.removePrimaryClipChangedListener(clipChangeListener)
            clipListenerRegistered = false
        }
    }

    private fun resolveIsNight(themeMode: ThemeMode): Boolean {
        return when (themeMode) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.SYSTEM ->
                (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
        }
    }

    private fun createThemedContext(isNight: Boolean): Context {
        val cfg = Configuration(resources.configuration)
        val nightBit = if (isNight) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        cfg.uiMode = (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightBit
        val ctx = createConfigurationContext(cfg)
        ctx.setTheme(R.style.Theme_LocalVoiceIME)
        return ctx
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreateInputView(): View {
        val cfg = configRepo.loadConfig()
        UiI18n.reload(this, cfg.uiLanguage)
        val isNight = resolveIsNight(cfg.themeMode)
        inflatedNightMode = isNight

        val themedCtx = createThemedContext(isNight)
        val view = LayoutInflater.from(themedCtx).inflate(R.layout.ime_voice_keyboard, null)
        rootView = view

        btnSwitchPrivacy = view.findViewById(R.id.btnSwitchPrivacy)
        ivPrivacyShield = view.findViewById(R.id.ivPrivacyShield)
        tvPrivacyBadge = view.findViewById(R.id.tvPrivacyBadge)
        btnSwitchAsr = view.findViewById(R.id.btnSwitchAsr)
        tvAsrName = view.findViewById(R.id.tvAsrName)
        btnSwitchPolish = view.findViewById(R.id.btnSwitchPolish)
        btnToggleClipboard = view.findViewById(R.id.btnToggleClipboard)

        panelVoiceStage = view.findViewById(R.id.panelVoiceStage)
        panelClipboardHistory = view.findViewById(R.id.panelClipboardHistory)
        barClipSuggestion = view.findViewById(R.id.barClipSuggestion)
        tvClipSuggestion = view.findViewById(R.id.tvClipSuggestion)
        tvClipPanelTitle = view.findViewById(R.id.tvClipPanelTitle)
        btnClearClips = view.findViewById(R.id.btnClearClips)
        btnBackToVoice = view.findViewById(R.id.btnBackToVoice)
        containerClipItems = view.findViewById(R.id.containerClipItems)

        tvImeStatus = view.findViewById(R.id.tvImeStatus)
        btnGrantAudio = view.findViewById(R.id.btnGrantAudio)
        tvImeUndo = view.findViewById(R.id.tvImeUndo)
        waveformView = view.findViewById(R.id.waveformView)
        btnVoiceMic = view.findViewById(R.id.btnVoiceMic)
        btnEnter = view.findViewById(R.id.btnEnter)

        waveformView?.setLightTheme(!isNight)
        btnVoiceMic?.setLightTheme(!isNight)

        val primaryIconColor = ContextCompat.getColor(themedCtx, R.color.prism_text_primary)
        val secondaryIconColor = ContextCompat.getColor(themedCtx, R.color.prism_text_secondary)
        val cyanIconColor = ContextCompat.getColor(themedCtx, R.color.prism_cyan)
        btnToggleClipboard?.setColorFilter(primaryIconColor)

        val btnOpenSettings = view.findViewById<ImageButton>(R.id.btnOpenSettings).apply {
            setColorFilter(primaryIconColor)
        }
        val btnHideIme = view.findViewById<ImageButton>(R.id.btnHideIme).apply {
            setColorFilter(secondaryIconColor)
        }
        view.findViewById<ImageView>(R.id.ivClipSuggestionIcon)?.setColorFilter(cyanIconColor)
        val btnDismissClip = view.findViewById<View>(R.id.btnDismissClipSuggestion)
        val btnNextIme = view.findViewById<ImageButton>(R.id.btnNextIme).apply {
            setColorFilter(primaryIconColor)
        }
        view.findViewById<ImageView>(R.id.ivUndoIcon)?.setColorFilter(primaryIconColor)
        val btnUndoSpeech = view.findViewById<View>(R.id.btnUndoSpeech)
        val btnComma = view.findViewById<View>(R.id.btnComma)
        val btnPeriod = view.findViewById<View>(R.id.btnPeriod)
        val enterView = view.findViewById<View>(R.id.btnEnter)

        btnSwitchPrivacy?.setOnClickListener { cyclePrivacyMode() }
        btnSwitchAsr?.setOnClickListener { cycleAsrProfile() }
        btnSwitchPolish?.setOnClickListener { cyclePolishMode() }
        btnToggleClipboard?.setOnClickListener { toggleClipboardDrawer() }
        btnBackToVoice?.setOnClickListener { setClipboardDrawerOpen(false) }
        btnClearClips?.setOnClickListener {
            clipboardRepo.clear()
            activeSuggestionText = null
            updateClipSuggestionBar()
            renderClipboardDrawer()
        }

        barClipSuggestion?.setOnClickListener {
            val text = activeSuggestionText ?: return@setOnClickListener
            pasteTextToEditor(text)
        }
        btnDismissClip.setOnClickListener {
            lastHandledClipText = activeSuggestionText
            activeSuggestionText = null
            updateClipSuggestionBar()
        }

        btnOpenSettings.setOnClickListener { openSettings() }
        btnHideIme.setOnClickListener { requestHideSelf(0) }
        btnGrantAudio?.setOnClickListener { openSettings() }

        btnNextIme.setOnClickListener { switchKeyboard() }
        btnUndoSpeech.setOnClickListener { undoLastCommit() }
        btnComma.setOnClickListener { commitPunctuation("，") }
        btnPeriod.setOnClickListener { commitPunctuation("。") }
        enterView.setOnClickListener { handleEnterAction() }

        listOfNotNull(
            btnSwitchPrivacy,
            btnSwitchAsr,
            btnSwitchPolish,
            btnToggleClipboard,
            btnOpenSettings,
            btnHideIme,
            barClipSuggestion,
            btnClearClips,
            btnBackToVoice,
            btnNextIme,
            btnUndoSpeech,
            btnComma,
            btnPeriod,
            enterView
        ).forEach { MotionFeedback.attachPressScale(it) }

        val btnBackspace = view.findViewById<ImageButton>(R.id.btnBackspace).apply {
            setColorFilter(primaryIconColor)
        }
        btnBackspace.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    performBackspace()
                    deleteRepeatJob?.cancel()
                    deleteRepeatJob = serviceScope.launch {
                        delay(420)
                        while (isActive) {
                            performBackspace()
                            delay(65)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    deleteRepeatJob?.cancel()
                    deleteRepeatJob = null
                    true
                }
                else -> false
            }
        }

        btnVoiceMic?.setOnTouchListener { _, event ->
            handleMicTouch(event)
            true
        }

        refreshUiState()
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val cfg = configRepo.loadConfig()
        UiI18n.reload(this, cfg.uiLanguage)
        val isNight = resolveIsNight(cfg.themeMode)
        if (inflatedNightMode != isNight) {
            setInputView(onCreateInputView())
        }
        registerClipListener()
        setClipboardDrawerOpen(false)
        updateEnterKeyLabel(info)
        syncSystemClipboard(showSuggestionIfNew = true)
        refreshUiState()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        unregisterClipListener()
        deleteRepeatJob?.cancel()
        setClipboardDrawerOpen(false)
        if (recorder.isRecording) {
            recorder.cancel()
            handsFreeLocked = false
            waveformView?.setRecordingActive(false)
            btnVoiceMic?.setState(LiquidPrismOrbView.OrbState.IDLE)
            btnVoiceMic?.setLabel(UiI18n.t("orb_hold_speak"))
        }
    }

    private fun syncSystemClipboard(showSuggestionIfNew: Boolean) {
        val cm = clipboardManager ?: return
        if (!cm.hasPrimaryClip()) return
        val clip = try {
            cm.primaryClip
        } catch (_: SecurityException) {
            null
        } ?: return

        val extras = clip.description?.extras
        val isSensitive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
        } else {
            extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true
        }
        if (isSensitive) {
            activeSuggestionText = null
            updateClipSuggestionBar()
            return
        }

        if (clip.itemCount <= 0) return
        val itemText = try {
            clip.getItemAt(0)?.coerceToText(this)
        } catch (_: Exception) {
            null
        }
        val normalized = ClipboardHistoryRepository.normalizeClipboardText(itemText) ?: return
        if (ClipboardHistoryRepository.isLikelySensitive(normalized)) {
            activeSuggestionText = null
            updateClipSuggestionBar()
            return
        }

        if (configRepo.loadConfig().isClipboardHistoryEnabled()) {
            clipboardRepo.record(normalized)
        }

        if (showSuggestionIfNew && normalized != lastHandledClipText) {
            activeSuggestionText = normalized
        }
        updateClipSuggestionBar()
        if (isClipboardDrawerOpen) {
            renderClipboardDrawer()
        }
    }

    private fun updateClipSuggestionBar() {
        val text = activeSuggestionText
        if (!text.isNullOrBlank() &&
            !isClipboardDrawerOpen &&
            !recorder.isRecording &&
            !isTranscribing &&
            !isSensitiveField(currentInputEditorInfo)
        ) {
            val oneLine = text.replace('\n', ' ').trim()
            tvClipSuggestion?.text = UiI18n.t("ime_clip_paste_prefix", oneLine)
            barClipSuggestion?.visibility = View.VISIBLE
        } else {
            barClipSuggestion?.visibility = View.GONE
        }
    }

    private fun toggleClipboardDrawer() {
        if (recorder.isRecording || isTranscribing) return
        if (!isClipboardDrawerOpen) {
            syncSystemClipboard(showSuggestionIfNew = false)
        }
        setClipboardDrawerOpen(!isClipboardDrawerOpen)
    }

    private fun setClipboardDrawerOpen(open: Boolean) {
        isClipboardDrawerOpen = open
        panelVoiceStage?.visibility = if (open) View.GONE else View.VISIBLE
        panelClipboardHistory?.visibility = if (open) View.VISIBLE else View.GONE

        val colorCtx = createThemedContext(resolveIsNight(configRepo.loadConfig().themeMode))
        val tintRes = if (open) R.color.prism_cyan else R.color.prism_text_primary
        btnToggleClipboard?.setColorFilter(ContextCompat.getColor(colorCtx, tintRes))

        if (open) {
            renderClipboardDrawer()
        } else {
            updateClipSuggestionBar()
        }
    }

    private fun renderClipboardDrawer() {
        val container = containerClipItems ?: return
        container.removeAllViews()
        val colorCtx = createThemedContext(resolveIsNight(configRepo.loadConfig().themeMode))
        val dp = resources.displayMetrics.density
        val padH = (12 * dp).toInt()
        val padV = (10 * dp).toInt()

        tvClipPanelTitle?.text = UiI18n.t("ime_clip_title")
        btnClearClips?.text = UiI18n.t("ime_clip_clear")
        btnBackToVoice?.text = UiI18n.t("ime_clip_back")

        val entries = clipboardRepo.getEntries()
        if (entries.isEmpty()) {
            val emptyTv = TextView(colorCtx).apply {
                text = UiI18n.t("ime_clip_empty")
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(colorCtx, R.color.prism_text_secondary))
                setPadding(padH, (28 * dp).toInt(), padH, (28 * dp).toInt())
            }
            container.addView(emptyTv)
            return
        }

        entries.forEachIndexed { idx, entry ->
            val row = LinearLayout(colorCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(padH, padV, (4 * dp).toInt(), padV)
                isClickable = true
                isFocusable = true
                setOnClickListener { pasteTextToEditor(entry.text) }
            }

            val tv = TextView(colorCtx).apply {
                text = entry.text
                textSize = 13f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(ContextCompat.getColor(colorCtx, R.color.prism_text_primary))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val btnDel = ImageButton(colorCtx).apply {
                val sz = (34 * dp).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz)
                background = null
                setImageResource(R.drawable.ic_trash)
                setColorFilter(ContextCompat.getColor(colorCtx, R.color.prism_text_muted))
                contentDescription = UiI18n.t("asr_btn_delete")
                setOnClickListener {
                    clipboardRepo.delete(entry.id)
                    renderClipboardDrawer()
                }
            }

            row.addView(tv)
            row.addView(btnDel)
            container.addView(row)

            if (idx < entries.lastIndex) {
                val divider = View(colorCtx).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        (1 * dp).toInt().coerceAtLeast(1)
                    ).apply {
                        marginStart = padH
                        marginEnd = padH
                    }
                    setBackgroundColor(ContextCompat.getColor(colorCtx, R.color.prism_card_stroke))
                }
                container.addView(divider)
            }
        }
    }

    private fun pasteTextToEditor(text: String) {
        val ic = currentInputConnection ?: return
        ic.commitText(text, 1)
        lastCommittedLength = text.length
        lastHandledClipText = text
        activeSuggestionText = null
        setClipboardDrawerOpen(false)
        refreshUiState(UiI18n.t("ime_clip_pasted"))
    }

    private fun handleMicTouch(event: MotionEvent) {
        if (isTranscribing) return

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!hasAudioPermission()) {
                    refreshUiState(UiI18n.t("ime_hint_need_perm"))
                    return
                }
                val cfg = configRepo.loadConfig()
                if (isSensitiveField(currentInputEditorInfo) &&
                    cfg.activeAsrProfile().type != AsrProviderType.LOCAL_SHERPA
                ) {
                    refreshUiState(UiI18n.t("ime_hint_sensitive_block"))
                    return
                }
                touchDownTime = System.currentTimeMillis()
                touchStartY = event.y
                cancelGesture = false
                if (recorder.isRecording && handsFreeLocked) {
                    startedOnDown = false
                    handsFreeLocked = false
                    stopRecordingAndTranscribe()
                } else if (!recorder.isRecording) {
                    startedOnDown = true
                    startRecording()
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (!recorder.isRecording || !startedOnDown) return
                val dy = touchStartY - event.y
                val thresholdPx = 80f * resources.displayMetrics.density
                val shouldCancel = dy > thresholdPx
                if (shouldCancel != cancelGesture) {
                    cancelGesture = shouldCancel
                    btnVoiceMic?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    if (cancelGesture) {
                        btnVoiceMic?.setState(LiquidPrismOrbView.OrbState.CANCELING)
                        btnVoiceMic?.setLabel(UiI18n.t("orb_release_cancel"))
                        tvImeStatus?.text = UiI18n.t("ime_hint_cancel")
                    } else {
                        btnVoiceMic?.setState(LiquidPrismOrbView.OrbState.LISTENING)
                        btnVoiceMic?.setLabel(UiI18n.t("orb_listening"))
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!startedOnDown || !recorder.isRecording) return
                val heldMs = System.currentTimeMillis() - touchDownTime
                if (cancelGesture || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    recorder.cancel()
                    btnVoiceMic?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    cuePlayer.playCancel(configRepo.loadConfig().enableSoundCues)
                    handsFreeLocked = false
                    cancelGesture = false
                    waveformView?.setRecordingActive(false)
                    refreshUiState(UiI18n.t("ime_hint_cancelled"))
                    return
                }
                if (heldMs < 350L) {
                    handsFreeLocked = true
                    btnVoiceMic?.setState(LiquidPrismOrbView.OrbState.LISTENING)
                    btnVoiceMic?.setLabel(UiI18n.t("orb_tap_done"))
                    tvImeStatus?.text = UiI18n.t("ime_hint_handsfree", "0.0s")
                } else {
                    stopRecordingAndTranscribe()
                }
            }
        }
    }

    private fun startRecording() {
        val cfg = configRepo.loadConfig()
        btnVoiceMic?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val playedCue = cuePlayer.playStart(cfg.enableSoundCues)
        val ok = recorder.start(
            scope = serviceScope,
            onLevel = {},
            onElapsedMs = { elapsed ->
                if (!cancelGesture) {
                    val sec = String.format(Locale.US, "%.1fs", elapsed / 1000.0)
                    tvImeStatus?.text = if (handsFreeLocked) {
                        UiI18n.t("ime_hint_handsfree", sec)
                    } else {
                        UiI18n.t("ime_hint_recording", sec)
                    }
                }
            },
            onAutoStopped = { pcm ->
                handsFreeLocked = false
                waveformView?.setRecordingActive(false)
                btnVoiceMic?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                cuePlayer.playStop(configRepo.loadConfig().enableSoundCues)
                processCapturedPcm(pcm)
            },
            onError = { msg ->
                handsFreeLocked = false
                waveformView?.setRecordingActive(false)
                refreshUiState(msg)
            },
            skipInitialRecordMs = if (playedCue) 165L else 0L,
            onSpectrum = { frame ->
                waveformView?.updateSpectrum(frame.low, frame.mid, frame.high, frame.level)
                btnVoiceMic?.updateSpectrum(frame.low, frame.mid, frame.high, frame.level)
            }
        )
        if (ok) {
            updateClipSuggestionBar()
            waveformView?.setRecordingActive(true)
            btnVoiceMic?.setState(LiquidPrismOrbView.OrbState.LISTENING)
            btnVoiceMic?.setLabel(UiI18n.t("orb_listening"))
            tvImeStatus?.text = UiI18n.t("orb_listening")
        }
    }

    private fun stopRecordingAndTranscribe() {
        serviceScope.launch {
            val pcm = recorder.stopAndGetPcm()
            waveformView?.setRecordingActive(false)
            btnVoiceMic?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            cuePlayer.playStop(configRepo.loadConfig().enableSoundCues)
            processCapturedPcm(pcm)
        }
    }

    private fun processCapturedPcm(pcm: ShortArray) {
        if (!recorder.hasMinimumSpeech(pcm)) {
            pcm.fill(0)
            refreshUiState(UiI18n.t("ime_hint_too_short"))
            return
        }

        val sensitive = isSensitiveField(currentInputEditorInfo)
        val cfg = configRepo.loadConfig()
        if (sensitive && cfg.activeAsrProfile().type != AsrProviderType.LOCAL_SHERPA) {
            pcm.fill(0)
            refreshUiState(UiI18n.t("ime_hint_sensitive_block"))
            return
        }

        isTranscribing = true
        updateClipSuggestionBar()
        btnVoiceMic?.setState(LiquidPrismOrbView.OrbState.PROCESSING)
        btnVoiceMic?.setLabel(UiI18n.t("orb_recognizing"))

        serviceScope.launch {
            val result = pipeline.process(
                pcm = pcm,
                forceSkipHistory = sensitive,
                forceDisableLlm = sensitive
            ) { stage ->
                tvImeStatus?.text = stage
            }
            isTranscribing = false

            result.onSuccess { res ->
                if (res.finalText.isNotEmpty()) {
                    currentInputConnection?.commitText(res.finalText, 1)
                    lastCommittedLength = if (sensitive) 0 else res.finalText.length
                    val cost = if (res.llmMs > 0) "${res.asrMs}+${res.llmMs}ms" else "${res.asrMs}ms"
                    val hint = when {
                        sensitive -> UiI18n.t("ime_hint_sensitive_ok")
                        res.warning != null -> res.warning
                        else -> UiI18n.t("ime_hint_committed", cost)
                    }
                    refreshUiState(hint)
                } else {
                    refreshUiState(res.warning ?: "")
                }
            }.onFailure { err ->
                refreshUiState(err.message ?: "Failed")
            }
        }
    }

    private fun isSensitiveField(info: EditorInfo?): Boolean {
        if (info == null) return false
        if ((info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0) {
            return true
        }
        val inputType = info.inputType
        val klass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (klass) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    private fun cyclePrivacyMode() {
        if (recorder.isRecording || isTranscribing) return
        val cfg = configRepo.loadConfig()
        val next = when (cfg.privacyMode) {
            PrivacyMode.STRICT_LOCAL -> PrivacyMode.LAN_ONLY
            PrivacyMode.LAN_ONLY -> PrivacyMode.CUSTOM_API
            PrivacyMode.CUSTOM_API -> PrivacyMode.STRICT_LOCAL
        }
        configRepo.saveConfig(cfg.withPrivacyMode(next))
        btnSwitchPrivacy?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        refreshUiState(UiI18n.t("privacy_switched", UiI18n.privacyShort(next)))
    }

    private fun cycleAsrProfile() {
        if (recorder.isRecording || isTranscribing) return
        val cfg = configRepo.loadConfig()
        val list = cfg.asrProfiles
        if (list.size <= 1) {
            refreshUiState(cfg.activeAsrProfile().name)
            return
        }
        val idx = list.indexOfFirst { it.id == cfg.activeAsrProfileId }
        val next = list[(idx + 1) % list.size]
        configRepo.saveConfig(cfg.copy(activeAsrProfileId = next.id))
        refreshUiState(next.name)
    }

    private fun cyclePolishMode() {
        if (recorder.isRecording || isTranscribing) return
        val cfg = configRepo.loadConfig()
        val modes = PolishMode.entries
        val next = modes[(modes.indexOf(cfg.polishMode) + 1) % modes.size]
        configRepo.saveConfig(cfg.copy(polishMode = next))
        refreshUiState(UiI18n.polishTitle(next))
    }

    private fun refreshUiState(statusOverride: String? = null) {
        val cfg = configRepo.loadConfig()
        UiI18n.reload(this, cfg.uiLanguage)
        val activeAsr = cfg.activeAsrProfile()

        val colorCtx = createThemedContext(resolveIsNight(cfg.themeMode))
        val privacyColor = ContextCompat.getColor(
            colorCtx,
            when (cfg.privacyMode) {
                PrivacyMode.STRICT_LOCAL -> R.color.prism_emerald
                PrivacyMode.LAN_ONLY -> R.color.prism_cyan
                PrivacyMode.CUSTOM_API -> R.color.prism_amber
            }
        )
        tvPrivacyBadge?.text = UiI18n.privacyShort(cfg.privacyMode)
        tvPrivacyBadge?.setTextColor(privacyColor)
        ivPrivacyShield?.setColorFilter(privacyColor)

        tvAsrName?.text = activeAsr.name
        val polishLabel = if (cfg.polishMode == PolishMode.RAW) {
            UiI18n.polishShort(PolishMode.RAW)
        } else if (!cfg.llmProfile.enabled) {
            "${UiI18n.polishShort(cfg.polishMode)}(Off)"
        } else {
            UiI18n.polishShort(cfg.polishMode)
        }
        btnSwitchPolish?.text = polishLabel
        btnGrantAudio?.text = UiI18n.t("ime_btn_grant")
        tvImeUndo?.text = UiI18n.t("ime_btn_undo")

        btnVoiceMic?.setState(LiquidPrismOrbView.OrbState.IDLE)
        btnVoiceMic?.setLabel(UiI18n.t("orb_hold_speak"))

        val hasPerm = hasAudioPermission()
        btnGrantAudio?.visibility = if (hasPerm) View.GONE else View.VISIBLE
        updateClipSuggestionBar()

        if (!statusOverride.isNullOrBlank()) {
            tvImeStatus?.text = statusOverride
            return
        }

        if (!hasPerm) {
            tvImeStatus?.text = UiI18n.t("ime_hint_need_perm")
        } else if (activeAsr.type == AsrProviderType.LOCAL_SHERPA &&
            modelManager.findModel(activeAsr.useLocalModelType) == null
        ) {
            tvImeStatus?.text = UiI18n.t("ime_hint_need_model")
        } else {
            tvImeStatus?.text = UiI18n.t("ime_hint_ready")
        }
    }

    private fun updateEnterKeyLabel(info: EditorInfo?) {
        val action = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val key = when (action) {
            EditorInfo.IME_ACTION_SEND -> "ime_key_send"
            EditorInfo.IME_ACTION_SEARCH -> "ime_key_search"
            EditorInfo.IME_ACTION_DONE -> "ime_key_done"
            EditorInfo.IME_ACTION_GO -> "ime_key_go"
            EditorInfo.IME_ACTION_NEXT -> "ime_key_next"
            else -> "ime_key_newline"
        }
        btnEnter?.text = UiI18n.t(key)
    }

    private fun handleEnterAction() {
        val ic = currentInputConnection ?: return
        val action = (currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val multiLine = ((currentInputEditorInfo?.inputType ?: 0) and EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        if (!multiLine && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            if (!ic.performEditorAction(action)) {
                ic.commitText("\n", 1)
            }
        } else {
            ic.commitText("\n", 1)
        }
        lastCommittedLength = 0
    }

    private fun performBackspace() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
        } else {
            ic.deleteSurroundingText(1, 0)
        }
        if (lastCommittedLength > 0) {
            lastCommittedLength = (lastCommittedLength - 1).coerceAtLeast(0)
        }
    }

    private fun commitPunctuation(punc: String) {
        currentInputConnection?.commitText(punc, 1)
        lastCommittedLength = 0
    }

    private fun undoLastCommit() {
        val ic = currentInputConnection ?: return
        if (lastCommittedLength <= 0) return
        val before = ic.getTextBeforeCursor(lastCommittedLength, 0)
        if (!before.isNullOrEmpty() && before.length >= lastCommittedLength) {
            ic.deleteSurroundingText(lastCommittedLength, 0)
        }
        lastCommittedLength = 0
    }

    private fun switchKeyboard() {
        val switched = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            switchToNextInputMethod(false)
        } else {
            false
        }
        if (!switched) {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showInputMethodPicker()
        }
    }

    private fun openSettings() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    private fun hasAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }
}
