#!/usr/bin/env bash
# Screenshots for the website (web/screenshots), taken on the CI emulator with realistic demo
# files: themes (dark, AMOLED, light), Material 3 accent colors, the main zones of the app,
# settings and languages. Output: web-shots/*.png (converted to WebP by the workflow).
set -u
PKG=com.y.om
MAIN=$PKG/me.zhanghai.android.files.filelist.FileListActivity
SETTINGS=$PKG/me.zhanghai.android.files.settings.SettingsActivity
SMART=$PKG/me.zhanghai.android.files.filelist.SmartOpenActivity
OUT=web-shots
mkdir -p "$OUT"
log() { echo "$*" | tee -a "$OUT/log.txt"; }

shot() {
    sleep "${2:-2}"
    adb shell screencap -p "/data/local/tmp/$1.png" >/dev/null 2>&1
    adb pull "/data/local/tmp/$1.png" "$OUT/$1.png" >/dev/null 2>&1 && log "shot $1" || log "MISSING $1"
}
demo() { adb shell am start -n "$MAIN" --es SHOW_DEMO_DIALOG "$1" >/dev/null 2>&1; }
open_dir() { adb shell am start -W -n "$MAIN" -a android.intent.action.VIEW --es "$PKG.extra.PATH_URI" "file:///storage/emulated/0/$1" >/dev/null 2>&1; }
settings_with() { adb shell am start -W -n "$SETTINGS" "$@" >/dev/null 2>&1; }
stop_app() { adb shell am force-stop $PKG; sleep 1; }
find_text() {
    adb shell uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1
    adb shell cat /data/local/tmp/ui.xml > "$OUT/ui.xml" 2>/dev/null
    python3 - "$OUT/ui.xml" "$@" <<'PY'
import re, sys, html
xml = open(sys.argv[1], encoding="utf-8", errors="replace").read()
for label in sys.argv[2:]:
    for node in re.findall(r"<node [^>]*>", xml):
        t = re.search(r' text="([^"]*)"', node)
        if t and label.lower() in html.unescape(t.group(1)).lower():
            x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
            print((x1 + x2) // 2, (y1 + y2) // 2)
            sys.exit(0)
sys.exit(1)
PY
}

# find_desc <content description>: center of the first node whose content-desc is exactly that
# (toolbar actions carry their title there, not in text).
find_desc() {
    adb shell uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1
    adb shell cat /data/local/tmp/ui.xml > "$OUT/ui.xml" 2>/dev/null
    python3 - "$OUT/ui.xml" "$1" <<'PY'
import re, sys, html
xml = open(sys.argv[1], encoding="utf-8", errors="replace").read()
for node in re.findall(r"<node [^>]*>", xml):
    t = re.search(r' content-desc="([^"]*)"', node)
    if t and html.unescape(t.group(1)).lower() == sys.argv[2].lower():
        x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
        print((x1 + x2) // 2, (y1 + y2) // 2)
        sys.exit(0)
sys.exit(1)
PY
}

# node_id <resource-id suffix>: center of the first node with that id.
node_id() {
    adb shell uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1
    adb shell cat /data/local/tmp/ui.xml > "$OUT/ui.xml" 2>/dev/null
    python3 - "$OUT/ui.xml" "$1" <<'PY'
import re, sys
xml = open(sys.argv[1], encoding="utf-8", errors="replace").read()
for node in re.findall(r"<node [^>]*>", xml):
    if re.search(r'resource-id="[^"]*:id/%s"' % re.escape(sys.argv[2]), node):
        x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
        print((x1 + x2) // 2, (y1 + y2) // 2)
        sys.exit(0)
sys.exit(1)
PY
}
# Settings opened at the Appearance section (not at the root status card).
settings_appearance() {
    settings_with "$@"; sleep 3
    pos=$(find_text "Appearance") && adb shell input tap $pos
    sleep 2
}

APK=$(find apk-to-test -name "*.apk" | head -n 1)
adb install -r -d -t "$APK" >/dev/null
# OpenManager follows the system theme by default (2.0.62); these checks and captures expect the
# dark theme it used to start with.
adb shell am start -W -n com.y.om/me.zhanghai.android.files.settings.SettingsActivity --es DEMO_THEME dark >/dev/null 2>&1; sleep 3
adb shell am force-stop com.y.om
for p in READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE POST_NOTIFICATIONS; do
    adb shell pm grant $PKG android.permission.$p 2>/dev/null || true
done
adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow 2>/dev/null || true
# Clean status bar: fixed time, full battery and signal, no notification icons.
adb shell settings put global sysui_demo_allowed 1
adb shell am broadcast -a com.android.systemui.demo -e command enter >/dev/null
adb shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 1200 >/dev/null
adb shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false >/dev/null
adb shell am broadcast -a com.android.systemui.demo -e command network -e wifi show -e level 4 >/dev/null
adb shell am broadcast -a com.android.systemui.demo -e command network -e mobile show -e datatype none -e level 4 >/dev/null
adb shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false >/dev/null

log "=== Demo files ==="
# adb push into a folder that does not exist fails: create them all first.
adb shell mkdir -p /sdcard/DCIM/Camera /sdcard/Movies /sdcard/Music /sdcard/Documents/Projects /sdcard/Download
python3 - "$OUT/fixtures" <<'PY'
import os, sys, colorsys
from PIL import Image, ImageDraw
out = sys.argv[1]; os.makedirs(out, exist_ok=True)
scenes = [("IMG_20261102_181544.jpg", 4000, 3000, 0.58), ("IMG_20261104_074210.jpg", 4000, 3000, 0.08),
          ("IMG_20261109_203015.jpg", 3000, 4000, 0.75), ("IMG_20261112_131902.jpg", 1920, 1080, 0.33),
          ("IMG_20261118_095533.jpg", 4000, 3000, 0.95), ("IMG_20261120_172740.jpg", 2560, 1440, 0.48)]
for name, w, h, hue in scenes:
    img = Image.new("RGB", (w // 4, h // 4))
    d = ImageDraw.Draw(img)
    for y in range(img.height):
        r, g, b = colorsys.hsv_to_rgb((hue + y / img.height * 0.18) % 1, 0.55, 0.95 - y / img.height * 0.45)
        d.line([(0, y), (img.width, y)], fill=(int(r * 255), int(g * 255), int(b * 255)))
    d.ellipse([img.width * 0.55, img.height * 0.12, img.width * 0.8, img.height * 0.12 + img.width * 0.25], fill=(255, 236, 190))
    pts = [(0, img.height)] + [(x, img.height * 0.65 - ((x * 7) % 90) - (x % 53)) for x in range(0, img.width + 40, 40)] + [(img.width, img.height)]
    d.polygon(pts, fill=(30, 40, 60))
    img.resize((w, h)).save(os.path.join(out, name), quality=82)
PY
for f in "$OUT"/fixtures/*.jpg; do adb push "$f" /sdcard/DCIM/Camera/ >/dev/null; done
ffmpeg -loglevel error -f lavfi -i testsrc2=size=3840x2160:rate=30 -t 2 -c:v libx264 -pix_fmt yuv420p "$OUT/fixtures/VID_20261115_210402.mp4"
ffmpeg -loglevel error -f lavfi -i testsrc2=size=1920x1080:rate=30 -t 2 -c:v libx264 -pix_fmt yuv420p "$OUT/fixtures/VID_20261119_120914.mp4"
adb push "$OUT/fixtures/VID_20261115_210402.mp4" /sdcard/DCIM/Camera/ >/dev/null
adb push "$OUT/fixtures/VID_20261119_120914.mp4" /sdcard/DCIM/Camera/ >/dev/null
for t in "Lo-fi Night" "Morning Run" "Deep Focus"; do
    ffmpeg -loglevel error -f lavfi -i "sine=frequency=330:duration=3" -b:a 128k "$OUT/fixtures/$t.mp3"
    adb push "$OUT/fixtures/$t.mp3" "/sdcard/Music/$t.mp3" >/dev/null
done
adb shell mkdir -p /sdcard/Documents/Projects /sdcard/Download
adb push "$APK" /sdcard/Download/OpenManager.apk >/dev/null
printf '#!/system/bin/sh\n# Daily backup of my photos\nSRC=/sdcard/DCIM/Camera\nDST=/sdcard/Backups/$(date +%%F)\nmkdir -p "$DST"\nfor f in "$SRC"/*.jpg; do\n  cp "$f" "$DST/" && echo "copied $(basename "$f")"\ndone\necho "Backup done: $(ls "$DST" | wc -l) files"\n' > "$OUT/fixtures/backup.sh"
printf '# Notes\n\n- Rename holiday photos\n- Sign the release APK\n- Check the VPS logs\n' > "$OUT/fixtures/notes.md"
adb push "$OUT/fixtures/backup.sh" /sdcard/Documents/backup.sh >/dev/null
adb push "$OUT/fixtures/notes.md" /sdcard/Documents/notes.md >/dev/null
python3 - "$OUT/fixtures/Manual.pdf" <<'PY'
import sys
pages = 3
objs = ["<< /Type /Catalog /Pages 2 0 R >>",
        "<< /Type /Pages /Kids [%s] /Count %d >>" % (" ".join("%d 0 R" % (4 + 2 * i) for i in range(pages)), pages),
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"]
streams = {}
for i in range(pages):
    objs.append("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents %d 0 R /Resources << /Font << /F1 3 0 R >> >> >>" % (5 + 2 * i))
    objs.append(None)
    body = "BT /F1 30 Tf 60 760 Td (OpenManager - User Guide) Tj ET BT /F1 18 Tf 60 720 Td (Chapter %d) Tj ET " % (i + 1)
    body += " ".join("BT /F1 12 Tf 60 %d Td (Dual panels, bookmarks, terminal, VPS files and the APK tools explained step by step.) Tj ET" % (680 - 20 * l) for l in range(28))
    streams[5 + 2 * i] = body.encode()
out = bytearray(b"%PDF-1.4\n"); offsets = []
for n, body in enumerate(objs, 1):
    offsets.append(len(out))
    if body is None:
        st = streams[n]; out += b"%d 0 obj << /Length %d >> stream\n" % (n, len(st)) + st + b"\nendstream endobj\n"
    else:
        out += b"%d 0 obj " % n + body.encode() + b" endobj\n"
xref = len(out)
out += b"xref\n0 %d\n0000000000 65535 f \n" % (len(objs) + 1)
for o in offsets: out += b"%010d 00000 n \n" % o
out += b"trailer << /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(objs) + 1, xref)
open(sys.argv[1], "wb").write(out)
PY
adb push "$OUT/fixtures/Manual.pdf" /sdcard/Documents/Manual.pdf >/dev/null
adb push "$OUT/fixtures/Manual.pdf" /sdcard/Download/Invoice-November.pdf >/dev/null
adb push "$OUT/fixtures/Lo-fi Night.mp3" "/sdcard/Download/Lo-fi Night.mp3" >/dev/null
adb shell "cd /sdcard/Download && echo backup > photos-backup.zip && echo notes > readme.txt"
adb shell "cd /sdcard/Documents && for n in invoice-2026 report-q3; do echo data > \$n.txt; done"
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/DCIM/Camera >/dev/null 2>&1 || true

# First start out of the way (update check, tips).
adb shell am start -W -n "$MAIN" >/dev/null; sleep 6; stop_app

theme() { # theme <dark|amoled|light> <md3 on|off> <color>
    stop_app
    settings_with --es DEMO_THEME "$1" --es DEMO_MD3 "$2" --es DEMO_THEME_COLOR "$3"
    sleep 4; stop_app
}
panels() { # left folder, right folder
    open_dir "$1"; sleep 3
    # A short scroll (never a tap: it could open a file) makes the right panel the active one.
    adb shell input swipe 810 1500 810 1700 200; sleep 1
    open_dir "$2"; sleep 3
    adb shell input swipe 270 1500 270 1700 200; sleep 1
}

log "=== Themes on the main screen ==="
theme dark off color_primary
panels "Documents" "DCIM/Camera"; shot 01_home_dark 4
theme amoled off color_primary
panels "Documents" "DCIM/Camera"; shot 02_home_amoled 4
theme light off color_primary
panels "Documents" "DCIM/Camera"; shot 03_home_light 4

log "=== Material 3 accent colors (settings) ==="
for spec in "light:material_blue:04_md3_blue" "dark:material_red:05_md3_red" "light:material_teal:06_md3_teal" "dark:material_deep_purple:07_md3_purple"; do
    IFS=: read -r t c name <<< "$spec"
    theme "$t" on "$c"
    settings_appearance; shot "$name" 2
done
theme dark off color_primary

log "=== Zones of the app ==="
open_dir "DCIM/Camera"; sleep 3
demo more_menu; sleep 2
pos=$(find_text "Sort and view") && adb shell input tap $pos && sleep 2
pos=$(find_text "View…") && adb shell input tap $pos && sleep 2
pos=$(find_text "Gallery (large") && adb shell input tap $pos && sleep 1
pos=$(find_text "Only this folder") && adb shell input tap $pos && sleep 1
pos=$(find_text "OK") && adb shell input tap $pos
shot 10_gallery 6
add_bookmark() {
    open_dir "$1"; sleep 3
    demo more_menu; sleep 2
    pos=$(find_text "Bookmarks") && adb shell input tap $pos && sleep 2
    pos=$(find_text "Bookmark this folder") && adb shell input tap $pos && sleep 1
    adb shell input keyevent KEYCODE_BACK
    sleep 2
}
add_bookmark "DCIM/Camera"
add_bookmark "Documents/Projects"
add_bookmark "Download"
open_dir "Documents"; sleep 3
adb shell input swipe 540 2180 540 1500 300; shot 11_bookmarks 2
adb shell input keyevent KEYCODE_BACK; sleep 1
demo drawer; shot 12_drawer 2
demo close_drawer; sleep 1
open_dir "Download"; sleep 3
pos=$(find_text "OpenManager.apk") && adb shell input tap $pos
shot 13_apk_dialog 5
adb shell input keyevent KEYCODE_BACK; sleep 1
adb shell am start -W -n "$SMART" -a android.intent.action.VIEW -t text/plain -d file:///sdcard/Documents/backup.sh >/dev/null
shot 14_editor 5
adb shell input keyevent KEYCODE_BACK; sleep 1
adb shell am start -W -n "$SMART" -a android.intent.action.VIEW -t application/pdf -d file:///sdcard/Documents/Manual.pdf >/dev/null
shot 15_pdf 6
stop_app
demo terminal; sleep 6
adb shell input text "ls%s-la%s/sdcard/DCIM/Camera"; adb shell input keyevent KEYCODE_ENTER
shot 16_terminal 4
stop_app
adb shell run-as $PKG touch files/om_debug_demo_heat
adb shell am start -W -n "$MAIN" >/dev/null; sleep 3
demo running; sleep 6
pos=$(node_id btnDismissBanner) && adb shell input tap $pos
shot 17_running_apps 4
adb shell run-as $PKG rm -f files/om_debug_demo_heat
stop_app
settings_appearance; shot 18_settings 2
stop_app

log "=== Icon styles: every file type in each style, with the matching app icons ==="
# A folder with one file of each type; the bottom bar and side bar follow the app icon style.
adb shell "rm -rf /sdcard/Icons; mkdir -p /sdcard/Icons/Folder; cd /sdcard/Icons; for e in apk zip mp3 png mp4 pdf docx xlsx pptx txt sh kt xml dex so ttf epub db; do echo x > sample.\$e; done"
# file style:app style:shot (Classic, 3D, Paper, Desktop, Material, Material You).
for spec in "0:0:40_icons_classic" "1:1:41_icons_3d" "2:2:42_icons_paper" "3:3:43_icons_desktop" "4:4:44_icons_material" "5:4:45_icons_you"; do
    IFS=: read -r fs us name <<< "$spec"
    stop_app
    adb shell am start -W -n "$MAIN" >/dev/null 2>&1; sleep 3
    demo "icon_style_$fs"; sleep 1; demo "ui_style_$us"; sleep 2
    stop_app
    panels "Icons" "Documents"; shot "$name" 3
done
stop_app; adb shell am start -W -n "$MAIN" >/dev/null 2>&1; sleep 3
demo icon_style_1; sleep 1; demo ui_style_1; sleep 1
demo drawer; shot 46_drawer_3d 3
demo icon_style_0; sleep 1; demo ui_style_0; sleep 1
stop_app

log "=== Recent features ==="
# Vault (3.2.0, large thumbnails 3.4.8): three clips made from the demo photos, 4K, FHD and HD.
VPASS=webVault42
adb shell run-as $PKG touch files/om_debug_vault_screens
adb shell am start -W -n "$MAIN" >/dev/null 2>&1; sleep 3
adb logcat -c
adb shell am start -n "$MAIN" --es SHOW_DEMO_DIALOG vault_setup --es VAULT_PASSWORD $VPASS --es VAULT_CODE 4242 >/dev/null 2>&1
for _ in $(seq 1 60); do adb logcat -d -s OMVaultE2E | grep -q "setup code=" && break; sleep 1; done
log "vault: $(adb logcat -d -s OMVaultE2E | grep -m1 "setup" | sed 's/.*: //')"
i=0
for spec in "IMG_20261102_181544:3840:2160:Sunset hike" "IMG_20261112_131902:1920:1080:City lights" "IMG_20261120_172740:1280:720:Beach day" "IMG_20261104_074210:3840:2160:Mountain lake"; do
    IFS=: read -r img w h title <<< "$spec"
    ffmpeg -loglevel error -loop 1 -i "$OUT/fixtures/$img.jpg" -t 4 -r 24 -vf "scale=$w:$h:force_original_aspect_ratio=increase,crop=$w:$h" \
        -c:v libx264 -preset ultrafast -pix_fmt yuv420p "$OUT/fixtures/$title.mp4"
    adb push "$OUT/fixtures/$title.mp4" "/sdcard/Download/$title.mp4" >/dev/null
    # logcat -c does not always clear on the emulator: wait for one more import line.
    before=$(adb logcat -d -s OMVaultE2E | grep -c "import ")
    adb shell am start -n "$MAIN" --es SHOW_DEMO_DIALOG vault_import --es VAULT_PASSWORD $VPASS \
        --es DEMO_FILE "'/sdcard/Download/$title.mp4'" >/dev/null 2>&1
    for _ in $(seq 1 120); do [ "$(adb logcat -d -s OMVaultE2E | grep -c "import ")" -gt "$before" ] && break; sleep 1; done
    log "vault: $(adb logcat -d -s OMVaultE2E | grep "import " | tail -1 | sed 's/.*: //')"
done
stop_app
adb shell am start -W -n "$MAIN" >/dev/null 2>&1; sleep 4
if pos=$(node_id btnBottomAdd); then adb shell input swipe $pos $pos 3300; sleep 3; fi
adb shell input text "$VPASS"; sleep 1
pos=$(node_id button1) && adb shell input tap $pos
sleep 6
for view in "Thumbnails" "Large thumbnails"; do
    if pos=$(find_desc "$view"); then adb shell input tap $pos; sleep 3; else log "vault: no $view button"; fi
done
shot 30_vault_large 4
if pos=$(find_desc "List"); then adb shell input tap $pos; sleep 2; fi
stop_app
adb shell run-as $PKG rm -f files/om_debug_vault_screens

# Protected run: a program that disguises itself as a kernel thread is stopped, shown red.
adb shell am start -W -n "$MAIN" >/dev/null 2>&1; sleep 3
# The terminal raises the keyboard: switch the IME off so the dialog shows whole.
IMES=$(adb shell ime list -s | tr -d '\r')
for ime in $IMES; do adb shell ime disable "$ime" >/dev/null 2>&1; done
demo prun_kworker; sleep 12
shot 31_prun_red 2
for ime in $IMES; do adb shell ime enable "$ime" >/dev/null 2>&1; done
[ -n "$IMES" ] && adb shell ime set "$(echo "$IMES" | head -1)" >/dev/null 2>&1
stop_app

# Applications: the bloatware tab.
adb shell "su 0 am start -n $PKG/me.zhanghai.android.files.appmanager.InstalledAppsActivity --ez show_bloatware true" >/dev/null 2>&1
sleep 12
shot 32_apps_bloatware 2
stop_app

# SQLite viewer on a small contacts database.
python3 - "$OUT/fixtures/contacts.db" <<'PY'
import sqlite3, sys
db = sqlite3.connect(sys.argv[1])
db.execute("create table contacts (id integer primary key, name text, phone text, city text, starred integer)")
rows = [("Ana García", "+52 55 1234 5678", "CDMX", 1), ("Bruno Silva", "+55 11 98765 4321", "São Paulo", 0),
        ("Chen Wei", "+86 10 6552 9988", "Beijing", 1), ("Dmitri Ivanov", "+7 495 123 45 67", "Moscow", 0),
        ("Eka Putri", "+62 21 555 0199", "Jakarta", 1), ("Linh Nguyen", "+84 24 3826 1234", "Hanoi", 0),
        ("Lucas Martin", "+33 1 42 68 53 00", "Paris", 0), ("María López", "+34 91 123 45 67", "Madrid", 1),
        ("Sofía Torres", "+57 1 345 6789", "Bogotá", 0), ("Tom Baker", "+1 415 555 0142", "San Francisco", 1)]
db.executemany("insert into contacts (name, phone, city, starred) values (?,?,?,?)", rows)
db.execute("create table notes (id integer primary key, title text, body text)")
db.commit()
PY
adb push "$OUT/fixtures/contacts.db" /sdcard/Documents/contacts.db >/dev/null
adb shell "su 0 am start -n $PKG/me.zhanghai.android.files.viewer.sqlite.SqliteViewerActivity --es $PKG.extra.PATH_URI file:///storage/emulated/0/Documents/contacts.db" >/dev/null 2>&1
sleep 5
if pos=$(find_text "contacts"); then adb shell input tap $pos; sleep 3; fi
shot 33_sqlite 2
stop_app

log "=== Plugins and themes ==="
# With the panels behind, and time to download the catalog and its icons.
panels "Documents" "DCIM/Camera"; demo store; sleep 12
pos=$(find_desc "Store") || pos=$(find_text "Store"); [ -n "$pos" ] && adb shell input tap $pos
shot 50_store 12
pos=$(find_text "Repos") && adb shell input tap $pos
shot 51_store_repos 3
stop_app

log "=== Languages ==="
for spec in "zh-CN:20_lang_zh" "ru:21_lang_ru" "pt-BR:22_lang_pt" "es:23_lang_es" "en:24_lang_en" "in:25_lang_in" "vi:26_lang_vi"; do
    loc=${spec%%:*}; name=${spec#*:}
    stop_app
    settings_with --es DEMO_LOCALE "$loc"; sleep 5; stop_app
    panels "Documents" "DCIM/Camera"
    demo drawer; shot "$name" 3
done
stop_app
settings_with --es DEMO_LOCALE reset; sleep 4; stop_app
ls -la "$OUT"/*.png | tee -a "$OUT/log.txt"
