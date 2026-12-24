# 真机插桩测试

**仅在用户明确要求时运行。** 日常执行 `./run-unit-tests.sh`，全量模式会编译 [androidTest](../app/src/androidTest/java/com/par9uet/jm)，不连接设备。

## 选取测试

优先跑指定类；多台设备时追加序列号。

```bash
./scripts/android test-class com.par9uet.jm.network.AppHttpClientDoHDeviceTest
./scripts/android test -p com.par9uet.jm.ui
./scripts/android test -c 完整类名 -m 方法名
./scripts/android test
```

[运行脚本](../scripts/run-instrumented-tests.sh) 构建并覆盖安装应用与测试 APK。全量默认排除 `@LargeTest`，指定类可运行基准。仅在代码未改且已安装匹配 APK 时用 `--no-build`。**`--fresh` 会卸载重装并清除登录、设置等数据**，覆盖安装失败先查签名和版本。

## 设备与结果

- HyperOS/MIUI 闪退桌面或 Compose 挂起时检查「后台弹出界面」10021。脚本只检查权限。需要时用 `./scripts/android appops-allow SERIAL`；原为 ignore 时，测后用 `appops-ignore SERIAL` 恢复。
- 测试期间不要操作设备。脚本临时解除方向锁定，退出时恢复。默认 180 秒无输出则中止，可用 `--stall 秒数` 调整。
- 查看 `build/instrumented-output.txt`；`-l` 另存 `build/instrumented-logcat.txt`。正常结束须有 `INSTRUMENTATION_CODE: -1` 且能确认执行用例数大于零。出现 `FAILURES!!!`、`INSTRUMENTATION_STATUS_CODE: -1` 或 `-2`、非零失败或错误数均判失败，不能只看 adb 退出码。

## 选例提示

文件型 Room、SAF、PDF、Worker、Keystore 与 Compose 运行时用插桩测试。用 `rg --files app/src/androidTest -g '*Test.kt'` 查当前类名。SAF/PDF 依赖 debug 专用文档 Provider。`CoverDecodeBenchmarkTest` 只衡量解码耗时与内存，滑动性能另测帧耗时。
