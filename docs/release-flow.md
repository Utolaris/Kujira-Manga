# 发版流程

[Release 工作流](../.github/workflows/release.yml) 在推送到 `canary` 且变更包含 `CHANGELOG.md` 时触发，也可手动运行 `workflow_dispatch`。日常推送保持更新记录干净；手动运行也会构建发布产物。

1. 在 `canary` 运行 `./run-unit-tests.sh`。确认发版后更新 [版本号](../version.properties) 的 `VERSION_NAME`、`VERSION_CODE`，在 [更新记录](../CHANGELOG.md) 顶部写同版本说明。
2. 提交并执行 `git push origin canary`，等待 Actions 完成。CI 上传 APK Artifact，并创建或更新 `v<VERSION_NAME>` 的草稿 Release。
3. 下载草稿中的 APK，按[签名说明](release-signing.md)核对包名、版本和证书。CI 不代写更新说明。
4. 将该版本说明保存为本地 `notes.md`，核对标签后发布：`gh release edit vX.Y.Z --notes-file notes.md --draft=false`。

## CI 签名配置

仓库 Secrets 需配置 `RELEASE_KEYSTORE_BASE64`（PKCS#12 单行 Base64）、`KUJIRA_MANGA_RELEASE_STORE_PASSWORD`、`KUJIRA_MANGA_RELEASE_KEY_PASSWORD`。仅在首次配置或密钥变更时更新。密钥库、密码与 APK 均不提交到 Git。
