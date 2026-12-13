#!/usr/bin/env python3
"""Collect structured Android exit and crash evidence for one chosen package."""

import argparse
from collections import deque
from datetime import datetime
import json
import re
import subprocess
import sys


MAX_LOG_LINES = 2000
MAX_RECORDS = 30
MAX_FRAMES = 40
MAX_CAUSES = 8
PACKAGE = re.compile(r"[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+")
APP_PROCESS = r"[A-Za-z0-9_.]+(?::[A-Za-z0-9_.]+)?"
CLOCK = re.compile(r"(\d{10}),(\d{3}),([+-]\d{4})")
PACKAGE_VERSION = re.compile(r"package:([^\s]+) versionCode:(\d{1,20})")
EXIT_HEADER = "ACTIVITY MANAGER PROCESS EXIT INFO"
EXIT_PACKAGE = re.compile(r"^[ \t]*package:[ \t]+(\S+)[ \t]*$", re.MULTILINE)
EXIT_LABEL = r"\((?:[^()\r\n]|\([^()\r\n]*\))*\)"
EXIT_RECORD = re.compile(
    r"^\s*ApplicationExitInfo #\d+:\s*\n"
    r"[ \t]*timestamp=(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}) pid=(\d{1,10})[^\r\n]*\n"
    rf"[ \t]*process=({APP_PROCESS}) reason=(\d{{1,3}}) {EXIT_LABEL}"
    rf"(?: subreason=(\d{{1,3}}) {EXIT_LABEL})? status=(-?\d{{1,10}})(?:\s|$)",
    re.MULTILINE,
)
LOG_LINE = re.compile(
    r"^\s*(\d{10})\.(\d{3})\s+(\d{1,10})\s+(\d{1,10})\s+[EF] "
    r"(AndroidRuntime|DEBUG)\s*: (.*)$"
)
JAVA_PROCESS = re.compile(rf"Process: ({APP_PROCESS}), PID: (\d{{1,10}})")
JAVA_EXCEPTION = re.compile(
    r"(Caused by: )?([A-Za-z_$][A-Za-z0-9_.$]{0,239})(?:: .*)?"
)
JAVA_FRAME = re.compile(
    r"\s+at ([A-Za-z_$][A-Za-z0-9_.$]{0,239}\.(?:[A-Za-z_$][A-Za-z0-9_$]{0,119}|<init>|<clinit>))"
    r"\((?:[A-Za-z0-9_$.-]{1,120}:(\d{1,9})|Unknown Source|Native Method)\)"
)
NATIVE_PID = re.compile(rf"pid: (\d{{1,10}}), tid: \d{{1,10}}, name: .*? +>>> ({APP_PROCESS}) <<<")
NATIVE_SIGNAL = re.compile(r"signal (\d{1,3}) \((SIG[A-Z0-9]{2,12})\), code (-?\d{1,5})\b")
NATIVE_FRAME = re.compile(
    r"\s*#\d{2,3} pc ([0-9a-f]{1,16})\s+\S*[/!]([A-Za-z0-9_.+-]{1,120}\.so)(?=\s|$)"
)
NATIVE_HEADER = " ".join(["***"] * 16)


def matching_process(process, package):
    return process == package or process.startswith(package + ":")


def exit_records(raw, package, start_ms, end_ms, offset):
    if EXIT_HEADER not in raw:
        return {"status": "unsupported_format", "records": []}
    sections = EXIT_PACKAGE.split(raw)
    records = []
    target = "\n".join(body for name, body in zip(sections[1::2], sections[2::2]) if name == package)
    matches = list(EXIT_RECORD.finditer(target))
    for match in matches:
        date, pid, process, reason, subreason, status = match.groups()
        if not matching_process(process, package):
            continue
        try:
            timestamp = round(datetime.fromisoformat(date + offset).timestamp() * 1000)
        except ValueError:
            continue
        if start_ms <= timestamp <= end_ms:
            record = {"process": process, "pid": int(pid), "timestampMs": timestamp,
                      "reason": int(reason), "status": int(status)}
            if subreason is not None:
                record["subreason"] = int(subreason)
            records.append(record)
    unknown_layout = (len(sections) == 1 and "ApplicationExitInfo #" in raw
                      or "ApplicationExitInfo #" in target and not matches)
    status = "unsupported_format" if unknown_layout else "ok"
    records.sort(key=lambda record: record["timestampMs"], reverse=True)
    return {"status": status, "records": records[:MAX_RECORDS]}


def java_line(message, crash, package):
    if "process" not in crash:
        process = JAVA_PROCESS.fullmatch(message)
        if process is None or not matching_process(process[1], package) or int(process[2]) != crash["pid"]:
            return False
        crash.update(process=process[1], exceptions=[])
        return True

    if message.startswith("Process:"):
        return False
    exceptions = crash["exceptions"]
    exception = JAVA_EXCEPTION.fullmatch(message)
    if exception and ("." in exception[2] or "$" in exception[2]) and (not exceptions or exception[1]):
        if len(exceptions) >= MAX_CAUSES:
            return False
        exceptions.append({"type": exception[2], "frames": []})
    elif exceptions:
        frame = JAVA_FRAME.fullmatch(message)
        if frame and sum(len(cause["frames"]) for cause in exceptions) < MAX_FRAMES:
            entry = {"method": frame[1]}
            if frame[2] is not None:
                entry["line"] = int(frame[2])
            exceptions[-1]["frames"].append(entry)
    return True


