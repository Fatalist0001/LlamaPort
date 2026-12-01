#!/usr/bin/env bash
# Downloads the Robolectric android-all runtime into .robolectric/.
#
# Robolectric resolves this jar through Maven at test time and caches it in
# $HOME/.m2 — impossible here, because $HOME is read-only. app/build.gradle.kts
# therefore runs Robolectric in offline mode against this folder. The jar is
# ~160 MB and is never committed (.robolectric/ is gitignored).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DIR="$ROOT/.robolectric"
# Must match `sdk=` in app/src/test/resources/robolectric.properties.
VERSION="14-robolectric-10818077-i6"
JAR="android-all-instrumented-$VERSION.jar"
URL="https://repo1.maven.org/maven2/org/robolectric/android-all-instrumented/$VERSION/$JAR"

mkdir -p "$DIR"
if [[ -s "$DIR/$JAR" ]]; then
    echo "Already present: $DIR/$JAR"
    exit 0
fi

echo "Downloading $JAR (~160 MB, one time)"
curl -fSL --retry 5 --retry-delay 3 -o "$DIR/$JAR.part" "$URL"
mv "$DIR/$JAR.part" "$DIR/$JAR"
echo "Saved $DIR/$JAR"
