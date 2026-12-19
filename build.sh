#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
TOOLS="$HOME/workspace/tools"
export JAVA_HOME="$TOOLS/jdk-17.0.21.1+2"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="$TOOLS/android-sdk"
BT="$SDK/build-tools/android-14"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
KOTLINC="$TOOLS/kotlinc/bin/kotlinc"
STDLIB="$TOOLS/kotlinc/lib/kotlin-stdlib.jar"

rm -rf build && mkdir -p build/classes build/dex build/res-compiled
echo "== compile kotlin =="
"$KOTLINC" -classpath "$ANDROID_JAR" -d build/classes src/com/li/belltimer/Main.kt
echo "== dex =="
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output build/dex \
  $(find build/classes -name '*.class') "$STDLIB"
echo "== resources =="
"$BT/aapt2" compile --dir res -o build/res-compiled/res.zip
"$BT/aapt2" link -o build/unsigned.apk -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml build/res-compiled/res.zip
cd build && zip -q unsigned.apk -j dex/classes.dex && cd ..
"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk
if [ ! -f debug.keystore ]; then
  keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks debug.keystore --ks-pass pass:android \
  --out bell-timer.apk build/aligned.apk
"$BT/apksigner" verify bell-timer.apk
"$BT/aapt2" dump badging bell-timer.apk | head -5
ls -lh bell-timer.apk
