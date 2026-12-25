#!/usr/bin/env bash
# Emulator smoke test (CI): install the APK and, with no account, write a note, run Python and find
# it all again after the app was closed; what needs an account (sync, sharing, the Assistant) asks for
# one and lets go of it; then the sign in (Continue with Google opens Credential Manager) -> create
# account screens. All by their accessible names, saving a screenshot of each to
# smoke/. With a throwaway account (PV_USER/PV_PASS): sign in, write a note,
# run Python/JS/TS on the device, Stop a runaway run, Ruff Autofix, figures and charts (own
# screen, downloads), math preview, the Map.
# Fails if the app crashes.
set -euo pipefail
APK=${1:-pervestiga.apk}
mkdir -p smoke
trap 'adb logcat -d > smoke/logcat-smoke.txt 2>/dev/null' EXIT
adb install -r "$APK"
adb logcat -c
shot() { adb exec-out screencap -p > "smoke/$1.png"; }
dump() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml; }
# Centre of the nodes whose text or content-desc is exactly $1 (or starts with it, written ^text) ($2 = which one: first|last).
find() {
  python3 - "$1" "${2:-first}" "$(dump)" <<'PY'
import re, sys
import xml.etree.ElementTree as ET
want, which, xml = sys.argv[1], sys.argv[2], sys.argv[3]
hits = []
# A real XML parse: attribute values may hold '>' or quotes (the Python symbol row has '"').
try:
    nodes = ET.fromstring(xml[xml.index("<hierarchy"):]).iter("node")
except (ValueError, ET.ParseError):
    nodes = []
for n in nodes:
    t, d = n.get("text", ""), n.get("content-desc", "")
    if want in (t, d) or (want.startswith("^") and t.startswith(want[1:])):
        x1, y1, x2, y2 = map(int, re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', n.get("bounds", "")).groups())
        hits.append(f"{(x1 + x2) // 2} {(y1 + y2) // 2}")
if hits: print(hits[0] if which == "first" else hits[-1])
PY
}
# Wait up to $2 seconds for $1 to be on screen.
waitfor() {
  for _ in $(seq 1 "${2:-30}"); do [ -n "$(find "$1")" ] && return 0; sleep 1; done
  echo "timed out waiting for: $1"; shot "timeout-$(echo "$1" | tr -cd 'a-zA-Z0-9')"; dump | head -c 4000; exit 1
}
tap() {
  local xy; xy=$(find "$1" "${2:-first}")
  [ -n "$xy" ] || { echo "not found on screen: $1"; dump | head -c 3000; exit 1; }
  adb shell input tap $xy
  sleep 2
}
alive() { adb shell pidof app.pervestiga >/dev/null || { echo "app is not running (crash?)"; adb logcat -d | grep -A30 "FATAL EXCEPTION" | tail -60; exit 1; }; }
clear_field() { adb shell input keyevent KEYCODE_MOVE_END; adb shell input keyevent $(printf 'KEYCODE_DEL %.0s' $(seq 1 40)); }
# Screen size (the CI emulator is 320x640): swipes are fractions of it.
read -r W H < <(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1 | tr x ' ')
swipe_up() { adb shell input swipe $((W / 2)) $((H * 3 / 4)) $((W / 2)) $((H / 4)) 200; } # content moves up (scroll down)
to_top() { for _ in 1 2 3 4 5 6; do adb shell input swipe $((W / 2)) $((H / 4)) $((W / 2)) $((H * 3 / 4)) 150; done; sleep 1; }
to_bottom() { for _ in 1 2 3 4 5 6; do swipe_up; done; sleep 1; }
# Like waitfor, but scrolls down while waiting: for things below the fold (a new code block).
seek() {
  for _ in $(seq 1 "${2:-20}"); do [ -n "$(find "$1")" ] && return 0; swipe_up; sleep 1; done
  echo "timed out seeking: $1"; shot "timeout-$(echo "$1" | tr -cd 'a-zA-Z0-9')"; dump | head -c 4000; exit 1
}
# Scrolls up a fifth of the screen at a time until $1 is on screen: for a block's header row
# (its Run button sits above the code, so a tall block's header is off screen after to_bottom).
seek_up() {
  for _ in $(seq 1 "${2:-10}"); do [ -n "$(find "$1")" ] && return 0; adb shell input swipe $((W / 2)) $((H * 2 / 5)) $((W / 2)) $((H * 3 / 5)) 300; sleep 1; done
  echo "timed out seeking up: $1"; shot "timeout-up-$(echo "$1" | tr -cd 'a-zA-Z0-9')"; dump | head -c 4000; exit 1
}
back() { adb shell input keyevent 4; sleep 2; }
focus() { adb shell dumpsys window | grep -E "mCurrentFocus" | head -1; }
type_text() { adb shell "input text '$(echo "$1" | sed "s/ /%s/g")'"; sleep 1; }

# Start it the way the launcher icon does (MAIN/LAUNCHER), so the task's root intent matches the
# relaunch after process death below; a bare -n start makes that relaunch stack a fresh activity on top.
adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n app.pervestiga/.MainActivity
sleep 8; alive
# No account is needed for a note, its cells, or finding them again: the app opens on the notes.
waitfor "New note" 30; alive; shot 1-home
[ -z "$(find "Continue with Google")" ] || { echo "::error::the app asks to sign in before anything needs it"; exit 1; }
tap "New note"; waitfor "Experiment note" 20
type_text "Phone only"; sleep 1
tap "Experiment note"; type_text "Kept here"; back
tap "Add code"; waitfor "Code 1" 20
tap "Code 1"; type_text "print(6*7)"; back
waitfor "Python" 10; to_bottom; seek_up "Run"; tap "Run" last; waitfor "^42" 120; alive; shot 1b-ran
# Changed code runs again by itself once the keyboard is put away.
tap "Code 1"; adb shell input keyevent KEYCODE_MOVE_HOME; type_text "print(6*8);"; back; waitfor "^48" 60; alive; shot 1b-ran-again; echo "changed code ran again by itself: ok"
to_top; waitfor "Sync this note" 10; shot 1c-note
# Each thing that needs an account says so, and Not now goes back to the same note.
tap "Sync this note"; waitfor "Sign in to sync notes with your account." 10; shot 1d-sync-asks; tap "Not now"
waitfor "Sync this note" 10; tap "Share"; waitfor "Sign in to share a note." 10; back
waitfor "Sync this note" 10; tap "Assistant"; waitfor "Sign in to use the Assistant." 10; shot 1e-assistant-asks; back
sleep 3; adb shell am force-stop app.pervestiga; sleep 1
adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n app.pervestiga/.MainActivity; sleep 5
seek "Phone only" 30; alive; tap "Phone only"; waitfor "Sync this note" 20; to_bottom; seek_up "^48"; echo "note, code and output are still there: ok"
# Uninstalled and installed again: the note is found by itself, and opened once Android has the user's yes.
adb shell find /sdcard/Documents/Pervestiga -type f | sort | tee smoke/notes-folder.txt
adb logcat -c; adb uninstall app.pervestiga
# As when some time has passed: Android has seen that the files were left behind.
for _ in $(seq 30); do adb logcat -d | grep -q "Orphaned .*app.pervestiga" && break; sleep 1; done
adb install "$APK"
adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n app.pervestiga/.MainActivity
waitfor "Open my note" 40; alive; shot 1g-installed-again
tap "Open my note"; sleep 2; shot 1h-androids-question; waitfor "^Allow access to manage" 15; tap "^Allow access to manage"
# The app comes back by itself, with the note.
waitfor "Phone only" 30; alive; [ -z "$(find "Open my note")" ] || { echo "::error::it still asks"; exit 1; }
shot 1i-notes-back; tap "Phone only"; waitfor "Sync this note" 20; to_bottom; seek_up "^48"; echo "installed again, note, code and output are back: ok"
to_top; back; to_top; waitfor "Settings and usage" 20; tap "Settings and usage"; waitfor "Sync all notes on this phone" 20; shot 1f-settings
tap "Sign in"; waitfor "Continue with Google" 20; alive; shot 2-sign-in
if dump | grep -qF "Run the experiment."; then echo "::error::the web's landing is shown in the app"; exit 1; fi
# Continue with Google: the button must hand over to Android's Credential Manager.
# (A real Google account can't be used by automation, so the sign-in itself isn't completed here.)
adb logcat -c
tap "Continue with Google"; sleep 6; shot 2b-google
{ echo "focus after tap: $(focus)"; adb logcat -d | grep -iE "CredentialManager|credentials|GetSignInWithGoogle|GoogleId|identity" | grep -v "^--" | head -40; } > smoke/google.txt || true
cat smoke/google.txt
grep -q "GoogleIdService" smoke/google.txt || { echo "::error::Continue with Google did not reach Credential Manager's Google provider"; exit 1; }
if focus | grep -q "app.pervestiga/"; then
  echo "google: no system sheet in front; app message: $(dump | grep -o 'text="[^"]*"' | grep -iE 'google|credential|account' | head -3 | tr '\n' ' ')"
else
  echo "google: Credential Manager UI in front ($(focus))"; back
fi
alive; [ -z "$(find "Dismiss")" ] || tap "Dismiss"
waitfor "Create an account" 10
adb shell settings put secure show_ime_with_hard_keyboard 1 || true
tap "Email or username"; alive; shot 2-typing; adb shell input keyevent 4; sleep 1; alive; shot 2-typed
tap "Create an account"; alive; shot 3-create-account
tap "Email"; type_text "not-an-email"; adb shell input keyevent 4; sleep 1; tap "Create account" last; alive
waitfor "Password needs at least 8 characters." 5; shot 4-validation
adb shell "cmd uimode night yes" || true
sleep 3; alive; shot 5-dark
adb shell "cmd uimode night no" || true

# Signed in (only when CI is given a throwaway test account): sign in by @username,
# write a note with a [[link]]-free body, run Python on the device, find it by search.
if [ -n "${PV_USER:-}" ] && [ -n "${PV_PASS:-}" ]; then
  tap "I have an account"; sleep 1
  tap "Email or username"; clear_field; type_text "$PV_USER"
  tap "Password"; clear_field; type_text "$PV_PASS"; adb shell input keyevent 4; sleep 1
  tap "Sign in" last
  waitfor "New note" 30; alive; shot 6-home
  tap "New note"; waitfor "Experiment note" 20
  type_text "Smoke test note"; sleep 1
  tap "Experiment note"; type_text 'Hypothesis: it runs. $E=mc^2$'; adb shell input keyevent 4; sleep 2
  tap "Add code"; waitfor "Code 1" 20
  tap "Code 1"; type_text "print(6*7)"; adb shell input keyevent 4; sleep 2
  waitfor "Python" 10; shot 7-note
  tap "Run"; waitfor "^42" 120; alive; shot 8-ran
  # Stop really stops a runaway Python run (its process is killed)
  to_bottom; tap "Add code"; seek "Code 2"
  tap "Code 2"; type_text "import os"; adb shell input keyevent 66; type_text "while True: pass"; back
  to_bottom; tap "Run" last; waitfor "Stop" 30; sleep 2; shot 8d-running; tap "Stop"; waitfor "^Stopped" 15; alive; shot 8e-stopped
  # Ruff Autofix on the device: the unused `import os` goes, the loop stays
  to_bottom; waitfor "Autofix" 15; tap "Autofix"; sleep 2
  waitfor "^while True: pass" 10
  [ -z "$(find "^import os")" ] || { echo "::error::Autofix left the unused import"; shot timeout-autofix; exit 1; }
  shot 8f-autofixed; echo "ruff autofix: ok"
  # The note's text saved ("Saved" shows until the note screen is left: the viewer below replaces it).
  to_top; waitfor "Saved" 10
  # Rich outputs: a matplotlib figure and a Plotly chart under the block, saved to Storage; each
  # opens on its own screen and downloads (PNG, then the chart as PDF) into Downloads/Pervestiga.
  to_bottom; tap "Add code"; seek "Code 3"
  tap "Code 3"
  for line in "import matplotlib.pyplot as plt" "plt.plot([1,2,3],[3,1,2])" "plt.show()" "import plotly.express as px" "px.scatter(x=[1,2,3],y=[4,1,2]).show()"; do
    type_text "$line"; adb shell input keyevent 66
  done
  back; to_bottom; seek_up "Run"; tap "Run" last
  seek "Open" 90; alive; shot 8g-outputs
  tap "Open"; waitfor "Download" 30
  # Whichever output's Open was on screen, step back to the first (the figure).
  for _ in 1 2 3; do [ -n "$(find "Prev")" ] || break; tap "Prev"; done
  waitfor "^Figure" 10; shot 8h-figure-viewer
  tap "Download"; waitfor "^Saved to Downloads/Pervestiga/" 30; echo "figure download: ok"
  tap "Next"; waitfor "^Plotly chart" 20; sleep 2; shot 8i-chart-viewer
  tap "PNG"; waitfor "PDF" 10; tap "PDF"; tap "Download"; waitfor "^Saved to Downloads/Pervestiga/" 30; alive; shot 8j-chart-pdf; echo "chart pdf download: ok"
  # Back on the same note at the same spot (Note.kt rememberRestoredScrollState): the outputs' Open
  # is on screen again without scrolling, and the top of the note (its Outcome row) is not.
  tap "Back to note"; waitfor "Open" 20; sleep 2
  [ -n "$(find "Open")" ] && [ -z "$(find "Outcome")" ] || { echo "::error::Back to note did not return to the same place in the note"; shot back-to-note; dump | head -c 3000; exit 1; }
  shot 8k-back-same-spot; echo "back to note at the same spot: ok"
  to_top; [ -n "$(find "Preview")" ] || to_top # the note is taller now (two figures under Code 3)
  waitfor "Preview" 10
  tap "Preview"; waitfor "E=mc^2" 10; shot 9-preview-math
  tap "Successful"; sleep 2
  tap "All notes"; waitfor "Smoke test note" 20; shot 10-list
  # The map: one dot for the one note, legend, tap the dot to open it
  tap "Map"; waitfor "Sub-note" 20; waitfor "Map of 1 notes" 20; sleep 1; shot 10b-map
  tap "Map of 1 notes"; waitfor "Preview" 20; alive; shot 10c-map-opened
  tap "All notes"; waitfor "Smoke test note" 20
  # A note in a project: leaving the app (process killed, task still in Recents) and coming back
  # reopens that note; deleting it then stays in the project, not All notes.
  seek "New project"; tap "New project"; waitfor "Project name" 10; type_text "Smoke project"; tap "OK"; waitfor "Smoke project" 20
  tap "Smoke project"; waitfor "Rename" 20
  tap "New note"; waitfor "Experiment note" 20; type_text "Filed note"; sleep 3
  adb shell input keyevent KEYCODE_HOME; sleep 2; adb shell am kill app.pervestiga; sleep 2
  adb shell pidof app.pervestiga >/dev/null && echo "process still alive after am kill" || echo "process killed while in Recents"
  adb shell monkey -p app.pervestiga -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 # = tapping the icon / the Recents card
  waitfor "Preview" 60; waitfor "Filed note" 20; alive; shot 11b-restored
  tap "More"; waitfor "Delete note" 10; tap "Delete note"; waitfor "OK" 10; tap "OK" # Delete note lives in the ⋮ menu
  waitfor "Rename" 20; waitfor "Smoke project" 10; alive; shot 11c-deleted-in-project
  tap "Delete"; waitfor "OK" 10; tap "OK"; waitfor "New project" 20; to_top
  tap "Search"; type_text "hypothesis"; sleep 3; waitfor "Smoke test note" 10; shot 11-search
  adb shell input keyevent 4; sleep 1
  tap "Settings and usage"; waitfor "@${PV_USER}" 10; shot 12-settings
  tap "Sign out"; waitfor "Sign out?" 10; tap "Sign out" last; waitfor "Sign in" 30; alive; shot 13-signed-out
fi
# Only the app's own crashes fail the smoke (the uiautomator dump tool can NPE on a screen that is changing).
adb logcat -d > smoke/logcat-smoke.txt
bash scripts/app-crashes.sh smoke/logcat-smoke.txt > smoke/app-crashes.txt || { echo "app crash in logcat"; head -80 smoke/app-crashes.txt; exit 1; }
echo "smoke: ok"
