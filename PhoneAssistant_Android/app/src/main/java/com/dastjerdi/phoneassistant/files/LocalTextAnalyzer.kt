package com.dastjerdi.phoneassistant.files

/** Small offline analyzer for user-selected UTF-8 text. It never performs network access. */
object LocalTextAnalyzer {
    data class Analysis(
        val characters: Int,
        val words: Int,
        val lines: Int,
        val headings: List<String>,
        val summary: String,
        val keywords: List<String>
    )

    private val stopWords = setOf(
        "از", "به", "در", "با", "برای", "که", "این", "آن", "را", "و", "یا", "اما",
        "اگر", "یک", "های", "ها", "است", "هست", "بود", "شد", "شود", "می", "کرد",
        "کنند", "تا", "بر", "هم", "نیز", "پس", "چه", "چون", "من", "تو", "او", "ما",
        "شما", "آنها", "the", "and", "for", "with", "from", "that", "this", "are", "was"
    )

    fun analyze(text: String): Analysis {
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val tokens = Regex("[\\p{L}\\p{N}]{2,}").findAll(normalized.lowercase())
            .map { it.value.trim('-', '_') }
            .filter { it.length >= 2 && it !in stopWords }
            .toList()
        val headings = normalized.lineSequence()
            .map { it.trim() }
            .filter { line ->
                val hasLatinUpper = Regex("[A-Z]").containsMatchIn(line) && !Regex("[a-z]").containsMatchIn(line)
                line.startsWith("#") || (line.length in 3..90 && hasLatinUpper)
            }
            .map { it.removePrefix("#").trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(8)
            .toList()
        val sentences = normalized.split(Regex("(?<=[.!؟?])\\s+|\\n{2,}"))
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.length >= 35 }
        val summary = sentences.take(3).joinToString(" ").take(900)
            .ifBlank { normalized.replace(Regex("\\s+"), " ").trim().take(900) }
        val keywords = tokens.groupingBy { it }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(10)
            .map { it.key }
        return Analysis(
            characters = normalized.length,
            words = Regex("\\S+").findAll(normalized).count(),
            lines = if (normalized.isEmpty()) 0 else normalized.count { it == '\n' } + 1,
            headings = headings,
            summary = summary,
            keywords = keywords
        )
    }
}
