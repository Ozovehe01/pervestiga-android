#!/usr/bin/env bash
# Films the released app with a real notebook in it, for the demo video. A step that fails is said.
mkdir -p smoke; sed -n '/^shot()/,/^type_text()/p' scripts/smoke.sh > lib.sh; source lib.sh
waitfor() { for _ in $(seq 1 "${2:-30}"); do [ -n "$(find "$1")" ] && return 0; sleep 1; done; echo "MISSING $1"; dump | grep -oE '(text|content-desc)="[^"]+"' | sort -u | head -40; return 1; }
tap() { local xy; xy=$(find "$1" "${2:-first}"); [ -n "$xy" ] || { echo "NO $1"; dump | grep -oE '(text|content-desc)="[^"]+"' | sort -u | head -40; return 1; }; adb shell input tap $xy; }
demo() { adb shell am broadcast -a com.android.systemui.demo -e command "$@" >/dev/null; }
open() { adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n app.pervestiga/.MainActivity >/dev/null; sleep 4; }
seek() { for _ in $(seq 1 "${2:-20}"); do [ -n "$(find "$1")" ] && return 0; swipe_up; sleep 1; done; echo "MISSING $1"; return 1; }
down() { adb shell input swipe 540 1700 540 "${1:-1000}" 700; }
roll() { adb shell "screenrecord --bit-rate 16000000 --time-limit 170 /sdcard/$1.mp4" & T0=$(date +%s.%N); sleep 2; }
mark() { echo "$1 $(echo "$(date +%s.%N) - $T0" | bc)" | tee -a smoke/marks.txt; }
cut() { adb shell pkill -INT screenrecord; wait; sleep 1; adb pull -q "/sdcard/$1.mp4" smoke/; }
adb install -r apks/app-release-x86_64.apk
tar -xzf scripts/film/notes.tgz -C .
adb shell mkdir -p /sdcard/Documents; adb push Pervestiga /sdcard/Documents/ | tail -1
adb shell appops set --uid app.pervestiga MANAGE_EXTERNAL_STORAGE allow
adb shell pm grant app.pervestiga android.permission.POST_NOTIFICATIONS
adb shell settings put global sysui_demo_allowed 1; demo enter; demo clock -e hhmm 0900; demo battery -e level 100 -e plugged false; demo network -e wifi show -e level 4 -e mobile hide; demo notifications -e visible false
adb shell cmd uimode night yes; adb shell settings put global hide_error_dialogs 1; adb shell am crash com.google.android.apps.nexuslauncher; sleep 15
note() { adb shell am force-stop app.pervestiga; sleep 1; open; [ -z "$(find Wait)" ] || tap Wait; waitfor "^Small networks" 30; }
open; sleep 5; [ -z "$(find Wait)" ] || tap Wait; [ -z "$(find "Open my notes")" ] || { tap "Open my notes"; sleep 2; }
# Once before the film, so that the terminal's Linux and its packages are there.
waitfor "^Small networks" 60; tap "^Small networks"; sleep 2; waitfor "^How many layers" 20; tap "^How many layers"; waitfor "Save to cloud" 20; sleep 1; seek "Terminal" 8; tap "Terminal"; sleep 10
say() { type_text "$1"; adb shell input keyevent 66; sleep "$2"; }
say "ls" 25; say "pip install -q numpy" 60; say "clear" 3
note; shot 0-home
roll run; mark home; sleep 1; tap "^Small networks"; mark project; sleep 2.5; tap "^How many layers"; mark note; waitfor "Save to cloud" 20; sleep 2
for _ in 1 2 3 4; do [ -n "$(find "Run")" ] && break; down 1100; sleep 1; done; sleep 1; mark run; tap "Run"; sleep 3; for _ in $(seq 30); do [ -z "$(find "Stop")" ] && break; sleep 1; done; mark ran; sleep 1.5; down 900; sleep 2.5; down 1200; mark result; sleep 3; shot 1-result; cut run
seek "Terminal" 8; sleep 1; roll term; mark terminal; tap "Terminal"; sleep 7; mark type; for c in "python3" "%swidths.py"; do adb shell input text "$c"; sleep 0.4; done; sleep 1; adb shell input keyevent 66; mark enter; sleep 22; shot 2-term; cut term
adb logcat -d | grep -A25 "FATAL EXCEPTION" | head -40; ls -la smoke
