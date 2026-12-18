package com.localvoice.ime.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.Toast
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.localvoice.ime.R
import com.localvoice.ime.data.AsrProfile
import com.localvoice.ime.data.AsrProviderType
import com.localvoice.ime.data.LocalModelType
import com.localvoice.ime.data.PresetTemplates
import com.localvoice.ime.i18n.UiI18n
import java.util.UUID

object ProfileDialogs {

    fun showAsrProfileDialog(
        context: Context,
        existing: AsrProfile?,
        existingKeyMask: String?,
        onSave: (AsrProfile, String?) -> Unit
    ) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_asr_profile, null)
        val presetsBox = view.findViewById<LinearLayout>(R.id.containerAsrPresets)
        val etName = view.findViewById<TextInputEditText>(R.id.etAsrName)
        val spinnerType = view.findViewById<Spinner>(R.id.spinnerAsrType)
        val tilBaseUrl = view.findViewById<TextInputLayout>(R.id.tilAsrBaseUrl)
        val etBaseUrl = view.findViewById<TextInputEditText>(R.id.etAsrBaseUrl)
        val tilModel = view.findViewById<TextInputLayout>(R.id.tilAsrModel)
        val etModel = view.findViewById<TextInputEditText>(R.id.etAsrModel)
        val tilApiKey = view.findViewById<TextInputLayout>(R.id.tilAsrApiKey)
        val etApiKey = view.findViewById<TextInputEditText>(R.id.etAsrApiKey)
        val etLanguage = view.findViewById<TextInputEditText>(R.id.etAsrLanguage)
        val tilPrompt = view.findViewById<TextInputLayout>(R.id.tilAsrPrompt)
        val etPrompt = view.findViewById<TextInputEditText>(R.id.etAsrPrompt)

        val types = AsrProviderType.entries
        spinnerType.adapter = ArrayAdapter(
            context,
            android.R.layout.simple_spinner_dropdown_item,
            types.map { it.displayName }
        )

        fun updateFieldVisibility(type: AsrProviderType) {
            val isLocal = type == AsrProviderType.LOCAL_SHERPA
            tilBaseUrl.visibility = if (isLocal) View.GONE else View.VISIBLE
            tilModel.visibility = if (isLocal) View.GONE else View.VISIBLE
            tilApiKey.visibility = if (isLocal) View.GONE else View.VISIBLE
            tilPrompt.visibility = if (isLocal) View.GONE else View.VISIBLE
        }

        spinnerType.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                updateFieldVisibility(types[pos])
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        for (preset in PresetTemplates.asrPresets) {
            val btn = MaterialButton(
                context,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = preset.label
                textSize = 11f
                setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.prism_text_primary))
                strokeColor = androidx.core.content.ContextCompat.getColorStateList(context, R.color.prism_card_stroke)
                cornerRadius = (10 * context.resources.displayMetrics.density).toInt()
                setOnClickListener {
                    etName.setText(preset.name)
                    spinnerType.setSelection(types.indexOf(preset.type))
                    etBaseUrl.setText(preset.baseUrl)
                    etModel.setText(preset.model)
                    etLanguage.setText(preset.language)
                    etPrompt.setText(preset.prompt)
                    updateFieldVisibility(preset.type)
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = 12 }
            presetsBox.addView(btn, lp)
        }

        if (existing != null) {
            etName.setText(existing.name)
            spinnerType.setSelection(types.indexOf(existing.type).coerceAtLeast(0))
            etBaseUrl.setText(existing.baseUrl)
            etModel.setText(existing.model)
            etApiKey.setText("")
            if (!existingKeyMask.isNullOrBlank()) {
                tilApiKey.hint = UiI18n.t("key_saved_masked_hint", existingKeyMask)
            }
            etLanguage.setText(existing.language)
            etPrompt.setText(existing.prompt)
            updateFieldVisibility(existing.type)
        } else {
            val firstPreset = PresetTemplates.asrPresets.first()
            etName.setText(firstPreset.name)
            spinnerType.setSelection(types.indexOf(firstPreset.type))
            etBaseUrl.setText(firstPreset.baseUrl)
            etModel.setText(firstPreset.model)
            etLanguage.setText(firstPreset.language)
            etPrompt.setText(firstPreset.prompt)
            updateFieldVisibility(firstPreset.type)
        }

        MaterialAlertDialogBuilder(context, R.style.Theme_LocalVoiceIME_Dialog)
            .setTitle(if (existing == null) "新增语音识别引擎" else "编辑引擎配置")
            .setView(view)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                val name = etName.text?.toString()?.trim().orEmpty()
                val type = types[spinnerType.selectedItemPosition]
                val baseUrl = etBaseUrl.text?.toString()?.trim().orEmpty()
                val model = etModel.text?.toString()?.trim().orEmpty()
                val apiKey = etApiKey.text?.toString()?.trim().orEmpty()
                val language = etLanguage.text?.toString()?.trim().orEmpty()
                val prompt = etPrompt.text?.toString()?.trim().orEmpty()

                if (name.isEmpty()) {
                    Toast.makeText(context, "请输入引擎名称", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (type != AsrProviderType.LOCAL_SHERPA && baseUrl.isEmpty()) {
                    Toast.makeText(context, "请填写 API Base URL", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }

                val saved = AsrProfile(
                    id = existing?.id ?: "asr_${UUID.randomUUID().toString().take(8)}",
                    name = name,
                    type = type,
                    baseUrl = baseUrl,
                    model = model,
                    language = language,
                    prompt = prompt,
                    useLocalModelType = existing?.useLocalModelType ?: LocalModelType.SENSE_VOICE
                )
                val keyUpdate: String? = if (existing != null && apiKey.isEmpty()) null else apiKey
                onSave(saved, keyUpdate)
            }
            .show()
    }
}
