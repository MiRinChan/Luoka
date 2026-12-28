#!/usr/bin/env bash
set -euo pipefail

[[ $# == 1 ]] || { echo "usage: $0 DEVICE" >&2; exit 2; }
device="$1"
source scripts/device-test-lib.sh
device_test_preflight "$device"
package=io.github.libreluoka.testclient
apk=testclient/build/outputs/apk/debug/testclient-debug.apk
evidence="build/device-evidence/state-restore-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$evidence"
ad() { adb -s "$device" "$@"; }
fail() { echo "FAIL: $*" >&2; exit 1; }

[[ "$(ad shell getprop ro.build.version.sdk | tr -d '\r')" == 37 ]] || fail "API 37 required"
[[ "$(ad shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]] || fail "disposable AVD required"
avd="$(ad emu avd name | tr -d '\r' | head -n1)"
[[ "$avd" == LibreLuoka_Isolation_* ]] || fail "dedicated LibreLuoka_Isolation AVD required"
[[ -z "$(hybrid_server_pids "$device")" ]] || fail "refusing to replace a running LibreLuoka server"
packages="$(ad shell pm list packages | tr -d '\r')"
for name in "$package" moe.shizuku.privileged.api; do
    if printf '%s\n' "$packages" | rg -Fxq "package:$name"; then
        fail "refusing to alter an existing $name installation"
    fi
done
for asset in "$apk" naruru/build/outputs/apk/debug/naruru-debug.apk build/hybrid/classes.dex build/server-x86_64/liblibreluoka_server_jni.so; do
    [[ -f "$asset" ]] || fail "missing test asset: $asset"
done
server_pid=""
created_user=""
for path in /data/local/tmp/libreluoka_hybrid.dex /data/local/tmp/libreluoka_server.log; do
    if ad shell test -e "$path"; then fail "fixture path already exists: $path"; fi
done
ad shell getprop >"$evidence/properties.txt"
ad shell getconf PAGE_SIZE >"$evidence/page-size.txt"
ad shell pm list packages | tr -d '\r' | sort >"$evidence/packages-before.txt"
ad shell pm list users >"$evidence/users-before.txt"
ad shell settings get global libreluoka_provider_fault >"$evidence/fault-before.txt"
sha256sum "$apk" >"$evidence/apk.sha256"

cleanup() {
    local status=$?
    local cleanup_failed=0
    trap - EXIT INT TERM
    if [[ -n "$server_pid" ]]; then
        ad shell kill "$server_pid" || { status=1; cleanup_failed=1; }
    fi
    if [[ -n "${DEVICE_STATE_DIR:-}" && -d "$DEVICE_STATE_DIR" ]]; then
        if [[ -f "$evidence/original.apk" && -f "$DEVICE_STATE_DIR/package-snapshots.txt" ]]; then
            cp "$evidence/original.apk" "$DEVICE_STATE_DIR/io_github_libreluoka_testclient.0.apk"
        fi
        device_state_restore 0 "$cleanup_failed" defer || { status=1; cleanup_failed=1; }
    fi
    if [[ -n "$created_user" ]]; then
        ad shell pm remove-user "$created_user" >"$evidence/remove-user.txt" || { status=1; cleanup_failed=1; }
    fi
    ad uninstall "$package" >/dev/null 2>&1 || true
    ad shell rm -f /data/local/tmp/libreluoka_hybrid.dex /data/local/tmp/libreluoka_server.log || { status=1; cleanup_failed=1; }
    ad shell settings put global libreluoka_provider_fault "$(tr -d '\r\n' <"$evidence/fault-before.txt")" || { status=1; cleanup_failed=1; }
    if [[ "$(tr -d '\r\n' <"$evidence/fault-before.txt")" == null ]]; then
        ad shell settings delete global libreluoka_provider_fault >/dev/null || { status=1; cleanup_failed=1; }
    fi
    ad shell pm list packages | tr -d '\r' | sort >"$evidence/packages-after.txt" || { status=1; cleanup_failed=1; }
    diff -u "$evidence/packages-before.txt" "$evidence/packages-after.txt" >"$evidence/package-diff.txt" || { status=1; cleanup_failed=1; }
    ad shell pm list users >"$evidence/users-after.txt" || { status=1; cleanup_failed=1; }
    diff -u "$evidence/users-before.txt" "$evidence/users-after.txt" >"$evidence/user-diff.txt" || { status=1; cleanup_failed=1; }
    printf '%s\n' "$status" >"$evidence/exit-code.txt"
    device_state_finish_restore "$status" "$cleanup_failed" || status=1
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

ad shell 'echo original-file > /data/local/tmp/libreluoka_hybrid.dex; chmod 444 /data/local/tmp/libreluoka_hybrid.dex'
ad shell settings put global libreluoka_provider_fault isolation-original
device_state_begin "$device"
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
ad install "$apk"
ad shell run-as "$package" sh -c '"mkdir -p files; echo private-sentinel > files/isolation-sentinel"'
check_gates() {
local expected="$1" phase="$2"
for gate in provider-locked permission-semantics binder-contract user-service provider-grants remote-process platform third-party-preflight manager-identity start manager-list rish rish-export rish-termux root-boot state-restore all; do
    gate_script="scripts/device-test-$gate-api37.sh"
    gate_args=("$device" x86_64)
    case "$gate" in
        provider-locked|rish-export|root-boot|state-restore) gate_args=("$device") ;;
        rish-termux) gate_args=("$device" x86_64 missing-termux.apk) ;;
        all) gate_script=scripts/device-test-all.sh ;;
    esac
    if bash "$gate_script" "${gate_args[@]}" >"$evidence/reject-$phase-$gate.txt" 2>&1; then
        fail "$gate accepted $phase"
    fi
    rg -Fq "$expected" "$evidence/reject-$phase-$gate.txt" \
        || fail "$gate did not reject the occupied device"
done
}
check_gates "refusing to alter an existing $package installation" client
device_state_snapshot_package "$device" "$package"
cp "$DEVICE_STATE_DIR/io_github_libreluoka_testclient.0.apk" "$evidence/original.apk"
device_state_snapshot_package "$device" moe.shizuku.privileged.api
ad install naruru/build/outputs/apk/debug/naruru-debug.apk
ad shell chmod 600 /data/local/tmp/libreluoka_hybrid.dex
ad push build/hybrid/classes.dex /data/local/tmp/libreluoka_hybrid.dex >/dev/null
ad push build/server-x86_64/liblibreluoka_server_jni.so /data/local/tmp/liblibreluoka_server_jni.so >/dev/null
ad shell chmod 444 /data/local/tmp/libreluoka_hybrid.dex /data/local/tmp/liblibreluoka_server_jni.so
ad shell 'CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex app_process /system/bin io.github.libreluoka.server.LibreLuokaHybridServer --authority=io.github.libreluoka.testclient.shizuku > /data/local/tmp/libreluoka-binder-contract.log 2>&1 &'
wait_for_device_marker "$device" /data/local/tmp/libreluoka-binder-contract.log 'server running;' 30
server_pid="$(hybrid_server_pids "$device")"
[[ "$server_pid" =~ ^[0-9]+$ ]] || fail "expected one fixture server"
ad shell cat "/proc/$server_pid/status" >"$evidence/fixture-server-status.txt"
check_gates 'refusing to replace a running LibreLuoka server' server
ad shell kill "$server_pid"
server_pid=""
for attempt in $(seq 1 30); do
    [[ -n "$(hybrid_server_pids "$device")" ]] || break
    sleep 1
done
[[ -z "$(hybrid_server_pids "$device")" ]] || fail "fixture server did not exit"
ad uninstall moe.shizuku.privileged.api >"$evidence/uninstall-manager.txt"
ad shell pm create-user "LibreLuokaIsolation-$(date +%s)" >"$evidence/create-user.txt"
created_user="$(sed -n 's/.*created user id //p' "$evidence/create-user.txt" | tr -d '\r')"
[[ "$created_user" =~ ^[0-9]+$ ]] || fail "fixture user was not created"
device_state_record_user_state "$device" "$created_user"
device_state_record_package_user "$device" "$created_user" "$package"
ad shell cmd package install-existing --user "$created_user" "$package" >"$evidence/install-user.txt"
ad shell am start-user -w "$created_user" >"$evidence/start-user.txt"
[[ -n "$(package_uid_for_user "$device" "$created_user" "$package")" ]] || fail "fixture user package was not installed"
[[ "$(ad shell am get-started-user-state "$created_user" | tr -d '\r')" == RUNNING* ]] || fail "fixture user did not start"
ad shell pm uninstall -k --user 0 "$package" >"$evidence/uninstall-owner.txt"
[[ -z "$(package_uid_for_user "$device" 0 "$package")" ]] || fail "owner package remains installed"
check_gates "refusing to alter an existing $package installation" secondary
ad shell cmd package install-existing --user 0 "$package" >"$evidence/reinstall-owner.txt"
printf 'invalid APK\n' >"$DEVICE_STATE_DIR/io_github_libreluoka_testclient.0.apk"
ad shell 'chmod 600 /data/local/tmp/libreluoka_hybrid.dex; echo changed-file > /data/local/tmp/libreluoka_hybrid.dex; echo temporary-log > /data/local/tmp/libreluoka_server.log'
ad shell settings put global libreluoka_provider_fault isolation-changed
result=0
device_state_restore 0 >"$evidence/failed-restore.txt" 2>&1 || result=$?
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
[[ "$result" != 0 && -f "$DEVICE_STATE_DIR/io_github_libreluoka_testclient.0.apk" ]] || fail "failed APK restore lost its backup"
printf 'FAILED_RESTORE_BACKUP_RETAINED\n' >"$evidence/assertions.txt"
printf 'EIGHTEEN_GATES_REJECT_EXISTING_CLIENT_AND_SERVER_PASS\n' >>"$evidence/assertions.txt"
printf 'EIGHTEEN_GATES_REJECT_SECONDARY_USER_ONLY_CLIENT_PASS\n' >>"$evidence/assertions.txt"
cp "$evidence/original.apk" "$DEVICE_STATE_DIR/io_github_libreluoka_testclient.0.apk"
device_state_restore 0 >"$evidence/retry-restore.txt" 2>&1
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
[[ ! -e "$DEVICE_STATE_DIR" ]] || fail "successful retry retained its backup"
[[ -z "$(package_uid_for_user "$device" "$created_user" "$package")" ]] || fail "fixture user package was not removed"
[[ "$(ad shell am get-started-user-state "$created_user" | tr -d '\r')" == "User is not started: $created_user" ]] || fail "fixture user state was not restored"
printf 'SECONDARY_USER_PACKAGE_AND_STOPPED_STATE_RESTORED_PASS\n' >>"$evidence/assertions.txt"
[[ "$(ad shell run-as "$package" cat files/isolation-sentinel | tr -d '\r')" == private-sentinel ]] || fail "private data changed"
[[ "$(ad shell cat /data/local/tmp/libreluoka_hybrid.dex | tr -d '\r')" == original-file ]] || fail "file bytes changed"
[[ "$(ad shell stat -c %a /data/local/tmp/libreluoka_hybrid.dex | tr -d '\r')" == 444 ]] || fail "file mode changed"
if ad shell test -e /data/local/tmp/libreluoka_server.log; then fail "new log was not removed"; fi
[[ "$(ad shell settings get global libreluoka_provider_fault | tr -d '\r')" == isolation-original ]] || fail "setting changed"
printf 'APK_RETRY_PRIVATE_DATA_FILES_MODES_SETTINGS_PASS\n' >>"$evidence/assertions.txt"
echo "State restore assertions passed; evidence: $evidence"
