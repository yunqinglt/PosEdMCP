# File system device probe

This instrumentation APK calls the production tool in the application process. Its test double
records or denies approval without interacting with the user's confirmation overlay. It operates
only on disposable cache and external files. The optional root probe uses a pre-created, root-only
scratch directory and the production root backend. Do not pass a directory containing user files.

```powershell
.\gradlew.bat :app:assembleDebug :app:lintDebug
python tests/file-system-fixture/build.py --sdk E:/SDK --java 'C:/Program Files/Java/jdk-22'
adb -s SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
adb -s SERIAL install -t .tools/file-system-fixture/probe.apk
adb -s SERIAL shell am instrument -w dev.posedmcp.filetests/.FileSystemProbe
adb -s SERIAL uninstall dev.posedmcp.filetests
```

To exercise the root route, pass `-e rootDir /data/local/tmp/<test-directory>` before the
instrumentation component. Use a new root-owned directory with mode 0700 and create `linked.txt`
with a second hard link to it. Remove the test files and the empty directory afterward. The application must already have
root available through its backend. No device reboot or change to root-manager authorization
is needed for the probe. The simulated approvals are not a test of overlay interaction.
