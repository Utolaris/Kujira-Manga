# 四层架构约束

项目增量采用 L1～L4 四层架构。目标是让功能入口、流程决策和底层实现容易定位，
而不是为了分层机械增加文件数量。尚未迁移的代码应明确列为例外，不能只改目录名称。

> 本文描述**当前代码的真实状态**，与代码不符视为文档缺陷，应直接修正。
> 自动化门禁：
> - `./run-unit-tests.sh` 与 Gradle Test 任务均执行 `:app:checkArchitecture`。
> - 无 Android 环境时运行 `python3 scripts/check-coupling.py --strict-cycles --boundaries`。
> - [维护记录与任务池](docs/architecture-work.md) 包含状态所有权和迁移决策。

## 层级

| 层 | 职责 | 主要落点 |
| --- | --- | --- |
| L1 Entry | 只接收事件并交给 L2，不做业务判断 | `ui/screens`、`ui/navigation`、`ui/components`、`ui/interaction`、`MainActivity`、`App`（UI 组合根）、`worker/DownloadComicWorker`、`worker/CacheMigrationWorker` |
| L2 Coordinator | 流程顺序、分支决策与跨边界协调 | `ui/viewModel`、`reader/coordinator`、`download/coordinator`、`cache/migration` 协调器、`favorites/sync`、`favorites/presentation`、`session`、`startup`、`notification/NotificationUnreadCoordinator` |
| L3 Molecule | 组合多个原子能力完成完整业务动作 | `reader/molecule`、`download/molecule`、`cache/CacheCleanupOperations`、`cache/migration` 操作端口、`favorites/usecase`、`backup/BackupRestoreOperations`、`download/export/DownloadExportOperations`、`repository/impl`、`dinner/DinnerRepository`、`notification/NotificationRepository` |
| L4 Atom | 单一底层契约与设施 | `database`、`storage`、`retrofit`、`data`、`network`、`image`、`coil`、`cache/CacheFiles`、`cache/CacheBudget`、`reader/atom`、`download/atom`、`download/export/PdfExport`、`favorites/data`、`update`、`contentfilter`、`launcher`、`utils` |
| Shared Contract | 共享数据、端口和纯协议规则 | `core/model`、`core/network` 契约、`data/models`、`dinner/model`、`notification/model`、`favorites/model`、`reader/ReaderImageModels`、`download/model` |

新增流程按 `L1 → L2 → L3 → L4` 分配职责，组合能力放在 L3，决定顺序放在 L2。表中是职责划分，现有跨层调用见下方例外，机器检查的范围以分层规则和包级依赖图为准。`di` 是组合根，可引用所有层但不得承载业务判断；跨域适配器归 `di`，领域包只依赖端口。

## 依赖图

`python3 scripts/check-coupling.py --dot` 输出全量 Graphviz 图，箭头由使用方指向被引用模块，边上数字为引用次数。执行 `python3 scripts/check-coupling.py --dot ui/interaction | dot -Tsvg > /tmp/interaction.svg` 可查看交互模块的直接上下游。去掉 `--dot` 可直接查看文本清单。按一级包和 `SINGLE` 中的二级包统计。根包入口及其顶层函数合为一个模块，排除生成的 R 和 BuildConfig。检查范围是主源码下的 Kotlin import、全限定引用和字符串插值内的表达式。Koin 运行时解析和反射不在静态图中。会话、公开服务与偏好接口的装配另有 JVM 测试。

```mermaid
flowchart TD
    Screens[页面] --> VM[ViewModel]
    Screens --> Components[组件]
    Components --> Glass[玻璃渲染]
    Glass --> Navigation[导航]
    Glass --> Theme[主题]
    Theme --> Interaction[交互]
    Navigation --> Interaction
    VM --> Repo[仓库契约]
    VM --> Reader[ReaderPagePipeline]
    Pipeline[阅读协调器] --> Reader
    Pipeline --> Loader[源文件加载]
    Loader --> Disk[阅读磁盘缓存]
    Impl[仓库实现] --> Repo
    Impl --> SDK[内置数据源]
    SDK --> Network[网络设施]
    Impl --> Service[Retrofit 服务契约]
```

