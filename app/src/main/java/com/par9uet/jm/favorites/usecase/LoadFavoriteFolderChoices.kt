package com.par9uet.jm.favorites.usecase

import com.par9uet.jm.core.concurrent.SharedReads
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.core.network.withAuthenticationRecovery
import com.par9uet.jm.favorites.data.FavoriteLocalMutation
import com.par9uet.jm.favorites.data.FavoriteRemoteQuery
import com.par9uet.jm.favorites.data.toFavoriteSyncError
import com.par9uet.jm.favorites.model.FavoriteLocalQuery
import com.par9uet.jm.favorites.model.FavoriteSession
import com.par9uet.jm.favorites.model.FavoriteSessionSnapshot

/** Reads folder names on demand without triggering a favorites sync. */
class LoadFavoriteFolderChoices(
    private val localQuery: FavoriteLocalQuery,
    private val remoteQuery: FavoriteRemoteQuery,
    private val session: FavoriteSession,
    private val localMutation: FavoriteLocalMutation,
) {
    private val choices = SharedReads<FavoriteSessionSnapshot, NetWorkResult<Map<Int, String>>>()

    suspend fun hasCachedFolders(snapshot: FavoriteSessionSnapshot): Boolean =
        session.isCurrent(snapshot) && cachedChoices(snapshot).isNotEmpty()

    suspend operator fun invoke(snapshot: FavoriteSessionSnapshot): NetWorkResult<Map<Int, String>> {
        val staleSession = NetWorkResult.Error("登录状态已变化，请重试")
        if (!session.isCurrent(snapshot)) return staleSession
        val cached = cachedChoices(snapshot)
        if (!session.isCurrent(snapshot)) return staleSession
        if (cached.isNotEmpty()) return NetWorkResult.Success(cached)

        // A fresh account may already have folders even before the user opens Favorites.
        // Share the whole bound operation, not a request inside the session lock.
        // Explicit refresh after a write always obtains a fresh snapshot.
        return choices.read(snapshot) { refresh(snapshot) }
    }

    /** Refreshes folder metadata only, independent of the favorites sync cooldown. */
    suspend fun refresh(snapshot: FavoriteSessionSnapshot): NetWorkResult<Map<Int, String>> {
        val staleSession = NetWorkResult.Error("登录状态已变化，请重试")
        if (!session.isCurrent(snapshot)) return staleSession
        return withAuthenticationRecovery(
            isCurrent = { session.isCurrent(snapshot) },
            recover = { session.recoverExpiredSession(snapshot) },
        ) {
            try {
                session.withBoundRemoteSession(snapshot) {
                    val folders = remoteQuery.getFavorites(folderId = 0, page = 1).folders
                    val choices = folders.filter { (id, name) -> id > 0 && name.isNotBlank() }
                    session.withCurrentSession(snapshot) {
                        localMutation.cacheFolders(snapshot.accountId, choices)
                        NetWorkResult.Success(choices)
                    } ?: staleSession
                } ?: staleSession
            } catch (error: Exception) {
                error.toFavoriteSyncError()
            }
        }
    }

    private suspend fun cachedChoices(snapshot: FavoriteSessionSnapshot): Map<Int, String> = buildMap {
        localQuery.getCachedFolders(snapshot.accountId).forEach { (key, name) ->
            val id = key.toIntOrNull()
            if (id != null && id > 0 && name.isNotBlank()) put(id, name)
        }
    }
}
