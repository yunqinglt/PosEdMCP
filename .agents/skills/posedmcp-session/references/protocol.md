# PosEdMCP local session v1

The stream carries one UTF-8 JSON object per newline. The client opens with `{"op":"hello","protocol":1,"token":"..."}` and waits for `{"type":"hello","ok":true,"protocol":1,...}`. The service checks the current MCP token. Unix sockets also expose the peer UID to PosEdMCP, which appears in confirmation and audit details.

Send strictly increasing positive integer `id` values within JavaScript's safe integer range. `ping` and `cancel` respond immediately with `type: result`. `observe`, `input`, and `gesture` return `type: accepted` when queued, then one `type: result` keyed to the same ID. An error result has `ok: false` and `error.code` and `error.message`. The session can queue four jobs behind the one it is executing. Request lines are limited to 32 Ki characters. The idle read timeout is ten minutes.

| Operation | Fields and behavior |
| --- | --- |
| `ping` | Reports socket liveness and whether accessibility is connected. |
| `observe` | Requires `reason`. Supports explicit `mode` (`a11y`, `root`, `system`), `format` (`png`, `jpeg`), `max_dimension` (1–1280, default 1024), and JPEG `quality`. Returns `frame_id`, logical screen dimensions, image dimensions, rotation in degrees, route, capture request timestamps, and Base64 image data. Latest frame IDs belong to their issuing session. |
| `gesture` | Requires `reason`, `frame_id`, and one to eight `segments`. Each segment has an integer `duration_ms` (1–2000) and a `path` of `[x,y]` screen coordinates. One point holds a stationary touch. Up to 128 points and 8000 ms total. Each segment starts where its predecessor ends. |
| `input` | Requires `reason`, `mode`, and legacy `input_inject` parameters. `tap`, `long_press`, and `swipe` also require `frame_id`. The service uses the selected route's existing approval policy. |
| `cancel` | Requires `target_id`. Removes a queued job or requests that a running segmented drag stop after its current stroke. `found` means the job was present. Read the original request's result to determine its outcome. |

Disconnect discards queued work. A continued touch attempts a stationary release after its active segment. A one-shot root or system input already submitted may finish after the session closes. If `execution_uncertain` occurs or the connection drops before a final result, establish a fresh session and observe the screen before deciding how to proceed. Avoid replaying an action whose outcome is unknown.

The `capture_started_uptime_ms` and `capture_finished_uptime_ms` fields delimit the capture call and encoding. They do not measure when the target app drew its next frame. The Android accessibility capture service rate-limits screenshots. If it reports that the interval was too short, wait briefly and retry the observation.
