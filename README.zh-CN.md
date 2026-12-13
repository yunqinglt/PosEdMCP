<p align="center">
  <img src="screenshots/posedmcp-icon.svg" width="112" height="112" alt="PosEdMCP 图标">
</p>
<h1 align="center">PosEdMCP · 奈何桥</h1>

<p align="center">
  <a href="screenshots/status-overview.jpg"><img src="screenshots/status-overview.jpg" width="23%" alt="服务状态"></a>
  <a href="screenshots/saved-scripts.jpg"><img src="screenshots/saved-scripts.jpg" width="23%" alt="保存的脚本"></a>
  <a href="screenshots/persistent-hooks.jpg"><img src="screenshots/persistent-hooks.jpg" width="23%" alt="保留的钩子"></a>
  <a href="screenshots/about.jpg"><img src="screenshots/about.jpg" width="23%" alt="关于与工具"></a>
</p>

<p align="center"><strong>让 Agent 查看并操作手机的 Android MCP 服务。</strong></p>
<p align="center"><a href="README.md">English</a> · 简体中文</p>

## 项目简介

PosEdMCP 直接运行在手机上，应用名称为「奈何桥」。Android 12 及以上可通过无障碍截图、读取控件树和发送触控。获得 root 权限或为 LSPosed、Vector 配置作用域后，可使用对应的 Shell 和运行时分析功能。应用还提供 APK、DEX 查询，以及脚本和持久钩子管理。

原生分析和框架配置可搭配 [Deploy](https://github.com/yunqinglt/Deploy) 与 [Display](docs/DISPLAY.md) 使用。

## 使用方法

1. 从 [GitHub Releases](https://github.com/yunqinglt/PosEdMCP/releases) 下载普通版或 Rootless 版 APK。
2. 打开应用，启用**无障碍**，并授予悬浮窗权限以显示确认弹窗。使用运行时工具时，在 LSPosed 或 Vector 中启用模块并选择目标应用。系统框架作用域在设备重启后生效。
3. 在 MCP 客户端中选择 **Streamable HTTP**，从「服务 → 连接」复制地址和 Bearer 凭据。默认地址为 `http://127.0.0.1:8765/mcp`。

通过 USB 从电脑连接时，运行 `adb forward tcp:8765 tcp:8765`，然后使用相同地址。详见 [MCP 工具说明](docs/MCP_PROMPT.md)、[局域网配置](docs/COMPATIBILITY_AND_LAN.md)及[本地会话 Skill](.agents/skills/posedmcp-session/SKILL.md)。

## 注意事项

- 妥善保管凭据。局域网连接使用明文 HTTP，仅在可信网络开启。
- Rootless 版支持无障碍操控。root 命令需要 root 权限，通常逐条确认。解放双手模式会临时代为批准特权操作。
- 如果应用退到后台后端点失去响应，检查无障碍连接与系统电池策略。验证范围见[发布说明](docs/RELEASE_1.1.11.md)。
- 报告奈何桥或作用域应用闪退时，可按[诊断收集指南](docs/DIAGNOSTICS.md)生成报告。

## GitHub 标星曲线

<a href="https://www.star-history.com/#yunqinglt/PosEdMCP&Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=yunqinglt/PosEdMCP&amp;type=Date&amp;theme=dark">
    <img src="https://api.star-history.com/svg?repos=yunqinglt/PosEdMCP&amp;type=Date" alt="PosEdMCP GitHub 标星曲线">
  </picture>
</a>

## 许可证

PosEdMCP 采用 [MIT 许可证](LICENSE)分发。第三方组件沿用各自的许可证。
