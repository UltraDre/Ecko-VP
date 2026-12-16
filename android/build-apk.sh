#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_DIR="$ROOT/android"
MAIN_DIR="$ANDROID_DIR/app/src/main"
BUILD_DIR="$ANDROID_DIR/build"
API_LEVEL="${ECKO_ANDROID_API_LEVEL:-35}"
MIN_API_LEVEL=31
TARGET_API_LEVEL=35
OUTPUT_APK="${ECKO_APK_OUT:-$ROOT/artifacts/Ecko-VP-Android.apk}"

ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
ANDROID_JAR="${ANDROID_JAR:-}"
if [[ -z "$ANDROID_JAR" && -n "$ANDROID_SDK_ROOT" ]]; then
  ANDROID_JAR="$ANDROID_SDK_ROOT/platforms/android-${API_LEVEL}/android.jar"
fi

find_build_tools_dir() {
  local dir
  [[ -n "$ANDROID_SDK_ROOT" && -d "$ANDROID_SDK_ROOT/build-tools" ]] || return 0
  while IFS= read -r dir; do
    if [[ -x "$dir/aapt2" && -x "$dir/zipalign" ]]; then
      printf '%s\n' "$dir"
      return 0
    fi
  done < <(find "$ANDROID_SDK_ROOT/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -Vr)
}

BUILD_TOOLS_DIR="${ANDROID_BUILD_TOOLS:-$(find_build_tools_dir)}"
AAPT2="${AAPT2:-${BUILD_TOOLS_DIR:+$BUILD_TOOLS_DIR/aapt2}}"
D8="${D8:-${BUILD_TOOLS_DIR:+$BUILD_TOOLS_DIR/d8}}"
APKSIGNER="${APKSIGNER:-${BUILD_TOOLS_DIR:+$BUILD_TOOLS_DIR/apksigner}}"
ZIPALIGN="${ZIPALIGN:-${BUILD_TOOLS_DIR:+$BUILD_TOOLS_DIR/zipalign}}"
D8_JAR="${D8_JAR:-}"
APKSIGNER_JAR="${APKSIGNER_JAR:-}"
ECJ_JAR="${ECJ_JAR:-}"
JAVA="${JAVA:-$(command -v java || true)}"
JAVAC="${JAVAC:-$(command -v javac || true)}"
KEYTOOL="${KEYTOOL:-$(command -v keytool || true)}"

fail() {
  echo "Android APK build: $*" >&2
  exit 1
}

[[ -n "$ANDROID_JAR" && -f "$ANDROID_JAR" ]] || fail "set ANDROID_JAR or install Android SDK Platform $API_LEVEL"
[[ -n "$AAPT2" && -x "$AAPT2" ]] || fail "set AAPT2 or install Android SDK Build Tools"
[[ -n "$JAVA" && -x "$JAVA" ]] || fail "Java runtime not found (set JAVA)"
[[ -n "$ECJ_JAR" || ( -n "$JAVAC" && -x "$JAVAC" ) ]] || fail "install a JDK or set ECJ_JAR to an Eclipse compiler jar"
[[ -n "$D8_JAR" || ( -n "$D8" && -x "$D8" ) ]] || fail "set D8 or D8_JAR to an Android D8 compiler"
[[ -n "$APKSIGNER_JAR" || ( -n "$APKSIGNER" && -x "$APKSIGNER" ) ]] || fail "set APKSIGNER or APKSIGNER_JAR to Android apksigner"
[[ -n "$KEYTOOL" && -x "$KEYTOOL" ]] || fail "keytool not found (set KEYTOOL)"
command -v zip >/dev/null || fail "zip is required to package the app assets"

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/res" "$BUILD_DIR/classes" "$BUILD_DIR/dex" "$BUILD_DIR/assets/assets/public"
mkdir -p "$(dirname "$OUTPUT_APK")"

# Keep the APK's copy of the web app in sync with the plain static/PWA version.
for file in index.html styles.css script.js service-worker.js manifest.json; do
  cp "$ROOT/$file" "$BUILD_DIR/assets/assets/public/$file"
done
cp -R "$ROOT/icons" "$BUILD_DIR/assets/assets/public/icons"
cp -R "$ROOT/vendor" "$BUILD_DIR/assets/assets/public/vendor"

"$AAPT2" compile --dir "$MAIN_DIR/res" -o "$BUILD_DIR/resources-compiled.zip"
"$AAPT2" link \
  -o "$BUILD_DIR/app-resources.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$MAIN_DIR/AndroidManifest.xml" \
  --min-sdk-version "$MIN_API_LEVEL" \
  --target-sdk-version "$TARGET_API_LEVEL" \
  --version-code 1 \
  --version-name 1.0.0 \
  --auto-add-overlay \
  "$BUILD_DIR/resources-compiled.zip"

JAVA_SOURCE="$MAIN_DIR/java/com/ultradre/eckovp/MainActivity.java"
if [[ -n "$ECJ_JAR" ]]; then
  "$JAVA" -jar "$ECJ_JAR" \
    -source 8 -target 8 -encoding UTF-8 \
    -classpath "$ANDROID_JAR" \
    -d "$BUILD_DIR/classes" "$JAVA_SOURCE"
else
  "$JAVAC" --release 8 -encoding UTF-8 \
    -classpath "$ANDROID_JAR" \
    -d "$BUILD_DIR/classes" "$JAVA_SOURCE"
fi

mapfile -t CLASS_FILES < <(find "$BUILD_DIR/classes" -type f -name '*.class' -print | sort)
[[ ${#CLASS_FILES[@]} -gt 0 ]] || fail "Java compilation produced no class files"
if [[ -n "$D8_JAR" ]]; then
  "$JAVA" -cp "$D8_JAR" com.android.tools.r8.D8 \
    --lib "$ANDROID_JAR" --min-api "$MIN_API_LEVEL" \
    --output "$BUILD_DIR/dex" "${CLASS_FILES[@]}"
else
  "$D8" --lib "$ANDROID_JAR" --min-api "$MIN_API_LEVEL" \
    --output "$BUILD_DIR/dex" "${CLASS_FILES[@]}"
fi

UNSIGNED_APK="$BUILD_DIR/ecko-vp-unsigned.apk"
cp "$BUILD_DIR/app-resources.apk" "$UNSIGNED_APK"
(cd "$BUILD_DIR/dex" && zip -q "$UNSIGNED_APK" classes.dex)
(cd "$BUILD_DIR/assets" && zip -q -r "$UNSIGNED_APK" assets)

ALIGNED_APK="$BUILD_DIR/ecko-vp-aligned.apk"
if [[ -n "$ZIPALIGN" && -x "$ZIPALIGN" ]]; then
  "$ZIPALIGN" -f -p 4 "$UNSIGNED_APK" "$ALIGNED_APK"
else
  echo "Note: zipalign not found; signing the valid, unaligned APK." >&2
  cp "$UNSIGNED_APK" "$ALIGNED_APK"
fi

KEYSTORE="${ECKO_ANDROID_KEYSTORE:-$ANDROID_DIR/ecko-vp-debug.keystore}"
KEY_ALIAS="${ECKO_ANDROID_KEY_ALIAS:-eckovp}"
KEY_PASSWORD="${ECKO_ANDROID_KEY_PASSWORD:-ecko-vp-local-build}"
if [[ ! -f "$KEYSTORE" ]]; then
  mkdir -p "$(dirname "$KEYSTORE")"
  "$KEYTOOL" -genkeypair -noprompt \
    -keystore "$KEYSTORE" -storetype PKCS12 \
    -storepass "$KEY_PASSWORD" -keypass "$KEY_PASSWORD" \
    -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Ecko VP Local Build, O=Ecko VP, C=NG"
fi

if [[ -n "$APKSIGNER_JAR" ]]; then
  "$JAVA" -jar "$APKSIGNER_JAR" sign \
    --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "pass:$KEY_PASSWORD" --key-pass "pass:$KEY_PASSWORD" \
    --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false \
    --out "$OUTPUT_APK" "$ALIGNED_APK"
else
  "$APKSIGNER" sign \
    --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "pass:$KEY_PASSWORD" --key-pass "pass:$KEY_PASSWORD" \
    --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false \
    --out "$OUTPUT_APK" "$ALIGNED_APK"
fi

rm -f "$OUTPUT_APK.idsig"
if [[ -n "$APKSIGNER_JAR" ]]; then
  "$JAVA" -jar "$APKSIGNER_JAR" verify --verbose "$OUTPUT_APK"
else
  "$APKSIGNER" verify --verbose "$OUTPUT_APK"
fi

printf '\nCreated: %s\n' "$OUTPUT_APK"
if command -v sha256sum >/dev/null; then sha256sum "$OUTPUT_APK"; fi
