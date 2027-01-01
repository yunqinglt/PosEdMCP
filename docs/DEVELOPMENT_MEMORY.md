# PosEdMCP 开发记忆

更新：2027-01-01。用户长期使用反馈，后续开发需延续。

## 2027-01-01：覆盖发布 v1.2.1（纳入更新横幅修复）

- 用户明确要求推送提交并覆盖发布当前的 v1.2.1。普通版 `master` 从 release 提交
  `3f87fb5` 前进到修复提交 `4060378`；Rootless 从 `afa97d6` 前进到 `ca045e9`。
  保留 versionCode32 / 1.2.1 与 1.2.1-rootless，不升到新版本号，因为这是同一版本覆盖发布。
- 重新用 `tools/release.sh` 构建并替换两份资产；DEX 中确认存在 `UpdateCadence` /
  `shouldRefreshForeground`。新普通版 APK 22,863,865 字节，SHA-256
  `838674C11A8D7283F64BE74D1D31BA81B61E6443C7E140C1DA1AB0E6B6312CF2`；
  新 Rootless APK 23,122,235 字节，SHA-256
  `A444D7B9AB6BABD19D0092DBD9A67CF83E68C2DF055D1AE4DFE7FFE232652429`。
  两者仍 code32、仅 arm64-v8a、Android Debug 证书指纹
  `a91bdefe3ae18fb0db4d93494d9cd04e9923eaaf5c781ac5b816897248028a71`。
  guard 不变：1.0，SHA-256 `C27740D67CE2E0E405C0F53C88BE105462C89B9D0A6CAF1B11914EFE87312BA6`。
- 两分支 `RELEASE_1.2.1.md` 均已更新新哈希与横幅修复说明；旧提交/资产由新提交/同标签
  覆盖。随后推送分支、把已存在的两个 annotated tag 移到各自新 HEAD（用 lease 保护），
  `gh release upload --clobber` 更新资产及说明，重新下载复算哈希，普通版维持 Latest。
- 本轮发布时 `adb devices` 未列出手机，故未把这次重新打包的正式资产重新安装到手机；
  上一轮手机保留的是同源本地修复版 1.2.1/code32，功能代码相同。未请求重装不重连设备。

## 2027-01-01：修复关于页不提示更新版本

- 用户故意离线以验证 1.2.1 发布的更新横幅，重新打开关于页仍无提示。真机
  `updater.xml` 证实：上次成功检查是 17:37（当时最新仍是 1.2.0，缓存正确为无更新），
  1.2.1 到 18:40/18:41 才发布；`check()` 却把已持久化的 `attempt_at` 当 6 小时门禁，
  直接 `return true` 既不联网也不触发回调。另有两个时序问题：同一进程存活时重新打开
  Activity 不重新安排检查；`start()` 先于 `setListener()`，快速完成的回调可能丢失。
- `UpdateChecker` 改为每进程一条 `ScheduledFuture` 链：`Application.onCreate` 首次立即
  检查；`MainActivity.onResume` 调 `UpdateChecker.refresh`，取消尚未到期的下一次检查并
  立刻刷新。前台刷新只认本进程 `elapsedRealtime` 的 60 秒防抖，不再读取持久化
  `attempt_at` 作为跳过条件；应用新进程启动必定联网。
- 成功检查（无论有无新版本）后才在主线程通知监听器并重新排 6 小时；失败不写成功缓存，
  15 分钟重试，被前台 refresh 接管时替换旧截止时间而不会并行堆任务。监听器新增按 token
  清除，避免 Activity 重建时旧实例误清新回调。`attempt_at`/`checked_at` 仍写入供诊断。
- 新增无 Android 依赖的 `UpdateCadence` 时间策略（6 小时成功间隔、15 分钟失败重试、
  60 秒前台防抖），`UpdateCadenceRegression` 覆盖边界并与 hooks 一道通过。
- Android17 / PLZ110 真机复现并验证：
  * 旧版 1.2.0 / code31 保留故障缓存 17:37、无 version：安装带修复的旧版本号候选，
    启动后缓存变为 current `attempt_at=1798800601959`、`checked_at=1798800607430`、
    `version=1.2.1` 及正确 APK/release URL；关于页真实显示“发现新版本 1.2.1 · 点击下载更新”。
  * 同一进程 PID 8105，HOME 后重新打开（HOT，>60s）缓存 checked_at 从
    `1798800683001` 更新到 `1798800766191`，验证 onResume 刷新，不依赖进程重启。
  * 最后安装本分支本地修复版（versionCode32/versionName1.2.1、distribution-mode、无Debug
    徽标）；当前已是最新，缓存移除 version/apk_url/release_url，关于页不再显示更新横幅。
  * 无障碍服务已恢复；没有改 GitHub v1.2.1 的发布资产，也没有为本地修复推进版本。

## 2027-01-01：v1.2.1 正式发布

- 用户明确授权本轮推送远程并发布 `v1.2.1`，两边同时发行。普通版升级为
  `versionName=1.2.1 / versionCode=32`，Rootless 为 `1.2.1-rootless / 32`。
  发布内容为 Lua 目标进程、钩子卡片与选择动画、日志页、只读 Counter。
- `tools/release.sh` 正式产物：普通版 `dist/PosEdMCP-1.2.1.apk` 22,863,865 字节，
  SHA-256 `706C2CDC15EADC8572F1EFB13EB44094022DE9358C5EDF33A037A6667A0EBE67`；
  Rootless 在其工作树 `dist/PosEdMCP-1.2.1-rootless.apk` 22,901,228 字节，
  SHA-256 `C3D89A8561BE24B63509EA67CDB1BCB196AE8595087BA9BFDD4DE238E9B92FE3`。
  两者均 code32、仅 arm64-v8a、沿用 Android Debug 证书，dist 拷贝与本分支构建输出一致。
  guard 仍为 `posedmcp-guard-1.0.zip`，SHA-256
  `C27740D67CE2E0E405C0F53C88BE105462C89B9D0A6CAF1B11914EFE87312BA6`。
