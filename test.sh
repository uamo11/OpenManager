#!/bin/bash
# RAR with a password, and a script as root with the bash of the extension, in the app
set -u; . ./lib.sh; D=/sdcard/om_rar
echo "Android $(adb shell getprop ro.build.version.release | tr -d '\r'), $PART"
adb root >/dev/null; adb wait-for-device; sleep 3; adb shell setenforce 0
APK=apks/app-debug.apk; [ "$PART" = rootold ] && APK=old/old.apk
adb install -r -t -g $APK >/dev/null || { fail install; end; }
adb shell settings put global hide_error_dialogs 1; grants; adb shell appops set $PKG REQUEST_INSTALL_PACKAGES allow
adb shell "rm -rf $D; mkdir -p $D"
adb shell am start -W -n $MAIN >/dev/null 2>&1; sleep 8; quiet
open() { adb shell am force-stop $PKG; sleep 1; view "file:///storage/emulated/0/om_rar$1"; sleep 5; quiet; }
has() { local t; for _ in 1 2 3 4 5; do t=$(texts); case "$t" in *"$2"*) pass "$1"; return 0 ;; esac; quiet; sleep 2; done; shot "no-$3"; fail "$1: «$2» is not in: $(echo "$t" | cut -c1-500)"; return 1; }
retry() { for _ in 1 2 3 4 5 6; do tap text "$1" && return; quiet; sleep 2; done; echo "      «$1» is not there: $(texts | cut -c1-400)"; return 1; }
type_password() { local p; p=$(at resource-id passwordEdit); [ -n "$p" ] || { fail "no password field: $(texts | cut -c1-300)"; return 1; }; adb shell input tap $p; adb shell input keyevent 123; for _ in 1 2 3 4 5 6; do adb shell input keyevent 67; done; adb shell input text "$1"; sleep 1; button OK || tap text OK; sleep 3; }
GOOD=$(md5sum in/docs/grande.bin 2>/dev/null | cut -d' ' -f1)
names() { # names <file>: its names are encrypted
    open ""; retry $1; sleep 3; shot $1-1-asks; has "$1: it asks on its own" "password-protected" $1-asks || return
    type_password mal; has "$1: a wrong one is said to be wrong" "Incorrect password" $1-wrong; shot $1-2-wrong
    type_password clave; has "$1: its files are listed" "龙.txt" $1-list; shot $1-3-list
    retry docs; retry nota.txt; sleep 5; has "$1: a file of it opens" "texto secreto 42" $1-open; shot $1-4-open; }
data() { # data <file>: only the data is encrypted
    open ""; retry $1; sleep 3; has "$1: its names are seen without the password" "龙.txt" $1-names; retry docs; retry nota.txt; sleep 4
    has "$1: opening a file asks" "password-protected" $1-asks || return
    type_password mal; has "$1: a wrong one is said to be wrong" "Incorrect password" $1-wrong; type_password clave; sleep 3; has "$1: and then it opens" "texto secreto 42" $1-open; shot $1-open; }
extract() { # extract <file>
    adb shell "find $D -name grande.bin -delete" ; open ""; hold text $1; retry Tools; sleep 1; retry "Extract archive"; sleep 3; shot $1-5-extract
    local p; p=$(at resource-id action_paste); [ -n "$p" ] && adb shell input tap $p; sleep 4; has "$1, extract: it asks" "password-protected" $1-x || return
    type_password mal; has "$1, extract: a wrong one is said to be wrong" "Incorrect password" $1-xwrong; type_password clave; sleep 8; shot $1-6-extracted
    local f; f=$(adb shell find $D -name grande.bin | tr -d '\r' | head -1); [ -n "$f" ] && [ "$(adb shell md5sum "'$f'" | cut -d' ' -f1)" = "$GOOD" ] && pass "$1: extracted whole, $(adb shell "find $D -name 'nota.txt' -o -name '龙.txt'" | wc -l) small ones" || fail "$1 is not extracted ($f): $(texts | cut -c1-300)"
    echo "      $(adb logcat -d -s OMExtract | tail -3 | cut -c30-260 | tr '\n' '~')"; }
