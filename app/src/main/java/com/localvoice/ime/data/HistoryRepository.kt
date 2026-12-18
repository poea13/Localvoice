package com.localvoice.ime.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import java.util.UUID

class HistoryRepository(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val keyStore = SecureKeyStore(context)
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()

    fun getEntries(): List<HistoryEntry> {
        val raw = prefs.getString(KEY_HISTORY_JSON, null) ?: return emptyList()
        return try {
            val decrypted = keyStore.decryptText(raw) ?: return emptyList()
            val type = object : TypeToken<List<HistoryEntry>>() {}.type
            val parsed = gson.fromJson<List<HistoryEntry>>(decrypted, type) ?: emptyList()
            if (!keyStore.isEncrypted(raw)) {
                saveEntries(parsed)
            }
            parsed
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addEntry(
        rawText: String,
        finalText: String,
        asrName: String,
        polishMode: PolishMode,
        asrMs: Long,
        llmMs: Long
    ) {
        if (finalText.isBlank()) return
        val current = getEntries().toMutableList()
        current.add(
            0,
            HistoryEntry(
                id = UUID.randomUUID().toString(),
                timestampMs = System.currentTimeMillis(),
                rawText = rawText,
                finalText = finalText,
                asrName = asrName,
                polishMode = polishMode,
                asrMs = asrMs,
                llmMs = llmMs
            )
        )
        val trimmed = if (current.size > MAX_ENTRIES) current.take(MAX_ENTRIES) else current
        saveEntries(trimmed)
    }

    private fun saveEntries(entries: List<HistoryEntry>) {
        val cipherText = keyStore.encryptText(gson.toJson(entries))
        prefs.edit().putString(KEY_HISTORY_JSON, cipherText).apply()
    }

    fun clear() {
        prefs.edit().remove(KEY_HISTORY_JSON).apply()
    }

    fun exportAsJson(): String = gson.toJson(getEntries())

    companion object {
        private const val PREFS_NAME = "local_voice_ime_history"
        private const val KEY_HISTORY_JSON = "history_entries_v1"
        private const val MAX_ENTRIES = 100
    }
}
