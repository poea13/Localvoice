package com.localvoice.ime.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import java.util.UUID

/**
 * 纯本机剪贴板历史仓库：AES-256-GCM 加密存储、仅前台读取、非置顶条目 1 小时自动过期、
 * 置顶优先、上限 30 条，并已排除在 Android 云备份与换机迁移之外。
 */
class ClipboardHistoryRepository(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val keyStore = SecureKeyStore(context)
    private val gson: Gson = GsonBuilder().create()

    fun getEntries(): List<ClipboardEntry> {
        val raw = prefs.getString(KEY_ENTRIES_JSON, null) ?: return emptyList()
        return try {
            val decrypted = keyStore.decryptText(raw) ?: return emptyList()
            val type = object : TypeToken<List<ClipboardEntry>>() {}.type
            val parsed = gson.fromJson<List<ClipboardEntry>>(decrypted, type) ?: emptyList()
            val pruned = pruneExpired(parsed, System.currentTimeMillis())
            if (!keyStore.isEncrypted(raw) || pruned.size != parsed.size) {
                saveEntries(pruned)
            }
            pruned
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun record(rawText: CharSequence?): ClipboardEntry? {
        val normalized = normalizeClipboardText(rawText) ?: return null
        if (isLikelySensitive(normalized)) return null
        val nextList = mergeEntry(getEntries(), normalized, System.currentTimeMillis())
        saveEntries(nextList)
        return nextList.firstOrNull { it.text == normalized }
    }

    fun togglePin(id: String) {
        val current = getEntries().map {
            if (it.id == id) it.copy(pinned = !it.pinned) else it
        }
        saveEntries(sortPinnedFirst(current))
    }

    fun delete(id: String) {
        val remaining = getEntries().filterNot { it.id == id }
        saveEntries(remaining)
    }

    fun clear() {
        prefs.edit().remove(KEY_ENTRIES_JSON).apply()
    }

    private fun saveEntries(entries: List<ClipboardEntry>) {
        val cipherText = keyStore.encryptText(gson.toJson(entries))
        prefs.edit().putString(KEY_ENTRIES_JSON, cipherText).apply()
    }

    companion object {
        private const val PREFS_NAME = "local_voice_ime_clipboard"
        private const val KEY_ENTRIES_JSON = "clipboard_entries_v1"
        const val MAX_ENTRIES = 30
        const val MAX_TEXT_LENGTH = 4000
        const val DEFAULT_TTL_MS = 60L * 60L * 1000L

        private val OTP_REGEX = Regex("^\\d{4,8}$")
        private val MNEMONIC_12_REGEX = Regex("^[a-z]{3,8}(\\s+[a-z]{3,8}){11}$")
        private val MNEMONIC_24_REGEX = Regex("^[a-z]{3,8}(\\s+[a-z]{3,8}){23}$")
        private val SENSITIVE_PREFIXES = listOf(
            "sk-", "AIza", "ghp_", "gho_", "github_pat_", "xoxb-", "xoxp-", "Bearer ", "-----BEGIN "
        )

        fun normalizeClipboardText(raw: CharSequence?): String? {
            if (raw == null) return null
            val trimmed = raw.toString().trim()
            if (trimmed.isEmpty()) return null
            return if (trimmed.length > MAX_TEXT_LENGTH) {
                trimmed.substring(0, MAX_TEXT_LENGTH)
            } else {
                trimmed
            }
        }

        fun isLikelySensitive(text: String): Boolean {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return false
            if (OTP_REGEX.matches(trimmed)) return true
            if (SENSITIVE_PREFIXES.any { trimmed.startsWith(it, ignoreCase = false) }) return true
            if (trimmed.startsWith("bearer ", ignoreCase = true)) return true
            if (MNEMONIC_12_REGEX.matches(trimmed) || MNEMONIC_24_REGEX.matches(trimmed)) return true

            val hasWhitespace = trimmed.any { it.isWhitespace() }
            if (!hasWhitespace &&
                trimmed.length >= 20 &&
                !trimmed.startsWith("http://", ignoreCase = true) &&
                !trimmed.startsWith("https://", ignoreCase = true)
            ) {
                var classes = 0
                if (trimmed.any { it in 'a'..'z' }) classes++
                if (trimmed.any { it in 'A'..'Z' }) classes++
                if (trimmed.any { it in '0'..'9' }) classes++
                if (trimmed.any { !it.isLetterOrDigit() }) classes++
                if (classes >= 3) return true
            }
            return false
        }

        fun pruneExpired(
            items: List<ClipboardEntry>,
            nowMs: Long,
            ttlMs: Long = DEFAULT_TTL_MS
        ): List<ClipboardEntry> {
            return items.filter { entry ->
                if (entry.pinned) {
                    true
                } else {
                    val age = nowMs - entry.timestampMs
                    age in 0..ttlMs
                }
            }
        }

        fun mergeEntry(
            existing: List<ClipboardEntry>,
            normalizedText: String,
            nowMs: Long
        ): List<ClipboardEntry> {
            val prev = existing.firstOrNull { it.text == normalizedText }
            val updatedItem = ClipboardEntry(
                id = prev?.id ?: UUID.randomUUID().toString(),
                text = normalizedText,
                timestampMs = nowMs,
                pinned = prev?.pinned ?: false
            )
            val withoutDup = existing.filterNot { it.text == normalizedText }
            val fresh = pruneExpired(listOf(updatedItem) + withoutDup, nowMs)
            return sortPinnedFirst(fresh).take(MAX_ENTRIES)
        }

        private fun sortPinnedFirst(items: List<ClipboardEntry>): List<ClipboardEntry> {
            val pinned = items.filter { it.pinned }.sortedByDescending { it.timestampMs }
            val normal = items.filterNot { it.pinned }.sortedByDescending { it.timestampMs }
            return pinned + normal
        }
    }
}
