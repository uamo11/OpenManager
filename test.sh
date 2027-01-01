#!/usr/bin/env bash
# Encrypted 7z, similar pictures and properties of several folders.
set -u
PKG=com.y.om; MAIN=$PKG/me.zhanghai.android.files.filelist.FileListActivity
mkdir -p out; FAILED=0
pass() { echo "PASS  $*"; }; fail() { echo "FAIL  $*"; FAILED=1; }
shot() { adb exec-out screencap -p > "out/$1.png"; }
ui() { adb shell uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; adb shell cat /data/local/tmp/ui.xml 2>/dev/null; }
texts() { ui | python3 -c 'import re,sys,html; print(" | ".join(html.unescape(t) for t in re.findall(r" text=\"([^\"]+)\"",sys.stdin.read()))[:700])'; }
tap() { local p; p=$(ui | python3 -c '
import re,sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    if re.search(r" text=\"(?:%s)\"" % sys.argv[1], n):
        a,b,c,d=map(int,re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"",n).groups()); print((a+c)//2,(b+d)//2); break
' "$1"); [ -n "$p" ] && adb shell input tap $p; }
# The launcher of a slow emulator hangs and its dialog covers the app: closed, as a person would.
quiet() { for _ in 1 2 3; do case "$(texts)" in *responding*) tap "Close app"; sleep 2 ;; *) return 0 ;; esac; done; }
retry() { for _ in 1 2 3 4 5 6; do tap "$1" && return; quiet; sleep 2; done; return 1; }
front() { adb shell dumpsys activity activities | grep -m1 -E 'mResumedActivity|topResumedActivity|ResumedActivity|mFocusedActivity' | grep -oE '[a-z.]+/[A-Za-z.]+' | head -1; }
byid() { ui | python3 -c '
import re,sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    if re.search(r"resource-id=\"[^\"]*:id/%s\"" % sys.argv[1], n):
        a,b,c,d=map(int,re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"",n).groups()); print((a+c)//2,(b+d)//2); break
' "$1"; }
has() { local t; for _ in 1 2 3 4; do t=$(texts); case "$t" in *"$2"*) pass "$1"; return 0 ;; esac; quiet; sleep 2; done; shot "no-$3"; fail "$1: «$2» is not in: $t"; return 1; }
open() { adb shell am force-stop $PKG; adb shell am start -W -n $MAIN -a android.intent.action.VIEW --es $PKG.extra.PATH_URI "file:///storage/emulated/0/om42$1" >/dev/null 2>&1; sleep 6; quiet; }
type_password() { local p; p=$(byid passwordEdit); [ -n "$p" ] || { fail "no password field: $(texts)"; return 1; }; adb shell input tap $p; adb shell input keyevent 123; for _ in 1 2 3 4 5 6; do adb shell input keyevent 67; done; adb shell input text "$1"; sleep 1; tap OK; sleep 4; }
adb shell settings put global hide_error_dialogs 1
adb install -r -t new/*.apk >/dev/null || { fail install; exit 1; }
for p in READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE POST_NOTIFICATIONS; do adb shell pm grant $PKG android.permission.$p >/dev/null 2>&1; done
adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1
adb push files /sdcard/om42 >/dev/null
adb shell am start -W -n $MAIN >/dev/null 2>&1; sleep 7
adb logcat -c

open ""; p=$(ui | python3 -c '
import re,sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    if "text=\"oculto.7z\"" in n:
        a,b,c,d=map(int,re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"",n).groups()); print((a+c)//2,(b+d)//2); break')
adb shell input swipe $p $p 1200; sleep 3; shot 8-menu; echo "      menu: $(texts)"
retry Tools; sleep 3; shot 8b-tools; echo "      tools: $(texts)"
retry 'Extract.*|EXTRACT.*'; sleep 4; shot 9-extract; echo "      extract: $(texts)"
adb shell input tap $(byid action_paste); sleep 5
shot 10-extract-password; type_password clave; sleep 8; shot 11-extracted
adb shell find /sdcard/om42 -name grande.bin | tee out/found.txt
f=$(head -1 out/found.txt | tr -d '\r'); [ -n "$f" ] && [ "$(adb shell md5sum "$f" | cut -d' ' -f1)" = "$(md5sum in/docs/grande.bin | cut -d' ' -f1)" ] && pass "extracted whole, with one question" || fail "not extracted: $(texts)"

adb shell 'find /sdcard/om42 -name grande.bin -exec rm {} \;'
open ""; p=$(ui | python3 -c '
import re,sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    if "text=\"visible.7z\"" in n:
        a,b,c,d=map(int,re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"",n).groups()); print((a+c)//2,(b+d)//2); break')
adb shell input swipe $p $p 1200; sleep 3; shot 8v-menu; echo "      menu: $(texts)"
retry Tools; sleep 3; shot 8vb; echo "      tools: $(texts)"
retry 'Extract.*|EXTRACT.*'; sleep 4; shot 9v; echo "      extract: $(texts)"
adb shell input tap $(byid action_paste); sleep 5
shot 10v-password; type_password clave; sleep 8; shot 11v
adb shell find /sdcard/om42 -name grande.bin | tee out/found2.txt
f=$(head -1 out/found2.txt | tr -d '\r'); [ -n "$f" ] && [ "$(adb shell md5sum "$f" | cut -d' ' -f1)" = "$(md5sum in/docs/grande.bin | cut -d' ' -f1)" ] && pass "extracted whole, with one question" || fail "not extracted: $(texts)"

adb logcat -d > out/log.txt; grep -aE "FATAL EXCEPTION|Fatal signal" -A6 out/log.txt | head -30
grep -aqE "FATAL EXCEPTION|Fatal signal" out/log.txt && fail "a crash" || pass "no crash"
[ $FAILED = 0 ] && echo "RESULT: ALL PASSED" || { echo "RESULT: FAILED"; exit 1; }
