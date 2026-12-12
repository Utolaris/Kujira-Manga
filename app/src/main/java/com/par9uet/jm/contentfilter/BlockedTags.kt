package com.par9uet.jm.contentfilter

import com.par9uet.jm.data.models.BlockedTagTemplate
import com.par9uet.jm.data.models.Comic

fun normalizeBlockedTag(value: String): String {
    return value.trim()
}

fun normalizeBlockedTagList(tags: List<String>): List<String> {
    return tags.map(::normalizeBlockedTag)
        .filter { it.isNotBlank() }
        .distinctBy { it.lowercase() }
}

fun normalizeBlockedTagTemplates(templates: List<BlockedTagTemplate>): List<BlockedTagTemplate> {
    return templates.mapIndexedNotNull { index, template ->
        val tags = normalizeBlockedTagList(template.tagList)
        if (tags.isEmpty()) return@mapIndexedNotNull null
        val name = template.name.trim().ifBlank { "排除模板 ${index + 1}" }
        BlockedTagTemplate(name = name, tagList = tags)
    }
}

fun flattenBlockedTagTemplates(templates: List<BlockedTagTemplate>): List<String> {
    return normalizeBlockedTagList(
        normalizeBlockedTagTemplates(templates).flatMap { it.tagList }
    )
}

/** One normalized lookup per list. Match complete terms across tags, roles and works. */
fun List<Comic>.filterBlockedTags(blockedTags: List<String>): List<Comic> {
    if (blockedTags.isEmpty()) return this
    val blocked = normalizeBlockedTagList(blockedTags).mapTo(hashSetOf()) { it.lowercase() }
    if (blocked.isEmpty()) return this
    fun List<String>.hasBlockedTerm(): Boolean = any { normalizeBlockedTag(it).lowercase() in blocked }
    return filterNot { comic ->
        comic.tagList.hasBlockedTerm() || comic.roleList.hasBlockedTerm() || comic.workList.hasBlockedTerm()
    }
}
