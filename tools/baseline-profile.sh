#!/usr/bin/env bash
# Baseline Profile: records which classes and methods the release build runs at start and in the
# first screens (ART's own JIT profile, dumped as text), and measures cold start with and without
# a profile on the same APK. Runs on the CI emulator (baseline-profile.yml); the result is
# filtered by tools/baseline-profile-filter.py into app/src/main/baseline-prof.txt.
set -u
PKG=com.y.om
MAIN=$PKG/me.zhanghai.android.files.filelist.FileListActivity
OUT=baseline-profile
mkdir -p "$OUT"
log() { echo ">>> $*" | tee -a "$OUT/report.txt"; }

adb wait-for-device
while [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" != "1" ]; do sleep 3; done
adb root >/dev/null 2>&1 || true
sleep 3
adb wait-for-device

APK=$(find apk-to-test -name '*.apk' | head -1)
adb install -r -d -t "$APK" || exit 1
adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow 2>/dev/null || true
adb shell pm grant $PKG android.permission.READ_EXTERNAL_STORAGE 2>/dev/null || true
adb shell pm grant $PKG android.permission.WRITE_EXTERNAL_STORAGE 2>/dev/null || true
adb shell "mkdir -p /sdcard/OM_Profile && cd /sdcard/OM_Profile && i=0; while [ \$i -lt 200 ]; do echo x > f_\$i.txt; i=\$((i+1)); done; i=0; while [ \$i -lt 20 ]; do mkdir -p d_\$i; i=\$((i+1)); done"

# 1. Record: interpret everything, use the app, save the JIT profile.
adb shell cmd package compile --reset $PKG >/dev/null 2>&1
adb shell cmd package compile -f -m verify $PKG >/dev/null 2>&1
for round in 1 2 3 4 5; do
    adb shell am start -W -S -n $MAIN >/dev/null 2>&1
    sleep 4
    # Scroll the list, open the drawer/menu area, go into a folder and back.
    adb shell input swipe 540 1600 540 600 200; sleep 1
    adb shell input swipe 540 600 540 1600 200; sleep 1
    adb shell input keyevent KEYCODE_MENU; sleep 1
    adb shell input keyevent KEYCODE_BACK; sleep 1
    adb shell am start -W -n $MAIN -a android.intent.action.VIEW -d "file:///sdcard/OM_Profile" >/dev/null 2>&1; sleep 3
    adb shell input swipe 540 1600 540 600 200; sleep 1
    adb shell input keyevent KEYCODE_BACK; sleep 1
    pid=$(adb shell pidof $PKG | tr -d '\r')
    [ -n "$pid" ] && adb shell kill -s SIGUSR1 "$pid"
    sleep 3
done
adb shell cmd package dump-profiles --dump-classes-and-methods $PKG 2>&1 | tee -a "$OUT/report.txt"
adb shell ls -la /data/misc/profman/ 2>&1 | tee -a "$OUT/report.txt"
for f in $(adb shell ls /data/misc/profman/ | tr -d '\r' | grep "^$PKG"); do
    adb pull "/data/misc/profman/$f" "$OUT/$f" >/dev/null
done
ls -la "$OUT"

# 2. Cold start: no AOT (verify) against the APK's own baseline profile compiled.
cold() {
    local label="$1" total=0 n=0 t
    for i in 1 2 3 4 5 6 7 8; do
        adb shell am force-stop $PKG; sleep 2
        t=$(adb shell am start -W -S -n $MAIN 2>/dev/null | tr -d '\r' | awk -F': ' '/TotalTime/{print $2}')
        [ -z "$t" ] && continue
        [ "$i" -le 2 ] && continue   # warm the page cache first
        echo "$label run $i: $t ms" >> "$OUT/report.txt"
        total=$((total + t)); n=$((n + 1))
    done
    [ "$n" -gt 0 ] && log "COLD $label avg=$((total / n)) ms over $n runs"
}
adb shell cmd package compile --reset $PKG >/dev/null 2>&1
adb shell cmd package compile -f -m verify $PKG >/dev/null 2>&1
cold "no-profile(verify)"
# The baseline profile shipped in the APK (assets/dexopt), installed as profileinstaller does.
adb shell cmd package compile --reset $PKG >/dev/null 2>&1
adb shell am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE -n $PKG/androidx.profileinstaller.ProfileInstallReceiver 2>&1 | tail -1 | tee -a "$OUT/report.txt"
sleep 3
adb shell cmd package compile -f -m speed-profile $PKG 2>&1 | tail -1 | tee -a "$OUT/report.txt"
adb shell dumpsys package dexopt 2>/dev/null | grep -A3 "\[$PKG\]" | tee -a "$OUT/report.txt"
cold "baseline-profile(speed-profile)"
adb shell am force-stop $PKG
