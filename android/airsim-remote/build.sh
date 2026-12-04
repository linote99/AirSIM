#!/bin/bash
set -euo pipefail

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
SDK=${ANDROID_SDK_ROOT:-/opt/homebrew/share/android-commandlinetools}
BUILD_TOOLS="$SDK/build-tools/35.0.0"
ANDROID_JAR="$SDK/platforms/android-35/android.jar"
JAVA_HOME=${JAVA_HOME:-/opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home}
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
OUT="$ROOT/build/android"
CLASSES="$OUT/classes"
DEX="$OUT/dex"
BUILD_VARIANT=${AIRSIM_ANDROID_BUILD_VARIANT:-debug}
CRYPTO_JAR=$(sh "$ROOT/crypto-dependency.sh")

case "$BUILD_VARIANT" in
  debug|release) ;;
  *) echo "AIRSIM_ANDROID_BUILD_VARIANT must be debug or release" >&2; exit 1 ;;
esac

rm -rf "$OUT"
mkdir -p "$CLASSES" "$DEX"

SOURCES=()
while IFS= read -r -d '' source; do SOURCES+=("$source"); done < <(find "$ROOT/src" -name '*.java' -print0)
"$JAVA_HOME/bin/javac" -source 17 -target 17 -Xlint:all \
  -classpath "$ANDROID_JAR:$CRYPTO_JAR" -d "$CLASSES" "${SOURCES[@]}"

CLASSES_ARGS=()
while IFS= read -r -d '' class_file; do CLASSES_ARGS+=("$class_file"); done < <(find "$CLASSES" -name '*.class' -print0)
"$BUILD_TOOLS/d8" --lib "$ANDROID_JAR" --min-api 29 --output "$DEX" \
  "${CLASSES_ARGS[@]}" "$CRYPTO_JAR"

COMPILED_RES="$OUT/compiled-res.zip"
"$BUILD_TOOLS/aapt2" compile --dir "$ROOT/res" -o "$COMPILED_RES"
MANIFEST="$OUT/AndroidManifest.xml"
if [ "$BUILD_VARIANT" = release ]; then
  sed 's/android:debuggable="true"/android:debuggable="false"/' \
    "$ROOT/AndroidManifest.xml" > "$MANIFEST"
else
  cp "$ROOT/AndroidManifest.xml" "$MANIFEST"
fi
"$BUILD_TOOLS/aapt2" link -o "$OUT/unsigned.apk" -I "$ANDROID_JAR" \
  --manifest "$MANIFEST" "$COMPILED_RES"
(cd "$DEX" && zip -q -j "$OUT/unsigned.apk" classes*.dex)
"$BUILD_TOOLS/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

if [ "$BUILD_VARIANT" = debug ]; then
  # Keep the debug key outside the wiped output directory so repeated local
  # builds can update the same installed package.
  KEYSTORE="$ROOT/build/debug.keystore"
  mkdir -p "$ROOT/build"
  if [ ! -f "$KEYSTORE" ]; then
    "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KEYSTORE" -storepass android \
      -keypass android -alias androiddebugkey \
      -dname "CN=AirSIM Remote Debug,O=AirSIM,C=CN" \
      -keyalg RSA -keysize 2048 -validity 3650 >/dev/null 2>&1
  fi
  OUTPUT_APK="$OUT/AirSIM.apk"
  "$BUILD_TOOLS/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android \
    --key-pass pass:android --out "$OUTPUT_APK" "$OUT/aligned.apk"
else
  : "${AIRSIM_ANDROID_KEYSTORE:?set AIRSIM_ANDROID_KEYSTORE for a release build}"
  : "${AIRSIM_ANDROID_KEY_ALIAS:?set AIRSIM_ANDROID_KEY_ALIAS for a release build}"
  : "${AIRSIM_ANDROID_KEYSTORE_PASSWORD:?set AIRSIM_ANDROID_KEYSTORE_PASSWORD for a release build}"
  : "${AIRSIM_ANDROID_KEY_PASSWORD:?set AIRSIM_ANDROID_KEY_PASSWORD for a release build}"
  if [ ! -f "$AIRSIM_ANDROID_KEYSTORE" ]; then
    echo "release keystore not found: $AIRSIM_ANDROID_KEYSTORE" >&2
    exit 1
  fi
  OUTPUT_APK="$OUT/AirSIM-release.apk"
  "$BUILD_TOOLS/apksigner" sign \
    --ks "$AIRSIM_ANDROID_KEYSTORE" \
    --ks-key-alias "$AIRSIM_ANDROID_KEY_ALIAS" \
    --ks-pass env:AIRSIM_ANDROID_KEYSTORE_PASSWORD \
    --key-pass env:AIRSIM_ANDROID_KEY_PASSWORD \
    --out "$OUTPUT_APK" "$OUT/aligned.apk"
fi
"$BUILD_TOOLS/apksigner" verify --verbose --print-certs "$OUTPUT_APK"
echo "$OUTPUT_APK"
