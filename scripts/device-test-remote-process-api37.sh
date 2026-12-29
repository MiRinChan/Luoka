#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 2 ]]; then
  echo "usage: $0 DEVICE ABI" >&2
  exit 2
fi
device="$1"
abi="$2"
source scripts/device-test-lib.sh
device_test_preflight "$device"
device_state_begin "$device"

authority="io.github.libreluoka.testclient.shizuku"
client_package="io.github.libreluoka.testclient"
manager_package="moe.shizuku.privileged.api"
server_log="/data/local/tmp/libreluoka-remote-process.log"
persist_file="/data/local/tmp/libreluoka_grants_persist.txt"
descendant_file="/data/local/tmp/libreluoka-remote-descendant.pid"
run_id=""

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

cleanup() {
  local status=$?
  local cleanup_failed=0
  trap - EXIT INT TERM
  stop_hybrid_server "$device" || { status=1; cleanup_failed=1; }
  adb -s "$device" shell rm -f "$descendant_file" || { status=1; cleanup_failed=1; }
  if ! device_state_restore 0 "$cleanup_failed" defer; then { status=1; cleanup_failed=1; }; fi
  device_state_finish_restore "$status" "$cleanup_failed" || status=1
  exit "$status"
}
trap cleanup EXIT INT TERM

manager() {
  adb -s "$device" shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex \
    app_process /system/bin io.github.libreluoka.server.LibreLuokaManager '$manager_package.shizuku' $*"
}

start_server() {
  stop_hybrid_server "$device"
  adb -s "$device" shell rm -f "$server_log"
  adb -s "$device" shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex \
    app_process /system/bin io.github.libreluoka.server.LibreLuokaHybridServer --authority='$authority' \
    --redeliver-ms=1000 >'$server_log' 2>&1 &"
  wait_for_device_marker "$device" "$server_log" "server running; pid=" 30
  wait_for_device_marker "$device" "$server_log" "sendBinder OK to $authority user=0" 30
}

wait_for_logcat() {
  local marker="$1" timeout="${2:-30}"
  for _ in $(seq 1 "$timeout"); do
    if adb -s "$device" logcat -d -v brief | tr -d '\r' | grep -F "$marker" >/dev/null; then
      return 0
    fi
    sleep 1
  done
  adb -s "$device" logcat -d -v brief >&2
  fail "missing logcat marker: $marker"
}

server_log_lines() {
  adb -s "$device" shell "wc -l < '$server_log'" 2>/dev/null \
    | tr -d '\r' | tr -d ' '
}

wait_for_server_log_after() {
  local marker="$1" before="$2" timeout="${3:-30}" count
  for _ in $(seq 1 "$timeout"); do
    count="$(adb -s "$device" shell cat "$server_log" 2>/dev/null | tr -d '\r' \
      | awk -v marker="$marker" -v before="$before" \
        'NR > before && index($0, marker) > 0 { count++ } END { print count + 0 }')"
    [[ "$count" -gt 0 ]] && return 0
    sleep 1
  done
  return 1
}

wait_for_descendant_pid() {
  local pid
  for _ in $(seq 1 20); do
    pid="$(adb -s "$device" shell cat "$descendant_file" 2>/dev/null | tr -d '\r\n')"
    if [[ "$pid" =~ ^[0-9]+$ ]]; then printf '%s\n' "$pid"; return 0; fi
    sleep 1
  done
  fail "descendant pid was not published"
}

latest_root_pid() {
  adb -s "$device" shell cat "$server_log" | tr -d '\r' \
    | sed -n 's/.*newProcess: OK pid=\([0-9][0-9]*\).*/\1/p' | tail -n 1
}

wait_for_pid_gone() {
  local pid="$1"
  for _ in $(seq 1 20); do
    if adb -s "$device" shell "test ! -d /proc/$pid"; then return 0; fi
    sleep 1
  done
  fail "pid remained alive: $pid"
}

wait_for_pids_gone() {
  local pid
  for pid in $1; do
    require_pid "$pid"
    # A zombie still has a proc entry until its parent reaps it.
    wait_for_pid_gone "$pid"
  done
}

require_pid() {
  [[ "$1" =~ ^[1-9][0-9]*$ ]] || fail "invalid process pid: $1"
}

