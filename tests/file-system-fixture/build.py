"""Build the instrumentation APK against the current PosEdMCP debug build."""
import argparse
import os
from pathlib import Path
import subprocess
import zipfile

parser = argparse.ArgumentParser()
parser.add_argument("--sdk", required=True, type=Path)
parser.add_argument("--java", required=True, type=Path)
parser.add_argument("--out", type=Path, default=Path(".tools/file-system-fixture"))
args = parser.parse_args()
root = Path(__file__).resolve().parents[2]
source = Path(__file__).resolve().parent
out = args.out.resolve()
for folder in ("classes", "dex"):
    (out / folder).mkdir(parents=True, exist_ok=True)
android = args.sdk / "platforms/android-36/android.jar"
bt = args.sdk / "build-tools/36.0.0"
java = args.java / "bin"
app = root / "app/build/intermediates/compile_app_classes_jar/debug/bundleDebugClassesToCompileJar/classes.jar"

def run(*command):
    subprocess.run([str(x) for x in command], check=True)

run(java / "javac.exe", "--release", "17", "-encoding", "UTF-8", "-cp",
    os.pathsep.join(map(str, (android, app))), "-d", out / "classes", source / "FileSystemProbe.java")
run(java / "jar.exe", "cf", out / "probe.jar", "-C", out / "classes", ".")
run(java / "java.exe", "-cp", bt / "lib/d8.jar", "com.android.tools.r8.D8",
    "--min-api", "31", "--lib", android, "--classpath", app, "--output", out / "dex", out / "probe.jar")
run(bt / "aapt2.exe", "link", "-I", android, "--manifest", source / "AndroidManifest.xml",
    "-o", out / "unsigned.apk")
with zipfile.ZipFile(out / "unsigned.apk", "a", compression=zipfile.ZIP_STORED) as apk:
    apk.write(out / "dex/classes.dex", "classes.dex")
run(bt / "zipalign.exe", "-f", "4", out / "unsigned.apk", out / "aligned.apk")
run(java / "java.exe", "-jar", bt / "lib/apksigner.jar", "sign",
    "--ks", Path.home() / ".android/debug.keystore", "--ks-pass", "pass:android",
    "--key-pass", "pass:android", "--out", out / "probe.apk", out / "aligned.apk")
print(out / "probe.apk")
