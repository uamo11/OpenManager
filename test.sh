#!/bin/bash
# RAR with a password, and a script as root with the bash of the extension, in the app
set -u; . ./lib.sh; D=/sdcard/om_rar
echo "Android $(adb shell getprop ro.build.version.release | tr -d '\r'), $PART"
adb root >/dev/null; adb wait-for-device; sleep 3; adb shell setenforce 0
APK=apks/app-debug.apk; case "$PART" in *old) APK=old/old.apk ;; esac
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
nested*)
    # TG 1664: a file of a ZIP that is inside another ZIP
    mkdir -p n/1 n/o; cd n; echo uno > 1/b.txt; echo dos > 1/c.txt; echo tres > 1/d.txt; zip -qr 1.zip 1; echo fuera > o/otro.txt; zip -qr 2.zip 1.zip o; cp 2.zip ../2.zip; cd ..
    inside() { adb pull $D/2.zip got.zip >/dev/null 2>&1; python3 -I -c '
import zipfile,io
z=zipfile.ZipFile("got.zip"); assert z.testzip() is None; i=zipfile.ZipFile(io.BytesIO(z.read("1.zip"))); assert i.testzip() is None
print("outer",sorted(z.namelist()),z.read("o/otro.txt"),"inner",sorted((n,i.read(n)) for n in i.namelist()))'; }
    adb shell 'rmdir /sdcard/* 2>/dev/null; mkdir -p /sdcard/om_rar; echo nuevo > /sdcard/suma.txt'
    adb push 2.zip $D/ >/dev/null; echo "      before: $(inside)"
    open ""; retry 2.zip; sleep 2; retry 1.zip; sleep 2; retry 1; sleep 2; shot 1-inside; hold text c.txt; shot 2-menu
    retry Delete; sleep 2; shot 3-asks; button OK || button Delete || tap text OK; sleep 5; shot 4-deleted; G=$(inside); echo "      $G"
    case "$G" in *c.txt*|"") fail "c.txt is still inside" ;; *b.txt*) pass "deleted inside the inner ZIP, the rest as it was" ;; *) fail "something else is gone" ;; esac
    case "$(texts)" in *"|c.txt|"*) fail "the list still shows it" ;; *"|b.txt|"*) pass "and the list shows it" ;; *) fail "the list: $(texts | cut -c1-300)" ;; esac
    hold text b.txt; retry Rename; sleep 2; adb shell input keyevent 123; for _ in 1 2 3 4 5 6; do adb shell input keyevent 67; done; adb shell input text nuevo.txt; sleep 1; shot 5-rename; button OK || tap text OK; sleep 5; shot 6-renamed; G=$(inside); echo "      $G"
    case "$G" in *nuevo.txt*) pass "renamed inside the inner ZIP" ;; *) fail "not renamed" ;; esac
    # Added from the other panel, which shows the internal storage.
    hold text suma.txt || echo "      no suma.txt: $(texts | cut -c1-500)"; shot 7-add-menu; echo "      $(texts | cut -c1-200)"; p=$(at text "&lt;&lt; Copy"); [ -n "$p" ] && adb shell input tap $p; sleep 6; shot 8-added; G=$(inside); echo "      $G"
    case "$G" in *outer*otro.txt*inner*d.txt*nuevo.txt*suma.txt*) pass "added inside the inner ZIP, the rest as it was" ;; *) fail "not added" ;; esac
    adb shell ls -a $D /data/data/$PKG/cache | grep -E "om-tmp|archive_edit" && fail "temporary files left" || pass "no temporary files left" ;;