def native_line(message, crash, package):
    if message.startswith("Cmdline: ") and not matching_process(message[9:], package):
        return False
    pid = NATIVE_PID.fullmatch(message)
    if pid:
        if not matching_process(pid[2], package):
            return False
        crash.update(pid=int(pid[1]), process=pid[2], frames=[])
    if "process" in crash:
        signal = NATIVE_SIGNAL.match(message)
        if signal:
            crash.update(signal=int(signal[1]), signalName=signal[2], signalCode=int(signal[3]))
        frame = NATIVE_FRAME.match(message)
        if "signal" in crash and frame and len(crash["frames"]) < MAX_FRAMES:
            crash["frames"].append({"library": frame[2], "relativePc": frame[1]})
    return True


def crash_records(raw, package, start_ms, end_ms):
    active = {}
    records = deque(maxlen=MAX_RECORDS)
    recognized_lines = 0
    for line in raw.splitlines():
        match = LOG_LINE.fullmatch(line)
        if match is None:
            continue
        recognized_lines += 1
        seconds, millis, pid, tid, tag, message = match.groups()
        timestamp = int(seconds) * 1000 + int(millis)
        if not start_ms <= timestamp <= end_ms:
            continue
        key = (tag, pid, tid)
        java = tag == "AndroidRuntime"
        if (java and message.startswith("FATAL EXCEPTION: ")) or (not java and message == NATIVE_HEADER):
            crash = {"kind": "java" if java else "native", "timestampMs": timestamp}
            if java:
                crash["pid"] = int(pid)
            active[key] = crash
            continue
        crash = active.get(key)
        if crash is None:
            continue
        confirmed = "process" in crash if java else "signal" in crash
        keep = java_line(message, crash, package) if java else native_line(message, crash, package)
        if not keep:
            del active[key]
        elif not confirmed and ("process" in crash if java else "signal" in crash):
            records.append(crash)
    has_payload = any(line.strip() and not line.startswith("--------- ") for line in raw.splitlines())
    status = "unsupported_format" if has_payload and not recognized_lines else "ok"
    return {"status": status, "records": list(reversed(records))}


def read_adb(adb, *args):
    try:
        result = subprocess.run(
            [*adb, *args], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
            encoding="utf-8", errors="replace", timeout=10, check=True,
        )
    except (OSError, subprocess.SubprocessError):
        return None
    return result.stdout


def installed_version(raw, package):
    if raw is not None:
        for line in raw.splitlines():
            match = PACKAGE_VERSION.fullmatch(line)
            if match is not None and match[1] == package:
                return int(match[2])
    return None


def collect(adb, package, minutes):
    crashes = read_adb(adb, "logcat", "-b", "crash", "-d", "-v", "threadtime", "-v", "epoch",
                       "-t", str(MAX_LOG_LINES), "AndroidRuntime:E", "DEBUG:E", "*:S")
    exits = read_adb(adb, "shell", "dumpsys", "activity", "exit-info", package)
    version = read_adb(adb, "shell", "cmd", "package", "list", "packages", "--show-versioncode",
                       "--user", "current", package)
    clock = read_adb(adb, "shell", "date", "+%s,%3N,%z")
    match = CLOCK.fullmatch(clock.strip()) if clock is not None else None
    if match is None:
        raise ValueError("ADB could not read the device clock. Check the device connection and authorization.")
    end_ms = int(match[1]) * 1000 + int(match[2])
    start_ms = end_ms - minutes * 60_000
    unavailable = {"status": "unavailable", "records": []}
    return {"schemaVersion": 1, "package": package, "installedVersionCode": installed_version(version, package),
            "windowStartMs": start_ms, "windowEndMs": end_ms,
            "exitInfo": exit_records(exits, package, start_ms, end_ms, match[3]) if exits is not None else unavailable,
            "crashBuffer": crash_records(crashes, package, start_ms, end_ms) if crashes is not None else unavailable}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--package", required=True, help="exact Android package name")
    parser.add_argument("--minutes", type=int, default=10, help="look back 1–60 minutes (default 10)")
    parser.add_argument("--serial", help="select a device when several are connected")
    parser.add_argument("--adb", default="adb", help="path to the adb executable")
    parser.add_argument("--output", help="write JSON to a new local file instead of stdout")
    args = parser.parse_args()
    if len(args.package) > 255 or PACKAGE.fullmatch(args.package) is None:
        parser.error("--package must be one Android package name")
    if not 1 <= args.minutes <= 60:
        parser.error("--minutes must be between 1 and 60")

    adb = [args.adb, "-s", args.serial] if args.serial else [args.adb]
    try:
        report = collect(adb, args.package, args.minutes)
    except ValueError as error:
        print(str(error), file=sys.stderr)
        return 1
    try:
        if args.output:
            with open(args.output, "x", encoding="utf-8", newline="\n") as output:
                json.dump(report, output, indent=2)
                output.write("\n")
        else:
            print(json.dumps(report, indent=2))
    except OSError:
        print("Unable to create the output file. Choose a new writable file path.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
