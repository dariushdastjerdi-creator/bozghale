package com.dastjerdi.phoneassistant.agent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Atomic, app-private checkpoints; never stores API keys or attachment contents. */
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
        temp.writeText(payload.toString(), Charsets.UTF_8)
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
    }

    fun load(taskId: String): JSONObject? {
        val safeId = taskId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80)
        val file = File(directory, "$safeId.json")
        if (!file.isFile || file.length() > MAX_CHECKPOINT_BYTES) return null
        return runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    fun delete(taskId: String) {
        val safeId = taskId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80)
        File(directory, "$safeId.json").delete()
    }

    companion object { private const val MAX_CHECKPOINT_BYTES = 512 * 1024L }
}
