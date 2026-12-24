# 模块职责与待办

[四层架构](../ARCHITECTURE.md)规定依赖方向。下表按功能定位负责决策与写入的代码；依赖装配集中在 `di`。

| 功能 | 决策与状态 | 实现或交接点 |
| --- | --- | --- |
| 启动与解锁 | `ProcessStartup` 准备进程，`PostStartupCoordinator` 安排首帧后任务，`AppEntryCoordinator` 决定入口 | `LocalSettingManager` 确认落盘，`MainActivity` 保护窗口 |
| 续读与剪贴板 | `MainContentCoordinator` 查续读记录、识别漫画 | `ClipboardDetectionSession` 仅在取消预览时记住请求编号和实际编号，进程结束清空 |
| 搜索与评论 | `SearchViewModel` 解析查询与排除项，分页源按查询去重 | `ComicRepositoryImpl` 组合结果，`data/comic/mapper` 映射响应 |
| 会话与历史 | `UserManager` 维护会话代次，`UserViewModel` 管理历史、签到与多选 | `EmbeddedSessionCookies` 管理凭据，`ReadHistoryManager` 记录阅读进度 |
| 收藏 | `FavoritesViewModel` 管理筛选草稿，`FavoriteSyncController` 调度同步 | `SyncFavorites` 处理恢复与错误，`FavoriteStore` 写入 Room |
| 阅读与封面 | `ReaderImagePipeline` 管理阅读请求，`ImageCandidates` 加载封面，`GridCoverPrefetch` 选择预热窗口 | `LoadCachedCover` 只读缓存，`FixedImageSource` 统一应用所选图源 |
| 下载与导出 | `DownloadManager` 管理队列，`DownloadComicCoordinator` 执行任务 | `CacheMigrationDownloadGate` 交接写权限；`DownloadExportOperations` 组装章节，`PdfExport` 写文档 |
| 备份与日志 | `BackupRestoreViewModel` 向页面提供预览，`LogViewerViewModel` 调度刷新与导出 | `BackupManager` 读写备份，`LogOperations` 组合缓冲区与导出器 |
| 更新 | `AppUpdateDownloadManager` 管理进度、暂停与取消 | `ApkTransfer` 负责断点传输，`ApkInstaller` 校验安装包 |

## 待确认事项

- **产品决策**：清除下载是否删除用户自选 SAF 目录中的可见文件？确定文件归属和确认方式前保留现有行为。
- **设备验证**：按[真机测试约定](instrumented-tests.md)检查封面回程、后台下载和 Room 查询。六列网格固定设备、刷新率与滑动距离，分内存、磁盘、首次网络加载比较慢帧比例和 P95 帧耗时。
- **兼容性**：设置页隐藏了旧备份入口，仍保留 `backupRestore` 路由与历史格式。下线前先核对存量备份的恢复路径。
