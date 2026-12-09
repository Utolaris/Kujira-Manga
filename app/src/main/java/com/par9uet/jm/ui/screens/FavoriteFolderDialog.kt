package com.par9uet.jm.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.par9uet.jm.ui.components.MotionTextButton as TextButton
import com.par9uet.jm.ui.glass.GlassModal
import com.par9uet.jm.ui.glass.GlassSurfaceStyle
import com.par9uet.jm.ui.models.LocalTabletLayoutEnabled

internal val FavoriteFolderRowHeight = 52.dp
internal const val FavoriteFolderVisibleRows = 5

@Composable
internal fun FavoriteFolderDialog(
    folders: Map<Int, String>,
    moving: Boolean,
    isLoading: Boolean,
    isSubmitting: Boolean,
    errorMessage: String?,
    onChoose: (Int) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    reader: Boolean = false,
) {
    GlassModal(
        visible = true,
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        surfaceId = if (reader) "reader-favorite-folder-glass-modal" else "detail-favorite-folder-glass-modal",
        reserveTopBarClearance = !reader,
        modifier = if (reader && !LocalTabletLayoutEnabled.current) Modifier.widthIn(max = 420.dp) else Modifier,
        style = if (reader) GlassSurfaceStyle.reader(cornerRadius = 24.dp) else GlassSurfaceStyle(cornerRadius = 24.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (moving) "移动到收藏夹" else "收藏到",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                )
                if (isLoading || isSubmitting) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = FavoriteFolderRowHeight * FavoriteFolderVisibleRows),
            ) {
                items(folders.entries.toList(), key = { it.key }) { (id, name) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = FavoriteFolderRowHeight)
                            .clickable(enabled = !isSubmitting, role = Role.Button) { onChoose(id) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Folder,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = name,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (errorMessage != null) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(modifier = Modifier.align(Alignment.End)) {
                TextButton(onClick = onDismiss, enabled = !isSubmitting) { Text("取消") }
                if (errorMessage != null) {
                    TextButton(onClick = onRetry, enabled = !isSubmitting) { Text("重试") }
                }
            }
        }
    }
}
