# PosEdMCP 1.1.14

| 版本 | 标签 | 安装包 |
| --- | --- | --- |
| 普通版 | `v1.1.14` | `PosEdMCP-1.1.14.apk` |
| Rootless | `v1.1.14-rootless` | `PosEdMCP-1.1.14-rootless.apk` |

两版的 `versionCode` 均为 30，沿用相同的包名和签名，可覆盖升级。两版共用包名，按需选择一个 APK。

## 脚本与钩子分享（导出 / 导入）

- 脚本页与钩子页支持长按条目进入多选：主 Navigation Bar 下沉，编辑药丸栏上浮，包含折叠的删除按钮和展开的导出按钮。
- 导出与导入都使用系统 ACTION：`ACTION_SEND` 分享 JSON 文本，`ACTION_OPEN_DOCUMENT` 选择要导入的文件。
- 两页标题最右侧提供导入按钮；导入结果会明确报告新增、跳过与逐项失败原因。
- 钩子页选择的是**具体钩子**而不是整个应用；导入的钩子默认关闭，由用户在钩子页确认后手动启用。
- 序列化格式 `posedmcp-share`（schema 1）包含生产版本信息（版本名/版本号/普通或 Rootless）、目标应用包名、版本名/版本号、Android SDK、内容 SHA-256 指纹与导出校验信息。导入时会校验格式、指纹、目标应用版本和 SDK，拒绝跨应用或跨版本不兼容的条目；内置特殊反制钩子不可导出或导入。

## 关于页更新检查

- 应用定期读取 GitHub Releases Atom 源；发现新版本时在作者栏目加入“发现新版本 x · 点击下载更新”提示，点击启用下载管理器的安装包下载。
- 普通版与 Rootless 自动各自匹配本版本的 release 标签与 APK 命名，不会互相串版；切换版本类型会清空另一版本的检查缓存。
- 抓取失败不会把下一次检查锁定 6 小时：约 15 分钟后重试，应用下次启动时也会重试。
- 没有新版本时点击仍打开 GitHub 仓库主页。
- 声明 `REQUEST_INSTALL_PACKAGES` 权限，更新包保存为 `Download/PosEdMCP-<版本>[-rootless].apk`。

## Lua 运行时与注入子进程

- 注入子进程里 `ActivityThread.getApplication()` 可能为 nil：`currentApplication()` 增加 `AppGlobals` 与系统 Context 创建包 Context 的兜底路径，使 `app.context()` 在子进程中仍可用。
- Lua 桥接修复：Java `byte[]` 以 Lua 二进制字符串表示并在反射调用时正确往返 `byte[]` 参数；`CharSequence` 返回值与参数不再被当作不可调用对象；`byte[]` 参数也接受 Lua 字节表。

## 验证

- 主机回归：`tests/run-hooks.ps1` 通过；新增 Lua 桥接回归测试验证 `String`、`CharSequence`、`byte[]`、字节表的反射往返。
- Android 16 模拟器（x86_64 无 native 构建）：
  - 脚本与钩子页长按进入多选、编辑药丸栏动画、导出 Share Sheet JSON 预览与指纹校验；
  - 导入有效文件新增条目；重复条目跳过；篡改指纹、目标应用版本不一致均正确报错；
  - 钩子页多选条目为具体钩子而非整个应用；导入钩子默认关闭；
  - 关于页真实抓取 GitHub Releases，普通版与 Rootless 分别选中 `v1.1.13` / `v1.1.13-rootless` 与对应 APK；
  - 更新下载实际落盘为 `Download/PosEdMCP-<版本>.apk`，无更新时仅显示仓库主页链接；
  - 删除所选脚本/钩子并确认生效。
- `:app:assembleDebug` 与 `:app:lintDebug` 通过；两版 1.1.14 / versionCode 30 APK 已构建到 `dist/`。
- 实机 PLR110 / Android 16 / LSPosed 1.10.2（普通版覆盖安装 1.1.13 → 1.1.14）：
  - 应用启动与服务运行正常，无障碍设置保留，桥接进程在线（含系统、QQ 多进程、小米健康多进程）；
  - 脚本页长按多选、导出 Share Sheet 预览完整 `posedmcp-share` JSON 正常；
  - 关于页正常显示 LSPosed 1.10.2 / classic hooks，真实抓取 GitHub Releases 成功（1.1.14 无更新）；
  - 在 `com.mi.health:pushservice` 子进程执行 `lua_exec`：`app.context()` 非空且能取到进程名，`byte[]` 往返为 Lua 字符串并可作为 `byte[]` 参数反射调用，`CharSequence` 参数调用正常；
  - 未重启设备：已在运行的旧进程（含 system_server）仍使用更新前加载的模块代码，新启动进程加载 1.1.14，重启后系统侧全部生效。

## 边界

- 模拟器包不含 native 库，LSPosed 注入、Deploy 与隐藏 native 钩子仍需真机验证。
- 子进程 `app.context()` 兜底返回的是包级 Context，不等同于应用的 Application 对象；应用自定义的 Application 单例仍需通过目标类自身的入口获取。
- 分享文件按目标应用版本与 Android SDK 精确匹配，升级目标应用或 Android 版本后旧分享会被拒绝，这是有意为之的兼容性保护。
