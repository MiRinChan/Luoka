#!/usr/bin/env bash
set -euo pipefail
if [[ $# -ne 2 ]]; then echo "usage: $0 DEVICE ABI" >&2; exit 2; fi
device="$1"; abi="$2"
source scripts/device-test-lib.sh
device_test_preflight "$device" 37 moe.shizuku.privileged.api.test
evidence="build/device-evidence/binder-contract-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$evidence"
adb -s "$device" shell getprop >"$evidence/properties.txt"
adb -s "$device" shell pm list packages --user 0 | sort >"$evidence/packages-before.txt"
device_state_begin "$device"
authority="io.github.libreluoka.testclient.shizuku"
client_package="io.github.libreluoka.testclient"
manager_package="moe.shizuku.privileged.api"
server_log="/data/local/tmp/libreluoka-binder-contract.log"

cleanup() {
  local status=$?
  local cleanup_failed=0
  adb -s "$device" shell "if [ -f '$server_log' ]; then cat '$server_log'; fi" >"$evidence/server.log" || status=1
  stop_hybrid_server "$device" || { status=1; cleanup_failed=1; }
  device_state_restore 0 "$cleanup_failed" defer || { status=1; cleanup_failed=1; }
  adb -s "$device" shell pm list packages --user 0 | sort >"$evidence/packages-after.txt" || { status=1; cleanup_failed=1; }
  diff -u "$evidence/packages-before.txt" "$evidence/packages-after.txt" >"$evidence/package-diff.txt" || { status=1; cleanup_failed=1; }
  device_state_finish_restore "$status" "$cleanup_failed" || status=1
  printf '%s\n' "$status" >"$evidence/exit-code.txt"
  return "$status"
}
trap cleanup EXIT INT TERM

start_server() {
  stop_hybrid_server "$device"
  adb -s "$device" shell rm -f "$server_log"
  adb -s "$device" shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex \
    app_process /system/bin io.github.libreluoka.server.LibreLuokaHybridServer --authority='$authority' \
    --redeliver-ms=${1:-1000} >'$server_log' 2>&1 &"
  wait_for_device_marker "$device" "$server_log" "server running; pid=" 30
}

scripts/build-hybrid.sh "$abi"
gradle_cmd :naruru:assembleDebug :naruru:assembleDebugAndroidTest :testclient:assembleDebug
sha256sum build/hybrid/classes.dex build/server-$abi/liblibreluoka_server_jni.so \
  naruru/build/outputs/apk/debug/naruru-debug.apk testclient/build/outputs/apk/debug/testclient-debug.apk >"$evidence/artifacts.sha256"
device_state_snapshot_package "$device" "$manager_package"
device_state_snapshot_package "$device" "$client_package"
install_replace_or_reinstall "$device" "$manager_package" naruru/build/outputs/apk/debug/naruru-debug.apk
install_replace_or_reinstall "$device" "$client_package" \
  testclient/build/outputs/apk/debug/testclient-debug.apk
adb -s "$device" push "build/server-$abi/liblibreluoka_server_jni.so" /data/local/tmp/liblibreluoka_server_jni.so >/dev/null
adb -s "$device" push build/hybrid/classes.dex /data/local/tmp/libreluoka_hybrid.dex >/dev/null
adb -s "$device" shell chmod 0444 /data/local/tmp/liblibreluoka_server_jni.so /data/local/tmp/libreluoka_hybrid.dex
client_uid="$(package_uid_for_user "$device" 0 "$client_package")"
[[ -n "$client_uid" ]] || { echo "cannot resolve testclient uid" >&2; exit 1; }
client_digest="$(apk_signing_digest testclient/build/outputs/apk/debug/testclient-debug.apk)"
[[ -n "$client_digest" ]] || { echo "cannot resolve testclient signing digest" >&2; exit 1; }
adb -s "$device" shell "printf '%s\\n' 'v2 allow 0 $client_uid shell $client_package $client_digest' > /data/local/tmp/libreluoka_grants_persist.txt"
adb -s "$device" shell monkey -p "$manager_package" 1 >/dev/null
start_server
wait_for_device_marker "$device" "$server_log" "sendBinder OK to $authority user=0" 30
adb -s "$device" logcat -c
adb -s "$device" shell am force-stop "$client_package"
start_server
adb -s "$device" shell am start -W -n "$client_package/.MainActivity" \
  -e autotest binder-contract >/dev/null
for marker in 'BINDER_CONTRACT PASS' \
  'REMOTE_NEGATIVE internal_target=rejected' \
  'MANAGER_NEGATIVE code103=rejected' \
  'REMOTE_MISSING_HEADER rejected includeCode=false' \
  'REMOTE_MISSING_HEADER rejected includeCode=true' \
  'UNATTACHED_REMOTE rejected=SecurityException'; do
  found=false
  for _ in $(seq 1 30); do
    if adb -s "$device" logcat -d -v brief | rg -F "$marker" >/dev/null; then found=true; break; fi
    sleep 1
  done
  $found || { echo "missing runtime marker: $marker" >&2; exit 1; }
done
adb -s "$device" logcat -d -s LibreLuokaClient:I '*:S' >"$evidence/binder-contract-logcat.txt"
adb -s "$device" logcat -c
adb -s "$device" shell am force-stop "$client_package"
start_server
probe_multiprocess() {
  local phase="$1" log="$evidence/multiprocess-$1.txt"
  adb -s "$device" logcat -c
  adb -s "$device" shell am start -W --activity-single-top -n "$client_package/.MainActivity" \
    -e autotest multiprocess >/dev/null
  for _ in $(seq 1 30); do
    adb -s "$device" logcat -d -s LibreLuokaClient:I LibreLuokaMultiprocessProbe:I '*:S' >"$log"
    if rg -Fq 'MULTIPROCESS_MAIN PASS' "$log" && rg -Fq 'MULTIPROCESS PASS' "$log"; then
      echo "MULTIPROCESS_BINDER PASS phase=$phase"
      return 0
    fi
    sleep 1
  done
  echo "FAIL: multiprocess attach during $phase" >&2
  return 1
}
probe_multiprocess initial
main_pid="$(adb -s "$device" shell pidof "$client_package")"
child_pid="$(adb -s "$device" shell pidof "$client_package:multiprocess")"
[[ -n "$child_pid" && "$child_pid" != "$main_pid" ]]
start_server
probe_multiprocess restart
[[ "$(adb -s "$device" shell pidof "$client_package")" == "$main_pid" ]]
[[ "$(adb -s "$device" shell pidof "$client_package:multiprocess")" == "$child_pid" ]]
gradle_cmd -PtestClientVersionCode=2 :testclient:assembleDebug
adb -s "$device" install -r testclient/build/outputs/apk/debug/testclient-debug.apk
probe_multiprocess upgrade
stop_hybrid_server "$device"
device_state_snapshot_package "$device" "$manager_package.test"
adb -s "$device" install -t naruru/build/outputs/apk/androidTest/debug/naruru-debug-androidTest.apk
adb -s "$device" logcat -c
timeout 120 adb -s "$device" shell am instrument -w \
  "$manager_package.test/io.github.libreluoka.naruru.BackendSwitchProbe" >"$evidence/backend-switch.txt" &
instrument_pid=$!
for _ in $(seq 1 30); do
  adb -s "$device" logcat -d -s BackendSwitchProbe:I '*:S' >"$evidence/backend-switch-ready.txt"
  if grep -Fq "Waiting for server delivery" "$evidence/backend-switch-ready.txt"; then break; fi
  sleep 1
done
grep -Fq "Waiting for server delivery" "$evidence/backend-switch-ready.txt"
start_server 600000
wait "$instrument_pid"
grep -F 'BACKEND_SWITCH PASS' "$evidence/backend-switch.txt"
boundary_failed=0
for mode in legacy modern; do
  adb -s "$device" shell am force-stop "$client_package"
  start_server
  adb -s "$device" logcat -c
  adb -s "$device" shell am start -W -n "$client_package/.MainActivity" \
    -e autotest "attach-boundary-$mode" >/dev/null
  expected=false
  [[ "$mode" != legacy ]] || expected=true
  found=false
  for attempt in $(seq 1 30); do
    adb -s "$device" logcat -d -s LibreLuokaAttachProbe:I '*:S' >"$evidence/attach-$mode-logcat.txt"
    if rg -Fq "ATTACH_BOUNDARY PASS legacy=$expected" "$evidence/attach-$mode-logcat.txt"; then found=true; break; fi
    if rg -Fq "ATTACH_BOUNDARY FAIL legacy=$expected" "$evidence/attach-$mode-logcat.txt"; then break; fi
    sleep 1
  done
  $found || { echo "FAIL: $mode attach boundary probe" >&2; boundary_failed=1; }
  adb -s "$device" shell cat "$server_log" >"$evidence/attach-$mode-server.log"
  if [[ "$mode" == legacy ]]; then
    grep -F "transactRemote: rejected missing caller PID uid=$client_uid oneway=true" \
      "$evidence/attach-$mode-server.log" || boundary_failed=1
  fi
done
adb -s "$device" shell am force-stop "$client_package"
start_server
adb -s "$device" logcat -c
adb -s "$device" shell am start -W -n "$client_package/.MainActivity" -e autotest attach-boundary-death >/dev/null
found=false
for attempt in $(seq 1 30); do
  adb -s "$device" logcat -d -s LibreLuokaAttachProbe:I '*:S' >"$evidence/server-death-logcat.txt"
  if rg -Fq 'ATTACH_SERVER_DEATH_READY' "$evidence/server-death-logcat.txt"; then found=true; break; fi
  sleep 1
done
$found || { echo "FAIL: server death probe did not become ready" >&2; exit 1; }
death_server_pid="$(hybrid_server_pids "$device")"
[[ "$death_server_pid" =~ ^[0-9]+$ ]] || exit 1
printf '%s\n' "$death_server_pid" >"$evidence/death-server-pid.txt"
adb -s "$device" shell kill -KILL "$death_server_pid"
found=false
for attempt in $(seq 1 30); do
  adb -s "$device" logcat -d -s LibreLuokaAttachProbe:I '*:S' >"$evidence/server-death-logcat.txt"
  if rg -Fq 'ATTACH_SERVER_DEATH PASS' "$evidence/server-death-logcat.txt"; then found=true; break; fi
  sleep 1
done
$found || { echo "FAIL: server death behavior" >&2; exit 1; }
[[ "$boundary_failed" == 0 ]] || exit 1
echo "PASS public Binder contract and authorization"
