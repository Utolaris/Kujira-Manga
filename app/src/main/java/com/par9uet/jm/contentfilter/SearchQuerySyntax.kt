package com.par9uet.jm.contentfilter

data class SearchQuerySyntax(
    val editableContent: String,
    val excludes: List<String>,
)

private const val EXCLUDED_TAG_SEPARATOR = "\u001F"

fun parseSearchSyntax(value: String): SearchQuerySyntax {
    val visible = mutableListOf<String>()
    val excluded = mutableListOf<String>()
    val token = StringBuilder()
    var prefix: Char? = null

    fun flush() {
        if (token.isNotEmpty()) {
            val term = token.toString()
            when (prefix) {
                '-' -> excluded += term
                '+' -> visible += "+$term"
                else -> visible += term
            }
            token.clear()
        }
        prefix = null
    }

    for (char in value) {
        when {
            char.isWhitespace() -> flush()
            char == '+' || char == '-' -> {
                flush()
                prefix = char
            }
            else -> token.append(char)
        }
    }
    flush()
    return SearchQuerySyntax(visible.joinToString(" "), normalizeBlockedTagList(excluded))
}

fun normalizeSearchExcludedTags(tags: List<String>): List<String> {
    return normalizeBlockedTagList(tags.map(::normalizeSearchTagOperand))
}

fun serializeExcludedTags(tags: List<String>): String {
    return normalizeSearchExcludedTags(tags).joinToString(EXCLUDED_TAG_SEPARATOR)
}

fun deserializeExcludedTags(value: String?): List<String> {
    if (value.isNullOrBlank()) return emptyList()
    return normalizeSearchExcludedTags(value.split(EXCLUDED_TAG_SEPARATOR))
}

private fun normalizeSearchTagOperand(value: String): String {
    return value.trim()
        .trimStart('+', '-')
        .trim()
}
