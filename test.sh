#!/usr/bin/env bash
# LocalSend from the store, with the published APK: as anyone would install it.
set -u; . ./lib.sh; adb() { timeout 60 "$(which adb)" "$@"; }
S=$PKG/me.zhanghai.android.files.extensions.OmStoreActivity
wait_t() { for _ in $(seq 1 ${2:-20}); do t=$(texts); case "$t" in *responding*) quiet ;; esac; echo "$t" | grep -qiE "$1" && return 0; sleep 1; done; return 1; }
adb root >/dev/null; adb wait-for-device; sleep 3; timeout 300 $(which adb) install -r apks/app.apk >/dev/null || { fail install; end; exit 1; }
adb shell settings put global hide_error_dialogs 1; grants; adb shell dumpsys package $PKG | grep -m1 versionName
adb shell am start -W -n $MAIN >/dev/null 2>&1; sleep 8; quiet; adb logcat -c
adb shell am start -W -n $S --es om.ext.search LocalSend >/dev/null 2>&1
wait_t "LocalSend.*(Install|Get)" 40 && pass "the store shows LocalSend" || { fail "not in the store: $(echo "$t" | cut -c1-500)"; }
shot store; echo "      $(echo "$t" | cut -c1-400)"
button Install || tap text Install || tap desc Install; sleep 4; shot asked; t=$(texts); echo "      after Install: $(echo "$t" | cut -c1-500)"
button Install || button OK || button Accept || true
for _ in $(seq 1 20); do adb shell "find /data/data/$PKG/files -path '*localsend*' -name code.jar" | grep -q . && break; sleep 2; done
f=$(adb shell "find /data/data/$PKG/files -path '*localsend*' -name code.jar" | tr -d '\r' | head -1); h=$(adb shell sha256sum "$f" | cut -c1-64)
[ "$h" = d4ba436d67d2555b97ec2f1bab989ba11e65112e93dedc913caa1818d3d32362 ] && pass "installed, with the code of 1.0.0" || fail "code: $f $h"
sleep 2; shot installed; echo "      installed: $(texts | cut -c1-400)"
button Open || tap text Open || adb shell am start -W -n $PKG/me.zhanghai.android.files.extensions.OmPluginScreenActivity --es om.plugin org.openmanager.localsend >/dev/null 2>&1
wait_t "Receive" 25 && pass "LocalSend opens" || fail "not open: $(echo "$t" | cut -c1-400)"; shot open
end
