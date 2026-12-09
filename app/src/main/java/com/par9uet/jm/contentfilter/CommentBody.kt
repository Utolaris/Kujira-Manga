package com.par9uet.jm.contentfilter

import com.par9uet.jm.core.network.isJmCommentEmojiPath
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.TextNode

internal data class CommentEmoji(val path: String, val label: String)
internal data class CommentBody(
    val html: String,
    val emojis: Map<String, CommentEmoji>,
    val hasContent: Boolean,
)

internal fun parseCommentBody(html: String): CommentBody {
    val document = Jsoup.parseBodyFragment(html)
    document.outputSettings().prettyPrint(false)
    val body = document.body()
    val hasText = body.text().any { !it.isWhitespace() && !Character.isSpaceChar(it) }
    val images = body.select("img")
    if (images.isEmpty()) return CommentBody(html, emptyMap(), hasText)

    // Pick a marker absent even from entity-decoded input so user text can't become an image.
    val plainText = body.wholeText()
    var prefix = "\uE000"
    while (prefix in plainText) prefix += "\uE000"
    val emojis = linkedMapOf<String, CommentEmoji>()
    for (image in images) {
        val path = commentEmojiPath(image.attr("src"))
        if (path == null) {
            image.remove()
            continue
        }
        val marker = "${prefix}${emojis.size}\uE001"
        val name = image.attr("alt").trim().take(40).ifBlank { "表情" }
        emojis[marker] = CommentEmoji(path, "[$name]")
        image.replaceWith(TextNode(marker))
    }
    return CommentBody(body.html(), emojis, hasText || emojis.isNotEmpty())
}

private fun commentEmojiPath(src: String): String? {
    val path = if (isJmCommentEmojiPath(src)) {
        src
    } else {
        val url = src.toHttpUrlOrNull()?.takeIf {
            it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty()
        } ?: return null
        url.encodedPath
    }
    // Only the filename is read from HTML. Image requests always use app-controlled JM hosts.
    return path.takeIf(::isJmCommentEmojiPath)
}
