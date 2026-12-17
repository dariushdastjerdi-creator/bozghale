package com.dastjerdi.phoneassistant.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Performs a real, minimal authenticated chat-completions request before reporting a provider as reachable. */
object AiConnectionProbe {
    suspend fun test(endpoint: String, model: String, apiKey: String): String = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "کلید API وارد نشده است." }
        require(model.isNotBlank()) { "نام مدل خالی است." }
        val url = EndpointResolver.chatCompletionsUrl(endpoint)
        val body = JSONObject()
            .put("model", model.trim())
            .put("temperature", 0)
            .put("max_tokens", 8)
            .put("messages", JSONArray().put(
                JSONObject().put("role", "user").put("content", "Reply with OK")
            ))
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12000
            readTimeout = 20000
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
        }
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText().take(12000) }.orEmpty()
            if (status !in 200..299) error("اتصال ناموفق؛ پاسخ سرویس $status: ${response.take(500)}")
            val answer = JSONObject(response).getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").optString("content").trim()
            require(answer.isNotBlank()) { "سرویس پاسخ معتبر برنگرداند." }
            "اتصال واقعی موفق است؛ مدل پاسخ داد."
        } finally {
            connection.disconnect()
        }
    }
}
