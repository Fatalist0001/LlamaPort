#!/usr/bin/env bash
# Builds the on-device test APK: release code (R8, optimized) signed with the
# debug key. It installs over debug builds without losing app data, and it is
# the only build used for manual testing — a plain debug build is 7-10x slower
# on the UI thread and produces false "lag" reports.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

if [ "${SKIP_NATIVE:-0}" != "1" ]; then
    "$ROOT/scripts/build-native.sh"
fi

# Same reason as build-release.sh: stale bytes from an incremental package.
rm -rf "$ROOT/app/build/outputs/apk/release"
LLAMAPORT_DEBUG_SIGNING=1 "$ROOT/scripts/gradle.sh" :app:assembleRelease

APK="$ROOT/app/build/outputs/apk/release/app-release.apk"
OUT="$ROOT/LlamaPort-release-debugsigned.apk"
cp -f "$APK" "$OUT"
echo "APK: $APK"
echo "Copy: $OUT"
ls -la "$APK" "$OUT"
