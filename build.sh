#!/usr/bin/env bash
set -euo pipefail
# Set ANDROID_SDK_ROOT or ANDROID_JAR/BUILD_TOOLS and ECJ_JAR explicitly.
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/tmp/fooyin-android-sdk}}"
TOOLS="${BUILD_TOOLS:-$SDK/android-15}"
ANDROID_JAR="${ANDROID_JAR:-$SDK/android-35/android.jar}"
ECJ_JAR="${ECJ_JAR:-$SDK/ecj.jar}"
OUT="${OUT_DIR:-build}"
KEYSTORE="${KEYSTORE:-$HOME/.fooyin-mobile-alpha.jks}"
KEY_ALIAS="${KEY_ALIAS:-fooyin-alpha}"
KEY_PASS="${KEY_PASS:?Set KEY_PASS to the password of your private signing keystore}"
export KEY_PASS
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"
rm -rf "$OUT/gen" "$OUT/classes" "$OUT/dex"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"
"$TOOLS/aapt2" compile --dir res -o "$OUT/res.zip"
"$TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest AndroidManifest.xml --java "$OUT/gen" -o "$OUT/base.apk" "$OUT/res.zip"
mapfile -t sources < <(find src "$OUT/gen" -name '*.java')
java -jar "$ECJ_JAR" -source 8 -target 8 -encoding UTF-8 -warn:none -classpath "$ANDROID_JAR" -d "$OUT/classes" "${sources[@]}"
mapfile -t classes < <(find "$OUT/classes" -name '*.class')
"$TOOLS/d8" --lib "$ANDROID_JAR" --min-api 29 --output "$OUT/dex" "${classes[@]}"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex"; zip -q -u ../unsigned.apk classes*.dex)
"$TOOLS/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
if [[ ! -f "$KEYSTORE" ]]; then
  keytool -genkeypair -keystore "$KEYSTORE" -storepass "$KEY_PASS" -keypass "$KEY_PASS" -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Fooyang development, O=Local development"
fi
"$TOOLS/apksigner" sign --v2-signing-enabled true --v3-signing-enabled true --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" --ks-pass env:KEY_PASS --key-pass env:KEY_PASS --out "$OUT/fooyang-v0.1.11-alpha.apk" "$OUT/aligned.apk"
"$TOOLS/apksigner" verify --verbose "$OUT/fooyang-v0.1.11-alpha.apk"
"$TOOLS/aapt2" dump badging "$OUT/fooyang-v0.1.11-alpha.apk" | head -15
