<p align="center">
  <img src="screenshots/posedmcp-icon.svg" width="112" height="112" alt="PosEdMCP icon">
</p>
<h1 align="center">PosEdMCP</h1>

<p align="center">
  <a href="screenshots/status-overview.jpg"><img src="screenshots/status-overview.jpg" width="23%" alt="Service status"></a>
  <a href="screenshots/saved-scripts.jpg"><img src="screenshots/saved-scripts.jpg" width="23%" alt="Saved scripts"></a>
  <a href="screenshots/persistent-hooks.jpg"><img src="screenshots/persistent-hooks.jpg" width="23%" alt="Persistent hooks"></a>
  <a href="screenshots/about.jpg"><img src="screenshots/about.jpg" width="23%" alt="About and tools"></a>
</p>

<p align="center"><strong>An Android MCP server for agents to inspect and operate a phone.</strong></p>
<p align="center">English · <a href="README.zh-CN.md">简体中文</a></p>

## About

PosEdMCP runs on the device under the launcher name 奈何桥. Accessibility provides screenshots, UI trees, and input on Android 12 and later. Root and scoped LSPosed or Vector modules add shell commands and runtime inspection. The app also exposes APK and DEX inspection and lets you manage saved scripts and persistent hooks.

For native analysis and framework configuration, see [Deploy](https://github.com/yunqinglt/Deploy) and [Display integration](docs/DISPLAY.md).

## Usage

1. Install the normal or Rootless APK from [GitHub Releases](https://github.com/yunqinglt/PosEdMCP/releases).
2. Open the app, enable **Accessibility**, and grant overlay permission for approval dialogs. For runtime tools, enable the module in LSPosed or Vector and select the apps you want to inspect. System Framework scope takes effect when the device restarts.
3. In your MCP client, select **Streamable HTTP** and copy the URL and Bearer token from **Service → Connection**. The default URL is `http://127.0.0.1:8765/mcp`.

From a computer over USB, run `adb forward tcp:8765 tcp:8765` and use the same URL. See the [MCP tool guide](docs/MCP_PROMPT.md), [LAN setup](docs/COMPATIBILITY_AND_LAN.md), and [local session Skill](.agents/skills/posedmcp-session/SKILL.md).

## Notes

- Keep the token private. LAN mode uses HTTP, so enable it only on a trusted network.
- The Rootless build supports accessibility control. Root commands require root access and normally prompt for every command. Hand-off mode temporarily approves privileged actions on your behalf.
- If the endpoint stops responding in the background, check the accessibility binding and your ROM's battery settings. See the [release notes](docs/RELEASE_1.1.11.md) for verification details.
- To report a crash in PosEdMCP or an app in its scope, follow the [diagnostic collection guide](docs/DIAGNOSTICS.md).

## Star history

<a href="https://www.star-history.com/#yunqinglt/PosEdMCP&Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=yunqinglt/PosEdMCP&amp;type=Date&amp;theme=dark">
    <img src="https://api.star-history.com/svg?repos=yunqinglt/PosEdMCP&amp;type=Date" alt="PosEdMCP GitHub star history">
  </picture>
</a>

## License

PosEdMCP is distributed under the [MIT License](LICENSE). Third-party components retain their own licenses.
