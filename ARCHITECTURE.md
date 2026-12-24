# 四层架构

按职责放代码：入口收事件，协调器决定顺序，业务操作组合能力，底层实现单项操作。项目只有一个 Gradle 应用模块，领域直接放在 [com.par9uet.jm](app/src/main/java/com/par9uet/jm) 下，不建 `feature/` 或恢复 `store/`。

## 代码放在哪里

| 归属 | 职责 | 典型位置 |
| --- | --- | --- |
| L1 入口 | 接收事件、显示状态、转交 L2 | `JmApplication`、`MainActivity`、`App`、页面、组件、导航、三个 Worker |
| L2 协调器 | 控制顺序、分支、取消与状态 | `ui/viewModel`、`ui/pagingSource`、`*/coordinator`、`startup`、`favorites/sync`、`favorites/presentation`、会话和更新协调器 |
| L3 业务操作 | 组合底层能力，交付一次完整结果 | `*/molecule`、`favorites/usecase`、`repository/impl`、食堂和通知仓库、日志导出、缓存清理与迁移、备份恢复、PDF 组装 |
| L4 原子能力 | 实现单项存储、传输、解析或平台操作 | `*/atom`、`database`、`storage` 实现、`network`、`retrofit` 服务、`data/comic`、`coil`、`favorites/data`、WorkManager 调度器 |
| Shared 共享契约 | 数据、端口与纯协议规则 | 各领域 model、仓库接口、`ReaderPagePipeline`、偏好与读写结果、公开签名快照 |
| DI 组合根 | 绑定实现与跨域适配器，不作业务决策 | `di` |

按功能找入口、状态写入方和未决事项，见[模块职责](docs/architecture-work.md)。界面、通知、食堂、调试与发布见[专题索引](docs/README.md)。

## 如何检查

```bash
./run-unit-tests.sh
uv run --no-project python scripts/check-coupling.py --strict-cycles --boundaries
uv run --no-project python scripts/check-coupling.py --layers update
uv run --no-project python scripts/check-coupling.py --dot ui/interaction | dot -Tsvg > /tmp/interaction.svg
```

首条执行架构检查、JVM 测试和 Android 测试源码编译。第二条可独立运行。`--layers` 不带模块名时汇总归属；`--dot` 的箭头由使用方指向依赖方，边上数字为引用次数。

[检查脚本](scripts/check-coupling.py) 用 `LAYER_PATHS` 登记归属。单一职责目录只覆盖直属文件，混合包按文件登记，具体文件优先。新增目录、未归类源码、失效路径、包名不符或模块环须在提交前处理。模块按一级包和 `SINGLE` 指定的二级包统计，根包合为一个模块，忽略生成的 R 和 BuildConfig。

`ALLOWED_LAYERS` 约束方向，`RULES` 收紧领域边界，`LAYER_EXCEPTIONS` 限定具体符号。检查覆盖导入（含别名和通配符）、全限定引用、字符串插值和混合包中的同包简单名。词法扫描不解析重载、局部遮蔽、反射和 Koin 运行时绑定；装配另用 JVM 测试。

## 依赖边界

新流程沿 L1 → L2 → L3 → L4 组织。共享契约不承载流程。L2～L4 和共享契约不通过 Koin 查找依赖。小功能按职责放置，不为凑层数加转发类。

- **界面**：页面从 ViewModel 或 `App` 获得依赖，不直接访问数据库、网络、仓库实现、偏好或文件。组件不依赖页面或 ViewModel。`ui/models` 保存数据与环境值，`interaction` 处理手势与返回，导航与主题可依赖交互，玻璃层可依赖三者。协调器不回引界面。
- **模型与协议**：核心模型不依赖 Android、数据库、DI 或 HTTP 框架。仓库接口返回领域模型，响应映射归实现。远程分页只经仓库读数据，不依赖 Compose、ViewModel 或服务实现。
- **网络**：`network` 不回引仓库、会话、数据源或 Retrofit。`RemoteSettingFetch` 与 `AuthenticatedRequestGate` 由 DI 接到设置仓库与会话门。Retrofit 仅复用允许的网络工厂、日志和 API 队列。Coil 通过窄端口获得配置，不依赖 Compose、Koin 或具体设置管理器。
- **后台任务**：Worker 只解析输入、调用协调器、转换进度通知和结果。下载使用唯一串行队列；迁移仅由 `WorkManagerCacheMigrationScheduler` 构造与解析 WorkInfo，认领未结束或记录已入队的任务。退出本地模式传入确认时的账号，执行与返回时复核。调度器只引用对应 Worker 类型和输入键。

### 保留的直接依赖

