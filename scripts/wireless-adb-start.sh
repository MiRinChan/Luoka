#!/usr/bin/env bash
set -euo pipefail

usage() {
    echo "usage: $0 DEVICE_HOST:PORT [--pair PAIR_HOST:PORT] [--start-script PATH]"
}

if [[ $# -lt 1 ]]; then
    usage >&2
    exit 2
fi

endpoint="$1"
shift
pair_endpoint=""
start_script="/storage/emulated/0/Android/data/moe.shizuku.privileged.api/files/start.sh"

while [[ $# -gt 0 ]]; do
    case "$1" in
    --pair)
        [[ $# -ge 2 ]] || {
            echo "missing pairing endpoint" >&2
            exit 2
        }
        pair_endpoint="$2"
        shift 2
        ;;
    --start-script)
        [[ $# -ge 2 ]] || {
            echo "missing start script path" >&2
            exit 2
        }
        start_script="$2"
        shift 2
        ;;
    *)
        echo "unknown option: $1" >&2
        usage >&2
        exit 2
        ;;
    esac
done

if [[ ! "$endpoint" =~ ^[^:]+:[0-9]+$ || (-n "$pair_endpoint" && ! "$pair_endpoint" =~ ^[^:]+:[0-9]+$) ]]; then
    echo "wireless adb endpoints must use HOST:PORT" >&2
    exit 2
fi

if [[ -n "$pair_endpoint" ]]; then
    echo "Pairing with $pair_endpoint; enter the six-digit pairing code when prompted."
    adb pair "$pair_endpoint"
fi

adb connect "$endpoint"
if ! adb -s "$endpoint" get-state | grep -Fxq device; then
    echo "wireless adb device is not ready: $endpoint" >&2
    exit 1
fi

sdk="$(adb -s "$endpoint" shell getprop ro.build.version.sdk | tr -d '\r')"
[[ "$sdk" =~ ^[0-9]+$ ]] || {
    echo "unable to read device API level" >&2
    exit 1
}

echo "Connected wireless adb device=$endpoint api=$sdk"
adb -s "$endpoint" shell "sh '$start_script' --background --all"
echo "Canonical LibreLuoka start requested on $endpoint"
