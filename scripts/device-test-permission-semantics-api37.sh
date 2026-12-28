#!/usr/bin/env bash
set -euo pipefail
trap 'echo "FAIL: line $LINENO: $BASH_COMMAND" >&2' ERR
if [[ $# -ne 2 ]]; then echo "usage: $0 DEVICE ABI" >&2; exit 2; fi
device="$1"; abi="$2"
source scripts/device-test-lib.sh
device_test_preflight "$device"

authority="io.github.libreluoka.testclient.shizuku"
server_log="/data/local/tmp/permission-server.log"
client_package="io.github.libreluoka.testclient"
manager_package="moe.shizuku.privileged.api"
stopped_manager_pid=""

sdk="$(adb -s "$device" shell getprop ro.build.version.sdk | tr -d '\r')"
[[ "$sdk" == 37 ]] || { echo "FAIL: API 37 required, got $sdk" >&2; exit 1; }
existing_server_pids="$(hybrid_server_pids "$device")"
[[ -z "$existing_server_pids" ]] || {
  echo "FAIL: refusing to replace a running LibreLuoka server: $existing_server_pids" >&2
  exit 1
}

device_state_begin "$device"
device_state_snapshot_package "$device" "$manager_package"
device_state_snapshot_package "$device" "$client_package"
cleanup() {
  local status=$?
  local cleanup_failed=0
  trap - EXIT INT TERM
  if [[ -n "$stopped_manager_pid" ]]; then
    adb -s "$device" shell run-as "$manager_package" \
      kill -CONT "$stopped_manager_pid" >/dev/null 2>&1 || { status=1; cleanup_failed=1; }
    stopped_manager_pid=""
  fi
  stop_server || { status=1; cleanup_failed=1; }
  device_state_restore 0 "$cleanup_failed" defer || { status=1; cleanup_failed=1; }
  device_state_finish_restore "$status" "$cleanup_failed" || status=1
  return "$status"
}
trap cleanup EXIT INT TERM

stop_server() {
  adb -s "$device" shell '
for pid in $(pidof app_process 2>/dev/null); do
  cmdline="$(tr "\0" " " < "/proc/$pid/cmdline" 2>/dev/null || true)"
  case "$cmdline" in *LibreLuokaHybridServer*) kill "$pid" ;; esac
done' >/dev/null 2>&1 || true
}
start_server() {
  local permission_timeout_ms="${1:-}"
  local timeout_arg=""
  if [[ -n "$permission_timeout_ms" ]]; then
    timeout_arg="--permission-timeout-ms=$permission_timeout_ms"
  fi
  stop_server
  adb -s "$device" shell "rm -f '$server_log'; CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex app_process /system/bin io.github.libreluoka.server.LibreLuokaHybridServer '$authority' $timeout_arg > '$server_log' 2>&1 &"
  for _ in $(seq 1 30); do
    adb -s "$device" shell cat "$server_log" 2>/dev/null | rg -Fq "server running;" && return 0
    sleep 1
  done
  echo "FAIL server did not start" >&2; return 1
}
wait_log() {
  local marker="$1"
  for _ in $(seq 1 30); do
    adb -s "$device" logcat -d -v brief | rg -Fq "$marker" && return 0
    sleep 1
  done
  echo "FAIL missing device log marker: $marker" >&2; return 1
}
manager_confirm() {
  adb -s "$device" shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex app_process /system/bin io.github.libreluoka.server.LibreLuokaManager '$authority' confirm $1 $2 $3 $4 $5"
}
manager_set() {
  adb -s "$device" shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex app_process /system/bin io.github.libreluoka.server.LibreLuokaManager '$authority' '$1' '$2'"
}
manager_exact() {
  adb -s "$device" shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex app_process /system/bin io.github.libreluoka.server.LibreLuokaManager '$authority' exact '$1' '$2' '$3' '$4' '$5' '$6'"
}
launch_mode() {
  adb -s "$device" shell am force-stop "$client_package"
  adb -s "$device" shell am start -W -n "$client_package/.MainActivity" -e autotest "$1" >/dev/null
  wait_log "binder received"
}

scripts/build-hybrid.sh "$abi"
gradle_cmd --no-daemon :naruru:testDebugUnitTest :naruru:assembleDebug :testclient:assembleDebug
install_replace_or_reinstall "$device" "$manager_package" naruru/build/outputs/apk/debug/naruru-debug.apk
install_replace_or_reinstall "$device" "$client_package" testclient/build/outputs/apk/debug/testclient-debug.apk
adb -s "$device" push "build/server-$abi/liblibreluoka_server_jni.so" /data/local/tmp/ >/dev/null
adb -s "$device" push build/hybrid/classes.dex /data/local/tmp/libreluoka_hybrid.dex >/dev/null
adb -s "$device" shell chmod 444 /data/local/tmp/liblibreluoka_server_jni.so /data/local/tmp/libreluoka_hybrid.dex
adb -s "$device" shell monkey -p "$manager_package" 1 >/dev/null
adb -s "$device" shell rm -f /data/local/tmp/libreluoka_grants_persist.txt
start_server

# The next client process must not inherit a dead requester's dialog.
adb -s "$device" logcat -c
launch_mode permission-rationale-request
wait_log "PERMISSION_DIALOG_VISIBLE requestCode=7020"
adb -s "$device" shell am force-stop "$client_package"
wait_log "Withdrew permission request presentationId="
wait_log "PERMISSION_DIALOG_DISMISSED requestCode=7020"
echo "PERMISSION_REQUESTER_DEATH PASS"

# --- Phase 1: concurrent request queueing ---
# Two requestPermission calls from the same client must both enqueue on the
# server. The dialog surfaces one at a time; resolving the first must not
# resolve the second.
adb -s "$device" logcat -c
launch_mode permission-queue
wait_log "PERMISSION requested codes=7001,7002"
wait_log "Permission request: pkg=$client_package"
wait_log "PERMISSION_DIALOG_VISIBLE requestCode=7001"
wait_for_device_marker "$device" "$server_log" "requestCode=7002 requestToken=" 15
mapfile -t identities < <(adb -s "$device" shell cat "$server_log" | sed -n 's/.*requestPermissionFromManager: uid=\([0-9]*\) pid=\([0-9]*\).*requestCode=\(700[12]\) requestToken=\([^ ]*\).*/\1 \2 \3 \4/p' | sort -k3,3n)
[[ ${#identities[@]} -eq 2 ]] || { echo "FAIL independent server queue identities not observed" >&2; exit 1; }
read -r uid pid code1 token1 <<<"${identities[0]}"
read -r uid2 pid2 code2 token2 <<<"${identities[1]}"
[[ "$uid $pid" == "$uid2 $pid2" && "$code1" == 7001 && "$code2" == 7002 ]] || exit 1
# A valid token for another request must not consume either decision.
if wrong_result="$(manager_confirm "$uid" "$pid" 7001 "$token2" allow 2>&1)"; then
  echo "FAIL mismatched permission token was accepted" >&2
  exit 1
fi
[[ "$wrong_result" == *"no exact pending requester"* ]] \
  || { echo "FAIL unexpected mismatched-token response" >&2; exit 1; }
echo "PERMISSION_TOKEN_ISOLATION PASS"
# Resolve 7001 via the manager CLI (same server path as the dialog button).
manager_confirm "$uid" "$pid" 7001 "$token1" allow >/dev/null
wait_log "PERMISSION callback code=7001 allowed=true"
wait_log "PERMISSION_DIALOG_DISMISSED requestCode=7001"
wait_log "PERMISSION_DIALOG_VISIBLE requestCode=7002"
if adb -s "$device" logcat -d -v brief | rg -Fq "PERMISSION callback code=7002"; then
  echo "FAIL resolving 7001 also resolved 7002" >&2; exit 1
fi
# Resolve 7002 independently to prove it was still pending.
manager_confirm "$uid" "$pid" 7002 "$token2" allow >/dev/null
wait_log "PERMISSION callback code=7002 allowed=true"
wait_log "PERMISSION_DIALOG_DISMISSED requestCode=7002"
echo "PERMISSION_CONCURRENT PASS"

# --- Phase 2: allow-then-deny race ---
adb -s "$device" shell am force-stop "$manager_package"
adb -s "$device" shell am force-stop "$client_package"
stop_server
adb -s "$device" shell rm -f /data/local/tmp/libreluoka_grants_persist.txt
start_server
adb -s "$device" logcat -c
adb -s "$device" shell monkey -p "$manager_package" 1 >/dev/null
launch_mode permission-queue
wait_log "PERMISSION requested codes=7001,7002"
mapfile -t race_ids < <(adb -s "$device" shell cat "$server_log" | sed -n 's/.*requestPermissionFromManager: uid=\([0-9]*\) pid=\([0-9]*\).*requestCode=\(700[12]\) requestToken=\([^ ]*\).*/\1 \2 \3 \4/p' | sort -k3,3n)
[[ ${#race_ids[@]} -eq 2 ]] || { echo "FAIL race identity count" >&2; exit 1; }
read -r ruid rpid rc1 rtoken1 <<<"${race_ids[0]}"
read -r ruid2 rpid2 rc2 rtoken2 <<<"${race_ids[1]}"
adb -s "$device" shell monkey -p "$manager_package" 1 >/dev/null
wait_log "PERMISSION_DIALOG_VISIBLE requestCode=7001"
manager_confirm "$ruid" "$rpid" 7001 "$rtoken1" allow >/dev/null
wait_log "PERMISSION callback code=7001 allowed=true"
if adb -s "$device" logcat -d -v brief | rg -Fq "PERMISSION callback code=7002"; then
  echo "FAIL Allow resolution crossed into 7002" >&2; exit 1
fi
manager_confirm "$ruid" "$rpid" 7002 "$rtoken2" deny >/dev/null
wait_log "PERMISSION callback code=7002 allowed=false"
echo "PERMISSION_ALLOW_DENY_RACE PASS"

# --- Phase 3: session-only (onetime) authority is not persisted ---
adb -s "$device" shell am force-stop "$client_package"
stop_server
adb -s "$device" shell rm -f /data/local/tmp/libreluoka_grants_persist.txt
start_server
adb -s "$device" logcat -c
adb -s "$device" shell input keyevent KEYCODE_HOME
launch_mode session-only
wait_log "PERMISSION requested code=7010"
identity="$(adb -s "$device" shell cat "$server_log" | sed -n 's/.*requestPermissionFromManager: uid=\([0-9]*\) pid=\([0-9]*\).*requestCode=7010 requestToken=\([^ ]*\).*/\1 \2 \3/p' | tail -1)"
read -r uid pid token <<<"$identity"
[[ -n "${uid:-}" && -n "${pid:-}" && -n "${token:-}" ]] || { echo "FAIL session identity absent" >&2; exit 1; }
wait_log "PERMISSION_DIALOG_VISIBLE requestCode=7010"
if adb -s "$device" shell dumpsys notification | rg 'NotificationRecord.*pkg=moe[.]shizuku[.]privileged[.]api .*luoka_permission_request'; then
  echo "FAIL: permission request posted a notification" >&2
  exit 1
fi
echo "PERMISSION_DIRECT_DIALOG PASS code=7010"
manager_confirm "$uid" "$pid" 7010 "$token" onetime >/dev/null
wait_for_device_marker "$device" "$server_log" \
  "dispatchRequestPermissionResult -> $uid:$pid code=7010 allowed=true onetime=true" 30
wait_log "PERMISSION callback code=7010 allowed=true"
wait_log "SESSION successes=3 rejections=0 target_calls=3"
if adb -s "$device" shell cat /data/local/tmp/libreluoka_grants_persist.txt 2>/dev/null | rg -Fq onetime; then
  echo "FAIL session-only authority was persisted" >&2; exit 1
fi
adb -s "$device" shell am force-stop "$client_package"
adb -s "$device" logcat -c
launch_mode session-retry
wait_log "SESSION new_client_retry=SecurityException"
echo "PERMISSION_SESSION_ONLY PASS"

# --- Phase 4: rationale follows only the durable denied state ---
adb -s "$device" shell am force-stop "$client_package"
stop_server
adb -s "$device" shell rm -f /data/local/tmp/libreluoka_grants_persist.txt
start_server
adb -s "$device" logcat -c
launch_mode permission-rationale-check
wait_log "PERMISSION rationale=false"

adb -s "$device" logcat -c
launch_mode permission-rationale-request
wait_log "PERMISSION requested code=7020"
rationale_identity="$(adb -s "$device" shell cat "$server_log" | sed -n 's/.*requestPermissionFromManager: uid=\([0-9]*\) pid=\([0-9]*\).*requestCode=7020 requestToken=\([^ ]*\).*/\1 \2 \3/p' | tail -1)"
read -r rationale_uid rationale_pid rationale_token <<<"$rationale_identity"
[[ -n "${rationale_uid:-}" && -n "${rationale_pid:-}" && -n "${rationale_token:-}" ]] \
  || { echo "FAIL rationale request identity absent" >&2; exit 1; }
manager_confirm "$rationale_uid" "$rationale_pid" 7020 "$rationale_token" deny >/dev/null
wait_log "PERMISSION callback code=7020 allowed=false"

adb -s "$device" logcat -c
launch_mode permission-rationale-check
wait_log "PERMISSION rationale=true"

manager_set grant "$rationale_uid" >/dev/null
adb -s "$device" logcat -c
launch_mode permission-rationale-check
wait_log "PERMISSION rationale=false"
echo "PERMISSION_RATIONALE PASS"

# --- Phase 5: checkRemotePermission requires a live Shizuku grant ---
adb -s "$device" logcat -c
launch_mode remote-permission-check
wait_log "PERMISSION remote_check=result:0"
manager_set deny "$rationale_uid" >/dev/null
adb -s "$device" logcat -c
launch_mode remote-permission-check
wait_log "PERMISSION remote_check=error:SecurityException"
echo "PERMISSION_REMOTE_CHECK_GATE PASS"

# --- Phase 6: server identity transactions use the same grant boundary ---
manager_set grant "$rationale_uid" >/dev/null
adb -s "$device" logcat -c
launch_mode server-identity-check
wait_log "PERMISSION identity=version:13 uid:2000 context:u:r:shell:s0"
manager_set deny "$rationale_uid" >/dev/null
adb -s "$device" logcat -c
launch_mode server-identity-check
wait_log "PERMISSION identity=error:SecurityException"
echo "PERMISSION_IDENTITY_GATE PASS"

# --- Phase 7: a request expires without another request or manager result. ---
adb -s "$device" shell am force-stop "$client_package"
stop_server
adb -s "$device" shell rm -f /data/local/tmp/libreluoka_grants_persist.txt
start_server 2000
adb -s "$device" logcat -c
launch_mode permission-rationale-request
wait_log "PERMISSION requested code=7020"
timeout_identity="$(adb -s "$device" shell cat "$server_log" | sed -n \
  's/.*requestPermissionFromManager: uid=\([0-9]*\) pid=\([0-9]*\).*requestCode=7020 requestToken=\([^ ]*\).*/\1 \2 \3/p' | tail -1)"
read -r timeout_uid timeout_pid timeout_token <<<"$timeout_identity"
[[ -n "${timeout_uid:-}" && -n "${timeout_pid:-}" && -n "${timeout_token:-}" ]] \
  || { echo "FAIL natural-timeout identity absent" >&2; exit 1; }
wait_for_device_marker "$device" "$server_log" \
  "requestPermission timed out: uid=$timeout_uid pid=$timeout_pid code=7020" 15
wait_log "PERMISSION callback code=7020 allowed=false"
trap - ERR
set +e
stale_result="$(manager_confirm "$timeout_uid" "$timeout_pid" 7020 \
  "$timeout_token" allow 2>&1)"
stale_status=$?
set -e
trap 'echo "FAIL: line $LINENO: $BASH_COMMAND" >&2' ERR
[[ "$stale_status" -ne 0 && "$stale_result" == *"no exact pending requester"* ]] \
  || { printf '%s\n' "$stale_result" >&2; echo "FAIL expired token was accepted" >&2; exit 1; }
echo "PERMISSION_NATURAL_TIMEOUT PASS"

# --- Phase 8: an exact list grant resolves the pending request once. ---
adb -s "$device" shell am force-stop "$client_package"
stop_server
adb -s "$device" shell rm -f /data/local/tmp/libreluoka_grants_persist.txt
start_server
adb -s "$device" logcat -c
launch_mode permission-rationale-request
wait_log "PERMISSION requested code=7020"
list_identity="$(adb -s "$device" shell cat "$server_log" | sed -n \
  's/.*requestPermissionFromManager: uid=\([0-9]*\) pid=\([0-9]*\).*requestCode=7020 requestToken=\([^ ]*\).*/\1 \2 \3/p' | tail -1)"
read -r list_uid list_pid list_token <<<"$list_identity"
list_digest="$(adb -s "$device" shell cat "$server_log" | sed -n \
  's/.*attachApplication: package=io.github.libreluoka.testclient .*signingDigest=\([^ ]*\).*/\1/p' | tail -1 | tr -d '\r')"
[[ -n "${list_uid:-}" && -n "${list_pid:-}" && -n "${list_token:-}" \
  && -n "$list_digest" ]] \
  || { echo "FAIL exact-list pending identity absent" >&2; exit 1; }
manager_exact 0 "$list_uid" "$client_package" "$list_digest" 0 grant >/dev/null
wait_log "PERMISSION callback code=7020 allowed=true"
wait_for_device_marker "$device" "$server_log" \
  "updateGrantSnapshot: resolved 1 pending client request(s)" 15
trap - ERR
set +e
list_stale_result="$(manager_confirm "$list_uid" "$list_pid" 7020 \
  "$list_token" deny 2>&1)"
list_stale_status=$?
set -e
trap 'echo "FAIL: line $LINENO: $BASH_COMMAND" >&2' ERR
[[ "$list_stale_status" -ne 0 \
  && "$list_stale_result" == *"no exact pending requester"* ]] \
  || { printf '%s\n' "$list_stale_result" >&2; echo "FAIL list grant token remained live" >&2; exit 1; }
adb -s "$device" logcat -c
launch_mode remote-permission-check
wait_log "PERMISSION remote_check=result:0"
echo "PERMISSION_EXACT_LIST_CALLBACK PASS"

# --- Phase 9: a stopped ManagerProvider must not pin Binder callers. ---
adb -s "$device" shell am force-stop "$client_package"
adb -s "$device" shell am force-stop "$manager_package"
stop_server
adb -s "$device" shell rm -f /data/local/tmp/libreluoka_grants_persist.txt
start_server
adb -s "$device" logcat -c
adb -s "$device" shell am start -W -n "$client_package/.MainActivity" \
  -e autotest session-only >/dev/null
wait_log "PERMISSION requested code=7010"
hang_identity="$(adb -s "$device" shell cat "$server_log" | sed -n \
  's/.*requestPermissionFromManager: uid=\([0-9]*\) pid=\([0-9]*\).*requestCode=7010 requestToken=\([^ ]*\).*/\1 \2 \3/p' | tail -1)"
read -r hang_uid hang_pid hang_token <<<"$hang_identity"
[[ -n "${hang_uid:-}" && -n "${hang_pid:-}" && -n "${hang_token:-}" ]] \
  || { echo "FAIL provider-hang authorized identity absent" >&2; exit 1; }
manager_confirm "$hang_uid" "$hang_pid" 7010 "$hang_token" onetime >/dev/null
wait_log "PERMISSION callback code=7010 allowed=true"
adb -s "$device" shell monkey -p "$manager_package" 1 >/dev/null
for _ in $(seq 1 30); do
  stopped_manager_pid="$(adb -s "$device" shell pidof "$manager_package" \
    | tr -d '\r' | awk '{print $1}')"
  [[ -n "$stopped_manager_pid" ]] && break
  sleep 1
done
[[ -n "$stopped_manager_pid" ]] || { echo "FAIL manager pid unavailable" >&2; exit 1; }
sleep 1
# Move focus away before freezing the manager so Activity lifecycle waits do not
# prevent the already-authorized client from receiving its test Intent.
timeout 15s adb -s "$device" shell am start -W --activity-single-top -n "$client_package/.MainActivity" \
  -e autotest server-identity-check
wait_log "PERMISSION identity=version:13 uid:2000 context:u:r:shell:s0"
sleep 1
adb -s "$device" shell run-as "$manager_package" kill -STOP "$stopped_manager_pid"
adb -s "$device" shell run-as "$manager_package" cat "/proc/$stopped_manager_pid/status" \
  | rg '^State:.*T' >/dev/null \
  || { echo "FAIL manager process did not stop" >&2; exit 1; }
adb -s "$device" logcat -c
timeout 15s adb -s "$device" shell am start -W --activity-single-top -n "$client_package/.MainActivity" \
  -e autotest permission-hang-probe --ei first-code 7200 >/dev/null
for label in service-a service-b service-c; do
  wait_log "PERMISSION_FLOOD submitted label=$label count=12"
  wait_log "PERMISSION_FLOOD responsive label=$label permission=-1"
done
wait_for_device_marker "$device" "$server_log" \
  "requestPermission rejected at pending limit:" 30
wait_for_device_marker "$device" "$server_log" \
  "requestPermissionFromManager rejected: manager queue full" 30
timeout 15s adb -s "$device" shell am start -W --activity-single-top -n "$client_package/.MainActivity" \
  -e autotest permission-hang-authorized >/dev/null
wait_log "PERMISSION_PROVIDER_HANG_AUTHORIZED version=13 permission=0"
adb -s "$device" shell run-as "$manager_package" cat "/proc/$stopped_manager_pid/status" \
  | rg '^State:.*T' >/dev/null \
  || { echo "FAIL manager resumed before isolation checks completed" >&2; exit 1; }
adb -s "$device" shell run-as "$manager_package" kill -CONT "$stopped_manager_pid"
stopped_manager_pid=""
echo "PERMISSION_PROVIDER_HANG_ISOLATED PASS"

# A new client must complete permission delivery after the provider resumes.
adb -s "$device" logcat -c
launch_mode permission-rationale-request
wait_log "PERMISSION requested code=7020"
wait_log "Permission request: pkg=$client_package"
recovery_identity="$(adb -s "$device" shell cat "$server_log" | sed -n \
  's/.*requestPermissionFromManager: uid=\([0-9]*\) pid=\([0-9]*\).*requestCode=7020 requestToken=\([^ ]*\).*/\1 \2 \3/p' | tail -1)"
read -r recovery_uid recovery_pid recovery_token <<<"$recovery_identity"
[[ -n "${recovery_uid:-}" && -n "${recovery_pid:-}" && -n "${recovery_token:-}" ]] \
  || { echo "FAIL provider recovery identity absent" >&2; exit 1; }
timeout 15s adb -s "$device" shell \
  "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex app_process /system/bin io.github.libreluoka.server.LibreLuokaManager '$authority' confirm $recovery_uid $recovery_pid 7020 $recovery_token allow" >/dev/null
wait_log "PERMISSION callback code=7020 allowed=true"
echo "PERMISSION_PROVIDER_RECOVERY PASS"
