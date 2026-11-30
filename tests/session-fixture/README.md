# PosEdMCP session fixture

Run on an unlocked device with ADB. The runner installs its own test app, temporarily adds its accessibility service, and performs all touches on its foreground test activity. Cleanup restores the accessibility setting, removes its ADB forwards, and uninstalls the fixture.

```powershell
python tests/session-fixture/build.py --sdk E:/SDK --java 'C:/Program Files/Java/jdk-22'
python tests/session-fixture/run.py --serial SERIAL
```

The fixture uses the production bridge, session server, and accessibility gesture executor. It uses its own application, credentials, and ports. Its tool adapter feeds the test activity directly so timing runs do not include confirmation prompts.

The fixture pauses the bridge operation worker to check that a timed-out queued request never executes, then restarts the listener and checks that its peer reconnects. It also checks invalid credentials, a tap, a continuous 600 ms hold and 350 ms polyline drag, rotation invalidation, and release and queue cleanup after a mid-hold disconnect. The drag checks accept 550–900 ms from down to the first moving sample and 850–1250 ms from down to up. The activity logs both MotionEvent time and delivery uptime.

## PLR110 on Android 16

On `PLR110_16.0.1.306(CN01)`, the Windows Python client reached the device through ADB (`uid=2000`, `u:r:shell:s0`). The first moving sample arrived 612 ms after down by event time and 618 ms by delivery time. The full gesture took 951 ms by event time. After disconnect during a 1200 ms hold, up arrived 1221 ms after down and zero queued gestures executed.

| ADB transport | First connect and authenticate | Ping p50 | Ping p95 |
| --- | ---: | ---: | ---: |
| HTTP with one connection per call | Included in each probe | 9.95 ms | 23.53 ms |
| Persistent Unix socket | 14.99 ms | 1.70 ms | 2.93 ms |
| Persistent loopback TCP | 17.96 ms | 1.65 ms | 3.26 ms |

Each row uses 50 fixture probes. The Unix hold-and-drag receipt took 2.66 ms, and the gesture through the next verified screenshot took 1137.4 ms in this run. A repeat measured 614 ms to the first moving sample and 953 ms to up. Its ping p50/p95 was 25.58/313.64 ms for HTTP, 8.69/55.52 ms for Unix, and 2.52/5.99 ms for loopback TCP. Both runs kept ADB forwarding in the measurement path.

Device-side Python app domains, the full `com.android.settings` hook workload, and live root and `system_server` injection remain to be measured.
