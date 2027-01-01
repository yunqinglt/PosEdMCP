# PosEdMCP 1.2.1

普通版 `v1.2.1`，`versionCode = 32`，沿用 `dev.posedmcp` 包名与原签名，可覆盖升级
1.2.0。本版本对应 `master`；Rootless 对应 `v1.2.1-rootless`，在独立 Release 发布。

## Lua：指定目标进程

- `lua_exec` 和 `lua_clean_exec` 新增可选 `process`（别名 `peer`）：可传
  `module_status.bridgePeers` 的精确 `app:<package>:<pid>`，或该应用进程的纯数字 PID；
  `android` 框架进程用 `system`。
- 显式指定后只发给该进程；目标不在线、PID 已变化、跨包或格式错误会直接报错并列出
  在线进程，不会回退到兄弟进程，而且校验发生在确认提示之前。
- 成功结果增加 `process`，是实际执行的 peer。省略参数时保留旧的 any-peer 兼容路由，
  也回报实际落点，方便确认脚本有没有落错进程。

## 钩子卡片与选择模式

- 钩子条目采用 Material 3 Expressive 卡片，从上到下为：
  1. 描述（强调标题）和运行状态，总开关固定在右侧；
  2. 带色调的 Rule / Lua / Counter / Native 类型胶囊 + 等宽方法 Text；
  3. tonal “源码”固定在左、错误色 outlined “删除”固定在右。
- 源码按钮统一可查看：规则 JSON、Lua 脚本、Counter 只读定义或原生详情。
- 脚本和钩子选择模式不再每次点选都重新读库并重建整页。每行勾选框用本地映射即时切换，
  使用 260 ms 越界回弹缩放与行透明度过渡；快速连点只重启该行动画，关闭系统动画时立即到位。
  进入/退出选择继续使用非阻塞的异步数据读取和 ChangeBounds 过渡。

## 日志页

- 关于页新增日志 Icon FAB；点击打开独立的 `LogActivity`。
- 标题栏包含返回、标题、**清除所有日志**（二次确认）与**筛选**。
- 主视图包含搜索、MaterialDatePicker 日期选择/清除、数量摘要和日志卡片。
- 筛选支持：全部、仅计数器、仅其他钩子、仅错误。搜索匹配目标、进程、线程、参数、
  返回值/异常与目标方法；日期按本机时区的自然日过滤。
- 普通观察钩子、Lua/规则钩子与新的 Counter 记录共用持久化 `HookRecordStore`，在同一个
  列表与详情中显示。点击卡片可查看完整时间、进程、线程、序号、耗时、参数、返回值或异常，
  以及原始 JSON。
- 日志持久化有界（内存 1000 条、文件 256 KiB）；“清除所有”只清除保存的记录，不改动
  运行中的钩子，新调用仍会继续记录。

## Counter 计数器

- 新 MCP 工具 `hook_counter`，持久化类型 `body="counter"`，桥接操作为 `hook_counter`。
  既有 Hooks 页、持久化 HookMirror/bootstrap、HookDeploy、分享导入导出均支持该类型。
- 只读计数，**没有任何改写参数**：不替换返回值、不修改参数或字段、不跳过原方法。
- 每次调用记录：`kind="counter"`、触发时间 `ts`、线程、进程、参数、返回值或异常、
  耗时 `durationUs`、该进程内序号 `ordinal`；`hook_records` 同时给出不受内存环形缓冲
  上限影响的累计 `totalRecords`。序号/计数按进程生命周期统计，重启后会从新进程重新开始。

## 更新横幅刷新修复

- 修复关于页不提示新版本：此前把持久化的上次成功检查时间当 6 小时硬冷却，发布在检查
  之后发生时应用重新打开仍直接返回，不联网也不重绘；同一进程重新打开 Activity 也不
  触发检查，监听器注册还可能晚于首次后台检查。
- `UpdateChecker` 改为每进程单调度链；进程启动立即检查，`MainActivity.onResume` 在
  60 秒内存防抖后请求刷新，不再用持久化 `attempt_at` 抑制应用启动。成功检查才通知
  主线程并排 6 小时，失败 15 分钟重试；前台刷新替换待执行定时任务。
- Android17 真机用旧 `1.2.0 / code31` 与旧故障缓存复测：启动后立即写入
  `version=1.2.1` 和 APK/release URL，关于页实际显示“发现新版本 1.2.1 · 点击下载更新”。
  同一 PID 经 HOME 再打开后 `checked_at` 从 `1798800683001` 更新到
  `1798800766191`。安装含修复的当前版本后横幅正确消失。
- 新增 `UpdateCadence` 纯时间策略及 `UpdateCadenceRegression`，覆盖 60 秒防抖、6 小时
  成功间隔和 15 分钟失败重试；hooks 回归全部通过。两分支同步此修复。
- 本 Release 的 `v1.2.1` 标签和资产已重新构建覆盖早期 1.2.1 构建；版本号仍为
  `versionCode=32 / versionName=1.2.1`，不另增版本。

## 验证

- `:app:assembleDebug`、distribution 构建和 `:app:lintDebug` 通过；lint **0 errors**，
  76→79 为新增页面相关的非致命告警。
- 主机 hooks 回归全部通过：新增 Counter 的只读、参数/返回值、耗时、序号、ring 与累计计数
  断言；Lua 指定进程回归 44 项断言通过。
- 既有运行时策略回归 276 项、HTTP 传输 19 项、诊断收集器 5 个测试全部通过。
- Android 17 / PLZ110 真机：临时给 RikkaHub 的 `java.util.UUID#randomUUID` 注册 Counter，
  3 次调用得到记录 #1..#3、返回值不同、行为和返回值未被改写、totalRecords=3；日志页
  搜索 `UUID` 显示 3 条计数器卡片，详情及原始记录完整；关于页 FAB、筛选、搜索、日期选择、
  清除日期、源码弹窗以及脚本/钩子选择点选均验证。测试后已删除临时 Counter 并只剔除这
  3 条测试记录，没有清空用户历史。
- Android 16 / x86_64 模拟器（去原生库的 distribution-mode 测试构建）：写入隔离记录后
  同页显示 Hook/Error/Counter；清除确认后显示 0 条，持久文件为 0 字节。
- 重新构建的正式分发 `dist/PosEdMCP-1.2.1.apk`：22,863,865 字节，`versionCode=32`，
  `versionName=1.2.1`，Android Debug 证书 SHA-256 指纹
  `a91bdefe3ae18fb0db4d93494d9cd04e9923eaaf5c781ac5b816897248028a71`，仅 arm64-v8a；
  SHA-256 `838674C11A8D7283F64BE74D1D31BA81B61E6443C7E140C1DA1AB0E6B6312CF2`。
  DEX 中核对包含 `UpdateCadence`/`shouldRefreshForeground` 更新修复。
 发布包与本地构建输出逐字节一致；guard 模块仍为 1.0，ZIP SHA-256
  `C27740D67CE2E0E405C0F53C88BE105462C89B9D0A6CAF1B11914EFE87312BA6`。

本版本未改 Rootless/libsu 后端；两边非 Root 专属功能已同步。只发布 `master` 的普通版为
GitHub Latest，Rootless 在对应独立 Release 提供，二者同包名同签名不能并排安装。
