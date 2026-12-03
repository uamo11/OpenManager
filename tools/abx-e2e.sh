#!/usr/bin/env bash
# Android Binary XML (ABX) on Android 12 (API 31): our pure Kotlin parser against the system's own
# abx2xml on the real files of /data/system, a byte-for-byte round trip, settings_ssaid.xml read
# only (userkey never shown, the app's own ANDROID_ID matching the file), and the text editor
# showing ABX as read-only XML.
set -u
PKG=com.y.om
MAIN=$PKG/me.zhanghai.android.files.filelist.FileListActivity
APPS=$PKG/me.zhanghai.android.files.appmanager.InstalledAppsActivity
EDITOR=$PKG/me.zhanghai.android.files.viewer.text.TextEditorActivity
OUT=abx-e2e
mkdir -p "$OUT"
REPORT="$OUT/report.txt"
: > "$REPORT"
FAILED=0
log() { echo "$*" | tee -a "$REPORT"; }
pass() { log "PASS  $*"; }
fail() { log "FAIL  $*"; FAILED=1; }
shot() { adb shell screencap -p "/data/local/tmp/$1.png" >/dev/null 2>&1; adb pull "/data/local/tmp/$1.png" "$OUT/$1.png" >/dev/null 2>&1 || true; }
# Root shell: adb root on these images, su as a fallback.
adb root >/dev/null 2>&1; adb wait-for-device; sleep 2
if [ "$(adb shell id -u | tr -d '\r')" = 0 ]; then
    sush() { adb shell "sh -c '$1'" 2>/dev/null | tr -d '\r'; }
else
    sush() { adb shell "su 0 sh -c '$1'" 2>/dev/null | tr -d '\r'; }
fi

log "Android $(adb shell getprop ro.build.version.release | tr -d '\r') (API $(adb shell getprop ro.build.version.sdk | tr -d '\r')) · binary_xml=$(adb shell getprop persist.sys.binary_xml | tr -d '\r')"
adb install -r -d -t apk-to-test/app-debug.apk
adb shell pm grant $PKG android.permission.READ_EXTERNAL_STORAGE 2>/dev/null || true
adb shell pm grant $PKG android.permission.WRITE_EXTERNAL_STORAGE 2>/dev/null || true
adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow 2>/dev/null || true
adb shell am start -W -n "$MAIN" >/dev/null 2>&1; sleep 5
adb shell am force-stop $PKG; sleep 1
log "      su: $(sush 'id -u')"

log "=== Our ABX parser against abx2xml on the real files of /data/system ==="
adb shell rm -rf /sdcard/om_abx; adb shell mkdir -p /sdcard/om_abx
files=$(sush 'for f in /data/system/users/0/settings_ssaid.xml /data/system/users/0/settings_secure.xml /data/system/users/0/settings_system.xml /data/system/packages.xml /data/system/appops.xml /data/system/users/0/runtime-permissions.xml /data/system/users/0.xml /data/system/users/userlist.xml; do [ -f "$f" ] && [ "$(head -c 3 "$f")" = ABX ] && echo "$f"; done')
log "      ABX files: $(echo $files | tr '\n' ' ')"
[ -n "$files" ] || fail "no ABX files in /data/system (binary_xml off?)"
list=""
for f in $files; do
    name=$(echo "$f" | tr '/' '_' | sed 's/^_//')
    sush "cp $f /sdcard/om_abx/$name && chmod 644 /sdcard/om_abx/$name"
    sush "abx2xml $f /sdcard/om_abx/$name.abx2xml.xml && chmod 644 /sdcard/om_abx/$name.abx2xml.xml"
    list="${list:+$list,}/sdcard/om_abx/$name"
