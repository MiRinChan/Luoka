#!/usr/bin/env bash
set -euo pipefail

device="${1:-emulator-5556}"
abi="${2:-x86_64}"

server_log="/data/local/tmp/hybrid-manager-request.log"
local_log="/tmp/libreluoka-api37-smoke-logcat.txt"

repo_root="$(git rev-parse --show-toplevel)"
cd "$repo_root"

stop_hybrid_server() {
    adb -s "$device" shell '
for pid in $(pidof app_process 2>/dev/null); do
    cmdline="$(tr "\0" " " < "/proc/$pid/cmdline" 2>/dev/null || true)"
    case "$cmdline" in
        *LibreLuokaHybridServer*) kill "$pid" ;;
    esac
done
' || true
}

trap stop_hybrid_server EXIT

echo "device=$device"
echo "sdk=$(adb -s "$device" shell getprop ro.build.version.sdk | tr -d '\r')"
echo "fingerprint=$(adb -s "$device" shell getprop ro.build.fingerprint | tr -d '\r')"

stop_hybrid_server

adb -s "$device" shell "rm -f /data/local/tmp/libreluoka_grants_persist.txt /data/local/tmp/libreluoka_grants.txt '$server_log'"
adb -s "$device" logcat -c

adb -s "$device" install -r naruru/build/outputs/apk/debug/naruru-debug.apk
adb -s "$device" install -r testclient/build/outputs/apk/debug/testclient-debug.apk
adb -s "$device" push "build/server-${abi}/liblibreluoka_server_jni.so" /data/local/tmp/
adb -s "$device" push build/hybrid/classes.dex /data/local/tmp/libreluoka_hybrid.dex

adb -s "$device" shell monkey -p moe.shizuku.privileged.api 1 >/tmp/libreluoka-monkey-naruru.log
sleep 2
adb -s "$device" shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex app_process /system/bin io.github.libreluoka.server.LibreLuokaHybridServer io.github.libreluoka.testclient.shizuku > '$server_log' 2>&1 &"
sleep 8

adb -s "$device" shell cat "$server_log"
adb -s "$device" logcat -d -v time >"$local_log"

required_server_markers=(
    "decision=4 granted=false"
    "requestPermissionFromManager: uid="
    "requestCode=18"
)

for marker in "${required_server_markers[@]}"; do
    if ! adb -s "$device" shell cat "$server_log" | rg -Fq "$marker"; then
        echo "missing server marker: $marker" >&2
        exit 1
    fi
done

required_logcat_markers=(
    "ManagerProvider"
    "Permission request: pkg=io.github.libreluoka.testclient"
    "callerUid=2000"
    "PermissionDialogActivity"
)

for marker in "${required_logcat_markers[@]}"; do
    if ! rg -Fq "$marker" "$local_log"; then
        echo "missing logcat marker: $marker" >&2
        echo "logcat saved to $local_log" >&2
        exit 1
    fi
done

echo "API 37 manager request smoke passed"
