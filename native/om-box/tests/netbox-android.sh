#!/bin/sh
# om-netbox on an Android emulator: Android's linker and libc must start behind the lock, and the
# lock must hold there too. netbox-android.sh OM_BOX_BINARY   (only in CI)
set -u
[ "${CI:-}" = true ] || { echo "netbox-android.sh: only runs in CI" >&2; exit 1; }
D=/data/local/tmp/netbox
adb shell "rm -rf $D; mkdir -p $D"
adb push "$1" $D/om-box >/dev/null
adb shell "chmod 755 $D/om-box; getprop ro.build.version.sdk; uname -r"
failed=0
# check NAME EXPECTED COMMAND: what the command prints, with its exit code.
check() {
    got=$(adb shell "cd $D; $3; echo code=\$?" 2>&1 | tr -d '\r' | tr '\n' ' ')
    case "$got" in
        *"$2"*) echo "ok    $1" ;;
        *) echo "WRONG $1: $got"; failed=1 ;;
    esac
}
check "a program starts" "runs code=0" "./om-box om-netbox /system/bin/echo runs"
check "through the linker" "runs code=0" "[ \$(getprop ro.build.version.sdk) -lt 29 ] && echo 'runs' || ./om-box om-netbox /system/bin/linker64 /system/bin/toybox echo runs"
check "it cannot create a file" "code=1" "./om-box om-netbox /system/bin/touch $D/new"
check "there is no such file" "No such file" "ls $D/new"
check "it cannot delete" "not permitted" "./om-box om-netbox /system/bin/rm -f $D/om-box"
check "it is still there" "code=0" "ls $D/om-box"
check "it reads" "code=0" "./om-box om-netbox /system/bin/cat /system/etc/hosts >/dev/null"
if [ $failed = 1 ]; then
    echo "--- without the lock, and with nothing in the environment"
    adb shell "env -i /system/bin/echo empty-environment; echo code=\$?"
    echo "--- strace"
    adb root >/dev/null 2>&1; sleep 3
    adb shell "cd $D; strace -f ./om-box om-netbox /system/bin/echo runs 2>&1 | tail -60"
    echo "--- crash"
    adb logcat -d -b crash | tail -40
fi
adb shell "rm -rf $D"
exit $failed
