package com.par9uet.jm.retrofit.model

data class RemoteSettingResponse(
    val img_host: String?,
    val app_shunts: List<Shunt?>? = null,
) {
    data class Shunt(val key: String?, val title: String?)
}
