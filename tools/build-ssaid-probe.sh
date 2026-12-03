#!/usr/bin/env bash
# Builds tools/ssaid-probe into apk-to-test/ssaid-probe.apk with the runner's Android build tools
# (javac, d8, aapt2, zipalign, apksigner): a second app with its own ANDROID_ID for abx-e2e.sh.
set -euo pipefail
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
BT=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)
JAR=$(ls -d "$SDK"/platforms/android-* | sort -V | tail -1)/android.jar
SRC=tools/ssaid-probe
W=build/ssaid-probe
rm -rf "$W"; mkdir -p "$W/classes" "$W/dex" apk-to-test
javac -source 8 -target 8 -nowarn -Xlint:-options -bootclasspath "$JAR" -classpath "$JAR" -d "$W/classes" \
    "$SRC"/src/com/om/ssaidprobe/*.java
"$BT/d8" --min-api 23 --lib "$JAR" --output "$W/dex" "$W"/classes/com/om/ssaidprobe/*.class
"$BT/aapt2" link -o "$W/unsigned.apk" --manifest "$SRC/AndroidManifest.xml" -I "$JAR" \
    --min-sdk-version 23 --target-sdk-version 30
(cd "$W/dex" && zip -q -u ../unsigned.apk classes.dex)
"$BT/zipalign" -f 4 "$W/unsigned.apk" "$W/aligned.apk"
keytool -genkeypair -keystore "$W/probe.jks" -storepass android -keypass android -alias probe \
    -keyalg RSA -keysize 2048 -dname CN=probe -validity 1000 >/dev/null 2>&1
"$BT/apksigner" sign --ks "$W/probe.jks" --ks-pass pass:android --out apk-to-test/ssaid-probe.apk "$W/aligned.apk"
echo "built apk-to-test/ssaid-probe.apk with $(basename "$BT") and $(basename "$(dirname "$JAR")")"
