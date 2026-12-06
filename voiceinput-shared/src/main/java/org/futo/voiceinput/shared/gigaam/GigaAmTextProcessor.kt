package org.futo.voiceinput.shared.gigaam

import java.util.regex.Pattern

object GigaAmTextProcessor {
    private const val WORD_CHAR = "[\\p{L}\\p{N}_]"
    private const val LEFT_BOUNDARY = "(?<!$WORD_CHAR)"
    private const val RIGHT_BOUNDARY = "(?!$WORD_CHAR)"

    private val NEWLINE_COMMAND_PATTERN = Pattern.compile(
        "$LEFT_BOUNDARY(?:новая\\s+строка|абзац)$RIGHT_BOUNDARY(?:[ \\t]*[,.;:!?]+)?",
        Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    )

    fun processText(raw: String?, voiceCommandsEnabled: Boolean): String {
        if (raw.isNullOrEmpty()) return ""
        var result = trimHorizontalSpaces(raw)
        if (result.isEmpty()) return ""
        if (voiceCommandsEnabled) {
            result = NEWLINE_COMMAND_PATTERN.matcher(result).replaceAll("\n")
            result = normalizeSpacesPreservingNewlines(result)
        }
        return result
    }

    fun normalizeSpacesPreservingNewlines(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        val collapsed = text
            .replace(Regex("[ \\t]{2,}"), " ")
            .replace(Regex("[ \\t]*\\n[ \\t]*"), "\n")
        return trimHorizontalSpaces(collapsed)
    }

    fun trimHorizontalSpaces(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        var start = 0
        var end = text.length
        while (start < end && (text[start] == ' ' || text[start] == '\t')) {
            start++
        }
        while (end > start && (text[end - 1] == ' ' || text[end - 1] == '\t')) {
            end--
        }
        return text.substring(start, end)
    }
}