- 发布说明 [RELEASE_1.2.1.md](RELEASE_1.2.1.md) 记录功能、验证、限制与哈希；本轮发布
  提交推送两个分支及标签，以 GitHub 下载资产复算哈希，并把普通版重新设为 Latest。
- 真机/模拟器验证为版本号提升前同源代码：Android17 PLZ110 的临时 Counter 实测、
  日志页/卡片/选择交互；Android16 x86_64 模拟器清空日志与 Rootless 新页面/标签。
  正式 APK 做版本、ABI、签名和哈希核对；如手机重新连接则再把正式 1.2.1 覆盖安装确认。

## 2027-01-01：分支、提交与发布约定更新

- 用户明确：每轮任务完成后可以本地提交并写清楚关键改动，但**没有用户主动要求不得推送远程**。
- **只有获准推送远程提交并发布 Release 时才推进版本号**；平时功能提交不升 versionCode/Name。
- 没有特殊要求或功能不涉及 Root 专属差异时，默认同时在 `master` 与 `rootless` 两边实现
  相同功能（允许适配各自后端），并且获准发布时默认同时发行普通版与 Rootless 两种安装包。
- 本轮据此在两个分支都本地提交；上一轮只提交 master 的 Lua 目标进程选择也补入 rootless，
  暂不改版本、不推送、不发布。

## 2027-01-01：钩子卡片、选择动画、日志页与只读 Counter

- 用户要求钩子条目从上到下重构为“描述 + 总开关 / 钩子类型 + 方法 Text / 源码固定在左、
  删除固定在右”，采用 Material 3 Expressive。`hookBlock` 改为嵌套 `MaterialCardView`：
  描述用 TitleMedium Emphasized、状态随其下、右侧 MaterialSwitch；第二行是
  Rule/Lua/Counter/Native 色调胶囊与方法等宽文本；底部 tonal “源码”和 outlined 错误色
  “删除”用权重间隔分居两端。源码/规则 JSON、Counter 定义和原生详情都从该按钮查看。
- 脚本和钩子选择模式点选不再调用 `renderScripts`/`renderHooks` 重建整页（每次重读存储、
  异步回填并重置滚动位置）。当前页面的 `MaterialCheckBox` 以 id 注册到进程内映射，
  点选只切换集合并在主线程更新该勾选框的缩放/透明度和行透明度，260 ms 越界回弹；
  关闭动画时立即到位。快速连点只重启动画。进入选择模式的首次布局仍异步加载，
  重排时用 ChangeBounds 过渡；退出选择即可恢复新布局。实测旧选择模式和多次点选正常。
- 关于页新增圆形 Icon FAB（日志图标，contentDescription “打开日志”），仅关于页显示。
  新增 `LogActivity`，清单注册非导出。编辑栏含返回、标题、“清除所有日志”（确认后删）
  与筛选图标；正文含 TextInput 搜索、MaterialDatePicker 日期按钮与“清除日期”、
  数量摘要、RecyclerView 日志卡片与完整详情对话框。筛选为全部/仅计数器/仅其他钩子/
  仅错误；搜索匹配目标、来源、线程、参数、返回/异常；日期用本地时区自然日。
- `HookRecordStore` 改为进程内共享 `of(ctx)`，供桥接写入与日志页读取；增加有界 `all()`、
  `changeVersion()` 与 `clear()`。清理用 generation 阻止 clear 前排队的旧写入复活文件；
  Activity 每 700 ms 只在版本变化时刷新。旧普通观察钩子记录也进入同一页面。
- **实际命名以用户更正为准：Counter / 计数器，不是 Timer。**新增 `SavedHook.BODY_COUNTER
  = "counter"`、`HookRegistry.installCounter`（无可写规则/body，Rule 仅 observe），
  `hook_counter` MCP 工具与桥接 op，AppHost/SystemHooks 注册，HookLibraryLoader 和旧进程
  兼容 HookDeploy 都走专门计数安装。保存/分享/导入都接受 counter 类型；没有任何可改写
  的 return/set 参数。每条成功调用新增通用 `durationUs`、`ordinal` 与 `kind`；
  Counter 记录 `kind=counter`，序号按进程内该 hook 单调递增，`summary.totalRecords`
  是不受 200 条内存环形上限影响的累计次数；行为始终不改写。
- 主机回归新增只读 Counter：5 次调用不改变 before/after 的值，返回记录 kind、参数、
  返回值、时间、耗时、ordinal 1..5，环形只留 2 条但 totalRecords=5；整套 hooks 通过。
- Android17 真机实测 RikkaHub 临时 Counter 挂 `java.util.UUID#randomUUID`：MCP
  `hook_counter` 1 个进程 hooked，3 次 `invoke_method` 得到记录 #1..#3（返回值和耗时
  不同，totalRecords=3，不改行为）；日志页搜 `UUID` 显示 3 条“计数器”卡片，详情含
  时间/进程/线程/序号/耗时/参数/返回值/原始记录；About FAB、筛选仅计数器空态、搜索、
  日期选择与清除日期、源码弹窗、钩子/脚本选择点选均真机验证。测试后已用 `hook_clear`
  删除临时 Counter 定义（目标进程已停止，无 live hook），并从持久日志中只剔除这 3 条
  测试记录，未清用户历史；最终无残留临时钩子。
