#!/bin/bash
. ./lib.sh; PROBE=com.om.apkprobe; A="Android $(adb shell getprop ro.build.version.release | tr -d '\r')"; echo "$A"
DISK=$PKG/me.zhanghai.android.files.diskanalysis.DiskAnalysisActivity
adb root >/dev/null; adb wait-for-device; sleep 2; adb shell setenforce 0
adb shell "su 0 true" 2>/dev/null; echo om_next > /dev/null; adb shell 'echo om_next > /sys/power/wake_lock'
adb install -r -t -g apks/app-debug.apk >/dev/null || fail "install"; grants
PREFS=/data/data/$PKG/shared_prefs/${PKG}_preferences.xml
pref() { adb shell am force-stop $PKG; adb shell "sed -i -e '/\"$1\"/d' -e 's#</map>#<boolean name=\"$1\" value=\"$2\" /></map>#' $PREFS; chown \$(stat -c %u:%g /data/data/$PKG) $PREFS; chmod 660 $PREFS"; }
open() { adb shell am force-stop $PKG; sleep 1; adb shell "sed -i -e 's#\(name=\"key_version_code\" value=\"\)[0-9]*#\1285#' $PREFS; chown \$(stat -c %u:%g /data/data/$PKG) $PREFS; chmod 660 $PREFS"; view file:///storage/emulated/0/om_next; sleep 6; quiet; }
adb shell 'mkdir -p /sdcard/om_next /data/media/0/Android/data/com.other.game/files/deep/er; dd if=/dev/zero of=/data/media/0/Android/data/com.other.game/files/deep/er/blob.bin bs=1048576 count=64 2>/dev/null; echo hi > /data/media/0/Android/data/com.other.game/files/a.txt'
adb push probe.apk /sdcard/om_next/probe.apk >/dev/null; head -c 3000 /dev/urandom > odd.zzz; adb push odd.zzz /sdcard/om_next/odd.zzz >/dev/null
disk() { adb shell am force-stop $PKG; adb shell am start -W -n $DISK --es me.zhanghai.android.files.diskanalysis.extra.PATH /storage/emulated/0 >/dev/null 2>&1; sleep ${2:-9}; quiet; shot "$1"; T=$(texts); adb shell input swipe 500 1800 500 700 400; sleep 2; shot "$1-b"; T="$T|$(texts)"; echo "      $1: $(echo "$T" | cut -c1-900)"; }
adb shell am start -W -n $MAIN >/dev/null 2>&1; sleep 7; quiet
if [ "$PART" = disk ]; then
echo "=== Disk analysis without root"
disk disk-noroot
echo "$T" | grep -qi 'blob.bin' && fail "blob.bin is seen without root?" || pass "without root the file of the other app is not seen"
echo "$T" | grep -qiE 'could not|couldn|cannot|not be read|unreadable|without access' && pass "and it says that some folders could not be read" || fail "it does not say what is missing"
echo "=== su"
cat > root.sh <<'R'
[ -f /system/xbin/su ] && cmp -s /system/xbin/su /data/local/tmp/omsu && exit 0
mount -t tmpfs -o mode=755 tmpfs /system/xbin && cp /data/local/tmp/omsu /system/xbin/su && chmod 755 /system/xbin/su
R
adb push su /data/local/tmp/omsu >/dev/null; adb push root.sh /data/local/tmp/root.sh >/dev/null; adb shell sh /data/local/tmp/root.sh
adb shell 'for p in 1 $(pidof zygote64) $(pidof zygote); do nsenter -t $p -m -- /system/bin/sh /data/local/tmp/root.sh; done'
adb shell '/system/xbin/su --daemon >/data/local/tmp/su.log 2>&1 </dev/null &'; sleep 2
adb shell 'su -c id' | grep -q uid=0 && echo "      su works" || fail "the test su does not work"
echo "=== Disk analysis with root (#77)"
disk disk-root 12
echo "$T" | grep -qE 'blob.bin|Android.64[.]' && pass "with root the 64 MB of the other app are counted" || fail "the file of the other app is missing"
echo "$T" | grep -qiE 'could not|couldn|cannot|not be read|unreadable|without access' && fail "it still says that folders could not be read" || pass "nothing is left as unreadable"
elif [ "$PART" = install ]; then
echo "=== su"
cat > root.sh <<'R'
[ -f /system/xbin/su ] && cmp -s /system/xbin/su /data/local/tmp/omsu && exit 0
mount -t tmpfs -o mode=755 tmpfs /system/xbin && cp /data/local/tmp/omsu /system/xbin/su && chmod 755 /system/xbin/su
R
adb push su /data/local/tmp/omsu >/dev/null; adb push root.sh /data/local/tmp/root.sh >/dev/null; adb shell sh /data/local/tmp/root.sh
adb shell 'for p in 1 $(pidof zygote64) $(pidof zygote); do nsenter -t $p -m -- /system/bin/sh /data/local/tmp/root.sh; done'
adb shell '/system/xbin/su --daemon >/data/local/tmp/su.log 2>&1 </dev/null &'; sleep 2
adb shell 'su -c id' | grep -q uid=0 && echo "      su works" || fail "the test su does not work"
echo "=== Install for one user (#73)"
U=$(adb shell pm create-user two | grep -o '[0-9]*' | tail -1); adb shell am start-user $U >/dev/null; sleep 8; echo "      users: $(adb shell pm list users | tr -d '\r' | tr '\n' ' ')"
has() { adb shell pm list packages --user $1 $PROBE | grep -c $PROBE; }
ask() { open; tap text probe.apk || fail "$1: no probe.apk"; sleep 4; shot "$1-dialog"; button Install || fail "$1: no Install button"; sleep 2; shot "$1-after"; }
ask root; sleep 8
[ "$(has 0)$(has $U)" = 10 ] && pass "installed with root only for this user" || fail "user 0: $(has 0), user $U: $(has $U)"
echo "=== Ask first"
adb uninstall $PROBE >/dev/null; pref key_double_confirmation_apk true; ask confirm; sleep 4; T=$(texts); echo "      $T"
case "$T" in *Root*) [ "$(has 0)" = 0 ] && pass "it asks before installing with root" || fail "installed before answering";; *) fail "it does not ask";; esac
button Install; sleep 9; [ "$(has 0)" = 1 ] && pass "and installs after saying yes" || fail "not installed after saying yes"
echo "=== Turned off in Settings"
adb uninstall $PROBE >/dev/null; pref key_double_confirmation_apk false; pref key_use_root_install false; pref key_use_shizuku_install false; ask off; sleep 5; shot off-end
F=$(adb shell dumpsys window | grep -m1 mCurrentFocus); echo "      $F"
[ "$(has 0)" = 0 ] && case "$F" in *ackageinstaller*|*permissioncontroller*|*settings*) pass "with both off Android's own installer opens";; *) fail "what opened is not the system";; esac || fail "installed without asking, with both off"
else
echo "=== Hide the recent folders and the back button (#81)"
side() { adb shell am force-stop $PKG; view file:///storage/emulated/0/Download; sleep 6; view file:///storage/emulated/0/om_next; sleep 6; quiet; X=$(ui); BACK=$(echo "$X" | grep -c 'id/btnMainBack"'); shot "side-$1-top"
  # The menu button, at the left of the title: the edge of the screen is the back gesture of Android.
  Y=$(echo "$X" | python3 -I -c '
import re,sys
n=[n for n in re.findall(r"<node [^>]*>",sys.stdin.read()) if "om_next/\"" in n][0]
print(sum(map(int,re.search(r"\[\d+,(\d+)\]\[\d+,(\d+)\]",n).groups()))//2)'); adb shell input tap 72 $Y; sleep 3; shot "side-$1"; X=$(ui); echo "$X" | grep -q 'id/btnDrawerSettings"' && OPEN=1 || OPEN=0
  adb shell input swipe 400 1700 400 900 400; sleep 2; shot "side-$1-down"; X="$X$(ui)"; REC=$(echo "$X" | grep -ci 'text="Recent folders"'); echo "      $1: bar open $OPEN, back button $BACK, recent folders $REC"; }
side shown; [ $OPEN$BACK = 11 ] && [ $REC -ge 1 ] && pass "both are there by default" || fail "both should be there"
pref key_show_recent_folders_sidebar false; pref key_show_top_back_button false
side hidden; [ $OPEN$BACK = 10 ] && [ $REC = 0 ] && pass "both can be hidden" || fail "something is still there"
echo "=== Open as, on a small screen"
adb shell wm density 600; sleep 3; open; tap text odd.zzz; sleep 3; shot open-as
B=$(at text Close); H=$(adb shell wm size | grep -o 'x[0-9]*' | tail -1 | tr -d x); echo "      Close at: $B of $H · $(texts | cut -c1-300)"
[ -n "$B" ] && [ ${B#* } -lt $((H - 60)) ] && pass "the buttons are in view" || fail "the buttons are cut"
adb shell input swipe 500 1500 500 700 400; sleep 1; shot open-as-down; texts | grep -qi 'other app' && pass "and the last rows are reached by scrolling" || echo "      last rows: $(texts)"
adb shell wm density reset
fi
end
