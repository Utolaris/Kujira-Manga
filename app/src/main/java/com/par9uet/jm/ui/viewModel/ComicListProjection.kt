package com.par9uet.jm.ui.viewModel

import com.par9uet.jm.contentfilter.filterBlockedTags
import com.par9uet.jm.data.models.Comic

/** Filter before choosing a unique grid key: duplicate records can carry different tags. */
internal fun visibleGridComics(content: List<Comic>, blockedTags: List<String>): List<Comic> =
    content.filterBlockedTags(blockedTags).distinctBy { it.id }
