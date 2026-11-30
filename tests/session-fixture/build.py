"""Build the standalone session fixture with the Android SDK and a JDK."""

import argparse
from pathlib import Path
import subprocess
import zipfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk", required=True, type=Path)
    parser.add_argument("--java", required=True, type=Path)
    parser.add_argument("--debug-keystore", type=Path, default=Path.home() / ".android/debug.keystore")
    parser.add_argument("--out", type=Path, default=Path(".tools/session-fixture"))
    args = parser.parse_args()
    source = Path(__file__).resolve().parent
    app = source.parents[1] / "app/src/main/java/dev/posedmcp"
    out = args.out.resolve()
    for folder in ("classes", "dex"):
        (out / folder).mkdir(parents=True, exist_ok=True)
    android = args.sdk / "platforms/android-36/android.jar"
    bt = args.sdk / "build-tools/36.0.0"
    java = args.java / "bin"

    def run(*command):
        subprocess.run([str(part) for part in command], check=True)

    sources = [app / sub for sub in (
        "Logx.java", "ipc/Wire.java", "ipc/BridgeClient.java", "ipc/BridgeServer.java",
        "mcp/HttpTransport.java", "mcp/SessionServer.java", "mcp/McpTool.java",
        "a11y/AccessibilityBridge.java", "a11y/TouchGesture.java", "state/EventStore.java",
        "state/SavedHook.java", "state/HookRecordStore.java",
    )]
    run(java / "javac", "--release", "17", "-encoding", "UTF-8", "-cp", android,
        "-d", out / "classes", *sources, *sorted((source / "src").rglob("*.java")))
    run(java / "jar", "cf", out / "fixture.jar", "-C", out / "classes", ".")
    run(java / "java", "-cp", bt / "lib/d8.jar", "com.android.tools.r8.D8",
        "--min-api", "31", "--lib", android, "--output", out / "dex", out / "fixture.jar")
    run(bt / "aapt2", "compile", "--dir", source / "res", "-o", out / "resources.zip")
    run(bt / "aapt2", "link", "-I", android, "--manifest", source / "AndroidManifest.xml",
        "-o", out / "unsigned.apk", out / "resources.zip")
    with zipfile.ZipFile(out / "unsigned.apk", "a", compression=zipfile.ZIP_STORED) as apk:
        apk.write(out / "dex/classes.dex", "classes.dex")
    run(bt / "zipalign", "-f", "4", out / "unsigned.apk", out / "aligned.apk")
    run(java / "java", "-jar", bt / "lib/apksigner.jar", "sign", "--ks", args.debug_keystore,
        "--ks-pass", "pass:android", "--key-pass", "pass:android", "--out", out / "fixture.apk",
        out / "aligned.apk")
    print(out / "fixture.apk")


if __name__ == "__main__":
    main()
