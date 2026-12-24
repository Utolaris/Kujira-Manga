package com.par9uet.jm.session

/**
 * 认证会话就绪状态。只描述“已登录身份对应的会话是否已就绪 / 正在后台恢复”，
 * 供需要认证的请求（评论、收藏、收藏夹、历史、签到等）等待真实恢复结果；
 * Home / 搜索等公开接口不感知该状态，也不会被它阻塞。
 */
enum class SessionReadiness {
    /** 尚未确定（一般不会对外暴露给请求层）。 */
    Unknown,

    /** 存在缓存身份，后台会话恢复/验证正在进行中。 */
    Restoring,

    /** 会话已就绪（登录成功、验证通过，或临时失败但保留缓存会话）。 */
    Authenticated,

    /** 无登录身份或已明确登出。 */
    Unauthenticated,
}

data class UserSessionSnapshot(
    val accountId: Int,
    val generation: Long,
)
