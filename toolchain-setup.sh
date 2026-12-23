#!/usr/bin/env bash
# 一键搭建 AM++ Ultrawide 插件构建工具链（JDK 17 + Android platform-36 + build-tools + kotlinc 2.5.0 + 依赖 jar）
# 默认安装到 /tmp/opencode/toolchain，可用 $TOOLCHAIN_DIR 覆盖。
set -euo pipefail

TC="${TOOLCHAIN_DIR:-/tmp/opencode/toolchain}"
DEPS="${DEPS_DIR:-$TC/deps}"
mkdir -p "$TC" "$DEPS"

has() { command -v "$1" >/dev/null 2>&1; }
export PATH="$TC/jdk/bin:$PATH"

# 1) JDK 17
if ! java -version 2>&1 | grep -q "17.0"; then
  echo "== 下载 Temurin JDK 17 =="
  curl -sL -o "$TC/jdk17.tar.gz" \
    "https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.21.1%2B2/OpenJDK17U-jdk_x64_linux_hotspot_17.0.21.1_2.tar.gz"
  tar xzf "$TC/jdk17.tar.gz" -C "$TC"
  mv "$TC"/jdk-17* "$TC/jdk"
  rm -f "$TC/jdk17.tar.gz"
fi
java -version 2>&1 | head -1

# 2) Android cmdline-tools + platform-36 + build-tools 36.0.0
SDK="$TC/android-sdk"
if [ ! -f "$SDK/platforms/android-36/android.jar" ]; then
  echo "== 下载 Android cmdline-tools =="
  curl -sL -o "$TC/cmdtools.zip" https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
  python3 -m zipfile -e "$TC/cmdtools.zip" "$SDK/"
  mkdir -p "$SDK/cmdline-tools/latest"
  mv "$SDK/cmdline-tools/bin" "$SDK/cmdline-tools/lib" "$SDK/cmdline-tools/NOTICE.txt" "$SDK/cmdline-tools/source.properties" "$SDK/cmdline-tools/latest/" 2>/dev/null || true
  chmod +x "$SDK/cmdline-tools/latest/bin/"*
  yes | "$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" --licenses >/dev/null
  "$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" "platforms;android-36" "build-tools;36.0.0"
fi

# 3) kotlinc 2.5.0（与 AM++ 模块内置 kotlin-stdlib 2.5.0 同版本）
if [ ! -x "$DEPS/kotlinc/kotlinc/bin/kotlinc" ]; then
  echo "== 下载 kotlinc 2.5.0 =="
  curl -sL -o "$DEPS/kotlin-compiler.zip" https://github.com/JetBrains/kotlin/releases/download/v2.5.0/kotlin-compiler-2.5.0.zip
  python3 -m zipfile -e "$DEPS/kotlin-compiler.zip" "$DEPS/kotlinc/"
fi

# 4) 依赖 jar：dexkit 2.2.0（与 AM++ 相同版本）、androidx.core、androidx.annotation
if [ ! -f "$DEPS/dexkit/classes.jar" ]; then
  curl -sL -o "$DEPS/dexkit.aar" https://repo1.maven.org/maven2/org/luckypray/dexkit/2.2.0/dexkit-2.2.0.aar
  python3 -m zipfile -e "$DEPS/dexkit.aar" "$DEPS/dexkit/"
fi
if [ ! -f "$DEPS/androidx-core/classes.jar" ]; then
  curl -sL -o "$DEPS/androidx-core.aar" https://dl.google.com/android/maven2/androidx/core/core/1.16.0/core-1.16.0.aar
  python3 -m zipfile -e "$DEPS/androidx-core.aar" "$DEPS/androidx-core/"
fi
if [ ! -f "$DEPS/androidx-annotation.jar" ]; then
  curl -sL -o "$DEPS/androidx-annotation.jar" \
    https://dl.google.com/android/maven2/androidx/annotation/annotation-jvm/1.8.1/annotation-jvm-1.8.1.jar
fi

# 5) AM++ SDK JAR（用上游 plugin-api 源码直接 javac，等价于 :plugin-api:exportSdk 产物）
if [ ! -f "$(dirname "$0")/lib/ampp-plugin-api-v2.jar" ]; then
  echo "== 编译 AM++ 插件 SDK JAR =="
  SRC=$(mktemp -d)
  git clone --depth 1 https://github.com/Zennmn/AM-plus-plus.git "$SRC/upstream" 2>/dev/null || true
  mkdir -p "$SRC/classes" "$(dirname "$0")/lib"
  ( cd "$SRC" && find "$SRC/upstream/plugin-api/src/main/java" -name "*.java" -exec cp {} . \; )
  javac -classpath "$SDK/platforms/android-36/android.jar" -d "$SRC/classes" "$SRC"/*.java
  ( cd "$SRC/classes" && jar cf "$(cd "$(dirname "$0")" && pwd)/lib/ampp-plugin-api-v2.jar" dev )
  rm -rf "$SRC"
fi

cat <<EOF

工具链就绪：
  JAVA_HOME=$TC/jdk
  ANDROID_JAR=$SDK/platforms/android-36/android.jar
  D8_JAR=$SDK/build-tools/36.0.0/lib/d8.jar
  KOTLINC=$DEPS/kotlinc/kotlinc/bin/kotlinc

运行 ./build-plugin.sh 即可产出 AM++-Ultrawide-Plugin-<版本>.zip
EOF
