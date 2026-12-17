package com.dastjerdi.phoneassistant.agent

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Atomic, AES-GCM encrypted app-private checkpoints; never stores API keys or raw file-read contents. */
class AgentCheckpointStore(context: Context) {
    private val directory = File(context.filesDir, "agent-checkpoints").apply { mkdirs() }

    fun save(taskId: String, goal: String, observations: List<AgentObservation>, pendingTool: String? = null, pendingArgs: JSONObject? = null) {
        val safeId = taskId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80)
        val rows = JSONArray()
        observations.forEach { row ->
            rows.put(JSONObject()
                .put("step", row.step)
                .put("tool", row.toolName)
                .put("arguments", row.arguments)
                .put("output", if (row.toolName in setOf("read_selected_phone_text_file", "read_workspace_file")) "[محتوای فایل در checkpoint ذخیره نشد؛ در صورت نیاز دوباره خوانده شود.]" else row.output.take(12000))
                .put("verified", row.verified)
                .put("error", row.error ?: JSONObject.NULL))
        }
        val payload = JSONObject()
            .put("taskId", safeId)
            .put("goal", goal.take(4000))
            .put("observations", rows)
            .put("pendingTool", pendingTool ?: JSONObject.NULL)
            .put("pendingArgs", pendingArgs ?: JSONObject.NULL)
            .put("updatedAt", System.currentTimeMillis())
        val target = File(directory, "$safeId.json")
        val temp = File(directory, "$safeId.tmp")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(payload.toString().toByteArray(Charsets.UTF_8))
        val envelope = JSONObject()
            .put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .put("data", Base64.encodeToString(encrypted, Base64.NO_WRAP))
        temp.writeText(envelope.toString(), Charsets.UTF_8)
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
    }

    fun load(taskId: String): JSONObject? {
        val safeId = taskId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80)
        val file = File(directory, "$safeId.json")
        if (!file.isFile || file.length() > MAX_CHECKPOINT_BYTES) return null
        return runCatching {
            val envelope = JSONObject(file.readText(Charsets.UTF_8))
            val iv = Base64.decode(envelope.getString("iv"), Base64.NO_WRAP)
            val encrypted = Base64.decode(envelope.getString("data"), Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            JSONObject(String(cipher.doFinal(encrypted), Charsets.UTF_8))
        }.getOrNull()
    }

    fun delete(taskId: String) {
        val safeId = taskId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80)
        File(directory, "$safeId.json").delete()
    }

    private fun getOrCreateKey(): SecretKey {
        val alias = "bozghale_agent_checkpoint_v1"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    companion object { private const val MAX_CHECKPOINT_BYTES = 1024 * 1024L }
}