## 目录约定

**不存在** `feature/<name>/` 层。领域包直接位于 `com.par9uet.jm` 下，仅完成迁移的领域带分层子目录：

```text
reader/                      ReaderPagePipeline 契约 + coordinator/（ReaderImagePipeline） molecule/ atom/
download/                    L2 coordinator/、L3 molecule/、L4 atom/、export/（L3 + L4 PDF）
favorites/                   model/、presentation/ L2、sync/ L2、usecase/ L3、data/ L4
cache/                       扁平组织（CacheFiles / CacheBudget / CacheCleanupOperations）+ migration/ L2+L3
ui/                          screens、components、glass、navigation、theme、models（纯数据/环境值）、
                             interaction（组合函数）、pagingSource、viewModel
session/ network/ storage/   L2 会话协调 / L4 网络设施 / L4 偏好与持久化
update/ backup/ contentfilter/ launcher/ startup/   扁平包，按类判断层级
core/                        共享契约与无依赖设施（含 AppHaptics）
data/ repository/ retrofit/   历史命名保留
```

- 新代码沿用所在领域已有子目录命名；跨领域新建用 `coordinator / molecule / atom`，小功能不必建子目录但须守依赖方向。
- **`store` 包已整体删除，新代码不得重建**。

## 核心边界规则

具体禁止项由 `scripts/check-coupling.py` 的 `RULES` 维护。检查同时覆盖显式导入、别名导入和可能引入受限符号的通配符。

- **纯模型与协议**。核心模型不依赖 Android、数据库、DI 或 HTTP 框架。公开协议快照不依赖 Retrofit、OkHttp 和本地偏好。
- **列表与交互**。远程分页只通过仓库读取数据，不接入 Compose、ViewModel 或服务实现。交互层可引用自身及 UI 模型，UI 模型不回引交互层。

- **UI 依赖方向**：`models` 保存转场数据，`interaction` 处理手势与返回，`theme` 提供外观环境值。导航和主题可用交互，玻璃渲染可用导航、主题和交互。下拉搜索提示归组件，确认对话框由 screens 在 overlay 中组合。
- **UI 隔离**：`ui` 整体禁 `database` / `retrofit.model` / `favorites.data`；`ui/screens` 禁 `cache` / `network` / `storage` / `download.export` 及 `getKoin` / `koinInject`（依赖只能来自 ViewModel 或 `App` 组合根）；`ui/components` 禁 `ui.viewModel` 及所有 L3/L4 领域包；`ui/components`、`ui/glass` 禁 `ui.screens`。
- **L2 不反向依赖 L1 组合层**：`ui/viewModel`、`favorites/presentation`、`favorites/sync`、`session` 禁 `ui.interaction` / `ui.haptics` / `ui.components` / `ui.glass` / `ui.screens`。`ui/models` 是纯数据 + 环境值子包，允许 L2 引用其中的位置数据。
- **仓库契约领域化**：`ComicRepository`、`RemoteSettingRepository` 公开接口禁 `retrofit`，只返回领域模型；响应映射归 `repository/impl`。
- **底层与设施单向性**：`network` / `retrofit` / `data` / `session` 互不反向依赖（`retrofit` 仅例外引用 `network` 的 OkHttp 工厂与共享 API 队列）；`coil` 禁 Compose / Koin / `ui` / `LocalSettingManager` / `DohManager`；`core` / `utils` / `image` / `contentfilter` / `launcher` / `database` 禁反向依赖领域包与 `ui`。
- **Worker 与导出边界**：`DownloadComicWorker` / `CacheMigrationWorker` 只做参数解析与调用协调器；`CachePathViewModel` 禁 `worker` / `androidx.work`；`download/export` 禁 `download.molecule`。

**不建议机械拆分的部分**：`data` / `utils` / `core` / `database/model` / `retrofit/model`（高被依赖稳定契约）、`reader` 根包协作对象、`di` 组合根、`network`/`retrofit`/`coil` 读取 `storage` 窄偏好端口及 `cache.CacheBudget`。

