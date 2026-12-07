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

APK=$(find apk-to-test -name 'with*.apk' | head -1)
adb install -r -d -t -g "$APK" || exit 1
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

adb shell svc power stayon true
adb shell settings put system screen_off_timeout 1800000
# 2. Cold start of the APK without our profile (only the libraries' own) and with it, both compiled
#    as a phone does after profileinstaller ran (speed-profile), and both interpreted (verify).
launch_ms() {
    local out t
    # From the launcher, screen on and unlocked: otherwise ATMS does not track the launch
    # ("LaunchState: UNKNOWN (0)").
    adb shell input keyevent KEYCODE_WAKEUP
    adb shell wm dismiss-keyguard >/dev/null 2>&1
    adb shell input keyevent KEYCODE_HOME; sleep 1
    adb shell am force-stop $PKG; sleep 1
    PID_BEFORE=$(adb shell pidof $PKG | tr -d '\r')
    adb logcat -c
    out=$(adb shell am start -W -S -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $MAIN 2>&1 | tr -d '\r')
    t=$(echo "$out" | awk -F': ' '/TotalTime/{print $2}')
    if [ -z "$t" ] || [ "$t" = 0 ]; then
        sleep 2
        # "Displayed com.y.om/...: +1s234ms"
        t=$(adb logcat -d -s ActivityTaskManager 2>/dev/null | tr -d '\r' | grep -m1 "Displayed $PKG" | sed -E 's/.*: \+//; s/ .*//' |
            awk '{ s=0; if (match($0, /[0-9]+s/)) { s=substr($0, RSTART, RLENGTH-1)*1000 } if (match($0, /[0-9]+ms/)) { s+=substr($0, RSTART, RLENGTH-2) } print s }')
    fi
    {
        echo "--- launch (pid before: ${PID_BEFORE:-none})"
        echo "$out" | grep -E "LaunchState|TotalTime|Warning|Activity:"
        adb logcat -d -s ActivityTaskManager 2>/dev/null | tr -d '\r' | grep -E "Displayed|Fully drawn" | head -3
    } >> "$OUT/launches.txt"
    echo "${t:-0}"
}
cold() {
    local label="$1" total=0 n=0 t list=""
    for i in 1 2 3 4 5 6 7 8 9 10; do
        adb shell am force-stop $PKG; sleep 2
        t=$(launch_ms)
        sleep 3
        [ "$i" -le 2 ] && continue   # warm the page cache first
        [ "${t:-0}" -gt 0 ] || continue
        list="$list $t"; total=$((total + t)); n=$((n + 1))
    done
    local median
    median=$(echo $list | tr ' ' '\n' | sort -n | awk '{a[NR]=$1} END {if (NR) print a[int((NR+1)/2)]; else print 0}')
    log "COLD $label median=${median} ms avg=$([ $n -gt 0 ] && echo $((total / n)) || echo 0) ms runs:$list"
}
measure_apk() {
    local apk="$1" name="$2"
    adb install -r -d -t -g "$apk" >/dev/null || { log "install failed: $apk"; return; }
    adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow 2>/dev/null || true
    adb shell cmd package compile --reset $PKG >/dev/null 2>&1
    adb shell cmd package compile -f -m verify $PKG >/dev/null 2>&1
    cold "$name verify (no AOT)"
    adb shell cmd package compile --reset $PKG >/dev/null 2>&1
    adb shell am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE -n $PKG/androidx.profileinstaller.ProfileInstallReceiver 2>&1 | tail -1 >> "$OUT/report.txt"
    sleep 3
    adb shell cmd package compile -f -m speed-profile $PKG 2>&1 | tail -1 >> "$OUT/report.txt"
    adb shell dumpsys package dexopt 2>/dev/null | grep -A3 "\[$PKG\]" | grep status >> "$OUT/report.txt"
    cold "$name speed-profile"
}
WITHOUT=$(find apk-to-test -name 'without*.apk' | head -1)
[ -n "$WITHOUT" ] && measure_apk "$WITHOUT" "libraries' profile only:"
measure_apk "$APK" "with OpenManager's profile:"
adb shell am force-stop $PKG
