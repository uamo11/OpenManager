#!/usr/bin/env bash
# The code editor with a real Gboard (an emulator with Google's apps): what is typed on its keys is
# what the text gets ("print" became "primer", user report, 3.8.5), and its two swipes still work:
# along the spacebar (moves the cursor) and from the backspace key (deletes words).
# With the corrections turned on in the editor's preferences the same words do change: that shows
# that this test can see a correction.
set -u
PKG=com.y.om
EDITOR=$PKG/me.zhanghai.android.files.viewer.text.TextEditorActivity
OUT=gboard-e2e
mkdir -p "$OUT"
REPORT="$OUT/report.txt"
: > "$REPORT"
FAILED=0
log() { echo "$*" | tee -a "$REPORT"; }
pass() { log "PASS  $*"; }
fail() { log "FAIL  $*"; FAILED=1; }
shot() { timeout 30 adb exec-out screencap -p > "$OUT/$1.png" 2>/dev/null; }
WORDS="teh recieve print funtion "

# ui <id> <attribute>: of the view with that id, as it is on the screen now.
ui() {
    timeout 40 adb shell uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1
    timeout 20 adb shell cat /data/local/tmp/ui.xml > "$OUT/ui.xml" 2>/dev/null
    python3 - "$OUT/ui.xml" "$1" "$2" <<'PY'
import sys, xml.etree.ElementTree as ET
try:
    for node in ET.parse(sys.argv[1]).iter("node"):
        if node.get("resource-id", "").endswith("/" + sys.argv[2]):
            print(node.get(sys.argv[3]), end="")
            break
except ET.ParseError:
    pass
PY
}
# Keeps the spaces at the end, which $( ) does not touch.
text() { ui codeEditor text; }

open_file() {
    adb shell "mkdir -p /sdcard/om_kb; : > /sdcard/om_kb/$1"
    timeout 60 adb shell am start -W -n "$EDITOR" --es "$PKG.extra.PATH_URI" "file:///storage/emulated/0/om_kb/$1" >/dev/null 2>&1
    sleep 4
    adb shell input tap $((W / 2)) $((H / 4)); sleep 4
}

# type_keys <text>: on the keys of Gboard, found by find_keys.
type_keys() {
    python3 - "$1" "$W" "$Y1" "$Y2" "$Y3" "$Y4" <<'PY' > "$OUT/taps.txt"
import sys
text, w, rows = sys.argv[1], int(sys.argv[2]), list(map(int, sys.argv[3:7]))
for c in text:
    for keys, first, y in (("qwertyuiop", .05, rows[0]), ("asdfghjkl", .10, rows[1]), ("zxcvbnm", .20, rows[2])):
        if c in keys:
            print("input tap", int(w * (first + .1 * keys.index(c))), y)
    if c == " ":
        print("input tap", int(w * .47), rows[3])
PY
    while read -r tap; do adb shell "$tap" </dev/null; sleep 0.25; done < "$OUT/taps.txt"
    sleep 1
}

