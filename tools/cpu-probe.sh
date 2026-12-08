#!/usr/bin/env bash
# CPU probe: per-thread CPU of com.y.om while it sits still on each screen, in the background and
# while scrolling (owner report: the phone warms up, CPU sometimes high). A file manager that is
# not being touched should use ~0 % CPU; anything above that is a loop to find.
# Output: cpu-probe/report.txt, cpu-probe/cpu.csv, per-scenario thread tables.
set -u

PKG=com.y.om
OUT=cpu-probe
mkdir -p "$OUT"
REPORT="$OUT/report.txt"
CSV="$OUT/cpu.csv"
: > "$REPORT"
echo "scenario,seconds,process_pct,top_thread,top_thread_pct" > "$CSV"
IDLE_SECONDS=${IDLE_SECONDS:-30}

log() { echo ">>> $*"; echo ">>> $*" >> "$REPORT"; }

adb wait-for-device
while [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" != "1" ]; do sleep 3; done
adb root >/dev/null 2>&1 || true
sleep 3
adb wait-for-device

APK_FILE=$(find apk-to-test -type f -name "*.apk" | head -n 1)
adb install -r -d -t -g "$APK_FILE"
adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow 2>/dev/null || true
adb shell settings put global package_verifier_enable 0 2>/dev/null || true

# Content: a big folder, pictures and videos (thumbnails), an APK (icon), archives.
adb shell "mkdir -p /sdcard/OM_Cpu/many && cd /sdcard/OM_Cpu/many && i=0; while [ \$i -lt 1500 ]; do echo x > f_\$i.txt; i=\$((i+1)); done"
if command -v ffmpeg >/dev/null; then
    mkdir -p /tmp/omcpu
    for i in 1 2 3 4 5 6; do
        ffmpeg -loglevel error -y -f lavfi -i "testsrc=size=640x360:rate=25:duration=4" -c:v libx264 -pix_fmt yuv420p "/tmp/omcpu/clip_$i.mp4" || true
        ffmpeg -loglevel error -y -f lavfi -i "testsrc=size=1200x900" -frames:v 1 "/tmp/omcpu/pic_$i.jpg" || true
    done
    adb shell mkdir -p /sdcard/OM_Cpu/media /sdcard/OM_Cpu/videos
    adb push /tmp/omcpu/. /sdcard/OM_Cpu/media/ >/dev/null 2>&1 || true
    # 60 distinct videos (thumbnails are keyed by path): the burst when the folder opens.
    ffmpeg -loglevel error -y -f lavfi -i "testsrc2=size=1280x720:rate=30:duration=6" -c:v libx264 -pix_fmt yuv420p /tmp/omcpu_v.mp4 || true
    adb push /tmp/omcpu_v.mp4 /sdcard/OM_Cpu/videos/v_00.mp4 >/dev/null 2>&1 || true
    adb shell "cd /sdcard/OM_Cpu/videos && i=1; while [ \$i -lt 60 ]; do cp v_00.mp4 v_\$(printf %02d \$i).mp4; i=\$((i+1)); done"
fi
adb shell "cp /data/app/*/com.y.om*/base.apk /sdcard/OM_Cpu/media/om.apk 2>/dev/null; cp /system/app/*/*.apk /sdcard/OM_Cpu/media/ 2>/dev/null" || true
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/OM_Cpu/media >/dev/null 2>&1 || true

pid_of() { adb shell pidof $PKG | tr -d '\r' | awk '{print $1}'; }

# snapshot <pid>: "tid|comm|utime stime" lines for every thread, then "total|utime stime".
snapshot() {
    adb shell "for t in /proc/$1/task/*; do echo \"\${t##*/}|\$(cat \$t/comm)|\$(sed 's/.*) //' \$t/stat | cut -d' ' -f12,13)\"; done; echo \"total||\$(sed 's/.*) //' /proc/$1/stat | cut -d' ' -f12,13)\"" 2>/dev/null | tr -d '\r'
}

# sample <scenario> <seconds> [action...]: CPU over <seconds>; the action (if any) runs meanwhile.
sample() {
    local name="$1" secs="$2"; shift 2
    local pid a b
    pid=$(pid_of)
    if [ -z "$pid" ]; then
        log "$name: process not running"
        echo "$name,$secs,dead,," >> "$CSV"
        return
    fi
    a=$(snapshot "$pid")
    local t0 t1
    t0=$(date +%s.%N)
    if [ $# -gt 0 ]; then "$@"; fi
    local rest
    rest=$(python3 -c "import time;print(max(0.0, $secs - (time.time() - $t0)))")
    sleep "$rest"
    b=$(snapshot "$pid")
    t1=$(date +%s.%N)
    local file="$OUT/threads_$(echo "$name" | tr -c 'A-Za-z0-9' '_').txt"
    python3 - "$name" "$t0" "$t1" "$CSV" "$file" <<PY >> "$REPORT"
import sys
name, t0, t1, csv, out = sys.argv[1], float(sys.argv[2]), float(sys.argv[3]), sys.argv[4], sys.argv[5]
hz = 100.0
wall = t1 - t0
def parse(s):
    d = {}
    for line in s.splitlines():
        parts = line.split("|")
        if len(parts) != 3 or not parts[2].strip():
            continue
        try:
            u, st = (int(x) for x in parts[2].split())
        except ValueError:
            continue
        d[parts[0]] = (parts[1], u + st)
    return d
a = parse("""$a""")
b = parse("""$b""")
rows = []
for tid, (comm, ticks) in b.items():
    if tid == "total":
        continue
    before = a.get(tid, (comm, 0))[1]
    rows.append((ticks - before, comm, tid))
rows.sort(reverse=True)
total = (b.get("total", ("", 0))[1] - a.get("total", ("", 0))[1]) / hz / wall * 100
lines = ["%6.1f %%  %-16s tid %s" % (d / hz / wall * 100, c, t) for d, c, t in rows if d > 0]
open(out, "w").write("%s: %.1f %% over %.0f s\n%s\n" % (name, total, wall, "\n".join(lines)))
top = rows[0] if rows and rows[0][0] > 0 else (0, "-", "-")
with open(csv, "a") as f:
    f.write("%s,%.0f,%.1f,%s,%.1f\n" % (name, wall, total, top[1], top[0] / hz / wall * 100))
print("%-44s %5.1f %%  (top: %s %.1f %%)" % (name, total, top[1], top[0] / hz / wall * 100))
for l in lines[:6]:
    print("        " + l)
PY
}

scroll_burst() {
    local i
    for i in 1 2 3 4; do
        adb shell input swipe 300 1700 300 500 120; sleep 0.5
        adb shell input swipe 300 500 300 1700 120; sleep 0.5
    done
}

# open_path <file>: Jump to path (debug demo) with a file's path, so its folder opens.
open_path() {
    adb shell am start -n $PKG/me.zhanghai.android.files.filelist.FileListActivity \
        --es SHOW_DEMO_DIALOG jump_to_path >/dev/null 2>&1
    sleep 3
    adb shell input keyevent KEYCODE_MOVE_END
    for _ in $(seq 1 40); do adb shell input keyevent KEYCODE_DEL; done
    adb shell input text "$1"; sleep 1
    adb shell uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1
    local pos
    pos=$(adb shell cat /data/local/tmp/ui.xml | tr '>' '\n' | grep 'resource-id="android:id/button1"' | head -n 1 \
        | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' \
        | awk '{print int(($1+$3)/2), int(($2+$4)/2)}')
    [ -n "$pos" ] && adb shell input tap $pos
}

to_background() {
    adb shell input keyevent KEYCODE_HOME
}

log "Idle CPU of com.y.om per screen (${IDLE_SECONDS} s each, after 8 s to settle); 100 % = one core"

adb shell am force-stop $PKG
adb shell am start -W -n $PKG/me.zhanghai.android.files.filelist.FileListActivity >/dev/null 2>&1
sleep 8
sample "Files: startup idle" "$IDLE_SECONDS"
open_path /sdcard/OM_Cpu/many/f_700.txt; sleep 8
sample "Files: 1500 entries idle" "$IDLE_SECONDS"
sample "Files: 1500 entries scrolling" 20 scroll_burst
sleep 5
sample "Files: idle after scrolling" "$IDLE_SECONDS"
open_path /sdcard/OM_Cpu/media/clip_1.mp4; sleep 8
sample "Files: media thumbnails idle" "$IDLE_SECONDS"
adb shell screencap -p /data/local/tmp/cpu_media.png; adb pull /data/local/tmp/cpu_media.png "$OUT/media.png" >/dev/null 2>&1
# Thumbnail burst: open a folder of 60 videos and measure the first 15 s (parallel decoders).
if adb shell ls /sdcard/OM_Cpu/videos/v_30.mp4 >/dev/null 2>&1; then
    open_path_go() { open_path /sdcard/OM_Cpu/videos/v_30.mp4; }
    sample "Files: 60 videos opening (thumbnail burst)" 15 open_path_go
    sample "Files: 60 videos scrolling" 15 scroll_burst
    sleep 5
    sample "Files: 60 videos idle" 20
    adb shell screencap -p /data/local/tmp/cpu_videos.png; adb pull /data/local/tmp/cpu_videos.png "$OUT/videos.png" >/dev/null 2>&1
    adb shell "ps -T -p \$(pidof $PKG) | wc -l" > "$OUT/threads_after_videos.txt" 2>/dev/null
fi
to_background; sleep 8
sample "Background after Files" "$IDLE_SECONDS"
adb shell dumpsys alarm | grep -A3 "$PKG" > "$OUT/alarms.txt" 2>/dev/null
adb shell dumpsys jobscheduler | grep -B2 -A6 "$PKG" > "$OUT/jobs.txt" 2>/dev/null
adb shell dumpsys power | grep -i "$PKG\|wake_lock\|WAKE" > "$OUT/wakelocks.txt" 2>/dev/null
adb shell dumpsys activity services $PKG > "$OUT/services.txt" 2>/dev/null

for screen in \
    "Installed apps|me.zhanghai.android.files.appmanager.InstalledAppsActivity" \
    "Running apps|me.zhanghai.android.files.appmanager.running.RunningAppsActivity" \
    "Terminal|me.zhanghai.android.files.terminal.TerminalActivity" \
    "Settings|me.zhanghai.android.files.settings.SettingsActivity" \
    "About|me.zhanghai.android.files.about.AboutActivity"; do
    name=${screen%%|*}; cls=${screen#*|}
    adb shell am start -W -n "$PKG/$cls" >/dev/null 2>&1
    sleep 8
    sample "$name: idle" "$IDLE_SECONDS"
    adb shell screencap -p /data/local/tmp/cpu_s.png; adb pull /data/local/tmp/cpu_s.png "$OUT/$(echo "$name" | tr -c 'A-Za-z0-9' '_').png" >/dev/null 2>&1
    to_background; sleep 6
    sample "Background after $name" 20
done

adb shell am start -W -n $PKG/me.zhanghai.android.files.filelist.FileListActivity --es SHOW_DEMO_DIALOG editor >/dev/null 2>&1
sleep 8
sample "Editor: idle" "$IDLE_SECONDS"
to_background; sleep 6
sample "Background after Editor" 20

# Video player: playing is real work; paused should be ~0.
if adb shell ls /sdcard/OM_Cpu/media/clip_1.mp4 >/dev/null 2>&1; then
    adb shell am start -W -n $PKG/me.zhanghai.android.files.viewer.video.VideoPlayerActivity \
        -a android.intent.action.VIEW -d "file:///sdcard/OM_Cpu/media/clip_1.mp4" -t video/mp4 >/dev/null 2>&1
    sleep 3
    sample "Video: playing (4 s clip, loop?)" 15
    adb shell input keyevent KEYCODE_MEDIA_PAUSE; sleep 2
    sample "Video: paused" 20
    to_background; sleep 6
    sample "Background after Video" 20
fi

# Long background: anything periodic shows up here.
sleep 30
sample "Background, 1 minute later" 60
adb shell dumpsys cpuinfo | head -40 > "$OUT/cpuinfo.txt"
adb logcat -d > "$OUT/logcat.txt"
if grep -q "FATAL EXCEPTION.*\|Process: $PKG" "$OUT/logcat.txt" && grep -q "AndroidRuntime.*$PKG" "$OUT/logcat.txt"; then
    log "FATAL EXCEPTION found in logcat"
fi
log "Done."
cat "$CSV" >> "$REPORT"
