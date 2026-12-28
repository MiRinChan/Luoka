#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
    echo "usage: $0 PROCESS_LAUNCHER" >&2
    exit 2
fi
launcher="$1"
[[ -x "$launcher" ]] || { echo "process launcher is not executable: $launcher" >&2; exit 1; }

tmp_dir="$(mktemp -d)"
cleanup() {
    local status=$?
    trap - EXIT INT TERM
    [[ -z "${monitor_pid:-}" ]] || kill "$monitor_pid" 2>/dev/null || true
    rm -rf "$tmp_dir"
    exit "$status"
}
trap cleanup EXIT INT TERM

"$launcher" sh -c 'printf "stdout:%s\n" "$1"; printf "stderr:%s\n" "$1" >&2' \
    sh 'a b;$(not-expanded)' >"$tmp_dir/out" 2>"$tmp_dir/err"
[[ "$(sed -n '1p' "$tmp_dir/err")" =~ ^LIBRELUOKA_PROCESS_GROUP\ [1-9][0-9]*$ ]]
grep -Fx 'stdout:a b;$(not-expanded)' "$tmp_dir/out" >/dev/null
grep -Fx 'stderr:a b;$(not-expanded)' "$tmp_dir/err" >/dev/null

set +e
"$launcher" sh -c 'exit 7' 2>"$tmp_dir/status-err"
exit_status=$?
set -e
[[ "$exit_status" -eq 7 ]]

pid_file="$tmp_dir/children"
"$launcher" sh -c '
    pids=""
    index=0
    while [ "$index" -lt 32 ]; do
        sleep 30 &
        pids="$pids $!"
        index=$((index + 1))
    done
    printf "%s\n" "$pids" > "$1"
' sh "$pid_file" 2>"$tmp_dir/fork-err"

for pid in $(cat "$pid_file"); do
    [[ ! -d "/proc/$pid" ]] || { echo "forked child was not reaped: $pid" >&2; exit 1; }
done

held_pid_file="$tmp_dir/held-child"
"$launcher" sh -c 'sleep 30 & printf "%s\n" "$!" > "$1"; wait' \
    sh "$held_pid_file" 2>"$tmp_dir/held-err" &
monitor_pid=$!
for attempt in $(seq 1 100); do
    [[ -s "$held_pid_file" ]] && break
    sleep 0.02
done
[[ -s "$held_pid_file" ]]
held_pid="$(cat "$held_pid_file")"
kill -TERM "$monitor_pid"
wait "$monitor_pid" || true
monitor_pid=""
for attempt in $(seq 1 100); do
    if [[ ! -r "/proc/$held_pid/stat" ]] || [[ "$(awk '{print $3}' "/proc/$held_pid/stat")" == Z ]]; then
        break
    fi
    sleep 0.02
done
[[ ! -r "/proc/$held_pid/stat" ]] || [[ "$(awk '{print $3}' "/proc/$held_pid/stat")" == Z ]]

echo "process launcher tests passed"
