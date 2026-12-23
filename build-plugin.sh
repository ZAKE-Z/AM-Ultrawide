#!/usr/bin/env bash
# AM++ Ultrawide 插件构建：kotlinc → d8 → plugin ZIP（plugin.json + code.jar + lib/）
# 依赖（可用环境变量覆盖）：
#   JDK / ANDROID_JAR / D8_JAR / KOTLINC / DEXKIT_JAR / CORE_JAR / ANNOT_JAR
set -euo pipefail
cd "$(dirname "$0")"

JDK="${JDK:-/tmp/opencode/toolchain/jdk}"
ANDROID_JAR="${ANDROID_JAR:-/tmp/opencode/toolchain/android-sdk/platforms/android-36/android.jar}"
D8_JAR="${D8_JAR:-/tmp/opencode/toolchain/android-sdk/build-tools/36.0.0/lib/d8.jar}"
KOTLINC="${KOTLINC:-/tmp/opencode/deps/kotlinc/kotlinc/bin/kotlinc}"
SDK_JAR="${SDK_JAR:-lib/ampp-plugin-api-v2.jar}"
DEXKIT_JAR="${DEXKIT_JAR:-/tmp/opencode/deps/dexkit/classes.jar}"
CORE_JAR="${CORE_JAR:-/tmp/opencode/deps/androidx-core/classes.jar}"
ANNOT_JAR="${ANNOT_JAR:-/tmp/opencode/deps/androidx-annotation.jar}"

export JAVA_HOME="$JDK"
export PATH="$JDK/bin:$PATH"

rm -rf build/kotlin-classes build/dex build/plugin-code build/dist
mkdir -p build/kotlin-classes build/dex build/plugin-code build/dist

echo "[1/4] kotlinc ..."
"$KOTLINC" src/main/kotlin \
  -classpath "$ANDROID_JAR:$SDK_JAR:$DEXKIT_JAR:$CORE_JAR:$ANNOT_JAR" \
  -nowarn \
  -d build/kotlin-classes/classes.jar

echo "[2/4] d8 ..."
D8_OUT=/tmp/opencode/deps/build/plugin-dex
rm -rf "$D8_OUT" && mkdir -p "$D8_OUT"
CLASSES_JAR=/tmp/opencode/deps/build/plugin-classes.jar
java -cp "$D8_JAR" com.android.tools.r8.D8 \
  --release --min-api 26 \
  --lib "$ANDROID_JAR" \
  --classpath "$SDK_JAR" \
  --output "$D8_OUT" \
  build/kotlin-classes/classes.jar

echo "[3/4] code.jar (仅 DEX) + assets ..."
ROOT="$(pwd)"
CODE_JAR=/tmp/opencode/deps/build/plugin-code.jar
rm -f "$CODE_JAR"
python3 - "$D8_OUT/classes.dex" "$CODE_JAR" <<'PY'
import sys, zipfile
dex, out = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
PY
rm -rf "$ROOT/build/plugin-code" && mkdir -p "$ROOT/build/plugin-code"
cp "$CODE_JAR" "$ROOT/build/plugin-code/code.jar"

echo "[4/4] plugin ZIP ..."
STAGE="$ROOT/build/dist/ampp-ultrawide"
rm -rf "$STAGE" && mkdir -p "$STAGE"
cp plugin.json "$STAGE/"
cp build/plugin-code/code.jar "$STAGE/"
cp -r jniLibs "$STAGE/lib"
cp -r src/main/assets "$STAGE/assets"
VERSION=$(python3 -c "import json;print(json.load(open('plugin.json'))['versionName'])")
OUT="AM++-Ultrawide-Plugin-$VERSION.zip"
python3 - "$STAGE" "$OUT" <<'PY'
import os, sys, zipfile
stage, out = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for root, _, files in sorted(os.walk(stage)):
        for name in sorted(files):
            full = os.path.join(root, name)
            z.write(full, os.path.relpath(full, stage))
print("entries:", len(z.namelist()))
PY
echo "OK -> $OUT"