su_() {
cat > root.sh <<'R'
[ -f /system/xbin/su ] && cmp -s /system/xbin/su /data/local/tmp/omsu && exit 0
mount -t tmpfs -o mode=755 tmpfs /system/xbin && cp /data/local/tmp/omsu /system/xbin/su && chmod 755 /system/xbin/su
R
adb push su /data/local/tmp/omsu >/dev/null; adb push root.sh /data/local/tmp/root.sh >/dev/null; adb shell sh /data/local/tmp/root.sh
adb shell 'for p in 1 $(pidof zygote64) $(pidof zygote); do nsenter -t $p -m -- /system/bin/sh /data/local/tmp/root.sh; done'
adb shell '/system/xbin/su --daemon >/data/local/tmp/su.log 2>&1 </dev/null &'; sleep 2
adb shell 'su -c id' | grep -q uid=0 && echo "      su works" || fail "the test su does not work"; }
case $PART in
names) adb push files/. $D/ >/dev/null; names h5.rar; names h4.rar; extract h5.rar; extract h4.rar ;;
data) adb push files/. $D/ >/dev/null; data v5.rar; data v4.rar; extract v5.rar; extract v4.rar; names s5.part1.rar; extract s5.part1.rar ;;
hidden)
    mkdir -p z; echo KEY=1 > z/.env; echo b > z/b.txt; (cd z; zip -q ../a.zip .env b.txt); echo k > keep.txt; adb push a.zip $D/ >/dev/null; adb push keep.txt $D/ >/dev/null
    SIZE=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); W=${SIZE%x*}; H=${SIZE#*x}
    for how in Extract Move; do
        adb shell "rm -f $D/.env /sdcard/.env"; adb shell am force-stop $PKG; adb shell "sed -i '/key_file_list_show_hidden_files/d' /data/data/$PKG/shared_prefs/${PKG}_preferences.xml"
        adb push a.zip $D/ >/dev/null; open ""; retry a.zip; sleep 3; has "$how: inside the archive it is seen" ".env" $how-in; hold text .env; shot $how-menu; echo "      $(texts | cut -c1-300)"; p=$(at text "$how &gt;&gt;"); adb shell input tap $p; sleep 2; shot $how-told; adb shell input tap $((W/3)) $((H*94/100)); sleep 2; shot $how-shown
        adb shell ls -a /sdcard | grep -q '^.env' && pass "$how: the file is there" || fail "$how: no file"
        adb shell am force-stop $PKG; adb shell grep show_hidden /data/data/$PKG/shared_prefs/${PKG}_preferences.xml | grep -q 'value="true"' && pass "$how: the tap on the notice shows hidden files" || fail "$how: hidden files are still not shown"
        view file:///storage/emulated/0; sleep 5; has "$how: and it is in the list" "|.env|" $how-list; shot $how-list; done ;;
font)
    # The phone of the report: a proportional font in place of the monospaced one of the system.
    term() { adb shell am force-stop $PKG; adb shell am start -W -n $MAIN --es SHOW_DEMO_DIALOG terminal >/dev/null 2>&1; sleep 9; quiet; adb shell input text 'echo%sinstall%slili%sWWW%sill'; adb shell input keyevent 66; sleep 3; shot $1; }
    pref() { adb shell cat /data/data/$PKG/shared_prefs/${PKG}_preferences.xml | grep terminal_font\" | tr -d '\r'; }
    menu() { tap content-desc "More options" || { sleep 3; tap content-desc "More options"; }; sleep 1; shot $1-menu; echo "      menu: $(texts | cut -c1-400)"; retry "$MENU"; sleep 3; shot $1-settings; }
    MENU=${MENU:-Preferences}
    adb shell cp /system/fonts/CutiveMono.ttf /sdcard/cutive.ttf; adb shell cp /system/fonts/DancingScript-Regular.ttf /sdcard/dancing.ttf || adb shell cp /system/fonts/DancingScript.ttf /sdcard/dancing.ttf; adb shell 'echo no > /sdcard/falsa.ttf'
    term 1-normal
    adb shell cp /system/fonts/Roboto-Regular.ttf /data/local/tmp/r.ttf; adb shell chmod 644 /data/local/tmp/r.ttf; adb shell chcon u:object_r:system_file:s0 /data/local/tmp/r.ttf
    adb shell nsenter -t 1 -m -- mount -o bind /data/local/tmp/r.ttf /system/fonts/DroidSansMono.ttf || adb shell mount -o bind /data/local/tmp/r.ttf /system/fonts/DroidSansMono.ttf
    adb shell ls -l /system/fonts/DroidSansMono.ttf; adb shell stop; sleep 3; adb shell start; sleep 15; for _ in $(seq 40); do [ "$(adb shell getprop init.svc.bootanim | tr -d '\r')" = stopped ] && break; sleep 2; done; sleep 15; adb shell input keyevent 82; adb shell setenforce 0; grants
    term 2-new-odd
    for f in cutive dancing falsa; do menu 3-$f; retry Font; sleep 2; shot 3-$f-choices; echo "      choices: $(texts | cut -c1-300)"; tap text "Font file (.ttf, .otf)…" || retry "Font file"; sleep 5; quiet; retry $f.ttf; sleep 2; shot 4-$f-picked; sleep 3; adb shell input keyevent 4; sleep 2; shot 5-$f; echo "      $(pref)"; adb shell ls -l /data/data/$PKG/files/terminal_font.ttf; done
    pref | grep -q custom && pass "font: the file chosen is used" || fail "font: $(pref)"
    term 6-after-restart
    menu 7; retry Font; sleep 2; retry Default; sleep 2; adb shell input keyevent 4; sleep 2; shot 7-default; pref | grep -q default && pass "font: back to the default" || fail "font: $(pref)"
    adb install -r -d -t -g old/old.apk >/dev/null || { adb uninstall $PKG; adb install -t -g old/old.apk; grants; adb shell am start -W -n $MAIN >/dev/null; sleep 8; quiet; }
    term 8-old-odd ;;
store)
    adb shell am start -W -n $MAIN --es SHOW_DEMO_DIALOG store >/dev/null 2>&1; sleep 9; quiet
    look() { shot $1; T=$(texts); echo "      $1: $(echo "$T" | cut -c1-900)"; case "$T" in *SHA-256*) fail "$1: SHA-256 is still there" ;; *) pass "$1: no SHA-256" ;; esac; echo "$T" | grep -qE 'v[0-9]+\.[0-9]' && pass "$1: the version is shown" || fail "$1: no version"; }
    look installed; for n in 1 2 3; do adb shell input swipe 540 1900 540 500 400; sleep 2; look installed-$n; done
    retry Store; sleep 12; look store; for n in 1 2 3; do adb shell input swipe 540 1900 540 500 400; sleep 2; look store-$n; done ;;
