package com.par9uet.jm.retrofit.protocol

import com.par9uet.jm.core.network.OfficialApiSignature

/** 公开端点在进程内固定时间戳，拦截器与响应转换器必须使用同一组密钥。 */
internal object PublicApiSignature {
    val timestamp = (System.currentTimeMillis() / 1000).toString()
    val tokenParam = OfficialApiSignature.tokenParam(timestamp)
    val responseKeys = OfficialApiSignature.responseKeys(timestamp)
    val token = responseKeys.first()
}
