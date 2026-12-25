#!/usr/bin/env bash
# The app uninstalled and installed again on the emulator (CI): its notes, projects and files must all be
# there (app/src/androidTest InstalledAgainTest.kt, a step at a time).
#   scripts/reinstall.sh <app-debug.apk> <app-debug-androidTest.apk>
set -uo pipefail
mkdir -p smoke
API=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
fresh() { adb uninstall app.pervestiga >/dev/null 2>&1; adb install "$1" >/dev/null && adb install -r "$2" >/dev/null || { echo "::error::could not install the APKs"; exit 1; }; }
allow() { if [ "$API" -ge 30 ]; then adb shell appops set --uid app.pervestiga MANAGE_EXTERNAL_STORAGE allow; else adb shell pm grant app.pervestiga android.permission.WRITE_EXTERNAL_STORAGE; fi; }
step() {
  adb shell am instrument -w -r -e class app.pervestiga.InstalledAgainTest -e step "$1" app.pervestiga.test/androidx.test.runner.AndroidJUnitRunner > "smoke/reinstall-$1.txt" 2>&1
  adb logcat -d > "smoke/logcat-reinstall-$1.txt"
  if grep -q "^OK (" "smoke/reinstall-$1.txt" && ! grep -q 'STATUS_CODE: -2\|Process crashed' "smoke/reinstall-$1.txt"; then echo "$1: ok"
  else echo "::error::installed again, step $1 failed"; grep -E "Error|Exception|InstalledAgainTest|never" "smoke/reinstall-$1.txt" | head -20; grep "Pervestiga" "smoke/logcat-reinstall-$1.txt" | tail -20; exit 1; fi
}
adb shell rm -rf /sdcard/Documents/Pervestiga
adb logcat -c
fresh "$1" "$2"
[ "$API" -ge 30 ] || allow # before Android 11 it can write there only with the user's yes
step leave
adb shell find /sdcard/Documents/Pervestiga -type f | sort | tee smoke/reinstall-left.txt
fresh "$1" "$2"; step installed
allow; step allowed
adb uninstall app.pervestiga.test >/dev/null 2>&1; adb uninstall app.pervestiga >/dev/null 2>&1
adb shell rm -rf /sdcard/Documents/Pervestiga
echo "installed again: ok (Android API $API)"