root*)
    su_; demo_bg() { timeout 30 adb shell am broadcast -a me.zhanghai.android.files.action.DEMO -p $PKG --es action $1 >/dev/null 2>&1; }
    adb shell mkdir -p /sdcard/om_termex; adb push bootstrap.zip /sdcard/om_termex/bootstrap.zip >/dev/null; adb logcat -c
    adb shell am start -W -n $MAIN >/dev/null 2>&1; sleep 4; demo_bg termex_build
    for _ in $(seq 60); do adb logcat -d -s OMTermexE2E | grep -q build= && break; sleep 3; done; adb logcat -d -s OMTermexE2E | tail -1 | cut -c1-200
    A=$(adb shell find /sdcard/om_termex /data/data/$PKG/cache /data/data/$PKG/files -name '*.apk' | tr -d '\r' | head -1); echo "      $A"; adb shell "cp '$A' /data/local/tmp/t.apk; pm install -r -t /data/local/tmp/t.apk; rm /data/local/tmp/t.apk"
    [ -n "$(adb shell pm path com.y.om.termex)" ] || fail "no extension"
    adb shell am force-stop $PKG; X=/data/data/$PKG/shared_prefs/script_exec_prefs.xml
    printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map><string name="exec_env">termex</string><boolean name="exec_root" value="true" /></map>\n' > p.xml; adb push p.xml $X >/dev/null; adb shell "chown \$(stat -c %u:%g /data/data/$PKG) $X; chmod 660 $X"
    printf 'a=(1 2 3)\n{ echo "uid=$(id -u) bash=${BASH_VERSION:-none} n=${#a[@]} lib=[$LD_LIBRARY_PATH] env=[$BASH_ENV] args=$0"; /system/bin/ls / | head -1; } > /sdcard/om_rar/result.txt 2>&1\necho "the end of it"; exit 3\n' > start.sh; adb push start.sh $D/ >/dev/null
    open ""; retry start.sh; sleep 3; shot 1-dialog; button Execute || retry Execute; sleep 3; shot 2-after; echo "      $(texts | cut -c1-400)"
    for b in "Run anyway" "Execute anyway" Execute Continue; do button "$b" && { echo "      pressed $b"; break; }; done; sleep 8; shot 3-terminal
    T=$(texts); echo "      $(echo "$T" | cut -c1-600)"; adb shell cat $D/result.txt | tee out/result.txt
    if [ "$PART" = rootold ]; then grep -q . out/result.txt && fail "3.8.45 does not fail here" || pass "3.8.45 fails, as the person said"
    else grep -q 'uid=0 bash=5.* n=3 lib=\[\]' out/result.txt && pass "the script runs as root in the bash of the extension" || fail "it did not run"; fi ;;
esac
end
