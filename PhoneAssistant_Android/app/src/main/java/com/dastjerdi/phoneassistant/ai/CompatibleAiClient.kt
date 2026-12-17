package com.dastjerdi.phoneassistant.ai

import android.content.Context
import com.dastjerdi.phoneassistant.data.AssistantSettings
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** OpenAI-compatible chat-completions adapter. User consent is checked before any network call. */
class CompatibleAiClient(context: Context) : AiPlanner {
    private val settings = AssistantSettings(context)

    override fun createTaskPlan(instruction: String): List<String> {
        val config = settings.config()
        check(config.consent) { "ارسال دستور به سرویس هوش مصنوعی تأیید نشده است." }
        val key = settings.apiKey()?.takeIf { it.isNotBlank() }
            ?: error("کلید API تنظیم نشده است؛ نقشه محلی استفاده می‌شود.")
        val endpoint = EndpointResolver.chatCompletionsUrl(config.endpoint)
        val system = "تو برنامه‌ریز دستیار اجرایی فارسی هستی. فقط یک آرایه JSON از 3 تا 8 رشته فارسی برگردان؛ هر رشته یک مرحله عملی و ایمن باشد. هیچ متن بیرون JSON ننویس."
        val body = JSONObject().put("model", config.model).put("temperature", 0.2)
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", system))
                .put(JSONObject().put("role", "user").put("content", instruction)))
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            instanceFollowRedirects = false
            connectTimeout = 15000
            readTimeout = 45000
            doOutput = true
            setRequestProperty("Authorization", "Bearer $key")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.use { input ->
                val output = StringBuilder()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= MAX_RESPONSE_BYTES) { "پاسخ سرویس بیش از حد مجاز است." }
                    output.append(String(buffer, 0, count, Charsets.UTF_8))
                }
                output.toString()
            }.orEmpty()
            if (code !in 200..299) error("خطای سرویس هوش مصنوعی ($code): ${response.take(400)}")
            val content = JSONObject(response).getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").getString("content").trim()
            val cleaned = content.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            val array = JSONArray(cleaned)
            (0 until array.length())
                .map { array.getString(it).trim().take(MAX_STEP_CHARS) }
                .filter { it.isNotBlank() }
                .take(8)
                .also { require(it.isNotEmpty()) { "پاسخ مدل شامل مرحله قابل استفاده نبود." } }
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val MAX_RESPONSE_BYTES = 1024 * 1024
        const val MAX_STEP_CHARS = 500
    }
}
