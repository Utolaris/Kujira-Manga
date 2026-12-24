package com.par9uet.jm.session

/** Process-only dismissals: recreated on cold start, never persisted with user settings. */
class ClipboardDetectionSession {
    private val dismissedIds = mutableSetOf<Int>()

    internal fun candidateId(text: String): Int? {
        val digits = text.filter { it.isDigit() }
        if (digits.length !in 3..12) return null
        return digits.toIntOrNull()?.takeIf(::shouldPrompt)
    }

    @Synchronized
    fun shouldPrompt(comicId: Int): Boolean = comicId > 0 && comicId !in dismissedIds

    @Synchronized
    fun dismiss(comicId: Int) {
        if (comicId > 0) dismissedIds.add(comicId)
    }
}
