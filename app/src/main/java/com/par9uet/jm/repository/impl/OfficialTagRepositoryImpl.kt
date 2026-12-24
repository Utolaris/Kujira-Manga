package com.par9uet.jm.repository.impl

import com.par9uet.jm.network.AuthenticatedEmbeddedClient
import com.par9uet.jm.repository.OfficialTagForm
import com.par9uet.jm.repository.OfficialTagRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class OfficialTagRepositoryImpl(
    private val client: AuthenticatedEmbeddedClient,
) : OfficialTagRepository {
    override suspend fun read(): OfficialTagForm = withContext(Dispatchers.IO) {
        val status = requireNotNull(client.withClient { it.getTagsBlock() })
        // saved_tags includes previous selections that are no longer in tag_list.
        val saved = status.savedTags().toSet()
        OfficialTagForm(
            options = (status.tagList().map { it.tag() } + saved).distinct(),
            saved = saved,
            level = status.level(),
            editable = status.canEdit(),
            lockReason = status.lockReason().orEmpty(),
            lastConfirmed = status.lastConfirmAt().orEmpty().ifBlank { status.updatedAtDisplay().orEmpty() },
            nextEditable = status.nextEditableAt().orEmpty(),
            nextPreview = status.confirmNextPreview().orEmpty(),
        )
    }

    override suspend fun replace(tags: Set<String>) = withContext(Dispatchers.IO) {
        requireNotNull(client.withClient { it.setBlockedTags(tags.toList()) })
    }
}
