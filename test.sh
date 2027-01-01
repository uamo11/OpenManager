#!/usr/bin/env bash
# 3.8.45: progress when adding to a ZIP, size of selected folders, #69 installers, #70 files without a type, #71 comics.
set -u; . ./lib.sh
adb() { timeout 120 "$(which adb)" "$@"; }
API=$(adb shell getprop ro.build.version.sdk | tr -d '\r'); S=/storage/emulated/0
adb root; adb wait-for-device; sleep 3
for i in 1 2 3; do timeout 240 $(which adb) install -r -t apks/app-debug.apk && break; adb wait-for-device; sleep 5; done; adb shell pm path $PKG | grep -q package || fail install
adb shell settings put global hide_error_dialogs 1; grants; adb shell appops set $PKG REQUEST_INSTALL_PACKAGES allow
adb push apks/comic.epub $S/Download/comic.epub >/dev/null; adb push apks/app-debug.apk $S/Download/om_other.apk >/dev/null
adb shell "mkdir -p $S/zt/src $S/sz/d1/in $S/sz/d2 $S/ap; cp $S/Download/om_other.apk $S/ap/app.apk"
mkdir -p src; for i in 1 2 3 4; do head -c 100000000 /dev/urandom > src/f$i.bin; done; head -c 3145728 /dev/urandom > a; head -c 5242880 /dev/urandom > b
adb push a $S/sz/d1/in/a >/dev/null; adb push b $S/sz/d2/b >/dev/null; for i in 1 2 3 4; do adb push src/f$i.bin $S/zt/src/f$i.bin >/dev/null; done; adb shell ls -l $S/zt/src
python3 -c "
import os, zipfile
z = zipfile.ZipFile('big.zip', 'w', zipfile.ZIP_DEFLATED); [z.writestr('old%d.bin' % i, os.urandom(20000000)) for i in (1, 2)]; z.close()"
adb push big.zip $S/zt/big.zip >/dev/null
adb shell am start -W -n $MAIN >/dev/null 2>&1; sleep 8; quiet; adb logcat -c
open() { adb shell am force-stop $PKG; sleep 1; view "file://$1"; sleep 4; quiet; }
mark() { local p; p=$(at text "$1"); [ -n "$p" ] || return 1; adb shell input swipe 120 ${p#* } 420 ${p#* } 250; sleep 2; } # a swipe selects
jobs() { adb logcat -d -s OMFileJob OMArchiveAdd OMArchiveEdit | grep -v '^---'; }

echo "== size of the selected folders"
open $S/sz; mark d1 || fail "no d1"; tap resource-id btnSelectAll; sleep 2; shot s1-selected; t=$(texts); echo "      $(echo "$t" | tr '|' '\n' | grep -i selected)"
case "$t" in *"2 / 2"*8*MB*"2 folders"*) pass "the bar says what the folders have" ;; *) fail "the bar: $t" ;; esac
hold text d1; shot s2-menu; echo "      $(texts | tr '|' '\n' | grep -i folders)"

if [ "${ALL:-}" = 1 ]; then
echo "== #69: long press on Install"
open $S/ap; tap text app.apk; sleep 3; shot i1-apk; hold text Install || fail "no Install"; shot i2-installers; t=$(texts); echo "      $t"
case "$t" in *"System installer"*) pass "the installers are offered" ;; *) fail "no installers" ;; esac
tap text "System installer"; sleep 5; shot i3-system; top=$(adb shell dumpsys window | grep -m1 mCurrentFocus); echo "      $top"
case "$top" in *packageinstaller*) pass "the system installer opens" ;; *) fail "it did not open" ;; esac
adb shell input keyevent 4; sleep 1

