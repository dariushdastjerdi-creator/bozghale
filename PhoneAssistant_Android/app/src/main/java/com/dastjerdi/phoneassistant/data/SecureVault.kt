package com.dastjerdi.phoneassistant.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Stores API credentials encrypted with a key held by Android Keystore. */
class SecureVault(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("secure_settings", Context.MODE_PRIVATE)
    private val alias = "bozghale_api_key_v1"
    private val githubAlias = "bozghale_github_token_v1"

    fun saveApiKey(value: String) {
        if (value.isBlank()) { clearApiKey(); return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs.edit()
            .putString("api_key_cipher", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString("api_key_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    fun saveApiKey(value: String, profile: String) = saveSecret("api_${profileKey(profile)}", alias, value)\n    fun readApiKey(profile: String): String? = readSecret("api_${profileKey(profile)}", alias)\n    fun clearApiKey(profile: String) {\n        val prefix = "api_${profileKey(profile)}"\n        prefs.edit().remove("${prefix}_cipher").remove("${prefix}_iv").apply()\n    }\n\n    private fun profileKey(profile: String): String =\n        java.security.MessageDigest.getInstance("SHA-256")\n            .digest(profile.trim().toByteArray(Charsets.UTF_8))\n            .take(12).joinToString("") { "%02x".format(it) }\n\n    fun readApiKey(): String? = runCatching {
        val encrypted = prefs.getString("api_key_cipher", null) ?: return null
        val iv = prefs.getString("api_key_iv", null) ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), Charsets.UTF_8)
    }.getOrNull()


    fun saveGitHubToken(value: String) = saveSecret("github_token", githubAlias, value)
    fun readGitHubToken(): String? = readSecret("github_token", githubAlias)
    fun clearGitHubToken() { prefs.edit().remove("github_token_cipher").remove("github_token_iv").apply() }

    private fun saveSecret(prefix: String, keyAlias: String, value: String) {
        if (value.isBlank()) return
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(keyAlias))
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs.edit().putString("${prefix}_cipher", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString("${prefix}_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP)).apply()
    }

    private fun readSecret(prefix: String, keyAlias: String): String? = runCatching {
        val encrypted = prefs.getString("${prefix}_cipher", null) ?: return null
        val iv = prefs.getString("${prefix}_iv", null) ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(keyAlias), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), Charsets.UTF_8)
    }.getOrNull()

    fun clearApiKey() {
        prefs.edit().remove("api_key_cipher").remove("api_key_iv").apply()
    }

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
    }
}
