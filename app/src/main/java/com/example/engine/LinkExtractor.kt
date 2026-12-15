package com.example.engine

import java.util.regex.Pattern

object LinkExtractor {

    private val GENERIC_URL_PATTERN = Pattern.compile(
        "(https?://[\\w\\-._~:/?#\\[\\]@!$&'()*+,;=%]+)",
        Pattern.CASE_INSENSITIVE
    )

    private val FORMS_GLE_PATTERN = Pattern.compile(
        "(?:https?://)?(forms\\.gle/[A-Za-z0-9_-]+|docs\\.google\\.com/forms/[^\\s<>\"'()]+)",
        Pattern.CASE_INSENSITIVE
    )

    private fun isTruncatedByEllipsis(text: String, matchEnd: Int): Boolean {
        if (matchEnd >= text.length) return false
        val tail = text.substring(matchEnd)
        return tail.startsWith("…") || tail.startsWith("...")
    }

    fun extractUrls(text: String?): List<String> {
        if (text.isNullOrBlank()) return emptyList()
        val matcher = GENERIC_URL_PATTERN.matcher(text)
        val results = linkedSetOf<String>()
        while (matcher.find()) {
            if (isTruncatedByEllipsis(text, matcher.end())) continue
            val raw = matcher.group(1)?.trimEnd('.', ',', ')', ']', ';', '"', '\'') ?: continue
            if (raw.endsWith("…")) continue
            if (raw.startsWith("http://", ignoreCase = true) ||
                raw.startsWith("https://", ignoreCase = true)
            ) {
                results.add(raw)
            }
        }
        return results.toList()
    }

    fun extractGoogleFormLinks(text: String?): List<String> {
        if (text.isNullOrBlank()) return emptyList()
        val matcher = FORMS_GLE_PATTERN.matcher(text)
        val results = linkedSetOf<String>()
        while (matcher.find()) {
            if (isTruncatedByEllipsis(text, matcher.end())) continue
            val matched = matcher.group(0)?.trimEnd('.', ',', ')', ']', ';', '"', '\'') ?: continue
            if (matched.endsWith("…")) continue
            val normalized = if (matched.startsWith("http://", ignoreCase = true) ||
                matched.startsWith("https://", ignoreCase = true)
            ) {
                matched
            } else {
                "https://$matched"
            }
            if (normalized.contains("forms.gle/", ignoreCase = true)) {
                val slug = normalized.substringAfter("forms.gle/").substringBefore('?').substringBefore('#')
                if (slug.length < 6) continue
            }
            results.add(normalized)
        }
        return results.toList()
    }

    fun isGoogleFormLink(url: String): Boolean {
        val low = url.lowercase()
        return low.contains("forms.gle/") || low.contains("docs.google.com/forms/")
    }
}
