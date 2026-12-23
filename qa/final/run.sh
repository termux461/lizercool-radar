#!/bin/sh
set -eu
: "${ANDROID_ALL_JAR:?Use the AOSP Android 10 runtime JAR used for qa/api/run.sh}"
BASE=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
P="$BASE/app/src/main/java/com/lizercool/radar"
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
javac --release 17 -encoding UTF-8 -cp "$ANDROID_ALL_JAR" -d "$OUT" "$P/RadarApi.java" "$P/PublicTask.java" "$P/Probe.java" "$BASE/qa/final/FinalFlowTest.java"
java -cp "$OUT:$ANDROID_ALL_JAR" com.lizercool.radar.FinalFlowTest
