package com.dastjerdi.phoneassistant.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Stores API credentials encrypted with a key held by Android Keystore. */
class SecureVault(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("secure_settings", Context.MODE_PRIVATE)
    private val alias = "bozghale_api_key_v1"
    private val githubAlias = "bozghale_github_token_v1"

    fun saveApiKey(value: String) = saveSecret("api_key", alias, value)
    fun readApiKey(): String? = readSecret("api_key", alias)
    fun clearApiKey() = clearSecret("api_key")

    fun saveApiKey(value: String, profile: String) = saveSecret("api_${profileKey(profile)}", alias, value)
    fun readApiKey(profile: String): String? = readSecret("api_${profileKey(profile)}", alias)
    fun clearApiKey(profile: String) = clearSecret("api_${profileKey(profile)}")

    private fun profileKey(profile: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(profile.trim().toByteArray(Charsets.UTF_8))
            .take(12).joinToString("") { "%02x".format(it) }

    fun saveGitHubToken(value: String) = saveSecret("github_token", githubAlias, value)
    fun readGitHubToken(): String? = readSecret("github_token", githubAlias)
    fun clearGitHubToken() = clearSecret("github_token")

    fun saveOpenJarvisToken(value: String) = saveSecret("openjarvis_token", "bozghale_openjarvis_token_v1", value)
    fun readOpenJarvisToken(): String? = readSecret("openjarvis_token", "bozghale_openjarvis_token_v1")
    fun clearOpenJarvisToken() = clearSecret("openjarvis_token")

    private fun saveSecret(prefix: String, keyAlias: String, value: String) {
        if (value.isBlank()) { clearSecret(prefix); return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(keyAlias))
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs.edit()
            .putString("${prefix}_cipher", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString("${prefix}_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    private fun readSecret(prefix: String, keyAlias: String): String? = runCatching {
        val encrypted = prefs.getString("${prefix}_cipher", null) ?: return null
        val iv = prefs.getString("${prefix}_iv", null) ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(keyAlias), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), Charsets.UTF_8)
    }.getOrNull()

    private fun clearSecret(prefix: String) {
        prefs.edit().remove("${prefix}_cipher").remove("${prefix}_iv").apply()
    }

    private fun getOrCreateKey(keyAlias: String): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
    }
}
