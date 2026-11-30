# 文件系统工具

`file_system` 接受绝对文件路径和供用户查看的 `reason`，只操作普通文件。

| action | 参数和行为 |
| --- | --- |
| `create` | 创建文件。可带 `content`；省略时创建空文件。已存在则失败，不覆盖。父目录必须存在。 |
| `read` | 从 `offset` 读取最多 `length` 字节，默认 0 和 65536。使用返回的 `next_offset` 继续读取，直到 `eof`。 |
| `write` | 用 `content` 覆盖现有文件。空字符串写入空文件，不删除。 |
| `modify` | 用 `content` 替换现有文件的字节区间 `[start, end)`。偏移从 0 开始，`start == end` 表示插入。 |

写入默认按 `utf8` 解释 `content`，也可显式使用 `base64`。每次写入最多 1 MiB；`modify` 要求原文件及结果均不超过 1 MiB。读取默认 `encoding: "auto"`，完整 UTF-8 页返回文本，二进制或跨字符边界的页返回 Base64；也可指定 `utf8` 或 `base64`。偏移永远按字节计算。

```json
{
  "action": "modify",
  "path": "/sdcard/Download/example.txt",
  "start": 0,
  "end": 5,
  "content": "hello",
  "reason": "Replace the first five bytes with the requested greeting"
}
```

确认窗口显示操作、实际路径、读取或修改区间，以及写入长度和 SHA-256。目录归属按解析后的目标计算：

- **蓝色**：PosEdMCP 自己的应用私有目录，使用应用 UID。
- **黄色**：共享存储等私有目录之外的位置，先用应用 UID。是否可访问取决于 Android 的实际授权和存储策略。
- **红色**：应用权限明确被拒绝，且操作尚未改动文件时，另外请求 root。普通确认不授权 root。

三色文件访问都沿用确认机制。通知回退显示相同等级；用户主动启用的既有解放双手模式仍适用。root 路径使用既有 shell 后端启动固定的文件操作程序，验证有效 UID 为 0。路径和数据由私有操作票据传入，既不拼入 shell，也不作为命令执行。rootless 无 root 时会返回实际后端错误。

如果应用权限连路径都无法解析，红色确认会使用原请求路径。root 程序会重新解析；如发现它实际指向另一路径，会返回错误及解析结果，请求者可改用该路径发起新的明确确认。

`structuredContent.attempts` 按顺序保存各次尝试，含 `route`、`level`、错误类型、完整消息、可用的 errno、原因链，以及 root 进程退出码、stderr 和超时状态。root 成功时也保留应用权限失败记录。文件不存在、非法范围、用户拒绝等情况不会再尝试 root；若系统把权限隐藏为“文件不存在”，工具保留该原始错误。

文件内容在已打开的文件描述符上读写。修改不会替换 inode；如果写入中途失败，结果可标记 `may_have_changed: true`，不会自动重试。写入不是事务，外部进程并发编辑同一文件时请先停止并发修改。工具不创建目录、不删除文件、不写内核虚拟文件，也不写多重硬链接文件。需要删除时仍使用原有 shell 工具及其确认流程。

普通版和 rootless 均通过构建与 lint。在同一台有 root 的 Android 16 设备上，两版各通过 50 项[文件工具探针](../tests/file-system-fixture/README.md)断言，分别走真实的 su 和 libsu 后端。探针用测试确认回调验证分级和拒绝行为，没有自动接受真实弹窗。另以实际 MCP 请求验证工具可见及错误结构。
