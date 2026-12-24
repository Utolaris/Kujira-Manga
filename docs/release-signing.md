# 发布签名

本地使用 `release-key/Kujira-Manga-Key.p12`（PKCS#12），别名及 macOS 钥匙串服务均为 `Kujira-Manga-Key`，账号 `Utolaris`。库密码与密钥密码相同，由 CLI 注入。CI 配置见[发版流程](release-flow.md)。

## 本地构建

```bash
eval "$(./scripts/android signing-env)"
./gradlew :app:assembleRelease --console=plain
```

产物在 `app/build/outputs/apk/release/`。不要打印或保存 `signing-env` 的输出。

## 发布前核验

对实际待发布文件执行以下命令，将 `APK` 替换为文件路径：

```bash
./scripts/android apk-info APK
./scripts/android apk-sign APK
```

- 包名 `kujira.manga`，版本名与版本码匹配 [version.properties](../version.properties)。
- 验签须通过。CLI 默认只打印证书；如需核对 v2 方案，查看 SDK Build Tools 的 `apksigner verify --verbose APK` 输出。证书主体沿用 `CN=JMcomic Plus, OU=Release, O=Utolaris, L=Shanghai, ST=Shanghai, C=CN`。
- 证书 SHA-256：`FA:6E:79:FF:EF:64:98:E8:E9:BD:23:1A:A4:22:79:8C:BC:1D:F5:8F:F5:07:7A:C1:A5:2A:10:75:81:AF:C9:DA`。

未签名、调试证书或指纹不符时停止发布，先检查密钥库与环境变量。更名时用 `keytool -importkeystore` 保留原密钥；直接重建密钥对会破坏旧版覆盖安装。
