import json
from datetime import datetime, timezone
import unittest
from unittest.mock import patch

from tools import collect_app_crash as collector


PACKAGE = "dev.example.app"
START = int(datetime(2026, 12, 9, 2, 40, 10, tzinfo=timezone.utc).timestamp()) * 1000
END = START + 60_000
SECONDS = START // 1000


def log(message, pid=41, tid=42, tag="AndroidRuntime", seconds=SECONDS):
    return f"{seconds}.200  {pid}  {tid} E {tag}: {message}\n"


def java_crash(process, pid=41, seconds=SECONDS):
    return "".join(log(message, pid=pid, seconds=seconds) for message in (
        "FATAL EXCEPTION: private_thread_name",
        f"Process: {process}, PID: {pid}",
        "java.lang.IllegalStateException: https://private.example/?token=secret",
        "\tat dev.example.Activity.run(PrivateName.java:51)",
        "Caused by: java.io.IOException: /sdcard/private/user-file.txt",
        "\tat dev.example.Worker.<init>(Native Method)",
        "\tat dev.example.Worker.read(/sdcard/private/PrivateName.java:17)",
    ))


class CrashEvidenceTest(unittest.TestCase):
    def test_java_keeps_only_target_process_and_structured_stack(self):
        raw = java_crash(PACKAGE + ".other", pid=81)
        raw += java_crash(PACKAGE, pid=33, seconds=SECONDS - 20)
        raw += java_crash(PACKAGE + ":worker")
        raw += java_crash(PACKAGE + "2")
        raw += (log("FATAL EXCEPTION: main", pid=17)
                + log(f"Process: {PACKAGE}, PID: 41", pid=17))
        data = collector.crash_records(raw, PACKAGE, START, END)
        self.assertEqual(data, {"status": "ok", "records": [{
            "kind": "java", "pid": 41, "process": PACKAGE + ":worker", "timestampMs": START + 200,
            "exceptions": [
                {"type": "java.lang.IllegalStateException", "frames": [
                    {"method": "dev.example.Activity.run", "line": 51},
                ]},
                {"type": "java.io.IOException", "frames": [{"method": "dev.example.Worker.<init>"}]},
            ],
        }]})

    def test_native_does_not_leak_dump_contents_or_other_processes(self):
        lines = (collector.NATIVE_HEADER, f"Cmdline: {PACKAGE}",
                 f"pid: 66, tid: 67, name: private_thread  >>> {PACKAGE} <<<",
                 "signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0xdeadbeef",
                 "Abort message: 'private-record'", "    x0 ffffff", "backtrace:",
                 "    #00 pc 00000abc  /data/app/private/com.example/base.apk!libproject.so (raw_name+4)")
        raw = "".join(log(line, tag="DEBUG") for line in lines)
        raw += "".join(log(line.replace(PACKAGE, PACKAGE + ".other"), tag="DEBUG") for line in lines)
        data = collector.crash_records(raw, PACKAGE, START, END)
        self.assertEqual(data, {"status": "ok", "records": [{
            "kind": "native", "pid": 66, "process": PACKAGE, "timestampMs": START + 200,
            "signal": 11, "signalName": "SIGSEGV", "signalCode": 1,
            "frames": [{"library": "libproject.so", "relativePc": "00000abc"}],
        }]})

    def test_exit_reason_requires_package_section_and_window(self):
        def exit_info(process, pid, date):
            return ("        ApplicationExitInfo #0:\n"
                    f"          timestamp={date} pid={pid} realUid=10137 packageUid=10137 definingUid=10137 user=0\n"
                    f"          process={process} reason=4 (APP CRASH(EXCEPTION)) subreason=0 (UNKNOWN) status=0\n"
                    "          importance=100 description=private-message trace=/private/trace\n")

        now = "2026-12-09 10:40:11.123"
        raw = "ACTIVITY MANAGER PROCESS EXIT INFO (dumpsys activity exit-info)\n"
        raw += "  package: dev.other.app\n" + exit_info(PACKAGE, 41, now)
        raw += f"  package: {PACKAGE}\n" + exit_info(PACKAGE + ":worker", 42, now)
        raw += exit_info(PACKAGE + ".other", 43, now)
        raw += exit_info(PACKAGE, 44, "2026-12-09 10:39:41.123")
        self.assertEqual(collector.exit_records(raw, PACKAGE, START, END, "+0800"), {
            "status": "ok", "records": [{"process": PACKAGE + ":worker", "pid": 42,
                                          "timestampMs": START + 1123, "reason": 4,
                                          "status": 0, "subreason": 0}],
        })

    def test_newest_records_and_frame_count_are_bounded(self):
        raw = ""
        for pid in range(200, 240):
            raw += java_crash(PACKAGE, pid=pid)
            raw += log("\tat dev.example.App.method(Example.java:42)", pid=pid) * 90
        data = collector.crash_records(raw, PACKAGE, START, END)
        self.assertEqual(len(data["records"]), collector.MAX_RECORDS)
        self.assertEqual(data["records"][0]["pid"], 239)
        for crash in data["records"]:
            self.assertEqual(sum(len(cause["frames"]) for cause in crash["exceptions"]), collector.MAX_FRAMES)

    def test_read_failed_is_distinct_from_no_matching_record(self):
        with patch.object(collector, "read_adb", side_effect=[None, collector.EXIT_HEADER,
                                                               "package:dev.example.application versionCode:77\n"
                                                               "package:dev.example.app versionCode:26\n",
                                                               f"{SECONDS},000,+0000"]):
            report = collector.collect(["adb"], PACKAGE, 1)
        self.assertEqual(report["crashBuffer"], {"status": "unavailable", "records": []})
        self.assertEqual(report["exitInfo"], {"status": "ok", "records": []})
        self.assertEqual(report["installedVersionCode"], 26)
        self.assertNotIn("dev.example.application", json.dumps(report))
        self.assertEqual(collector.crash_records("vendor raw format", PACKAGE, START, END)["status"],
                         "unsupported_format")


if __name__ == "__main__":
    unittest.main()
