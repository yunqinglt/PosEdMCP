#!/usr/bin/env python3
"""Persistent PosEdMCP client. Uses only the Python standard library."""

import argparse
import base64
import contextlib
import json
import math
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import time


SOCKET_NAME = "dev.posedmcp.session"
TCP_PORT = 8767
MAX_RESPONSE_BYTES = 8 * 1024 * 1024


class Session:
    """Send requests and read correlated replies on one authenticated stream."""

    def __init__(self, token, *, abstract=SOCKET_NAME, port=None, timeout=160):
        self.next_id = 1
        self.max_request_chars = 32 * 1024
        self.sock = (socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) if port is None
                     else socket.socket(socket.AF_INET, socket.SOCK_STREAM))
        self.stream = None
        try:
            self.sock.settimeout(5)
            self.sock.connect("\0" + abstract if port is None else ("127.0.0.1", port))
            if port is not None:
                self.sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            self.stream = self.sock.makefile("rb")
            self._write({"op": "hello", "protocol": 1, "token": token})
            hello = self.read()
            if hello.get("type") != "hello" or not hello.get("ok") or hello.get("protocol") != 1:
                raise ValueError("PosEdMCP session rejected the protocol or credentials")
            self.max_request_chars = hello["max_request_chars"]
            self.sock.settimeout(timeout)
        except BaseException:
            self.close()
            raise

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()

    def close(self):
        if self.stream is not None:
            self.stream.close()
        self.sock.close()

    def _write(self, message):
        line = json.dumps(message, ensure_ascii=True, allow_nan=False, separators=(",", ":"))
        if len(line) > self.max_request_chars:
            raise ValueError("request exceeds the session line limit")
        self.sock.sendall(line.encode("ascii") + b"\n")

    def send(self, request):
        request_id = self.next_id
        self._write({**request, "id": request_id})
        self.next_id += 1
        return request_id

    def read(self):
        line = self.stream.readline(MAX_RESPONSE_BYTES + 1)
        if not line:
            raise ConnectionError("session closed before a final result")
        if len(line) > MAX_RESPONSE_BYTES or not line.endswith(b"\n"):
            raise ValueError("invalid or over-limit session reply")
        message = json.loads(line)
        if not isinstance(message, dict):
            raise ValueError("invalid session reply")
        return message

    def call(self, request, on_accepted=None):
        """Run one request with no other requests in flight."""
        request_id = self.send(request)
        while True:
            message = self.read()
            if message.get("id") != request_id:
                raise ValueError("unexpected reply ID; use read() for pipelined requests")
            if message.get("type") == "result":
                return message
            if message.get("type") != "accepted":
                raise ValueError("unexpected session reply type")
            if on_accepted is not None:
                on_accepted(message)


@contextlib.contextmanager
def endpoint(args):
    if args.adb is None:
        port = args.tcp_port or (TCP_PORT if args.transport == "tcp" else None)
        yield {"port": port, "abstract": args.socket_name}
        return

    adb = ["adb", "-s", args.adb, "forward"]
    destination = (f"tcp:{args.tcp_port or TCP_PORT}" if args.transport == "tcp"
                   else f"localabstract:{args.socket_name}")
    local = subprocess.run([*adb, "tcp:0", destination], check=True, capture_output=True,
                           text=True, timeout=10).stdout.strip()
    port = int(local)
    try:
        yield {"port": port}
    finally:
        subprocess.run([*adb, "--remove", f"tcp:{port}"], check=False, timeout=10)


def emit(message):
    print(json.dumps(message, ensure_ascii=True), flush=True)


def run_stdio(session, output_dir):
    for line in sys.stdin:
        if not line.strip():
            continue
        request = json.loads(line)
        if not isinstance(request, dict) or "op" not in request:
            raise ValueError("expected a JSON object with an op field")
        message = session.call(request, emit)
        result = message.get("result", {})
        if "image_base64" in result:
            if output_dir is None:
                output_dir = Path(tempfile.mkdtemp(prefix="posedmcp-session-"))
            output_dir.mkdir(parents=True, exist_ok=True)
            suffix = "jpg" if result["mimeType"] == "image/jpeg" else "png"
            path = output_dir / f"frame-{result['frame_id']}.{suffix}"
            with path.open("xb") as image:
                image.write(base64.b64decode(result.pop("image_base64"), validate=True))
            result["image_path"] = str(path.resolve())
        emit(message)


def benchmark_ping(session, count, handshake_ms):
    timings = []
    for _ in range(count):
        before = time.perf_counter()
        if not session.call({"op": "ping"}).get("ok"):
            raise ValueError("ping failed")
        timings.append((time.perf_counter() - before) * 1000)
    timings.sort()
    p50 = timings[math.ceil(count * .50) - 1]
    p95 = timings[math.ceil(count * .95) - 1]
    emit({"n": count, "connect_and_auth_ms": round(handshake_ms, 3),
          "ping_p50_ms": round(p50, 3), "ping_p95_ms": round(p95, 3)})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", metavar="SERIAL", help="use a temporary ADB forward")
    parser.add_argument("--transport", choices=("unix", "tcp"), default="unix")
    parser.add_argument("--socket-name", default=SOCKET_NAME)
    parser.add_argument("--tcp-port", type=int)
    parser.add_argument("--output-dir", type=Path)
    parser.add_argument("--timeout", type=float, default=160)
    parser.add_argument("--ping", type=int, metavar="COUNT")
    args = parser.parse_args()
    token = os.environ.get("POSEDMCP_TOKEN")
    if not token:
        parser.error("set POSEDMCP_TOKEN to the device's MCP token")
    if args.ping is not None and args.ping < 1:
        parser.error("--ping must be positive")
    if args.timeout <= 0:
        parser.error("--timeout must be positive")
    try:
        with endpoint(args) as address:
            before = time.perf_counter()
            with Session(token, timeout=args.timeout, **address) as session:
                if args.ping is None:
                    run_stdio(session, args.output_dir)
                else:
                    benchmark_ping(session, args.ping, (time.perf_counter() - before) * 1000)
        return 0
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        print(f"PosEdMCP session: {error}", file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        return 130


if __name__ == "__main__":
    raise SystemExit(main())