## 有意保留的例外

以下跨层为刻意设计，不要“顺手修正”：

1. **下载 / 更新 / 备份协调器**：进度与校验结果直接决定终态分支，直接调用各自 DAO、下载/安装、校验/提取端口，不额外包转发用例层。
2. **跨功能资源清理与迁移**：`cache/CacheCleanupOperations` 与缓存迁移通过 `di` 注入回调及 `CacheMigrationDownloadGate` 交接，不直接 import Coil 或阅读/下载协调器。
3. **`RemoteConfigManager` 与认证门**：`network` 内定义 `RemoteSettingFetch`、`AuthenticatedRequestGate` 窄端口，由 `di` 分别绑定到 `RemoteSettingRepository` 与 `session/AuthenticatedSessionGate`，保持 `network` 与 `repository`/`session` 解耦。
4. **`ReaderImagePipeline`（L2）**：直接持有内存/磁盘缓存与解码适配器，以在同一处读出完整缓存命中与解码控制流。
5. **Worker 调度端口**：缓存迁移走 `CacheMigrationScheduler`（唯一构造/解读 `WorkInfo` 在 `WorkManagerCacheMigrationScheduler`，仅认领未结束或入队记录的 id）；下载走 `DownloadWorkScheduler`，由唯一 WorkManager 队列串行消费待下载章节。
6. **组件默认参数**：`ui/components` / `ui/theme` 的封面 loader、resolver、Toast 与外观偏好保留 `getKoin()` 默认参数兜底以便预览与独立组合，前提是不引入 L3/L4 领域 import。

## 领域约束与专题索引

各功能详细规格见专题文档，本文不重复铺陈：

| 专题 | 文档 |
| --- | --- |
| 玻璃材质与 GPU 效果链 | [docs/glass-material.md](docs/glass-material.md) |
| 调色板与文字对比度 | [docs/color-palettes.md](docs/color-palettes.md) |
| 封面转场、按压与触边震动 | [docs/ui-motion.md](docs/ui-motion.md) |
| 绅夜食堂协议与推广过滤 | [docs/dinner.md](docs/dinner.md) |
| 漫画合集追踪与通知箱 | [docs/notifications.md](docs/notifications.md) |
| 发布签名与发版流程 | [docs/release-signing.md](docs/release-signing.md) · [docs/release-flow.md](docs/release-flow.md) |
| 调试 CLI 与真机插桩测试 | [docs/android-cli.md](docs/android-cli.md) · [docs/instrumented-tests.md](docs/instrumented-tests.md) |

以下为未单独成篇、容易踩坑的跨层领域不变量：

- **玻璃弹窗**：`GlassModal` / `GlassSurface` 必须放在 `GlassCaptureHost.overlayContent` 内（放 source 会静默退化纯色）；组件内禁自开 `GlassModal`；平板统一按当前窗口 75% 宽度；收藏筛选保留实色 `ModalBottomSheet`。
- **列表 Paging 与封面**：搜索、评论（含历史）和周推荐共用 `RemotePaging.kt` 的配置、错误映射和原始页判定。收藏使用本地 Room 分页。收藏/评论历史/周推荐共用 `flatMapLatest` 内 `cachedIn(viewModelScope)` + 外层 `stateIn(..., Eagerly, PagingData.empty())`；`parseSearchSyntax` 同时生成可编辑文本和排除项。搜索路由与分页日志省略关键词和标签值。搜索排除标签只拼 `-tag` 交服务端，不做本地二次拉详情过滤；封面统一 `jm-cover-{id}` + `CoverWorkGate` + 独立 OkHttp Dispatcher（全局 12 / 每 host 4，实际传输受共享图片队列限制），网络响应先校验图片头，读取时按键移除遗留空缓存；`PullRefreshAndLoadMoreGrid` 顶圈只响应手势下拉。
  - 首页和分页网格以业务 key 锚定条目，以连续布局索引判断视口。新增跨列头部须同步映射数据索引。若引入吸顶或非连续布局，先更换视口判定。首页和收藏仅在静止时按滚动方向预热本地封面，规则与测试见[网格决策](docs/architecture-work.md)。
