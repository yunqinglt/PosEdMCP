# 作用域隐藏策略（实验功能）

1.1.8 稳定版包含以下实验性策略。1.1.9 收紧原生开关、Dex 元数据和 maps 规则，增加按包名选择的扩展 Java 视图，详见 [DEX 调查](DEX_COMPATIBILITY_1.1.9.md)与[兼容性调查及局域网访问](COMPATIBILITY_AND_LAN.md)。策略仍有第三方应用兼容问题，以下检查只证明列明入口与控制例的行为；可在特殊设置中关闭。

在「更多信息 → 特殊设置」中统一开启或关闭。只对模块作用域内的第三方应用安装，
不进入系统应用或 system_server；内置钩子独立于普通钩子库。保存后重新打开目标应用。

后续的 PATH、Java 属性、proc 挂载、Runtime.exec 和独立原生 mount 开关见 [环境与挂载](ENVIRONMENT_CONCEALMENT.md)。

## 包名范围与权限

使用精确包名，不按包含关系匹配，始终保留目标包自身：

- PosEdMCP、Display、Deploy：`dev.posedmcp`、`dev.display`、`dev.deploy`。
- Xposed/LSPosed/EdXposed/Dreamland 管理器：`de.robv.android.xposed.installer`、
  `org.lsposed.manager`、`org.lsposed.lspd`、`org.meowcat.edxposed.manager`、
  `com.solohsu.android.edxp.manager`、`top.canyie.dreamland.manager`、`io.github.libxposed.manager`。
- Magisk 管理器：`com.topjohnwu.magisk`、`io.github.vvb2060.magisk`。

不撤销或伪造 `QUERY_ALL_PACKAGES` 及厂商安装列表权限，不用 null 替换 Context 的 PackageManager。
过滤具体 PackageManager 实现的返回值，并处理厂商 Context 返回的覆盖实现。
权限已获准时同样过滤选定包；其他包沿用原平台可见性与原异常。
模块自己的调用保留访问通道，应用仍能查询自身。

## ApplistDetector 路径对照