- Android16 / SDK36 / x86_64 模拟器（distribution=true 测试构建）：写入 4 条隔离夹具日志，
  页面按新到旧同时显示 Hook、Error、Counter；点击清除所有出现二次确认，确认后显示
  `Showing 0 of 0 records` / “No logs yet”，私有目录 `hook-records.jsonl` 为 0 字节。
  最终主机 lint `0 errors, 79 warnings`，runtime 276、transport 19、collector 5、
  hooks（含新 Counter）全通过；Debug 与 distribution 构建均通过。

## 2026-12-31：lua_exec / lua_clean_exec 指定目标进程

- 手机端模型在最新 RikkaHub 导出
  `/sdcard/Download/rikkahub-chat-export-20261231-013549-delta.zip` 中报告：
  `lua_exec` 需要微信主进程，却反复落到 `:appbrand0`，只能用 `hook_lua` 绕开。
  源码核实 `Capabilities.appCall` → `BridgeServer.requestAnyProcess` 遍历
  `ConcurrentHashMap` 的 live peers，既未指定进程，也没在结果里说明落点；多个
  进程时落点不可控。这不是微信独有，所有多进程作用域应用均受影响。
- `lua_exec` / `lua_clean_exec` 新增可选 `process`（兼容别名 `peer`）：可填
  `module_status.bridgePeers` 的精确 `app:<package>:<pid>`（或 `"system"`），
  也可填纯数字 PID 字符串，服务端规范化为本包精确 key。`PeerSelection` 校验归属与
  在线状态；显式目标缺失/被关闭会报错并列出 live peers，**不尝试兄弟进程**。
  `BridgeServer.requestRouted` 返回实际 peer；两个工具的成功结果均带
  `process`，确认提示也会显示选中的 key。未传 `process` 保留旧 any-peer 兼容，
  但结果同样回报实际执行的 peer。
- 已安装候选到 Android17 / PLZ110（未重启）：微信同包 5 个 live peers。
  `lua_exec process=app:com.tencent.mm:27373` 读取 `/proc/self/cmdline` 返回
  `com.tencent.mm`；numeric `27339` 返回 `com.tencent.mm:push`；
  `lua_clean_exec 29267` 返回 `com.tencent.mm:appbrand0`、`hooksBypassed=true`；
  省略 process 此次自动落到 `app:com.tencent.mm:29275` 且结果 `process` 与脚本
  读到的 `com.tencent.mm:appbrand1` 一致。无效精确 key、跨包 key、非数字后缀均直接
  返回可读错误，不执行脚本、不弹确认。保存的 RikkaHub 导出脚本未改动。
- 主机回归 `run-hooks.ps1` 新增 `PeerSelectionRegression` 44 项断言，全部通过；
  Debug 与 distribution 构建通过，lint `0 errors, 76 warnings`；runtime 276 项、
  transport 19 项、诊断收集器 5 个测试通过。手机最后安装的是本地
  `-Pposedmcp.distribution=true` 候选（`versionCode=31 / 1.2.0`、无 Debug 徽标），
  仅用于验证，不覆盖 `dist/PosEdMCP-1.2.0.apk`；发布资产哈希未变。本次仅本地提交，
  不推送、不发布、不升版本号。

## 2026-12-30：v1.2.0 Android 16 发布验证

- 发布版本升级为 `1.2.0 / versionCode 31`，普通版；Rootless 独立分支本次未改。
  `tools/release.sh` 以 distribution 模式构建，产物 `dist/PosEdMCP-1.2.0.apk`
  （SHA-256 `C7BA638203C61B38DD36A15D989C9C1FEBD36B87A7A18A1857C1B6F078D6AFE3`）
  与 `dist/posedmcp-guard-1.0.zip`（模块版本仍 1.0）。
- Android 16 / SDK36 / PLR110 / LSPosed 1.10.2 classic / arm64-v8a：
  安装修复候选后，微信主进程、`:push`、`:appbrand0`、`:appbrand1` 均存活；
  `scope_status` 显示 Java 内置 25 个 0 失败、包视图 88 个（2 个 ROM 缺方法警告）、
  `arm64-v8a/api36` 原生文件钩子 `active=1 installed=10 failed=0`，WeChat 有四个 bridge peer。
- 最终 1.2.0 包 `adb install -r` 后 `moduleVersion=1.2.0`、classic 25 个 0 失败，
  微信四进程正常存活，无新的 Fatal；最终包签名仍为原 Android Debug 证书。因为未重启，
  classic LSPosed 给新进程的 `startupParam.modulePath` 仍是安装前的旧 APK 路径，
  NativeRuntime 在最终包上会先报旧路径 dlopen 不存在；同一份源码在路径刷新后的 Android16
  候选中已验证原生 10 个钩子正常安装。此路径缓存只能靠重启刷新，本轮不重启。
- 主机最终回归：Debug/lint 0 errors、hooks 套件通过、runtime 276 断言、transport 19、
  诊断收集器 5。测试后恢复 Android16 无障碍服务绑定与原策略值；本轮代码合并为 1.2.0
  本地提交，原未跟踪设计文档不纳入提交。

## 2026-12-30：Android 17 / PLZ110 微信作用域崩溃修复

- 设备端报告 `Download/PosEdMCP_微信崩溃分析报告.md` 定位到作用域启动阶段
  `ScopeConcealment` / `LibXposedHookApi` 的栈溢出。对照源码与真机复现后确认：
  libxposed API 102 在安装任意 hook 时调用 `Method.getModifiers()`；一旦
  `ScopeConcealment` 安装了 `Method.getModifiers` 钩子，后续 `framework.hook()`
  又进入同一拦截分发链，512 帧后栈溢出。仅给回调做 bypass 不够，因为递归发生在
  安装器调用目标方法时。libxposed 后端不再安装该反射位隐藏钩子（经典 Xposed 保留）。
