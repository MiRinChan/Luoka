#!/usr/bin/env bash
set -euo pipefail
trap 'echo "FAIL: line $LINENO: $BASH_COMMAND" >&2' ERR

if [[ $# -ne 2 ]]; then
  echo "usage: $0 DEVICE ABI" >&2
  exit 2
fi

device="$1"
abi="$2"
source scripts/device-test-lib.sh
device_test_preflight "$device"

manager_package=moe.shizuku.privileged.api
pid_file="/data/local/tmp/libreluoka_server.pid"
lock_dir="/data/local/tmp/libreluoka_server.lock"
work_dir="build/start-api37-$(date -u +%Y%m%dT%H%M%SZ)"
original_adbd_uid=""
server_pid=""

mkdir -p "$work_dir"

adbd_uid() {
  adb -s "$device" shell id -u | tr -d '\r'
}

wait_for_adbd_uid() {
  local expected="$1"
  adb -s "$device" wait-for-device
  for _ in $(seq 1 60); do
    if [[ "$(adbd_uid 2>/dev/null || true)" == "$expected" ]]; then
      return 0
    fi
    sleep 1
  done
  echo "FAIL: adbd did not reach uid=$expected" >&2
  return 1
}

server_rows() {
  adb -s "$device" shell '
for pid in $(pidof app_process 2>/dev/null); do
  cmdline="$(tr "\000" " " < "/proc/$pid/cmdline" 2>/dev/null || true)"
  case "$cmdline" in
    *LibreLuokaHybridServer*)
      start="$(sed "s/^[^)]*) //" "/proc/$pid/stat" 2>/dev/null | awk "{print \$20}")"
      uid="$(sed -n "s/^Uid:[[:space:]]*\([0-9][0-9]*\).*/\1/p" "/proc/$pid/status" 2>/dev/null)"
      echo "$pid $start $uid"
      ;;
  esac
done' | tr -d '\r'
}

assert_one_server() {
  local expected_uid="$1"
  local rows metadata pid start uid metadata_pid metadata_start metadata_uid
  rows="$(server_rows)"
  [[ "$(printf '%s\n' "$rows" | sed '/^$/d' | wc -l | tr -d ' ')" == 1 ]] || {
    printf '%s\n' "$rows" >&2
    echo "FAIL: expected one canonical server" >&2
    return 1
  }
  read -r pid start uid <<<"$rows"
  [[ "$uid" == "$expected_uid" ]] || {
    echo "FAIL: server uid=$uid, expected $expected_uid" >&2
    return 1
  }
  metadata="$(adb -s "$device" shell cat "$pid_file" | tr -d '\r')"
  read -r metadata_pid metadata_start metadata_uid <<<"$metadata"
  [[ "$metadata_pid" == "$pid" && "$metadata_start" == "$start" \
    && "$metadata_uid" == "$uid" ]] || {
    echo "FAIL: PID metadata '$metadata' does not match '$rows'" >&2
    return 1
  }
  server_pid="$pid"
}

assert_no_server() {
  local rows
  rows="$(server_rows)"
  [[ -z "$rows" ]] || {
    printf '%s\n' "$rows" >&2
    echo "FAIL: canonical server remained" >&2
    return 1
  }
}

stop_all_servers() {
  adb -s "$device" shell '
for pid in $(pidof app_process 2>/dev/null); do
  cmdline="$(tr "\000" " " < "/proc/$pid/cmdline" 2>/dev/null || true)"
  case "$cmdline" in *LibreLuokaHybridServer*) kill "$pid" 2>/dev/null || true ;; esac
done' >/dev/null 2>&1 || true
}

