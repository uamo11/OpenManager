#!/bin/bash
# The engine of the firewall with its lists, in an Android with SELinux on.
. ./lib.sh; adb root >/dev/null; adb wait-for-device; sleep 4
echo "      Android $(adb shell getprop ro.build.version.release), Linux $(adb shell uname -r), SELinux $(adb shell getenforce), $(adb shell 'which ipset nft || echo no ipset')" | tr -d '\r'
FW=/data/local/tmp/om-fw; adb push om-fw.bin $FW >/dev/null; adb shell chmod 755 $FW
curl -sSfL https://raw.githubusercontent.com/bitwire-it/ipblocklist/main/outbound.txt > a; curl -sSfL https://raw.githubusercontent.com/firehol/blocklist-ipsets/master/firehol_level1.netset > b
{ cat a b; echo; echo 1.1.1.1/32; } | grep -vE '^#|^(10|192\.168|172\.1[6-9]|172\.2|172\.3|169\.254|127|0|224|240)' > list; adb push list /data/local/tmp/list >/dev/null; echo "      $(wc -l < list) lines"
adb shell 'pm list packages -U 2>/dev/null' | tr -d '\r' > p; U=$(grep -E 'package:(com.android.chrome|com.google.android.youtube|com.google.android.gms) ' p | head -1 | grep -oE '[0-9]+$')
[ -n "$U" ] || U=$(adb shell dumpsys package com.google.android.gms | grep -m1 -oE 'userId=[0-9]+' | cut -d= -f2); echo "      uid $U"
go() { adb shell "su $1,$1,3003 toybox nc -w 5 $2 ${3:-443} </dev/null >/dev/null 2>&1; echo \$?" | tr -d '\r' | tail -1; }
ok() { for _ in 1 2 3; do [ "$(go $2 $3 $4)" = 0 ] && { pass "$1"; return; }; sleep 3; done; fail "$1"; why $2 $3; }; why() { echo "      uid $1: $(adb shell "su $1,$1,3003 toybox nc -w 5 $2 443 </dev/null 2>&1; echo = \$?" | tr "\r\n" "  ")"; echo "      root: $(adb shell "toybox nc -w 5 $2 443 </dev/null 2>&1; echo = \$?" | tr "\r\n" "  "), others: $(adb shell "toybox nc -w 5 8.8.8.8 443 </dev/null 2>&1; echo = \$?" | tr "\r\n" "  ")"; echo "      ours: $(adb shell "iptables-save | grep -c OM_FW" | tr -d "\r") rules, $(adb shell "dumpsys connectivity | grep -m1 -i 'default network'" | tr -d "\r"), $(adb shell "ip route get 1.0.0.1 uid $1" | head -1 | tr -d "\r")"; }; no() { [ "$(go $2 $3 $4)" != 0 ] && pass "$1" || fail "$1"; }
for _ in $(seq 20); do [ "$(go $U 1.0.0.1)" = 0 ] && break; sleep 3; done; ok "before, 1.1.1.1 answers" $U 1.1.1.1; ok "before, 1.0.0.1 answers" $U 1.0.0.1
if [ "$ROUND" = control ]; then adb shell 'svc wifi disable; svc data disable; sleep 4; svc wifi enable; svc data enable'; f=0; for i in $(seq 40); do [ "$(go $U 1.0.0.1)" = 0 ] || { f=$((f+1)); echo "      try $i failed, $(adb shell uptime | tr -d '\r' | cut -c1-40)"; }; sleep 2; done; echo "      control: $f of 40 failed without our firewall"; [ $f = 0 ] && why $U 1.0.0.1; echo "ALL PASSED"; exit 0; fi
adb shell dmesg -c >/dev/null 2>&1; adb logcat -c
apply() { echo "{\"mode\":\"denylist\",\"self_uid\":${1:-10999},\"wifi_blocked\":[],\"mobile_blocked\":[],\"blocked_cidrs_file\":\"/data/local/tmp/list\"}" > j; adb push j /data/local/tmp/j >/dev/null; adb shell "time $FW apply < /data/local/tmp/j" 2>&1 | tr '\r\n' '  ' | cut -c1-500; }
A=$(apply); echo "      $A"; E=$(echo "$A" | grep -oE '"blocklist":"[a-z]+"'); echo "$A" | grep -qE '"blocklist":"(bpf|ipset|nft)"' && pass "the lists are in the kernel ($E)" || { fail "the lists are not in the kernel"; adb shell dmesg | grep -iE "bpf|xt_" | tail -5; }
adb shell 'iptables-save -t filter' | grep OM_FW | sed 's/^/      /'; adb shell 'ls -lZ /sys/fs/bpf/om_fw*' | sed 's/^/      /'
no "1.1.1.1 is blocked" $U 1.1.1.1; ok "1.0.0.1 answers" $U 1.0.0.1; ok "a name answers" $U www.google.com
n=0; for ip in $(grep -E '/32|^[0-9.]+$' a | cut -d/ -f1 | shuf -n 8 --random-source=test.sh); do for _ in 1 2 3; do r=$(adb shell "su $U,$U,3003 toybox nc -w 4 $ip 443 </dev/null 2>&1" | tr '\r\n' '  '); echo "$r" | grep -q abort || break; sleep 3; done; echo "$r" | grep -qiE 'refused|unreachable|prohibited' && n=$((n+1)) || echo "      $ip: $r"; done; [ $n = 8 ] && pass "8 of 8 addresses of Bitwire are refused at once" || fail "$n of 8 addresses of Bitwire are refused at once"
echo "      --- Android changes its own rules after ours"
for c in "bandwidth setiquota omtest0 5000000" "bandwidth removeiquota omtest0" "bandwidth setglobalalert 2097152" "firewall enable denylist" "firewall set_uid_rule standby 10998 deny" "firewall set_uid_rule standby 10998 default"; do echo "      ndc $c: $(adb shell ndc $c 2>&1 | tr '\r\n' '  ' | cut -c1-120)"; done
adb shell 'svc wifi disable; svc data disable; sleep 4; svc wifi enable; svc data enable'; for _ in $(seq 20); do sleep 3; [ "$(go $U 1.0.0.1)" = 0 ] && break; done
ok "after the network came back 1.0.0.1 answers" $U 1.0.0.1; no "and 1.1.1.1 is still blocked" $U 1.1.1.1
adb shell 'iptables -t filter -N omtest && iptables -t filter -X omtest' && pass "the table can still be changed" || fail "the table cannot be changed"
echo 9.9.9.9/32 >> list; adb push list /data/local/tmp/list >/dev/null; A=$(apply); echo "$A" | grep -q '"blocklist":"bpf"' && pass "applied again" || fail "again: $A"; no "1.1.1.1 is still blocked" $U 1.1.1.1; no "9.9.9.9 is now blocked too" $U 9.9.9.9; ok "1.0.0.1 still answers" $U 1.0.0.1
A=$(apply $U); ok "the app itself still reaches 1.1.1.1" $U 1.1.1.1
D=$({ adb shell dmesg; adb logcat -d -b all; } 2>/dev/null | grep -iE 'avc:.*denied.*(bpf|om_fw)|iptables.*(fail|error)|netd.*(iptables|restore).*(fail|error)' | grep -v "denied *{ \(bpf\|perfmon\) }.*capability2" | sort -u | head -8 | cut -c1-260); [ -z "$D" ] && pass "nobody complains" || { fail "complaints"; echo "$D" | sed 's/^/      /'; }
echo "      free: $(adb shell 'grep -E "MemAvailable|Slab|VmallocUsed" /proc/meminfo' | tr -s ' \r\n' ' ')"
adb shell "$FW clear" | sed 's/^/      /'; ok "without it 1.1.1.1 answers" $U 1.1.1.1; [ "$(adb shell 'ls /sys/fs/bpf/om_fw* 2>/dev/null; iptables-save | grep OM_FW' | wc -l)" = 0 ] && pass "nothing is left" || fail "something is left"
echo "      --- /etc/hosts"
echo "0.0.0.0 app-measurement.com" > h; adb push h /data/local/tmp/h >/dev/null
cat > m.sh <<'M'
N=
nsenter -t 1 -m -- true 2>/dev/null && N="nsenter -t 1 -m --"
echo "with: $N"; mkdir -p /data/adb; { cat /system/etc/hosts; echo; cat /data/local/tmp/h; } > /data/adb/om_hosts
chown 0:0 /data/adb/om_hosts; chmod 644 /data/adb/om_hosts; chcon u:object_r:system_file:s0 /data/adb/om_hosts
$N mount -o bind /data/adb/om_hosts /system/etc/hosts; echo "mount: $?"; $N grep " /system/etc/hosts " /proc/self/mountinfo | cut -c1-90
M
adb push m.sh /data/local/tmp/ >/dev/null; adb shell sh /data/local/tmp/m.sh 2>&1 | sed 's/^/      /'
adb shell "ping -c1 -W1 app-measurement.com" 2>&1 | head -1 | grep -qE '\((127.0.0.1|0.0.0.0)\)' && pass "a name is blocked" || fail "a name is not blocked"
[ $FAILED = 0 ] && echo "ALL PASSED" || { echo "SOME FAILED"; exit 1; }
