#!/usr/bin/env bash
# Changing files on an SD card (report 1060: "remove: Permission denied" on /storage/BB7D-EA46).
# A virtual card on Android 9 and 10, where apps only read cards directly: the permission is asked
# once through the system's picker and then every kind of job works. On Android 11, where "all files
# access" is enough, the same jobs work without asking anything.
set -u
PKG=com.y.om
MAIN=$PKG/me.zhanghai.android.files.filelist.FileListActivity
OUT=sdcard-e2e
mkdir -p "$OUT"
REPORT="$OUT/report.txt"
: > "$REPORT"
FAILED=0
log() { echo "$*" | tee -a "$REPORT"; }
pass() { log "PASS  $*"; }
fail() { log "FAIL  $*"; FAILED=1; }
shot() { adb shell screencap -p "/data/local/tmp/$1.png" >/dev/null 2>&1; adb pull "/data/local/tmp/$1.png" "$OUT/$1.png" >/dev/null 2>&1 || true; }
dump() {
    adb shell rm -f /data/local/tmp/ui.xml
    timeout 45 adb shell uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1
    timeout 30 adb shell cat /data/local/tmp/ui.xml > "$OUT/ui.xml" 2>/dev/null
}
# find <regex>: center of the first node whose text, description or id matches it all.
find_node() {
    dump
    python3 - "$OUT/ui.xml" "$1" <<'PY'
import html, re, sys
xml = open(sys.argv[1], encoding="utf-8", errors="replace").read()
for node in re.findall(r"<node [^>]*>", xml):
    for key in ("text", "content-desc", "resource-id"):
        # A value with double quotes in it ('ALLOW ACCESS TO "SD CARD"') comes between single ones.
        m = re.search(r""" %s=(?:"([^"]*)"|'([^']*)')""" % key, node)
        if m and re.fullmatch(sys.argv[2], html.unescape(m.group(1) or m.group(2) or ""), re.I | re.S):
            x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
            print((x1 + x2) // 2, (y1 + y2) // 2)
            sys.exit(0)
sys.exit(1)
PY
}
wait_node() { # <seconds> <regex>
    local end=$((SECONDS + $1)) pos
    while [ $SECONDS -lt $end ]; do pos=$(find_node "$2") && { echo "$pos"; return 0; }; sleep 1; done
    return 1
}
tap_node() { local pos; pos=$(wait_node "$1" "$2") || return 1; adb shell input tap $pos; sleep 1; }

adb root >/dev/null 2>&1; adb wait-for-device; sleep 2
API=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
log "Android $(adb shell getprop ro.build.version.release | tr -d '\r') (API $API)"
adb install -r -d -t apk-to-test/app-debug.apk
adb shell pm grant $PKG android.permission.READ_EXTERNAL_STORAGE 2>/dev/null || true
adb shell pm grant $PKG android.permission.WRITE_EXTERNAL_STORAGE 2>/dev/null || true
[ "$API" -ge 30 ] && adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow

log "=== A virtual SD card ==="
adb shell sm set-virtual-disk true
disk=
for _ in $(seq 1 30); do disk=$(adb shell sm list-disks | tr -d '\r' | head -1); [ -n "$disk" ] && break; sleep 1; done
adb shell sm partition "$disk" public
CARD=
for _ in $(seq 1 60); do
    CARD=$(adb shell sm list-volumes public | tr -d '\r' | awk '$2 == "mounted" { print $3; exit }')
    [ -n "$CARD" ] && break; sleep 1
done
log "      disk=$disk card=$CARD"
if [ -z "$CARD" ]; then fail "the emulator has no SD card"; log "RESULT: FAILURES"; exit 1; fi
RAW=/mnt/media_rw/$CARD   # What is really on the card, below what apps see.
SD=/storage/$CARD
IN=/storage/emulated/0/om_in
adb shell "mkdir -p '$RAW/App/Game/inner' $IN/folder/sub && cd '$RAW/App/Game' &&
    echo one > \"Granny's House_apks.apk\" && echo two > keep.txt && echo three > inner/deep.txt && echo four > .hidden &&
    echo five > rename_me.txt && echo six > move_out.txt && echo seven > move_here.txt && echo hello world > splice.txt &&
    echo big > gone.txt && echo in1 > $IN/copied.txt && echo in2 > $IN/folder/sub/x.bin && echo in3 > $IN/moved.txt"
printf 'PK\005\006\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0\0' > "$OUT/empty.zip"
# Through cp: adb push removes a file it cannot chown, and a card has no owners.
adb push "$OUT/empty.zip" /data/local/tmp/edit.zip >/dev/null; adb shell "cp /data/local/tmp/edit.zip '$RAW/App/Game/edit.zip'"
python3 - "$OUT/pack.zip" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "w", zipfile.ZIP_DEFLATED) as z:
    for i in range(20): z.writestr("pack/dir%d/f%d.txt" % (i % 3, i), "file %d\n" % i)
