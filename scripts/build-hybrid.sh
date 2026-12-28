#!/usr/bin/env bash
# Build the hybrid server Java DEX and native artifacts (JNI .so + process launcher).
# Usage: nix develop -c scripts/build-hybrid.sh [abi...|all]   (default abi: x86_64)
set -euo pipefail

ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
NDK="$ANDROID_HOME/ndk/29.0.14206865"
TOOLCHAIN="$NDK/build/cmake/android.toolchain.cmake"
CMAKE_BIN="$ANDROID_HOME/cmake/3.22.1/bin/cmake"
JAR="$ANDROID_HOME/platforms/android-37.0/android.jar"
D8="$ANDROID_HOME/build-tools/37.0.0/d8"
OUT="build/hybrid"

if (($# == 0)); then
    SERVER_ABIS=(x86_64)
else
    SERVER_ABIS=()
    for arg in "$@"; do
        case "$arg" in
            all)
                SERVER_ABIS+=(arm64-v8a x86_64)
                ;;
            arm64-v8a|x86_64)
                SERVER_ABIS+=("$arg")
                ;;
            *)
                echo "Usage: $0 [arm64-v8a|x86_64|all]..." >&2
                exit 1
                ;;
        esac
    done
fi

repo_root="$(git rev-parse --show-toplevel)"
cd "$repo_root"

# Build every requested native server artifact before producing the shared DEX.
for server_abi in "${SERVER_ABIS[@]}"; do
    build_dir="build/server-${server_abi}"
    mkdir -p "$build_dir"
    "$CMAKE_BIN" -S src/server -B "$build_dir" -G Ninja \
        -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN" \
        -DANDROID_ABI="$server_abi" \
        -DANDROID_PLATFORM=android-35 \
        -DCORE_INCLUDE_DIR="$(pwd)/src/core/include"
    "$CMAKE_BIN" --build "$build_dir"
done

# Build Java
rm -rf "$OUT"
mkdir -p "$OUT"
find src/server/java -name "*.java" | xargs javac --release 11 -cp "$JAR" -d "$OUT"
# The server uses framework APIs introduced after API 30; keep the DEX
# minimum API aligned with the supported product floor until API 30 shims exist.
SERVER_MIN_API=36
find "$OUT" -name "*.class" | xargs bash "$D8" --min-api "$SERVER_MIN_API" --output "$OUT"
scripts/check-remote-process-dex.sh "$OUT/classes.dex"

echo ""
echo "Built:"
for server_abi in "${SERVER_ABIS[@]}"; do
    echo "  Native:  build/server-${server_abi}/liblibreluoka_server_jni.so"
    echo "  Launcher: build/server-${server_abi}/libreluoka_process_launcher"
done
echo "  Dex:     $OUT/classes.dex"
echo ""
echo "Deploy + run:"
echo "  adb push build/server-<abi>/liblibreluoka_server_jni.so /data/local/tmp/"
echo "  adb push build/server-<abi>/libreluoka_process_launcher /data/local/tmp/"
echo "  adb push $OUT/classes.dex /data/local/tmp/libreluoka_hybrid.dex"
echo "  adb shell \"CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex app_process /system/bin io.github.libreluoka.server.LibreLuokaHybridServer\""
