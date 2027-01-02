#!/bin/bash
# The terminal ends and starts again at once, many times: Android closed the app (#96).
. ./start.sh; SV=$PKG/me.zhanghai.android.files.terminal.ScriptExecutionService; X=me.zhanghai.android.files.terminal.action
adb shell "for i in 1 2 3 4 5 6 7 8 9 10 11 12; do am startservice -n $SV -a $X.DISMISS >/dev/null 2>&1 & am start-foreground-service -n $SV -a $X.START --es script_name p --ei pid 1 >/dev/null 2>&1 & am startservice -n $SV -a $X.DISMISS >/dev/null 2>&1 & am start-foreground-service -n $SV -a $X.START --es script_name p --ei pid 1 >/dev/null 2>&1; wait; done"
sleep 3; adb shell dumpsys activity services $PKG | grep -E "ScriptExecution|isForeground" | head -3; A=$(adb shell pidof $PKG); adb shell am startservice -n $SV -a $X.DISMISS >/dev/null; sleep 12; [ -n "$A" ] && [ "$A" = "$(adb shell pidof $PKG)" ] && pass "the app is still there" || fail "the app was closed"
adb shell dumpsys activity services $PKG | grep -q ScriptExecutionService && fail "the service stays" || pass "and the service ends"; end
