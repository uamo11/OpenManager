#!/bin/bash
set -eu; BT=$(ls -d $ANDROID_HOME/build-tools/* | sort -V | tail -1); AJ=$(ls -d $ANDROID_HOME/platforms/android-3[3-6]/android.jar | sort -V | head -1)
mkdir -p b/c; javac -nowarn --release 8 -cp $AJ -d b/c $(find sender/src -name '*.java') 2>/dev/null || javac -nowarn -source 8 -target 8 -bootclasspath $AJ -d b/c $(find sender/src -name '*.java')
$BT/d8 --min-api 24 --lib $AJ --output b $(find b/c -name '*.class'); $BT/aapt2 link -o b/u.apk -I $AJ --manifest sender/AndroidManifest.xml; (cd b; zip -q u.apk classes.dex)
$BT/zipalign -f 4 b/u.apk b/z.apk; keytool -genkeypair -keystore b/k.jks -storepass 123456 -keypass 123456 -alias k -keyalg RSA -dname CN=t -validity 9999 2>/dev/null
$BT/apksigner sign --ks b/k.jks --ks-pass pass:123456 --out sender.apk b/z.apk
cp b/classes.dex prueba.dex; $BT/dexdump prueba.dex | grep 'Class descriptor' | head