launch_probe() {
  local mode="$1" path="${2:-}"
  run_id="$(date +%s%N)-$$"
  adb -s "$device" shell am force-stop "$client_package"
  adb -s "$device" shell rm -f "$descendant_file"
  if [[ -n "$path" ]]; then
    adb -s "$device" shell am start -W -n "$client_package/.MainActivity" \
      -e autotest "$mode" -e descendant-path "$path" -e probe-run "$run_id" >/dev/null
  else
    adb -s "$device" shell am start -W -n "$client_package/.MainActivity" \
      -e autotest "$mode" -e probe-run "$run_id" >/dev/null
  fi
}

[[ "$(adb -s "$device" shell getprop ro.build.version.sdk | tr -d '\r')" == 37 ]] \
  || fail "device is not API 37"
scripts/build-hybrid.sh "$abi"
gradle_cmd :naruru:assembleDebug :testclient:assembleDebug
device_state_snapshot_package "$device" "$manager_package"
device_state_snapshot_package "$device" "$client_package"
install_replace_or_reinstall "$device" "$manager_package" \
  naruru/build/outputs/apk/debug/naruru-debug.apk
install_replace_or_reinstall "$device" "$client_package" \
  testclient/build/outputs/apk/debug/testclient-debug.apk
adb -s "$device" push "build/server-$abi/liblibreluoka_server_jni.so" \
  /data/local/tmp/liblibreluoka_server_jni.so >/dev/null
adb -s "$device" push "build/server-$abi/libreluoka_process_launcher" \
  /data/local/tmp/libreluoka_process_launcher >/dev/null
adb -s "$device" push build/hybrid/classes.dex \
  /data/local/tmp/libreluoka_hybrid.dex >/dev/null
adb -s "$device" shell chmod 0444 /data/local/tmp/liblibreluoka_server_jni.so \
  /data/local/tmp/libreluoka_hybrid.dex
adb -s "$device" shell chmod 0555 /data/local/tmp/libreluoka_process_launcher
adb -s "$device" shell monkey -p "$manager_package" 1 >/dev/null
client_uid="$(package_uid_for_user "$device" 0 "$client_package")"
[[ -n "$client_uid" ]] || fail "cannot resolve client uid"
client_digest="$(apk_signing_digest testclient/build/outputs/apk/debug/testclient-debug.apk)"
[[ -n "$client_digest" ]] || fail "cannot resolve client signing digest"
adb -s "$device" shell "printf '%s\\n' \
  'v2 allow 0 $client_uid shell $client_package $client_digest' > '$persist_file'"
start_server

server_pid="$(adb -s "$device" shell cat "$server_log" | tr -d '\r' \
  | sed -n 's/.*server running; pid=\([0-9][0-9]*\).*/\1/p' | tail -n1)"
require_pid "$server_pid"
stress_fd_before="$(adb -s "$device" shell "ls -1 /proc/$server_pid/fd 2>/dev/null" \
  | wc -l | tr -d ' ')"
stress_threads_before="$(adb -s "$device" shell \
  "ls -1 /proc/$server_pid/task/ 2>/dev/null" | wc -l | tr -d ' ')"
stress_spools_before="$(adb -s "$device" shell \
  "find /data/local/tmp -maxdepth 1 -name 'libreluoka-process-*.bin' 2>/dev/null" \
  | wc -l | tr -d ' ')"

launch_probe remote-process-stress
wait_for_logcat "REMOTE_PROCESS_STRESS PASS count=1000 run=$run_id" 240
adb -s "$device" logcat -d -s LibreLuokaClient:I '*:S' | grep -F "REMOTE_PROCESS_LONG_LIVED PASS"
sleep 2
stress_natural_count=0
stress_tracked=""
stress_fd_after=""
stress_threads_after=""
stress_spools_after=""
stress_launchers=""
for _ in $(seq 1 240); do
  stress_natural_count="$(adb -s "$device" shell cat "$server_log" | tr -d '\r' \
    | grep -Fc 'remote process cleanup reason=natural' || true)"
  stress_tracked="$(adb -s "$device" shell cat "$server_log" | tr -d '\r' \
    | sed -n 's/.*remote process cleanup reason=natural pid=[0-9]* tracked=\([0-9]*\).*/\1/p' \
    | tail -n1)"
  stress_fd_after="$(adb -s "$device" shell "ls -1 /proc/$server_pid/fd 2>/dev/null" \
    | wc -l | tr -d ' ')"
  stress_threads_after="$(adb -s "$device" shell \
    "ls -1 /proc/$server_pid/task/ 2>/dev/null" | wc -l | tr -d ' ')"
  stress_spools_after="$(adb -s "$device" shell \
    "find /data/local/tmp -maxdepth 1 -name 'libreluoka-process-*.bin' 2>/dev/null" \
    | wc -l | tr -d ' ')"
  stress_launchers="$(adb -s "$device" shell ps -A 2>/dev/null \
    | grep -Fc 'libreluoka_process_launcher' || true)"
  [[ "$stress_natural_count" -ge 1001 && "$stress_tracked" == 0 ]] && break
  sleep 0.5
