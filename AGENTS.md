# Kujira-Manga 工作约定

## 开发与验证

- 开发、发版用 `canary`，临时分支合入后删除。搜索用 `rg`。
- 本机已配 Temurin 21，无需重设 `JAVA_HOME`。SDK 路径写入 `local.properties`。
- 改代码后运行 `./run-unit-tests.sh`：架构与环检查（Python 3）、JVM 单测，全量另编译 androidTest。单测筛选加 `--tests "<模式>"`。
- 真机操作和扩展统一走 [`./scripts/android`](docs/android-cli.md)。**仅用户明确要求时**运行 `./scripts/android test-class <FQCN>` 等真机测试，按[测试说明](docs/instrumented-tests.md)判定结果。说明未验证项。

## 文档

- 根目录保留 README、ARCHITECTURE、CHANGELOG；专题放 `docs/` 并登记[索引](docs/README.md)。文档与代码同步，架构或安全变更须核对 [ARCHITECTURE.md](ARCHITECTURE.md)。及时删除已关闭的审计报告和一次性附件。

## 发布

- **日常不改 `CHANGELOG.md`，推送前确认干净。** 待发说明留在本地；推送到 `canary` 时改动该文件会触发 Release CI。
- [发版](docs/release-flow.md)时同步更新 `CHANGELOG.md` 和 `version.properties`，推送后等 CI，核对 APK，填写说明并发布草稿。
- 本地 Release 构建前执行 [签名命令](docs/release-signing.md) `eval "$(./scripts/android signing-env)"`。密钥库、密码和 APK 禁入 Git。
