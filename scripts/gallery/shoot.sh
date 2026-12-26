#!/usr/bin/env bash
mkdir -p smoke; demo() { adb shell am broadcast -a com.android.systemui.demo -e command "$@" >/dev/null; }
for f in apks/app-debug-x86_64.apk app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk; do adb install -r $f; done
adb shell settings put global sysui_demo_allowed 1; demo enter; demo clock -e hhmm 0900; demo battery -e level 100 -e plugged false; demo network -e wifi show -e level 4 -e mobile hide; demo notifications -e visible false
adb shell cmd uimode night yes; adb shell settings put global hide_error_dialogs 1; adb shell pm grant app.pervestiga android.permission.POST_NOTIFICATIONS; for a in $(adb shell cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r' | grep / | cut -d/ -f1 | grep -v settings | sort -u); do adb shell pm disable-user --user 0 $a; done; adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS; sleep 45
adb logcat -c; adb shell am instrument -w -e class app.pervestiga.GalleryTest app.pervestiga.test/androidx.test.runner.AndroidJUnitRunner
for f in $(adb shell ls /data/local/tmp | tr -d '\r' | grep png); do adb pull -q /data/local/tmp/$f smoke/ ; done; adb logcat -d | grep -A25 "FATAL EXCEPTION" | head -40; ls smoke
