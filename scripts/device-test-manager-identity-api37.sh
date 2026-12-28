#!/usr/bin/env bash
set -euo pipefail

device="${1:?usage: bash scripts/device-test-manager-identity-api37.sh DEVICE}"
cd "$(git rev-parse --show-toplevel)"
source scripts/device-test-lib.sh
device_test_preflight "$device" 37 io.github.libreluoka.identityattacker
ad() { adb -s "$device" "$@" </dev/null; }
manager=moe.shizuku.privileged.api
attacker=io.github.libreluoka.identityattacker
authority=io.github.libreluoka.identityfixture
out=build/manager-identity-fixture
evidence="$PWD/build/device-evidence/manager-identity-$(date -u +%Y%m%dT%H%M%SZ)"

# This test uninstalls its own disposable fixtures and requires an isolated AVD.
avd_name="$(ad shell getprop ro.boot.qemu.avd_name | tr -d '\r')"
[[ "$avd_name" == LibreLuoka_R1 || "$avd_name" == LibreLuoka_R1_Debug ]]
[[ "$(ad shell getprop ro.build.version.sdk | tr -d '\r')" == 37 ]]
[[ "$(ad shell getprop ro.product.cpu.abi | tr -d '\r')" == x86_64 ]]
[[ "$(ad shell id -u | tr -d '\r')" == 2000 ]]
[[ -z "$(hybrid_server_pids "$device")" ]]
for package in "$manager" "$attacker"; do
  [[ -z "$(ad shell pm path "$package" | tr -d '\r')" ]] || {
    echo "FAIL: existing $package must not be replaced" >&2; exit 1;
  }
done
mkdir -p "$evidence"
ad shell getprop >"$evidence/device-before.txt"
ad shell pm list packages -U >"$evidence/packages-before.txt"
git rev-parse HEAD >"$evidence/commit.txt"
git diff >"$evidence/worktree.patch"
cp -R src/server/java "$evidence/server-source"
cp -R scripts/fixtures/manager-identity "$evidence/fixture-source"
cp scripts/device-test-manager-identity-api37.sh scripts/build-manager-identity-fixture.sh "$evidence/"
bash scripts/build-manager-identity-fixture.sh >"$evidence/build-fixture.log" 2>&1
scripts/build-hybrid.sh x86_64 >"$evidence/build-server.log" 2>&1
sha256sum "$out/$manager.apk" "$out/$attacker.apk" "$out/replacement.apk" build/hybrid/classes.dex \
  build/server-x86_64/liblibreluoka_server_jni.so >"$evidence/artifacts.sha256"
bash "$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --print-certs \
  "$out/$manager.apk" >"$evidence/certificate.txt"
bash "$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --print-certs \
  "$out/replacement.apk" >"$evidence/replacement-certificate.txt"