- 结构性防护：`HookReentry` 以线程深度包住两种后端的回调体；回调内调用任何被钩方法
  直接 `proceed`，不再次进入回调（原始方法执行期间仍允许其他钩子正常观察）。
  该类在首次安装 hook 前预热，避免自己的类初始化反过来经过已安装的钩子。
  `ScopeConcealment` 的 BYPASS 改为可嵌套计数，`filterTrace` 读取原始类名时也进入内部视图；
  `HookVisibility.note` 查询修改符时走内部视图；并补上系统 `StackTraceElement` 的
  `getClassName` 不再把隐藏帧改写成 Handler 后导致过滤失效。
- 去掉该钩子后又复现了第二个独立崩溃：原偏好里 `concealment_native_files=true`，
  Android 17 上 `File.isDirectory → libc → libposednative.so` 触发 SIGILL。
  `NativeHookProfiles` 按设备主 ABI + Android API 级别选择已验证配置，目前仅
  `arm64-v8a/api36` 允许实验钩子；`arm64-v8a/api37`、x86_64、32 位或其他未验证
  API 均 fail-closed。`scope_status` 会报 profile 与具体原因；设置页按当前设备配置
  关闭并灰掉不支持的实验开关，旧偏好里的 `true` 不会再加载原生 trampoline。
  以后适配新系统只需在真机验证后把该 ABI/API 组合加入配置表。
- 真机 Debug 验证（PLZ110，Android 17，LSPosed 2.2.2 / libxposed API102）：
  1.1.14 debug APK 保留原签名 `adb install -r`；原策略先备份再恢复，最终应用重写
  XML 换行后策略字段值仍与原文件逐项一致。关闭隐藏（concealment=false）时主进程与
  `:push` 存活 15 秒且无 Fatal；恢复原策略并启用 Java 隐藏后连续 3 次冷启动均存活，
  MCP `module_status` 同时看到两个 WeChat peer，`scope_status` 报 builtins 24 hooks
  0 failed、package 88 注册/2 个设备未提供方法的预期警告、native files requested=true
  enabled=false。未重启手机；system_server 仍是安装前已加载的旧模块实例。

## 2026-12-30：钩子库跨进程协调与明暗主题扩散

- 钩子保存库仍是主进程唯一权威，但每次定义修改都推进持久化 revision。
  `:bootstrap` 快照和桥接 `hook_sync` 都携带完整已启用列表与 revision；
  子进程 `HookRegistry.applyLibrary` 忽略旧 revision，新 revision 作为一组替换受管钩子，
  缺失的受管钩子（例如被本进程临时 clear）会在同 revision 重连时修复。
  `persist=false` 的临时钩子无 owner，不被库同步清掉。
- `HookStore` 改为进程内单例锁；安装状态按 peer 记录失败，不再让其他进程的成功覆盖。
  保存定义后的 bootstrap 发布改走单线程队列，避免 store → bootstrap 与
  bootstrap → store 的锁顺序反转。主进程 peer-ready、UI 开关与 MCP 钩子工具共用
  `HookDeploy.MUTATION_LOCK`，防止连接插进“已下发/已保存/已删除”之间。
- 本地 `HookRegistry` 用一把锁串行 install/clear 和卸载旧回调；回调持有 active 标记，
  clear 后已在栈上的旧回调不能继续改写参数/结果。对旧模块进程保留原逐条下发兼容路径。
- 主题切换不再放全屏实色遮罩。PixelCopy 先截当前窗口，AppCompat 重建后再覆盖旧画面，
  用 `Canvas.clipOutPath` 在旧截图上从主题按钮开出圆孔，让新主题内容向外扩散；
  使用 M3 emphasized-decelerate 曲线，时长 560 ms。动画结束后直接是最终界面，不闪回。
  无动画时直接切换；快照超过 3 秒或应用不再活跃时回收而不播。
- 验证：主机 `run-hooks.ps1` 新增并发/版本/HookStore 回归与 5 项几何断言；
  Android 36 x86_64 模拟器慢放检查了深色→浅色中间帧（旧截图在圆外、真实新主题在圆内）。
  未验证真机 LSPosed 多进程场景；hook_sync 经主机策略回归与编译检查。

## 2026-12-15：1.1.14（versionCode 30）——分享导入导出、更新检查与 Lua 桥接

- 脚本/钩子页支持长按条目进入多选（主 Navigation Bar 下沉、药丸编辑栏上浮），
  通过 ACTION_SEND 导出 JSON、ACTION_OPEN_DOCUMENT 导入，标题右侧提供导入按钮。
- `posedmcp-share` schema 1 序列化包含 producer 版本、目标应用包名/版本/SDK、
  SHA-256 指纹；导入校验指纹与目标版本，钩子按具体条目多选，导入后默认关闭。
- 关于页作者栏目定期抓取 GitHub Releases Atom 源，普通/Rootless 自动匹配各自标签与
  APK 命名；有更新点击下载安装包（显式落到 `Download/PosEdMCP-<版本>[-rootless].apk`），
  无更新仍打开仓库主页；切换版本类型重置更新缓存。新增 `REQUEST_INSTALL_PACKAGES`。
- 修复可选中目标文本吞掉长按的问题（`emphasizedText` 不再可选择）。
- Lua 桥接：Java `byte[]` 映射为 Lua 二进制字符串并与 Lua 字节表互转；
  `CharSequence` 显式转换；注入子进程 `currentApplication()` 增加 `AppGlobals`
  与系统 Context 创建包 Context 兜底。
