package com.example.telegramdirect

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/**
 * Keeps Telegram API credentials encrypted at rest with an Android Keystore AES-GCM key.
 * The API hash is never returned to the UI after saving; callers retrieve it only when
 * initializing the Telegram client.
 */
class TelegramDirectSecretStore(context: Context) {
    private val preferences = context.getSharedPreferences("telegram_direct_secrets", Context.MODE_PRIVATE)

    @Synchronized
    fun saveApiCredentials(apiId: String, apiHash: String) {
        val cleanId = apiId.trim()
        val cleanHash = apiHash.trim()
        require(cleanId.matches(Regex("[1-9][0-9]{3,9}"))) { "API ID phải là số hợp lệ." }
        require(cleanHash.matches(Regex("[a-fA-F0-9]{32}"))) { "API Hash phải có đúng 32 ký tự hexadecimal." }
        val encrypted = encrypt(cleanHash.toByteArray(Charsets.UTF_8))
        check(preferences.edit()
            .putString(KEY_API_ID, cleanId)
            .putString(KEY_API_HASH, encrypted)
            .commit()) { "Không lưu được thông tin Telegram." }
    }

    @Synchronized
    fun getApiCredentials(): ApiCredentials? {
        val id = preferences.getString(KEY_API_ID, null) ?: return null
        val encrypted = preferences.getString(KEY_API_HASH, null) ?: return null
        val hash = runCatching { decrypt(encrypted).toString(Charsets.UTF_8) }.getOrNull() ?: return null
        return ApiCredentials(id.toIntOrNull() ?: return null, hash)
    }

    @Synchronized
    fun getOrCreateDatabaseKey(): ByteArray {
        preferences.getString(KEY_DATABASE_KEY, null)?.let { stored ->
            return decrypt(stored)
        }
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val stored = encrypt(key)
        check(preferences.edit().putString(KEY_DATABASE_KEY, stored).commit()) {
            "Không lưu được khóa mã hóa cơ sở dữ liệu Telegram."
        }
        return key
    }

    @Synchronized
    fun hasApiCredentials(): Boolean = getApiCredentials() != null

    /** Bot token is stored only on the selected Gateway TV, encrypted with Android Keystore. */
    @Synchronized
    fun saveBotToken(token: String) {
        val clean = token.trim()
        require(clean.matches(Regex("[0-9]{5,15}:[A-Za-z0-9_-]{20,}"))) { "Bot Token không đúng định dạng." }
        val encrypted = encrypt(clean.toByteArray(Charsets.UTF_8))
        check(preferences.edit().putString(KEY_BOT_TOKEN, encrypted).commit()) { "Không lưu được Bot Token." }
    }

    @Synchronized
    fun getBotToken(): String? {
        val encrypted = preferences.getString(KEY_BOT_TOKEN, null) ?: return null
        return runCatching { decrypt(encrypted).toString(Charsets.UTF_8) }.getOrNull()
    }

    @Synchronized
    fun hasBotToken(): Boolean = !getBotToken().isNullOrBlank()

    @Synchronized
    fun clearBotToken() {
        preferences.edit().remove(KEY_BOT_TOKEN).commit()
    }

    @Synchronized
    fun clear() {
        preferences.edit().clear().commit()
    }

    private fun encrypt(value: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(value)
        return Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    private fun decrypt(value: String): ByteArray {
        val packed = Base64.decode(value, Base64.NO_WRAP)
        require(packed.size > IV_SIZE)
        val iv = packed.copyOfRange(0, IV_SIZE)
        val encrypted = packed.copyOfRange(IV_SIZE, packed.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(encrypted)
    }

    private fun getOrCreateKey(): java.security.Key {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        keyStore.getKey(KEY_ALIAS, null)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    data class ApiCredentials(val apiId: Int, val apiHash: String)

    private companion object {
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val KEY_ALIAS = "family_screen_telegram_api_key"
        const val KEY_API_ID = "api_id"
        const val KEY_API_HASH = "api_hash"
        const val KEY_DATABASE_KEY = "database_encryption_key"
        const val KEY_BOT_TOKEN = "bot_api_token"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}