photos*)
    N=1300; F=/sdcard/om_photos; adb push p.jpg /data/local/tmp/p.jpg >/dev/null; adb shell "mkdir -p $F; cd $F; i=1001; while [ \$i -le 2300 ]; do cp /data/local/tmp/p.jpg f\$i.jpg; i=\$((i+1)); done; ls | wc -l"
    adb shell am force-stop $PKG; sleep 1; view file:///storage/emulated/0/om_photos; sleep 9; quiet; shot 1-list
    retry f1003.jpg; sleep 4; shot 2-open; T=$(texts); echo "      $T"; case "$T" in *1300*|*1,300*) pass "the viewer has all the pictures" ;; *) fail "the viewer: $T" ;; esac
    SIZE=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); W=${SIZE%x*}; H=${SIZE#*x}
    for _ in 1 2 3; do adb shell input swipe $((W*9/10)) $((H/2)) $((W/10)) $((H/2)) 250; sleep 2; done; T=$(texts); echo "      after swiping: $T"; NOW=$(echo "$T" | grep -o 'f1[0-9]*.jpg' | head -1); case "$NOW" in f1004.jpg|f1005.jpg|f1006.jpg) pass "swiping goes on" ;; *) fail "swiping" ;; esac
    # The system closes the app and the person comes back: the same picture.
    adb shell input keyevent 3; sleep 3; adb shell am kill $PKG; sleep 2; adb shell pidof $PKG && echo "      it was not closed"; adb shell input keyevent 187; sleep 3; adb shell input tap $((W/2)) $((H/2)); sleep 7; quiet; shot 3-back; T=$(texts); echo "      back: $T"; case "$T" in *$NOW*) pass "after the system closed it: the same picture" ;; *) fail "after the system closed it" ;; esac
    # All of them selected: too long for an intent
    adb shell am force-stop $PKG; sleep 1; view file:///storage/emulated/0/om_photos; sleep 9; quiet; retry f1003.jpg; sleep 3; tap content-desc "More options"; sleep 1; shot 4-menu; echo "      $(texts)"; retry "Select all"; sleep 2; shot 5-all; echo "      $(texts)"
    adb shell input keyevent 3; sleep 3; adb shell input keyevent 187; sleep 3; adb shell input tap $((W/2)) $((H/2)); sleep 4; T=$(texts); echo "      again: $(echo "$T" | cut -c1-200)"; case "$T" in *selected*) pass "the selection is there after leaving the app" ;; *) fail "the selection after leaving the app" ;; esac
    adb shell input keyevent 4; sleep 4; shot 6-list; T=$(texts); echo "      $(echo "$T" | cut -c1-300)"; case "$T" in *1300*|*1,300*) pass "the selection comes back to the list" ;; *) fail "the selection" ;; esac ;;
outside*)
    # TG 1677: a touch beside the rename window closed it, and what was typed was lost.
    SIZE=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); W=${SIZE%x*}; H=${SIZE#*x}; adb shell "echo a > $D/viejo.txt"
    beside() { # beside <name> <text in the window>
        sleep 2; adb shell input text abc; sleep 1; shot $1-1; adb shell input tap $((W/2)) $((H*7/100)); sleep 2; adb shell input tap 8 $((H*30/100)); sleep 2; shot $1-2
        case "$(texts)" in *"$2"*abc*|*abc*"$2"*) pass "$1: it stays, with what was typed" ;; *) fail "$1: it closed: $(texts | cut -c1-200)" ;; esac
        button Cancel; sleep 2; [ -z "$(at resource-id nameEdit)" ] && pass "$1: Cancel closes it" || fail "$1: Cancel does not close it"; }
    open ""; hold text viejo.txt; retry Rename; beside rename Rename
    hold text viejo.txt; retry Rename; sleep 2; adb shell input keyevent 4; sleep 1; [ -z "$(at resource-id nameEdit)" ] || adb shell input keyevent 4; sleep 2; [ -z "$(at resource-id nameEdit)" ] && pass "Back closes it" || fail "Back does not close it" ;;