- 模拟器全套验证通过，主机回归与 lint 通过，两版 APK 已构建到 `dist/`。
- 实机 PLR110 / Android 16 / LSPosed 1.10.2 覆盖安装 1.1.14 验证：服务与钩子恢复、脚本多选与导出、
  关于页真实更新检查（无更新）、`com.mi.health:pushservice` 子进程 `app.context()` 非空及
  `byte[]`/`CharSequence` 反射往返均通过；未重启设备，旧进程仍运行旧模块代码。
- 更新检查失败后不再写 6 小时冷却：改为约 15 分钟后重试，下次启动也会立即重试。

## 2026-12-14：1.1.13 热更新（versionCode 29）——钩子页切页卡顿

- 根因是 1.1.13 在 `onPageSelected` 里同步 `renderHooks()`：94 个钩子在主线程重建全部卡片，
  且循环里 `store.forPackage()` 每包都重读整份偏好、反复做 PackageManager 查询。
- 改为后台 `pageIo` 读取数据（钩子库、原生活动、HookGuard 状态、应用标签），主线程只按模型建视图；
  内容签名相同则跳过重建；钩子详情用 `drawerLazy` 首次展开时才构建。实测切页 0.40% 掉帧。
- 脚本页同样走后台读取与签名去重。版本名仍为 1.1.13，versionCode 29。

## 2026-12-14：1.1.13 `lua_clean_exec` 与脚本输出页

- 用户确认 `lua_exec` 会受已有方法钩子影响（钩子是全局按方法安装的，脚本调用同样被拦截），
  新增 `lua_clean_exec`：`HookRegistry` 增加线程级 BYPASS，脚本运行期间跳过本模块所有钩子回调；
  只作用于脚本线程，不撤销已改变的状态，也不影响其它框架。主机回归已验证旁路。
- 自动化页运行脚本后打开 `ScriptOutputActivity`：App Bar（返回/脚本名/复制输出）、JetBrains Mono
  正文、无条件追加运行结果标记（成功/失败/未结束），失败也追加。切页时重绘脚本/钩子列表。
- 字体与 OFL 许可随 APK 打包（`res/font/jetbrains_mono.ttf`、`assets/licenses/JetBrainsMono-OFL.txt`）。
- 模拟器验证输出页布局、复制、返回与失败标记。两分支 1.1.13 / versionCode 28。

## 2026-12-14：1.1.12 作用域启动兼容性与隐藏增强

- 用户反馈 OnePlus 15 / ColorOS 17 / KSU / LSPosed 2.2.2：Rootless 下作用域应用全无法打开，
  普通版 123 云盘仍闪退。分层实机测试（PLR110 / Android 16 / LSPosed 1.10.2）证明 123 云盘
  即使模块完全惰性也 SIGSEGV，属于爱加密对注入/Root 的检测，应用层隐藏无法解决；发布说明如实标注。
- 移除作用域进程的 `Application.attach` 钩子，改为后台轮询 Application（≤1500 ms）后做 Binder
  引导；Lua 库钩子等 Application 出现后再执行。libxposed 后端安装前预热适配类。
- ClassLoader/资源查找只隐藏模块与配套包；框架名由堆栈、PM、运行组件、Class.forName、maps、
  文件入口隐藏。默认增加线程名、堆栈、环境/属性、运行组件过滤与 KSU/APatch/Riru/Zygisk/
  Shamiko/LSPatch/SandHook 名单。
- 修复特殊设置子开关复活、`system-hooks.json.tmp` 并发 rename 风暴、system_server 屏幕广播注册
  失败不重试。两分支 1.1.12 / versionCode 27；主机回归与真机酷安启动验证通过。

## 2026-11-09：文件系统工具（本地开发）

- 用户要求 create、read、write、modify，删除保留 shell。工具 `file_system` 采用绝对路径与字节区间；支持 UTF-8 和 Base64。蓝色表示自身私有目录，黄色为普通应用权限，红色为 root。
- 先用应用 UID；仅明确权限失败且文件未改变时另行确认 root。结果保留两次尝试的错误，不自动重试可能已写入的请求。契约见 [FILE_SYSTEM.md](FILE_SYSTEM.md)。
- 两版构建、lint 及各 50 项真机文件工具断言通过；使用测试确认回调与实际 su/libsu 后端。测试包和临时文件已清理，设备保留普通版；未提交、发布或重启。

## 2026-11-07：1.1.9 发布

- 用户明确授权发布普通版与 rootless 版；对应 `master` / `v1.1.9` 和 `rootless` / `v1.1.9-rootless`，均为 versionCode 24，沿用既有签名。普通版作为 GitHub 的 Latest。
- [发布说明](RELEASE_1.1.9.md)记录验证与已知限制。此次授权仅限这两个版本，后续普通开发仍保持本地未提交。

## 2026-11-07：环境、挂载及子进程读视图

- 用户补充 PATH 中的 Magisk/su、proc mount、原生 system("mount")、Java getProperty 和 Runtime.exec 子进程。Java 归入已有精确包名实验名单；原生 mount 使用独立默认关闭开关并保留中国移动兼容排除。
- 只处理明确的路径、属性键和挂载字段。保留原环境、Properties、进程对象及普通输出。Runtime.exec 六个重载共用启动入口，过滤发生在父进程 stdout；不要把新 PID 当成新一轮 LSPosed 注入。
- 两分支同步，主机 260 项通过。真机验证 PATH、属性默认值、六个 exec 重载及原生 system 的两次命中。挂载内容阳性在 ADB shell 单独验证，测试应用的挂载视图本来无匹配标记。
- 记录限制、开关与验证范围见 [环境与挂载](ENVIRONMENT_CONCEALMENT.md)。不提交、不发布、不重启。

## 2026-10-26：普通版同步、root 复查与 Rootless 标签

