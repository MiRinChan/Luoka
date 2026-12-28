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

evidence="build/device-evidence/platform-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$evidence"
server_log="/data/local/tmp/libreluoka-platform-api37.log"
so="/data/local/tmp/liblibreluoka_server_jni.so"
dex="/data/local/tmp/libreluoka_hybrid.dex"
manager="moe.shizuku.privileged.api"
original_size="$(adb -s "$device" shell wm size | tr -d '\r')"
original_density="$(adb -s "$device" shell wm density | tr -d '\r')"
original_size_override="$(printf '%s\n' "$original_size" \
  | sed -n 's/^Override size: //p')"
original_density_override="$(printf '%s\n' "$original_density" \
  | sed -n 's/^Override density: //p')"
original_accelerometer_rotation="$(adb -s "$device" shell settings get system \
  accelerometer_rotation | tr -d '\r')"
original_user_rotation="$(adb -s "$device" shell settings get system user_rotation \
  | tr -d '\r')"
existing_server_pids="$(hybrid_server_pids "$device")"
[[ -z "$existing_server_pids" ]] || {
  echo "FAIL: refusing to replace a running LibreLuoka server: $existing_server_pids" >&2
  exit 1
}

restore_setting() {
  local namespace="$1" key="$2" value="$3"
  if [[ -z "$value" || "$value" == null ]]; then
    adb -s "$device" shell settings delete "$namespace" "$key" >/dev/null
  else
    adb -s "$device" shell settings put "$namespace" "$key" "$value" >/dev/null
  fi
}

cleanup() {
  local status=$?
  local cleanup_failed=0
  trap - EXIT INT TERM
  stop_hybrid_server "$device" || { status=1; cleanup_failed=1; }
  if [[ -n "$original_size_override" ]]; then
    adb -s "$device" shell wm size "$original_size_override" >/dev/null 2>&1 || { status=1; cleanup_failed=1; }
  else
    adb -s "$device" shell wm size reset >/dev/null 2>&1 || { status=1; cleanup_failed=1; }
  fi
  if [[ -n "$original_density_override" ]]; then
    adb -s "$device" shell wm density "$original_density_override" >/dev/null 2>&1 || { status=1; cleanup_failed=1; }
  else
    adb -s "$device" shell wm density reset >/dev/null 2>&1 || { status=1; cleanup_failed=1; }
  fi
  restore_setting system accelerometer_rotation "$original_accelerometer_rotation" \
    || { status=1; cleanup_failed=1; }
  restore_setting system user_rotation "$original_user_rotation" || { status=1; cleanup_failed=1; }
  printf '%s\n' "$original_size" > "$evidence/original-wm-size.txt"
  printf '%s\n' "$original_density" > "$evidence/original-wm-density.txt"
  if [[ -n "${DEVICE_STATE_DIR:-}" ]]; then
    device_state_restore 0 "$cleanup_failed" defer || { status=1; cleanup_failed=1; }
  fi
  adb -s "$device" shell wm size | tr -d '\r' >"$evidence/restored-wm-size.txt" || { status=1; cleanup_failed=1; }
  adb -s "$device" shell wm density | tr -d '\r' >"$evidence/restored-wm-density.txt" || { status=1; cleanup_failed=1; }
  diff -u "$evidence/original-wm-size.txt" "$evidence/restored-wm-size.txt" >"$evidence/wm-size-diff.txt" || { status=1; cleanup_failed=1; }
  diff -u "$evidence/original-wm-density.txt" "$evidence/restored-wm-density.txt" >"$evidence/wm-density-diff.txt" || { status=1; cleanup_failed=1; }
  local restored_rotation restored_accelerometer
  restored_rotation="$(adb -s "$device" shell settings get system user_rotation | tr -d '\r')" || { status=1; cleanup_failed=1; }
  restored_accelerometer="$(adb -s "$device" shell settings get system accelerometer_rotation | tr -d '\r')" || { status=1; cleanup_failed=1; }
  printf '%s\n' "$original_user_rotation" "$original_accelerometer_rotation" >"$evidence/rotation-before.txt"
  printf '%s\n' "$restored_rotation" "$restored_accelerometer" >"$evidence/rotation-after.txt"
  diff -u "$evidence/rotation-before.txt" "$evidence/rotation-after.txt" >"$evidence/rotation-diff.txt" || { status=1; cleanup_failed=1; }
  device_state_finish_restore "$status" "$cleanup_failed" || { status=1; cleanup_failed=1; }
  if [[ "$cleanup_failed" == 0 ]]; then echo "PLATFORM_STATE_RESTORE_PASS" >"$evidence/restore-result.txt"; fi
  return "$status"
}
sdk="$(adb -s "$device" shell getprop ro.build.version.sdk | tr -d '\r')"
printf 'API %s\n' "$sdk" | tee "$evidence/device.txt"
[[ "$sdk" == 37 ]] || {
  echo "FAIL: API 37 required, device reports API $sdk" >&2
  exit 1
}
device_state_begin "$device"
trap cleanup EXIT INT TERM
device_state_snapshot_package "$device" "$manager"
gradle_cmd :naruru:assembleDebug
install_replace_or_reinstall "$device" "$manager" \
  naruru/build/outputs/apk/debug/naruru-debug.apk
