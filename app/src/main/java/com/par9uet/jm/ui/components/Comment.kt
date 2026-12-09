package com.par9uet.jm.ui.components

import android.content.ClipData
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.par9uet.jm.data.models.Comment
import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.ui.models.LocalRemoteImageHost
import kotlinx.coroutines.launch
import org.koin.compose.getKoin

@Composable
internal fun rememberCommentCopyAction(body: CommentBodyTextModel): () -> Unit {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val toastManager: ToastManager = getKoin().get()
    return {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("评论内容", body.copyText)))
            toastManager.showAsync("已复制评论内容")
        }
    }
}

@Composable
fun Comment(
    comment: Comment,
    showSource: Boolean = false,
    onClick: (() -> Unit)? = null,
    action: (@Composable () -> Unit)? = null
) {
    Comment(comment, rememberCommentBody(comment.content), showSource, onClick, action)
}

@Composable
internal fun Comment(
    comment: Comment,
    body: CommentBodyTextModel,
    showSource: Boolean = false,
    onClick: (() -> Unit)? = null,
    action: (@Composable () -> Unit)? = null,
) {
    val remoteImageHost = LocalRemoteImageHost.current
    val avatarModel = if (comment.avatar.startsWith("http://", ignoreCase = true) ||
        comment.avatar.startsWith("https://", ignoreCase = true)
    ) {
        comment.avatar
    } else {
        "${remoteImageHost}/media/users/${comment.avatar}"
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AsyncImage(
                model = avatarModel,
                contentDescription = "${comment.nickname}的头像",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
            )
            Column(
                modifier = Modifier.weight(1f),
            ) {
                if (showSource) {
                    val sourceText = comment.sourceText()
                    if (sourceText.isNotBlank()) {
                        Text(
                            text = sourceText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                }
                Text(
                    text = comment.nickname,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = comment.time,
                    style = MaterialTheme.typography.labelSmall
                )
                Spacer(modifier = Modifier.height(6.dp))
                CommentBodyText(body, MaterialTheme.typography.bodyMedium)
                action?.let {
                    Spacer(modifier = Modifier.height(6.dp))
                    it.invoke()
                }
            }
        }
    }
}

private fun Comment.sourceText(): String {
    val comicText = when {
        sourceComicName.isNotBlank() -> sourceComicName
        comicId > 0 -> "漫画 #$comicId"
        else -> ""
    }
    val chapterText = sourceChapterId
        .takeIf { it.isNotBlank() && it != "0" }
        ?.let { "章节/位置 #$it" }
        .orEmpty()
    return listOf(comicText, chapterText)
        .filter { it.isNotBlank() }
        .joinToString(" · ")
}
