#!/bin/bash
# Three dots of an APK > Install for other users: only for those that are chosen.
ROOT=1; . ./start.sh; D=/sdcard/Apk; adb shell mkdir -p $D; adb push sender.apk $D/sender.apk >/dev/null
S=$($(ls -d $ANDROID_HOME/build-tools/* | sort -V | tail -1)/aapt2 dump packagename sender.apk); U=$(adb shell pm create-user --profileOf 0 --managed Trabajo | grep -oE '[0-9]+' | tail -1); adb shell am start-user $U >/dev/null; echo "      $S, user $U: $(adb shell pm list users | tr -d '\r' | tr '\n' ' ')"
has() { adb shell pm list packages --user $1 $S | grep -q "$S"; }
view $D; sleep 4; tap text sender.apk; sleep 3; shot apk; tap resource-id btnApkMore; shot more
tap text "Install for other users"; sleep 3; shot users; T=$(texts); echo "      $T"
case "$T" in *"Trabajo ($U)"*) pass "the users of the phone are listed" ;; *) fail "no users" ;; esac
case "$T" in *"This one: "*"(0)"*) pass "and which is this one" ;; *) fail "this one is not marked" ;; esac
P=$(ui | grep -oE '<node [^>]*checkable="true"[^>]*>' | grep -c 'checked="true"'); [ "$P" = 1 ] && pass "only this one is chosen" || fail "$P chosen"
tap text "Trabajo ($U)"; P=$(ui | grep -oE 'text="This one[^"]*"' | cut -d'"' -f2); tap text "$P"; button Install; for _ in $(seq 20); do sleep 2; has $U && break; done; shot done
has $U && pass "installed for the other user" || fail "not installed for $U: $(texts)"; has 0 && fail "and for this one, that was not chosen" || pass "and not for this one"
sleep 3; adb shell input keyevent BACK; view $D; sleep 4; tap text sender.apk; sleep 3; tap resource-id btnApkMore; tap text "Install for other users"; sleep 3; button Install; for _ in $(seq 20); do sleep 2; has 0 && break; done
has 0 && has $U && pass "then for this one, without taking it from the other" || fail "second time"
adb shell "pm uninstall $S" >/dev/null 2>&1; adb shell "pm uninstall --user $U $S" >/dev/null 2>&1
view $D; sleep 4; tap text sender.apk; sleep 3; adb logcat -d | grep -i "pm install" | tail -3 | cut -c1-200
end
