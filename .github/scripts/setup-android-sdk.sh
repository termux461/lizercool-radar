#!/usr/bin/env bash
# GitHub runner SDK setup. Use Google's verified CLI even on a minimal runner,
# but reuse the preinstalled SDK packages when its SDK root is writable.
set -euo pipefail
: "${RUNNER_TEMP:?}" "${GITHUB_PATH:?}" "${GITHUB_ENV:?}"
(( $# > 0 ))
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$sdk" || ! -d "$sdk" || ! -w "$sdk" ]]; then
  sdk="$RUNNER_TEMP/android-sdk"
fi
export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"
mkdir -p "$sdk/cmdline-tools"
tmp="$(mktemp -d "$RUNNER_TEMP/radar-sdk-setup.XXXXXX")"
trap 'rm -rf -- "$tmp"' EXIT
curl --fail --silent --show-error --location --retry 4 --retry-all-errors --connect-timeout 20 --max-time 300 \
  'https://dl.google.com/android/repository/commandlinetools-linux-15859902_latest.zip' -o "$tmp/tools.zip"
printf '%s  %s\n' '4e4c464f145a7512b57d088ac6c278c03c9eea610886b35a5e0804e74eedf583' "$tmp/tools.zip" | sha256sum --check -
unzip -q "$tmp/tools.zip" -d "$tmp"
# Choose a unique CLI install directory; no stale preinstalled command can win.
cli="$sdk/cmdline-tools/radar-ci-15859902"
test ! -e "$cli"
mv "$tmp/cmdline-tools" "$cli"
sdkmanager="$cli/bin/sdkmanager"
# The finite reader exits while yes is still writing (SIGPIPE). Check the
# sdkmanager status, not yes's expected SIGPIPE.
(
  set +o pipefail
  yes | "$sdkmanager" --sdk_root="$sdk" --licenses >/dev/null
)
"$sdkmanager" --sdk_root="$sdk" "$@"
for path in "$@"; do
  test -d "$sdk/${path//;/\/}" || { echo "Missing installed SDK package: $path" >&2; exit 1; }
done
printf 'ANDROID_HOME=%s\nANDROID_SDK_ROOT=%s\n' "$sdk" "$sdk" >> "$GITHUB_ENV"
# GITHUB_PATH prepends each entry for subsequent steps.
printf '%s\n' "$sdk/platform-tools" "$sdk/emulator" "$cli/bin" >> "$GITHUB_PATH"
