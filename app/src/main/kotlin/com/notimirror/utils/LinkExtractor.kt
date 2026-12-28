package com.notimirror.utils

/**
 * Extracts the first HTTP/HTTPS URL from notification text so users can open links
 * directly in the tablet's browser with one tap.
 */
object LinkExtractor {

    private val urlRegex = Regex("""https?://[^\s\u4e00-\u9fff<>\"'`]+""", RegexOption.IGNORE_CASE)
    private val trailingPunctuation = setOf(
        '.', ',', ';', ':', '!', '?', ')', ']', '}', '>',
        '。', '，', '；', '：', '！', '？', '）', '】', '》', '」', '』', '、'
    )

    fun extractFirstUrl(vararg texts: String?): String? {
        val combined = texts.filterNotNull().filter { it.isNotBlank() }.joinToString(" ")
        if (combined.isBlank()) return null

        val match = urlRegex.find(combined)?.value ?: return null
        var cleaned = match
        while (cleaned.isNotEmpty() && cleaned.last() in trailingPunctuation) {
            cleaned = cleaned.dropLast(1)
        }
        return cleaned.takeIf { it.length > 10 }
    }
}
