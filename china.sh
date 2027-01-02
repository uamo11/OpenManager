#!/usr/bin/env bash
# OM Music with the phone in Chinese (China): the lists, a search and a radio
set -u; . ./lib.sh
SCREEN=$PKG/me.zhanghai.android.files.extensions.OmPluginScreenActivity
adb root; adb wait-for-device; sleep 3
adb shell "setprop persist.sys.locale zh-Hans-CN; stop"; sleep 3; adb shell start; sleep 15
for _ in $(seq 40); do [ "$(adb shell getprop init.svc.bootanim | tr -d '\r')" = stopped ] && break; sleep 2; done; sleep 12; adb shell input keyevent 82
echo "$WHICH: $(adb shell getprop persist.sys.locale)"
adb install -r -t apks/app-debug.apk >/dev/null || fail install
adb shell settings put global hide_error_dialogs 1; grants
adb shell mkdir -p /sdcard/om_tool; adb push plugin.omplugin /sdcard/om_tool/ >/dev/null
adb shell 'echo true > /sdcard/om_tool/command.txt; echo 1 > /sdcard/om_tool/id.txt'
for _ in 1 2 3; do adb shell am start -W -n $MAIN --es SHOW_DEMO_DIALOG tool_run >/dev/null 2>&1; sleep 10; adb logcat -d -s OMToolE2E | grep -q "run end" && break; done
quiet; adb shell am start -W -n $SCREEN --es om.plugin org.openmanager.music >/dev/null 2>&1; sleep 15; quiet
t=$(texts); shot 1-home; echo "      home: $(echo "$t" | cut -c1-500)"
case "$t" in *"HTTP 400"*) fail "home: HTTP 400" ;; *) [ $(echo "$t" | tr '|' '\n' | wc -l) -gt 12 ] && pass "home: there are songs" || fail "home: nearly empty" ;; esac
tap text "搜索" || tap content-desc "搜索"; sleep 3; f=$(ui | grep -o '<node [^>]*EditText[^>]*>' | head -1 | grep -o 'bounds="[^"]*"' | grep -oE '[0-9]+' | tr '\n' ' '); set -- $f
[ $# -ge 4 ] && { adb shell input tap $((($1+$3)/2)) $((($2+$4)/2)); sleep 1; adb shell input text queen; adb shell input keyevent 66; sleep 8; }
t=$(texts); shot 2-search; echo "      search: $(echo "$t" | cut -c1-400)"; case "$t" in *"HTTP 400"*) fail "search: HTTP 400" ;; *Queen*|*Bohemian*) pass "search: there are results" ;; *) fail "search: nothing" ;; esac
end
