# 架构治理与任务池

基线为 canary 的 `17b5ef5`。主源码有 466 个 Kotlin 文件。基线有 13 个脚本测试。原模块图放行了阅读器、Retrofit、UI 三组强连通分量。模块按源码包划分，只有一个 Gradle 应用模块。

## 工作分界

每行的状态由对应写入方维护。跨行修改先核对右侧契约，单个功能的开发优先在行内完成。依赖装配集中在 `di`，应用入口在 `App`、`JmApplication` 和 `MainActivity`。

| 业务 | 状态、规则和实现的所有者 | 调用方与验证重点 |
| --- | --- | --- |
| 主题、交互和导航 | AppTheme 提供外观，GlassCaptureHost 管理捕获层，CoverOrigins 跟随返回栈，组件消费环境值 | screens 负责组合。保留平板宽度、动画关闭和弹层返回 |
| 漫画、搜索与评论 | ComicRepository 定义领域返回值，data/comic/mapper 转换服务响应，impl 组合领域结果，PagingSource 持有每次查询的去重表 | ViewModel 提供 Pager。搜索短页、定向跳转、原始条数与取消各有测试 |
| 收藏 | FavoriteSyncController 按账号协调同步，FavoriteStore 通过 Room 写成员和元数据，FavoritesViewModel 区分草稿与生效筛选 | 详情和阅读共享收藏操作。检查切号、冷却和草稿计数 |
| 会话与历史 | UserManager 维护会话代次及恢复退避，EmbeddedSessionCookies 管理凭据，ReadHistoryManager 管理本地进度 | 公开请求无 Cookie，认证门处理 401，历史多选绑定会话 |
| 线路、内容和通知 | DohManager 发布解析器，EmbeddedClientManager 管理 SDK 客户端，OfficialApiSignature 签名，NotificationUnreadCoordinator 汇总未读 | Retrofit 处理公开设置和推荐，SDK 处理活动会话。登录、通知和章节响应格式不同 |
| 阅读与封面 | ReaderImagePipeline 协调加载，磁盘缓存持有文件代次，CoverImageLoaderHolder 管理 Coil，图床健康状态归 JmImageHostHealthManager | 共享 CacheBudget，分开调度和清理。保留可见页优先和源文件租约 |
| 下载、导出与迁移 | DownloadManager 协调队列，WorkManager 执行，Room 记录章节状态，CacheMigrationDownloadGate 交接写权限 | 保留暂停顺序、组提交锁、SAF 授权和 PDF 导出 |
| 偏好、备份与隐私 | LocalSettingManager 在落盘后发布，BackupManager 读 v1–v4，App 管理应用锁及截屏策略 | SecureStorage、Keystore 和系统备份排除规则相互配合 |
| 启动、更新与日志 | startup 协调冷启动，update 负责安装校验，LogBuffer 保存诊断，登录脱敏在网络边界 | 调试脚本不读取发布密钥。版本归 version.properties，签名环境见发布文档 |

## 进度和决策

