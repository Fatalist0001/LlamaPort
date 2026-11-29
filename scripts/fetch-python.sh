#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PY_VERSION="3.12.12-0"
BASE_URL="https://repo1.maven.org/maven2/com/chaquo/python/target/$PY_VERSION"
PY_DIR="$ROOT/third_party/python"
ASSETS_DIR="$ROOT/app/src/main/assets/python"

if [ -f "$PY_DIR/include/python3.12/Python.h" ] && \
   [ -f "$PY_DIR/jniLibs/arm64-v8a/libpython3.12.so" ] && \
   [ -f "$ASSETS_DIR/stdlib.zip" ] && \
   [ -f "$ASSETS_DIR/lib-dynload.zip" ]; then
    echo "==> CPython $PY_VERSION artifacts already present"
    exit 0
fi

echo "==> Fetching CPython $PY_VERSION (arm64-v8a + stdlib) from Maven Central"
rm -rf "$PY_DIR" "$ASSETS_DIR"
mkdir -p "$PY_DIR" "$ASSETS_DIR"

TARGET_ZIP="$PY_DIR/target-$PY_VERSION-arm64-v8a.zip"
STDLIB_ZIP="$ASSETS_DIR/stdlib.zip"

curl -fSL "$BASE_URL/target-$PY_VERSION-arm64-v8a.zip" -o "$TARGET_ZIP"
curl -fSL "$BASE_URL/target-$PY_VERSION-stdlib-pyc.zip" -o "$STDLIB_ZIP"

python3 - "$TARGET_ZIP" "$PY_DIR" "$ASSETS_DIR/lib-dynload.zip" <<'PY'
import sys, zipfile, os

target_zip, py_dir, dynload_zip_out = sys.argv[1], sys.argv[2], sys.argv[3]
with zipfile.ZipFile(target_zip, "r") as zf:
    zf.extractall(py_dir)

dynload_root = os.path.join(py_dir, "lib-dynload", "arm64-v8a")
with zipfile.ZipFile(dynload_zip_out, "w", compression=zipfile.ZIP_DEFLATED) as out_zf:
    for name in sorted(os.listdir(dynload_root)):
        full = os.path.join(dynload_root, name)
        if os.path.isfile(full):
            out_zf.write(full, arcname=name)
PY

rm -f "$TARGET_ZIP"
echo "==> CPython $PY_VERSION ready in $PY_DIR and $ASSETS_DIR"