git rev-parse HEAD | tee "$evidence/commit.txt"
scripts/build-hybrid.sh "$abi" >/dev/null
adb -s "$device" push "build/server-$abi/liblibreluoka_server_jni.so" "$so" >/dev/null
adb -s "$device" push build/hybrid/classes.dex "$dex" >/dev/null
adb -s "$device" shell chmod 0444 "$so" "$dex"
adb -s "$device" shell "stat -c '%A %a %U %G %s %n' '$so' '$dex'" \
  | tee "$evidence/dcl-readonly-stat.txt"

start_probe() {
  local label="$1"
  stop_hybrid_server "$device"
  adb -s "$device" shell rm -f "$server_log"
  adb -s "$device" shell "CLASSPATH=$dex app_process /system/bin io.github.libreluoka.server.LibreLuokaHybridServer \
    --authority=io.github.libreluoka.testclient.shizuku --redeliver-ms=600000 \
    >$server_log 2>&1 &"
  for _ in $(seq 1 20); do
    if adb -s "$device" shell cat "$server_log" 2>/dev/null \
      | grep -F 'server running;' >/dev/null; then
      echo "$label" | tee -a "$evidence/dcl-launch.txt"
      adb -s "$device" shell cat "$server_log" >> "$evidence/dcl-launch.txt"
      return 0
    fi
    sleep 1
  done
  echo "$label FAILED" | tee -a "$evidence/dcl-launch.txt"
  adb -s "$device" shell cat "$server_log" >> "$evidence/dcl-launch.txt" || true
  return 1
}

start_probe "readonly launch: PASS"
adb -s "$device" shell chmod 0644 "$so"
adb -s "$device" shell "stat -c '%A %a %U %G %s %n' '$so'" \
  | tee "$evidence/dcl-writable-stat.txt"
if start_probe "writable shell app_process library observation (diagnostic only; not target-SDK application native-loader validation): accepted by this API37 shell image"; then
  echo "PLATFORM_SHELL_APP_PROCESS_WRITABLE_LIBRARY_ACCEPTED" | tee "$evidence/dcl-result.txt"
else
  echo "PLATFORM_SHELL_APP_PROCESS_WRITABLE_LIBRARY_REJECTED" | tee "$evidence/dcl-result.txt"
fi
adb -s "$device" shell chmod 0444 "$so"

adb -s "$device" shell am memory-limiter status \
  | tee "$evidence/memory-limiter-before.txt"
adb -s "$device" shell dumpsys activity exit-info "$manager" \
  | tee "$evidence/memory-exit-info.txt" >/dev/null
adb -s "$device" shell dumpsys meminfo "$manager" \
  | tee "$evidence/memory-meminfo.txt" >/dev/null || true
if adb -s "$device" shell am memory-limiter status | grep -Fq 'disabled'; then
  echo "PLATFORM_MEMORY_LIMITER_DISABLED" | tee "$evidence/memory-result.txt"
else
  echo "PLATFORM_MEMORY_LIMITER_ENABLED_OBSERVED" | tee "$evidence/memory-result.txt"
fi

adb -s "$device" shell wm size reset >/dev/null
adb -s "$device" shell wm density reset >/dev/null
adb -s "$device" shell settings put system accelerometer_rotation 0 >/dev/null
adb -s "$device" shell settings put system user_rotation 0 >/dev/null
adb -s "$device" shell am force-stop "$manager"
adb -s "$device" shell monkey -p "$manager" 1 >/dev/null
sleep 2
adb -s "$device" shell wm size | tee "$evidence/window-portrait.txt"
adb -s "$device" shell screencap -p > "$evidence/window-portrait.png"
adb -s "$device" shell settings put system user_rotation 1
sleep 2
adb -s "$device" shell wm size | tee "$evidence/window-landscape.txt"
adb -s "$device" shell screencap -p > "$evidence/window-landscape.png"
adb -s "$device" shell wm size 1600x1600 >/dev/null
adb -s "$device" shell wm density 260 >/dev/null
sleep 2
adb -s "$device" shell wm size | tee "$evidence/window-sw600.txt"
adb -s "$device" shell screencap -p > "$evidence/window-sw600.png"
adb -s "$device" shell dumpsys activity activities \
  | grep -F "$manager" | head -n 20 > "$evidence/window-activity.txt" || true
echo "PLATFORM_WINDOWING_CAPTURED_REQUIRES_REVIEW" | tee "$evidence/window-result.txt"
if adb -s "$device" shell am start -n "$manager/io.github.libreluoka.naruru.NaruruActivity" \
    --windowingMode 3 >/dev/null 2>"$evidence/window-split-error.txt"; then
  sleep 2
  adb -s "$device" shell dumpsys activity activities \
    | grep -F -C 2 "$manager" > "$evidence/window-split.txt" || true
  adb -s "$device" shell screencap -p > "$evidence/window-split.png"
  echo "PLATFORM_WINDOWING_SPLIT_CAPTURED_REQUIRES_REVIEW" \
    | tee -a "$evidence/window-result.txt"
else
  echo "PLATFORM_WINDOWING_SPLIT_UNAVAILABLE" | tee -a "$evidence/window-result.txt"
fi

echo "PLATFORM_API37_EVIDENCE_CAPTURED evidence=$evidence"
