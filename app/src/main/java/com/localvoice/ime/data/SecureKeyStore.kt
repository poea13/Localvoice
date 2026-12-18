package com.localvoice.ime.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 使用 AndroidKeyStore AES-256-GCM 加密保存各引擎与大模型的 API Key 及本地敏感历史，
 * 避免密钥与隐私文本以明文形式写入配置 JSON。
 *
 * 注（I1 权衡）：不强制启用 setUnlockedDeviceRequired(true)，以保留现有 KeyStore 别名兼容性并允许用户按需扩展免解锁语音场景。
 */
class SecureKeyStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveKey(profileId: String, apiKey: String) {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            deleteKey(profileId)
            return
        }
        prefs.edit().putString(KEY_PREFIX + profileId, encryptBytesToBase64(trimmed.toByteArray(StandardCharsets.UTF_8))).apply()
    }

    fun getKey(profileId: String): String {
        val encoded = prefs.getString(KEY_PREFIX + profileId, null) ?: return ""
        return decryptBase64ToString(encoded).orEmpty()
    }

    fun getMaskedKeyHint(profileId: String): String? {
        val key = getKey(profileId)
        if (key.isEmpty()) return null
        return if (key.length >= 4) "••••${key.takeLast(4)}" else "••••"
    }

    fun hasKey(profileId: String): Boolean = getKey(profileId).isNotEmpty()

    fun deleteKey(profileId: String) {
        prefs.edit().remove(KEY_PREFIX + profileId).apply()
    }

    fun encryptText(plainText: String): String {
        val b64 = encryptBytesToBase64(plainText.toByteArray(StandardCharsets.UTF_8))
        return ENC_PREFIX + b64
    }

    fun decryptText(stored: String): String? {
        if (!stored.startsWith(ENC_PREFIX)) {
            return stored
        }
        return decryptBase64ToString(stored.removePrefix(ENC_PREFIX))
    }

    fun isEncrypted(stored: String): Boolean = stored.startsWith(ENC_PREFIX)

    private fun encryptBytesToBase64(plainBytes: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plainBytes)
        val payload = ByteArray(1 + iv.size + encrypted.size)
        payload[0] = iv.size.toByte()
        System.arraycopy(iv, 0, payload, 1, iv.size)
        System.arraycopy(encrypted, 0, payload, 1 + iv.size, encrypted.size)
        return Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    private fun decryptBase64ToString(encoded: String): String? {
        return try {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            if (payload.size < 2) return null
            val ivLen = payload[0].toInt() and 0xFF
            if (payload.size <= 1 + ivLen) return null
            val iv = payload.copyOfRange(1, 1 + ivLen)
            val encrypted = payload.copyOfRange(1 + ivLen, payload.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(encrypted), StandardCharsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    companion object {
        private const val PREFS_NAME = "secure_api_keys"
        private const val KEY_PREFIX = "key_"
        private const val ENC_PREFIX = "enc_v1:"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "local_voice_ime_master_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
