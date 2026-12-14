# PosEdMCP 1.1.12

| 版本 | 标签 | 安装包 |
| --- | --- | --- |
| 普通版 | `v1.1.12` | `PosEdMCP-1.1.12.apk` |
| Rootless | `v1.1.12-rootless` | `PosEdMCP-1.1.12-rootless.apk` |

两版的 `versionCode` 均为 27，沿用 1.1.11 的包名和签名，可覆盖升级。两版共用包名，按需选择一个 APK。

## 作用域应用启动兼容性

- 不再在每个作用域进程里 hook `Application.attach`。旧实现用这个钩子拿 Context 做早期凭据解析，
  加固应用会把意外钩子当成篡改并在首屏前杀掉进程。现在改为后台轮询
  `ActivityThread.currentActivityThread().getApplication()`（最多 1500 ms），拿到 Application 后再做
  Binder 引导；库内 Lua 钩子也等 Application 出现后再执行，桥连上后的普通下发链路不变。
- libxposed 后端在安装任何钩子前先预热 interceptor 与参数适配类，避免 ART 首次验证回调类时重入
  `ClassLoader.loadClass` 并被本模块的隐藏规则打断。
- `ClassLoader.loadClass` / `findLoadedClass` / class 资源查找只隐藏 `dev.posedmcp`、`dev.deploy`、
  `dev.display`；框架名不再从类查找入口隐藏，避免 LSPosed 懒加载模块类时被误伤。框架名仍由堆栈、
  PackageManager、运行中组件、`Class.forName`、maps 与文件入口隐藏。

## 内置隐藏增强

- 默认隐藏线程名、`Thread.getAllStackTraces`、`Thread/Throwable.getStackTrace`、
  `System.getenv/getProperty`，并过滤 `ActivityManager` 的运行中进程/服务/任务列表。
- 包与框架名单扩展到 KernelSU、APatch、Riru、Zygisk、Shamiko、LSPatch、SandHook、EdXposed、
  Dreamland 等管理器与组件；maps/文件规则同步到 `/data/adb/ksu*`、`/data/adb/ap*`、
  `/data/adb/modules/{zygisk,riru,shamiko}*` 等。
- PackageManager 对隐藏包返回符合契约的“不存在”语义：Info 类抛 `NameNotFoundException`、int 返回
  `-1`、数组返回空数组，避免检测器拿到 null 后自己 NPE。

## 修复

- 特殊设置关闭总开关时同步清掉 native 文件、扩展视图与原生 mount 的子开关，避免下次打开总开关时
  实验性 native 钩子悄悄复活。
- 多进程同时重挂钩子时 `system-hooks.json.tmp` 的并发 rename 失败不再刷屏，也不会在每次挂钩时重复
  写同一状态。
- system_server 的屏幕广播注册失败后按 5 秒退避重试，Android 15+ 早启动阶段的
  `IActivityManager` 为空不会再让屏幕事件整轮失效。

## 验证与已知限制

- 主机回归全部通过（runtime 74、package 23、dex/files 23、native 9/12/23/9、extended 43、
  environment 38、bootstrap 12）。
- 一加 PLR110 / Android 16 / LSPosed 1.10.2 实机：安装覆盖成功；酷安等已作用域应用在基础隐藏下正常
  启动，内置隐藏 25 个钩子 0 失败，两个进程都接入桥。
- **123 云盘仍会闪退**。实机分层测试确认：隐藏全关、甚至让模块对该包完全惰性（不建线程、不连桥、
  不装钩子）后，它仍在 2 秒内于匿名可执行页 SIGSEGV。这是爱加密对 LSPosed 注入/Root 的检测，
  不是本模块运行时代码或隐藏钩子能解决的。可选做法：把 123 云盘移出作用域；或在 LSPosed 打开
  「Xposed API 调用保护」，并用 Shamiko/隐藏应用列表遮住 Root 与框架管理器。
- 隐藏策略仍是实验性的；原生层直接读 maps、枚举文件和检查方法入口不受 Java 视图控制。