place*)
    # Where the rename window is from the moment it can be seen: a recording, one picture per frame.
    SIZE=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); W=${SIZE%x*}; H=${SIZE#*x}; adb shell "echo a > $D/viejo.txt"; adb shell settings put global window_animation_scale 1; adb shell settings put global transition_animation_scale 1; adb shell settings put global animator_duration_scale 1
    echo "      on-screen keyboard with a hardware one: $(adb shell settings get secure show_ime_with_hard_keyboard)"
    adb shell dumpsys window | grep -oE "(nokeys|qwerty)[^ ]*" | sort | uniq -c | head -3; adb shell dumpsys activity activities | grep -m1 -oE "mGlobalConfig=.*" | cut -c1-200
    open ""; rec() { adb shell "screenrecord --time-limit 9 --size 540x1200 /data/local/tmp/$1.mp4" & sleep 2; }
    hold text viejo.txt; p=$(at text Rename); rec 1-rename; adb shell input tap $p; wait; adb pull /data/local/tmp/1-rename.mp4 out/ >/dev/null; shot 1-rename-end; has "the rename window is there" Rename 1
    button Cancel; sleep 2; hold text viejo.txt; retry Rename; sleep 3; rec 2-back; adb shell input keyevent 4; wait; adb pull /data/local/tmp/2-back.mp4 out/ >/dev/null; shot 2-back-end; button Cancel; sleep 2
    # Without a keyboard on screen the window has to appear all the same.
    IME=$(adb shell settings get secure default_input_method | tr -d '\r'); adb shell ime disable $IME; sleep 2; hold text viejo.txt; retry Rename; sleep 3; shot 3-no-keyboard; has "without a keyboard it appears too" viejo.txt 3; [ -n "$(at resource-id nameEdit)" ] && pass "and its field" || fail "no field"; adb shell ime enable $IME; adb shell ime set $IME ;;
dialogs*)
    case $PART in *archive) export ONLY=archive ;; *others) export ONLY=others ;; esac; bash create-dialogs-e2e.sh $APK 2>&1 | tee out/dialogs.txt | tail -60 | sed 's/^/      /'; [ ${PIPESTATUS[0]} = 0 ] && pass "the script of the create dialogs" || fail "the script of the create dialogs"; for f in create-dialogs* /tmp/create-dialogs*; do [ -d "$f" ] && cp -r "$f" out/; done ;;
killed*)
    # The root process is killed in the middle of a copy: the copy has to end, with an error.
    su_; S=/data/local/tmp/omk; adb shell "mkdir -p $S; dd if=/dev/zero of=$S/grande.bin bs=1048576 count=1500 2>/dev/null; chown -R root:root $S; chmod 700 $S; chmod 600 $S/grande.bin; rm -f /sdcard/grande.bin"
    adb shell am force-stop $PKG; sleep 1; view "file://$S"; sleep 9; quiet; case "$(texts)" in *grande.bin*) ;; *) adb shell am force-stop $PKG; sleep 8; view "file://$S"; sleep 9; quiet ;; esac; has "the folder is listed with root" grande.bin 0-dir
    hold text grande.bin; p=$(at text "Copy &gt;&gt;"); adb shell input tap $p; sleep 1; shot 1-asks
    adb shell 'for i in $(seq 1 400); do [ -s /sdcard/grande.bin ] || ls -a /sdcard | grep -q "grande.*tmp" && break; sleep 0.05; done; ls -la /sdcard | grep grande; ps -A -o PID,NAME | grep com.y.om:root; kill -9 $(ps -A -o PID,NAME | grep com.y.om:root | awk "{print \$1}"); echo killed' & K=$!
    p=$(at text OK); [ -n "$p" ] && adb shell input tap $p; wait $K; sleep 12; shot 2-after; T=$(texts); echo "      $(echo "$T" | cut -c1-500)"
    L=$(adb shell stat -c %s /sdcard/grande.bin 2>/dev/null | tr -d '\r'); echo "      copied: ${L:-nothing} of 1572864000"
    [ "$L" = 1572864000 ] && fail "the copy ended before the kill: nothing was tested"
    case "$T" in *closed*|*rror*|*Retry*|*RETRY*) pass "the copy ends with an error" ;; *) adb shell dumpsys power | grep -i "FileJob" | head -3; fail "the copy does not end" ;; esac
    button Cancel || tap text Skip; sleep 3; W=$(adb shell dumpsys power | sed -n '/^Wake Locks: size/,/^$/p'); echo "$W" | sed 's/^/      /' | head -8; case "$W" in *FileJobService*) fail "the phone is still kept awake" ;; *"Wake Locks"*) pass "the phone is not kept awake" ;; *) fail "no wake locks to read" ;; esac
    view "file://$S"; sleep 12; quiet; has "root works again afterwards" grande.bin 3-again ;;
