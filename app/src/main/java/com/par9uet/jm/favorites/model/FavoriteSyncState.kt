package com.par9uet.jm.favorites.model

const val FAVORITE_SCOPE_ALL = 0

data class FavoriteSyncProgress(
    val completed: Int = 0,
    val total: Int = 0,
    val phase: String = "",
)

data class FavoriteSyncReport(
    val added: Int,
    val removed: Int,
    val changed: Int,
    val unchanged: Int,
    val metadataFetched: Int,
)