研究来源：[Dr-TSNG/ApplistDetector，固定提交 9145ff5](https://github.com/Dr-TSNG/ApplistDetector/tree/9145ff503ea298b7491c5f56aed4bbd5fd81ad06/library/src/main)。
按其实际使用的入口补充通用过滤，没有修改检测器结果或依赖检测器包名。

| 检测入口 | 本轮处理 |
| --- | --- |
| getInstalledPackages / getInstalledApplications | 在真实列表中移除选定包，保留其他条目及对象；不修改原缓存列表 |
| queryIntentActivities / XposedModules 元数据扫描 | 过滤选定包的 ResolveInfo；同样处理 service/provider/receiver 查询 |
| getPackageInfo / getApplicationInfo / getPackageUid / getInstallSourceInfo | 对选定包使用相应的不存在语义；launch/resolve 返回空，availability 返回 false |
| getPackagesForUid / getNameForUid | 过滤反查结果，保留 UID 中其他可见包 |
| 隐藏 IPackageManager 代理 | 处理 List、String[] 与 ParceledListSlice，覆盖绕开 Context 的 Java 代理访问 |
| Runtime.exec / ProcessBuilder 的 pm list packages、cmd package list packages | 过滤该子进程的 stdout，支持 -f/-U；保留进程生命周期、stderr、退出码与原命令 |
| libc access/faccessat/stat/lstat/fstat/fstatat/open/openat/opendir | 选定包的私有及 Android data/media/obb 目录探测返回 ENOENT |
| libc 导出的 syscall 包装函数 | arm64 寄存器透传，仅拦截相关文件探测编号，保留其他系统调用 |

命令规则只识别普通包列表命令与简单 `sh -c`，不改写命令、不提权，不解析任意管道或复合 shell。
stdout 按行过滤、保留 CRLF/EOF 和非 package 行，单行缓冲上限 64 KiB。
原生规则保留其他路径和目标自身；处理目录 fd 相对路径与词法 `.`/`..`，不会调用 realpath 暴露文件存在性。
原生 hook 必须由框架提供；1.1.9 需独立开启「原生文件隐藏（实验）」，默认关闭，已知中国移动冲突会跳过。实际安装数、失败数及命中数由 `scope_status.builtins.files` 报告。

## maps 与堆栈

- 原有跟踪 maps reader 的规则增加大小写不敏感的 `XposedBridge.jar`，不改普通文本 Reader。
- `StackTraceElement.getClassName/getMethodName/getFileName/toString` 成组改写模块和框架痕迹。
  字符串表示保留原行号/原生行号语义，普通应用堆栈不变。
- 堆栈名单加入 `com.android.internal.os.ZygoteInit` 及其内部类；不把这些平台类加入 ClassLoader 禁止名单。
- `Method.getModifiers` 仍仅隐藏已挂钩 Java 方法的合成 native 位，保留真实 JNI 方法。

## DexPathList 与框架文件

`getDeclaredField/getDeclaredFields` 属于 `Class`，保留原字段与异常，不制造 NoSuchFieldException。
读取 `dalvik.system.DexPathList` 的 dexElements、nativeLibraryDirectories、systemNativeLibraryDirectories、
nativeLibraryPathElements 时，用 `Field.get` 返回过滤后的视图：只移除 PosEdMCP/明确框架路径，
保留数组组件类型和普通条目。原数组、原列表和元素对象均不修改；未知厂商元素结构原样返回。

File 与 native 文件入口共享明确的框架文件名单：
`/system/framework/XposedBridge.jar`、`/system/xposed.prop`、`/system/lib{,64}/libxposed_art.so`、
`/system/bin/app_process{,32,64}_xposed`。按 Android 的大小写与完整路径匹配，归一化 `.`/`..`，
不会按文件名包含 Xposed 就过滤普通应用文件。

这里的重定向采用「不存在」语义，不创建替身文件：exists/isFile/isDirectory/访问检查为 false，
length/lastModified 为 0，打开为 FileNotFoundException/native ENOENT，Java File 的目录列表移除对应条目。
元数据回调保留已有异常与 Java 模块内部访问，普通 framework.jar 不受规则影响。

真机对照：反射字段始终存在，开启后返回视图 1 项、关闭后 2 项，Unsafe 控制读取的缓存一直为 2 项。
1.1.8 验证时 dex 路径钩子 3 个、Java 文件钩子 16 个均安装 0 失败；1.1.9 移除两个无必要的字段查询钩子，仅保留 Field.get。系统本身没有桥接 JAR，
其 exists=false 不能单独当作本模块成功隐藏的证据；主机使用存在的模拟结果验证回调，原生命中计数也递增。

## 本轮未发布改动（2026-12-13）

针对 OnePlus 15 / ColorOS 17 / LSPosed 2.2.2 的反馈，先做了两件不扩大能力面的事：

- **不再 hook `Application.attach`。** 每个作用域进程此前都会在启动最早期装一个钩子来拿 Context；
  加固应用（如爱加密）会把意外钩子当成篡改并杀掉进程。现改为后台轮询
  `ActivityThread.currentActivityThread().getApplication()`（最多 1500 ms），拿到 Context 后再做
  Binder 引导；库内 Lua 钩子也改为等 Application 出现后再执行，避免 `app.context()` 失败一次就被
  标记为已装载。桥连上后的普通下发链路不变。
- **类查找隐藏只覆盖 `dev.posedmcp` / `dev.deploy` / `dev.display`。** `ClassLoader.loadClass`、
  `findLoadedClass` 与 class 资源查找不再隐藏框架名，避免 LSPosed 自己懒加载模块类时被本模块的
  规则打断（表现为宿主进程链接期崩溃）。框架名仍由堆栈、PackageManager、运行中进程/服务/任务、
  `Class.forName(String,boolean,ClassLoader)`、maps 与文件入口隐藏。
- **libxposed 后端补适配类预热**：安装任何钩子前先初始化 interceptor 与 `Params`，避免 ART 首次
  验证回调类时重入 `loadClass` 并触发上面的隐藏规则。
- 默认隐藏扩展到线程名、`Thread.getAllStackTraces`、`Thread/Throwable.getStackTrace`、
  `System.getenv/getProperty`，并过滤 `ActivityManager` 的运行中进程/服务/任务列表。
- 包/框架名单新增 KernelSU、APatch、Riru、Zygisk、Shamiko、LSPatch、SandHook 等管理器与组件；
  maps/文件规则同步到 `/data/adb/ksu*`、`/data/adb/ap*`、`/data/adb/modules/{zygisk,riru,shamiko}*`。
- 修复特殊设置里总开关关闭后子开关仍保留旧值的问题：关闭总开关会同时清掉 native 文件、扩展视图与
  原生 mount 的保存值，避免下次重新打开总开关时实验性 native 钩子悄悄复活。
- 修复多进程同时重挂钩子时 `system-hooks.json.tmp` 并发 rename 失败造成的日志风暴。

边界不变：爱加密等加固应用的原生层可直接读 maps、枚举文件与检查方法入口，Java 层看不到的痕迹
（LSPosed 自身的 `liblspd.so`、`XposedBridge.jar`、KSU 的 `/data/adb`）仍可能被它看到。遇到
123 云盘这类应用，除本模块的 Java 隐藏外，还需在 LSPosed 打开「Xposed API 调用保护」，并让
Shamiko / 隐藏应用列表把 Root 与框架管理器一并遮住；这不是本模块单独能保证的。

## 验证与边界


主机执行生产回调与流过滤：包名边界、UID 混合结果、Binder slice 副本、原权限异常、
开关、命令输出的字节/EOF、连续 maps 行、堆栈 Getter 和路径归一化均有回归。
`tests/run-runtime.ps1` 当前共通过 213 项断言；`tests/run-hooks.ps1` 的现有脚本回归通过。以下设备计数为 1.1.8 的验证记录，新版本以兼容性文档为准。
最终 APK 的 assembleDebug、lintDebug 与签名校验完成，lint 为 0 error；私有框架入口仍有预期警告。

Android 16 / LSPosed 1.10.2：测试应用持有 QUERY_ALL_PACKAGES，PackageManager 及其缓存对象未替换，
自身仍可见。关闭时可以查到 PosEdMCP/Deploy 的单包信息、安装来源、启动入口、Intent 查询及 UID 反查，
开启后这些入口不再返回它们；反射访问框架 IPackageManager 代理同样执行过滤。
此 ROM 的普通安装列表在关闭策略时已经只返回测试应用自身，不能把该平台现象当作本模块的过滤效果。
pm/cmd 命令控制例正常退出并保留自身条目；其关闭基线也未包含选定包，移除逻辑另由主机字节流回归验证。
原生 10 个入口安装 0 失败，选定路径探测命中计数递增，自身目录访问及非文件 getpid 调用正常。
关闭基线中私有目录探测本已返回 ENOENT，因此不把 errno 本身作为隐藏成功的唯一证据。
原生 mmap 的桥接 JAR 控制行在 Java reader 中被移除；关闭后可读回。ZygoteInit 类始终可正常加载。
最终装机版本核对了 `Handler.java:42` 的行号表示，Java 策略 12 个、包查询 87 个、原生 10 个钩子均为 0 安装失败。
测试结束恢复了原测试 APK、原作用域策略和无障碍设置，启动标识前后相同。

这不保证整个检测器全部通过：其 native Xposed 引擎检测、工作资料/多开检测，以及未选定应用的
行为不属于上述包列表规则。原生 inline SVC、外部独立可执行文件/直接 Binder transact、
APK 离线扫描、原生目录枚举、Unsafe 直接字段读取、其他 maps 读取路径、已缓存结果与厂商私有接口仍可能绕过对应入口。
本轮未重新加载系统进程、未重启设备，API 102 的原生通道仍需相应设备验证。