change*)
    # A folder that changes all the time, as when something downloads into it: how much CPU the list takes.
    for d in 20 1500 5000; do adb shell "mkdir -p /sdcard/om_c$d; cd /sdcard/om_c$d; i=0; while [ \$i -lt $d ]; do echo x > f_\$i.txt; i=\$((i+1)); done"; done
    ticks() { adb shell "sed 's/.*) //' /proc/\$(pidof $PKG)/stat" | tr -d '\r' | awk '{print $12+$13}'; }
    for d in 20 1500 5000; do
        adb shell am force-stop $PKG; sleep 1; view file:///storage/emulated/0/om_c$d; sleep 12; quiet
        a=$(ticks); sleep 15; b=$(ticks); still=$(((b-a)*100/1500))
        adb shell "cd /sdcard/om_c$d; i=0; while [ \$i -lt 90 ]; do echo xxxx >> download.part; i=\$((i+1)); sleep 0.25; done" & sleep 3
        a=$(ticks); sleep 15; b=$(ticks); busy=$(((b-a)*100/1500)); wait; sleep 3
        adb shell input keyevent 3; sleep 3; adb shell "cd /sdcard/om_c$d; i=0; while [ \$i -lt 70 ]; do echo xxxx >> download.part; i=\$((i+1)); sleep 0.25; done" & sleep 2
        a=$(ticks); sleep 12; b=$(ticks); back=$(((b-a)*100/1200)); wait
        echo "      $d files: still $still %, one growing $busy %, the same in the background $back % (100 = one core)"; pass "$d measured"; done
    # While it does not stop: a new file is seen soon, and the last size too.
    adb shell am force-stop $PKG; sleep 1; view file:///storage/emulated/0/om_c20; sleep 10; quiet
    adb shell "cd /sdcard/om_c20; rm -f download.part; i=0; while [ \$i -lt 80 ]; do echo xxxx >> download.part; i=\$((i+1)); [ \$i = 50 ] && echo hola > a_nuevo.txt; sleep 0.25; done; stat -c %s download.part" > size.txt & sleep 17; shot during; wait; sleep 5; shot after; T=$(texts); echo "      size $(cat size.txt): $(echo "$T" | cut -c1-400)"
    case "$T" in *a_nuevo.txt*) pass "the new file is in the list" ;; *) fail "the new file is not in the list" ;; esac; case "$T" in *"$(tr -d '\r\n' < size.txt) B"*) pass "and the last size" ;; *) fail "the size is an old one" ;; esac
    # A terminal that waits for a command, in the background
    adb shell am force-stop $PKG; adb shell am start -W -n $PKG/me.zhanghai.android.files.terminal.TerminalActivity >/dev/null 2>&1; sleep 12; quiet; shot terminal; adb shell input keyevent 3; sleep 15; a=$(ticks); sleep 60; b=$(ticks); echo "      terminal in the background: $((b-a)) hundredths of a second of CPU in a minute" ;;