- 下载、更新与备份由 L2 直接读取进度、DAO 或校验端口决定终态。`ReaderImagePipeline` 直接持有缓存与解码适配器，统一处理命中和取消。
- 清理与迁移通过 DI 回调和 `CacheMigrationDownloadGate` 交接，不直接依赖 Coil、阅读或下载协调器。PDF 导出不依赖 `download/molecule`。
- 组件和主题可用默认参数取得封面环境、Toast 与外观偏好。触感、通知、日志、格式化和展示协议按符号放行；共享签名协议可调用 `utils.md5`。

## 安全与状态契约

变更以下行为时同步更新测试与本文。

### 账号、应用锁与备份

- `UserManager` 只返回已提交的账号与会话代次。页面展示 `UserProfile`；历史列表、多选和签到绑定当前会话。冷启动校验会话后检查签到，为封面和滚动最多让行 3 秒，当天已确认则跳过。每次手动登录成功后重新查询签到状态，未签到才提交。回前台和自动续登不触发。切号或登出清空旧状态、取消在途请求，拒绝过期结果和提交。
- 仅 HTTP 401 或明确业务码 401 触发会话恢复。失败保留身份和 Cookie，返回 `Network + TemporaryFailure`，按 30、60、120、240 秒退避，封顶 5 分钟。独立登录客户端只继承可信域的 `__cflb`，不继承 AVS，不启用 SDK 重试。
- 仅登录流程可写加密的 `auth_session_v2`。响应合并和候选客户端剥离 `Set-Cookie: AVS`。JWT 只发往当前可信 HTTPS API 域；外部请求不带 AVS 或 JWT。登出先确认独立于 Keystore 的撤销标记落盘，再清内存与旧记录。
- `LocalSettingManager`、`DohManager` 写入成功后才发布新状态。`SecureStorage` 使用 `Editor.commit()` 并检查返回值。凭据由 Android Keystore 和 AES-GCM 保护。
- 应用锁优先于引导。首次引导先配置凭据，完成标记和启用状态一次写入，无凭据不启用。恢复备份不得重开已完成的引导。设置与引导页只读取凭据是否存在、长度和模式。
- `ON_PAUSE` 和 `ON_STOP` 重置解锁进度并同步保护最近任务快照。锁屏或安全设置不可读时设置 `FLAG_SECURE`，解锁后清除。
- 备份写 v4、读 v1–v4。受保护备份使用 PBKDF2 与 AES-GCM，不写无盐凭据摘要。`BackupSectionResult` 区分成功、缺失和损坏，不能把损坏当空集合。
- 登录日志严格解析 JSON，递归脱敏敏感字段和加密 `data`。系统云备份和设备迁移排除 Room、导出日志、加密偏好与未授权下载目录 URI。

### 网络与重试

| 队列 | 预算与优先级 |
| --- | --- |
| `apiTraffic` | SDK、登录、章节兜底与公开 Retrofit 共用单路。响应读完或关闭后间隔 200ms。交互与当前章节优先，其次是可见内容、评论翻页和后台维护 |
| `imageTraffic` | 阅读、封面与下载合计两路，后台最多一路。当前阅读页优先于可见封面 |

- 两队列独立持久化冷却。API 403 和两类 429 默认暂停 60 秒，优先 `Retry-After`，单次与重启恢复均封顶 15 分钟。图片 403 默认仅影响当前资源；图片 403、两类 503 有有效等待时间才暂停队列。冷却时可读缓存，联网提示剩余秒数。
- HTTP 500 降为单路，间隔依次为 500、1000、2000ms。冷却后至少从 1000ms 恢复，连续成功 3 次回升一档，重定向和 304 不打断计数。普通 GET/HEAD 遇传输错误、421 或 502–504 最多在原线路重试一次；写请求不自动重放。
- 候选客户端共享进程级 `clientExecutor`，关闭客户端不关闭执行器。构造期异步 `JmComicException` 在执行边界处理。
- `FixedApiRoute` 统一使用设置中的 API 线路，并发送设备真实 WebView UA（预热失败回退统一 Chrome UA，移除 `X-Requested-With`）。首页、登录、收藏、评论和章节等共用同一域名，只有手动切线才改变目标。只放行占位域名与已选端点，阻止 SDK 自动发现、探测、重复 `/setting` 与 HTTP 重定向；认证头仅发往所选 HTTPS 域。API 线路池与图片域名候选取上游 `JmConstants.DEFAULT_API_DOMAINS` / `DEFAULT_IMAGE_DOMAINS`。
- 除 DoH 引导外，自有客户端使用 `DohManager` DNS，无 Cookie 基座由 `createSharedCookielessDohClient` 创建。`ensureResolver()` 在同一把锁下先发布 key 再建客户端；初始化复用已有解析器，避免中断连接。
- SDK（上游 v2.0.0）自行生成每次调用的签名和时间戳，保留原始表单并直接解码响应。公开 Retrofit 无 Cookie，签名与响应解码共用时间戳，签名密钥与响应密钥分离。搜索年月、`comic_read`、每日签到使用上游原生方法；SDK 隐式续登通过 `requireSessionRecoveryBinding` 关闭，会话恢复只由 `UserManager` 调度。