remote="/data/local/tmp/libreluoka-identity-$$"
started=0
adbd_rooted=0
device_state_begin "$device"
cleanup() {
  local status=$?
  local cleanup_failed=0
  trap - EXIT INT TERM
  for _ in $(seq 1 60); do
    if ad shell pm list packages android 2>/dev/null | grep -q '^package:android' \
        && ad shell settings get global libreluoka_provider_fault >/dev/null 2>&1; then break; fi
    sleep 1
  done
  if [[ "$started" == 1 ]]; then
    ad shell cat "$remote.log" >"$evidence/server.log" || { status=1; cleanup_failed=1; }
    stop_hybrid_server "$device" || { status=1; cleanup_failed=1; }
  fi
  for package in "$manager" "$attacker"; do
    if [[ -n "$(ad shell pm path "$package" | tr -d '\r')" ]]; then
      ad uninstall "$package" >>"$evidence/cleanup.txt" || { status=1; cleanup_failed=1; }
    fi
  done
  ad shell rm -f "$remote.log" "$remote.grants" || { status=1; cleanup_failed=1; }
  device_state_restore 0 "$cleanup_failed" defer || { status=1; cleanup_failed=1; }
  if [[ "$adbd_rooted" == 1 ]]; then
    if [[ "$(ad shell id -u | tr -d '\r')" != 2000 ]]; then
      if ! ad unroot >>"$evidence/cleanup.txt" 2>&1; then
        echo 'adbd restart closed the transport; verifying restored UID' \
          >>"$evidence/cleanup.txt"
      fi
    fi
    ad wait-for-device || { status=1; cleanup_failed=1; }
    restored_uid="$(ad shell id -u | tr -d '\r')"
    printf 'restored_adbd_uid=%s\n' "$restored_uid" >>"$evidence/cleanup.txt"
    [[ "$restored_uid" == 2000 ]] || { status=1; cleanup_failed=1; }
  fi
  ad shell pm list packages -U >"$evidence/packages-after.txt" || { status=1; cleanup_failed=1; }
  printf '%s\n' "$status" >"$evidence/exit-code.txt"
  device_state_finish_restore "$status" "$cleanup_failed" || status=1
  return "$status"
}
restart_framework() {
  [[ "$(ad shell id -u | tr -d '\r')" == 0 ]]
  local framework_pid new_framework_pid="" ready=0
  framework_pid="$(ad shell pidof system_server | tr -d '\r')"
  [[ "$framework_pid" =~ ^[0-9]+$ ]]
  ad shell kill -9 "$framework_pid"
  for _ in $(seq 1 60); do
    new_framework_pid="$(ad shell pidof system_server | tr -d '\r' || true)"
    if [[ "$new_framework_pid" =~ ^[0-9]+$ && "$new_framework_pid" != "$framework_pid" ]] \
        && ad shell pm list packages android | grep -q '^package:android' \
        && ad shell sm list-volumes all 2>/dev/null | grep -q '^private mounted ' \
        && [[ "$(ad shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]; then
      ready=1
      break
    fi
    sleep 1
  done
  [[ "$ready" == 1 ]]
  printf 'before=%s after=%s\n' "$framework_pid" "$new_framework_pid" \
    >"$evidence/framework-$1.txt"
  if [[ "$started" == 1 ]]; then
    [[ "$(hybrid_server_pids "$device")" == "$server_pid" ]]
  fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
if [[ "$avd_name" == LibreLuoka_R1_Debug ]]; then
  [[ "$(ad shell getprop ro.debuggable | tr -d '\r')" == 1 ]]
  adbd_rooted=1
  ad root
  ad wait-for-device
  [[ "$(ad shell id -u | tr -d '\r')" == 0 ]]
  restart_framework baseline
fi
ad push build/hybrid/classes.dex /data/local/tmp/libreluoka_hybrid.dex >/dev/null
ad push build/server-x86_64/liblibreluoka_server_jni.so /data/local/tmp/ >/dev/null
ad shell chmod 444 /data/local/tmp/libreluoka_hybrid.dex /data/local/tmp/liblibreluoka_server_jni.so
ad install "$out/$manager.apk"
original_uid="$(package_uid_for_user "$device" 0 "$manager")"
[[ "$original_uid" =~ ^[0-9]+$ ]]
ad shell dumpsys package "$manager" >"$evidence/manager-original.txt"
launch="CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex app_process /system/bin io.github.libreluoka.server.LibreLuokaHybridServer --authority=$authority --grants=$remote.grants >$remote.log 2>&1 &"
start_server() {
  if [[ "$adbd_rooted" == 1 ]]; then
    ad shell "su shell sh -c '$launch'"
  else
    ad shell "$launch"
  fi
  started=1
  wait_for_device_marker "$device" "$remote.log" 'server running;' 30
  server_pid="$(hybrid_server_pids "$device")"
  [[ "$server_pid" =~ ^[0-9]+$ ]]
  ad shell cat "/proc/$server_pid/status" >"$evidence/server-status-$1.txt"
  grep -q $'^Uid:\t2000\t2000\t2000\t2000' "$evidence/server-status-$1.txt"
  printf '%s\n' "$server_pid" >"$evidence/server-pid-$1.txt"
}
start_server initial
probe() {
  local name="$1" expected="$2"
  local ready=0
  for _ in $(seq 1 45); do
    ad shell content call --uri "content://$authority" --method probe \
      >"$evidence/$name.txt" 2>&1 || true
    if rg -q "read=$expected" "$evidence/$name.txt"; then ready=1; break; fi
    sleep 1
  done
  cat "$evidence/$name.txt"
  [[ "$ready" == 1 ]]
  rg -q "write=$expected" "$evidence/$name.txt"
  rg -q "protocol=$expected" "$evidence/$name.txt"
  if [[ "$expected" == accepted ]]; then
    rg -q 'future=unsupported' "$evidence/$name.txt"
  else
    rg -q 'future=denied' "$evidence/$name.txt"
  fi
  [[ "$(hybrid_server_pids "$device")" == "$server_pid" ]]
  echo "MANAGER_IDENTITY $name PASS"
}
probe original accepted
ad install -r "$out/$manager.apk"
probe update accepted
ad shell dumpsys package "$manager" >"$evidence/manager-update.txt"
if [[ "$avd_name" == LibreLuoka_R1_Debug ]]; then
  restart_framework recovery
  probe framework-recovery accepted
fi
ad uninstall "$manager"
[[ "$(hybrid_server_pids "$device")" == "$server_pid" ]]
if [[ "$avd_name" == LibreLuoka_R1_Debug ]]; then
  restart_framework reuse
fi
ad install "$out/$attacker.apk"
reused_uid="$(package_uid_for_user "$device" 0 "$attacker")"
printf 'original_uid=%s attacker_uid=%s\n' "$original_uid" "$reused_uid" \
  | tee "$evidence/uid-reuse.txt"
[[ "$reused_uid" == "$original_uid" ]] || {
  echo 'FAIL: allocator did not reuse the manager UID; attack precondition unverified' >&2
  exit 1
}
probe reused-uid denied
ad uninstall "$attacker"
if [[ "$avd_name" == LibreLuoka_R1_Debug ]]; then restart_framework reinstall; fi
ad install "$out/$manager.apk"
reinstalled_uid="$(package_uid_for_user "$device" 0 "$manager")"
[[ "$reinstalled_uid" == "$original_uid" ]]
ad shell dumpsys package "$manager" >"$evidence/manager-reinstall.txt"
probe reinstall denied
ad shell cat "$remote.log" >"$evidence/server-initial.log"
stop_hybrid_server "$device"
started=0
start_server reinstalled
probe restart-recovery accepted
ad uninstall "$manager"
if [[ "$avd_name" == LibreLuoka_R1_Debug ]]; then restart_framework signature; fi
ad install "$out/replacement.apk"
[[ "$(package_uid_for_user "$device" 0 "$manager")" == "$original_uid" ]]
probe changed-signature denied
echo "MANAGER_IDENTITY_GATE PASS evidence=$evidence"