PY
adb push "$OUT/pack.zip" $IN/pack.zip >/dev/null
G="$RAW/App/Game"
on_card() { adb shell "[ -e \"$1\" ]" ; }
text() { adb shell "cat \"$1\" 2>/dev/null" | tr -d '\r'; }
# until <seconds> <command>: whether the command succeeds in that time.
until_ok() { local end=$((SECONDS + $1)); shift; while [ $SECONDS -lt $end ]; do "$@" && return 0; sleep 1; done; return 1; }
missing() { ! on_card "$1"; }
has_text() { [ "$(text "$1")" = "$2" ]; }
quote() { printf "'%s'" "$(printf %s "$1" | sed "s/'/'\\\\''/g")"; }
job() { # <job> <from> <to>
    adb shell "am start -n $MAIN --es DEMO_JOB $1 --es DEMO_FROM $(quote "$2") ${3:+--es DEMO_TO $(quote "$3")}" >/dev/null 2>&1
}
open_folder() { adb shell "am start -W -n $MAIN -a android.intent.action.VIEW -d 'file://$1'" >/dev/null 2>&1; sleep 4; }
dialog_up() { find_node "Permission for the SD card" >/dev/null; }

adb logcat -c
open_folder "$SD/App/Game"
shot 01_card_folder

if [ "$API" -lt 30 ]; then
    log "=== Without the permission: explained once, and nothing is lost by saying no ==="
    job delete "$SD/App/Game/Granny's House_apks.apk"
    if wait_node 20 "Permission for the SD card" >/dev/null; then
        shot 02_permission_dialog
        pass "deleting on the card asks for the permission instead of failing with Permission denied"
    else
        shot 02_no_permission_dialog; cp "$OUT/ui.xml" "$OUT/02.xml"
        fail "no permission dialog when deleting on the card"
    fi
    tap_node 5 "Cancel"; sleep 2
    if on_card "$G/Granny's House_apks.apk" && ! find_node "Error while deleting" >/dev/null; then
        pass "Cancel leaves the file and shows no error"
    else
        shot 03_after_cancel; fail "after Cancel: file gone or an error on screen"
    fi

    log "=== The system's picker: a folder is not enough, the card is ==="
    job delete "$SD/App/Game/Granny's House_apks.apk"
    tap_node 20 "Choose the card" || fail "no button to choose the card"
    sleep 3; shot 04_picker; dump; cp "$OUT/ui.xml" "$OUT/04.xml"
    # Android 10: "ALLOW ACCESS TO …" and then "ALLOW"; Android 9: "SELECT" and then "ALLOW".
    CONFIRM='(allow access to .*|use this folder|select)'
    allow() { tap_node 10 "$CONFIRM" && { sleep 1; tap_node 6 "allow" || true; }; }
    if [ "$API" -ge 29 ] || find_node "App" >/dev/null; then
        if tap_node 5 "App"; then
            sleep 1; allow; sleep 2; shot 05_wrong_folder
            if find_node "That is not the card itself.*" >/dev/null; then
                pass "a folder of the card is refused, saying what to choose"
            else
                cp "$OUT/ui.xml" "$OUT/05.xml"; fail "a folder of the card was taken as the card"
            fi
            tap_node 5 "Choose the card"; sleep 3
        fi
    fi
    if ! find_node "App" >/dev/null || find_node "Granny.*" >/dev/null; then
        # The picker is somewhere else: the card from its side menu, as the dialog says.
        tap_node 5 "Show roots"; sleep 1; shot 05b_roots
        tap_node 5 ".*(SD card|SDCARD|Virtual).*"; sleep 2
    fi
    shot 06_picker_card; dump; cp "$OUT/ui.xml" "$OUT/06.xml"
    allow; sleep 2
    if until_ok 20 missing "$G/Granny's House_apks.apk"; then
        pass "with the card allowed the delete goes on by itself, and the file is gone from the card"
    else
        shot 07_not_deleted; cp "$OUT/ui.xml" "$OUT/07.xml"; fail "the file is still on the card after allowing it"
    fi
    if [ "$(adb logcat -d -s OMSdCard | grep -c 'card=true')" = 1 ]; then pass "the whole card was picked once"; else fail "picks: $(adb logcat -d -s OMSdCard | grep picked)"; fi
