package com.par9uet.jm.repository

internal data class OfficialTagForm(
    val options: List<String>,
    val saved: Set<String>,
    val level: Int,
    val editable: Boolean,
    val lockReason: String = "",
    val lastConfirmed: String = "",
    val nextEditable: String = "",
    val nextPreview: String = "",
)

internal interface OfficialTagRepository {
    suspend fun read(): OfficialTagForm
    suspend fun replace(tags: Set<String>)
}
