# PosEdMCP 1.2.0

普通版 `v1.2.0`，`versionCode = 31`，沿用 `dev.posedmcp` 包名和原有签名，可覆盖升级
1.1.14。本版本对应 `master` 普通版；Rootless 版本在独立分支维护。

## 修复微信等作用域应用启动崩溃

- 修复 libxposed API 102 下安装 `Method.getModifiers` 钩子时，libxposed 自身的钩子安装
  路径再次进入拦截分发导致 512 帧递归栈溢出的问题。libxposed 后端不再安装这条反射位
  隐藏钩子，经典 Xposed 后端保留原行为。
- 两种 Hook 后端的回调执行期加入线程级重入旁路；内部隐藏回调调用被钩方法时直接执行原始
  实现，不再互相递归。`ScopeConcealment` 的内部旁路改为可嵌套计数，并修复栈过滤读取到
  被改写后的类名而漏删隐藏帧的问题。
- 原生文件/挂载实验钩子增加集中的 ABI × Android API 兼容配置。运行时读取设备主 ABI
  与 SDK：当前仅 `arm64-v8a/api36` 启用实验性 libc 钩子；`arm64-v8a/api37` 及其它未验证
  ABI/版本自动禁用并给出原因，设置页同步灰掉不支持的开关。修复了 Android 17 上
  `File.isDirectory → libc → libposednative.so` 的 SIGILL。

## 钩子跨进程协调与竞争修复

- 保存钩子库增加持久化 revision。`:bootstrap` 与桥接 `hook_sync` 发送带版本的完整
  已启用列表；子进程忽略旧快照、按新版本整组替换受管钩子，并能在同版本下修复丢失的受管
  钩子。`persist=false` 临时钩子不受清理。
- 主进程的连接回调、设置页开关与 MCP 钩子工具共用串行协调锁；`HookStore` 使用进程内
  共享锁，安装状态按进程记录并清理已断开进程的错误，修复并发保存丢条目和状态互相覆盖。
  保存定义后的 bootstrap 发布改走单线程队列，消除锁顺序反转。
- 本地 `HookRegistry` 串行安装/清除与旧回调卸载，被清除的回调不会在调用栈返回阶段继续
  改写应用行为；旧版模块进程保留逐条下发兼容路径。

## Material 3 Expressive 主题切换

- 移除主题切换前的全屏实色遮罩与动画结束后重建 Activity 的闪回。
- 切换前截取旧窗口；重建后以旧截图为上层，从主题按钮位置用圆形裁剪逐渐露出底层的真实
  新主题界面。采用 560 ms 强调减速曲线，支持系统关闭动画、异常回退和快照自动回收。

## 验证

- `:app:assembleDebug`、`:app:lintDebug` 通过；lint 0 error。发布包由
  `tools/release.sh` 以 `-Pposedmcp.distribution=true` 构建为 Debug 签名的分发包。
- 主机回归：钩子/脚本与库并发回归、运行时策略与原生匹配（276 项断言）、HTTP 传输
  （19 项断言）和诊断收集器单测全部通过。
- Android 16 / SDK 36 / PLR110 / LSPosed 1.10.2（classic hooks，arm64-v8a）：
  同一修复代码（升级版本号前的调试包）实测微信主进程、`:push`、`:appbrand0`、
  `:appbrand1` 四进程正常存活；`scope_status` 显示 25 个 Java 内置钩子、88 个包视图
  钩子（2 个设备未提供方法的预期警告）和 10 个原生文件钩子均安装成功，原生配置
  `arm64-v8a/api36` 为 active。最终 1.2.0 / versionCode 31 分发包也在此机安装验证：
  `moduleVersion=1.2.0`、25 个 Java 内置钩子 0 失败、微信四进程持续存活无 Fatal。
- Android 17 / SDK 37 / PLZ110 / LSPosed 2.2.2（libxposed API 102，arm64-v8a）：
  原实验性偏好保持 `true` 时微信主进程与 `:push` 正常启动并停留在登录页；`scope_status`
  显示 24 个 Java 内置钩子 0 失败，原生文件钩子因无已验证的 `arm64-v8a/api37` 配置
  自动禁用。关闭主隐藏开关时微信同样稳定，说明修复不依赖关闭功能。
- 所有真机测试均未重启设备；`system_server` 内已加载的旧模块实例需重启后才整体切换到
  新版本代码，新启动的普通应用进程立即使用新模块。
- 最终 1.2.0 包覆盖安装后，未重启的 LSPosed 1.10.2 仍可能把旧 APK 路径作为原生库
  加载路径返回给新进程；此时原生文件状态会显示旧 `base.apk` 不存在，这是测试路径缓存，
  不是 ABI/API 配置判定失败。重启后应重新读取当前 APK 路径。