- **缓存额度与清理（`cache/CacheBudget`）**：
  - `UNLIMITED_MB = -1` 必须穿透 `LocalSetting` coerce（**禁夹成 256**）；有限值 snap 到 512 MB / 1 / 2 / 4 / 8 GB；无限额度时各组件按 `MAX_TOTAL_MB` 算技术上限，但 `overBudget` 恒为 `false`。
  - 份额固定 COMMON 7/30 + READER 14/30 + DOWNLOAD 30%；下载豁免时 DOWNLOAD 30% 按 1:2 并入 cover (7/21) 与 reader (14/21)；新增分区前必须确认存在写入方。
  - `*DiskCacheMb/Bytes` 入参是总额度，`componentMbToBytes` 入参是已分享额的组件 MB，禁止二次套份额。
  - 手动与冷启动清理共用 `CacheCleanupOperations` 单 Mutex；封面与阅读缓存分别走 Coil 日志协议与 `ReaderImagePipeline.clearDiskCache` 代次协议，不直删活跃目录。
  - 自定义 SAF 下载目录字节通过 `ExternalDownloadSize` **同时并入 `DOWNLOAD` 与 `ALL`**，授权失效必须透出错误而非静默返回 0。**已知缺口**：`DownloadManager.clearDownloadedCache` 尚未删除自定义 SAF 路径下的下载文件。
- **网络调度**：内置 SDK、登录、线路探测、章节备用线路及公开 Retrofit 共用 `apiTraffic`。进程内同时只发一个业务请求，响应体读完或关闭后间隔 200 ms。交互操作和当前章节优先，其次是可见内容、评论与翻页、后台维护。收藏元数据逐条补齐。同步拦截器在 OkHttp 工作线程排队，取消时退出。
  - 图片使用独立的 `imageTraffic`，阅读、封面、下载和测速合计最多两路，其中后台最多一路。就绪队列优先当前阅读页，其次是可见封面。
  - 两个队列分别持久化冷却截止时间。业务 API 的 403 和两类请求的 429 默认暂停 60 秒，优先采用 `Retry-After`，单次冷却及重启恢复均以 15 分钟为上限；图片 403 仅在带有效等待时间时暂停整个图片队列，普通 403 只影响该资源。503 带有效等待时间时也暂停。冷却期间保留缓存读取，网络请求提示剩余秒数。
  - HTTP 500 逐档降为单路、间隔 500 / 1,000 / 2,000 ms；冷却后从至少 1,000 ms 间隔恢复，重定向与 304 不打断计数，每连续 3 次成功回升一档，直至正常。普通读取遇到传输错误、502–504 最多再试一次，内置 SDK 还处理 421；写请求不自动重放。
  - `SharedReads` 合并账号会话、语言及参数相同的在途漫画查询，最后一个订阅者离开时取消。详情成功缓存 30 秒，收藏状态以本地快照为准。返回详情时 1 分钟内复用评论，发言成功立即刷新。远程图床配置成功后持久化 6 小时。
- **阅读器链路**：`ReaderImagePipeline` (L2) → `ReaderSourceLoader` (L3) → `ReaderBitmapCache` + `ReaderImageDiskCache` (L4，源文件与解码文件留在同一原子以保清理锁序与代次原子性)。ViewModel 只读根包 ReaderPagePipeline，具体管线由 di 绑定。ReaderConcurrencyPolicy 统一计算解码、网络和后台槽位。
  内置章节页表按会话、语言缓存 3 分钟，收藏和评论不影响复用。主线和一条备用线路串行，总预算 25 秒；首选主线时最多等 8 秒，已有优选备用线路时先给它 4 秒，失败再换线。超时取消传递到底层 HTTP 请求。图片请求在响应头交接时被取消，也必须关闭响应并释放网络槽位。