- 用户要求将当前改动合入有 root 的版本并继续 root 分析；核对普通版已包含全部公共 1.1.9 改动，保留分支各自后端与健康查询。无当前提交/发布授权，保持本地未提交。
- rootless 首页标题增加 Rootless 药丸标签，以明确的资源开关区分构建；普通版不显示。真机分别检查出现/缺席与截图布局；两分支 build/lint 通过。
- ADB su 确认 uid 0，原生短间隔采集两目标 maps/status；两应用同时还加载 com.lenerd46.spotifyplus，LSPosed 配置与日志互相印证。没有修改其他模块的作用域，未获得隔离对照。
- 运动世界原生 maps 可见 PosEdMCP base.apk；稳定测试应用有 4 条映射，zip 偏移与 libposednative.so 对应。JNI 原生 maps 的模块计数 21、Java reader 为 0；JAR 映射阳性控制为 1/0。native 文件策略不覆盖 maps 内容。
- 两目标仍未启动：中国移动 SIGSEGV 0x88c/0x79c，运动世界 EXIT_SELF 28。有限 fd/task/mountinfo 快照未见所查关键词，不等于全部隐藏；没有加入未经验证的新全局 libc 钩子。
- 生产策略 213 项断言再次通过；恢复原测试 APK，最终设备保留普通版 1.1.9。策略、无障碍与 boot ID 保持，无重启、提交或发布。详见 [root 复查](ROOT_AUDIT_1.1.9.md)。

## 2026-10-26：1.1.9 扩展规则与 DEX 调查（本地未发布）

- 用户授权尝试更完备的隐藏并直接分析应用 DEX，指定本轮版本 1.1.9；普通版 1.1.9、rootless 版 1.1.9-rootless，versionCode 24。没有新的提交/发布授权，不重启设备。
- 实际调用 MCP apk_list/dex_search/dex_classes/smali_disassemble。中国移动仅 7 个壳类；运动世界 30 个可见类，解码字符串确认 maps 读取和 Xposed 提示，但不能将原生退出归因于某一条 Java 检测。
- 新增独立扩展 Java 开关与精确包名名单（空名单不应用）：堆栈数组副本、显式 loader 类查询、class 资源、NIO 和 RandomAccessFile maps。新增精确 LSPHooker_ 堆栈规则。
- 真机曾发现单参数 Class.forName 钩子改变调用者类加载器，造成 WorkManagerInitializer ClassNotFoundException；已移除此入口，最终复测未再出现该新故障。保留三参数显式 loader 入口，并检查本应用普通类加载。
- 主机生产策略 213 项断言通过；设备新增 24 项阳性/阴性与名单隔离检查通过。实际扩展 15 个入口、0 failed；两个 readString 重载本机缺失，报告 unavailable=2。
- 两目标最终仍未正常启动：中国移动原生 0x88c/0x79c，运动世界 EXIT_SELF 28。原生直接读取/引擎、JNI、Unsafe 与调用者主动伪装仍可能暴露，不能声称完全不可检测。
- 装机保留 1.1.9-rootless，原测试 APK 恢复。脚本关闭扩展后，收尾观察到设备端再次开启扩展与原生实验开关，且前台已切其他应用；保留最新选择，不覆盖正在进行的设备测试。扩展名单为两目标，LAN 关闭。原主开关、DNS、无障碍和启动标识保持。详见 DEX_COMPATIBILITY_1.1.9.md。

## 2026-10-26：启动兼容性与 LAN（本地未发布）

- 用户报告中国移动 12.5.5、运动世界 7.3.93 在启动退出，且移出本模块作用域后仍退出；不能将全部问题归因于策略覆盖不足。
- 设备日志定位到旧 native 文件钩子 filtered_open 原函数跳板的 CFI/递归崩溃；关闭隐藏后中国移动仍有另一种 native 故障，运动世界为 EXIT_SELF 28。
- 原生文件隐藏独立 opt-in，默认关；中国移动精确包名强制跳过。移除 Dex 字段查询钩子，只保留 Field.get；maps 改精确边界。
- 主页增加局域网切换：默认回环，可选 0.0.0.0，显示实际 IP；Bearer/敏感工具确认不变，POST 不再接受 URL token；仅重绑 HTTP 并断开旧连接。
- 两分支开发版本 code 23 / 1.1.9-dev 与 1.1.9-rootless-dev。本轮没有提交或发布授权，保持本地未提交，不重启设备。
- 用户询问更激进隐藏能否更稳定：明确不作保证，优先按应用与入口实验和正常行为对照，不盲目扩大全局拦截。
- 当前主机策略 164 项、网络 19 项及 Lua 回归通过；设备策略 18 项、网络 17 项通过。两应用仍退出，未宣称修复。
- 设备最终保留 rootless 开发版；原测试 APK 逐字节恢复，原策略主开关/DNS、无障碍设置保持，LAN 和 native opt-in 关闭，启动标识未变。调查与限制见 COMPATIBILITY_AND_LAN.md。

## 开发与发布约定

用户明确要求：以后仅在当次明确要求提交/发布时执行 commit、push 或发布，日常开发保持本地未提交。
先前的 1.1.8 已撤回公开发布并改为草稿，旧 v1.1.8 标签和远程历史保留。用户在 2026-10-24 发布轮次明确授权提交并发布普通版与 rootless 版 1.1.8；使用 v1.1.8-stable / v1.1.8-rootless 标签对应最终源码。隐藏策略仍属实验阶段，存在第三方应用兼容问题。
继续遵守不重启设备的要求。本轮新增 DexPathList 反射路径过滤与框架文件不存在语义；
用户选择保留字段，只过滤读出的模块路径。rootless 分支接入 libsu 和健康查询权限状态。