chat*)
    # A chat app gives a file of its own folder by a content address: where does "back" show it?
    [ "$PART" = chatnoroot ] || su_
    adb install -r -t -g sender.apk >/dev/null || fail "sender"; adb shell am start -W -n com.om.sender/.A >/dev/null; sleep 2
    adb shell settings put secure immersive_mode_confirmations confirmed
    adb shell screenrecord --time-limit 4 /data/local/tmp/clip.mp4; O=$(adb shell stat -c %u /data/data/com.om.sender | tr -d '\r')
    for d in "/data/media/0/Android/data/com.om.sender/files" /data/data/com.om.sender/files; do adb shell "cp /data/local/tmp/clip.mp4 '$d/Chat Video/clip.mp4'; chown $O '$d/Chat Video/clip.mp4'; chmod 660 '$d/Chat Video/clip.mp4'; restorecon -R '$d'; ls -la '$d/Chat Video'"; done
    R=/data/media/0/Android/data/$PKG/files/Recibidos
    from() { # from <ext|int> <file> <type>: cold, as when the person comes from the chat
        adb shell "rm -rf $R; am force-stop $PKG"; sleep 1; adb shell am start -W -S -n com.om.sender/.A --es w $1 --es f $2 --es t $3 >/dev/null 2>&1; sleep 9; quiet; shot $1-$2-1
        [ $2 = dato.xyz ] || { adb shell input keyevent 4; sleep 7; quiet; }; shot $1-$2-2; T=$(texts); N=$(adb shell "ls $R 2>/dev/null" | tr -d '\r' | tr '\n' ' ')
        case "$PART" in chatroot*) case "$T" in *vecino-$1*) [ -z "$N" ] && pass "$1 $2: its real folder, and no copy" || fail "$1 $2: a copy was made: $N" ;; *) fail "$1 $2: not its folder (copies: $N): $(echo "$T" | cut -c1-400)" ;; esac ;;
        *) [ -n "$N" ] && pass "$1 $2: a copy, as before: $N" || fail "$1 $2: no copy: $(echo "$T" | cut -c1-400)" ;; esac; }
    for w in int ext; do from $w clip.mp4 video/mp4; from $w carta.txt text/plain; from $w dato.xyz application/octet-stream; done ;;
gzexe*)
    # A script packed with gzexe, as root, with the shell of the system: it cleans its own temporary folder first.
    su_; X=/data/data/$PKG/shared_prefs
    put() { printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>%s</map>\n' "$2" > p.xml; adb push p.xml $X/$1 >/dev/null; adb shell "chown \$(stat -c %u:%g /data/data/$PKG) $X/$1; chmod 660 $X/$1"; }
    printf '#!/system/bin/sh\nid -u > /sdcard/om_rar/result.txt; echo "packed 42"\n' > paq.sh; chmod 755 paq.sh; gzexe paq.sh
    python3 - <<'PY'
b=open('paq.sh','rb').read(); a=b"-* | */*'\n') mkdir -p"; assert b.count(a)==1
open('paq.sh','wb').write(b.replace(a,b"-* | */*)\n mkdir -p"))
PY
    adb push paq.sh $D/ >/dev/null; sed "s#^umask 77\$#umask 77; TMPDIR=/data/user/0/$PKG/cache#" paq.sh > paq2.sh; grep -a '^umask 77' paq2.sh; adb push paq2.sh $D/ >/dev/null; W=paq.sh
    go() { # go <name>
        adb shell "rm -f $D/result.txt"; adb logcat -c; open ""; retry $W; sleep 3; shot $1-1; button Execute || retry Execute; sleep 3; for b in "Run anyway" "Execute anyway" Execute Continue; do button "$b" && break; done; sleep 12; shot $1-2; T=$(texts); echo "      $(echo "$T" | cut -c1-500)"; echo "      $(adb logcat -d | grep -iE 'OMGuard|CommandGuard' | tail -3 | cut -c30-230 | tr '\n' '~')"
        [ "$(adb shell cat $D/result.txt 2>/dev/null | tr -d '\r')" = 0 ] && pass "$1: the packed script runs as root" || fail "$1: it did not run"
        adb shell "ls /data/data/$PKG/cache | grep gztmp" && fail "$1: its temporary folder is left" || pass "$1: nothing is left behind"; }
    adb shell am force-stop $PKG; put script_exec_prefs.xml '<string name="exec_env">system</string><boolean name="exec_root" value="true" />'
    case "$PART" in gzexeoff*) ;; *) go protections-on; W=paq2.sh; go protections-on-cache; W=paq.sh ;; esac
    case "$PART" in gzexeoff*) adb shell am force-stop $PKG; adb shell "sed -i '/dead_man_/d; s#</map>#<boolean name=\"key_dead_man_dfroot_protection\" value=\"false\" /><boolean name=\"key_dead_man_root_protection\" value=\"false\" /></map>#' $X/${PKG}_preferences.xml"; put dead_man_prefs.xml '<boolean name="dfroot_explicitly_disabled" value="true" /><boolean name="dead_man_root_explicitly_disabled" value="true" />'; go protections-off; W=paq2.sh; go protections-off-cache ;; esac ;;
