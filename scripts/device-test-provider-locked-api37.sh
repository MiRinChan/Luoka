#!/usr/bin/env bash
set -euo pipefail

[[ $# == 1 ]] || { echo "usage: $0 DEVICE" >&2; exit 2; }
device="$1"
source scripts/device-test-lib.sh
device_test_preflight "$device"
ad() { adb -s "$device" "$@"; }
fail() { echo "FAIL: $*" >&2; exit 1; }
[[ "$(ad shell getprop ro.boot.qemu.avd_name | tr -d '\r')" == LibreLuoka_Isolation_* ]] \
  || fail "dedicated disposable isolation AVD required"
package=io.github.libreluoka.testclient
manager=moe.shizuku.privileged.api
authority="$package.shizuku"
evidence="build/device-evidence/provider-locked-$(date -u +%Y%m%dT%H%M%SZ)"
remote="/data/local/tmp/libreluoka-provider-locked-$$"
created_user=""
server_pid=""
original_user="$(ad shell am get-current-user | tr -d '\r')"
switched=0
mkdir -p "$evidence"
device_state_begin "$device"
cp "$DEVICE_STATE_DIR/users.txt" "$evidence/users-before.txt"
while read -r user_id; do
  device_state_record_user_state "$device" "$user_id" </dev/null
done < <(sed -n 's/.*UserInfo{\([0-9]*\):.*/\1/p' "$evidence/users-before.txt")
device_state_record_package_user "$device" 0 com.android.privatespace
ad shell pm list packages --user 0 | sort >"$evidence/packages-before.txt"
cleanup() {
  local status=$? cleanup_failed=0
  trap - EXIT INT TERM
  if [[ "$switched" == 1 ]]; then
    ad shell am switch-user "$original_user" || { status=1; cleanup_failed=1; }
    for attempt in $(seq 1 30); do
      [[ "$(ad shell am get-current-user | tr -d '\r')" == "$original_user" ]] && break
      sleep 1
    done
    [[ "$(ad shell am get-current-user | tr -d '\r')" == "$original_user" ]] || { status=1; cleanup_failed=1; }
  fi
  if [[ -n "$server_pid" ]]; then
    ad shell cat "$remote.log" >"$evidence/server.log" || status=1
    ad shell kill "$server_pid" || { status=1; cleanup_failed=1; }
  fi
  ad shell rm -f "$remote.log" "$remote.grants" || { status=1; cleanup_failed=1; }
  if [[ -n "$created_user" ]]; then
    ad shell am stop-user -w -f "$created_user" >/dev/null || { status=1; cleanup_failed=1; }
    ad shell pm remove-user "$created_user" >"$evidence/remove-user.txt" || { status=1; cleanup_failed=1; }
  fi
  device_state_restore 0 "$cleanup_failed" defer || { status=1; cleanup_failed=1; }
  ad shell pm list users >"$evidence/users-after.txt" || { status=1; cleanup_failed=1; }
  ad shell pm list packages --user 0 | sort >"$evidence/packages-after.txt" || { status=1; cleanup_failed=1; }
  diff -u "$evidence/users-before.txt" "$evidence/users-after.txt" >"$evidence/user-diff.txt" || { status=1; cleanup_failed=1; }
  diff -u "$evidence/packages-before.txt" "$evidence/packages-after.txt" >"$evidence/package-diff.txt" || { status=1; cleanup_failed=1; }
  device_state_finish_restore "$status" "$cleanup_failed" || status=1
  printf '%s\n' "$status" >"$evidence/exit-code.txt"
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
device_state_snapshot_package "$device" "$manager"
device_state_snapshot_package "$device" "$package"
scripts/build-hybrid.sh x86_64 >"$evidence/build-server.log" 2>&1
gradle_cmd :naruru:assembleDebug :testclient:assembleDebug >"$evidence/build-apks.log" 2>&1
ad install --user 0 naruru/build/outputs/apk/debug/naruru-debug.apk >"$evidence/install-manager.txt"
ad install --user 0 testclient/build/outputs/apk/debug/testclient-debug.apk >"$evidence/install-client.txt"
ad push build/hybrid/classes.dex /data/local/tmp/libreluoka_hybrid.dex >/dev/null
ad push build/server-x86_64/liblibreluoka_server_jni.so /data/local/tmp/liblibreluoka_server_jni.so >/dev/null
ad shell chmod 444 /data/local/tmp/libreluoka_hybrid.dex /data/local/tmp/liblibreluoka_server_jni.so
ad shell pm create-user "LibreLuokaProviderLocked-$$" >"$evidence/create-user.txt"
created_user="$(sed -n 's/.*created user id //p' "$evidence/create-user.txt" | tr -d '\r')"
[[ "$created_user" =~ ^[0-9]+$ ]] || fail "fixture user was not created"
ad shell cmd package install-existing --user "$created_user" "$package" >"$evidence/install-user.txt"
client_uid="$(package_uid_for_user "$device" "$created_user" "$package")"
[[ "$client_uid" =~ ^[0-9]+$ ]] || fail "fixture client UID missing"
ad shell am start-user -w "$created_user" >"$evidence/initial-start.txt"
ad shell locksettings set-pin --user "$created_user" 135790 >"$evidence/set-pin.txt"
ad shell am stop-user -w -f "$created_user" >"$evidence/stop-user.txt"
ad shell cat /proc/sys/kernel/random/boot_id >"$evidence/boot-before.txt"
ad reboot
ad wait-for-device
for attempt in $(seq 1 180); do
  [[ "$(ad shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]] && break
  sleep 1
done
[[ "$(ad shell getprop sys.boot_completed | tr -d '\r')" == 1 ]] || fail "fixture device did not boot"
ad shell cat /proc/sys/kernel/random/boot_id >"$evidence/boot-after.txt"
if cmp -s "$evidence/boot-before.txt" "$evidence/boot-after.txt"; then fail "fixture device did not reboot"; fi
ad shell am start-user "$created_user" >"$evidence/locked-start.txt"
for attempt in $(seq 1 30); do
  ad shell am get-started-user-state "$created_user" | tr -d '\r' >"$evidence/locked-state.txt"
  grep -Fxq RUNNING_LOCKED "$evidence/locked-state.txt" && break
  sleep 1
done
grep -Fxq RUNNING_LOCKED "$evidence/locked-state.txt" || fail "fixture user did not lock"
ad shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex app_process /system/bin io.github.libreluoka.server.LibreLuokaHybridServer --authority=$authority --grants=$remote.grants --redeliver-ms=1000 >$remote.log 2>&1 &"
wait_for_device_marker "$device" "$remote.log" 'server running;' 30
server_pid="$(hybrid_server_pids "$device")"
[[ "$server_pid" =~ ^[0-9]+$ ]] || fail "expected one fixture server"
owner_uid="$(package_uid_for_user "$device" 0 "$package")"
ad shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex app_process /system/bin io.github.libreluoka.server.LibreLuokaManager $authority deny $owner_uid" >"$evidence/deny-owner.txt"
ad shell cat "$remote.grants" >"$evidence/grants-locked.txt"
ad shell am get-started-user-state "$created_user" | tr -d '\r' >"$evidence/state-before-unlock.txt"
grep -Fxq RUNNING_LOCKED "$evidence/state-before-unlock.txt" || fail "fixture user unlocked before the locked delivery assertion"
ad shell ps -A -o USER,PID,NAME | awk -v user="u${created_user}_" -v package="$package" \
  'index($1,user)==1 && $3==package { print $2 }' >"$evidence/locked-client-pids.txt"
[[ ! -s "$evidence/locked-client-pids.txt" ]] || fail "locked client provider started"
ad shell locksettings verify --user "$created_user" --old 135790 >"$evidence/unlock.txt"
for attempt in $(seq 1 30); do
  ad shell am get-started-user-state "$created_user" | tr -d '\r' >"$evidence/unlocked-state.txt"
  grep -Fxq RUNNING_UNLOCKED "$evidence/unlocked-state.txt" && break
  sleep 1
done
grep -Fxq RUNNING_UNLOCKED "$evidence/unlocked-state.txt" || fail "fixture user did not unlock"
switched=1
ad shell am switch-user "$created_user" >"$evidence/switch-user.txt"
for attempt in $(seq 1 30); do
  [[ "$(ad shell am get-current-user | tr -d '\r')" == "$created_user" ]] && break
  sleep 1
done
[[ "$(ad shell am get-current-user | tr -d '\r')" == "$created_user" ]] || fail "fixture user did not become current"
ad logcat -c
ad shell am start --user "$created_user" -n "$package/.MainActivity" \
  -e autotest provider-attach-unknown >"$evidence/activity.txt"
for attempt in $(seq 1 30); do
  ad logcat -d -s LibreLuokaClient:I '*:S' >"$evidence/client-logcat.txt"
  grep -Fq "clientUid=$client_uid targetExecuted=false" "$evidence/client-logcat.txt" && break
  sleep 1
done
grep -Fq 'PROVIDER_ATTACH provider-attach-unknown PASS' "$evidence/client-logcat.txt" || fail "unlocked client did not attach"
grep -Fq "clientUid=$client_uid targetExecuted=false" "$evidence/client-logcat.txt" || fail "wrong user ran the probe"
ad shell cat "$remote.grants" >"$evidence/grants-unlocked.txt"
cmp "$evidence/grants-locked.txt" "$evidence/grants-unlocked.txt" || fail "unlock delivery changed the owner denial"
printf 'LOCKED_USER_BLOCKED_UNLOCK_ATTACH_PRIVILEGE_DENIED_PASS\n' >"$evidence/assertions.txt"
echo "Locked provider assertions passed; evidence: $evidence"
