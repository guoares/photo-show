package com.guoares.photoshow.data.local

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.guoares.photoshow.domain.model.SourceCredentials
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class CryptoCredentialStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun save(sourceId: String, credentials: SourceCredentials) {
        val rawJson = json.encodeToString(credentials)
        val encoded = runCatching { encryptWithKeystore(rawJson) }
            .getOrElse { "PLAIN:" + Base64.encodeToString(rawJson.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP) }
        prefs.edit().putString(KEY_PREFIX + sourceId, encoded).apply()
    }

    fun get(sourceId: String): SourceCredentials {
        val stored = prefs.getString(KEY_PREFIX + sourceId, null) ?: return SourceCredentials()
        val rawJson = runCatching {
            if (stored.startsWith("PLAIN:")) {
                String(Base64.decode(stored.removePrefix("PLAIN:"), Base64.NO_WRAP), StandardCharsets.UTF_8)
            } else {
                decryptWithKeystore(stored)
            }
        }.getOrNull() ?: return SourceCredentials()
        return runCatching { json.decodeFromString<SourceCredentials>(rawJson) }
            .getOrDefault(SourceCredentials())
    }

    fun delete(sourceId: String) {
        prefs.edit().remove(KEY_PREFIX + sourceId).apply()
    }

    private fun getOrCreateKey(): SecretKey {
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

    private fun encryptWithKeystore(plaintext: String): String {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        return "GCM:$ivB64:$ctB64"
    }

    private fun decryptWithKeystore(payload: String): String {
        val parts = payload.removePrefix("GCM:").split(":", limit = 2)
        if (parts.size != 2) error("Invalid encrypted credential payload")
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        val plainBytes = cipher.doFinal(ciphertext)
        return String(plainBytes, StandardCharsets.UTF_8)
    }

    companion object {
        private const val PREF_NAME = "photoshow_secure_creds"
        private const val KEY_PREFIX = "cred_"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "photoshow_cred_master_key"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