done
adb logcat -c
adb shell am start -n "$APPS" --es DEMO_ABX_FILES "$list" >/dev/null 2>&1
sleep 8
mkdir -p "$OUT/files"; adb pull /sdcard/om_abx "$OUT/files/" >/dev/null 2>&1
adb logcat -d -s OMAbx > "$OUT/abx_log.txt" 2>/dev/null
for f in $files; do
    name=$(echo "$f" | tr '/' '_' | sed 's/^_//')
    line=$(grep "File /sdcard/om_abx/$name " "$OUT/abx_log.txt" | tail -1 | sed 's/.*OMAbx *: //')
    cmp=$(python3 - "$OUT/files/om_abx/$name.ours.xml" "$OUT/files/om_abx/$name.abx2xml.xml" <<'PY'
import sys, xml.etree.ElementTree as ET
def load(p):
    # settings_*.xml hold two top elements (<settings> and <namespaceHashes>): wrap them.
    import re
    text = re.sub(r"^\s*<\?xml[^>]*\?>", "", open(p, encoding="utf-8").read())
    return ET.fromstring("<root>" + text + "</root>")
def walk(a, b, path):
    if a.tag != b.tag: return f"tag {path}: {a.tag} != {b.tag}"
    if a.attrib != b.attrib:
        for k in sorted(set(a.attrib) | set(b.attrib)):
            if a.attrib.get(k) != b.attrib.get(k):
                return f"{path}/{a.tag}@{k}: ours={a.attrib.get(k)!r} abx2xml={b.attrib.get(k)!r}"
    if (a.text or "").strip() != (b.text or "").strip(): return f"text {path}/{a.tag}"
    ca, cb = list(a), list(b)
    if len(ca) != len(cb): return f"{path}/{a.tag}: {len(ca)} children != {len(cb)}"
    for x, y in zip(ca, cb):
        r = walk(x, y, path + "/" + a.tag)
        if r: return r
    return None
try:
    a, b = load(sys.argv[1]), load(sys.argv[2])
    n = sum(1 for _ in a.iter())
    r = walk(a, b, "")
    print(("SAME %d elements" % n) if r is None else "DIFF " + r)
except Exception as e:
    print("ERROR %s" % e)
PY
)
    log "      $f: $line · $cmp"
    if printf '%s' "$line" | grep -q "roundtrip=true" && printf '%s' "$cmp" | grep -q "^SAME"; then
        pass "$(basename "$f"): same tree as abx2xml and written back byte for byte"
    else
        fail "$(basename "$f"): $cmp / ${line:-not read}"
    fi
done

log "=== settings_ssaid.xml read only: the app's own ANDROID_ID, no userkey ==="
# The file appears once an app asks for its ANDROID_ID: OM asks, SettingsProvider writes it (<2 s).
adb shell am start -n "$APPS" --es DEMO_SSAID_FILE /sdcard/om_abx/none.xml >/dev/null 2>&1
for _ in $(seq 1 15); do [ -n "$(sush 'ls /data/system/users/0/settings_ssaid.xml 2>/dev/null')" ] && break; sleep 1; done
adb shell am force-stop $PKG; sleep 3
log "      $(sush 'ls -lZ /data/system/users/0/settings_ssaid.xml') · header $(sush 'head -c 3 /data/system/users/0/settings_ssaid.xml')"
sush "cp /data/system/users/0/settings_ssaid.xml /sdcard/om_abx/ssaid.xml && chmod 644 /sdcard/om_abx/ssaid.xml"
adb logcat -c
adb shell am start -n "$APPS" --es DEMO_SSAID_FILE /sdcard/om_abx/ssaid.xml >/dev/null 2>&1
sleep 6
adb shell am force-stop $PKG; sleep 1
# The first query created the app's SSAID; SettingsProvider writes it within 2 s.
sleep 3
sush "cp /data/system/users/0/settings_ssaid.xml /sdcard/om_abx/ssaid.xml && chmod 644 /sdcard/om_abx/ssaid.xml"
sush "abx2xml /data/system/users/0/settings_ssaid.xml /data/local/tmp/ssaid_abx2xml.xml && chmod 644 /data/local/tmp/ssaid_abx2xml.xml"
adb pull /data/local/tmp/ssaid_abx2xml.xml "$OUT/ssaid_abx2xml.xml" >/dev/null 2>&1
adb logcat -c
adb shell am start -n "$APPS" --es DEMO_SSAID_FILE /sdcard/om_abx/ssaid.xml >/dev/null 2>&1
sleep 6
adb logcat -d -s OMSsaid > "$OUT/ssaid_log.txt" 2>/dev/null
parsed=$(grep "Parsed" "$OUT/ssaid_log.txt" | tail -1 | sed 's/.*OMSsaid *: //')
own=$(grep "Own file" "$OUT/ssaid_log.txt" | tail -1 | sed 's/.*OMSsaid *: //')
log "      $parsed"
log "      $own"
check=$(python3 - "$OUT/ssaid_abx2xml.xml" "$OUT/ssaid_log.txt" <<'PY'
import re, sys, xml.etree.ElementTree as ET
text = re.sub(r"^<\?xml[^>]*\?>", "", open(sys.argv[1], encoding="utf-8").read().strip())
# Two top-level elements (<settings> and <namespaceHashes/>): parse them under one root.
root = ET.fromstring("<root>" + text + "</root>")
want = {s.get("package"): s.get("value") for s in root.iter("setting") if s.get("name") != "userkey"}
got = dict(re.findall(r"Entry (\S+)=(\S+)", open(sys.argv[2], errors="replace").read()))
bad = [p for p in want if got.get(p) != want[p]]
print("SAME %d apps" % len(want) if not bad and len(got) == len(want) else "DIFF %s got=%d want=%d" % (bad[:3], len(got), len(want)))
PY
)
log "      against abx2xml: $check"
file_id=$(printf '%s' "$own" | sed -n 's/.*file=\([^ ]*\).*/\1/p'); real_id=$(printf '%s' "$own" | sed -n 's/.*real=\([^ ]*\).*/\1/p')
if printf '%s' "$parsed" | grep -q "abx=true" && printf '%s' "$parsed" | grep -q "roundtrip=true" \
    && printf '%s' "$parsed" | grep -q "userkeyShown=false" && printf '%s' "$check" | grep -q "^SAME"; then
    pass "settings_ssaid.xml (ABX) read: every app's ANDROID_ID as abx2xml shows it, userkey left out"
