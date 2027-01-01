#!/usr/bin/env bash
# "Linear Full ICON pack": chosen by touch in Settings, then every screen that had tiles, light and dark; and the store.
set -u; . ./lib.sh
adb() { timeout 60 "$(which adb)" "$@"; }
API=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
go() { adb shell am start -W -n $PKG/me.zhanghai.android.files.$1 "${@:2}" >/dev/null 2>&1; sleep 3; quiet; }
settings() { adb shell am force-stop $PKG; sleep 1; go settings.SettingsActivity "$@"; }
adb root; adb wait-for-device; sleep 3
adb install -r -t apks/app-debug.apk >/dev/null || fail install
adb shell settings put global hide_error_dialogs 1; grants
adb shell am start -W -n $MAIN >/dev/null 2>&1; sleep 8; quiet; adb logcat -c
choose() { # the style, by touch
    settings --es DEMO_SEARCH "'App icons'"; tap text "App icons (side bar and buttons)" || fail "no row of the icons"
    for _ in 1 2 3; do at text "$1" | grep -q . && break; adb shell input swipe 540 1500 540 900 300; sleep 1; done
    shot "$2"; tap text "$1" || fail "no option $1"; sleep 3
}
style() { adb shell "cat /data/data/$PKG/shared_prefs/*.xml" | grep -o 'key_ui_icon_style">[0-9]' | tail -1; }
settings; shot a0-settings-before
choose "Linear Full ICON pack" a1-options; [ "$(style)" = 'key_ui_icon_style">6' ] && pass "the style is saved" || fail "saved: $(style)"
shot a2-right-after
screens() {
    settings; for i in 1 2 3 4 5 6 7; do shot $1-settings$i; adb shell input swipe 540 1900 540 500 900; sleep 1; done
    go terminal.remote.ConnectionsActivity; shot $1-connections
    go terminal.remote.ConnectionsActivity --ez me.zhanghai.android.files.terminal.remote.extra.OPEN_ADD true; sleep 1; shot $1-add; adb shell input keyevent 4
    adb shell am force-stop $PKG; go terminal.remote.ConnectionsActivity --ez me.zhanghai.android.files.terminal.remote.extra.OPEN_ADD true; shot $1-add2
    adb shell am force-stop $PKG; go storage.AddStorageDialogActivity; shot $1-storage
    adb shell am force-stop $PKG; go filelist.FileListActivity; shot $1-main; adb shell input tap 60 190; sleep 1; adb shell input swipe 5 1100 800 1100 250; sleep 2; shot $1-drawer
}
screens b-light
go extensions.OmStoreActivity; sleep 8; shot c-store; t=$(texts); echo "      store: $(echo "$t" | cut -c1-500)"
case "$t" in *"ms ·"*) fail "the times are still there" ;; *) pass "no times in the header" ;; esac
case "$t" in *"  SHA-256"*) pass "SHA-256 by the name" ;; *) fail "no SHA-256 by the name" ;; esac
echo "$t" | tr '|' '\n' | grep -E '  v[0-9]' && fail "a version is still in a title" || pass "no version in the titles"
if [ "$API" -ge 29 ]; then adb shell cmd uimode night yes; else adb shell am force-stop $PKG; fi
[ "$API" -ge 29 ] && screens d-dark
choose "Classic (default)" e1-options; settings; shot e2-settings-classic; go terminal.remote.ConnectionsActivity --ez me.zhanghai.android.files.terminal.remote.extra.OPEN_ADD true; shot e3-classic
end