2026-10-24 发布版本为 1.1.8 / 1.1.8-rootless（versionCode 22），可覆盖 versionCode 21 的开发构建。普通版为 master，rootless 单独分支；两者同包名同签名，不能并排安装。此次授权仅适用于本轮发布，后续开发仍需新的明确提交/发布指令。
- DexPathList 保留字段和原缓存，Field.get 返回同组件类型的过滤副本；3 个新钩子真机安装 0 失败。
- 精确框架文件名单统一 Java File 元数据/打开/列表及 native 不存在语义；16 个 Java 新钩子安装 0 失败。
- 主机回归现为 148 项断言，原脚本回归通过。真机 Dex 视图开启 1 项、关闭 2 项，原缓存恒为 2 项。
- rootless 独立工作树接入 libsu core 6.0.0；无 root 时提供确认后的 shell_exec，旧 root 操作保持严格拒绝降级。
  /health、module_status 与 device_info 报告带验证时间的权限快照，探活不执行 shell 或请求 root。
  独立测试应用用真实 libsu 和仅进程内的无 su PATH 通过 18 项回归，包括二进制、上限、超时与并发。
  已连接设备仍是 LSPosed；不得将这些结果说成已完成 LSPatch 全链路真机验证。

## 1.1.8 隐藏策略升级

用户补充要求：maps 漏掉 XposedBridge.jar、已获安装列表授权后的包隐藏、ApplistDetector 的旁路入口、
堆栈 getMethodName 及标准类名 com.android.internal.os.ZygoteInit。误拼别名不保留。
用户确认范围：PosEdMCP、Display、Deploy 与常见框架管理器，保留目标应用自身。

- maps 跟踪 reader 中补充大小写不敏感的 XposedBridge.jar。
- 堆栈类名、方法名、文件名和 toString 成组处理，保留行号语义；ZygoteInit 及内部类仅在堆栈名单，
  不加入 ClassLoader 禁止名单，真实 JNI 位保留。
- 保留真实 Context/PackageManager 和权限，对具体 PM、厂商覆盖与 IPackageManager 代理过滤，
  覆盖列表、Intent、安装来源、单包存在性、UID 及启动入口；不修改原缓存列表/对象。
- Runtime/ProcessBuilder 的普通 pm/cmd 包列表命令使用 stdout 字节流过滤，保留 stderr/退出码/生命周期。
- 框架提供的 native hook 接入 10 个 libc 文件入口及导出的 syscall 包装函数，选定目录使用 ENOENT；
  syscall 使用 arm64 汇编保留原参数寄存器，未读取未知个数的 C 可变参数。
- 原生过滤和 Java 内部策略仍独立于普通 HookRegistry；scope_status 新增 packages/files 状态。
- Android 16 / LSPosed 1.10.2 开关对照、反射代理、桥接 JAR 原生映射控制、原生调用命中计数和自身控制例通过。
  此 ROM 关闭基线的普通安装列表与部分目录探测本身已受限，不能归功于本模块。
- 新增与扩展的主机回归覆盖生产回调、流与路径归一化；完整范围及未覆盖路径见 [CONCEALMENT.md](CONCEALMENT.md)。
  未替换/修改 ApplistDetector 返回值，按固定提交源码对照入口，不承诺整个检测器全部通过。
- 最终主机回归 118 项断言通过，旧钩子脚本回归通过，assembleDebug/lintDebug 完成（0 error）。
  APK 已通过签名校验并装机；Java/PM/native 钩子分别 12/87/10 个，安装失败均为 0。
  最终真机断言保留行号，测试后恢复原测试 APK、原策略和无障碍状态，核对 boot ID 未变化。

保留不重启设备的要求。独立广告策略页面、SDK 精准策略和策略导出仍为后续计划。

## 本轮反馈与实现

1. 单独启动作用域应用时，凭据/钩子库查询会拉起 PosEdMCP 主进程，导致启动钩子到得太晚。
   已将 `BridgeTokenService`、`BridgeTokenProvider` 放进 `:bootstrap` 进程。
   真机发现 Android 16 的包可见性会阻止部分目标绑定该服务，因此增加框架远程配置通道：
   `dev.posedmcp.XposedService` provider 也在 `:bootstrap`，只接受 root/system 的框架 Binder；
   使用 libxposed service API 100..102 共用的版本及偏好更新事务，发布完整快照到框架私有配置。
   注入端优先通过框架的 `getRemotePreferences` 读快照，在包加载阶段提前恢复策略及普通钩子。
   API 100 构造路径直接使用传入的 `XposedInterface`，不依赖不存在的 `attachFramework`。
   主进程发布私有原子快照，子进程每次直接读盘，避免多进程 SharedPreferences 缓存旧配置；
   返回调用 UID 对应包的普通钩子，不返回系统钩子。
   模块在 `Application.attach` 后、provider 初始化及 `Application.onCreate` 前，做最多 1500ms 的 Binder 等待；
   服务连接和 Messenger 回复均用工作线程，避免主线程互等。
   超时继续启动，网络桥和稍后的钩子恢复仍可工作。这个限制只约束 Binder 等待，不包括安装用户钩子的时间。
   组件工厂、Application 构造器及 attach 之前执行的代码不在这次提前恢复的保证范围。

2. 增加「更多信息 → 导出诊断日志」，保存 ZIP 到用户选择的位置。
   收集版本、设备、钩子状态、应用/`:bootstrap` 轮转日志、应用 UID 的 logcat，
   以及已连接作用域进程和 system_server 中有界的近期模块日志/策略状态。
   token 脱敏，不直接打包偏好设置、脚本、钩子源码、参数记录或截图。
   日志文本仍可能包含用户数据。完整系统 logcat 需要另外通过 ADB 收集。
   已退出或无法连接的作用域进程，其内存日志无法恢复；导出中保留连接失败原因。