- **首页 / 历史 / 收藏 / 语言 / 过滤**：
  - 首页 `/promote` 在 `ComicRepositoryImpl` 排除栏目 `1001`（书库）/ `1002`（小说）；首屏仅加载当前选中栏目；无缓存时失败按 2 / 5 / 15 / 30 / 60s 退避。有内容时，5 分钟后返回首页刷新；失败或空响应保留已有内容，1 分钟后返回可重试。
  - 远端历史仅单次 `getWatchHistory(1)`（官方上限 20 条无翻页）；展示时用本机 `ReadHistoryManager` 合并为合集卡片，删除必须提交原始服务端章节 id。
  - 收藏分页与草稿计数使用同一 `FavoritesQuery` 和 `favorites/data/FavoriteQueries.kt` 的 SQL 构造器。草稿只触发计数，应用后才更换分页。
  - 收藏同步唯一入口 `favorites/sync/FavoriteSyncController`，仅进收藏页自动触发并共用账号级 60s 成功冷却；本地收藏模式退出（`LocalModeCoordinator`）须按「登录确认 → 推送意图 → 全量同步」**全成功才**关闭模式，期间 `LocalFavoriteOperationGate` 单例互斥拒绝修改，拦截抛 `LocalModeUnavailableException`（非鉴权失败）。
  - 详情和阅读页共用长按爱心的收藏夹选择流程。首项「默认」是全部收藏；已收藏的漫画选它不会再次切换收藏。自建收藏夹按账号读取，本地无夹名时只读远端收藏第一页。选自建夹通过 `/favorite_folder` 一次写入，成功后更新本地成员关系。
  - 新建收藏夹确认成功后，立即用远端收藏第一页的文件夹列表更新本地元数据，不受自动同步冷却限制。较早开始的分页同步不覆盖较新的文件夹记录。
  - 内容语言（`CN` / `TW`）同步供给内置 API 与 `/promote`；切换语言时等待在途详情/章节请求结束后清 SDK 缓存。
  - 评论过滤在 `cachedIn` 后本地 `combine` 关键词（不重建 API 分页）；主评论命中隐藏整串，空正文且无可见回复的记录在展示前过滤。主评论、回复与我的评论共用原生行内表情，图片限 JM 表情路径并通过可信图床回退，解码保留透明度。
  - 分页协议 `total` 与非空 `redirect_aid` 严格 `toInt()` 失败，不降级成 `0`/`null`；`runCatching` 必须原样重抛 `CancellationException`。

## 安全与状态契约

以下为架构不变量，改动时必须同步对应单测与本文：

