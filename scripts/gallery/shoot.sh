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
adb shell settings put global hide_error_dialogs 1; adb shell am crash com.google.android.apps.nexuslauncher; sleep 20
seek() { for _ in $(seq 1 "${2:-20}"); do [ -n "$(find "$1")" ] && return 0; swipe_up; sleep 1; done; echo "MISSING $1"; return 1; }
# Back to the project's list from wherever it is, by starting the app again.
list() { adb shell am force-stop app.pervestiga; sleep 1; open; [ -z "$(find Wait)" ] || tap Wait; [ -n "$(find "^How many layers")" ] || tap "^Small networks"; waitfor "^How many layers" 20; }
down() { adb shell input swipe 540 1700 540 900 600; sleep 1; }
run() { # a note, its picture's name
  list; tap "^$1" || return; waitfor "Save to cloud" 20; seek "Run" 8; tap "Run"; sleep 6; for _ in $(seq 40); do [ -z "$(find "Stop")" ] && break; sleep 2; done; sleep 3
  to_top; shot "$2-a"; for k in b c d e; do down; shot "$2-$k"; done; }
open; sleep 5; [ -z "$(find Wait)" ] || tap Wait; [ -z "$(find "Open my notes")" ] || tap "Open my notes"
waitfor "^Small networks" 60; shot 01-home; tap "^Small networks"; sleep 2; shot 01-project
run "How many layers" 02-layers; run "Can one wide" 03-wide; run "How narrow" 04-narrow; run "How few" 05-steps
adb shell am force-stop app.pervestiga; sleep 1; open
for t in Figures Data Models Map; do tap "$t" && sleep 5 && shot "06-$t"; done
list; tap "^How many layers"; waitfor "Save to cloud" 20; seek "Terminal" 8; tap "Terminal"; sleep 20; shot 07-term-a
type_text "ls"; adb shell input keyevent 66; sleep 4; type_text "python3 widths.py"; adb shell input keyevent 66; sleep 30; shot 07-term-b; adb shell input keyevent 4; sleep 2; shot 07-term-c
adb shell cmd uimode night no; list; tap "^How many layers"; waitfor "Save to cloud" 20; sleep 2; shot 08-light-a; down; shot 08-light-b
adb logcat -d | grep -A25 "FATAL EXCEPTION" | head -40; ls smoke
