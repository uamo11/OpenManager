set -u; . ./lib.sh; adb root >/dev/null; adb wait-for-device; sleep 3; adb shell setenforce 0
if [ "${ROOT:-}" = 1 ]; then
adb push su /data/local/tmp/omsu >/dev/null
cat > root.sh <<'R'
[ -f /system/xbin/su ] && cmp -s /system/xbin/su /data/local/tmp/omsu && exit 0
mount -t tmpfs -o mode=755 tmpfs /system/xbin && cp /data/local/tmp/omsu /system/xbin/su && chmod 755 /system/xbin/su
R
adb push root.sh /data/local/tmp/root.sh >/dev/null; adb shell sh /data/local/tmp/root.sh
adb shell 'for p in 1 $(pidof zygote64) $(pidof zygote); do nsenter -t $p -m -- /system/bin/sh /data/local/tmp/root.sh; done'
adb shell '/system/xbin/su --daemon >/data/local/tmp/su.log 2>&1 </dev/null &'; sleep 2
fi
adb install -r -t -g ${APK:-app.apk} >/dev/null || { fail install; end; }
adb shell settings put global hide_error_dialogs 1; grants; adb logcat -c; adb shell am start -W -n $MAIN >/dev/null 2>&1; sleep 8; quiet
SIZE=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); W=${SIZE%x*}; H=${SIZE#*x}
