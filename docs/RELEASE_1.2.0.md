# PosEdMCP 1.2.0 Rootless

Rootless `v1.2.0-rootless`，`versionName = 1.2.0-rootless`，`versionCode = 31`。沿用
`dev.posedmcp` 包名、原签名和 Rootless 的 libsu 后端；可覆盖升级 1.1.14-rootless。
本版本只发布 Rootless APK，普通版见 `v1.2.0`。

## 同步 1.2.0 修复

- 钩子库改为持久化 revision 驱动的完整快照协调：`:bootstrap` 与桥接 `hook_sync`
  按版本整组替换受管钩子，忽略旧快照并自愈缺失的受管钩子；主进程连接回调、设置开关和
  MCP 工具串行协调，保存库共享进程内锁，安装状态按进程记录，修复跨进程竞争与并发丢写。
- 本地 `HookRegistry` 原子化安装/清除与卸载，已清除的回调不会继续改写应用行为，并保留
  对旧版模块进程的逐条下发兼容路径。
- libxposed 后端不再安装会在钩子安装阶段递归的 `Method.getModifiers` 钩子；两后端回调
  加入线程级重入防护，`ScopeConcealment` 使用可嵌套旁路并修复栈过滤读到被改写类名的
  问题。Rootless 常见运行方式为 LSPatch/经典 Xposed，也保留同样的防护。
- 原生文件/挂载实验钩子按设备主 ABI 与 Android API 自动选择已验证配置：当前仅
  `arm64-v8a/api36` 允许，未经真机验证的组合和缺少对应构建的 ABI 自动禁用并显示原因，
  修复 Android 17 上 libc 原生跳板触发 SIGILL 的路径；设置页按设备能力关闭不支持开关。
- 明暗主题改为旧窗口快照加新主题界面的圆形扩散：截图作为上层，从主题按钮向外裁开，
  560 ms Material 3 强调减速曲线；不再先铺全屏实色遮罩，也不会在动画末尾重建闪回。
  系统关闭动画时直接切换，异常与过期快照自动回收。

## Rootless 专属边界

- libsu 后端、应用 UID 优先的 `shell_exec`、权限健康查询、无 root 回退、LSPatch
  说明和 Rootless 构建标签保持不变。没有把普通版的 root shell 行为替换到 Rootless。
- `BuildConfig` 的 Rootless 标识仍由资源覆盖 `build_variant.xml` 提供；更新检查继续匹配
  `v1.2.0-rootless` 标签和 `PosEdMCP-1.2.0-rootless.apk` 名称。
- Rootless 分支以独立提交发布，不复用普通版的 APK 或标签。

## 验证

- 正式分发 `PosEdMCP-1.2.0-rootless.apk`：22,829,247 字节，SHA-256
  `C338B8493B005610F060EE6FACD6C093EE20EAE9865A852F9E2356DF9214336E`，
  `versionName=1.2.0-rootless`、`versionCode=31`，原 Android Debug 证书签名。
  仅打 `arm64-v8a` 原生库，不能在 x86_64 模拟器直接安装。
- Android 16 / SDK36 / x86_64 模拟器：用 `emulator.gradle` 去掉仅 arm64 的原生库、
  以 `posedmcp.distribution=true` 构建同源验证包并安装。首页显示 `Rootless` 标签且无
  `Debug` 标签；MCP `module_status` 报 `backend=libsu, rootGranted=false,
  shellAvailable=true, mode=app, uid=10157`；主题循环 Light → System → Dark → Light
  正常，Rootless 标识保持，未出现 Fatal。
- 真实 libsu 6.0.0 AAR 编译的 `rootless-runtime-fixture` 在模拟器实跑：
  `{"passed":true,"assertions":18}`；覆盖普通 UID、拒绝 root 专属命令而不降级、精确
  stdout/stderr 字节与退出码、UTF-8、截断上限、超时隔离、并发与无 shell 状态。测试后
  已卸载 fixture。
- 主机：Rootless `:app:assembleDebug` / `:app:lintDebug` 通过（0 errors，78 warnings）；
  hooks 全部通过，runtime 276 项断言，transport 19 项，诊断收集器 5 个测试。
- 模拟器 x86_64 构建不带原生隐藏库，因此不把该轮的 libc 实验钩子作为已验证项；
  `NativeHookProfiles` 的 ABI/API 拒绝逻辑由主机回归覆盖（arm64-v8a/api36 放行，
  arm64-v8a/api37 与 x86_64/api36 拒绝）。未进行 LSPatch 真机全链路或系统服务测试。
