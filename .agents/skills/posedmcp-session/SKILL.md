---
name: posedmcp-session
description: Control an Android device through a persistent PosEdMCP session. Use for repeated screenshot, gesture, and verification cycles, including a continuous hold and drag.
---

# PosEdMCP session

Use `scripts/session.py` with a running PosEdMCP service. Pass its MCP token in `POSEDMCP_TOKEN`. Keep the token out of commands, transcripts, and result files. Keep one script process alive for as many observation and action cycles as the task needs.

- For a client running on Android with Python, start `python3 -u scripts/session.py`. It uses the local abstract socket `dev.posedmcp.session`.
- For a host connected through ADB, start `python -u scripts/session.py --adb SERIAL --output-dir PATH`. This creates and cleans up a temporary ADB forward. If the Unix socket cannot be reached from the actual client, start a fresh connection with `--transport tcp`. The device TCP endpoint binds to `127.0.0.1:8767`.
- Send one JSON object per line to the running script. The script assigns IDs, prints acceptance and final results, and saves screenshots to local files. In Python, import `Session` and use `send`, `read`, or `call` to keep the connection between steps. `--ping COUNT` measures handshake and warm ping latency without taking screenshots.

```jsonl
{"op":"ping"}
{"op":"observe","reason":"Locate the test card and drop target","format":"jpeg"}
{"op":"gesture","frame_id":1,"reason":"Hold and drag the test card to the drop target","segments":[{"duration_ms":600,"path":[[120,420]]},{"duration_ms":350,"path":[[120,420],[220,390],[300,520]]}]}
{"op":"observe","reason":"Verify where the test card landed","format":"jpeg"}
```

Inspect the saved screenshot before choosing coordinates. Use the returned `frame_id` and convert image locations to screen pixels with `x * screen_width / width` and `y * screen_height / height`. Preserve the exact joint coordinates between successive segments. With `stale_frame`, observe again and choose new coordinates. A completed gesture indicates the touch callback finished. Verify the UI with a later observation.

`observe` defaults to `mode=a11y`. `input` accepts the existing `input_inject` arguments with an explicit `mode` of `a11y`, `root`, or `system`. Positional `input` also requires `frame_id`. Segmented `gesture` uses the default display and the accessibility route. For protocol fields, limits, cancellation and reconnect behavior, read [references/protocol.md](references/protocol.md).
