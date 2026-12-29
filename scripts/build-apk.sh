#!/usr/bin/env bash
set -euo pipefail

export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"
export ANDROID_USER_HOME="${ANDROID_USER_HOME:-$PWD/build/android-user-home}"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$PWD/build/gradle-home}"
mkdir -p "$ANDROID_USER_HOME" "$GRADLE_USER_HOME"

# Default to debug; pass "release" to build release APKs
variant="${1:-debug}"
case "$variant" in
    debug|release) ;;
    *) echo "Usage: $0 [debug|release]" >&2; exit 1 ;;
esac

if [[ "$variant" == release ]]; then
    abis="arm64-v8a,x86_64"
    ./gradlew --no-daemon -Pluoka.abis="$abis" assembleAllRelease
else
    abis="${LUOKA_ABIS:-x86_64}"
    ./gradlew -Pluoka.abis="$abis" assembleAllDebug
fi

IFS=',' read -r -a raw_abis <<< "$abis"
configured_abis=()
for raw_abi in "${raw_abis[@]}"; do
    trimmed_abi="${raw_abi#"${raw_abi%%[![:space:]]*}"}"
    trimmed_abi="${trimmed_abi%"${trimmed_abi##*[![:space:]]}"}"
    if [[ -n "$trimmed_abi" ]]; then
        configured_abis+=("$trimmed_abi")
    fi
done
if ((${#configured_abis[@]} == 0)); then
    echo "No ABIs configured for $variant build" >&2
    exit 1
fi
abis_csv="$(IFS=,; echo "${configured_abis[*]}")"

product_apk="naruru/build/outputs/apk/${variant}/naruru-${variant}.apk"
apksigner="$ANDROID_HOME/build-tools/37.0.0/apksigner"
aapt2="$ANDROID_HOME/build-tools/37.0.0/aapt2"
check_dir="$(mktemp -d "${TMPDIR:-/tmp}/libreluoka-${variant}-check.XXXXXX")"
trap 'rm -rf -- "$check_dir"' EXIT
if [[ ! -f "$product_apk" ]]; then
    echo "Signed product APK missing: $product_apk" >&2
    exit 1
fi
bash "$apksigner" verify --verbose "$product_apk"

apk_entries="$check_dir/entries.txt"
unzip -Z1 "$product_apk" > "$apk_entries"
for abi in "${configured_abis[@]}"; do
    if ! grep -Fqx "lib/${abi}/libluoka_py.so" "$apk_entries"; then
        echo "APK missing required entry: lib/${abi}/libluoka_py.so" >&2
        exit 1
    fi
    if ! grep -Fqx "lib/${abi}/libluoka_starter.so" "$apk_entries"; then
        echo "APK missing required entry: lib/${abi}/libluoka_starter.so" >&2
        exit 1
    fi
done
if grep -Fqx "assets/start.sh" "$apk_entries"; then
    echo "APK must not bundle deprecated assets/start.sh" >&2
    exit 1
fi
for required in "assets/builtin_scripts/index.json" "assets/builtin_scripts/rish.zip" \
     "assets/libreluoka_hybrid.dex"; do
    if ! grep -Fqx "$required" "$apk_entries"; then
        echo "APK missing required entry: $required" >&2
        exit 1
    fi
done

python3 - "$product_apk" "$abis_csv" <<'PY'
import hashlib
import io
import json
import sys
import zipfile

with zipfile.ZipFile(sys.argv[1]) as apk:
    for name, source in {
        'GPL-3.0': 'LICENSE',
        'PocketPy': 'third_party/pocketpy/LICENSE',
        'Shizuku-API': 'naruru/src/main/assets/licenses/Shizuku-API.txt',
        'BoringSSL': 'naruru/src/main/assets/licenses/BoringSSL.txt',
    }.items():
        with open(source, 'rb') as license_file:
            if apk.read(f'assets/licenses/{name}.txt') != license_file.read():
                sys.exit(f'Incorrect license in APK: {name}')
    index = json.loads(apk.read("assets/builtin_scripts/index.json"))
    data = apk.read("assets/builtin_scripts/rish.zip")
if not isinstance(index, list):
    sys.exit("Expected a list in builtin_scripts/index.json")
records = [item for item in index if isinstance(item, dict)
           and item.get("id") == "io.github.libreluoka.rish"]
if len(records) != 1:
    sys.exit("Expected one built-in rish record")
record = records[0]
if (record.get("asset") != "rish.zip" or not isinstance(record.get("version"), str)
        or not record["version"].strip()
        or record.get("sha256") != hashlib.sha256(data).hexdigest()):
    sys.exit("Invalid built-in rish metadata or SHA-256")

if len(data) > 1024 * 1024:
    sys.exit("Built-in rish.zip exceeds 1 MiB")
with zipfile.ZipFile(io.BytesIO(data)) as script:
    if len(script.infolist()) > 128:
        sys.exit("Built-in rish.zip exceeds 128 entries")
    total = 0
    for entry in script.infolist():
        if entry.is_dir():
            continue
        with script.open(entry) as source:
            size = len(source.read(4 * 1024 * 1024 - total + 1))
        total += size
        if total > 4 * 1024 * 1024:
            sys.exit("Unpacked rish.zip exceeds 4 MiB")
        if entry.filename.endswith(".py") and size > 2 * 1024 * 1024:
            sys.exit(f"Python source exceeds 2 MiB: {entry.filename}")
    manifest = json.loads(script.read("manifest.json"))
    if any(manifest.get(key) != record[key] for key in ("id", "version")):
        sys.exit("Built-in rish manifest differs from index")
    script.read("main.py")
    payload = script.read("assets/rish_shizuku.dex")
with zipfile.ZipFile(io.BytesIO(payload)) as bundle:
    if bundle.getinfo("classes.dex").compress_type != zipfile.ZIP_STORED:
        sys.exit("rish classes.dex must be stored uncompressed")
    expected_abis = [abi for abi in sys.argv[2].split(",") if abi]
    for abi in expected_abis:
        bundle.getinfo(f"lib/{abi}/liblibreluoka_rish.so")
    if bundle.testzip() is not None:
        sys.exit("Corrupt rish bundle")
print("Verified built-in rish index, manifest, DEX and configured ABIs")
PY

if [[ "$variant" == "release" ]]; then
    # Verify all required ABI payloads and shared runtime assets are packaged.
    required_entries=()
    for abi in "${configured_abis[@]}"; do
        required_entries+=(
            "lib/${abi}/libnaruru.so"
            "assets/server/${abi}/liblibreluoka_server_jni.so"
            "assets/server/${abi}/libreluoka_process_launcher"
        )
    done
    for entry in "${required_entries[@]}"; do
        if ! grep -Fqx "$entry" "$apk_entries"; then
            echo "Release APK missing required entry: $entry" >&2
            exit 1
        fi
    done

    # Verify the release manifest is non-debuggable and excludes debug-only test hooks.
    manifest_tree="$check_dir/manifest.xmltree"
    "$aapt2" dump xmltree "$product_apk" --file AndroidManifest.xml > "$manifest_tree"
    if grep -Eq 'android:debuggable\([^)]*\)=\(type 0x12\)0xffffffff|android:debuggable.*=true' "$manifest_tree"; then
        echo "Release APK manifest must not be debuggable" >&2
        exit 1
    fi
    for forbidden in \
        "io.github.libreluoka.testclient" \
        "RishExportTestActivity"; do
        if grep -Fq "$forbidden" "$manifest_tree"; then
            echo "Release APK manifest leaked debug-only entry: $forbidden" >&2
            exit 1
        fi
    done
    echo "Release APK verification passed: $product_apk"
fi