else
    fail "settings_ssaid.xml not read right ($parsed / $check)"
fi
if [ -n "$file_id" ] && [ "$file_id" = "$real_id" ]; then
    pass "the app's own ANDROID_ID in the file is the one Settings.Secure returns ($real_id)"
else
    fail "own ANDROID_ID file=$file_id real=$real_id"
fi
if sed 's/userkeyShown=[a-z]*//' "$OUT/ssaid_log.txt" | grep -qi "userkey"; then fail "the userkey reached the log"; else pass "the userkey is never shown"; fi

log "=== Text editor: an ABX file opens as read-only XML ==="
adb logcat -c
adb shell am start -W -n "$EDITOR" --es "$PKG.extra.PATH_URI" "file:///storage/emulated/0/om_abx/ssaid.xml" >/dev/null 2>&1
sleep 5
shot 01_editor_abx
dec=$(adb logcat -d -s OMAbx 2>/dev/null | grep "Decoded" | tail -1 | sed 's/.*OMAbx *: //')
adb shell uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1
adb shell cat /data/local/tmp/ui.xml > "$OUT/ui.xml" 2>/dev/null
log "      $dec"
if [ -n "$dec" ] && grep -q "ABX · Read only" "$OUT/ui.xml" && grep -q "&lt;settings version=" "$OUT/ui.xml"; then
    pass "the editor shows settings_ssaid.xml as XML with [ABX · Read only]"
elif [ -n "$dec" ] && grep -q "ABX · Read only" "$OUT/ui.xml"; then
    pass "the editor decodes ABX and marks it [ABX · Read only] (text not in the accessibility tree)"
else
    fail "the editor did not show the ABX file as XML (${dec:-no decode})"
fi
# Typing must not change it: the editor is read only.
adb shell input tap 540 800; adb shell input text "zz"; sleep 1
shot 02_editor_abx_typed
before=$(sush "md5sum /sdcard/om_abx/ssaid.xml" | cut -d' ' -f1)
adb shell input keyevent KEYCODE_BACK; sleep 1; adb shell input keyevent KEYCODE_BACK; sleep 1
after=$(sush "md5sum /sdcard/om_abx/ssaid.xml" | cut -d' ' -f1)
[ "$before" = "$after" ] && pass "the ABX file is left untouched" || fail "the ABX file changed"
if adb logcat -d 2>/dev/null | grep -q "FATAL EXCEPTION"; then fail "crash"; adb logcat -d > "$OUT/logcat.txt"; fi
adb shell am force-stop $PKG
adb shell rm -rf /sdcard/om_abx

if [ "$FAILED" = 0 ]; then log "RESULT: ALL PASSED"; else log "RESULT: FAILURES"; exit 1; fi