else
    job delete "$SD/App/Game/Granny's House_apks.apk"
    if until_ok 20 missing "$G/Granny's House_apks.apk"; then
        pass "Android $API deletes on the card directly"
    else
        shot 07_not_deleted; fail "Android $API did not delete on the card"
    fi
fi

log "=== Every other job, without asking again ==="
gone_from_panel() { ! find_node "Granny.*apks.apk" >/dev/null; }
if until_ok 15 gone_from_panel; then pass "the open panel no longer shows the deleted file"; else shot 08_panel; fail "the open panel still shows the deleted file"; fi

job delete "$SD/App/Game/inner"
until_ok 20 missing "$G/inner" && pass "a folder with files is deleted" || fail "the folder is still there"
on_card "$G/keep.txt" && on_card "$G/.hidden" && pass "nothing else was deleted" || fail "other files are missing: $(adb shell "ls -a '$G'" | tr '\n\r' '  ')"

job copy "$IN/copied.txt,$IN/folder" "$SD/App/Game"
if until_ok 20 has_text "$G/folder/sub/x.bin" in2 && has_text "$G/copied.txt" in1; then
    pass "a file and a folder are copied to the card"
else
    shot 09_copy; fail "copying to the card failed"
fi
job copy "$SD/App/Game/copied.txt" "$SD/App/Game"
sleep 5; n=$(adb shell "ls '$G'" | tr -d '\r' | grep -c '^copied')
[ "$n" = 2 ] && pass "a file is duplicated in its own folder" || fail "duplicating left $n files"

job move "$IN/moved.txt" "$SD/App/Game"
if until_ok 20 has_text "$G/moved.txt" in3 && until_ok 10 missing "$IN/moved.txt"; then pass "a file is moved to the card"; else fail "moving to the card failed"; fi
job move "$SD/App/Game/move_out.txt" "$IN"
if until_ok 20 has_text "$IN/move_out.txt" six && until_ok 10 missing "$G/move_out.txt"; then pass "a file is moved out of the card"; else fail "moving out of the card failed"; fi
ino=$(adb shell "stat -c %Y '$G/move_here.txt'" | tr -d '\r')
job move "$SD/App/Game/move_here.txt" "$SD/App"
if until_ok 20 has_text "$RAW/App/move_here.txt" seven && missing "$G/move_here.txt"; then
    pass "a file is moved inside the card (its date kept: $([ "$ino" = "$(adb shell "stat -c %Y '$RAW/App/move_here.txt'" | tr -d '\r')" ] && echo yes || echo no))"
else fail "moving inside the card failed"; fi

job rename "$SD/App/Game/rename_me.txt" "renamed.weird"
if until_ok 20 has_text "$G/renamed.weird" five && missing "$G/rename_me.txt"; then pass "a file is renamed, its new extension kept"; else fail "renaming failed: $(adb shell "ls '$G'" | tr '\n\r' '  ')"; fi

