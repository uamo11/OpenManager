#!/bin/sh
# On the emulator of the workflow, with what build.sh and the workflow left in $1.
W=$1; D=/data/local/tmp/om-java-tools; bad=0
api=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
check() { if [ "$1" = 0 ]; then echo "PASS  $2"; else echo "FAIL  $2"; bad=1; fi; }
adb shell mkdir -p $D/code $D/work
for f in "$W"/dex/classes*.dex; do adb push "$f" $D/code/ >/dev/null; done
for f in probe.dex demo.jar demo.dex lib.jar lib.dex; do adb push "$W/$f" $D/ >/dev/null; done
adb shell "chmod 444 $D/code/*"; adb logcat -c
d8=yes; [ "$api" -lt 26 ] && d8=no
for name in demo lib; do
    adb shell "cd $D && dalvikvm -Xmx256m -cp $D/probe.dex Probe $D/code $D/$name.jar $D/work $d8" 2>&1 | tr -d '\r' > "$W/$name-$api.txt"
    cut -c1-300 "$W/$name-$api.txt" | tail -60
    grep -q "^END" "$W/$name-$api.txt"; check $? "API $api: $name goes through every tool"
    adb pull "$D/work/$name.jar.back.jar" "$W/$name-$api.jar" >/dev/null 2>&1
done
want=$(java -cp "$W/demo.jar" Demo)
[ -n "$want" ] && [ "$(java -Xverify:all -cp "$W/demo-$api.jar" Demo 2>/dev/null)" = "$want" ]; check $? "API $api: the JAR made on Android verifies and runs"
grep -q "class Demo" "$W/demo-$api.txt" && grep -q "toUpperCase" "$W/demo-$api.txt"; check $? "API $api: real Java"
grep -q "failed 0 and 0 methods" "$W/demo-$api.txt"; check $? "API $api: every method translated"
if [ $d8 = yes ]; then
    got=$(adb shell "dalvikvm -cp $D/work/demo.jar.d/classes.dex Demo" | tr -d '\r' | grep "^OM-")
    [ "$got" = "$want" ]; check $? "API $api: the DEX made on Android runs there ($got)"
    grep -q "BROKEN refused" "$W/demo-$api.txt"; check $? "API $api: a broken JAR is refused"
fi
echo "--- what Android could not link:"
adb logcat -d 2>/dev/null | grep -iE "NoSuchMethodError|NoClassDefFound|VerifyError|Rejecting class|Could not find method" | sort | uniq -c | sort -rn | cut -c1-250 | head -20
exit $bad
