#!/usr/bin/env bash
set -euo pipefail

usage() {
    echo "usage: $0 DEVICE_HOST:PORT [--pair PAIR_HOST:PORT] [--starter PATH]"
}

if [[ $# -lt 1 ]]; then
    usage >&2
    exit 2
fi

endpoint="$1"
shift
pair_endpoint=""
starter_path=""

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
    --starter|--start-script)
        [[ $# -ge 2 ]] || {
            echo "missing starter binary path" >&2
            exit 2
        }
        starter_path="$2"
        shift 2
        ;;
    *)
        echo "unknown option: $1" >&2
        usage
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
if [[ -n "$starter_path" ]]; then
    escaped_starter="${starter_path//\'/\'\\\'\'}"
    adb -s "$endpoint" shell "'$escaped_starter' --background --all"
else
    adb -s "$endpoint" shell 'p=$(pm path moe.shizuku.privileged.api | sed -n "1s/^package://p"); d=$(dirname "$p"); for b in "$d"/lib/*/libluoka_starter.so; do [ -x "$b" ] && exec "$b" --background --all; done; exit 2'
fi
echo "Canonical LibreLuoka start requested on $endpoint"