### 阅读、缓存与下载

- `ReaderPagePipeline` 由 DI 绑定到 `ReaderImagePipeline`，经 `ReaderSourceLoader` 访问位图和磁盘缓存。源文件与解码文件共用清理锁序和代次，`ReaderConcurrencyPolicy` 统一分配槽位。
- `SharedReads` 合并会话、语言、参数相同的在途查询，最后一位订阅者离开时取消。详情缓存 30 秒，收藏状态取本地快照；评论 1 分钟内复用，发言成功刷新。
- 漫画图源与 API 线路独立。设置 → 阅读直接列出图源，与阅读器共用官方 `/setting` 的 `app_shunts`，默认 1 号。按 `app_img_shunt` 取得 `img_host`，与选择和当前 API 线路一起保存，每 6 小时或切线时刷新同一图源。阅读、下载和封面固定使用该图源，不测速切换或跨源重试。
- 章节页表按会话与语言缓存 3 分钟，收藏或评论不使其失效。直接使用 `/comic_read` 单次读取，总预算 25 秒，不再先请求旧 SDK 接口再回退。取消传递到底层 HTTP，即使刚收到响应头也须关闭响应并释放槽位。
- 总额度为 512MB、1/2/4/8GB 或 `UNLIMITED_MB = -1`。无限时组件仍按 `MAX_TOTAL_MB` 设技术上限，`overBudget` 恒为 false。普通、阅读、下载份额分别为 7/30、14/30、30%；下载豁免时前两项为 7/21、14/21。`*DiskCacheMb/Bytes` 接总额度，`componentMbToBytes` 接已分配额度。
- 手动与冷启动清理共用 `CacheCleanupOperations` 互斥锁。封面走 Coil 日志协议，阅读走 `clearDiskCache` 代次协议，不直删活跃目录。SAF 下载计入 DOWNLOAD 和 ALL，失去授权须报错。当前清除下载不删除自选 SAF 目录文件，禁止写入 `.nomedia`。
- 暂停或删除先等章节协程与重试写入停止。完成提示只统计本轮成功或最终失败项。同组读取快照、写索引、提交数据库共用进程级组锁；普通文件配置用临时文件和 `ATOMIC_MOVE`。

### 列表与收藏

- 首页 `/promote` 排除 1001、1002，首屏只加载选中栏目。无缓存失败按 2、5、15、30、60 秒退避。有内容时距上次刷新 5 分钟后返回刷新；失败或空响应保留内容，1 分钟后返回可重试。CN/TW 同步供给 SDK 与首页，切换时等在途详情和章节请求结束后清 SDK 缓存。
- 官方标签屏蔽入口已隐藏，本地排除模板照常可用。仅进入官方标签屏蔽子页时按账号读取 `tag_block`，不在冷启动同步。编辑受官方权限和冷却限制，确认后提交完整列表并回读 `saved_tags` 核对；结果不明时只重查，不重发写请求。
- 搜索、评论与周推荐共用 `RemotePaging.kt`，按原始页判断结束。`total` 和非空 `redirect_aid` 严格解析，取消异常原样抛出。`parseSearchSyntax` 统一生成编辑文本与排除项，排除标签只向服务端传 `-tag`，日志省略关键词与标签值。
- 收藏、评论历史与周推荐在 `flatMapLatest` 内缓存分页，外层用 `stateIn` 保留当前代次。评论在 `cachedIn` 后按关键词过滤，主评论命中隐藏整串，空正文且无可见回复则隐藏。表情只允许 JM 表情路径，跟随所选图源并保留透明度。
- 远端历史仅请求 `getWatchHistory(1)`，最多 20 条。展示合并为合集，删除提交原始章节 ID。封面按 `jm-cover-{id}` 缓存，先校验图片头并按键清除遗留空缓存；调度见[交互动效](docs/ui-motion.md)。
- 收藏分页和草稿计数共用 `FavoritesQuery` 与同一 SQL 构造器，应用筛选后才更换分页。进入收藏页触发自动同步，`FavoriteSyncController` 按账号执行 60 秒成功冷却。
- 退出本地模式依次确认登录、推送意图、全量同步，全部成功才关闭模式。期间 `LocalFavoriteOperationGate` 拒绝编辑，`LocalModeUnavailableException` 不作为鉴权失败。
- 详情和阅读器共用长按选夹。「默认」表示全部收藏，不反转已收藏状态。自建夹按账号读取，缺名称时查远端首页；`/favorite_folder` 单次写入成功后更新成员。新建后立即刷新首页夹名，不受同步冷却限制，旧同步不得覆盖新记录。

## 构建

Gradle 守护进程使用 Eclipse Temurin 21，Java/Kotlin 字节码均为 21。不要把本机 JDK 路径写入仓库。构建与发布见[开发约定](AGENTS.md)。