done
[[ "$stress_natural_count" -ge 1001 && "$stress_tracked" == 0 ]] \
  || fail "stress processes did not leave the owner map empty (natural=$stress_natural_count tracked=${stress_tracked:-missing} fd=${stress_fd_before}:${stress_fd_after} threads=${stress_threads_before}:${stress_threads_after} spools=${stress_spools_before}:${stress_spools_after} launchers=${stress_launchers:-missing})"
[[ "$stress_fd_after" -le $((stress_fd_before + 8)) ]] \
  || fail "server FD count grew from $stress_fd_before to $stress_fd_after"
[[ "$stress_threads_after" -le $((stress_threads_before + 16)) ]] \
  || fail "server thread count grew from $stress_threads_before to $stress_threads_after"
[[ "$stress_spools_after" == "$stress_spools_before" ]] \
  || fail "RemoteProcess created a temporary output spool"
[[ "$stress_launchers" -eq 0 ]] || fail "short process launchers remained alive"
echo "REMOTE_PROCESS_STRESS PASS fd=$stress_fd_before:$stress_fd_after threads=$stress_threads_before:$stress_threads_after"

launch_probe remote-process-concurrent
for _ in $(seq 1 40); do
  result="$(adb -s "$device" logcat -d -s LibreLuokaClient:I '*:S' |
    awk -v id="run=$run_id" '/REMOTE_PROCESS_CONCURRENT/ && index($0,id) {print}')"
  if [[ "$result" == *"FAIL"* ]]; then
    adb -s "$device" logcat -d -s LibreLuokaClient:I '*:S' | tail -30 >&2
    fail "$result"
  fi
  [[ "$result" == *"REMOTE_PROCESS_CONCURRENT PASS count=32 "* ]] && break
  sleep 1
done
[[ "$result" == *"REMOTE_PROCESS_CONCURRENT PASS count=32 "* ]] || fail "concurrent waits hung"
echo "$result"
summary="$(manager diagnostics | awk '/^server pid=/ && !seen++ {print}' | tr -d '\r')"
[[ "$summary" =~ processWaits=0[[:space:]]peakProcessWaits=([0-9]+) ]] ||
  fail "wait accounting did not drain: $summary"
(( BASH_REMATCH[1] >= 33 )) || fail "waits did not overlap the control call: $summary"
echo "$summary"

launch_probe remote-process-immediate
wait_for_logcat "REMOTE_PROCESS_IMMEDIATE_CALLBACK PASS run=$run_id"
echo "REMOTE_PROCESS_IMMEDIATE_CALLBACK PASS"

launch_probe remote-process-lifecycle
wait_for_logcat "REMOTE_PROCESS_EXIT_VALUE PASS run=$run_id"
wait_for_logcat "REMOTE_PROCESS_INTERNAL_TARGET PASS run=$run_id"
wait_for_logcat "REMOTE_PROCESS_STDIN_EOF PASS run=$run_id"
wait_for_logcat "REMOTE_PROCESS_BACKPRESSURE PASS run=$run_id"
wait_for_logcat "REMOTE_PROCESS_HELD_STDIN PASS run=$run_id"
wait_for_logcat "REMOTE_PROCESS_FULL_OUTPUT PASS run=$run_id"
wait_for_device_marker "$device" "$server_log" "remote process cleanup reason=natural" 20
echo "REMOTE_PROCESS_STDIN_EOF PASS"
echo "REMOTE_PROCESS_BACKPRESSURE PASS"
echo "REMOTE_PROCESS_HELD_STDIN PASS"
echo "REMOTE_PROCESS_FULL_OUTPUT PASS"

launch_probe remote-process-fast-fork "$descendant_file"
wait_for_logcat "REMOTE_PROCESS_FAST_FORK PASS run=$run_id"
fast_fork_pids="$(adb -s "$device" shell cat "$descendant_file" | tr -d '\r\n')"
[[ -n "$fast_fork_pids" ]] || fail "fast fork pids were not published"
wait_for_pids_gone "$fast_fork_pids"
echo "REMOTE_PROCESS_FAST_FORK PASS"

