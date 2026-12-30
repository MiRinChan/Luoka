#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
    echo "usage: $0 CLASSES_DEX" >&2
    exit 2
fi
dex="$1"
ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
dexdump="$ANDROID_HOME/build-tools/37.0.0/dexdump"
api_versions="$ANDROID_HOME/platforms/android-37.2/data/api-versions.xml"
[[ -x "$dexdump" ]] || { echo "dexdump is unavailable: $dexdump" >&2; exit 1; }
[[ -f "$dex" ]] || { echo "dex is unavailable: $dex" >&2; exit 1; }
[[ -f "$api_versions" ]] || { echo "API 37 signatures are unavailable" >&2; exit 1; }

dump="$(mktemp)"
trap 'rm -f "$dump"' EXIT
"$dexdump" -d "$dex" >"$dump"
if rg -n 'Ljava/lang/ProcessHandle;|Ljava/lang/Process;\.pid:\(\)J|\.descendants:|ProcessTree' \
    "$dump"; then
    echo "remote process dex contains a process API unavailable on API 24" >&2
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
# Android 37.2 added Process.pid(). Keep rejecting it in the API 24 DEX above.
if rg -F '<class name="java/lang/ProcessHandle"' "$api_versions" >/dev/null \
    || ! rg -F '<method name="pid()J" since="37.2"' "$api_versions" >/dev/null; then
    echo "unexpected process API signatures for Android 37.2" >&2
    exit 1
fi

python3 "$(dirname "$0")/check-dex-min-api.py" \
    --min-api 24 \
    --dexdump "$dexdump" \
    --api-versions "$api_versions" \
    "$dex"

echo "remote process dex API check passed"