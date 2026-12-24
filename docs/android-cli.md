# Android 调试

统一使用 `./scripts/android`，完整命令见 `./scripts/android -h`。构建使用 Temurin 21，SDK 路径写在 `local.properties` 的 `sdk.dir`。新增设备操作也接入此 CLI。

## 连接与安装

```bash
./scripts/android doctor
./scripts/android devices
./scripts/android install-debug SERIAL
./scripts/android launch SERIAL
```

- 多台设备时指定序列号。**`install-debug` 省略序列号会安装到全部真机**，`./install-debug.sh` 行为相同。默认覆盖安装，保留应用数据。`clear` 和 `uninstall` 会删除数据。
- 自动选择最近修改 Debug 源码、资源、版本或构建配置的 Git 工作树。已提交改动按提交时间，未提交改动（含新增文件）按修改时间，同时间优先 `canary`。文档、测试和构建产物不参与。使用 Gradle 增量构建和缓存，只安装 AGP 清单指定的 Debug 包。日志位于输出的构建目录。一次编译、逐机并发，任一失败则整体失败。核对 `build/install-debug-install.log` 与同名分机日志目录；成功须退出码为 0、含 `Success` 且无 `Failure […]`。
- 无线调试先用 `adb-pair IP:配对端口` 输入配对码，再用 `adb-connect IP:连接端口`。连接端口取自无线调试主页。已配对可用 `adb-reconnect` 走 mDNS。遇到 `No route to host`，检查 TUN 是否接管局域网或组播路由；仅设 DIRECT 不改变路由。

## 诊断

以下子命令均接在 `./scripts/android` 后：

| 命令 | 用途 |
| --- | --- |
| `logcat SERIAL` / `exported-logs SERIAL` | 实时日志 / 将应用内导出的 JSON 及安装信息保存到 `build/device-logs/` |
| `screenshot SERIAL` / `screenrecord SERIAL 15` | 截图 / 录制 15 秒，输出到 `build/` |
| `dumpsys SERIAL` / `ui-dump SERIAL` | 查看窗口 / 导出 `build/ui.xml` |
| `input SERIAL tap X Y` | 点击；另支持 `swipe`、`keyevent` |

安装脚本离线回归：`uv run --no-project python -B -m unittest discover -s scripts/tests -p 'test_android_install.py'`。另见[插桩测试](instrumented-tests.md)和[签名校验](release-signing.md)。
