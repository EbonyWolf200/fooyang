#!/usr/bin/env bash
set -euo pipefail
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/tmp/fooyin-android-sdk}}"
ANDROID_JAR="${ANDROID_JAR:-$SDK/android-35/android.jar}"
ECJ_JAR="${ECJ_JAR:-$SDK/ecj.jar}"
OUT="${OUT_DIR:-build}"
mkdir -p "$OUT/tests"
java -jar "$ECJ_JAR" -source 8 -target 8 -warn:none -classpath "$ANDROID_JAR:$OUT/classes" -d "$OUT/tests" tests/org/fooyin/mobile/*.java
java -cp "$OUT/tests:$OUT/classes:$ANDROID_JAR" org.fooyin.mobile.LogicTest
java -cp "$OUT/tests:$OUT/classes:$ANDROID_JAR" org.fooyin.mobile.ScanTest "$@"
java -cp "$OUT/tests:$OUT/classes:$ANDROID_JAR" org.fooyin.mobile.ScanQueueTest
