package com.par9uet.jm.ui.components

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.unit.em
import coil.compose.AsyncImage
import com.par9uet.jm.coil.CoverImageHostResolver
import com.par9uet.jm.contentfilter.parseCommentBody
import com.par9uet.jm.image.isCancellation
import com.par9uet.jm.ui.models.LocalRemoteImageHost
import org.jsoup.Jsoup
import org.koin.compose.getKoin

internal class CommentBodyTextModel(content: String) {
    private val body = parseCommentBody(content)
    private val styled = runCatching { AnnotatedString.fromHtml(body.html) }
        .getOrElse { AnnotatedString(Jsoup.parseBodyFragment(body.html).body().wholeText()) }
    private val markerPattern = body.emojis.keys.takeIf { it.isNotEmpty() }
        ?.let { markers -> Regex(markers.joinToString("|", transform = Regex::escape)) }

    private val emojiMarkers = markerPattern?.findAll(styled.text)?.toList().orEmpty()
    val emojis = body.emojis.values.associateBy { it.path }

    val copyText: String
        get() = markerPattern?.replace(styled.text) { body.emojis.getValue(it.value).label } ?: styled.text

    fun text(prefix: AnnotatedString, trim: Boolean = false): AnnotatedString = buildAnnotatedString {
        append(prefix)
        val start = if (trim) styled.length - styled.text.trimStart().length else 0
        val end = if (trim) styled.text.trimEnd().length.coerceAtLeast(start) else styled.length
        var offset = start
        for (marker in emojiMarkers) {
            append(styled, offset, marker.range.first)
            val emoji = body.emojis.getValue(marker.value)
            appendInlineContent(emoji.path, emoji.label)
            offset = marker.range.last + 1
        }
        append(styled, offset, end)
    }
}

@Composable
internal fun rememberCommentBody(content: String): CommentBodyTextModel =
    remember(content) { CommentBodyTextModel(content) }

@Composable
internal fun CommentBodyText(
    body: CommentBodyTextModel,
    style: TextStyle,
    modifier: Modifier = Modifier,
    prefix: AnnotatedString = AnnotatedString(""),
    trim: Boolean = false,
) {
    val text = remember(body, prefix, trim) { body.text(prefix, trim) }
    if (body.emojis.isEmpty()) {
        Text(text = text, style = style, modifier = modifier)
        return
    }
    val remoteHost = LocalRemoteImageHost.current
    val env = LocalCoverPipelineEnvironment.current
    val resolver = env?.resolver ?: getKoin().get<CoverImageHostResolver>()
    val generation = if (env != null) env.networkGeneration else resolver.networkGeneration.collectAsState().value
    val candidates = remember(body, resolver, remoteHost, generation) {
        body.emojis.keys.associateWith { path -> resolver.commentEmojiUrls(path, remoteHost) }
    }
    val loader = currentCoverImageLoader()
    var unavailable by remember(candidates, generation, loader) { mutableStateOf(emptySet<String>()) }
    val inline = remember(candidates, generation, loader, unavailable) {
        buildMap {
            for ((path, urls) in candidates) {
                if (urls.isEmpty() || path in unavailable) continue
                put(path, InlineTextContent(Placeholder(1.25.em, 1.25.em, PlaceholderVerticalAlign.TextCenter)) {
                    var candidateIndex by remember(urls, generation, loader) { mutableIntStateOf(0) }
                    val url = urls.getOrNull(candidateIndex)
                    AsyncImage(
                        model = url,
                        imageLoader = loader,
                        contentDescription = null, // appendInlineContent provides the accessibility label.
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                        onError = { state ->
                            if (url != null && urls.getOrNull(candidateIndex) == url &&
                                !state.result.throwable.isCancellation()
                            ) {
                                val nextIndex = candidateIndex + 1
                                candidateIndex = nextIndex
                                if (nextIndex == urls.size) unavailable = unavailable + path
                            }
                        },
                    )
                })
            }
        }
    }
    Text(text = text, inlineContent = inline, style = style, modifier = modifier)
}
