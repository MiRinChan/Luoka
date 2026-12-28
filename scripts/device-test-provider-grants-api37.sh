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
package_name="io.github.libreluoka.testclient"
manager_package="moe.shizuku.privileged.api"
server_log="/data/local/tmp/libreluoka-provider-grants.log"
persist_file="/data/local/tmp/libreluoka_grants_provider_test_$$.txt"
custom_grants="/data/local/tmp/libreluoka_grants_custom_$$.txt"
secondary_user=""
evidence="build/device-evidence/provider-grants-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$evidence"
work_user="$(adb -s "$device" shell dumpsys user | awk '
  /UserInfo\{/ { user=$0; sub(/^.*UserInfo\{/, "", user); sub(/:.*/, "", user) }
  /Type: .*usertype\.profile\.MANAGED/ && !found { print user; found=1 }
' | tr -d '\r')"
[[ -n "$work_user" ]] || { echo "FAIL: no managed Work profile is available" >&2; exit 1; }
device_state_record_user_state "$device" "$work_user"

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

start_server() {
  local redeliver_ms="$1"
  local extra_args="${2:-}"
  stop_hybrid_server "$device"
  adb -s "$device" shell rm -f "$server_log"
  adb -s "$device" shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex \
    app_process /system/bin io.github.libreluoka.server.LibreLuokaHybridServer \
    --authority=$authority --redeliver-ms=$redeliver_ms --grants=$persist_file \
    $extra_args \
    >'$server_log' 2>&1 &"
  wait_for_device_marker "$device" "$server_log" "server running; pid=" 30
}

manager() {
  adb -s "$device" shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex \
    app_process /system/bin io.github.libreluoka.server.LibreLuokaManager '$authority' $*"
}

provider_pid() {
  adb -s "$device" shell ps -A -o USER,PID,NAME | tr -d '\r' \
    | awk -v package="$package_name" '$1 ~ /^u0_/ && $3 == package { print $2 }'
}

wait_for_new_provider_pid() {
  local old_pid="$1" current attempt
  for attempt in $(seq 1 30); do
    current="$(provider_pid)"
    if [[ -n "$current" && "$current" != "$old_pid" ]]; then
      printf '%s\n' "$current"
      return 0
    fi
    sleep 1
  done
  return 1
}

count_log_marker() {
  local marker="$1"
  adb -s "$device" shell cat "$server_log" | tr -d '\r' | grep -Fc "$marker" || true
}

check_denied_attach() {
  local label="$1" attempt
  adb -s "$device" shell am force-stop --user 0 "$package_name"
  start_server 600000
  adb -s "$device" logcat -c
  adb -s "$device" shell am start -W --user 0 -n "$package_name/.MainActivity" \
    -e autotest "$label" >"$evidence/$label-activity.txt"
  for attempt in $(seq 1 30); do
    adb -s "$device" logcat -d -s LibreLuokaClient:I '*:S' >"$evidence/$label-logcat.txt"
    if grep -Fq "PROVIDER_ATTACH $label PASS" "$evidence/$label-logcat.txt"; then return 0; fi
    if grep -Fq "PROVIDER_ATTACH $label FAIL" "$evidence/$label-logcat.txt"; then break; fi
    sleep 1
  done
  fail "$label did not reject privileged execution after attach"
}

cleanup() {
  local exit_status=$?
  local cleanup_failed=0
  trap - EXIT INT TERM
  adb -s "$device" shell "if [ -f '$server_log' ]; then cat '$server_log'; fi" >"$evidence/server.log" || exit_status=1
  adb -s "$device" shell "if [ -f '$persist_file' ]; then cat '$persist_file'; fi" >"$evidence/grants-before-cleanup.txt" || exit_status=1
  stop_hybrid_server "$device" || { exit_status=1; cleanup_failed=1; }
  adb -s "$device" shell rm -f "$custom_grants" || { exit_status=1; cleanup_failed=1; }
  adb -s "$device" shell rm -f "$persist_file" || { exit_status=1; cleanup_failed=1; }
  if [[ -n "$secondary_user" ]]; then
    adb -s "$device" shell pm remove-user "$secondary_user" >/dev/null || { exit_status=1; cleanup_failed=1; }
  fi
  if ! device_state_restore 0 "$cleanup_failed" defer; then
    { exit_status=1; cleanup_failed=1; }
  fi
  device_state_finish_restore "$exit_status" "$cleanup_failed" || exit_status=1
  printf '%s\n' "$exit_status" >"$evidence/exit-code.txt"
  exit "$exit_status"
}

trap cleanup EXIT INT TERM

[[ "$(adb -s "$device" shell getprop ro.build.version.sdk | tr -d '\r')" == 37 ]]
scripts/build-hybrid.sh "$abi"
gradle_cmd :naruru:assembleDebug :testclient:assembleDebug
device_state_snapshot_package "$device" "$manager_package"
device_state_snapshot_package "$device" "$package_name"
install_replace_or_reinstall "$device" "$manager_package" \
  naruru/build/outputs/apk/debug/naruru-debug.apk
install_replace_or_reinstall "$device" io.github.libreluoka.testclient \
  testclient/build/outputs/apk/debug/testclient-debug.apk
adb -s "$device" push "build/server-$abi/liblibreluoka_server_jni.so" \
  /data/local/tmp/liblibreluoka_server_jni.so >/dev/null
adb -s "$device" push build/hybrid/classes.dex /data/local/tmp/libreluoka_hybrid.dex >/dev/null
adb -s "$device" shell chmod 0444 /data/local/tmp/liblibreluoka_server_jni.so \
  /data/local/tmp/libreluoka_hybrid.dex
mode="$(adb -s "$device" shell stat -c %a /data/local/tmp/liblibreluoka_server_jni.so | tr -d '\r')"
[[ "$mode" == 444 ]]
echo "PASS readonly dynamic artifacts"
adb -s "$device" shell monkey -p "$manager_package" 1 >/dev/null

adb -s "$device" shell settings delete global libreluoka_provider_fault >/dev/null
start_server 600000
check_denied_attach provider-attach-unknown
owner_uid="$(package_uid_for_user "$device" 0 "$package_name")"
manager deny "$owner_uid" >"$evidence/deny-before-faults-command.txt"
start_server 600000
adb -s "$device" shell cat "$persist_file" >"$evidence/deny-before-faults.txt"
old_pid="$(provider_pid)"
[[ -n "$old_pid" ]] || fail "provider process did not start"
adb -s "$device" shell settings put global libreluoka_provider_fault "throw:$old_pid"
stop_hybrid_server "$device"
start_server 600000
[[ "$(provider_pid)" == "$old_pid" ]] || fail "ordinary exception killed provider $old_pid"
[[ "$(count_log_marker 'forceStopPackage io.github.libreluoka.testclient')" == 0 ]] \
  || fail "ordinary provider exception triggered force-stop"
[[ "$(count_log_marker 'attempt=1')" == 0 ]] || fail "ordinary provider exception retried"
echo "PROVIDER_NONDEAD PASS"
adb -s "$device" shell cat "$persist_file" >"$evidence/deny-after-nondead.txt"
cmp "$evidence/deny-before-faults.txt" "$evidence/deny-after-nondead.txt" \
  || fail "ordinary delivery failure changed the durable denial"

adb -s "$device" shell settings put global libreluoka_provider_fault "die:$old_pid"
stop_hybrid_server "$device"
start_server 600000
new_pid="$(wait_for_new_provider_pid "$old_pid")" \
  || fail "dead provider was not replaced"
[[ "$(count_log_marker 'forceStopPackage io.github.libreluoka.testclient user=0')" == 1 ]] \
  || fail "dead provider did not cause exactly one force-stop"
wait_for_device_marker "$device" "$server_log" "sendBinder OK to $authority user=0 (retry)" 10
[[ "$(count_log_marker "sendBinder OK to $authority user=0 (retry)")" == 1 ]] \
  || fail "dead provider did not cause exactly one successful retry"
echo "PROVIDER_DEAD_RETRY PASS"
adb -s "$device" shell cat "$persist_file" >"$evidence/deny-after-dead.txt"
cmp "$evidence/deny-before-faults.txt" "$evidence/deny-after-dead.txt" \
  || fail "dead-provider retry changed the durable denial"

adb -s "$device" shell settings delete global libreluoka_provider_fault >/dev/null
owner_uid="$(package_uid_for_user "$device" 0 "$package_name")"
manager deny "$owner_uid" >"$evidence/initial-deny.txt"
adb -s "$device" shell cat "$persist_file" >"$evidence/deny-before-delivery.txt"
start_server 600000
check_denied_attach provider-attach-denied
adb -s "$device" shell cat "$persist_file" >"$evidence/deny-after-delivery.txt"
cmp "$evidence/deny-before-delivery.txt" "$evidence/deny-after-delivery.txt" \
  || fail "Binder delivery changed the durable denial"
start_server 1000
crashed_pid="$(provider_pid)"
crash_server_pid="$(hybrid_server_pids "$device")"
[[ "$crashed_pid" =~ ^[0-9]+$ ]] || fail "owner client PID missing before crash"
adb -s "$device" shell am crash --user 0 "$package_name" >"$evidence/client-crash.txt"
recovered_pid="$(wait_for_new_provider_pid "$crashed_pid")" || fail "crashed client did not recover through redelivery"
adb -s "$device" shell dumpsys activity exit-info "$package_name" >"$evidence/client-exit-info.txt"
awk -v pid="$crashed_pid" -v uid="$owner_uid" '
  /ApplicationExitInfo #/ { matched=0 }
  $0 ~ ("pid=" pid "([[:space:]]|$)") && $0 ~ ("realUid=" uid "([[:space:]]|$)") { matched=1 }
  matched && /reason=4.*CRASH/ { found=1 }
  END { exit !found }
' "$evidence/client-exit-info.txt" || fail "client exit reason does not prove this process crashed"
[[ "$(hybrid_server_pids "$device")" == "$crash_server_pid" ]] || fail "server changed during client crash recovery"
printf '%s\n' "$crash_server_pid" >"$evidence/crash-server-pid.txt"
printf '%s %s\n' "$crashed_pid" "$recovered_pid" >"$evidence/crash-pids.txt"
adb -s "$device" shell cat "$persist_file" >"$evidence/deny-after-crash.txt"
cmp "$evidence/deny-before-delivery.txt" "$evidence/deny-after-crash.txt" \
  || fail "client crash recovery changed the durable denial"
echo "PROVIDER_CLIENT_CRASH_RECOVERY_PASS"
device_state_record_package_user "$device" "$work_user" "$package_name"
adb -s "$device" shell am start-user -w "$work_user" >"$evidence/profile-start.txt"
[[ "$(adb -s "$device" shell am get-started-user-state "$work_user" | tr -d '\r')" == RUNNING_UNLOCKED ]] \
  || fail "missing-provider probe requires an unlocked profile"
adb -s "$device" shell pm uninstall --user "$work_user" "$package_name" >"$evidence/profile-uninstall.txt"
[[ -z "$(package_uid_for_user "$device" "$work_user" "$package_name")" ]] \
  || fail "profile client remains installed"
start_server 600000
[[ "$(count_log_marker "forceStopPackage $package_name user=$work_user")" == 0 ]] \
  || fail "missing profile package triggered a force-stop"
adb -s "$device" shell cat "$persist_file" >"$evidence/deny-after-missing.txt"
cmp "$evidence/deny-before-delivery.txt" "$evidence/deny-after-missing.txt" \
  || fail "missing-provider delivery changed owner denial"
adb -s "$device" shell cmd package install-existing --user "$work_user" "$package_name" >"$evidence/profile-reinstall.txt"
adb -s "$device" shell pm disable-user --user 0 "$package_name" >"$evidence/owner-disable.txt"
adb -s "$device" shell pm list packages -d --user 0 "$package_name" \
  | tr -d '\r' >"$evidence/owner-disabled-packages.txt"
grep -Fxq "package:$package_name" "$evidence/owner-disabled-packages.txt" || fail "owner package is not disabled"
start_server 600000
adb -s "$device" shell ps -A -o USER,PID,NAME | tr -d '\r' \
  | awk -v package="$package_name" '$1 ~ /^u0_/ && $3 == package { print $2 }' >"$evidence/disabled-owner-pids.txt"
[[ ! -s "$evidence/disabled-owner-pids.txt" ]] || fail "disabled owner provider started"
[[ "$(count_log_marker "forceStopPackage $package_name user=0")" == 0 ]] \
  || fail "disabled package triggered a force-stop"
adb -s "$device" shell cat "$persist_file" >"$evidence/deny-after-disabled.txt"
cmp "$evidence/deny-before-delivery.txt" "$evidence/deny-after-disabled.txt" \
  || fail "disabled-provider delivery changed owner denial"
adb -s "$device" shell pm enable --user 0 "$package_name" >"$evidence/owner-enable.txt"
check_denied_attach provider-attach-denied
echo "PROVIDER_MISSING_DISABLED_RECOVERY_PASS"
[[ -n "$owner_uid" ]] || fail "cannot resolve owner testclient uid"
owner_digest="$(apk_signing_digest testclient/build/outputs/apk/debug/testclient-debug.apk)"
[[ -n "$owner_digest" ]] || fail "cannot resolve testclient signing digest"
manager_uid="$(package_uid_for_user "$device" 0 "$manager_package")"
manager_digest="$(apk_signing_digest naruru/build/outputs/apk/debug/naruru-debug.apk)"
[[ -n "$manager_uid" && -n "$manager_digest" ]] \
  || fail "cannot resolve manager identity"
adb -s "$device" shell "cat >'$persist_file' <<'EOF'
v2 allow 0 $owner_uid shell $package_name $owner_digest
v2 deny 0 $owner_uid root $package_name $owner_digest
v2 hidden 0 $manager_uid shell $manager_package $manager_digest
v2 onetime 0 29999 shell ignored.one.time sha256:fixture-onetime
v2 allow 0 19999 shell io.github.libreluoka.missing sha256:stale
v2 allow 0 $owner_uid shell $package_name sha256:previous-signer
v2 allow 0 $manager_uid shell $package_name $owner_digest
EOF
chmod 0600 '$persist_file'"
start_server 600000
wait_for_device_marker "$device" "$server_log" \
  "grants file: loaded 3 durable grant(s), discarded 1 one-time and 0 insecure identity and 0 malformed and 3 stale identity grant(s)" 10
manager deny "$owner_uid" >/dev/null
record_count="$(adb -s "$device" shell "grep -c '^v2 ' '$persist_file'" | tr -d '\r')"
if [[ "$record_count" != 3 ]]; then
  adb -s "$device" shell cat "$persist_file" >&2 || true
  adb -s "$device" shell cat "$server_log" >&2 || true
  fail "single grant mutation left $record_count records, expected 3"
fi
testclient_count="$(adb -s "$device" shell \
  "grep -c '^v2 deny 0 $owner_uid shell $package_name ' '$persist_file'" | tr -d '\r')"
[[ "$testclient_count" == 1 ]] || fail "testclient durable grant was not atomically replaced"
echo "GRANT_PERSISTENCE PASS"

start_server 600000
wait_for_device_marker "$device" "$server_log" \
  "grants file: loaded 3 durable grant(s), discarded 0 one-time and 0 insecure identity and 0 malformed and 0 stale identity grant(s)" 10
manager flags "$owner_uid" | grep -Fq "DENIED" \
  || fail "denied testclient grant did not survive restart"
if adb -s "$device" shell grep -Fq onetime "$persist_file"; then
  fail "one-time grant persisted across restart"
fi
echo "PASS durable grant restart retained three records"

snapshot_before_failure="$(adb -s "$device" shell cat "$persist_file" | tr -d '\r')"
start_server 600000 --fail-persistence
if manager hide "$owner_uid" >/dev/null 2>&1; then
  fail "injected persistence failure unexpectedly succeeded"
fi
snapshot_after_failure="$(adb -s "$device" shell cat "$persist_file" | tr -d '\r')"
[[ "$snapshot_after_failure" == "$snapshot_before_failure" ]] \
  || fail "failed persistence changed durable snapshot"
manager flags "$owner_uid" | grep -Fq "DENIED" \
  || fail "failed persistence changed in-memory grant"
echo "GRANT_PERSISTENCE_FAILURE_ROLLBACK PASS"

adb -s "$device" shell "cat >'$custom_grants' <<'EOF'
v2 allow 0 $owner_uid shell $package_name $owner_digest
EOF
chmod 0600 '$custom_grants'"
start_server 600000 "--grants=$custom_grants"
wait_for_device_marker "$device" "$server_log" "grants=$custom_grants" 10
manager flags "$owner_uid" | grep -Fq "ALLOWED" \
  || fail "custom grant source did not replace the default source"
manager hide "$owner_uid" >/dev/null
adb -s "$device" shell \
  "grep -Fq 'v2 hidden 0 $owner_uid shell $package_name ' '$custom_grants'" \
  || fail "manager update was not written to the custom grant source"
[[ "$(adb -s "$device" shell cat "$persist_file" | tr -d '\r')" == "$snapshot_before_failure" ]] \
  || fail "custom grant update changed the default grant file"
start_server 600000 "--grants=$custom_grants"
manager flags "$owner_uid" | grep -Fq "HIDDEN" \
  || fail "custom grant update did not survive restart"
echo "GRANT_SOURCE_OVERRIDE PASS"

work_user="$(adb -s "$device" shell dumpsys user \
  | awk '
      /UserInfo\{/ {
        user = $0
        sub(/^.*UserInfo\{/, "", user)
        sub(/:.*/, "", user)
      }
      /Type: .*usertype\.profile\.MANAGED/ && !found { print user; found = 1 }
    ' | tr -d '\r')"
[[ -n "$work_user" ]] || fail "no managed Work profile is available for isolation probe"
work_state="$(adb -s "$device" shell am get-started-user-state "$work_user" 2>/dev/null \
  | tr -d '\r')"
device_state_record_user_state "$device" "$work_user"
if [[ "$work_state" != RUNNING* ]]; then
  adb -s "$device" shell am start-user -w "$work_user" >/dev/null \
    || fail "could not start work profile $work_user"
fi
device_state_record_package_user "$device" "$work_user" "$package_name"
if ! work_uid="$(package_uid_for_user "$device" "$work_user" "$package_name")" \
    || [[ -z "$work_uid" ]]; then
  adb -s "$device" shell cmd package install-existing --user "$work_user" "$package_name" >/dev/null \
    || fail "cannot install testclient into work profile"
  work_uid="$(package_uid_for_user "$device" "$work_user" "$package_name")"
fi
[[ -n "$work_uid" && "$work_uid" != "$owner_uid" ]] \
  || fail "owner and work-profile UIDs were not isolated"
start_server 600000
wait_for_device_marker "$device" "$server_log" "sendBinder OK to $authority user=0" 10
wait_for_device_marker "$device" "$server_log" "sendBinder OK to $authority user=$work_user" 10
manager grant "$owner_uid" >/dev/null
manager deny "$work_uid" >/dev/null
manager flags "$owner_uid" | grep -Fq "ALLOWED" || fail "owner grant changed with work grant"
manager flags "$work_uid" | grep -Fq "DENIED" || fail "work-profile grant was not independent"
echo "MULTIUSER_ISOLATION PASS"

work_digest="$owner_digest"
if ! manager exact "$work_user" "$work_uid" "$package_name" "$work_digest" 0 deny >/dev/null; then
  echo "work-profile exact grant update failed" >&2
  manager exact "$work_user" "$work_uid" "$package_name" "$work_digest" 0 deny >&2 || true
  fail "work-profile exact grant update failed"
fi
manager exact 0 "$owner_uid" "$package_name" "$owner_digest" 0 grant >/dev/null
manager flags "$owner_uid" >"$evidence/exact-owner-flags.txt"
manager flags "$work_uid" >"$evidence/exact-work-flags.txt"
adb -s "$device" shell cat "$persist_file" >"$evidence/exact-grants.txt"
grep -Fq "ALLOWED" "$evidence/exact-owner-flags.txt" \
  || fail "owner exact identity update did not allow the owner record"
grep -Fq "DENIED" "$evidence/exact-work-flags.txt" \
  || fail "owner exact identity update rewrote the work record"
adb -s "$device" shell "grep -Fq 'v2 allow 0 $owner_uid shell $package_name $owner_digest' '$persist_file'" \
  || fail "exact owner grant was not persisted"
adb -s "$device" shell "grep -Fq 'v2 deny $work_user $work_uid shell $package_name $work_digest' '$persist_file'" \
  || fail "exact work denial was not persisted"
created="$(adb -s "$device" shell pm create-user "LibreLuoka grant test" | tr -d '\r')"
[[ "$created" =~ ^Success:.*[[:space:]]([1-9][0-9]*)$ ]] || fail "secondary user creation failed: $created"
secondary_user="${BASH_REMATCH[1]}"
adb -s "$device" shell cmd package install-existing --user "$secondary_user" "$package_name"
secondary_uid="$(package_uid_for_user "$device" "$secondary_user" "$package_name")"
[[ -n "$secondary_uid" && "$secondary_uid" != "$owner_uid" && "$secondary_uid" != "$work_uid" ]] \
  || fail "secondary user does not have a separate UID"
manager exact "$secondary_user" "$secondary_uid" "$package_name" "$owner_digest" 0 deny >/dev/null
manager flags "$secondary_uid" | grep -Fq DENIED || fail "secondary user denial missing"
manager flags "$owner_uid" | grep -Fq ALLOWED || fail "secondary user denial changed owner grant"
adb -s "$device" shell pm uninstall --user "$secondary_user" "$package_name"
start_server 600000
adb -s "$device" shell cat "$persist_file" >"$evidence/after-secondary-uninstall.txt"
if grep -Fq " $secondary_user $secondary_uid " "$evidence/after-secondary-uninstall.txt"; then
  fail "uninstalled secondary user client retained a grant"
fi
manager flags "$work_uid" | grep -Fq DENIED || fail "secondary uninstall changed work denial"
manager flags "$owner_uid" | grep -Fq ALLOWED || fail "secondary uninstall changed owner grant"
echo "GRANT_EXACT_IDENTITY PASS"

adb -s "$device" logcat -c
adb -s "$device" shell am force-stop --user 0 "$package_name"
# An explicit deny is intentionally terminal: requestPermission returns a
# denied callback without consulting the manager. Remove the owner record so
# Code 7010 exercises the unknown -> ManagerProvider -> session-only path.
stop_hybrid_server "$device"
adb -s "$device" shell "grep -v ' 0 $owner_uid shell $package_name ' '$persist_file' \
  >'${persist_file}.next' && mv '${persist_file}.next' '$persist_file'"
start_server 600000
adb -s "$device" shell am start --user 0 -W -n "$package_name/.MainActivity" \
  -e autotest session-only >/dev/null
wait_for_device_marker "$device" "$server_log" \
  "requestPermission: uid=$owner_uid code=7010" 20
wait_for_device_marker "$device" "$server_log" \
  "requestPermissionFromManager: uid=$owner_uid" 20
request_pid="$(adb -s "$device" shell cat "$server_log" | tr -d '\r' \
  | sed -n "s/.*requestPermissionFromManager: uid=$owner_uid pid=\\([0-9][0-9]*\\).*requestCode=7010.*/\\1/p" \
  | tail -n1)"
[[ -n "$request_pid" ]] || fail "cannot resolve exact session requester pid"
request_token="$(adb -s "$device" shell cat "$server_log" | tr -d '\r' \
  | sed -n 's/.*requestCode=7010 requestToken=\([^ ]*\).*/\1/p' | tail -n1)"
[[ -n "$request_token" ]] || fail "cannot resolve exact session request token"
manager confirm "$owner_uid" "$request_pid" 7010 "$request_token" onetime >/dev/null
for marker in \
    "PERMISSION callback code=7010 allowed=true" \
    "SESSION successes=3 rejections=0 target_calls=3"; do
  found=false
  for _ in $(seq 1 30); do
    if adb -s "$device" logcat -d -v brief | grep -Fq "$marker"; then
      found=true
      break
    fi
    sleep 1
  done
  $found || fail "missing session runtime marker: $marker"
done
if adb -s "$device" shell grep -Fq onetime "$persist_file"; then
  fail "session-only grant was written to durable storage"
fi

start_server 600000
restart_rejected=false
for _ in $(seq 1 30); do
  if adb -s "$device" logcat -d -v brief \
      | grep -Fq "SESSION restart_retry=SecurityException"; then
    restart_rejected=true
    break
  fi
  sleep 1
done
$restart_rejected || fail "session-only privilege remained usable after server restart"
echo "SESSION_RESTART PASS"

# Android requires an uninstall before the same package can use an unrelated key.
manager exact 0 "$owner_uid" "$package_name" "$owner_digest" 0 grant >/dev/null
base_apk="testclient/build/outputs/apk/debug/testclient-debug.apk"
replacement_dir="$DEVICE_STATE_DIR/replacement"
mkdir -p "$replacement_dir"
keytool -genkeypair -keystore "$replacement_dir/key.p12" -storepass fixture-only \
  -keypass fixture-only -alias replacement -keyalg RSA -keysize 2048 \
  -validity 1 -dname 'CN=Disposable client replacement'
bash "$ANDROID_HOME/build-tools/37.0.0/apksigner" sign --ks "$replacement_dir/key.p12" \
  --ks-pass pass:fixture-only --out "$replacement_dir/client.apk" "$base_apk"
replacement_digest="$(apk_signing_digest "$replacement_dir/client.apk")"
[[ -n "$replacement_digest" && "$replacement_digest" != "$owner_digest" ]] \
  || fail "replacement APK did not change signing identity"
adb -s "$device" uninstall "$package_name"
adb -s "$device" install --user 0 "$replacement_dir/client.apk"
check_denied_attach provider-attach-unknown
adb -s "$device" shell cat "$persist_file" >"$evidence/after-signer-change.txt"
if grep -Fq " $package_name $owner_digest" "$evidence/after-signer-change.txt"; then
  fail "former signing identity survived uninstall and restart"
fi
echo "CLIENT_SIGNER_CHANGE PASS"
