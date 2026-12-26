#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/tmp/fooyin-android-sdk}}"
TOOLS="${BUILD_TOOLS:-$SDK/android-15}"
ANDROID_JAR="${ANDROID_JAR:-$SDK/android-35/android.jar}"
ECJ_JAR="${ECJ_JAR:-$SDK/ecj.jar}"
OUT="${OUT_DIR:-build/ci}"
mkdir -p "$OUT"
OUT="$(cd "$OUT" && pwd -P)"
# Stage in a new directory instead of reusing existing classes or APKs.
STAGE="$(mktemp -d "$OUT/.ci.XXXXXX")"
trap 'rm -rf -- "$STAGE"' EXIT
mkdir -p "$STAGE"/{gen,classes,dex}
"$TOOLS/aapt2" compile --dir res -o "$STAGE/res.zip"
"$TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest AndroidManifest.xml --java "$STAGE/gen" -o "$STAGE/base.apk" "$STAGE/res.zip"
mapfile -d '' -t sources < <(find src "$STAGE/gen" -name '*.java' -print0)
java -jar "$ECJ_JAR" -source 8 -target 8 -encoding UTF-8 -warn:none -classpath "$ANDROID_JAR" -d "$STAGE/classes" "${sources[@]}"
mapfile -d '' -t classes < <(find "$STAGE/classes" -name '*.class' -print0)
"$TOOLS/d8" --lib "$ANDROID_JAR" --min-api 29 --output "$STAGE/dex" "${classes[@]}"
cp "$STAGE/base.apk" "$STAGE/raw.apk"
(cd "$STAGE/dex"; zip -q -u ../raw.apk classes*.dex)
"$TOOLS/zipalign" -f -p 4 "$STAGE/raw.apk" "$STAGE/candidate.apk"
"$TOOLS/zipalign" -c -p 4 "$STAGE/candidate.apk"
ANDROID_JAR="$ANDROID_JAR" ECJ_JAR="$ECJ_JAR" OUT_DIR="$STAGE" bash test.sh
"$TOOLS/aapt2" dump badging "$STAGE/candidate.apk" > "$STAGE/badging.txt"
grep -Fq "package: name='org.fooyin.mobile.unofficial'" "$STAGE/badging.txt"
mv -- "$STAGE/candidate.apk" "$OUT/fooyin-mobile-unsigned.apk"
mv -- "$STAGE/badging.txt" "$OUT/badging.txt"
printf 'Tested unsigned candidate: %s\n' "$OUT/fooyin-mobile-unsigned.apk"
