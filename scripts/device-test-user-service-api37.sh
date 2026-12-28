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

package_name="io.github.libreluoka.testclient"
authority="$package_name.shizuku"
server_log="/data/local/tmp/libreluoka-user-service.log"
created_user=""
split_fixture_dir="scripts/fixtures/user-service-split"
split_fixture_tmp=""

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

cleanup() {
  local status=$?
  local cleanup_failed=0
  kill_user_service_procs || true
  stop_hybrid_server "$device" || { status=1; cleanup_failed=1; }
  device_state_restore 0 "$cleanup_failed" defer || { status=1; cleanup_failed=1; }
  if [[ -n "$created_user" ]]; then
    adb -s "$device" shell pm remove-user "$created_user" >/dev/null || { status=1; cleanup_failed=1; }
  fi
  if [[ -n "$split_fixture_tmp" ]]; then
    rm -rf "$split_fixture_tmp"
  fi
  device_state_finish_restore "$status" "$cleanup_failed" || status=1
  return "$status"
}
trap cleanup EXIT INT TERM

wait_for_logcat_marker() {
  local marker="$1" attempt
  for attempt in $(seq 1 90); do
    if adb -s "$device" logcat -d -v brief -s LibreLuokaUserServiceProbe:I '*:S' \
      | tr -d '\r' | grep -F "$marker" >/dev/null; then
      return 0
    fi
    sleep 1
  done
  echo "FAIL: timed out waiting for logcat marker '$marker'" >&2
  adb -s "$device" logcat -d -v time -s LibreLuokaUserServiceProbe:I '*:S' >&2
  return 1
}

wait_for_logcat_marker_count() {
  local marker="$1" expected="$2" attempt count
  for attempt in $(seq 1 90); do
    count="$(adb -s "$device" logcat -d -v brief -s LibreLuokaUserServiceProbe:I '*:S' \
      | tr -d '\r' | awk -v marker="$marker" \
        'index($0, marker) > 0 { count++ } END { print count + 0 }')"
    if [[ "$count" -ge "$expected" ]]; then
      return 0
    fi
    sleep 1
  done
  echo "FAIL: observed fewer than $expected logcat markers '$marker'" >&2
  adb -s "$device" logcat -d -v time -s LibreLuokaUserServiceProbe:I '*:S' >&2
  return 1
}

server_log_lines() {
  adb -s "$device" shell "wc -l < '$server_log'" 2>/dev/null | tr -d '\r' | tr -d ' '
}

wait_for_server_log_after() {
  local marker="$1" before="$2" timeout="$3" attempt count
  for attempt in $(seq 1 "${timeout:-30}"); do
    count="$(adb -s "$device" shell cat "$server_log" 2>/dev/null | tr -d '\r' \
      | awk -v b="$before" 'index($0,"'"$marker"'")>0 && NR>b{c++} END{print c+0}')"
    if [[ "${count:-0}" -gt 0 ]]; then return 0; fi
    sleep 1
  done
  return 1
}

count_server_log_after() {
  local marker="$1" before="$2"
  adb -s "$device" shell cat "$server_log" 2>/dev/null | tr -d '\r' \
    | awk -v b="$before" 'index($0,"'"$marker"'")>0 && NR>b{c++} END{print c+0}'
}

user_service_procs() {
  # The launched User Service process gets a nice-name of
  # "<package>:demo-<tag>" via --nice-name, so match that prefix
  # instead of the DemoUserService class name (which never appears in ps).
  adb -s "$device" shell ps -A 2>/dev/null \
    | grep -F "io.github.libreluoka.testclient:demo-" | grep -v -F 'grep' \
    | wc -l | tr -d ' '
}

wait_for_no_user_service_procs() {
  local attempt
  for attempt in $(seq 1 30); do
    [[ "$(user_service_procs)" -eq 0 ]] && return 0
    sleep 1
  done
  return 1
}

kill_user_service_procs() {
  adb -s "$device" shell "pkill -f 'io.github.libreluoka.testclient:demo-'" >/dev/null 2>&1 || true
}

