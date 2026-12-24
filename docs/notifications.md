# 合集订阅与通知

## 订阅

仅当目录含有与当前漫画编号不同的章节时显示「订阅」，排除 SDK 补出的自身章节。未登录仍显示入口；未登录或本地模式不发远端请求。

`ComicTrackingViewModel` 首次加载时预留按钮高度，提交期间保持已确认状态并禁止重复点击。**POST 切换状态，GET 确认结果**。超时或复查失败只重试 GET，避免重复提交反向切换。

## 通知箱

首页铃铛显示未读提示。进入默认显示全部，点击分类标题筛选，刷新保留筛选。点击未读卡片展开并标为已读；已读卡片只切换展开状态。

- `NotificationUnreadCoordinator` 冷启动仅查一次数量，等待首页首批内容或降级、启动任务和在途收藏同步结束。失败静默，回前台不重查。单封成功后递减，全部已读后清零。
- `NotificationRepository` 执行全部已读时先遍历全部分类和页，检查重复页后再逐封提交，避免写入改变分页。部分失败可刷新或重试。
- `AccountRequestScope` 绑定账号与会话代次。切号或登出清空旧提示、取消请求、丢弃迟到结果；仅通知页可见时重取列表。

## 请求与解析

`EmbeddedNotificationApi` 通过 `AuthenticatedEmbeddedClient` 复用 SDK 会话、域名与 DoH。

| 请求 | 参数与结果 |
| --- | --- |
| GET `notifications/unreadCount` | `comic_follow`、`site_notice` 分类计数 |
| GET `notifications` | `type=all/comic_follow/site_notice`、`page`；返回 `list`、`total`，每页 20 条 |
| POST `notifications` | `id`、`read=1`，幂等 |
| GET / POST `album_sertracking` | 合集 `id`，GET 用 query，POST 用 multipart |

先校验 HTTP 与业务码，401 交给会话恢复。GET 保留原始 JSON 类型，订阅状态与 `read` 兼容布尔、0/1 和对应字符串。密文用本次请求的时间戳依次尝试主盐、备用盐，结果须为合法 JSON。POST 成功回执允许明文、空字符串或 null。

公告复用[食堂](dinner.md)的原生图文解析与站内跳转，不套用推广过滤。追踪正文为 `comicId`、`comicTitle`、`updateDate` 数组；缺标题按更新部数补齐。时间优先 `date`，其次 `time`，均缺失显示「时间未提供」。
