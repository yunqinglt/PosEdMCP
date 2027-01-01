# PosEdMCP 1.2.1 Rootless

Rootless `v1.2.1-rootless`，`versionName = 1.2.1-rootless`，`versionCode = 32`。沿用
`dev.posedmcp` 包名、原签名及 libsu 后端，可覆盖升级 1.2.0-rootless。普通版为独立
`v1.2.1` Release；二者同包名同签名，按需选择一个安装包，不能并排安装。

## 同步的功能

- **Lua 目标进程**：`lua_exec` / `lua_clean_exec` 支持可选 `process`（别名 `peer`），
  可传 `module_status.bridgePeers` 的精确 `app:<package>:<pid>` 或应用进程数字 PID，
  `android` 传 `system`。显式目标仅发给该进程，缺失/跨包/非法即报错且不回退；结果带
  实际 `process`，省略时保留兼容路由。本功能补入了 Rootless，使两边能力一致。
- **钩子卡片重设计**：Material 3 Expressive 三段布局——描述和总开关、类型胶囊和方法
  等宽文本、左侧“源码”和右侧错误色“删除”。源码弹窗支持规则 JSON、Lua、Counter 定义、
  原生详情。
- **选择模式动画**：脚本/钩子选择点选改为本地更新勾选框和行透明度，260 ms 越界回弹，
  不再每次点选重读存储、异步重建整页或重置滚动；快速连点只重启该行动画，无动画设置下立即到位。
- **日志页**：关于页新增日志 Icon FAB，打开 `LogActivity`；标题栏含清除所有（二次确认）
  和筛选；主视图含搜索、日期选择/清除、数量摘要与日志卡片，点击可看完整详情和原始 JSON。
  筛选为全部、仅计数器、仅其他钩子、仅错误。普通钩子与 Counter 记录共用持久化
  `HookRecordStore`，支持清空和版本感知刷新。
- **只读 Counter**：新 MCP 工具 `hook_counter`，`body="counter"`。它绝不改写参数、返回值、
  字段，也不跳过原方法；每次调用记录触发时间、线程、进程、参数、返回值或异常、耗时
  `durationUs`、该进程内序号 `ordinal`，`kind="counter"`。`hook_records` 的
  `totalRecords` 是累计调用次数。支持持久化重新装载、分享导入导出和 Hooks/日志页。

## Rootless 保持项

- libsu 后端、应用 UID 的 `shell_exec`、权限健康查询、无 root 回退、LSPatch 边界、
  Rootless 资源标签与独立更新检查标签保持原样。没有加入普通版专属的 root 行为。
- Rootless 分支继续用 libsu 真实 AAR 运行夹具验证无 root 行为；本轮没有新增系统/root 权限。

## 同步更新横幅刷新修复

- 同步普通版 `4060378`：更新检查不再用持久化 `attempt_at` 阻止应用重新打开后联网；
  每进程单调度链，进程启动立即检查；`MainActivity.onResume` 60 秒内存防抖后刷新，
  成功检查才回调主线程并排 6 小时，失败 15 分钟重试，前台刷新接管旧截止时间。
- Rootless 继续按 `v<version>-rootless` 和 `PosEdMCP-<version>-rootless.apk` 选择本版本
  的 Release，与普通版同时发布不会串版。新增 `UpdateCadence` / `UpdateCadenceRegression`，
  Rootless hooks 回归通过。
- `v1.2.1-rootless` 标签和资产重新构建覆盖早期构建，仍为 `versionCode=32 /
  versionName=1.2.1-rootless`，不另增版本。

## 验证

- Rootless `:app:assembleDebug`、distribution 构建通过；`:app:lintDebug` **0 errors**，
  81 warnings（新增页面和原 libsu 相关的非致命告警）。
- Rootless 主机 hooks 回归全部通过：新增 Counter 只读/参数/返回值/耗时/序号/累计计数断言，
  并同步 Lua 指定进程 44 项断言；runtime 276 项通过。
- Android 16 / SDK36 / x86_64 模拟器以 `emulator.gradle` 去掉仅 arm64 的原生库并设置
  `posedmcp.distribution=true` 构建：显示 `Rootless` 标签、无 Debug 标签；关于页
  “Open logs” FAB 正常打开 `LogActivity`，日志标题/清除/筛选/搜索/日期控件可见。
- 重新构建的正式分发 `dist/PosEdMCP-1.2.1-rootless.apk`：23,122,235 字节，`versionCode=32`，
  `versionName=1.2.1-rootless`，原 Android Debug 证书（SHA-256 指纹
  `a91bdefe3ae18fb0db4d93494d9cd04e9923eaaf5c781ac5b816897248028a71`），仅 arm64-v8a；
  SHA-256 `A444D7B9AB6BABD19D0092DBD9A67CF83E68C2DF055D1AE4DFE7FFE232652429`。
  DEX 中核对包含 `UpdateCadence`/`shouldRefreshForeground` 更新修复。
 发布包与本地构建输出逐字节一致；guard 模块仍为 1.0，ZIP SHA-256
  `C27740D67CE2E0E405C0F53C88BE105462C89B9D0A6CAF1B11914EFE87312BA6`。
- 模拟器 x86_64 构建不含原生隐藏库，不把 libc 实验钩子作为该轮模拟器验证项；
  `NativeHookProfiles` 的 ABI/API 拒绝逻辑由既有主机回归覆盖。未进行 LSPatch 真机全链路测试。

本次获准推送并发布，因此按约定把两分支推进到 versionCode 32，同时发行普通版与 Rootless。