1. **写确认后发布**（`storage/LocalSettingManager`）：内存状态只在 `persistence.persist` 返回 `Success` 后前进；`SecureStorage.writeEncrypted` 必须用 `Editor.commit()` 并检查返回值；`DohManager` 仅在 persist 成功后切换 runtime。
2. **备份格式 v4**（`backup/BackupManager`）：受保护备份不写无盐 SHA-256 凭据摘要，仅靠 PBKDF2 + AES-GCM；读路径兼容 v1–v4，解密段用 `BackupSectionResult`（Success / Missing / Corrupted）区分，**禁把损坏降成空集合**。
3. **下载状态与提交**：暂停或删除等待章节协程及其重试状态写入停止后再落库；完成提示只统计本轮成功或最终失败的章节。同组 `complete()` 的「读快照 → 写索引 → DB 提交」须包在进程级组 Mutex 内；普通文件配置走临时文件 + `ATOMIC_MOVE`。
4. **共享 DoH HTTP 客户端约定**（`network/OkHttpShared` / `di/AppModule`）：应用自有客户端必须绑定 `DohManager` DNS（仅 DoH bootstrap 例外），共享无 Cookie 基座由 `createSharedCookielessDohClient` 构造；`AppHttpClientDoHTest` 校验共享工厂的 DNS 与 `NO_COOKIES` 配置，端到端传输覆盖见 `AppHttpClientDoHDeviceTest`。
5. **历史会话归属**（`ui/viewModel/UserViewModel`）：历史列表与多选绑定 `UserManager.sessionState`，切号/登出立即清空并取消在途请求，陈旧选择零提交。
6. **引导不得绕锁**（`App` / `LocalSettingManager` / `WelcomeScreen`）：启用应用锁时不展示引导；恢复备份不得将 `onboardingCompleted` 打回 `false`。
7. **应用锁加锁与截屏策略**（`App.kt`）：启用应用锁时 `ON_PAUSE` 与 `ON_STOP` 均立即 `isLocked = true`；`FLAG_SECURE` 仅在 `isLocked == true` 时添加、解锁后立即清除。
8. **内置 API 共享执行器**（`network/EmbeddedClientManager` / `EmbeddedTaskExecutor`）：候选客户端共用进程级 `clientExecutor`，`close()` 不得关闭它；构造期异步 `execute()` 抛出的 `JmComicException` 必须在 execute 边界兜住，防止杀进程。共享客户端仅在 GET 和 HEAD 上应用 `EmbeddedReadPolicy.kt` 的重试规则。登录候选只使用活动和登录域名。收藏、收藏夹和历史记录重试时只选会话可信域名；公开内容的兜底池不得用于认证头注入。
9. **DoH 解析器发布顺序**（`network/DohManager`）：`ensureResolver()` 为 `@Synchronized`，先发布 `resolverKey` 再建客户端，读者取同一把锁；`init()` 复用首屏已有 resolver，不得调用 `rebuildResolver()` 掐断在途阅读连接。
10. **自动恢复失败不丢身份**（`session/UserManager`）：仅 HTTP 401 或明确业务码 401 触发恢复（禁凭文案或 FormBody 空参判定）；恢复失败保留账号与 Cookie，返回 `Network` + `TemporaryFailure` 并按 30 / 60 / 120 / 240s（封顶 5 分钟）退避；独立登录客户端仅继承可信域的 `__cflb`、不继承 AVS，且禁用 SDK 重试。
11. **会话令牌单写者**（`network/EmbeddedSessionCookies`）：`AVS` 仅允许由登录流程写入加密 `auth_session_v2` 记录；JWT 仅发往当前可信 HTTPS API 域名，域名下发等外部请求不带 AVS / JWT；响应侧合并及登录候选客户端均剥离 `Set-Cookie: AVS` 防止公开响应污染；退出登录须确认不依赖 Keystore 的撤销标记落盘后再清内存与旧记录。
12. **官方 API 签名**（`core/network/OfficialApiSignature`）：SDK 与 Retrofit 统一使用官方 Token 密钥、版本与 `md5(timestamp + secret)` 算法；公开 Retrofit 端点由 `retrofit/protocol/PublicApiSignature` 固定进程时间戳，拦截器和转换器只读该快照，客户端无 Cookie 状态。公开响应按主盐、备用盐依次解密，结果须为 JSON 数组、对象或 null。SDK 保留原始请求时间戳以匹配内部解密，表单 POST 走 multipart FormData。
13. **下载目录不做 `.nomedia` 屏蔽**：绝不能向用户选定下载目录写入 `.nomedia`（会导致系统文件管理器隐藏漫画）；若日后在私有 `cacheDir` 恢复相册屏蔽，须另行隔离。
14. **诊断与系统备份隐私**：登录日志经严格 JSON 解析递归脱敏敏感字段及加密 `data`；系统云备份与设备迁移排除 Room DB、导出日志、加密 preferences 与未授权下载目录 URI。

## 构建与环境约束

- **JDK / 语言级别**：Java & Kotlin bytecode **21**，Gradle daemon 必须用 **Eclipse Temurin 21**（`scripts/jdk-guard.sh` 强制校验）。**不要用 GraalVM**（`JdkImageTransform` jlink 会失败），也不要把本机 `org.gradle.java.home` 写进 `gradle.properties`。
- **协议常量与密钥**：`core/network/OfficialApiSignature` 中的主盐与备用盐 为公开客户端协议盐（非签名/用户私钥）；Release 签名与环境变量注入见 [docs/release-signing.md](docs/release-signing.md)；用户凭据经 Android Keystore AES-GCM 加密落盘。
