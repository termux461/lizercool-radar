#!/usr/bin/env sh
# Uses AOSP runtime JSON classes (not the stub SDK android.jar). No network.
set -eu
: "${ANDROID_ALL_JAR:?Set ANDROID_ALL_JAR to an org.robolectric:android-all jar, tested 10-robolectric-5803371}"
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
javac --release 17 -encoding UTF-8 -cp "$ANDROID_ALL_JAR" -d "$OUT" "$ROOT/app/src/main/java/com/lizercool/radar/RadarApi.java" "$ROOT/qa/api/RadarApiContractTest.java"
java -cp "$OUT:$ANDROID_ALL_JAR" com.lizercool.radar.RadarApiContractTest