cold*)
    # The app opened in a root folder, ten times from nothing: is the folder ever shown as empty?
    su_; X=/data/adb/om; adb shell "mkdir -p $X; echo a > $X/secreto.txt; chmod 700 /data/adb $X; chmod 600 $X/secreto.txt"; adb shell am force-stop $PKG; sleep 1; view "file://$X"; sleep 15; quiet; BAD=0
    for i in 1 2 3 4 5; do adb shell am force-stop $PKG; sleep 1; view "file://$X"; for _ in 1 2 3 4 5 6 7 8 9 10; do sleep 2; case "$(texts)" in *secreto.txt*) break ;; esac; done; quiet; case "$(texts)" in *secreto.txt*) ;; *) BAD=$((BAD+1)); shot bad-$i; adb logcat -d | grep -a "No root file service" | tail -2; echo "      $i: $(texts | cut -c1-120)" ;; esac; done
    [ $BAD = 0 ] && pass "five cold starts: the folder is always there" || fail "$BAD of 5 cold starts without the files" ;;
notice)
    # The message at the end of a copy, and the setting that turns it off, changed by touch.
    SIZE=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); W=${SIZE%x*}; H=${SIZE#*x}; F=/data/data/$PKG/shared_prefs/${PKG}_preferences.xml
    copy() { adb shell "echo $1 > $D/$1.txt"; adb shell am force-stop $PKG; adb logcat -c; open ""; hold text $1.txt; p=$(at text "Copy &gt;&gt;"); adb shell input tap $p; sleep 1; shot $1-asked; p=$(at text OK); [ -n "$p" ] && adb shell input tap $p; for i in 1 2 3; do sleep 0.4; shot $1-after$i; done; adb logcat -d | grep OMFileJob | tail -1 | cut -c20-200; adb shell ls /sdcard/$1.txt && pass "$1: copied" || fail "$1: not copied"; }
    copy avisa
    adb shell am force-stop $PKG; adb shell am start -W -n $PKG/me.zhanghai.android.files.settings.SettingsActivity >/dev/null 2>&1; sleep 4; G=
    for i in $(seq 1 25); do [ -n "$(at text "Say when a task is done")" ] && { G=1; break; }; adb shell input swipe $((W/2)) $((H*75/100)) $((W/2)) $((H*35/100)) 400; sleep 1; done
    shot setting; [ -n "$G" ] && pass "the setting is there" || fail "the setting was not found: $(texts | cut -c1-300)"; tap text "Say when a task is done"; shot setting-off; adb shell am force-stop $PKG; sleep 1; adb shell grep tell_job_done $F | grep -q 'value="false"' && pass "off by touch" || fail "the switch did not change"
    copy callado ;;
flick*)
    # Sixty APK files: the list is flung and stops by itself; the recording shows whether the icons go away then.
    SIZE=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); W=${SIZE%x*}; H=${SIZE#*x}
    adb push sender.apk $D/a00.apk >/dev/null; adb shell "cd $D; for i in \$(seq 1 60); do cp a00.apk a\$(printf %02d \$i).apk; done; screencap -p $D/b00.png; for i in \$(seq 1 40); do cp b00.png b\$(printf %02d \$i).png; done"
    fling() { view "file://$D"; sleep 12; quiet; for _ in 1 2; do adb shell input swipe $((W/4)) $((H*7/10)) $((W/4)) $((H*3/10)) 90; sleep 3; adb shell input swipe $((W/4)) $((H*3/10)) $((W/4)) $((H*7/10)) 90; sleep 3; done
        adb logcat -c; adb shell "screenrecord --time-limit 12 --size 720x1600 /data/local/tmp/$1.mp4" & sleep 2; for _ in 1 2; do adb shell input swipe $((W/4)) $((H*7/10)) $((W/4)) $((H*3/10)) 90; sleep 4; done; wait; adb pull /data/local/tmp/$1.mp4 out/ >/dev/null; adb logcat -d | grep -c "OMThumb.*bind" ; shot $1-end; [ -s out/$1.mp4 ] && pass "$1: recorded" || fail "$1: not recorded"; }
    fling list ;;
private*)
    su_; adb install -r -t -g sender.apk >/dev/null || fail "sender"; adb shell am start -W -n com.om.sender/.A >/dev/null; sleep 2; X=/data/data/com.om.sender/files/om
    adb shell cp /system/fonts/DancingScript-Regular.ttf /data/local/tmp/letra.ttf || adb shell cp /system/fonts/DancingScript.ttf /data/local/tmp/letra.ttf
    for f in prueba.dex privado.pdf privado.docx; do adb push $f /data/local/tmp/ >/dev/null; done; O=$(adb shell stat -c %u /data/data/com.om.sender | tr -d '\r')
    adb shell "mkdir -p $X; for f in prueba.dex privado.pdf privado.docx letra.ttf; do cp /data/local/tmp/\$f $X/; done; chown -R $O:$O $X; chmod 700 $X; chmod 640 $X/*; restorecon -R $X; ls -laZ $X"
    dir() { adb shell am force-stop $PKG; sleep 1; view "file://$1"; sleep 7; quiet; }
    dir $X; has "the folder is listed with root" privado.pdf 0-dir; shot 0-dir
    retry privado.pdf; sleep 5; shot 1-pdf; T=$(texts); case "$T" in *Failed*|*privado.docx*) fail "the PDF does not open: $T" ;; *"1 / 1"*|*1/1*|*privado.pdf*) pass "the PDF opens" ;; *) fail "PDF: $T" ;; esac
    dir $X; retry privado.docx; sleep 7; shot 2-docx; has "the document opens" "texto de root" 2-docx
    dir $X; retry letra.ttf; sleep 4; shot 3-font
    B=$(adb shell "md5sum $X/prueba.dex; stat -c '%u:%g %a %C' $X/prueba.dex" | tr -d '\r'); echo "      $B"
    dir $X; retry prueba.dex; sleep 4; shot 4-dex; p=$(at resource-id btnModeEditorPlus); adb shell input tap $p; sleep 6; shot 5-editor
    for f in com om sender com.om.sender; do tap text $f && sleep 1; done; shot 6-classes; hold text P; sleep 1; shot 7-menu; retry "Delete class"; button Delete; sleep 4; shot 8-deleted; echo "      $(texts | cut -c1-300)"
    p=$(at resource-id action_save); [ -n "$p" ] && adb shell input tap $p || { tap content-desc "More options"; tap text Save; }; sleep 1; shot 9-saved; sleep 4
    adb pull $X/prueba.dex out/after.dex >/dev/null; A=$(adb shell "md5sum $X/prueba.dex; stat -c '%u:%g %a %C' $X/prueba.dex" | tr -d '\r'); echo "      $A"; BT=$(ls -d $ANDROID_HOME/build-tools/* | sort -V | tail -1)
    $BT/dexdump out/after.dex | grep 'Class descriptor' | tee out/classes.txt; grep -q 'sender/A;' out/classes.txt && ! grep -q 'sender/P;' out/classes.txt && pass "the DEX of the root folder is changed" || fail "the DEX is as it was"
    [ "$(echo "$B" | tail -1)" = "$(echo "$A" | tail -1)" ] && pass "it keeps its owner, permissions and context" || fail "owner: $B -> $A"
    adb shell ls -a $X | grep om-tmp && fail "a temporary file was left" ;;
guard)
    su_; adb shell 'mkdir -p /data/adb/om; chmod 777 /data/adb; chmod 777 /data/adb/om'; adb push prueba.dex /data/adb/om/ >/dev/null; adb shell 'chown root:root /data/adb/om/prueba.dex; chmod 600 /data/adb/om/prueba.dex; chmod 700 /data/adb/om /data/adb'
    dir() { adb shell am force-stop $PKG; sleep 1; view "file://$1"; sleep 7; quiet; }
    edit() { dir /data/adb/om; retry prueba.dex; sleep 4; p=$(at resource-id btnModeEditorPlus); adb shell input tap $p; sleep 6; for f in com om sender com.om.sender; do tap text $f && sleep 1; done; case "$(texts)" in *STRINGS*) echo "$1: the DEX is open" >&2 ;; *) echo "FAIL  $1: the DEX did not open" >&2; touch out/notopen ;; esac; hold text P; retry "Delete class"; button Delete; sleep 4; p=$(at resource-id action_save); [ -n "$p" ] && adb shell input tap $p || { tap content-desc "More options"; tap text Save; }; sleep 1; shot $1; sleep 5; adb shell md5sum /data/adb/om/prueba.dex | cut -d' ' -f1; }
    M=$(md5sum prueba.dex | cut -d' ' -f1); N=$(edit 1-refused | tail -1); [ "$N" = "$M" ] && [ ! -f out/notopen ] && pass "DFRoot: the DEX of /data/adb is not written" || fail "DFRoot let it: $M $N"; adb shell ls -a /data/adb/om
    wipe() { # wipe <folder> <name> <Delete|Rename>
        dir $1; hold text $2; sleep 1; shot "wipe-$2-$3-menu"; retry $3; sleep 3; shot "wipe-$2-$3"; T=$(texts); [ $3 = Rename ] && { adb shell input text x; sleep 1; button OK || button Rename; sleep 3; shot "wipe-$2-$3-2"; T=$(texts); }; case "$T" in *"Dead Man Protection"*) pass "Dead Man: $3 $1$2 is stopped" ;; *) fail "$3 $1$2: $(echo "$T" | cut -c1-400)" ;; esac; }
    wipe / data Delete; wipe /data/ app Delete; wipe /data/ data Rename
    # ordinary work goes on as always
    adb shell 'mkdir -p /data/local/tmp/normal; echo a > /data/local/tmp/normal/a.txt; chmod 777 /data/local/tmp/normal'; dir /data/local/tmp; hold text normal; retry Delete; sleep 3; shot normal; T=$(texts); case "$T" in *"Dead Man"*|*DirtyFlag*) fail "an ordinary folder is stopped: $T" ;; *) button Delete || button OK; sleep 5; adb shell ls /data/local/tmp/normal 2>&1 | grep -q 'No such' && pass "an ordinary folder is deleted with root" || fail "not deleted: $(texts | cut -c1-300)" ;; esac
    printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map><boolean name="dfroot_explicitly_disabled" value="true" /></map>\n' > d.xml; adb shell am force-stop $PKG; adb push d.xml /data/data/$PKG/shared_prefs/dead_man_prefs.xml >/dev/null; adb shell "chown \$(stat -c %u:%g /data/data/$PKG) /data/data/$PKG/shared_prefs/dead_man_prefs.xml; chmod 660 /data/data/$PKG/shared_prefs/dead_man_prefs.xml"
    N=$(edit 2-allowed | tail -1); [ "$N" != "$M" ] && pass "with DFRoot protection off it is written" || fail "off, and still not written" ;;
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
