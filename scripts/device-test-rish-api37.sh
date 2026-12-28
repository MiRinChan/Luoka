#!/usr/bin/env bash
set -euo pipefail
trap 'echo "FAIL: line $LINENO: $BASH_COMMAND" >&2' ERR

if [[ $# -lt 2 || $# -gt 3 ]]; then
  echo "usage: $0 DEVICE ABI [shell|root]" >&2
  exit 2
fi
device="$1"
abi="$2"
backend="${3:-shell}"
case "$backend" in
  shell) expected_server_uid=2000; grant_mode=0; other_backend=root ;;
  root) expected_server_uid=0; grant_mode=1; other_backend=shell ;;
  *) echo "unsupported backend: $backend" >&2; exit 2 ;;
esac
source scripts/device-test-lib.sh
device_test_preflight "$device"

manager_package=moe.shizuku.privileged.api
client_package=io.github.libreluoka.testclient
authority="$client_package.shizuku"
persist_file=/data/local/tmp/libreluoka_grants_persist.txt
server_log=/data/local/tmp/libreluoka-rish.log
evidence="build/device-evidence/rish-$backend-$(date -u +%Y%m%dT%H%M%SZ)"
run_id="$(date +%s)-$$"
capability_state=uninitialized
client_rish_dir=""
paused_server_pid=""
cold_client_host_pid=""
server_pid=""
mkdir -p "$evidence"

fail() { echo "FAIL: $*" >&2; exit 1; }

backend_shell() {
  if [[ "$backend" == root ]]; then
    local quoted="${1//\'/\'\\\'\'}"
    adb -s "$device" shell "su 0 sh -c '$quoted'"
  else
    adb -s "$device" shell "$1"
  fi
}

stop_test_server() {
  [[ -n "$server_pid" ]] || return 0
  backend_shell "cmdline=\$(tr '\\0' ' ' < /proc/$server_pid/cmdline 2>/dev/null || true)
case \"\$cmdline\" in *LibreLuokaHybridServer*) kill $server_pid ;; esac"
}

check_backend_identity() {
  local label="$1"
  backend_shell "cat /proc/$server_pid/status" >"$evidence/$label-status.txt"
  [[ "$(awk '/^Uid:/ {print $2}' "$evidence/$label-status.txt")" == "$expected_server_uid" ]] \
    || fail "server UID differs from requested $backend backend"
  backend_shell "cat /proc/$server_pid/attr/current" >"$evidence/$label-selinux.bin"
}

