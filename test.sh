#!/bin/bash
# The step where part 2 stops (41d): clear the theme, night yes, screen off and on, start, capture.
PKG=com.y.om; mkdir -p out
adb install -r -g apks/app-debug.apk >/dev/null
MAIN=$(adb shell cmd package resolve-activity --brief -c android.intent.category.LAUNCHER $PKG | tail -1 | tr -d '\r'); echo "main $MAIN"
for p in READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE; do adb shell pm grant $PKG android.permission.$p; done
adb logcat -v threadtime > out/logcat.txt & 
adb shell 'mkdir -p /sdcard/many; for i in $(seq 1 60); do mkdir -p /sdcard/many/d$i; echo x > /sdcard/many/d$i/f; done'
adb shell "su 0 sh -c 'echo om_e2e > /sys/power/wake_lock'"; echo "awake: $(adb shell su 0 cat /sys/power/wake_lock)"
bad=0
for c in $(seq 1 25); do
  s=$(date +%s)
  for mode in no yes; do
    timeout 20 adb shell cmd uimode night $mode >/dev/null 2>&1
    timeout 10 adb shell input keyevent KEYCODE_SLEEP; sleep 2
    timeout 10 adb shell input keyevent KEYCODE_WAKEUP; sleep 2
    timeout 10 adb shell input keyevent 82; sleep 1
    timeout 10 adb shell wm dismiss-keyguard >/dev/null 2>&1
    timeout 20 adb shell am force-stop $PKG; sleep 1
    timeout 30 adb shell am start -W -n "$MAIN" >/dev/null 2>&1; sleep 4
    timeout 30 adb exec-out screencap > out/s.raw 2>/dev/null
    n=$(stat -c %s out/s.raw)
    [ "$n" -gt 1000 ] || { bad=1; echo "cycle $c $mode: NO CAPTURE"; }
  done
  echo "cycle $c: $(( $(date +%s) - s )) s, capture $n bytes"
  if [ $bad = 1 ]; then
    echo "HANG in cycle $c"; timeout 10 adb devices
    timeout 10 adb shell echo alive || echo "adb shell does not answer"
    ps aux | grep -m1 [q]emu-system; top -bn1 | head -12; free -m
    tail -60 out/logcat.txt | cut -c1-200; break
  fi
done
rm -f out/s.raw
grep -aE 'FATAL EXCEPTION|ANR in|Watchdog|GOODBYE' out/logcat.txt | head
grep -c 'resumed from suspend' out/logcat.txt
[ $bad = 0 ] && echo "ALL PASSED: 25 cycles"
exit $bad
