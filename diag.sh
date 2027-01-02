#!/bin/bash
. ./lib.sh; adb root >/dev/null; adb wait-for-device; sleep 3; adb shell setenforce 0; adb install -r -t -g app.apk >/dev/null
FW="$(dirname "$(adb shell pm path $PKG | head -1 | tr -d '\r' | sed 's/^package://')")/lib/$(adb shell getprop ro.product.cpu.abi | tr -d '\r')/libomfw.so"
echo "0.0.0.0 app-measurement.com" > h; adb push h /data/local/tmp/h >/dev/null; echo "1.1.1.1/32" > c; adb push c /data/local/tmp/c >/dev/null
cat > m.sh <<'M'
set -x
id; sh -c 'readlink /proc/self/ns/mnt /proc/1/ns/mnt'
nsenter -t 1 -m true; echo "nsenter $?"
mkdir -p /data/adb; { cat /system/etc/hosts; echo; cat /data/local/tmp/h; } > /data/adb/om_hosts; echo "write $?"
chown 0:0 /data/adb/om_hosts; chmod 644 /data/adb/om_hosts; chcon u:object_r:system_file:s0 /data/adb/om_hosts
nsenter -t 1 -m mount -o bind /data/adb/om_hosts /system/etc/hosts; echo "mount in 1: $?"
nsenter -t 1 -m grep " /system/etc/hosts " /proc/self/mountinfo; nsenter -t 1 -m grep hosts /proc/1/mountinfo
mount -o bind /data/adb/om_hosts /system/etc/hosts; echo "mount here: $?"; grep hosts /proc/self/mountinfo; cat /system/etc/hosts | tail -2
M
adb push m.sh /data/local/tmp/ >/dev/null; adb shell sh /data/local/tmp/m.sh 2>&1 | sed 's/^/      /'
adb shell "ping -c1 -W1 app-measurement.com" 2>&1 | head -1 | sed 's/^/      /'
U=$(adb shell pm list packages -U com.android.chrome | grep -oE 'uid:[0-9]+' | head -1 | cut -d: -f2)
C="su $U,$U,3003 toybox nc -w 5 1.1.1.1 443 </dev/null; echo code \$?"
echo "      before: $(adb shell "$C" 2>&1 | tr '\r\n' '  ')"
echo "      $(adb shell "echo '{\"mode\":\"denylist\",\"self_uid\":10999,\"wifi_blocked\":[],\"mobile_blocked\":[],\"blocked_cidrs_file\":\"/data/local/tmp/c\"}' | $FW apply" | cut -c1-600)"
echo "      $(adb shell $FW status | cut -c1-600)"; echo "      after: $(adb shell "$C" 2>&1 | tr '\r\n' '  ')"
adb shell 'iptables -S OUTPUT; iptables-save | grep -iE "om[-_]|1.1.1.1"; ipset list -n 2>/dev/null; ls /sys/fs/bpf 2>/dev/null | head -30' | sed 's/^/      /'
echo "PASS  done"
