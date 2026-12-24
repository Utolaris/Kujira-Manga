package com.par9uet.jm.repository.impl

import com.par9uet.jm.core.BaseRepository
import com.par9uet.jm.core.model.ImageSource
import com.par9uet.jm.image.normalizeJmImageHost
import com.par9uet.jm.core.model.RemoteSetting
import com.par9uet.jm.repository.RemoteSettingRepository
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.core.network.map
import com.par9uet.jm.retrofit.service.RemoteSettingService

class RemoteSettingRepositoryImpl(
    private val service: RemoteSettingService,
    private val language: () -> String,
) : BaseRepository(), RemoteSettingRepository {
    override suspend fun getRemoteSetting(sourceId: Int): NetWorkResult<RemoteSetting> {
        return safeApiCall {
            service.getRemoteSetting(sourceId, language(), System.currentTimeMillis() / 1000)
        }.map { response ->
            val sources = response.app_shunts.orEmpty().mapNotNull { item ->
                val id = item?.key?.toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
                ImageSource(id, item.title?.trim().orEmpty().ifBlank { "图源 $id" })
            }.distinctBy { it.id }
            val host = response.img_host?.trim()?.trimEnd('/').orEmpty()
            RemoteSetting(host.takeIf { normalizeJmImageHost(it) != null }.orEmpty(), sourceId, sources)
        }
    }
}