echo "== #70: a file without its type"
[ "$API" -ge 30 ] && adb shell content call --uri content://media --method scan_volume --arg external_primary >/dev/null || adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file://$S/Download/om_other.apk >/dev/null
sleep 5; id=$(adb shell content query --uri content://media/external/file --projection _id:_data | tr -d '\r' | grep om_other.apk | sed 's/.*_id=\([0-9]*\).*/\1/' | head -1)
[ "$API" -ge 29 ] && u=content://media/external/downloads/$id || u=content://media/external/file/$id; echo "      $u"
for start in cold warm; do
    [ $start = cold ] && adb shell am force-stop $PKG || open $S/sz
    adb shell am start -W -n $MAIN -a android.intent.action.VIEW -d $u -t "'*/*'" --grant-read-uri-permission | tail -3; sleep 6; quiet; shot f-$start; t=$(texts)
    case "$t" in *"Error opening"*|*content://*) fail "$start: $t" ;; *om_other.apk*) pass "$start: it shows the file in its folder" ;; *) fail "$start: $t" ;; esac
done

echo "== #71: a comic"
adb logcat -c; adb shell am start -W -n $PKG/me.zhanghai.android.files.viewer.docx.DocxViewerActivity -a android.intent.action.VIEW -d file://$S/Download/comic.epub >/dev/null; sleep 15; shot c1; echo "      $(texts | cut -c1-200)"
adb logcat -d -s OMEbook | grep -v '^---'
for i in 2 3 4; do for _ in 1 2 3; do adb shell input swipe 540 1900 540 300 120; done; sleep 4; shot c$i; done
python3 - <<'P' && pass "pages with their pictures" || fail "blank pages"
from PIL import Image
bad = 0
for i in (1, 2, 3, 4):
    im = Image.open('out/c%d.png' % i).convert('RGB'); w, h = im.size; n = len(set(im.crop((w // 4, h // 3, w * 3 // 4, h * 2 // 3)).resize((40, 40)).getdata())); print('      c%d: %d colours' % (i, n)); bad += n < 30
raise SystemExit(bad > 0)
P

fi
echo "== adding to a ZIP"
both() { open $S/zt/src; tap text zt || fail "no zt"; tap text big.zip || fail "no big.zip"; sleep 2; mark f1.bin || fail "no f1"; tap resource-id btnSelectAll; }
state() { adb shell "ls -la $S/zt; md5sum $S/zt/big.zip; ls /data/data/$PKG/cache | grep -E 'om-tmp|^tmp'"; }
adb logcat -c; both; shot z0-selected; before=$(state)
tap resource-id btnCopyOpposite & sleep 5; shot z1; sleep 1; shot z2; wait
adb shell input keyevent 61; adb shell input keyevent 61; sleep .5; shot z3-focus; adb shell input keyevent 66; sleep 4; shot z4-cancelled
jobs; after=$(state)
case "$(jobs)" in *"Dialog shown"*Adding*) pass "the dialog comes out" ;; *) fail "no dialog" ;; esac
[ "$before" = "$after" ] && pass "cancelling leaves the ZIP as it was and nothing behind" || fail "after cancelling: $(diff <(echo "$before") <(echo "$after"))"
adb logcat -c; both; tap resource-id btnCopyOpposite & for i in 1 2 3 4 5 6 7 8 9; do sleep 2; shot z5-$i; done; wait
for _ in $(seq 1 60); do jobs | grep -qE 'Added|Failed' && break; sleep 2; done; sleep 1; shot z6-added; jobs; echo "      $(texts | cut -c1-300)"
adb pull $S/zt/big.zip new.zip >/dev/null
python3 - <<'P' && pass "the ZIP has the old and the new files, whole" || fail "the ZIP"
import zipfile
z = zipfile.ZipFile('new.zip'); o = zipfile.ZipFile('big.zip'); print('     ', z.namelist())
assert z.testzip() is None and all(z.read(n) == o.read(n) for n in o.namelist()) and all(z.read('f%d.bin' % i) == open('src/f%d.bin' % i, 'rb').read() for i in (1, 2, 3, 4)) and len(z.namelist()) == 6
P
echo "      left: $(state)"
adb logcat -c; both; tap resource-id btnCopyOpposite; sleep 3; adb shell input keyevent 61; adb shell input keyevent 66; sleep 1; shot z7-hidden; adb shell input keyevent 3; sleep 1
adb shell dumpsys notification --noredact | grep -A25 "pkg=$PKG" | grep -m3 -E 'android.title|android.text|android.progress='; adb shell input keyevent 3
for _ in $(seq 1 60); do jobs | grep -qE 'Added|Failed' && break; sleep 2; done; jobs
case "$(jobs)" in *"Added "*) pass "hidden and out of the app, it goes on to the end" ;; *) fail "it did not end" ;; esac

if [ "${ALL:-}" = 1 ]; then
echo "== icons: the side bar, and back to Classic"
settings() { adb shell am force-stop $PKG; sleep 1; adb shell am start -W -n $PKG/me.zhanghai.android.files.settings.SettingsActivity --es DEMO_SEARCH "'App icons'" >/dev/null; sleep 3; quiet; }
drawer() { adb shell am force-stop $PKG; adb shell am start -W -n $MAIN >/dev/null; sleep 4; quiet; adb shell input tap 75 $([ "$API" -ge 29 ] && echo 190 || echo 127); sleep 3; shot $1; }
settings; tap text "App icons (side bar and buttons)"; tap text "Linear Full ICON pack" || fail "no pack"; sleep 2; drawer k1-drawer
settings; tap text "App icons (side bar and buttons)"; tap text "Classic (default)" || fail "no Classic"; sleep 2; drawer k2-classic
adb shell "cat /data/data/$PKG/shared_prefs/*.xml" | grep -q 'key_ui_icon_style">1' && pass "back to Classic" || echo "      saved: $(adb shell "cat /data/data/$PKG/shared_prefs/*.xml" | grep -o 'key_ui_icon_style">[0-9]')"
fi
end
