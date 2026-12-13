# 闪退诊断 · Crash diagnostics

## 收集步骤

1. 复现一次后，从奈何桥的 **关于 → 导出诊断日志** 保存 ZIP。它包含应用版本、普通版或 Rootless 版、Debug 或分发包标记、设备型号、Android 版本与安全补丁级别、上次 root 探测结果、当前桥接连接数量、运行策略开关和钩子数量，以及奈何桥自身的退出记录。配置值与当前连接数是导出时的快照。root 探测报告执行结果，授权记录可以在 root 管理器中确认。
2. 如果退出的是作用域里的应用，复现后尽快用 USB 连接已授权调试的设备。在电脑上安装 Python 3 和 Android SDK Platform-Tools，从项目目录运行以下命令，替换为发生闪退的应用包名。

   ```sh
   python tools/collect_app_crash.py --package com.example.app --minutes 10 --output app-crash.json
   ```

   可用 `--serial` 选择设备，也可用 `--adb` 指定 ADB 路径。`--minutes` 支持 1 至 60 分钟。工具通过 ADB 读取 Android 退出历史和 crash 缓冲区最近最多 2,000 条日志，在内存中筛选。JSON 记录采集时查询到的目标应用版本号，以及该包和 `包名:子进程` 的退出原因和状态、异常类与方法、行号、native 信号和动态库相对偏移。`ok` 代表读取成功，空数组代表时间窗内没有匹配记录。`unavailable` 或 `unsupported_format` 代表该来源读取失败或格式无法识别。系统缓冲区回收、厂商格式差异和自定义全局进程名都可能造成记录缺失。
3. 分享前检查两个文件。诊断内容仍可能显示设备型号、时间和该应用的代码符号。工具在本地生成报告，输出字段从明确的允许列表中选取，排除了日志正文、原生寄存器、完整路径、凭据和其它应用的崩溃记录。

## 生成 Debug 包

分别在普通版和 `rootless` 工作树中运行 `./gradlew :app:assembleDebug`。Debug 包会显示 `Debug` 药丸，Rootless Debug 同时显示 `Rootless`。`tools/release.sh` 构建的分发包在诊断 ZIP 中标记为 `distribution`。

Debug 包的 **关于 → 导出调试诊断** 保存 `posedmcp-debug-logs-*.zip`。它会额外收集：

- `debug-timeline.json` 保存最近 24 小时内最多 128 条奈何桥主进程事件，覆盖服务启动阶段、root 探测和桥接状态。相同类型的桥接事件每秒最多记一次。普通版和 Rootless 版将时间线分别缓存在应用私有目录，重启应用后仍可读取已保存的记录。字段限于事件类型、时间和奈何桥自身 PID。
- `app-starts.json` 在 Android 15 及以上记录最多 30 条奈何桥及其子进程的启动原因、启动类型和状态。它只读取系统摘要字段。
- `app-exits.json` 在 Debug 包中向系统查询最多 50 条自身退出记录。实际条数取决于 Android 保存的历史。

普通分发包保留简要导出。作用域应用在接入桥之前就退出时，请用上面的 ADB 工具按包名采集该应用的退出记录。

## Collecting a report

1. Reproduce the issue and save the ZIP from **About → Export diagnostic logs**. It includes the app version, edition and build channel, the device model and Android security patch level, the last root probe result, aggregate bridge and hook status, policy switches, and PosEdMCP's own process exit history. The policy and bridge data describe the state at export time. The root manager can confirm whether the app was granted access.
2. If a scoped app exits, use an authorized ADB connection shortly after reproducing. Run the command above with Python 3 and Android SDK Platform-Tools and substitute the affected app's package. Use `--serial` to select a device and `--adb` to set the executable path. The window can cover 1 to 60 minutes. The script reads Android's exit history and up to 2,000 crash buffer entries in memory. It writes the current installed version code, structured exit records, Java exception types and frames, and native signals and library offsets for the selected package and its `package:subprocess` names. An empty `ok` result means no matching records were available within the window. `unavailable` and `unsupported_format` indicate a read failure or unrecognized format. Buffer rotation, vendor format differences and custom global process names can leave gaps.
3. Review both files before sharing. They can identify your device model, event times and the affected app's code symbols. Reports are generated locally. The output omits raw log text, registers, full paths, credentials and records for other apps.

In a Debug build, **About → Export debug diagnostics** adds up to 128 main-process service, root-probe and bridge events from the past 24 hours. Bridge events are sampled at most once a second per event type. The Debug ZIP also includes up to 30 of PosEdMCP's own Android startup records on Android 15 and newer, and requests up to 50 of its own exit records. Use the package-scoped ADB collector for apps that exit before reaching the bridge.