cleanup() {
  local status=$?
  local cleanup_failed=0
  trap - EXIT INT TERM
  if [[ -n "$paused_server_pid" ]]; then
    backend_shell "kill -CONT '$paused_server_pid'" || { status=1; cleanup_failed=1; }
  fi
  if [[ -n "$cold_client_host_pid" ]]; then
    kill "$cold_client_host_pid" 2>/dev/null || true
    wait "$cold_client_host_pid" 2>/dev/null || true
  fi
  adb -s "$device" shell am force-stop "$manager_package" || { status=1; cleanup_failed=1; }
  stop_test_server || { status=1; cleanup_failed=1; }
  adb -s "$device" shell rm -f \
    /data/local/tmp/libreluoka-rish-client.dex \
    /data/local/tmp/liblibreluoka_rish.so \
    /data/local/tmp/libreluoka-rish-terminal.pid \
    /data/local/tmp/libreluoka-rish-restart.pid \
    /data/local/tmp/libreluoka-rish-permit.pid \
    /data/local/tmp/libreluoka-rish-rotate.pid \
    /data/local/tmp/libreluoka-rish-revoke.pid || { status=1; cleanup_failed=1; }
  if [[ -n "$client_rish_dir" ]]; then
    case "$client_rish_dir" in
      /data/*/"$client_package"/cache/libreluoka-rish-test-*)
        adb -s "$device" shell run-as "$client_package" rm -rf "$client_rish_dir" \
          || { status=1; cleanup_failed=1; }
        ;;
      *)
        echo "FAIL: refusing to remove unexpected rish test path: $client_rish_dir" >&2
        { status=1; cleanup_failed=1; }
        ;;
    esac
  fi
  if [[ "$capability_state" == present ]]; then
    capability_encoded="$(base64 -w0 "$DEVICE_STATE_DIR/rish-capability-before.xml")"
    adb -s "$device" shell "run-as '$manager_package' sh -c \
      'mkdir -p shared_prefs; printf %s '$capability_encoded' | base64 -d \
      > shared_prefs/rish-capability.xml; chmod 600 shared_prefs/rish-capability.xml'" \
      || { status=1; cleanup_failed=1; }
  elif [[ "$capability_state" == absent ]]; then
    adb -s "$device" shell "run-as '$manager_package' \
      rm -f shared_prefs/rish-capability.xml" || { status=1; cleanup_failed=1; }
  fi
  if ! device_state_restore 0 "$cleanup_failed" defer; then { status=1; cleanup_failed=1; }; fi
  adb -s "$device" shell pm list packages | sort >"$evidence/packages-after.txt" || { status=1; cleanup_failed=1; }
  diff -u "$evidence/packages-before.txt" "$evidence/packages-after.txt" \
    >"$evidence/package-diff.txt" || { status=1; cleanup_failed=1; }
  printf '%s\n' "$status" >"$evidence/exit-code.txt"
  echo "rish evidence: $evidence (exit=$status)"
  device_state_finish_restore "$status" "$cleanup_failed" || status=1
  exit "$status"
}

[[ "$(adb -s "$device" shell getprop ro.build.version.sdk | tr -d '\r')" == 37 ]] \
  || fail "API 37 device required"
avd_name="$(adb -s "$device" shell getprop ro.boot.qemu.avd_name | tr -d '\r')"
[[ "$avd_name" == LibreLuoka_R1_Debug ]] || fail "dedicated LibreLuoka_R1_Debug AVD required"
[[ "$(adb -s "$device" shell id -u | tr -d '\r')" == 2000 ]] \
  || fail "shell adbd required"
[[ "$(backend_shell 'id -u' | tr -d '\r')" == "$expected_server_uid" ]] \
  || fail "requested $backend backend unavailable"
[[ -z "$(hybrid_server_pids "$device")" ]] || fail "refusing to replace an existing server"
if [[ "$backend" == root ]]; then
  existing="$(backend_shell 'for pid in $(pidof app_process 2>/dev/null); do
    cmdline=$(tr "\0" " " < "/proc/$pid/cmdline" 2>/dev/null || true)
    case "$cmdline" in *LibreLuokaHybridServer*) echo "$pid" ;; esac
  done' | tr -d '\r')"
  [[ -z "$existing" ]] || fail "refusing to replace an existing root server"
fi

adb -s "$device" shell pm list packages | sort >"$evidence/packages-before.txt"
adb -s "$device" shell getprop ro.build.fingerprint >"$evidence/fingerprint.txt"
device_state_begin "$device"
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
device_state_snapshot_package "$device" "$manager_package"
device_state_snapshot_package "$device" "$client_package"

scripts/build-hybrid.sh "$abi" >"$evidence/build-hybrid.txt"
scripts/build-rish.sh "$abi" >"$evidence/build-rish.txt"
gradle_cmd :naruru:assembleDebug :testclient:assembleDebug >"$evidence/build-apks.txt"
sha256sum naruru/build/outputs/apk/debug/naruru-debug.apk \
  testclient/build/outputs/apk/debug/testclient-debug.apk >"$evidence/apk-sha256.txt"
install_replace_or_reinstall "$device" "$manager_package" \
  naruru/build/outputs/apk/debug/naruru-debug.apk >"$evidence/install-manager.txt"
install_replace_or_reinstall "$device" "$client_package" \
  testclient/build/outputs/apk/debug/testclient-debug.apk >"$evidence/install-client.txt"
adb -s "$device" shell am force-stop "$manager_package"
logcat_since="$(adb -s "$device" shell date +%m-%d_%H:%M:%S.000 \
  | tr -d '\r' | tr _ ' ')"

if adb -s "$device" shell "run-as '$manager_package' \
    test -e shared_prefs/rish-capability.xml"; then
  capability_state=present
  adb -s "$device" exec-out run-as "$manager_package" \
    cat shared_prefs/rish-capability.xml >"$DEVICE_STATE_DIR/rish-capability-before.xml"
else
  capability_state=absent
fi
capability_value="$(printf '%s' "$run_id" | sha256sum | cut -c1-43)"
capability_xml="<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"token\">$capability_value</string></map>"
capability_encoded="$(printf '%s' "$capability_xml" | base64 -w0)"
adb -s "$device" shell "run-as '$manager_package' sh -c \
  'mkdir -p shared_prefs; printf %s '$capability_encoded' | base64 -d \
  > shared_prefs/rish-capability.xml; chmod 600 shared_prefs/rish-capability.xml'"

adb -s "$device" push "build/server-$abi/liblibreluoka_server_jni.so" \
  /data/local/tmp/liblibreluoka_server_jni.so >/dev/null
adb -s "$device" push "build/server-$abi/libreluoka_process_launcher" \
  /data/local/tmp/libreluoka_process_launcher >/dev/null
adb -s "$device" push build/hybrid/classes.dex /data/local/tmp/libreluoka_hybrid.dex >/dev/null
adb -s "$device" shell chmod 0444 /data/local/tmp/liblibreluoka_server_jni.so \
  /data/local/tmp/libreluoka_hybrid.dex
adb -s "$device" shell chmod 0555 /data/local/tmp/libreluoka_process_launcher

client_uid="$(package_uid_for_user "$device" 0 "$client_package")"
client_digest="$(apk_signing_digest testclient/build/outputs/apk/debug/testclient-debug.apk)"
[[ -n "$client_uid" && -n "$client_digest" ]] || fail "client identity unavailable"
adb -s "$device" shell "printf '%s\\n' \
  'v2 allow 0 $client_uid $backend $client_package $client_digest' \
  'v2 allow 0 $client_uid $other_backend $client_package $client_digest' > '$persist_file'"
adb -s "$device" shell rm -f "$server_log"
backend_shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex \
  app_process /system/bin io.github.libreluoka.server.LibreLuokaHybridServer --authority='$authority' \
  --redeliver-ms=1000 >'$server_log' 2>&1 &"
wait_for_device_marker "$device" "$server_log" "server running; pid=" 30
wait_for_device_marker "$device" "$server_log" "sendBinder OK to $authority user=0" 30

server_pid="$(adb -s "$device" shell cat "$server_log" | tr -d '\r' \
  | sed -n 's/.*server running; pid=\([0-9][0-9]*\).*/\1/p' | tail -1)"
[[ "$server_pid" =~ ^[0-9]+$ ]] || fail "server pid unavailable"
check_backend_identity initial-server
fd_before="$(backend_shell "ls -1 /proc/$server_pid/fd" | wc -l | tr -d ' ')"
threads_before="$(backend_shell "ls -1 /proc/$server_pid/task" | wc -l | tr -d ' ')"

adb -s "$device" shell am force-stop "$client_package"
adb -s "$device" shell am start -W -n "$client_package/.MainActivity" \
  --es autotest rish --es probe-run "$run_id" >"$evidence/activity.txt"
for marker in RISH_PIPE_EOF_ENV_EXIT RISH_PTY_SIZE_ENV_EOF_EXIT RISH_CTRL_C; do
  found=0
  for _ in $(seq 1 45); do
    adb -s "$device" logcat -d -v brief -T "$logcat_since" \
      -s LibreLuokaClient:I '*:S' \
      >"$evidence/logcat.txt"
    if grep -F "$marker PASS run=$run_id" "$evidence/logcat.txt" >/dev/null; then
      found=1
      break
    fi
    if grep -F "RISH FAIL run=$run_id" "$evidence/logcat.txt" >/dev/null; then break; fi
    sleep 1
  done
  [[ "$found" == 1 ]] || fail "missing $marker"
done
! grep -F "RISH FAIL run=$run_id" "$evidence/logcat.txt" >/dev/null \
  || fail "client reported rish failure"

sleep 2
adb -s "$device" shell cat "$server_log" >"$evidence/server-log.txt"
natural="$(grep -c 'rish cleanup reason=natural' "$evidence/server-log.txt" || true)"
[[ "$natural" == 3 ]] || fail "expected three natural rish cleanups, got $natural"
launchers="$( { adb -s "$device" shell pidof libreluoka_process_launcher 2>/dev/null \
  || true; } | tr -d '\r' | wc -w | tr -d ' ')"
[[ "$launchers" == 0 ]] || fail "$launchers rish launchers remain"
fd_after="$(backend_shell "ls -1 /proc/$server_pid/fd" | wc -l | tr -d ' ')"
threads_after="$(backend_shell "ls -1 /proc/$server_pid/task" | wc -l | tr -d ' ')"
printf 'fd_before=%s\nfd_after=%s\nthreads_before=%s\nthreads_after=%s\n' \
  "$fd_before" "$fd_after" "$threads_before" "$threads_after" >"$evidence/resources.txt"
(( fd_after <= fd_before + 4 )) || fail "server fd count grew from $fd_before to $fd_after"
(( threads_after <= threads_before + 4 )) \
  || fail "server thread count grew from $threads_before to $threads_after"

wait_log() {
  local marker="$1" output="$2" found=0
  for _ in $(seq 1 45); do
    adb -s "$device" logcat -d -v brief -T "$logcat_since" \
      -s LibreLuokaClient:I '*:S' >"$output"
    if grep -F "$marker" "$output" >/dev/null; then found=1; break; fi
    sleep 1
  done
  [[ "$found" == 1 ]] || fail "missing log marker: $marker"
}

wait_pid_file() {
  local path="$1" pid=""
  for _ in $(seq 1 30); do
    pid="$(adb -s "$device" shell cat "$path" 2>/dev/null | tr -d '\r\n')"
    [[ "$pid" =~ ^[0-9]+$ ]] && { printf '%s\n' "$pid"; return; }
    sleep 1
  done
  fail "missing rish child pid at $path"
}

wait_pid_gone() {
  local pid="$1"
  for _ in $(seq 1 30); do
    backend_shell "kill -0 '$pid'" 2>/dev/null || return 0
    sleep 1
  done
  fail "rish child $pid remained alive"
}

terminal_run="$run_id-terminal-exit"
terminal_pid_path=/data/local/tmp/libreluoka-rish-terminal.pid
adb -s "$device" shell am force-stop "$client_package"
adb -s "$device" shell rm -f "$terminal_pid_path"
adb -s "$device" shell am start -W -n "$client_package/.MainActivity" \
  --es autotest rish-hold --es probe-run "$terminal_run" \
  --es descendant-path "$terminal_pid_path" >"$evidence/terminal-exit-activity.txt"
wait_log "RISH_HOLD_READY PASS run=$terminal_run" "$evidence/terminal-exit-logcat.txt"
terminal_pid="$(wait_pid_file "$terminal_pid_path")"
adb -s "$device" shell am force-stop "$client_package"
wait_pid_gone "$terminal_pid"
wait_for_device_marker "$device" "$server_log" \
  "rish cleanup reason=terminated caller=$client_uid:" 30

restart_run="$run_id-server-restart"
restart_pid_path=/data/local/tmp/libreluoka-rish-restart.pid
adb -s "$device" shell rm -f "$restart_pid_path"
adb -s "$device" shell am start -W -n "$client_package/.MainActivity" \
  --es autotest rish-hold --es probe-run "$restart_run" \
  --es descendant-path "$restart_pid_path" >"$evidence/restart-activity.txt"
wait_log "RISH_HOLD_READY PASS run=$restart_run" "$evidence/restart-logcat.txt"
restart_child_pid="$(wait_pid_file "$restart_pid_path")"
adb -s "$device" shell cat "$server_log" >"$evidence/server-log-before-restart.txt"
old_server_pid="$server_pid"
stop_test_server
wait_pid_gone "$restart_child_pid"
wait_pid_gone "$old_server_pid"

adb -s "$device" shell rm -f "$server_log"
backend_shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex \
  app_process /system/bin io.github.libreluoka.server.LibreLuokaHybridServer --authority='$authority' \
  --redeliver-ms=1000 >'$server_log' 2>&1 &"
wait_for_device_marker "$device" "$server_log" "server running; pid=" 30
wait_for_device_marker "$device" "$server_log" "sendBinder OK to $authority user=0" 30
server_pid="$(adb -s "$device" shell cat "$server_log" | tr -d '\r' \
  | sed -n 's/.*server running; pid=\([0-9][0-9]*\).*/\1/p' | tail -1)"
[[ "$server_pid" =~ ^[0-9]+$ && "$server_pid" != "$old_server_pid" ]] \
  || fail "server restart pid unavailable or unchanged"
check_backend_identity restarted-server
printf 'old_server_pid=%s\nheld_child_pid=%s\nnew_server_pid=%s\n' \
  "$old_server_pid" "$restart_child_pid" "$server_pid" >"$evidence/server-restart-pids.txt"

post_restart_run="$run_id-after-server-restart"
adb -s "$device" shell am force-stop "$client_package"
adb -s "$device" shell am start -W -n "$client_package/.MainActivity" \
  --es autotest rish --es probe-run "$post_restart_run" \
  >"$evidence/post-restart-activity.txt"
for marker in RISH_PIPE_EOF_ENV_EXIT RISH_PTY_SIZE_ENV_EOF_EXIT RISH_CTRL_C; do
  wait_log "$marker PASS run=$post_restart_run" "$evidence/post-restart-logcat.txt"
done
sleep 2
adb -s "$device" shell cat "$server_log" >"$evidence/server-log-after-restart.txt"
post_restart_natural="$(grep -c 'rish cleanup reason=natural' \
  "$evidence/server-log-after-restart.txt" || true)"
[[ "$post_restart_natural" == 3 ]] \
  || fail "expected three natural cleanups after server restart, got $post_restart_natural"

revoke_run="$run_id-revoke"
revoke_pid_path=/data/local/tmp/libreluoka-rish-revoke.pid
adb -s "$device" shell am force-stop "$client_package"
adb -s "$device" shell rm -f "$revoke_pid_path"
adb -s "$device" shell am start -W -n "$client_package/.MainActivity" \
  --es autotest rish-hold --es probe-run "$revoke_run" \
  --es descendant-path "$revoke_pid_path" >"$evidence/revoke-activity.txt"
wait_log "RISH_HOLD_READY PASS run=$revoke_run" "$evidence/revoke-logcat.txt"
revoke_pid="$(wait_pid_file "$revoke_pid_path")"
adb -s "$device" shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex \
  app_process /system/bin io.github.libreluoka.server.LibreLuokaManager '$manager_package.shizuku' exact \
  0 '$client_uid' '$client_package' '$client_digest' '$grant_mode' deny" >"$evidence/deny.txt"
wait_pid_gone "$revoke_pid"

denied_run="$run_id-denied"
adb -s "$device" shell am force-stop "$client_package"
adb -s "$device" shell am start -W -n "$client_package/.MainActivity" \
  --es autotest rish-denied --es probe-run "$denied_run" >"$evidence/denied-activity.txt"
wait_log "RISH_DENIED PASS run=$denied_run" "$evidence/denied-logcat.txt"

permit_run="$run_id-permit"
adb -s "$device" shell am force-stop "$client_package"
adb -s "$device" shell am start -W -n "$client_package/.MainActivity" \
  --es autotest rish-permit --es probe-run "$permit_run" \
  --es rish-capability "$capability_value" >"$evidence/permit-activity.txt"
wait_log "RISH_PERMIT PASS run=$permit_run" "$evidence/permit-logcat.txt"

permit_hold_run="$run_id-permit-hold"
permit_pid_path=/data/local/tmp/libreluoka-rish-permit.pid
adb -s "$device" shell am force-stop "$client_package"
adb -s "$device" shell rm -f "$permit_pid_path"
adb -s "$device" shell am start -W -n "$client_package/.MainActivity" \
  --es autotest rish-permit-hold --es probe-run "$permit_hold_run" \
  --es rish-capability "$capability_value" --es descendant-path "$permit_pid_path" \
  >"$evidence/permit-hold-activity.txt"
wait_log "RISH_PERMIT_HOLD_READY PASS run=$permit_hold_run" \
  "$evidence/permit-hold-logcat.txt"
permit_pid="$(wait_pid_file "$permit_pid_path")"
adb -s "$device" shell am force-stop "$client_package"
wait_pid_gone "$permit_pid"
wait_for_device_marker "$device" "$server_log" \
  "rish permit died caller=$client_uid:" 30

adb -s "$device" push build/rish-java/dex/classes.dex \
  /data/local/tmp/libreluoka-rish-client.dex >/dev/null
adb -s "$device" push "build/rish-$abi/liblibreluoka_rish.so" \
  /data/local/tmp/liblibreluoka_rish.so >/dev/null
app_data_dir="$(adb -s "$device" shell run-as "$client_package" pwd | tr -d '\r')"
[[ "$app_data_dir" == /data/*/"$client_package" ]] \
  || fail "unexpected test-client data directory: $app_data_dir"
client_rish_dir="$app_data_dir/cache/libreluoka-rish-test-$run_id"
adb -s "$device" shell run-as "$client_package" mkdir -p "$client_rish_dir"
adb -s "$device" shell "cat /data/local/tmp/libreluoka-rish-client.dex \
  | run-as '$client_package' sh -c 'cat > \"$client_rish_dir/rish.dex\"'"
adb -s "$device" shell "cat /data/local/tmp/liblibreluoka_rish.so \
  | run-as '$client_package' sh -c 'cat > \"$client_rish_dir/liblibreluoka_rish.so\"'"
adb -s "$device" shell run-as "$client_package" chmod 0444 \
  "$client_rish_dir/rish.dex" "$client_rish_dir/liblibreluoka_rish.so"
standalone_script="$(printf '%s\n' \
  '#!/system/bin/sh' \
  "export CLASSPATH='$client_rish_dir/rish.dex'" \
  "export LIBRELUOKA_RISH_LIBRARY='$client_rish_dir/liblibreluoka_rish.so'" \
  "export LIBRELUOKA_RISH_CAPABILITY='$capability_value'" \
  "export RISH_APPLICATION_ID='$client_package'" \
  "export RISH_STANDALONE='ENV_OK'" \
  "exec app_process /system/bin io.github.libreluoka.rish.RishMain -c \
  'echo RISH_STANDALONE_OK:\$RISH_STANDALONE; printf RISH_STANDALONE_UID:; /system/bin/id -u; exit 31'")"
standalone_encoded="$(printf '%s' "$standalone_script" | base64 -w0)"
adb -s "$device" shell "printf %s '$standalone_encoded' | base64 -d \
  | run-as '$client_package' sh -c 'cat > \"$client_rish_dir/run.sh\"'"
adb -s "$device" shell run-as "$client_package" chmod 0500 "$client_rish_dir/run.sh"
trap - ERR
set +e
adb -s "$device" shell run-as "$client_package" sh "$client_rish_dir/run.sh" \
  >"$evidence/standalone-client.txt" 2>&1
standalone_exit=$?
set -e
trap 'echo "FAIL: line $LINENO: $BASH_COMMAND" >&2' ERR
[[ "$standalone_exit" == 31 ]] \
  || fail "standalone rish exit=$standalone_exit"
grep -F 'RISH_STANDALONE_OK:ENV_OK' "$evidence/standalone-client.txt" >/dev/null \
  || fail "standalone rish output missing"
grep -Fx "RISH_STANDALONE_UID:$expected_server_uid" "$evidence/standalone-client.txt" >/dev/null \
  || fail "standalone rish UID differs from requested backend"

manager_pid="$(adb -s "$device" shell pidof "$manager_package" | tr -d '\r')"
[[ "$manager_pid" =~ ^[0-9]+$ ]] || fail "manager pid unavailable before cold bootstrap"
paused_server_pid="$server_pid"
backend_shell "kill -STOP '$paused_server_pid'"
adb -s "$device" shell run-as "$manager_package" kill -KILL "$manager_pid"
cold_logcat_since="$(adb -s "$device" shell date +%m-%d_%H:%M:%S.000 \
  | tr -d '\r' | tr _ ' ')"
adb -s "$device" shell run-as "$client_package" sh "$client_rish_dir/run.sh" \
  >"$evidence/cold-bootstrap-client.txt" 2>&1 &
cold_client_host_pid=$!
cold_waiting=0
for _ in $(seq 1 30); do
  cold_manager_pid="$( { adb -s "$device" shell pidof "$manager_package" || true; } \
    | tr -d '\r')"
  adb -s "$device" logcat -d -v brief -T "$cold_logcat_since" \
    -s NaruruBridge:I '*:S' >"$evidence/cold-bootstrap-logcat.txt"
  if [[ "$cold_manager_pid" =~ ^[0-9]+$ && "$cold_manager_pid" != "$manager_pid" ]] \
      && grep -E "NaruruBridge\([ ]*$cold_manager_pid\): Waiting for rish server delivery" \
        "$evidence/cold-bootstrap-logcat.txt" >/dev/null; then
    cold_waiting=1
    break
  fi
  sleep 0.1
done
backend_shell "kill -CONT '$paused_server_pid'"
paused_server_pid=""
trap - ERR
set +e
wait "$cold_client_host_pid"
cold_client_exit=$?
set -e
trap 'echo "FAIL: line $LINENO: $BASH_COMMAND" >&2' ERR
cold_client_host_pid=""
[[ "$cold_waiting" == 1 ]] || fail "cold bootstrap did not wait for server delivery"
[[ "$cold_client_exit" == 31 ]] || fail "cold bootstrap exit=$cold_client_exit"
grep -F 'RISH_STANDALONE_OK:ENV_OK' "$evidence/cold-bootstrap-client.txt" >/dev/null \
  || fail "cold bootstrap output missing"
printf 'old_manager_pid=%s\nnew_manager_pid=%s\nserver_pid=%s\nexit=%s\n' \
  "$manager_pid" "$cold_manager_pid" "$server_pid" "$cold_client_exit" \
  >"$evidence/cold-bootstrap-pids.txt"

interactive_script="$(printf '%s\n' \
  '#!/system/bin/sh' \
  "export CLASSPATH='$client_rish_dir/rish.dex'" \
  "export LIBRELUOKA_RISH_LIBRARY='$client_rish_dir/liblibreluoka_rish.so'" \
  "export LIBRELUOKA_RISH_CAPABILITY='$capability_value'" \
  "export RISH_APPLICATION_ID='$client_package'" \
  "export RISH_STANDALONE='PTY_ENV_OK'" \
  'exec app_process /system/bin io.github.libreluoka.rish.RishMain')"
interactive_encoded="$(printf '%s' "$interactive_script" | base64 -w0)"
adb -s "$device" shell "printf %s '$interactive_encoded' | base64 -d \
  | run-as '$client_package' sh -c 'cat > \"$client_rish_dir/run-interactive.sh\"'"
adb -s "$device" shell run-as "$client_package" chmod 0500 \
  "$client_rish_dir/run-interactive.sh"
pty_command="stty rows 41 cols 121; exec adb -s $device shell -t \
  \"run-as $client_package sh $client_rish_dir/run-interactive.sh\""
trap - ERR
set +e
{
  sleep 2
  printf 'stty size\recho RISH_STANDALONE_PTY:$RISH_STANDALONE\rexit 33\r'
} | script -qefc "$pty_command" "$evidence/standalone-pty.txt" >/dev/null
standalone_pty_exit="${PIPESTATUS[1]}"
set -e
trap 'echo "FAIL: line $LINENO: $BASH_COMMAND" >&2' ERR
[[ "$standalone_pty_exit" == 33 ]] \
  || fail "standalone rish PTY exit=$standalone_pty_exit"
grep -F '41 121' "$evidence/standalone-pty.txt" >/dev/null \
  || fail "standalone rish PTY size missing"
grep -F 'RISH_STANDALONE_PTY:PTY_ENV_OK' "$evidence/standalone-pty.txt" >/dev/null \
  || fail "standalone rish PTY environment missing"
trap - ERR
set +e
{
  sleep 2
  printf "trap 'echo RISH_STANDALONE_CTRL_C; exit 42' INT\r"
  printf 'echo RISH_STANDALONE_READY\r'
  sleep 1
  printf '\003'
  sleep 1
} | script -qefc "$pty_command" "$evidence/standalone-ctrl-c.txt" >/dev/null
standalone_ctrl_c_exit="${PIPESTATUS[1]}"
set -e
trap 'echo "FAIL: line $LINENO: $BASH_COMMAND" >&2' ERR
[[ "$standalone_ctrl_c_exit" == 42 ]] \
  || fail "standalone rish Ctrl-C exit=$standalone_ctrl_c_exit"
grep -F 'RISH_STANDALONE_READY' "$evidence/standalone-ctrl-c.txt" >/dev/null \
  || fail "standalone rish Ctrl-C readiness missing"
grep -F 'RISH_STANDALONE_CTRL_C' "$evidence/standalone-ctrl-c.txt" >/dev/null \
  || fail "standalone rish Ctrl-C marker missing"

adb -s "$device" shell run-as "$client_package" rm -rf "$client_rish_dir"
client_rish_dir=""
adb -s "$device" shell rm -f /data/local/tmp/libreluoka-rish-client.dex \
  /data/local/tmp/liblibreluoka_rish.so

adb -s "$device" shell cat "$server_log" >"$evidence/server-log-after-restart-final.txt"
cat "$evidence/server-log-before-restart.txt" \
  "$evidence/server-log-after-restart-final.txt" >"$evidence/server-log-final.txt"
terminated="$(grep -c 'rish cleanup reason=terminated' "$evidence/server-log-final.txt" || true)"
(( terminated >= 2 )) || fail "expected terminal-exit and revoke cleanup, got $terminated"
adb -s "$device" shell rm -f "$terminal_pid_path" "$restart_pid_path" \
  "$revoke_pid_path" "$permit_pid_path" "$rotate_pid_path"

echo "PASS: rish pipes, PTY, environment, EOF, exit, resize, Ctrl-C, terminal exit, server restart, revoke, exported permit, standalone client and capability rotation"
