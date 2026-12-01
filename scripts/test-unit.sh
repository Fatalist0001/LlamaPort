#!/usr/bin/env bash
# Runs the pure-JVM unit tests (no device needed).
#
# Wraps scripts/gradle.sh with two things this machine needs:
#   * the Kotlin compiler runs inside the Gradle process, because the compiler
#     daemon cannot write to the read-only $HOME;
#   * runs are serialised with a lock, so several builds can call this script at
#     the same time without corrupting the build directory.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LOCK="$ROOT/.gradle-home/unit-test.lock"
mkdir -p "$(dirname "$LOCK")"

GRADLE=("$ROOT/scripts/gradle.sh" -Pkotlin.compiler.execution.strategy=in-process :app:testDebugUnitTest)

if command -v flock >/dev/null 2>&1; then
    exec flock "$LOCK" "${GRADLE[@]}" "$@"
fi
exec "${GRADLE[@]}" "$@"
