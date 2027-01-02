PKG=com.y.om; MAIN=$PKG/me.zhanghai.android.files.filelist.FileListActivity; SZ=moe.shizuku.privileged.api
mkdir -p out; FAILED=0
pass() { echo "PASS  $*"; }; fail() { echo "FAIL  $*"; FAILED=1; }
shot() { timeout 30 adb exec-out screencap -p > "out/$1.png"; }
ui() { timeout 60 adb shell "rm -f /data/local/tmp/ui.xml; for i in 1 2 3; do uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; [ -s /data/local/tmp/ui.xml ] && break; done; cat /data/local/tmp/ui.xml" 2>/dev/null; }
texts() { ui | grep -o ' text="[^"]*"' | cut -d'"' -f2 | grep . | tr '\n' '|'; }
# at <attr> <value>: the middle of the node
at() { ui | python3 -I -c '
import re,sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    if re.search(r" %s=\"(?:[^\"]*/)?(?i:%s)\"" % (sys.argv[1], re.escape(sys.argv[2])), n):
        a,b,c,d=map(int,re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"",n).groups()); print((a+c)//2,(b+d)//2); break
' "$1" "$2"; }
tap() { local p; p=$(at "$1" "$2"); [ -n "$p" ] || return 1; adb shell input tap $p; sleep 2; }
# button <text>: of a dialog, whose title may say the same
button() { local p; p=$(ui | python3 -I -c '
import re,sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    if " class=\"android.widget.Button\"" in n and re.search(r" text=\"(?i:%s)\"" % re.escape(sys.argv[1]), n):
        a,b,c,d=map(int,re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"",n).groups()); print((a+c)//2,(b+d)//2); break
' "$1"); [ -n "$p" ] || return 1; adb shell input tap $p; sleep 2; }
hold() { local p; p=$(at "$1" "$2"); [ -n "$p" ] || return 1; adb shell input swipe $p $p 900; sleep 2; }
view() { timeout 60 adb shell am start -W -n $MAIN -a android.intent.action.VIEW --es $PKG.extra.PATH_URI "'file://$(echo "$1" | sed "s#^/sdcard#/storage/emulated/0#")'" >/dev/null 2>&1; }
grants() { for p in READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE POST_NOTIFICATIONS; do adb shell pm grant $PKG android.permission.$p >/dev/null 2>&1; done; adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow; }
crash() { adb logcat -d > out/full.txt; grep -q "Process: $PKG" out/full.txt && { fail "the app crashed"; grep -A14 "FATAL EXCEPTION" out/full.txt | head -40; }; }
end() { crash; [ $FAILED = 0 ] && echo "ALL PASSED" || { echo "SOME FAILED"; exit 1; }; }
# The launcher of a slow emulator hangs and its dialog covers the app: closed, as a person would.
quiet() { for _ in 1 2 3; do case "$(texts)" in *responding*) tap text "Close app" || tap text Wait ;; *) return 0 ;; esac; done; }
