#!/usr/bin/env bash
# Pictures of the released app with a real notebook in it. Every step is tried; one that fails is said.
mkdir -p smoke; sed -n '/^shot()/,/^type_text()/p' scripts/smoke.sh > lib.sh; source lib.sh
waitfor() { for _ in $(seq 1 "${2:-30}"); do [ -n "$(find "$1")" ] && return 0; sleep 1; done; echo "MISSING $1"; shot "missing-$(echo "$1" | tr -cd 'a-zA-Z0-9')"; dump | grep -oE '(text|content-desc)="[^"]+"' | sort -u | head -40; return 1; }
tap() { local xy; xy=$(find "$1" "${2:-first}"); [ -n "$xy" ] || { echo "NO $1"; dump | grep -oE '(text|content-desc)="[^"]+"' | sort -u | head -40; return 1; }; adb shell input tap $xy; sleep 2; }
demo() { adb shell am broadcast -a com.android.systemui.demo -e command "$@" >/dev/null; }
open() { adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n app.pervestiga/.MainActivity >/dev/null; sleep 4; }
adb install -r apks/app-release-x86_64.apk
tar -xzf scripts/gallery/notes.tgz -C .
adb shell mkdir -p /sdcard/Documents; adb push Pervestiga /sdcard/Documents/ | tail -1
adb shell appops set --uid app.pervestiga MANAGE_EXTERNAL_STORAGE allow
adb shell pm grant app.pervestiga android.permission.POST_NOTIFICATIONS
adb shell settings put global sysui_demo_allowed 1; demo enter; demo clock -e hhmm 0900; demo battery -e level 100 -e plugged false; demo network -e wifi show -e level 4 -e mobile hide; demo notifications -e visible false
adb shell cmd uimode night yes; adb shell wm size; adb shell wm density
open; sleep 5; [ -n "$(find "Open my notes")" ] && tap "Open my notes"
waitfor "^How many layers" 60; sleep 2; shot 01-home
run() { # a note, its picture's name
  to_top; tap "^$1" || return; waitfor "Save to cloud" 20; to_bottom; to_top; seek "Run" 8; tap "Run"; sleep 5; for _ in $(seq 60); do [ -z "$(find "Stop")" ] && break; sleep 2; done; sleep 3
  to_top; shot "$2-a"; for k in b c d e; do adb shell input swipe 540 1700 540 900 600; sleep 1; shot "$2-$k"; done; to_top; back; sleep 1; }
seek() { for _ in $(seq 1 "${2:-20}"); do [ -n "$(find "$1")" ] && return 0; swipe_up; sleep 1; done; echo "MISSING $1"; return 1; }
run "How many layers" 02-layers; run "Can one wide" 03-wide; run "How narrow" 04-narrow; run "How few" 05-steps
for t in Map Figures Data Models; do tap "$t" && sleep 4 && shot "06-$t"; done; tap "Notes"
to_top; tap "^How many layers" && waitfor "Save to cloud" 20; to_top; seek "Terminal" 8; tap "Terminal"; sleep 25; shot 07-term-a
type_text "ls -R"; adb shell input keyevent 66; sleep 5; shot 07-term-b; adb shell input keyevent 4; sleep 2; shot 07-term-c
back; to_top; adb shell cmd uimode night no; sleep 4; shot 08-light-a; adb shell input swipe 540 1700 540 900 600; sleep 1; shot 08-light-b
adb logcat -d | grep -A25 "FATAL EXCEPTION" | head -40; ls smoke
