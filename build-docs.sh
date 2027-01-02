#!/bin/bash
set -eu; BT=$(ls -d $ANDROID_HOME/build-tools/* | sort -V | tail -1); AJ=$(ls -d $ANDROID_HOME/platforms/android-3[3-6]/android.jar | sort -V | head -1)
mkdir -p d/c; javac -nowarn --release 8 -cp $AJ -d d/c $(find docs/src -name '*.java') 2>/dev/null || javac -nowarn -source 8 -target 8 -bootclasspath $AJ -d d/c $(find docs/src -name '*.java')
$BT/d8 --min-api 24 --lib $AJ --output d $(find d/c -name '*.class'); $BT/aapt2 link -o d/u.apk -I $AJ --manifest docs/AndroidManifest.xml; (cd d; zip -q u.apk classes.dex)
$BT/zipalign -f 4 d/u.apk d/z.apk; keytool -genkeypair -keystore d/k.jks -storepass 123456 -keypass 123456 -alias k -keyalg RSA -dname CN=t -validity 9999 2>/dev/null
$BT/apksigner sign --ks d/k.jks --ks-pass pass:123456 --out docs.apk d/z.apk
