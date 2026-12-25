#!/bin/sh
# Builds the code of the Java tools plugin: java-tools.jar, with D8, dex2jar and CFR as DEX files.
#   sh tools/java-tools/build.sh <new folder>
# The app only loads the JAR whose SHA-256 is in JavaToolsPlugin.kt. The DEX files are the same in
# every build; the JAR around them depends on the zlib of the machine, so compare those.
set -eu
here=$(cd "$(dirname "$0")" && pwd); root=$(cd "$here/../.." && pwd)
[ ! -e "$1" ] || { echo "$1 already exists: give a new folder"; exit 1; }
mkdir -p "$1"; out=$(cd "$1" && pwd)
mkdir "$out/lib" "$out/api" "$out/impl" "$out/dex"
sdk=${ANDROID_HOME:-$ANDROID_SDK_ROOT}
android=$(ls -d "$sdk"/platforms/android-[0-9]* | sort -V | tail -1)/android.jar
while read -r sum url; do
    file="$out/lib/${url##*/}"
    # Maven Central turns GitHub's machines away now and then: Google has a copy.
    curl -sSfL --retry 3 -o "$file" "$url" ||
        curl -sSfL --retry 5 --retry-all-errors -o "$file" \
            "$(echo "$url" | sed 's|https://repo1.maven.org/|https://maven-central.storage-download.googleapis.com/|')"
    echo "$sum  $file" | sha256sum -c --quiet
done < "$here/libs.txt"
libs=$(ls "$out"/lib/*.jar | paste -sd:)
javac --release 8 -Xlint:-options -proc:none -d "$out/api" \
    "$root/app/src/main/java/me/zhanghai/android/files/viewer/classfile/JavaTools.java"
javac --release 8 -Xlint:-options -proc:none -cp "$libs:$out/api" -d "$out/impl" \
    "$here"/src/me/zhanghai/android/files/javatools/*.java
(cd "$out/api" && jar cf ../api.jar .); (cd "$out/impl" && jar cf ../impl.jar .)
# Android 7 is the first with all that dex2jar uses of Java 8. The interface is the app's.
java -Xmx3g -cp "$out/lib/r8-8.13.19.jar" com.android.tools.r8.R8 --release --pg-compat --min-api 24 \
    --lib "$android" --classpath "$out/api.jar" --pg-conf "$here/rules.pro" --output "$out/dex" \
    "$out/impl.jar" "$out"/lib/*.jar > "$out/r8.log" 2>&1 || { tail -40 "$out/r8.log"; exit 1; }
python3 - "$out" <<'PY'
import hashlib, sys, zipfile
from pathlib import Path
out = Path(sys.argv[1])
files = sorted((out / "dex").glob("classes*.dex"), key=lambda f: (len(f.name), f.name))
with zipfile.ZipFile(out / "java-tools.jar", "w", zipfile.ZIP_DEFLATED, compresslevel=9) as jar:
    for file in files:
        info = zipfile.ZipInfo(file.name, (1980, 1, 1, 0, 0, 0))
        info.compress_type = zipfile.ZIP_DEFLATED
        info.external_attr = 0o100644 << 16
        jar.writestr(info, file.read_bytes(), compresslevel=9)
        print(file.name, file.stat().st_size, hashlib.sha256(file.read_bytes()).hexdigest())
data = (out / "java-tools.jar").read_bytes()
print("java-tools.jar", len(data), hashlib.sha256(data).hexdigest())
PY
