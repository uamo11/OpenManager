#!/bin/bash
# What a big /etc/hosts costs in each Android.
adb root >/dev/null; adb wait-for-device; sleep 3; adb shell setenforce 0; adb shell 'mount | grep -c " /system "' >/dev/null
echo "PASS  Android $(adb shell getprop ro.build.version.release)"
cpu() { adb shell 'cat /proc/$(pidof netd)/stat' | awk '{print $14+$15}'; }
run() { adb shell 'a=$(date +%s%N); for i in $(seq 20); do ping -c 1 -W 1 '$1' >/dev/null 2>&1; done; echo $((($(date +%s%N)-a)/20000000))' | tr -d '\r'; }
for n in 0 150000 300000 600000; do
    python3 -c "
import random; random.seed(1)
print('127.0.0.1 localhost\n::1 ip6-localhost')
for i in range($n): print('0.0.0.0 %x.%x.example.com' % (random.getrandbits(40), i))
print('0.0.0.0 last.example.com')" > hosts
    adb shell 'umount /system/etc/hosts 2>/dev/null'; adb push hosts /data/local/tmp/hosts >/dev/null; adb shell 'chmod 644 /data/local/tmp/hosts; mount -o bind /data/local/tmp/hosts /system/etc/hosts; nsenter -t 1 -m mount -o bind /data/local/tmp/hosts /system/etc/hosts 2>/dev/null'
    adb shell 'ping -c 1 -W 1 last.example.com' >/dev/null 2>&1; sleep 1; a=$(cpu); x=$(run last.example.com); b=$(cpu); y=$(run 'n$i.invalid'); c=$(cpu)
    echo "PASS  $n names: blocked $x ms, netd $((b-a)); not there $y ms, netd $((c-b)) hundredths of a second in 20 lookups; netd $(adb shell 'grep VmRSS /proc/$(pidof netd)/status' | tr -s '\t ' ' ' | cut -d' ' -f2) KB; $(adb shell 'ping -c 1 -W 1 last.example.com 2>&1' | head -1 | cut -c1-50)"
done
