# PosEdMCP 1.1.10

| 版本 | 标签 | 安装包 |
| --- | --- | --- |
| 普通版 | `v1.1.10` | `PosEdMCP-1.1.10.apk` |
| Rootless | `v1.1.10-rootless` | `PosEdMCP-1.1.10-rootless.apk` |

两版的 `versionCode` 均为 25，沿用 1.1.9 的包名和签名。两版共用包名，切换版本会覆盖安装。各发布附 `SHA256SUMS`。普通版另附 Magisk guard 1.0。

- 新增本地 Unix Socket 长连接和 loopback TCP 备用端点。模型可在同一会话中截图、操作和验证。见[本地会话 Skill](../.agents/skills/posedmcp-session/SKILL.md)。
- 注入进程桥将读包与请求执行分开，加入心跳、重连和请求截止时间。排队中过期的动作会被丢弃。
- 支持无障碍分段单指手势、旋转后失效的坐标帧和断线释放触点。截图和输入沿用各路由的确认策略。
- 新增[文件工具](FILE_SYSTEM.md)，支持创建、读取、写入和按字节范围修改普通文件。权限明确不足时会另外请求 root 确认。
- 精简了中英文 README。项目采用 [MIT 许可证](../LICENSE)，第三方组件沿用各自的许可证。

Android 16 真机夹具覆盖了桥接超时与重连、无障碍长按折线拖动、旋转和断线取消。详见[测试记录](../tests/session-fixture/README.md)。正式 APK 的 `com.android.settings` 打桩负载、root 和 `system_server` 输入路径，以及设备端 Python 应用的 Unix Socket 访问仍待验证。
