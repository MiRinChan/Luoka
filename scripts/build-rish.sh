#!/usr/bin/env bash
set -euo pipefail

ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
NDK="$ANDROID_HOME/ndk/29.0.14206865"
TOOLCHAIN="$NDK/build/cmake/android.toolchain.cmake"
LLVM_BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
CMAKE_BIN="$ANDROID_HOME/cmake/3.22.1/bin/cmake"
JAR="$ANDROID_HOME/platforms/android-37.0/android.jar"
D8="$ANDROID_HOME/build-tools/37.0.0/d8"
if (($# == 0)); then
    RISH_ABIS=(x86_64)
else
    RISH_ABIS=()
    for arg in "$@"; do
        case "$arg" in
            all) RISH_ABIS+=(arm64-v8a x86_64) ;;
            arm64-v8a|x86_64) RISH_ABIS+=("$arg") ;;
            *)
                echo "usage: $0 [arm64-v8a|x86_64|all]..." >&2
                exit 2
                ;;
        esac
    done
fi

repo_root="$(git rev-parse --show-toplevel)"
cd "$repo_root"

for rish_abi in "${RISH_ABIS[@]}"; do
    build_dir="build/rish-$rish_abi"
    "$CMAKE_BIN" -S src/rish/native -B "$build_dir" -G Ninja \
        -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN" \
        -DCMAKE_BUILD_TYPE=Release \
        -DANDROID_ABI="$rish_abi" \
        -DANDROID_PLATFORM=android-24
    "$CMAKE_BIN" --build "$build_dir"
done

java_out=build/rish-java
rm -rf "$java_out"
mkdir -p "$java_out/classes" "$java_out/dex"
mapfile -d '' -t java_sources < <(find src/rish/java -name '*.java' -print0)
# Include BinderContainer so RishMain can deserialize getBinder replies from RishProvider.
java_sources+=("src/server/java/moe/shizuku/api/BinderContainer.java")
javac --release 11 -Xlint:all -Werror -cp "$JAR" -d "$java_out/classes" "${java_sources[@]}"
find "$java_out/classes" -name '*.class' -print0 \
    | xargs -0 bash "$D8" --min-api 24 --output "$java_out/dex"

# Package classes.dex and every built ABI native library into build/rish/rish_shizuku.dex.
bundle_out=build/rish
stage_dir="$bundle_out/stage"
rm -rf "$bundle_out"
mkdir -p "$stage_dir"
cp "$java_out/dex/classes.dex" "$stage_dir/classes.dex"
for rish_abi in "${RISH_ABIS[@]}"; do
    mkdir -p "$stage_dir/lib/$rish_abi"
    staged_lib="$stage_dir/lib/$rish_abi/liblibreluoka_rish.so"
    cp "build/rish-$rish_abi/liblibreluoka_rish.so" "$staged_lib"
    "$LLVM_BIN/llvm-strip" --strip-unneeded "$staged_lib"
done
python3 - "$stage_dir" "$bundle_out/rish_shizuku.dex" <<'PY'
from pathlib import Path
import sys
import zipfile

stage = Path(sys.argv[1])
with zipfile.ZipFile(sys.argv[2], "w") as zf:
    def add(arcname, compression):
        info = zipfile.ZipInfo(arcname, date_time=(1981, 1, 1, 0, 0, 0))
        info.create_system = 3
        info.external_attr = 0o100644 << 16
        info.compress_type = compression
        zf.writestr(info, (stage / arcname).read_bytes())

    # ART maps classes.dex directly.
    add("classes.dex", zipfile.ZIP_STORED)
    for abi in sorted((stage / "lib").iterdir()):
        add(f"lib/{abi.name}/liblibreluoka_rish.so", zipfile.ZIP_DEFLATED)
PY
rm -rf "$stage_dir"

python3 scripts/check-dex-min-api.py \
    --min-api 24 \
    --dexdump "$ANDROID_HOME/build-tools/37.0.0/dexdump" \
    --api-versions "$ANDROID_HOME/platforms/android-37.0/data/api-versions.xml" \
    "$bundle_out/rish_shizuku.dex"

echo "Built rish bundle: $bundle_out/rish_shizuku.dex"
echo "Built rish DEX: $java_out/dex/classes.dex"
for rish_abi in "${RISH_ABIS[@]}"; do
    echo "Built rish native: build/rish-$rish_abi/liblibreluoka_rish.so"
done