| 批次 | 发现与取舍 | 状态 |
| --- | --- | --- |
| 基线 | 保留现有四层与单应用模块。用实际包引用约束依赖方向，避免引入新的 Gradle 拆分和接口转发层 | 已扫描 |
| 协议 | 公开签名快照供拦截器和转换器共享。SDK 保留逐请求签名，章节与签到共用对象解密，通知支持标量。删除空 Cookie 绑定和 Retrofit 环例外 | 已迁移 |
| 阅读 | 将管线实现归入已有 coordinator，保留根包契约。统一硬件分档与后台槽位，删除重复预取尾部和 MD5 | 已迁移 |
| UI | 确认弹窗归 screens，下拉提示归 components，返回交互归 interaction，封面入口数据归 models。玻璃外观由主题提供，删除最后一组环及白名单算法 | 已迁移 |
| 收藏 | 原 PagerKey 提升为 FavoritesQuery，草稿计数和生效分页共用筛选契约与 SQL 绑定。保留两条独立订阅，避免草稿重建列表 | 已迁移 |
| 分页 | 评论与历史共用 CommentPagingSource。四个列表共用页键、去重、配置和请求异常映射。搜索短页终止，周推荐先去重再过滤 | 已迁移 |
| 门禁 | 分层规则和模块图共用词法扫描器。目录与包名一致，例外按引用逐条匹配。Gradle 测试和 PR 均运行门禁 | 已迁移 |
| 搜索与诊断 | 编辑回填和提交共用单次语法解析，保留显式加号与重复项。删除无调用方的标签逐页补查和空测试替身。搜索仅记录状态、条数与异常类型，保留服务端排除语法。本地屏蔽集合每批计算一次 | 已迁移 |
| 漫画映射 | 四类卡片共享默认值和字段映射。搜索优先原始标签，历史和周推荐使用分类，首页保持空标签。保留独立 wire DTO 和序列化字段 | 已迁移 |
| 网络执行 | SDK 共享和候选客户端共用每次尝试的协议适配。EmbeddedReadPolicy.kt 集中读重试、节流、取消和截止时间。候选登录不使用兜底域名或读重试，认证头仍由单独的会话检查决定 | 已迁移 |
| 阅读与封面调度 | 单页、按条件和全部取消预取共用存活判断，按原条目移除。首个请求头失败时等待在途请求，读正文失败时重新打开已关闭的备用请求。封面解码保留滚动限流和发布时机，共用一套执行逻辑 | 已迁移 |
| 响应契约测试 | 原首页测试用明文 Gson 转换器，生产解析器未被执行。改用真实的加密响应转换器和带换行的 Base64，七处测试共用独立于客户端密钥派生代码的响应样本生成函数。移除仅测试使用的 converter-gson 及重复版本号 | 已迁移 |
| 公开客户端 | 仅 promote 和 setting 两个 GET 契约。删除原始类型请求体工厂、标量转换器和同名 Retrofit 包装类，createPublicRetrofit 负责装配。Koin 测试通过真实模块解析两个服务，MockWebServer 覆盖两条路径和换域 Cookie 隔离 | 已迁移 |
| 规则复查 | 补齐根包函数、星号导入和受限符号检查。核心模型、公开协议、交互、UI 数据和远程分页各有明确限制。支持按模块输出直接上下游图。Gradle 改用注册式任务 API，删除已停用的 Lint 报告开关和 RenderScript 配置 | 已迁移 |

## 复查与验证

用本次同一套包划分和扫描器对比两个源码树。模块数增加来自明确划分的协议和 UI 包，Gradle 仍只有一个应用模块。模块边按不同的来源与目标组合计数。

| 项目 | 基线 | 本轮结果 |
| --- | ---: | ---: |
| 主源码 Kotlin 文件 | 466 | 466 |
| 主源码行数 | 61,337 | 60,733 |
| 包级模块 | 58 | 59 |
| 有向模块边 | 343 | 338 |
| 含环强连通分量 | 3 | 0 |
| JVM 测试通过 | 1,093 | 1,100 |
| 开发脚本测试通过 | 13 | 19 |

- 逐组核对原来的环。阅读协调器依赖阅读契约，转换器与拦截器依赖公开协议，主题和导航使用独立交互层。删除所有旧环白名单。用独立拓扑排序复核 59 个模块。
- 在临时副本中分别引入核心模型读取存储、阅读原子反向调用协调器、签名依赖客户端、交互反向依赖导航和页面通配导入会话。检查器报告全部 5 处并检出 4 组环。
- 运行 `python3 -B -m unittest discover -s scripts/tests` 和 `./run-unit-tests.sh`。JVM 零失败、零跳过，androidTest 编译通过。另用 `./gradlew :app:assembleDebug` 完成 Debug 打包。此次未运行真机测试。
- 生产数据库维持 Room v5，备份读取 v1–v4。保留隐藏的 `backupRestore` 路由、AVS / JWT 会话边界和系统备份排除配置。未改版本、签名配置或发布工作流。

## 后续任务池

| 状态 | 事项 | 继续条件 |
| --- | --- | --- |
| 待产品确认 | 自定义 SAF 目录的“清除下载”是否应删除用户可见的文件 | 先定义文件归属和用户确认方式。当前清理范围不变 |
| 待设备验证 | 检查封面回程动画、滚动加载、切后台下载和 Room 查询 | 使用 [真机测试流程](instrumented-tests.md) 核对系统交互、并发与真实数据库 |
| 保留兼容 | 设置页已隐藏旧备份入口，仍存在旧路由和历史格式 | 若有明确下线计划，先核对存量备份和恢复入口，再单独评估迁移 |
