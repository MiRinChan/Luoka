#!/usr/bin/env bash
set -euo pipefail
trap 'echo "FAIL: line $LINENO: $BASH_COMMAND" >&2' ERR

if [[ $# != 2 ]]; then
  echo "usage: $0 DEVICE ABI (stdin: one X Y list-button coordinate per decision)" >&2
  exit 2
fi
device="$1"
abi="$2"
source scripts/device-test-lib.sh
device_test_preflight "$device"
client=io.github.libreluoka.testclient
manager_package=moe.shizuku.privileged.api
authority="$client.shizuku"
evidence="$PWD/build/device-evidence/manager-list-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$evidence"
ad() { adb -s "$device" "$@" </dev/null; }
pid_user0() {
  ad shell ps -A -o USER,PID,NAME | tr -d '\r' \
    | awk -v name="$1" '$1 ~ /^u0_/ && $3 == name { print $2 }'
}
[[ "$(ad shell getprop ro.build.version.sdk | tr -d '\r')" == 37 ]] || {
  echo 'FAIL: API 37 required' >&2; exit 1;
}
[[ -z "$(hybrid_server_pids "$device" </dev/null)" ]] || {
  echo 'FAIL: refusing to replace a running LibreLuoka server' >&2; exit 1;
}
for module in naruru testclient; do
  sha256sum "$module/build/outputs/apk/debug/$module-debug.apk" >>"$evidence/apks.sha256"
done
device_state_begin "$device" </dev/null
remote="/data/local/tmp/libreluoka-manager-list-$$"
server_log="$remote.log"
grants="$remote.grants"
started=0
cleanup() {
  local status=$?
  local cleanup_failed=0
  trap - EXIT INT TERM
  if [[ "$started" == 1 ]]; then
    ad shell cat "$server_log" >"$evidence/server.log" || { status=1; cleanup_failed=1; }
    stop_hybrid_server "$device" </dev/null || { status=1; cleanup_failed=1; }
  fi
  ad shell rm -f "$server_log" "$grants" || { status=1; cleanup_failed=1; }
  device_state_restore 0 "$cleanup_failed" defer </dev/null || { status=1; cleanup_failed=1; }
  printf '%s\n' "$status" >"$evidence/exit-code.txt"
  device_state_finish_restore "$status" "$cleanup_failed" || status=1
  return "$status"
}
trap cleanup EXIT INT TERM
for package in "$manager_package" "$client"; do
  module=naruru
  [[ "$package" != "$client" ]] || module=testclient
  device_state_snapshot_package "$device" "$package" </dev/null
  install_replace_or_reinstall "$device" "$package" \
    "$module/build/outputs/apk/debug/$module-debug.apk" </dev/null
done
scripts/build-hybrid.sh "$abi" </dev/null
ad push build/hybrid/classes.dex /data/local/tmp/libreluoka_hybrid.dex >/dev/null
ad push "build/server-$abi/liblibreluoka_server_jni.so" /data/local/tmp/ >/dev/null
ad shell chmod 444 /data/local/tmp/libreluoka_hybrid.dex /data/local/tmp/liblibreluoka_server_jni.so
ad shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex app_process /system/bin io.github.libreluoka.server.LibreLuokaHybridServer --authority=$authority --grants=$grants >$server_log 2>&1 &"
started=1
wait_for_device_marker "$device" "$server_log" 'server running;' 30 </dev/null
snapshots() {
  ad shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex app_process /system/bin io.github.libreluoka.server.LibreLuokaManager $manager_package.shizuku snapshots"
}
show_manager() {
  ad shell am start -W -n "$manager_package/io.github.libreluoka.naruru.NaruruActivity" >/dev/null
  sleep 2
}
show_manager
manager_pid="$(pid_user0 "$manager_package")"
[[ "$manager_pid" =~ ^[0-9]+$ ]]
ad shell getprop ro.build.fingerprint >"$evidence/fingerprint.txt"
printf '%s\n' "$manager_pid" >"$evidence/manager-pid.txt"
snapshots >"$evidence/before.txt"
client_uid="$(package_uid_for_user "$device" 0 "$client" </dev/null)"
[[ "$client_uid" =~ ^[0-9]+$ ]]
: >"$evidence/coordinates.txt"
for value in 2 4 2; do
  step="$(wc -l <"$evidence/coordinates.txt")"
  ad exec-out screencap -p >"$evidence/before-$step.png"
  echo "READY: step=$step expected_flags=$value screenshot=$evidence/before-$step.png"
  read -r -t 180 x y
  [[ "$x" =~ ^[0-9]+$ && "$y" =~ ^[0-9]+$ ]]
  printf '%s %s\n' "$x" "$y" >>"$evidence/coordinates.txt"
  ad shell input tap "$x" "$y"
  matched=0
  for _ in $(seq 1 30); do
    snapshots >"$evidence/after-$step.txt"
    if rg "snapshot package=$client .* uid=$client_uid user=0 mode=0 flags=$value$" "$evidence/after-$step.txt"; then
      matched=1; break
    fi
    sleep 1
  done
  [[ "$matched" == 1 ]] || { echo 'FAIL: list click did not change exact grant' >&2; exit 1; }
  # A list operation must leave every other user/package identity unchanged.
  cmp <(rg '^snapshot ' "$evidence/before.txt" \
        | rg -v " uid=$client_uid user=0 mode=0 " | sort) \
      <(rg '^snapshot ' "$evidence/after-$step.txt" \
        | rg -v " uid=$client_uid user=0 mode=0 " | sort)
  [[ "$(pid_user0 "$manager_package")" == "$manager_pid" ]]
  ad exec-out screencap -p >"$evidence/after-$step.png"
  # Exercise a server transaction from a fresh client process after each decision.
  ad shell am force-stop "$client"
  ad shell am start -W -n "$client/.MainActivity" -e autotest remote-permission-check >/dev/null
  expected='PERMISSION remote_check=result:0'
  [[ "$value" != 4 ]] || expected='PERMISSION remote_check=error:SecurityException'
  for _ in $(seq 1 30); do
    pid="$(pid_user0 "$client")"
    [[ "$pid" =~ ^[0-9]+$ ]]
    ad logcat -d --pid="$pid" -v threadtime >"$evidence/client-$step.txt"
    if rg -F "$expected" "$evidence/client-$step.txt" >/dev/null; then break; fi
    sleep 1
  done
  rg -F "$expected" "$evidence/client-$step.txt" >/dev/null
  show_manager
  [[ "$(pid_user0 "$manager_package")" == "$manager_pid" ]]
  echo "MANAGER_LIST_STEP PASS flags=$value manager_pid=$manager_pid"
done
echo "MANAGER_LIST_ALLOW_DENY_ALLOW PASS evidence=$evidence"
