"""Run a disposable PosEdMCP fixture on an unlocked Android test device."""

import argparse
from contextlib import contextmanager
from http.client import HTTPConnection
import json
import math
from pathlib import Path
import re
import subprocess
import sys
import time

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / ".agents/skills/posedmcp-session/scripts"))
from session import Session


PACKAGE = "dev.posedmcp.sessionfixture"
COMPONENT = PACKAGE + "/dev.posedmcp.a11y.PosEdAccessibilityService"
ACTIVITY = PACKAGE + "/dev.posedmcp.mcp.SessionFixture"
TOKEN = "session-fixture-test-only"


def check(condition, message):
    if not condition:
        raise RuntimeError(message)


def result(reply):
    check(reply.get("ok"), str(reply.get("error")))
    return reply["result"]


def benchmark(call, count=50):
    samples = []
    for _ in range(count):
        before = time.perf_counter()
        check(call().get("pong"), "ping failed")
        samples.append((time.perf_counter() - before) * 1000)
    samples.sort()
    return {name: round(samples[math.ceil(count * quantile) - 1], 2)
            for name, quantile in (("p50_ms", .50), ("p95_ms", .95))}


def run(adb, apk):
    def command(*args, check=True):
        return subprocess.run(["adb", "-s", adb, *map(str, args)], text=True, capture_output=True,
                              check=check, timeout=25).stdout.strip()

    @contextmanager
    def forward(remote):
        port = int(command("forward", "tcp:0", remote))
        try:
            yield port
        finally:
            command("forward", "--remove", f"tcp:{port}")

    def secure(key):
        return command("shell", "settings", "get", "secure", key)

    def set_secure(key, value):
        if value == "null":
            command("shell", "settings", "delete", "secure", key)
        else:
            command("shell", "settings", "put", "secure", key, value)

    def foreground(landscape=False):
        command("shell", "am", "start", "-W", "-n", ACTIVITY, "--ez", "landscape", str(landscape).lower())

    def http(port, op):
        connection = HTTPConnection("127.0.0.1", port, timeout=10)
        try:
            connection.request("POST", "/mcp", json.dumps({"op": op}),
                               {"Authorization": f"Bearer {TOKEN}", "Content-Type": "application/json"})
            reply = connection.getresponse()
            body = reply.read()
            check(reply.status == 200, f"fixture HTTP {reply.status}: {body!r}")
            return json.loads(body)
        finally:
            connection.close()

    def ready(connection):
        deadline = time.monotonic() + 8
        while not result(connection.call({"op": "ping"}))["a11y"]:
            check(time.monotonic() <= deadline, "fixture accessibility service failed to attach")
            time.sleep(.2)

    def observe(connection):
        for _ in range(4):
            value = connection.call({"op": "observe", "reason": "Read the touch fixture",
                                     "format": "jpeg", "max_dimension": 512})
            if value.get("ok"):
                frame = value["result"]
                check(frame["image_base64"].startswith("/9j/"), "observation missing a JPEG payload")
                return frame
            if "code 3" not in value["error"]["message"]:
                return result(value)
            time.sleep(.35)
        return result(value)

    def touch(frame, segments):
        return {"op": "gesture", "frame_id": frame["frame_id"], "segments": segments,
                "reason": "Measure touch timing on the fixture"}

    def point(path, duration):
        return {"duration_ms": duration, "path": path}

    def events():
        log = command("shell", "run-as", PACKAGE, "cat", "files/touch.log", check=False)
        return [(int(action), int(event), int(received), float(x), float(y))
                for action, event, received, x, y in re.findall(
                    r"\btouch (\d+) (\d+) (\d+) ([\d.-]+) ([\d.-]+)", log)]

    def wait_events(after, action):
        deadline = time.monotonic() + 4
        while time.monotonic() < deadline:
            addition = events()[after:]
            if any(event[0] == action for event in addition):
                return addition
            time.sleep(.05)
        raise RuntimeError(f"fixture did not receive action {action}")

    check(not command("shell", "pm", "path", PACKAGE, check=False), "fixture already installed")
    original_services = secure("enabled_accessibility_services")
    original_enabled = secure("accessibility_enabled")
    services = [] if original_services in {"null", ""} else original_services.split(":")
    installed = False
    touched_settings = False
    try:
        check("Success" in command("install", "-t", apk), "fixture install failed")
        installed = True
        foreground()
        touched_settings = True
        set_secure("enabled_accessibility_services", ":".join([*services, COMPONENT]))
        if original_enabled != "1":
            set_secure("accessibility_enabled", "1")
        pid = command("shell", "pidof", PACKAGE)
        check(pid.isdecimal(), "fixture Activity did not launch")
        report = {"android": command("shell", "getprop", "ro.build.version.release"),
                  "rom": command("shell", "getprop", "ro.build.display.id"),
                  "adb_device_context": command("shell", "id"), "pings_per_transport": 50}
        with forward("tcp:18765") as port:
            report["bridge"] = http(port, "bridge_probe")
            report["http_connection_per_call"] = benchmark(lambda: http(port, "ping"))
        for transport, target in (("unix", "localabstract:" + PACKAGE), ("tcp", "tcp:18767")):
            try:
                with forward(target) as port:
                    before = time.perf_counter()
                    with Session(TOKEN, port=port, timeout=8) as connection:
                        handshake_ms = (time.perf_counter() - before) * 1000
                        ready(connection)
                        report[transport] = {"connect_and_auth_ms": round(handshake_ms, 2),
                                             **benchmark(lambda: result(connection.call({"op": "ping"})))}
            except (OSError, ValueError) as e:
                if transport == "tcp":
                    raise
                report[transport] = {"unavailable": str(e)}
        target = "localabstract:" + PACKAGE if "p50_ms" in report["unix"] else "tcp:18767"
        report["gesture_transport"] = target
        with forward(target) as port:
            try:
                with Session("wrong-token", port=port, timeout=3):
                    raise RuntimeError("invalid token was accepted")
            except ValueError as e:
                check("rejected" in str(e), "unexpected invalid-token result")

            with Session(TOKEN, port=port, timeout=8) as connection:
                frame = observe(connection)
                width, height = frame["screen_width"], frame["screen_height"]
                start = [width // 3, height // 3]
                corner = [width // 2, height // 3]
                end = [width * 2 // 3, height // 2]
                initial = len(events())
                result(connection.call(touch(frame, [point([start], 60)])))
                seen = wait_events(initial, 1)
                check([event[0] for event in seen] == [0, 1], f"unexpected tap events: {seen}")
                report["tap_delivery_ms"] = seen[-1][2] - seen[0][2]
                frame = observe(connection)
                offset = len(events())
                receipt = []
                before = time.perf_counter()
                result(connection.call(touch(frame, [point([start], 600), point([start, corner, end], 350)]),
                                       lambda _: receipt.append((time.perf_counter() - before) * 1000)))
                drag = wait_events(offset, 1)
                check([event[0] for event in drag if event[0] != 2] == [0, 1], "drag broke pointer continuity")
                first_move = next(event for event in drag if event[0] == 2 and
                                  math.dist(event[3:], start) > 5)
                hold = first_move[1] - drag[0][1]
                hold_delivery = first_move[2] - drag[0][2]
                duration = drag[-1][1] - drag[0][1]
                check(550 <= hold <= 900 and 850 <= duration <= 1250,
                      f"unexpected hold/drag timing: hold={hold}, total={duration}")
                check(math.dist(drag[-1][3:], end) <= 5, "drag ended at an unexpected point")
                check(any(abs(event[3] - corner[0]) <= 24 and abs(event[4] - corner[1]) <= 24
                          for event in drag if event[0] == 2), "drag missed the corner of the polyline")
                frame = observe(connection)
                report["hold_drag"] = {"first_move_event_ms": hold, "first_move_delivery_ms": hold_delivery,
                                       "down_up_event_ms": duration, "ack_ms": round(receipt[0], 2),
                                       "gesture_to_next_screenshot_ms": round((time.perf_counter() - before) * 1000, 2)}
                foreground(landscape=True)
                time.sleep(.8)
                stale = connection.call(touch(frame, [point([start], 60)]))
                check(stale.get("error", {}).get("code") == "stale_frame", "rotation did not invalidate the old frame")
                rotated = observe(connection)
                check(rotated["rotation"] != frame["rotation"], "the fixture did not rotate")
                report["stale_frame_after_rotation"] = True
                foreground()
                time.sleep(.8)

                frame = observe(connection)
                offset = len(events())
                active = connection.send(touch(frame, [point([start], 1200), point([start, end], 350)]))
                check(connection.read() == {"type": "accepted", "id": active}, "active job did not enter queue")
                queued = connection.send(touch(frame, [point([corner], 60)]))
                check(connection.read() == {"type": "accepted", "id": queued}, "second job did not enter queue")
                cancel = connection.send({"op": "cancel", "target_id": queued})
                replies = {reply["id"]: reply for reply in (connection.read(), connection.read())}
                check(result(replies[cancel])["found"] and replies[queued]["error"]["code"] == "cancelled",
                      "queued gesture was not explicitly cancelled")
                queued = connection.send(touch(frame, [point([corner], 60)]))
                check(connection.read() == {"type": "accepted", "id": queued}, "third job did not enter queue")
                wait_events(offset, 0)
            released = wait_events(offset, 1)
            time.sleep(.35)
            final_events = events()[offset:]
            check([event[0] for event in final_events if event[0] != 2] == [0, 1],
                  f"disconnect failed to release or discard queued work: {final_events}")
            check(math.dist(released[-1][3:], start) <= 5, "disconnect allowed the drag segment to run")
            report["disconnect_release_ms"] = released[-1][1] - released[0][1]
            report["queued_touch_executions_after_disconnect"] = 0
            report["queued_touch_cancelled_explicitly"] = True
        return report
    finally:
        if touched_settings:
            current = secure("enabled_accessibility_services")
            if current == ":".join([*services, COMPONENT]):
                set_secure("enabled_accessibility_services", original_services)
            elif COMPONENT in current.split(":"):
                set_secure("enabled_accessibility_services", ":".join(
                    component for component in current.split(":") if component != COMPONENT))
            if original_enabled != "1" and secure("enabled_accessibility_services") == original_services:
                set_secure("accessibility_enabled", original_enabled)
        if installed:
            check("Success" in command("uninstall", PACKAGE), "fixture uninstall failed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--apk", type=Path, default=Path(".tools/session-fixture/fixture.apk"))
    args = parser.parse_args()
    print(json.dumps(run(args.serial, args.apk), indent=2))
