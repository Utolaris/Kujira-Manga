package com.par9uet.jm.core.network

private val jmCommentEmojiPath = Regex("/media/emoji/[0-9]{4}\\.png")

internal fun isJmCommentEmojiPath(path: String): Boolean = jmCommentEmojiPath.matches(path)