natural_fd_before="$(adb -s "$device" shell "ls -1 /proc/$server_pid/fd 2>/dev/null" \
  | wc -l | tr -d ' ')"
launch_probe remote-process-natural "$descendant_file"
natural_descendant="$(wait_for_descendant_pid)"
natural_root="$(latest_root_pid)"
require_pid "$natural_root"
require_pid "$natural_descendant"
wait_for_logcat "REMOTE_PROCESS_NATURAL_ROOT_EXIT PASS run=$run_id"
wait_for_device_marker "$device" "$server_log" \
  "remote process cleanup reason=natural pid=$natural_root tracked=0 completed=1" 20
wait_for_pid_gone "$natural_descendant"
natural_fd_held="$(adb -s "$device" shell "ls -1 /proc/$server_pid/fd 2>/dev/null" \
  | wc -l | tr -d ' ')"
[[ "$natural_fd_held" -ge $((natural_fd_before + 2)) ]] \
  || fail "completed output endpoints were not retained ($natural_fd_before:$natural_fd_held)"
natural_owner_log_before="$(server_log_lines)"
adb -s "$device" shell am force-stop "$client_package"
wait_for_server_log_after \
  "remote process cleanup reason=owner" "$natural_owner_log_before" 20 \
  || fail "owner death did not clean the completed endpoint"
wait_for_server_log_after "tracked=0 completed=0" "$natural_owner_log_before" 20 \
  || fail "completed endpoint remained registered after owner death"
natural_fd_after="$(adb -s "$device" shell "ls -1 /proc/$server_pid/fd 2>/dev/null" \
  | wc -l | tr -d ' ')"
[[ "$natural_fd_after" -le $((natural_fd_before + 2)) ]] \
  || fail "completed endpoint FDs remained after owner death ($natural_fd_before:$natural_fd_after)"
echo "REMOTE_PROCESS_PID PASS"
echo "REMOTE_PROCESS_NATURAL_EXIT PASS"
echo "REMOTE_PROCESS_COMPLETED_OWNER_CLEANUP PASS fd=$natural_fd_before:$natural_fd_held:$natural_fd_after"

launch_probe remote-process-owner "$descendant_file"
wait_for_logcat "REMOTE_PROCESS_OWNER_READY PASS run=$run_id"
owner_root="$(latest_root_pid)"
owner_descendant="$(wait_for_descendant_pid)"
require_pid "$owner_root"
require_pid "$owner_descendant"
adb -s "$device" shell am force-stop "$client_package"
wait_for_pid_gone "$owner_root"
wait_for_pid_gone "$owner_descendant"
wait_for_device_marker "$device" "$server_log" "remote process cleanup reason=owner" 20
echo "REMOTE_PROCESS_OWNER_CLEANUP PASS"
echo "REMOTE_PROCESS_DESCENDANT_CLEANUP PASS"

launch_probe remote-process-destroy "$descendant_file"
destroy_descendant="$(wait_for_descendant_pid)"
destroy_root="$(latest_root_pid)"
require_pid "$destroy_root"
require_pid "$destroy_descendant"
wait_for_logcat "REMOTE_PROCESS_DESTROY PASS run=$run_id"
wait_for_pid_gone "$destroy_root"
wait_for_pid_gone "$destroy_descendant"
echo "REMOTE_PROCESS_DESTROY PASS"

manager grant "$client_uid" >/dev/null
launch_probe remote-process-owner "$descendant_file"
wait_for_logcat "REMOTE_PROCESS_OWNER_READY PASS run=$run_id"
revoke_root="$(latest_root_pid)"
revoke_descendant="$(wait_for_descendant_pid)"
require_pid "$revoke_root"
require_pid "$revoke_descendant"
manager deny "$client_uid" >/dev/null
wait_for_pid_gone "$revoke_root"
wait_for_pid_gone "$revoke_descendant"
echo "REMOTE_PROCESS_REVOKE PASS"

manager grant "$client_uid" >/dev/null
launch_probe remote-process-owner "$descendant_file"
wait_for_logcat "REMOTE_PROCESS_OWNER_READY PASS run=$run_id"
exit_root="$(latest_root_pid)"
exit_descendant="$(wait_for_descendant_pid)"
require_pid "$exit_root"
require_pid "$exit_descendant"
manager exit >/dev/null
wait_for_pid_gone "$exit_root"
wait_for_pid_gone "$exit_descendant"
echo "REMOTE_PROCESS_SERVER_EXIT PASS"
