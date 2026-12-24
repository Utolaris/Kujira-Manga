package com.par9uet.jm.core.model

/**
 * Server runtime config payload. The endpoint name (/setting) and the Gson/storage key
 * `remoteSetting` are kept for compatibility; in app code treat this as remote config,
 * not a user setting.
 */
data class RemoteSetting(
    val imgHost: String = "",
    val sourceId: Int = 1,
    val sources: List<ImageSource> = emptyList(),
    val updatedAt: Long? = null,
    val apiEndpoint: String? = null,
)

data class ImageSource(val id: Int, val title: String)

val defaultImageSources = (1..4).map { ImageSource(it, "图源 $it") }
