#!/usr/bin/env bash
# Instrumented tests on the emulator (CI): the native engines on real Android
# (app/src/androidTest). Installs the debug app + its test APK, runs them, saves
# logcat (and any seccomp kills from the kernel log) to smoke/, and removes both
# apps so the smoke test starts from a clean release install.
#   scripts/instrumented.sh <app-debug.apk> <app-debug-androidTest.apk> [expected ABI]
# With an ABI (armeabi-v7a under the emulator's ARM translation), fails unless the app
# was installed as that ABI, so the tests really ran its native code. ONLY=<class> runs just that one.
set -uo pipefail
mkdir -p smoke
adb root >/dev/null 2>&1 || true # google_apis images allow root: lets us read the kernel log
# adb root restarts the device's adb, which can leave it "offline" for a while: wait until it answers.
ready() { timeout 90 adb wait-for-device && for _ in $(seq 1 45); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && return 0; sleep 2; done; return 1; }
installed=""
for attempt in 1 2 3; do
  ready || true
  if adb install -r "$1" && adb install -r "$2"; then installed=1; break; fi
  echo "install attempt $attempt failed; reconnecting"; adb reconnect offline >/dev/null 2>&1 || true; sleep 5
done
[ -n "$installed" ] || { echo "::error::could not install the test APKs"; exit 1; }
if [ -n "${3:-}" ]; then
  got=$(adb shell dumpsys package app.pervestiga | grep -oE 'primaryCpuAbi=[^ ]+' | head -1 | cut -d= -f2 | tr -d '\r')
  echo "installed as: $got (device ABIs: $(adb shell getprop ro.product.cpu.abilist | tr -d '\r'))"
  [ "$got" = "$3" ] || { echo "::error::app installed as '$got', expected $3"; exit 1; }
fi
adb logcat -c
adb shell am instrument -w -r ${ONLY:+-e class $ONLY} app.pervestiga.test/androidx.test.runner.AndroidJUnitRunner > smoke/instrumented.txt 2>&1
grep -vE '^INSTRUMENTATION_STATUS(_CODE)?: (class|current|id|numtests|stream=$)' smoke/instrumented.txt | grep -vE '^INSTRUMENTATION_STATUS_CODE' | head -150
adb logcat -d > smoke/logcat-instrumented.txt
echo "--- logcat: crashes, Python, Ruff ---"
grep -E "FATAL|AndroidRuntime|PythonService|chaquopy|python|SIGSYS|seccomp|libruff|LinuxTest|avc: *denied.*app.pervestiga" smoke/logcat-instrumented.txt | grep -v "^--" | head -80
echo "--- the app's crashes (python_nativeCrashSaysWhatHappened aborts once on purpose) ---"
bash scripts/app-crashes.sh smoke/logcat-instrumented.txt | head -120 || true
# Native crashes' full tombstones (abort message, every thread, memory map), for the artifact.
adb shell 'for f in /data/tombstones/tombstone_[0-9][0-9]; do [ -f "$f" ] && echo "=== $f" && cat "$f"; done' > smoke/tombstones.txt 2>&1 || true
echo "--- kernel log: seccomp ---"
adb shell dmesg 2>/dev/null | grep -iE "seccomp|audit.*1326|SIGSYS" | tail -20 || true
adb uninstall app.pervestiga.test >/dev/null 2>&1 || true
adb uninstall app.pervestiga >/dev/null 2>&1 || true
adb unroot >/dev/null 2>&1 || true
if grep -q "^OK (" smoke/instrumented.txt && ! grep -q "FAILURES!!!\|INSTRUMENTATION_FAILED\|Process crashed" smoke/instrumented.txt; then
  echo "instrumented: $(grep '^OK (' smoke/instrumented.txt)"
else
  echo "::error::instrumented tests failed: $(grep -E '^Tests run' smoke/instrumented.txt)"; exit 1
fi
