#!/bin/bash
# CI build for GitHub Actions (also runnable on any Linux with JDK 17 +
# Android SDK + kotlinc). Mirrors local build.sh but takes tool paths from
# the environment instead of ~/workspace/tools.
set -euo pipefail
cd "$(dirname "$0")/.."

: "${ANDROID_HOME:=${ANDROID_SDK_ROOT:-}}"
[ -n "$ANDROID_HOME" ] || { echo "ANDROID_HOME not set"; exit 1; }
BT="${BUILD_TOOLS_DIR:-$ANDROID_HOME/build-tools/34.0.0}"
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
KOTLINC="${KOTLINC:-kotlinc}"
STDLIB="${KOTLIN_STDLIB:-$(dirname "$(command -v "$KOTLINC")")/../lib/kotlin-stdlib.jar}"
[ -f "$STDLIB" ] || { echo "kotlin-stdlib.jar not found at $STDLIB"; exit 1; }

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
(cd build && zip -q unsigned.apk -j dex/classes.dex)
"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk

# Signing: prefer the long-lived debug keystore so CI APKs overlay-install
# over the copy already on the phone. In CI it arrives as the
# DEBUG_KEYSTORE_BASE64 secret (decoded by the workflow into
# ci/debug.keystore); locally the project debug.keystore is used.
# Without either, generate a throwaway key and warn: that APK will NOT
# overlay-install, it needs an uninstall first (settings are lost).
KEYSTORE=""
[ -f ci/debug.keystore ] && KEYSTORE=ci/debug.keystore
[ -z "$KEYSTORE" ] && [ -f debug.keystore ] && KEYSTORE=debug.keystore
if [ -z "$KEYSTORE" ]; then
  echo "::warning::No debug keystore found; generating a throwaway one. This APK cannot overlay-install over an existing copy."
  KEYSTORE=build/throwaway.keystore
  keytool -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android \
  --out bell-timer.apk build/aligned.apk
"$BT/apksigner" verify bell-timer.apk
"$BT/aapt2" dump badging bell-timer.apk | awk 'NR<=5'
ls -lh bell-timer.apk