kill_app_main() {
  local pids p
  pids="$(adb -s "$device" shell pidof "$package_name" 2>/dev/null | tr -d '\r')"
  for p in $pids; do
    [[ -n "$p" ]] || continue
    adb -s "$device" shell kill -9 "$p" >/dev/null 2>&1 || true
  done
}

resolve_work_user() {
  local user
  user="$(adb -s "$device" shell dumpsys user \
    | awk '
        /UserInfo\{/ {
          current = $0
          sub(/^.*UserInfo\{/, "", current)
          sub(/:.*/, "", current)
        }
        /Type: .*usertype\.profile\.MANAGED/ && !found { print current; found = 1 }
      ' | tr -d '\r')"
  if [[ -n "$user" ]]; then
    work_user="$user"
    return
  fi
  local output
  output="$(adb -s "$device" shell pm create-user \
    --profileOf 0 --managed 'LibreLuoka Test Profile' | tr -d '\r')"
  user="$(printf '%s\n' "$output" \
    | sed -n 's/.*user id \([0-9][0-9]*\).*/\1/p')"
  [[ -n "$user" ]] || fail "could not create a managed work profile: $output"
  created_user="$user"
  work_user="$user"
}

start_server() {
  stop_hybrid_server "$device"
  adb -s "$device" shell rm -f "$server_log"
  adb -s "$device" shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex \
    app_process /system/bin io.github.libreluoka.server.LibreLuokaHybridServer \
    --authority='$authority' --redeliver-ms=1000 \
    >'$server_log' 2>&1 &"
  wait_for_device_marker "$device" "$server_log" "server running; pid=" 30
}

[[ "$(adb -s "$device" shell getprop ro.build.version.sdk | tr -d '\r')" == 37 ]] \
  || fail "device is not API 37"
device_state_snapshot_package "$device" "$package_name"
scripts/build-hybrid.sh "$abi"
gradle_cmd :testclient:clean :testclient:assembleDebug
base_apk="testclient/build/outputs/apk/debug/testclient-debug.apk"
[[ -f "$base_apk" ]] || fail "base testclient APK was not produced"

split_fixture_tmp="$(mktemp -d)"
aapt2="$(find "$ANDROID_HOME/build-tools" -type f -name aapt2 | sort -V | tail -n1)"
apksigner="$(find "$ANDROID_HOME/build-tools" -type f -name apksigner | sort -V | tail -n1)"
android_jar="$ANDROID_HOME/platforms/android-37.0/android.jar"
debug_keystore="$ANDROID_USER_HOME/debug.keystore"
[[ -n "$aapt2" && -n "$apksigner" && -f "$android_jar" \
    && -f "$debug_keystore" ]] \
  || fail "Android build-tools fixture prerequisites are unavailable"
"$aapt2" compile --dir "$split_fixture_dir/res" \
  -o "$split_fixture_tmp/resources.zip"
"$aapt2" link --manifest "$split_fixture_dir/AndroidManifest.xml" -I "$android_jar" \
  -o "$split_fixture_tmp/unused-base.apk" \
  --split "$split_fixture_tmp/config.xxhdpi.apk:xxhdpi" \
  "$split_fixture_tmp/resources.zip"
bash "$apksigner" sign --ks "$debug_keystore" --ks-key-alias androiddebugkey \
  --ks-pass pass:android --key-pass pass:android "$split_fixture_tmp/config.xxhdpi.apk"
adb -s "$device" install-multiple -r "$base_apk" "$split_fixture_tmp/config.xxhdpi.apk" \
  >/dev/null

paths="$(adb -s "$device" shell pm path "$package_name" | tr -d '\r')"
[[ "$(printf '%s\n' "$paths" | grep -c '^package:')" -ge 2 ]] \
  || fail "user 0 does not expose base plus split APK paths"

work_user=""
resolve_work_user
[[ -n "$work_user" && "$work_user" != 0 ]] || fail "invalid work-profile id"
if [[ -z "$created_user" ]]; then
  device_state_record_user_state "$device" "$work_user"
fi
adb -s "$device" shell am start-user -w "$work_user" >/dev/null
device_state_record_package_user "$device" "$work_user" "$package_name"
if [[ -z "$(package_uid_for_user "$device" "$work_user" "$package_name")" ]]; then
  adb -s "$device" shell cmd package install-existing \
    --user "$work_user" "$package_name" >/dev/null \
    || fail "could not expose testclient in work profile $work_user"
fi

owner_uid="$(package_uid_for_user "$device" 0 "$package_name")"
work_uid="$(package_uid_for_user "$device" "$work_user" "$package_name")"
[[ -n "$owner_uid" && -n "$work_uid" && "$owner_uid" != "$work_uid" ]] \
  || fail "owner/work profile package UIDs are not distinct"
package_digest="$(apk_signing_digest "$base_apk")"
[[ -n "$package_digest" ]] || fail "cannot resolve testclient signing digest"

adb -s "$device" push "build/server-$abi/liblibreluoka_server_jni.so" \
  /data/local/tmp/liblibreluoka_server_jni.so >/dev/null
adb -s "$device" push "build/server-$abi/libreluoka_process_launcher" \
  /data/local/tmp/libreluoka_process_launcher >/dev/null
adb -s "$device" push build/hybrid/classes.dex \
  /data/local/tmp/libreluoka_hybrid.dex >/dev/null
adb -s "$device" shell chmod 0444 /data/local/tmp/liblibreluoka_server_jni.so \
  /data/local/tmp/libreluoka_hybrid.dex
adb -s "$device" shell chmod 0555 /data/local/tmp/libreluoka_process_launcher
adb -s "$device" shell "cat >/data/local/tmp/libreluoka_grants_persist.txt <<'EOF'
v2 allow 0 $owner_uid shell $package_name $package_digest
v2 allow $work_user $work_uid shell $package_name $package_digest
EOF
chmod 0600 /data/local/tmp/libreluoka_grants_persist.txt"

adb -s "$device" shell am force-stop --user 0 "$package_name"
adb -s "$device" shell am force-stop --user "$work_user" "$package_name"
# Dismiss any leftover foreground UI (e.g. naruru permission dialog or
# systemui package-update overlay) so the testclient activity can launch.
adb -s "$device" shell am force-stop moe.shizuku.privileged.api 2>/dev/null || true
adb -s "$device" shell input keyevent 4 2>/dev/null || true
adb -s "$device" logcat -c
start_server
wait_for_device_marker "$device" "$server_log" "sendBinder OK to $authority user=0" 30
wait_for_device_marker "$device" "$server_log" \
  "sendBinder OK to $authority user=$work_user" 30

adb -s "$device" shell am start -W --user 0 \
  -n "$package_name/.MainActivity" -e autotest user-service-pending-peek >/dev/null
wait_for_logcat_marker "USERSERVICE pending_peek=pass result=-1 user=0"
echo "USER_SERVICE_PENDING_PEEK PASS"
adb -s "$device" shell am force-stop --user 0 "$package_name"

adb -s "$device" shell am start -W --user 0 \
  -n "$package_name/.MainActivity" -e autotest user-service-shared >/dev/null
wait_for_logcat_marker "USERSERVICE shared_pid="
adb -s "$device" shell am broadcast --user "$work_user" --receiver-foreground \
  -a "$package_name.USER_SERVICE_PROBE" \
  -n "$package_name/.UserServiceProbeReceiver" \
  --es probe-mode shared-join >/dev/null
wait_for_logcat_marker "USERSERVICE shared_pid="
shared_lines="$(adb -s "$device" logcat -d -v brief \
  -s LibreLuokaUserServiceProbe:I '*:S' | tr -d '\r' \
  | grep -F 'USERSERVICE shared_pid=')"
owner_shared_pid="$(printf '%s\n' "$shared_lines" \
  | sed -n 's/.*shared_pid=\([0-9][0-9]*\) user=0.*/\1/p' | tail -n1)"
work_shared_pid="$(printf '%s\n' "$shared_lines" \
  | sed -n "s/.*shared_pid=\([0-9][0-9]*\) user=$work_user.*/\1/p" | tail -n1)"
[[ -n "$owner_shared_pid" && "$owner_shared_pid" == "$work_shared_pid" ]] \
  || fail "owner/work profiles did not share one User Service process"
echo "USER_SERVICE_CROSS_USER_SHARED PASS"

# Revoking only the work-profile participant must remove its direct Binder by
# force-stopping that profile's package while leaving the main user's shared
# service usable. Regrant afterward so the rest of the matrix starts cleanly.
adb -s "$device" shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex \
  app_process /system/bin io.github.libreluoka.server.LibreLuokaManager '$authority' deny '$work_uid'" >/dev/null
for _ in $(seq 1 30); do
  if ! adb -s "$device" shell ps -A -o UID,NAME 2>/dev/null | tr -d '\r' \
      | awk -v uid="$work_uid" -v name="$package_name" \
        '$1 == uid && $2 == name { found = 1 } END { exit !found }'; then
    break
  fi
  sleep 1
done
if adb -s "$device" shell ps -A -o UID,NAME 2>/dev/null | tr -d '\r' \
    | awk -v uid="$work_uid" -v name="$package_name" \
      '$1 == uid && $2 == name { found = 1 } END { exit !found }'; then
  fail "revoked work-profile client process remained alive"
fi
adb -s "$device" shell am broadcast --user 0 --receiver-foreground \
  -a "$package_name.USER_SERVICE_PROBE" \
  -n "$package_name/.UserServiceProbeReceiver" \
  --es probe-mode shared-check >/dev/null
wait_for_logcat_marker "USERSERVICE shared_survived_revoke=pass user=0 pid=$owner_shared_pid"
adb -s "$device" shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex \
  app_process /system/bin io.github.libreluoka.server.LibreLuokaManager '$authority' grant '$work_uid'" >/dev/null
echo "USER_SERVICE_CROSS_USER_REVOKE PASS"
adb -s "$device" shell am force-stop --user 0 "$package_name"
adb -s "$device" shell am force-stop --user "$work_user" "$package_name"

adb -s "$device" shell am start -W --user 0 \
  -n "$package_name/.MainActivity" -e autotest user-service >/dev/null
wait_for_logcat_marker "USERSERVICE lifecycle=pass user=0"
adb -s "$device" shell am broadcast --user "$work_user" --receiver-foreground \
  -a "$package_name.USER_SERVICE_PROBE" \
  -n "$package_name/.UserServiceProbeReceiver" >/dev/null
wait_for_logcat_marker "USERSERVICE lifecycle=pass user=$work_user"
wait_for_logcat_marker "USERSERVICE no_create=pass user=0"
wait_for_logcat_marker "USERSERVICE version_replace=pass user=0"
wait_for_logcat_marker "USERSERVICE no_create=pass user=$work_user"
wait_for_logcat_marker "USERSERVICE version_replace=pass user=$work_user"
wait_for_logcat_marker "USERSERVICE context=ready user=0"
wait_for_logcat_marker "USERSERVICE context=ready user=$work_user"
wait_for_logcat_marker_count "USERSERVICE destroy=observed pid=" 4

# Dismiss any foreground overlay between probe phases so the next
# autotest launch is not blocked by BAL/error 101.
adb -s "$device" shell input keyevent 4 2>/dev/null || true

wait_for_device_marker "$device" "$server_log" "addUserService: user=0" 45
wait_for_device_marker "$device" "$server_log" "addUserService: user=$work_user" 45
owner_token="$(adb -s "$device" shell cat "$server_log" | tr -d '\r' \
  | sed -n 's/.*addUserService: started, user=0 token=\([^ ]*\).*/\1/p' | head -n1)"
work_token="$(adb -s "$device" shell cat "$server_log" | tr -d '\r' \
  | sed -n "s/.*addUserService: started, user=$work_user token=\([^ ]*\).*/\1/p" \
  | head -n1)"
[[ -n "$owner_token" && -n "$work_token" && "$owner_token" != "$work_token" ]] \
  || fail "attach tokens did not map to distinct user-qualified records"

# Match PackageManager paths to those seen by the running service's Context.
for user in 0 "$work_user"; do
  paths="$(adb -s "$device" shell pm path --user "$user" "$package_name" | tr -d '\r')"
  [[ "$(grep -c '^package:' <<<"$paths")" -ge 2 ]] || fail "missing split APK for user $user"
  while IFS= read -r entry; do
    wait_for_logcat_marker "USERSERVICE apk user=$user path=${entry#package:}"
  done <<<"$paths"
done
echo "USER_SERVICE_LIFECYCLE PASS"

wait_for_logcat_marker "USERSERVICE owner_negative=pass user=0"
wait_for_logcat_marker "USERSERVICE owner_negative=pass user=$work_user"
echo "USER_SERVICE_OWNER_NEGATIVE PASS"

owner_records="$(adb -s "$device" shell cat "$server_log" | tr -d '\r' \
  | grep -Fc "user=0" || true)"
work_records="$(adb -s "$device" shell cat "$server_log" | tr -d '\r' \
  | grep -Fc "user=$work_user" || true)"
[[ "$owner_records" -gt 0 && "$work_records" -gt 0 ]] \
  || fail "server log did not preserve distinct user-qualified activity"
if adb -s "$device" logcat -d -v brief | grep -Fq "USERSERVICE FAIL"; then
  fail "a User Service probe emitted FAIL"
fi
echo "USER_SERVICE_MULTIUSER PASS"

adb -s "$device" shell am force-stop --user 0 "$package_name"
adb -s "$device" logcat -c
adb -s "$device" shell am start -W --user 0 \
  -n "$package_name/.MainActivity" -e autotest user-service-slow-destroy >/dev/null
wait_for_logcat_marker "USERSERVICE slow_destroy_cleanup=complete"
wait_for_logcat_marker "USERSERVICE slow_destroy=pass user=0"
echo "USER_SERVICE_SLOW_DESTROY PASS"
wait_for_logcat_marker "USERSERVICE stalled_destroy=received"
wait_for_logcat_marker "USERSERVICE stalled_destroy=pass user=0"
echo "USER_SERVICE_STALLED_DESTROY PASS"

adb -s "$device" shell am force-stop --user 0 "$package_name"
adb -s "$device" logcat -c
adb -s "$device" shell am start -W --user 0 \
  -n "$package_name/.MainActivity" -e autotest user-service-stdout-flood >/dev/null
wait_for_logcat_marker "USERSERVICE stdout_flood=pass bytes=1048576"
wait_for_logcat_marker "USERSERVICE stdout_flood_client=pass user=0"
echo "USER_SERVICE_STDOUT_FLOOD PASS"

# --- Gaps: client death / daemon survival / server death / 32-bit ---
kill_user_service_procs
start_server
wait_for_device_marker "$device" "$server_log" "sendBinder OK to $authority user=0" 30

# Gap A: a non-daemon client's death removes the User Service record and kills
# its launched process.
adb -s "$device" shell am force-stop --user 0 "$package_name" >/dev/null 2>&1 || true
adb -s "$device" shell input keyevent 4 2>/dev/null || true
adb -s "$device" shell am start -W --user 0 -n "$package_name/.MainActivity" \
  -e autotest user-service-nondaemon >/dev/null
wait_for_logcat_marker "USERSERVICE nondaemon_bound=pass user=0"
nd_before="$(server_log_lines)"
kill_app_main
if ! wait_for_server_log_after "retireUserService: token=" "$nd_before" 30; then
  fail "non-daemon client death did not remove the User Service record"
fi
if ! wait_for_no_user_service_procs; then
  fail "non-daemon User Service process survived client death"
fi
echo "USER_SERVICE_NONDAEMON_DEATH PASS"

# Gap B: a daemon User Service must survive its client's death.
adb -s "$device" shell am force-stop --user 0 "$package_name" >/dev/null 2>&1 || true
adb -s "$device" shell input keyevent 4 2>/dev/null || true
adb -s "$device" shell am start -W --user 0 -n "$package_name/.MainActivity" \
  -e autotest user-service-daemon >/dev/null
wait_for_logcat_marker "USERSERVICE daemon_bound=pass user=0"
d_before="$(server_log_lines)"
sleep 15
if [[ "$(count_server_log_after "retireUserService: token=" "$d_before")" -gt 0 ]]; then
  fail "daemon User Service was destroyed when its client died"
fi
if [[ "$(user_service_procs)" -lt 1 ]]; then
  fail "daemon User Service process did not survive client death"
fi
echo "USER_SERVICE_DAEMON_SURVIVE PASS"

# The last participant's Binder is gone, but revocation still owns the idle daemon.
d_before="$(server_log_lines)"
adb -s "$device" shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex \
  app_process /system/bin io.github.libreluoka.server.LibreLuokaManager '$authority' deny '$owner_uid'" >/dev/null
wait_for_server_log_after "reason=OWNER_REVOKED" "$d_before" 15 \
  || fail "revocation did not retire the idle daemon"
wait_for_no_user_service_procs || fail "idle daemon survived revocation"
adb -s "$device" shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex \
  app_process /system/bin io.github.libreluoka.server.LibreLuokaManager '$authority' grant '$owner_uid'" >/dev/null
echo "USER_SERVICE_DAEMON_REVOKE PASS"

# Gap C: server death is observed by the client, then the client reconnects.
adb -s "$device" shell am force-stop --user 0 "$package_name" >/dev/null 2>&1 || true
adb -s "$device" shell input keyevent 4 2>/dev/null || true
adb -s "$device" shell am start -W --user 0 -n "$package_name/.MainActivity" \
  -e autotest user-service-server-death >/dev/null
wait_for_logcat_marker "USERSERVICE server_death_bound=pass user=0"
sd_before="$(server_log_lines)"
server_pid="$(for p in $(adb -s "$device" shell pidof app_process 2>/dev/null | tr -d '\r'); do
  if adb -s "$device" shell "cat /proc/$p/cmdline 2>/dev/null" 2>/dev/null \
      | tr -d '\0' | grep -q LibreLuokaHybridServer; then
    echo "$p"; break
  fi
done)"
[[ -n "$server_pid" ]] || fail "could not locate the running hybrid server pid"
adb -s "$device" shell kill -9 "$server_pid" >/dev/null 2>&1 || true
wait_for_logcat_marker "USERSERVICE server_death_observed=pass user=0"
start_server
wait_for_logcat_marker "USERSERVICE reconnect=pass user=0"
echo "USER_SERVICE_SERVER_DEATH PASS"

# Gap D: a 32-bit reservation is rejected before any record or process is made.
bit32_before="$(server_log_lines)"
adb -s "$device" shell am force-stop --user 0 "$package_name" >/dev/null 2>&1 || true
adb -s "$device" shell input keyevent 4 2>/dev/null || true
adb -s "$device" shell am start -W --user 0 -n "$package_name/.MainActivity" \
  -e autotest user-service-bit32 >/dev/null
wait_for_logcat_marker "USERSERVICE bit32_rejected=pass user=0"
if ! wait_for_server_log_after "REJECTED 32-bit app_process32 unavailable package=" \
    "$bit32_before" 30; then
  fail "server did not record a 32-bit rejection"
fi
echo "USER_SERVICE_32BIT_REJECT PASS"

adb -s "$device" shell am force-stop --user 0 "$package_name"
adb -s "$device" logcat -c
adb -s "$device" shell am start -W --user 0 \
  -n "$package_name/.MainActivity" -e autotest user-service-debuggable >/dev/null
wait_for_logcat_marker "USERSERVICE debug_pids=pass normal="
debug_line="$(adb -s "$device" logcat -d -v brief -s LibreLuokaUserServiceProbe:I '*:S' \
  | tr -d '\r' | grep -F 'USERSERVICE debug_pids=pass normal=' | tail -n1)"
normal_pid="$(printf '%s\n' "$debug_line" | sed -n 's/.*normal=\([0-9][0-9]*\).*/\1/p')"
debug_pid="$(printf '%s\n' "$debug_line" | sed -n 's/.*debug=\([0-9][0-9]*\).*/\1/p')"
[[ -n "$normal_pid" && -n "$debug_pid" ]] || fail "could not parse User Service debug PIDs"
jdwp_pids="$(timeout 2s adb -s "$device" jdwp 2>/dev/null | tr -d '\r' || true)"
printf '%s\n' "$jdwp_pids" | grep -Fx "$debug_pid" >/dev/null \
  || fail "debuggable User Service PID $debug_pid is absent from adb jdwp"
if printf '%s\n' "$jdwp_pids" | grep -Fx "$normal_pid" >/dev/null; then
  fail "non-debuggable User Service PID $normal_pid unexpectedly appears in adb jdwp"
fi
echo "USER_SERVICE_DEBUGGABLE PASS"
