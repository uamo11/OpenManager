#!/usr/bin/env bash
# The three pages of LocalSend 1.1.0 and the six buttons of Send.
set -u; . ./lib.sh
trap 'sudo pkill socat; pkill -f tui.py; pkill localsend; docker kill slow >/dev/null 2>&1' EXIT
adb() { timeout 60 "$(which adb)" "$@"; }
ID=org.openmanager.localsend; SCREEN=$PKG/me.zhanghai.android.files.extensions.OmPluginScreenActivity
CLI=$PWD/$(find cli -type f -name 'localsend*' | head -1); chmod +x $CLI
ui() { timeout 25 $(which adb) shell "rm -f /data/local/tmp/ui.xml; uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml" 2>/dev/null; }
wait_text() { for _ in $(seq 1 ${2:-12}); do t=$(texts); case "$t" in *"$1"*) return 0 ;; *responding*) quiet ;; esac; sleep 1; done; return 1; }
has() { if wait_text "$2" "${3:-10}"; then pass "$1"; else fail "$1: «$2» is not in: $(echo "$t" | cut -c1-600)"; shot "no-$(echo $1 | tr -c 'a-z\n' _ | cut -c1-20)"; fi; }
find_tap() { for _ in 1 2 3 4 5; do tap text "$1" && return 0; adb shell input swipe 540 1500 540 800 300; sleep 1; done; for _ in 1 2 3 4 5 6; do adb shell input swipe 540 800 540 1500 200; done; sleep 1; tap text "$1"; }
top() { for _ in 1 2 3 4; do adb shell input swipe 540 700 540 1800 150; done; sleep 1; }
open() { timeout 25 $(which adb) shell am start -W -n $SCREEN --es om.plugin $ID >/dev/null 2>&1; sleep 2; }
pid() { adb shell pidof $PKG | tr -d '\r'; }
type_in() { adb shell input keyevent 123; for _ in $(seq 1 24); do echo 67; done | xargs adb shell input keyevent; adb shell input text "$1"; sleep 1; button OK || tap text OK; }
locks() { adb shell dumpsys power | grep -E "^ *(PARTIAL|FULL)_WAKE_LOCK.*(OmPlugin|om-)" ; adb shell dumpsys wifi | grep -E "WifiLock\{.*(OmPlugin|$PKG)|WifiLock.*OmPlugin" | grep -vE "^[0-9-]+ +[0-9:.]+ " | head -3; }
multicast() { adb shell dumpsys wifi | grep -iE "om-localsend" | head -2; }
ticks() { adb shell "cat /proc/$1/stat; cat /proc/$1/task/*/stat" | python3 -I -c '
import sys,re
t=[re.match(r"\d+ \((.*)\) \S (.*)",l) for l in sys.stdin]; f=t[0][2].split(); print(int(f[10])+int(f[11]))'; }
switches() { adb shell "cat /proc/$1/task/*/status" | awk '/voluntary_ctxt/{s+=$2} END{print s}'; }

adb root; adb wait-for-device; sleep 3
adb install -r -t apks/app-debug.apk >/dev/null || fail install
adb shell settings put global hide_error_dialogs 1; grants
mkdir -p files/fotos; head -c 3000000 /dev/urandom > files/grande.bin; echo hola > files/fotos/1.txt; echo dos > files/fotos/2.txt; cp plugin/plugins/localsend/icon.png files/foto.png
adb shell mkdir -p /sdcard/om_tool /sdcard/AAA; adb push plugin.omplugin /sdcard/om_tool/ >/dev/null; adb push files/. /sdcard/AAA >/dev/null
adb shell 'echo true > /sdcard/om_tool/command.txt; echo 1 > /sdcard/om_tool/id.txt'
for _ in 1 2 3; do
    adb shell am start -W -n $MAIN --es SHOW_DEMO_DIALOG tool_run >/dev/null 2>&1; sleep 9
    adb logcat -d -s OMToolE2E | grep -q "run end" && break; echo "      the plugin was not installed yet"
done
quiet; adb logcat -c

desc() { tap content-desc "$1" || fail "no button $1"; }
page() { p=$(ui | python3 -I -c '
import re,sys
b=[]
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    if " text=\"%s\"" % sys.argv[1] in n: b.append(tuple(map(int,re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"",n).groups())))
if b: a,b_,c,d=max(b,key=lambda x:x[3]); print((a+c)//2,(b_+d)//2)' "$1"); adb shell input tap $p; sleep 2; }
adb logcat -c; open; quiet; wait_text Receive 20; has "it opens on Receive" "Turn it on so that"; shot 1-off; tap text Receive; has "it is on" "Ready to receive"; shot 1-on
page Send; has "Send has its buttons" "Media|"; shot 2-send
echo "      $(echo "$t" | cut -c1-300)"
tap text Text; adb shell input text "hola"; button OK; has "a text" "hola|"; desc Clear; has "and taken away" "You can also hold"
desc "Write a text" >/dev/null 2>&1; FAILED0=$FAILED
# In the list of OpenManager: a folder, a file and a picture, one after the other.
pick() { sleep 4; quiet; wait_text "AAA" 10 && tap text AAA; sleep 2; }
tap text Folder; pick; shot 3-folder; button Select || tap text "Select" || tap content-desc "Select" || tap text "OK"; sleep 2; echo "      after the folder: $(texts | cut -c1-400)"
has "the folder is added" "Files: 4 ·" 12; shot 3-folder-added
tap text File; pick; tap text grande.bin; sleep 2; shot 4-file; echo "      picking a file: $(texts | cut -c1-300)"; wait_text "Files:" 3 || { tap text Open || tap content-desc Open || tap content-desc OK || tap text OK; sleep 2; }
has "the file is added" "Files: 5 ·" 12; shot 4-file-added
tap text Media; pick; shot 5-media; echo "      picking media: $(texts | cut -c1-300)"; tap text foto.png; sleep 2; wait_text "Files:" 3 || { tap text Open || tap content-desc Open || tap content-desc OK || tap text OK; sleep 2; }
has "the picture is added" "Files: 6 ·" 12
tap text App; sleep 5; shot 6-apps; tap class android.widget.EditText; adb shell input text com.android.settings; sleep 2; tap text Settings || adb shell input keyevent 4; sleep 3; wait_text "Files: 7 ·" 20 && pass "the app is added" || fail "the app is not added"; echo "      after the app: $(texts | cut -c1-300)"; shot 6-app-added
mkdir -p dest; (cd dest; timeout 150 python3 ../tui.py $CLI 140 --alias Real --destination $PWD > ../tui.out 2>&1) & sleep 4
desc "By address"; type_in 10.0.2.2; has "the real one is found by address" "Real" 15; tap text Real; has "all of it is sent" "Done" 40; shot 7-sent; echo "      $(echo "$t" | cut -c1-400)"; ls -l dest | tail -12
cmp files/grande.bin dest/grande.bin && pass "the file arrived equal" || fail "not equal"; for f in dest/*.apk*; do [ -f "$f" ] && python3 -I -c 'import sys,zipfile; print("      app:",sys.argv[1],zipfile.ZipFile(sys.argv[1]).testzip() is None)' "$f"; done
page Settings; has "Settings has its rows" "Ask for a PIN"; shot 8-settings; tap text "Ask for a PIN"; adb shell input text 1234; button OK; has "a PIN is set" "1234"; tap text "Save in"; sleep 4; shot 8-folder; tap text AAA; sleep 2; button Select || tap text "Select" || tap content-desc "Select" || tap text OK; has "another folder to save" "/AAA" 10
page Receive; has "back to Receive" "Ready to receive"; tap text Receive; adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1; sleep 4; shot 9-land; adb shell settings put system user_rotation 0
end