3. 内置隐藏钩子独立于 `HookRegistry`，不显示为普通用户钩子，也不会被普通 `hook_clear` 清掉。
   特殊设置可统一开关，默认启用，仅作用于作用域内第三方应用；系统应用和系统框架排除。
   - `StackTraceElement#getClassName`：替换模块/框架相关类名，保留应用自身堆栈类名。
   - `ClassLoader#loadClass`：对外部探测模块/框架类返回 ClassNotFoundException，保留模块自身加载路径。
   - `Method#getModifiers`：仅针对记录为原始 Java 方法的已装钩子去除合成 native 位，保留真实 JNI 方法。
   - `BufferedReader#readLine`（用户反馈中写作 BufferReader）：跟踪 maps 的流/reader 链，跳过模块相关映射行；
     不改普通文本 reader，保留 EOF。当前跟踪 FileInputStream/FileReader 的文件路径构造方式，
     不覆盖自定义 Reader、仅 FileDescriptor 输入或原生层直接读 maps。
   这是减少 Java 可见痕迹的策略，不能承诺对所有检测完全不可见。
   ART 首次校验回调参数适配类会重入核心钩子并等待自身校验，真机会卡住；
   两个 HookApi 后端现都在安装前初始化适配类，并在安装期间暂不执行隐藏逻辑。
   `scope_status` 可只读查询目标进程的模块版本、后端、内置钩子失败数及 DNS 命中数。

4. 增加 `libc.so#getaddrinfo` 广告域名过滤基础能力。
   特殊设置可启用及编辑规则；默认关闭、无预置域名名单。普通域名精确匹配，`*.example.com` 仅匹配子域名。
   规则规范化 IDN/大小写/末尾根域点并检查长度、格式和条数；C 层采用标签边界匹配。
   命中返回 EAI_NONAME，不分配 addrinfo，清空结果指针；其他请求调用原函数。
   通过框架提供的 native hook API 安装，接口缺失或安装失败会报告原因。
   不覆盖直连 IP、自建 DNS/DoH、其他解析入口或已有连接。
   参考：[LSPosed Native Hook ABI](https://github.com/LSPosed/LSPosed/wiki/Native-Hook)。

雅典娜预设同时加入已在 Deploy 策略使用的 Hans importance 豁免，仅匹配 `dev.posedmcp` 及 `:` 子进程。
用户在设置中启用过的预设由 `SpecialHooks.refresh` 更新到新源码，保留开关状态和系统钩子救援机制。

## 后续需求：本轮明确不实现

- 新建独立的「去广告策略」页面。
- 从广告 SDK 入手做更精准的钩子策略，域名过滤只是初步能力。
- 设计可导入/导出的钩子策略接口与数据格式，便于分享和复用。
- 后续设计时考虑 SDK/版本匹配条件、应用范围、Java/native 钩子定义与域名规则；
  导入策略执行仍应遵守项目已有的审批与系统钩子救援约束。
- 本轮只记录上述方向，不新增策略页面，不把当前内部配置 JSON 宣称为已稳定的策略导出协议。

## 本轮验证与待验证

- 主机回归：钩子 owner 共存、嵌套记录、清理/挂起，Athena/Hans 包边界，配置快照更新、
  UID 过滤、隐藏回调、真实 JNI 位保留、连续 maps 行及 EOF、异常替换、token 脱敏、原生域名匹配。
- Android APK 编译、Lint 与 APK 内入口/原生导出检查。
- 真机：PLR110、Android 16、LSPosed 1.10.2；模块更新到 1.1.7。严格遵守用户要求，未重启设备。
- 冷启动前退出模块主进程及 bootstrap，并临时停用模块自己的无障碍绑定/服务；
  启动 fixture 后只有 `:bootstrap` 出现，主进程没有被拉起。Provider 与 Application 均读到保存钩子的 `early`。
  该次 `am start -W` 为 496ms，仅是测试应用样本，不是所有应用的性能承诺。
  测试完成后重新打开主应用并恢复原无障碍列表。
- 隐藏：9 组安装、0 失败；模块类探测返回 CNFE，自己的堆栈类名保留，模块类名被替换；
  JNI 原生位保留，已挂钩 Java 方法 native 位隐藏；原生 maps 中 4 行模块映射在 Java reader 中为 0 行，
  普通文本及 EOF 保持不变。普通测试钩子删除后内置钩子仍保留。
- Native DNS：框架 hook API 成功接入，两条测试规则命中计数 2；精确及通配子域名返回 EAI_NONAME，
  数字 IP/localhost 正常。禁用时 example.com 正常解析。
- 日志：通过实际文件选择器保存 ZIP，校验 ZIP 完整性、版本、轮转日志、logcat 和已连接作用域近期日志/策略状态；
  校验未含当前凭据及历史 64 位十六进制 token。旧模块进程不支持 diagnostics 时保留错误原因。
- 配置刷新：bootstrap 不重启时，经实际设置页面关闭隐藏/DNS、清空规则，再启动目标，测试类可见且解析正常；
  重新开启隐藏后，目标恢复隐藏。最终保持隐藏开启、广告 DNS 关闭且无测试域名。
- 已删除临时 Sentinel 保存钩子并恢复原 Deploy fixture APK；测试临时配置副本已清理。
- 没有重新加载 system_server 或重启设备；系统侧新增 Java 代码及其他框架（尤其 API 102）仍需另行真机回归。
  新版 Athena Lua 可经已有桥重新下发，但本轮不把 ROM 上所有 Hans 分支的运行行为视为已验证。
- 可复用 Android 测试应用源码见 `tests/android-runtime-fixture`；构建脚本不自动安装或改作用域。
  用户要求未来独立去广告页面/SDK 精确策略/策略导出接口，本轮仍只记录，不实现。
