#!/usr/bin/env bash
# Builds tools/apk-probe into apk-to-test/apk-probe.apk with the runner's Android build tools and
# NDK: an app with META-INF/services and an uncompressed native library (extractNativeLibs="false"),
# for the Apktool rebuild E2E in abx-e2e.sh.
set -euo pipefail
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
BT=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)
JAR=$(ls -d "$SDK"/platforms/android-* | sort -V | tail -1)/android.jar
NDK=${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1)}}
LLVM=$(ls -d "$NDK"/toolchains/llvm/prebuilt/* | head -n 1)/bin
SRC=tools/apk-probe
W=build/apk-probe
rm -rf "$W"; mkdir -p "$W/classes" "$W/dex" "$W/zip/META-INF/services" apk-to-test
javac -source 8 -target 8 -nowarn -Xlint:-options -bootclasspath "$JAR" -classpath "$JAR" -d "$W/classes" \
    "$SRC"/src/com/om/apkprobe/*.java
"$BT/d8" --min-api 23 --lib "$JAR" --output "$W/dex" "$W"/classes/com/om/apkprobe/*.class
"$BT/aapt2" link -o "$W/unsigned.apk" --manifest "$SRC/AndroidManifest.xml" -I "$JAR" \
    --min-sdk-version 23 --target-sdk-version 30
for pair in x86_64:x86_64-linux-android arm64-v8a:aarch64-linux-android x86:i686-linux-android armeabi-v7a:armv7a-linux-androideabi; do
    abi=${pair%%:*}; triple=${pair#*:}
    mkdir -p "$W/zip/lib/$abi"
    "$LLVM/${triple}23-clang" -shared -fPIC -O2 -Wl,-z,max-page-size=16384 -o "$W/zip/lib/$abi/libomprobe.so" "$SRC/jni/probe.c"
done
cp "$W/dex/classes.dex" "$W/zip/"
cp "$SRC"/META-INF/services/* "$W/zip/META-INF/services/"
(cd "$W/zip" && zip -q -u ../unsigned.apk classes.dex META-INF/services/* && zip -q -0 -u ../unsigned.apk lib/*/libomprobe.so)
"$BT/zipalign" -P 16 -f 4 "$W/unsigned.apk" "$W/aligned.apk" 2>/dev/null || "$BT/zipalign" -p -f 4 "$W/unsigned.apk" "$W/aligned.apk"
keytool -genkeypair -keystore "$W/probe.jks" -storepass android -keypass android -alias probe \
    -keyalg RSA -keysize 2048 -dname CN=probe -validity 1000 >/dev/null 2>&1
"$BT/apksigner" sign --ks "$W/probe.jks" --ks-pass pass:android --out apk-to-test/apk-probe.apk "$W/aligned.apk"
echo "built apk-to-test/apk-probe.apk with $(basename "$BT"), NDK $(basename "$NDK")"