cleanup() {
  local status=$?
  local cleanup_failed=0
  trap - EXIT INT TERM
  if adb -s "$device" get-state >/dev/null 2>&1; then
    if [[ "$(adbd_uid 2>/dev/null || true)" != 0 ]]; then
      adb -s "$device" root >/dev/null 2>&1 || { status=1; cleanup_failed=1; }
      wait_for_adbd_uid 0 >/dev/null 2>&1 || { status=1; cleanup_failed=1; }
    fi
    stop_all_servers
    adb -s "$device" shell rm -rf "$lock_dir" >/dev/null 2>&1 || { status=1; cleanup_failed=1; }
    adb -s "$device" shell rm -f "$pid_file" /data/local/tmp/start-r8-*.log \
      /data/local/tmp/start-r8-*.status >/dev/null 2>&1 || { status=1; cleanup_failed=1; }
    device_state_restore 0 "$cleanup_failed" defer || { status=1; cleanup_failed=1; }
    if [[ "$original_adbd_uid" == 2000 ]]; then
      adb -s "$device" unroot >/dev/null 2>&1 || { status=1; cleanup_failed=1; }
      wait_for_adbd_uid 2000 >/dev/null 2>&1 || { status=1; cleanup_failed=1; }
    fi
  else
    { status=1; cleanup_failed=1; }
  fi
  device_state_finish_restore "$status" "$cleanup_failed" || status=1
  return "$status"
}

sdk="$(adb -s "$device" shell getprop ro.build.version.sdk | tr -d '\r')"
avd_name="$(adb -s "$device" shell getprop ro.boot.qemu.avd_name | tr -d '\r')"
debuggable="$(adb -s "$device" shell getprop ro.debuggable | tr -d '\r')"
original_adbd_uid="$(adbd_uid)"
[[ "$sdk" == 37 ]] || { echo "FAIL: API 37 required, got $sdk" >&2; exit 1; }
[[ "$avd_name" == LibreLuoka_R1_Debug ]] || {
  echo "FAIL: dedicated LibreLuoka_R1_Debug AVD required, got '$avd_name'" >&2
  exit 1
}
[[ "$debuggable" == 1 && "$original_adbd_uid" == 2000 ]] || {
  echo "FAIL: shell-started debuggable AVD required" >&2
  exit 1
}
[[ -z "$(hybrid_server_pids "$device")" ]] || {
  echo "FAIL: refusing to replace an existing LibreLuoka server" >&2
  exit 1
}
if adb -s "$device" shell test -e "$pid_file" ||
    adb -s "$device" shell test -e "$lock_dir"; then
  echo "FAIL: dedicated startup fixture paths are not empty" >&2
  exit 1
fi

device_state_begin "$device"
trap cleanup EXIT INT TERM

