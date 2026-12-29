#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
    echo "usage: $0 CLASSES_DEX" >&2
    exit 2
fi
dex="$1"
ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
dexdump="$ANDROID_HOME/build-tools/37.0.0/dexdump"
api_versions="$ANDROID_HOME/platforms/android-37.0/data/api-versions.xml"
[[ -x "$dexdump" ]] || { echo "dexdump is unavailable: $dexdump" >&2; exit 1; }
[[ -f "$dex" ]] || { echo "dex is unavailable: $dex" >&2; exit 1; }
[[ -f "$api_versions" ]] || { echo "API 37 signatures are unavailable" >&2; exit 1; }

dump="$(mktemp)"
trap 'rm -f "$dump"' EXIT
"$dexdump" -d "$dex" >"$dump"
if rg -n 'Ljava/lang/ProcessHandle;|Ljava/lang/Process;\.pid:\(\)J|\.descendants:|ProcessTree' \
    "$dump"; then
    echo "remote process dex contains a host-JDK-only process API" >&2
    exit 1
fi
rg -F 'Lio/github/libreluoka/server/ProcessGroup;.start:' "$dump" >/dev/null
rg -F 'Lio/github/libreluoka/server/ProcessGroup;.nativelyTerminateProcessGroup:' "$dump" >/dev/null
for method in \
    'destroy()V' \
    'destroyForcibly()Ljava/lang/Process;' \
    'exitValue()I' \
    'isAlive()Z' \
    'waitFor()I' \
    'waitFor(JLjava/util/concurrent/TimeUnit;)Z'; do
    rg -F "<method name=\"$method\"" "$api_versions" >/dev/null
done
if rg -F '<class name="java/lang/ProcessHandle"' "$api_versions" >/dev/null \
    || rg -F '<method name="pid()J"' "$api_versions" >/dev/null; then
    echo "unexpected host process API in Android API 37 signatures" >&2
    exit 1
fi

python3 "$(dirname "$0")/check-dex-min-api.py" \
    --min-api 24 \
    --dexdump "$dexdump" \
    --api-versions "$api_versions" \
    "$dex"

echo "remote process dex API check passed"