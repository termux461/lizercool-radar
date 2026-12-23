#!/usr/bin/env bash
# Isolated debug package test on the disposable hosted AVD only.
set -euo pipefail
adb=$1
serial=$2
logdir=$3
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "$serial" = emulator-5554
cmd=("$adb" -s "$serial")
qemu=$( "${cmd[@]}" shell getprop ro.boot.qemu | tr -d '\r' )
legacy_qemu=$( "${cmd[@]}" shell getprop ro.kernel.qemu | tr -d '\r' )
[[ "$qemu" == 1 || "$legacy_qemu" == 1 ]]
pkg=com.lizercool.radar
for p in "$pkg" "$pkg.test"; do
  if "${cmd[@]}" shell pm path "$p" | grep -q '^package:'; then
    echo "Expected a clean ephemeral AVD: $p already installed" >&2
    exit 1
  fi
done
prev=qa-baseline-011/app/build/outputs/apk
"${cmd[@]}" install -t "$prev/debug/app-debug.apk"
"${cmd[@]}" install -t "$prev/androidTest/debug/app-debug-androidTest.apk"
run_case() {
  local name=$1 output="$logdir/upgrade-$1.txt"
  # am instrument returns 0 even for assertion failures. Require a single passing result.
  "${cmd[@]}" shell am instrument -w -r -e class "com.lizercool.radar.UpgradeFixture#$name" \
    "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r' | tee "$output"
  grep -Fqx 'OK (1 test)' "$output"
  grep -Fqx 'INSTRUMENTATION_CODE: -1' "$output"
}
run_case seedPreviousVersion
"${cmd[@]}" shell am force-stop "$pkg"
"${cmd[@]}" install -r -t app/build/outputs/apk/debug/app-debug.apk
run_case verifyAfterReplacement
# Leave a clean AVD for the independent fresh installation tests.
"${cmd[@]}" uninstall "$pkg.test"
"${cmd[@]}" uninstall "$pkg"