device_state_snapshot_package "$device" "$manager_package"
gradle_cmd -Pluoka.abis="$abi" :naruru:assembleDebug
install_replace_or_reinstall "$device" "$manager_package" naruru/build/outputs/apk/debug/naruru-debug.apk
base="$(adb -s "$device" shell pm path "$manager_package" | tr -d '\r' | sed -n '1s/^package://p')"
[[ "$base" == /*/base.apk ]]
starter="$(adb -s "$device" shell "ls '${base%/*}'/lib/*/libluoka_starter.so" | tr -d '\r')"
[[ "$starter" == /* && "$starter" != *$'\n'* ]]
adb -s "$device" shell test -x "$starter"

# Failure to publish identity must not leave a running but unmanageable server.
adb -s "$device" shell mkdir "$pid_file"
status=0
adb -s "$device" shell "$starter" >"$work_dir/metadata.log" 2>&1 || status=$?
adb -s "$device" shell rmdir "$pid_file"
[[ "$status" == 3 ]] && grep -Fq 'could not record background process identity' "$work_dir/metadata.log" ||
  { cat "$work_dir/metadata.log" >&2; exit 1; }
assert_no_server
echo "START_METADATA_FAILURE PASS"

# Force the readiness deadline before the first poll.
status=0
adb -s "$device" shell "LUOKA_STARTER_TIMEOUT_TICKS=0 '$starter'" >"$work_dir/timeout.log" 2>&1 || status=$?
[[ "$status" == 7 ]] && grep -Fq 'readiness timed out' "$work_dir/timeout.log" ||
  { cat "$work_dir/timeout.log" >&2; exit 1; }
assert_no_server
if adb -s "$device" shell test -e "$pid_file"; then exit 1; fi
echo "START_TIMEOUT PASS"

# Eight simultaneous shell starts may reuse the winner or report lock contention.
host_jobs=()
for i in $(seq 1 8); do
  (
    set +e
    adb -s "$device" shell "$starter" --if-stopped \
      >"$work_dir/concurrent-$i.log" 2>&1
    printf '%s\n' "$?" >"$work_dir/concurrent-$i.status"
  ) &
  host_jobs+=("$!")
done
for job in "${host_jobs[@]}"; do
  wait "$job"
done

successes=0
for i in $(seq 1 8); do
  status="$(cat "$work_dir/concurrent-$i.status")"
  case "$status" in
    0) successes=$((successes + 1)) ;;
    4) ;;
    *)
      cat "$work_dir/concurrent-$i.log" >&2
      echo "FAIL: concurrent start $i returned $status" >&2
      exit 1
      ;;
  esac
done
[[ "$successes" -ge 1 ]] || { echo "FAIL: no concurrent start succeeded" >&2; exit 1; }
assert_one_server 2000
concurrent_pid="$server_pid"
if adb -s "$device" shell test -e "$lock_dir"; then
  echo "FAIL: background startup lock remained" >&2
  exit 1
fi
echo "START_CONCURRENT PASS pid=$concurrent_pid successes=$successes"

# Only an automatic start must reuse the exact process identity.
adb -s "$device" shell "$starter" --if-stopped \
  >"$work_dir/reuse.log" 2>&1
assert_one_server 2000
[[ "$server_pid" == "$concurrent_pid" ]] || {
  echo "FAIL: same-mode start replaced pid=$concurrent_pid with $server_pid" >&2
  exit 1
}
echo "START_SAME_MODE_REUSE PASS pid=$server_pid"

adb -s "$device" shell "$starter" >"$work_dir/explicit.log" 2>&1
assert_one_server 2000
[[ "$server_pid" != "$concurrent_pid" ]] || { echo "explicit start reused server" >&2; exit 1; }
echo "START_EXPLICIT_REPLACE PASS pid=$server_pid"

# A dead lock owner must not block a fresh start.
adb -s "$device" shell "$starter" --stop >"$work_dir/stop-shell.log" 2>&1
assert_no_server
adb -s "$device" shell mkdir "$lock_dir"
adb -s "$device" shell "echo '999999 1' > '$lock_dir/owner'"
adb -s "$device" shell "$starter" --background --all \
  >"$work_dir/stale-lock.log" 2>&1
assert_one_server 2000
if adb -s "$device" shell test -e "$lock_dir"; then
  echo "FAIL: stale startup lock remained" >&2
  exit 1
fi
echo "START_STALE_LOCK_RECOVERY PASS pid=$server_pid"

# Root may replace a live shell server without restarting adbd.
shell_pid="$server_pid"
adb -s "$device" shell su 0 "$starter" --background --all \
  >"$work_dir/shell-to-root.log" 2>&1
rg -Fq "Switching server uid from 2000 to 0" "$work_dir/shell-to-root.log"
assert_one_server 0
root_pid="$server_pid"
[[ "$root_pid" != "$shell_pid" ]] || { echo "FAIL: root reused shell pid" >&2; exit 1; }
echo "START_SHELL_TO_ROOT PASS shell=$shell_pid root=$root_pid"

adb -s "$device" shell su 0 "$starter" --if-stopped \
  >"$work_dir/root-reuse.log" 2>&1
assert_one_server 0
[[ "$server_pid" == "$root_pid" ]] || { echo "FAIL: root repeat replaced server" >&2; exit 1; }
echo "START_ROOT_REUSE PASS pid=$server_pid"

# Root performs an explicit handoff before shell starts the next instance.
adb -s "$device" shell su 0 "$starter" --stop --handoff-shell \
  >"$work_dir/root-handoff.log" 2>&1
rg -Fq "Deployment state prepared for uid=2000" "$work_dir/root-handoff.log"
assert_no_server
adb -s "$device" shell "$starter" --background --all \
  >"$work_dir/root-to-shell.log" 2>&1
assert_one_server 2000
echo "START_ROOT_TO_SHELL PASS root=$root_pid shell=$server_pid"

adb -s "$device" shell "$starter" --stop >"$work_dir/final-stop.log" 2>&1
assert_no_server
echo "START_API37 PASS"
