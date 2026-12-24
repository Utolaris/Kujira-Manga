<div align="center">
  <img src="design/logo_readme.png" alt="Kujira-Manga" width="140">
  <h1>Kujira-Manga</h1>
  <p><a href="https://18comic.vip">禁漫天堂</a> 第三方 Android 客户端 · Android 11（API 30）及以上</p>
</div>

支持搜索与标签排除、漫画阅读与离线下载、收藏同步、合集订阅和站内通知。

![漫画详情、搜索与标签排除、每周推荐](screenshots/preview-1.jpg)
![设置、连接与阅读、缓存额度](screenshots/preview-2.jpg)

## 开发

Kotlin、Jetpack Compose、Material 3、Room、Retrofit/OkHttp、Koin。使用 Temurin 21，配置 `local.properties` 中的 `sdk.dir` 后运行 `./run-unit-tests.sh`。

[开发约定](AGENTS.md) · [四层架构](ARCHITECTURE.md) · [专题文档](docs/README.md) · [更新记录](CHANGELOG.md)

## 致谢与许可

基于 [HongShi2333/jmcomic-next](https://github.com/HongShi2333/jmcomic-next) 改造，与上游均采用 GPL-3.0。数据解析依赖 [JUKOMU/JMComic-Api-Java](https://github.com/JUKOMU/JMComic-Api-Java)。