# The rows of the keyboard, from the bottom up along one column: space, v, g and t.
find_keys() {
    local y c n=0
    : > "$OUT/column.txt"
    y=$((H - 60 * D / 160))
    while [ $y -gt $((H / 2)) ] && [ $n -lt 40 ]; do
        adb shell input tap $((W * 47 / 100)) $y; sleep 0.6
        c=$(text; echo .)
        echo "$y|${c: -2:1}|${#c}" >> "$OUT/column.txt"
        [ "$(grep -c '|t|' "$OUT/column.txt")" -ge 2 ] && break
        y=$((y - 9 * D / 160)); n=$((n + 1))
    done
    read -r Y1 Y2 Y3 Y4 < <(python3 - "$OUT/column.txt" <<'PY'
import sys
rows, length = {}, 1
for line in open(sys.argv[1]):
    y, char, size = line.rstrip("\n").split("|")
    if int(size) > length:
        rows.setdefault(char, []).append(int(y))
    length = int(size)
print(*(sum(rows[c]) // len(rows[c]) if c in rows else 0 for c in "tgv "))
PY
)
    log "      keys found at y: $Y1 $Y2 $Y3 $Y4 ($(tr '\n' ' ' < "$OUT/column.txt"))"
}

correction() {
    adb shell am force-stop $PKG; sleep 1
    adb shell "run-as $PKG sed -i -e '/text_editor_keyboard_correction/d' -e 's#</map>#<boolean name=\"text_editor_keyboard_correction\" value=\"$1\" /></map>#' shared_prefs/${PKG}_preferences.xml"
}

# swipes <name>: prints "cursor before → after · text before → after".
swipes() {
    local c0 c1 t0 t1
    c0=$(ui statusCursorPosText text)
    adb shell input swipe $((W * 55 / 100)) "$Y4" $((W * 32 / 100)) "$Y4" 700; sleep 2
    c1=$(ui statusCursorPosText text)
    shot "$1_space_swipe"
    adb shell input swipe $((W * 32 / 100)) "$Y4" $((W * 90 / 100)) "$Y4" 700; sleep 2
    t0=$(text; echo .)
    adb shell input swipe $((W * 93 / 100)) "$Y3" $((W * 60 / 100)) "$Y3" 900; sleep 2
    t1=$(text; echo .)
    shot "$1_backspace_swipe"
    CURSOR0=${c0##*:} CURSOR1=${c1##*:} LENGTH0=$((${#t0} - 1)) LENGTH1=$((${#t1} - 1))
    log "      $1: spacebar swipe, column $CURSOR0 → $CURSOR1 · backspace swipe, characters $LENGTH0 → $LENGTH1"
}

read -r W H < <(adb shell wm size | tail -1 | tr -d '\r' | sed 's/.*: //; s/x/ /')
D=$(adb shell wm density | tail -1 | tr -d '\r' | grep -o '[0-9]*$')
adb install -r -d -t apk-to-test/app-debug.apk
adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow 2>/dev/null || true
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null || true
adb shell settings put secure show_ime_with_hard_keyboard 1
# A launcher that stops responding on the slow emulator puts a dialog over the keys.
adb shell settings put global hide_error_dialogs 1
# And one that is already there goes away with its app.
close_launcher_dialog() {
    adb shell dumpsys window 2>/dev/null | grep -q "Application Not Responding" || return 0
    log "      an app of the emulator does not respond: closing it"
    adb shell am force-stop com.google.android.apps.nexuslauncher
    sleep 3
}
adb shell am start -W -n $PKG/me.zhanghai.android.files.settings.SettingsActivity --es DEMO_THEME dark >/dev/null 2>&1; sleep 4
adb shell am force-stop $PKG
IME=$(adb shell settings get secure default_input_method | tr -d '\r')
log "Android $(adb shell getprop ro.build.version.release | tr -d '\r') · ${W}x$H $D dpi · $IME $(adb shell dumpsys package "${IME%%/*}" | grep -m1 versionName | tr -d ' \r')"

log "=== Code editor: Gboard types what is typed (user report) ==="
close_launcher_dialog
open_file keys.py
shot 01_keyboard
find_keys
if [ "$Y1" = 0 ] || [ "$Y2" = 0 ] || [ "$Y3" = 0 ] || [ "$Y4" = 0 ]; then
    # The keyboard had not opened yet: once more.
    close_launcher_dialog
    adb shell am force-stop $PKG
    open_file keys2.py
    shot 01_keyboard_again
    find_keys
fi
if [ "$Y1" = 0 ] || [ "$Y2" = 0 ] || [ "$Y3" = 0 ] || [ "$Y4" = 0 ]; then
    shot 02_keys_not_found
    fail "the keys of the keyboard were not found"
fi

adb shell am force-stop $PKG
open_file exact.py
log "      asked of the keyboard: $(adb shell dumpsys input_method | grep -o 'inputType=0x[1-9a-f][0-9a-f]*' | head -1)"
type_keys "$WORDS"
shot 03_exact
typed=$(text; echo .); typed=${typed%.}
if [ "$typed" = "$WORDS" ]; then
    pass "the text is exactly what was typed ('$typed')"
else
    fail "typed '$WORDS' and the text has '$typed'"
fi
swipes 04_exact
if [ "${CURSOR1:-0}" -gt 0 ] && [ "$CURSOR1" -lt "${CURSOR0:-0}" ]; then
    pass "a swipe along the spacebar still moves the cursor"
else
    fail "the spacebar swipe did not move the cursor ($CURSOR0 → $CURSOR1)"
fi
if [ "$LENGTH1" -lt $((LENGTH0 - 2)) ]; then
    pass "a swipe from the backspace key still deletes words"
else
    fail "the backspace swipe did not delete words ($LENGTH0 → $LENGTH1)"
fi

log "=== With the corrections turned on in the editor's preferences ==="
correction true
open_file corrected.py
log "      asked of the keyboard: $(adb shell dumpsys input_method | grep -o 'inputType=0x[1-9a-f][0-9a-f]*' | head -1)"
type_keys "$WORDS"
shot 05_corrected
typed=$(text; echo .); typed=${typed%.}
if [ -n "$typed" ] && [ "$typed" != "$WORDS" ]; then
    pass "the keyboard corrects again ('$typed')"
else
    fail "the keyboard corrected nothing, so this test proves nothing ('$typed')"
fi
swipes 06_corrected
adb shell am force-stop $PKG
timeout 60 adb shell am start -W -n "$EDITOR" --es "$PKG.extra.PATH_URI" "file:///storage/emulated/0/om_kb/keys.py" --ez DEMO_OPEN_PREFS true >/dev/null 2>&1; sleep 5
for _ in 1 2 3 4; do
    [ -n "$(ui switchKeyboardCorrection bounds)" ] && break
    adb shell input swipe $((W / 2)) $((H * 7 / 10)) $((W / 2)) $((H * 45 / 100)) 600; sleep 2
done
shot 07_preferences
if [ "$(ui switchKeyboardCorrection checked)" = true ]; then
    pass "the preferences show the corrections turned on"
else
    fail "the switch of the corrections is not in the preferences, or not on"
fi
# Only ours: Gmail and others of the emulator crash on their own.
adb logcat -d 2>/dev/null | grep -A25 "FATAL EXCEPTION" > "$OUT/fatal.txt"
grep -q "Process: $PKG" "$OUT/fatal.txt" && fail "crash (see fatal.txt)"
adb shell am force-stop $PKG
adb shell rm -rf /sdcard/om_kb
rm -f "$OUT/ui.xml" "$OUT/taps.txt"
log ""
[ $FAILED = 0 ] && log "RESULT: ALL PASSED" || log "RESULT: FAILURES"
exit $FAILED
