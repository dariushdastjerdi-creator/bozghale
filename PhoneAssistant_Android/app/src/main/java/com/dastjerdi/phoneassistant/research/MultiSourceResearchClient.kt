package com.dastjerdi.phoneassistant.research

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.net.URL

/** Read-only public research adapters. Search terms only are sent; no local attachment content is used. */
class MultiSourceResearchClient {
    data class Source(val provider: String, val title: String, val extract: String, val url: String)

    fun search(query: String, perSource: Int = 4): List<Source> {
        val q = query.trim().take(180)
        require(q.isNotBlank()) { "عبارت جست‌وجو خالی است." }
        val results = mutableListOf<Source>()
        runCatching { wikipedia(q, perSource.coerceIn(1, 5)) }.getOrNull()?.let(results::addAll)
        runCatching { wikidata(q, perSource.coerceIn(1, 5)) }.getOrNull()?.let(results::addAll)
        runCatching { crossref(q, perSource.coerceIn(1, 5)) }.getOrNull()?.let(results::addAll)
        return results.distinctBy { it.url }.take(12)
    }

    private fun wikipedia(query: String, limit: Int): List<Source> {
        val encoded = enc(query)
        val endpoint = "https://fa.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encoded&format=json&utf8=1&srlimit=$limit"
        val json = get(endpoint)
        val rows = json.getJSONObject("query").getJSONArray("search")
        return (0 until rows.length()).mapNotNull { i ->
            val row = rows.optJSONObject(i) ?: return@mapNotNull null
            val title = row.optString("title").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val snippet = row.optString("snippet").replace(Regex("<[^>]+>"), " ").replace("&quot;", "\"")
                .replace("&amp;", "&").replace(Regex("\\s+"), " ").trim().take(450)
            Source("ویکی‌پدیای فارسی", title, snippet, "https://fa.wikipedia.org/wiki/" + enc(title.replace(' ', '_')))
        }
    }

    private fun wikidata(query: String, limit: Int): List<Source> {
        val endpoint = "https://www.wikidata.org/w/api.php?action=wbsearchentities&search=${enc(query)}&language=fa&uselang=fa&format=json&limit=$limit"
        val rows = get(endpoint).optJSONArray("search") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { i ->
            val row = rows.optJSONObject(i) ?: return@mapNotNull null
            val id = row.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val title = row.optString("label").ifBlank { id }
            val description = row.optString("description").take(450)
            Source("ویکی‌داده", title, description, "https://www.wikidata.org/wiki/$id")
        }
    }

    private fun crossref(query: String, limit: Int): List<Source> {
        val endpoint = "https://api.crossref.org/works?query=${enc(query)}&rows=$limit&select=title,author,published,URL,DOI,abstract"
        val rows = get(endpoint).getJSONObject("message").getJSONArray("items")
        return (0 until rows.length()).mapNotNull { i ->
            val row = rows.optJSONObject(i) ?: return@mapNotNull null
            val titles = row.optJSONArray("title")
            val title = titles?.optString(0)?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val abstract = row.optString("abstract").replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim().take(500)
            val doi = row.optString("DOI")
            val url = row.optString("URL").ifBlank { if (doi.isNotBlank()) "https://doi.org/$doi" else "" }
            if (url.isBlank()) null else Source("Crossref / پژوهش علمی", title, abstract.ifBlank { "چکیده در پاسخ عمومی Crossref موجود نبود." }, url)
        }
    }

    private fun get(endpoint: String): JSONObject {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 16000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "BozghaleAssistant/0.8 (Android; read-only research)")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = connection.responseCode
            if (code !in 200..299) error("سرویس پژوهش پاسخ $code داد.")
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            JSONObject(body)
        } finally { connection.disconnect() }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}