job write "$SD/App/Game/keep.txt" "ab"
until_ok 20 has_text "$G/keep.txt" ab && pass "saving a shorter text over a file leaves only the new text" || fail "keep.txt has: $(text "$G/keep.txt")"
job write "$SD/App/Game/new.unknownext" "fresh"
until_ok 20 has_text "$G/new.unknownext" fresh && pass "a new file keeps an extension Android does not know" || fail "the new file is not there: $(adb shell "ls '$G'" | tr '\n\r' '  ')"
job splice "$SD/App/Game/splice.txt" "HELLO THERE"
until_ok 20 has_text "$G/splice.txt" "HELLO THERE world" && pass "part of a large text file is saved" || fail "splice.txt has: $(text "$G/splice.txt")"
job zip_add "$SD/App/Game/edit.zip" "inside.txt"
zip_has() { adb pull "$G/edit.zip" "$OUT/edit.zip" >/dev/null 2>&1; python3 -c 'import sys, zipfile; z = zipfile.ZipFile(sys.argv[1]); sys.exit(z.testzip() is not None or z.namelist() != ["inside.txt"])' "$OUT/edit.zip" 2>/dev/null; }
until_ok 20 zip_has && pass "a ZIP on the card gets a new file inside and stays valid" || fail "edit.zip was not changed well"

adb shell "am start -n $MAIN --es DEMO_ARCHIVE '$SD/App/Game/folder' --es DEMO_ARCHIVE_TO '$SD/App/made.zip'" >/dev/null 2>&1
made_ok() { adb pull "$RAW/App/made.zip" "$OUT/made.zip" >/dev/null 2>&1; python3 -c 'import sys, zipfile; z = zipfile.ZipFile(sys.argv[1]); sys.exit(z.testzip() is not None or not any(n.endswith("x.bin") for n in z.namelist()))' "$OUT/made.zip" 2>/dev/null; }
until_ok 30 made_ok && pass "a folder is compressed into a ZIP on the card" || fail "made.zip is not a valid ZIP with the folder"
adb shell "am start -n $MAIN --es DEMO_EXTRACT '$IN/pack.zip' --es DEMO_EXTRACT_TO '$SD/App'" >/dev/null 2>&1
extracted() { [ "$(adb shell "find '$RAW/App/pack' -type f 2>/dev/null | wc -l" | tr -d '\r ')" = 20 ]; }
until_ok 40 extracted && pass "an archive is extracted to the card, its 20 files" || fail "extracted: $(adb shell "find '$RAW/App/pack' -type f 2>/dev/null | wc -l")"

left=$(adb shell "find '$RAW/App' -name '*.om-tmp' -o -name '*.om-part'" | tr -d '\r')
[ -z "$left" ] && pass "no temporary files are left on the card" || fail "left on the card: $left"

if find_node "Error while.*" >/dev/null; then shot 09b_error_dialog; fail "a job left an error on screen"; else pass "no job left an error on screen"; fi
bad=$(adb logcat -d -s OMSdCard | grep -c "Failure(" || true)
[ "$bad" = 0 ] && pass "no write reported an error" || fail "writes with errors: $(adb logcat -d -s OMSdCard | grep 'Failure(' | cut -c1-300)"

log "=== From the screen: + and the panel ==="
open_folder "$SD/App/Game"
pos=$(wait_node 10 ".*btnBottomAdd") && adb shell input tap $pos; sleep 2
adb shell input text "ui_folder"; sleep 1; tap_node 5 "OK"
until_ok 15 on_card "$G/ui_folder" && pass "+ makes a folder on the card" || { shot 10_create; fail "+ did not make the folder"; }
wait_node 15 "ui_folder" >/dev/null && pass "and it appears in the list by itself" || { shot 11_list; fail "the new folder is not in the list"; }
shot 12_card_after
if dialog_up; then fail "the permission was asked again"; else pass "the permission was not asked again"; fi

log "=== The permission survives a restart ==="
adb shell am force-stop $PKG; sleep 1
open_folder "$SD/App/Game"
job delete "$SD/App/Game/gone.txt"
until_ok 20 missing "$G/gone.txt" && ! dialog_up && pass "after closing the app it deletes without asking" || { shot 13_restart; fail "after a restart the delete did not work"; }

adb logcat -d > "$OUT/logcat.txt"
if grep -A3 "FATAL EXCEPTION" "$OUT/logcat.txt" | grep -q "Process: $PKG"; then fail "OpenManager crashed"; else pass "no crashes"; fi
adb shell ls -laR "$RAW" > "$OUT/card_files.txt" 2>&1
adb shell sm set-virtual-disk false
if [ "$FAILED" = 0 ]; then log "RESULT: ALL PASSED"; else log "RESULT: FAILURES"; exit 1; fi
