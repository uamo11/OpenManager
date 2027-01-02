#!/bin/bash
# The lists of the firewall are downloaded, with what they bring.
set -u; . ./lib.sh
adb root >/dev/null; adb wait-for-device; sleep 3; adb shell setenforce 0; adb install -r -t -g app.apk >/dev/null || { fail install; end; }
adb shell settings put global hide_error_dialogs 1; grants; adb shell am start -W -n $MAIN >/dev/null 2>&1; sleep 8; quiet
adb shell am start -W -n $PKG/me.zhanghai.android.files.appmanager.firewall.FirewallBlocklistsActivity >/dev/null 2>&1; sleep 5; quiet
SIZE=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); W=${SIZE%x*}; H=${SIZE#*x}
for n in "HaGeZi Multi" "HaGeZi Pro" "StevenBlack Hosts" "OISD Big" "HaGeZi TIF Malware/Phishing" "Bitwire Outbound IP Blocklist" "FireHOL Level 1 IP Sets"; do
    for _ in 1 2 3 4; do tap content-desc "$n" && break; adb shell input swipe $((W/2)) $((H*7/10)) $((W/2)) $((H*4/10)) 700; sleep 2; done || fail "$n is not there"; done
L=/data/data/$PKG/no_backup/firewall/blocklists
for _ in $(seq 40); do adb shell cat $L/lists.json > out/lists.json 2>/dev/null; [ "$(adb shell "ls $L/*.txt | grep -v active" | wc -l)" -ge 7 ] && break; sleep 5; done; sleep 5; shot lists
adb shell "wc -lc $L/*.txt; ls -l $L"; adb shell cat $L/lists.json | cut -c1-1200; echo
for id in hagezi_multi hagezi_pro stevenblack oisd_big hagezi_tif bitwire_outbound firehol_l1; do n=$(adb shell "wc -l < $L/$id.txt" 2>/dev/null | tr -d '\r '); [ "${n:-0}" -gt 1000 ] 2>/dev/null && pass "$id: $n" || fail "$id: ${n:-nothing}"; done
echo "      memory: $(adb shell dumpsys meminfo $PKG | grep -m1 'TOTAL' | tr -s ' ')"
end
