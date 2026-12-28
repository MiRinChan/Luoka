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

manager_package="moe.shizuku.privileged.api"
persist_file="/data/local/tmp/libreluoka_grants_persist.txt"
server_log="/data/local/tmp/libreluoka_server.log"
evidence="build/device-evidence/third-party-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$evidence"
tmpdir="$(mktemp -d)"

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

cleanup() {
  local status=$?
  local cleanup_failed=0
  trap - EXIT INT TERM
  stop_hybrid_server "$device" || { status=1; cleanup_failed=1; }
  if [[ -n "${DEVICE_STATE_DIR:-}" ]]; then
    device_state_restore 0 "$cleanup_failed" defer || { status=1; cleanup_failed=1; }
  fi
  rm -rf "$tmpdir"
  device_state_finish_restore "$status" "$cleanup_failed" || status=1
  return "$status"
}
trap 'rm -rf "$tmpdir"' EXIT INT TERM

sdk="$(adb -s "$device" shell getprop ro.build.version.sdk | tr -d '\r')"
printf '%s\n' "$sdk" | tee "$evidence/sdk.txt"
[[ "$sdk" == 37 ]] || fail "API 37 required, device reports API $sdk"
adb -s "$device" shell getprop ro.build.fingerprint | tee "$evidence/fingerprint.txt"
git rev-parse HEAD | tee "$evidence/commit.txt"
existing_server_pids="$(hybrid_server_pids "$device")"
[[ -z "$existing_server_pids" ]] || fail \
  "refusing to replace a running LibreLuoka server: $existing_server_pids"
device_state_begin "$device"
trap cleanup EXIT INT TERM

device_state_snapshot_package "$device" "$manager_package"
gradle_cmd :naruru:assembleDebug
install_replace_or_reinstall "$device" "$manager_package" \
  naruru/build/outputs/apk/debug/naruru-debug.apk

record_app_identity() {
  local pkg="$1"
  local out="$evidence/identity-${pkg//./_}.txt"
  {
    echo "package=$pkg"
    adb -s "$device" shell "cmd package list packages --show-versioncode -U '$pkg'" \
      | tr -d '\r'
    local paths
    paths="$(adb -s "$device" shell "pm path '$pkg'" | tr -d '\r')"
    echo "$paths"
    local first_apk="${paths#package:}"
    first_apk="${first_apk%%$'\n'*}"
    if [[ -n "$first_apk" ]]; then
      adb -s "$device" shell "stat -c '%A %a %U %G %s %n' '$first_apk'" 2>/dev/null \
        | tr -d '\r'
    fi
  } >"$out" 2>&1
}

# Collect all installed third-party apps and record identities.
declare -a app_pkgs=()
declare -A app_uids=()

collect_app() {
  local pkg="$1"
  local uid
  uid="$(package_uid_for_user "$device" 0 "$pkg")"
  if [[ -n "$uid" ]]; then
    app_pkgs+=("$pkg")
    app_uids["$pkg"]="$uid"
    record_app_identity "$pkg"
    adb -s "$device" shell "pm list packages '$pkg'" | tr -d '\r' \
      >"$evidence/pre-${pkg//./_}-installed.txt"
  else
    echo "$(echo "$pkg" | tr '[:lower:]' '[:upper:]') SKIP not-installed"
  fi
}

collect_app in.hridayan.ashell
collect_app eu.darken.sdmse
collect_app com.f0x1d.logfox
collect_app io.github.vvb2060.keyattestation
collect_app com.bintianqi.owndroid
collect_app com.troikoss.pensum
collect_app com.arslan.shizuwall
collect_app dev.pranav.applock
collect_app io.github.samolego.canta
collect_app com.drdisagree.colorblendr
collect_app com.aistra.hail

if [[ ${#app_pkgs[@]} -eq 0 ]]; then
  echo "FAIL: no third-party Shizuku clients installed" >&2
  exit 1
fi

# Write all grants to persist file BEFORE starting the server so they load at startup.
stop_hybrid_server "$device"
adb -s "$device" shell rm -f "$server_log" "$persist_file"
local_grants="$evidence/grants-persist.txt"
: >"$local_grants"
for pkg in "${app_pkgs[@]}"; do
  package_apk="$(adb -s "$device" shell pm path "$pkg" | tr -d '\r' \
    | sed -n 's/^package://p' | head -n1)"
  [[ -n "$package_apk" ]] || fail "cannot resolve APK path for $pkg"
  pulled_apk="$tmpdir/${pkg//./_}.apk"
  adb -s "$device" pull "$package_apk" "$pulled_apk" >/dev/null
  package_digest="$(apk_signing_digest "$pulled_apk")"
  [[ -n "$package_digest" ]] || fail "cannot resolve signing digest for $pkg"
  printf 'v2 allow 0 %s shell %s %s\n' \
    "${app_uids[$pkg]}" "$pkg" "$package_digest" >>"$local_grants"
done
adb -s "$device" push "$local_grants" "$persist_file" >/dev/null
adb -s "$device" push "build/server-$abi/liblibreluoka_server_jni.so" \
  /data/local/tmp/liblibreluoka_server_jni.so >/dev/null
adb -s "$device" push build/hybrid/classes.dex \
  /data/local/tmp/libreluoka_hybrid.dex >/dev/null
adb -s "$device" shell chmod 0444 \
  /data/local/tmp/liblibreluoka_server_jni.so /data/local/tmp/libreluoka_hybrid.dex
adb -s "$device" shell monkey -p "$manager_package" 1 >/dev/null 2>&1 || true
sleep 2
adb -s "$device" shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex app_process /system/bin io.github.libreluoka.server.LibreLuokaHybridServer > '$server_log' 2>&1 &"
for _ in $(seq 1 30); do
  if adb -s "$device" shell cat "$server_log" 2>/dev/null | grep -Fq 'server running;'; then
    break
  fi
  sleep 1
done
if ! adb -s "$device" shell cat "$server_log" 2>/dev/null | grep -Fq 'server running;'; then
  echo "FAIL: server did not start" >&2
  adb -s "$device" shell cat "$server_log" >&2 || true
  exit 1
fi
adb -s "$device" shell cat "$server_log" >"$evidence/server-startup.log"

# Verify all apps attached as granted.
granted_count=0
for pkg in "${app_pkgs[@]}"; do
  if adb -s "$device" shell cat "$server_log" 2>/dev/null \
    | grep -F "package=$pkg" | grep -Fq 'granted=true'; then
    granted_count=$((granted_count + 1))
  fi
done
echo "attach_granted_observed=$granted_count/${#app_pkgs[@]}"

# Launch each app and capture logcat.
launch_and_record() {
  local pkg="$1"
  local label="$2"
  local component output
  component="$(adb -s "$device" shell cmd package resolve-activity --brief "$pkg" \
    2>/dev/null | tr -d '\r' | tail -n1)"
  if [[ -z "$component" || "$component" != */* ]]; then
    echo "${label}_LAUNCH SKIP no-launcher-activity"
    return
  fi
  adb -s "$device" logcat -c
  if ! output="$(adb -s "$device" shell am start -W -n "$component" 2>&1)"; then
    printf '%s\n' "$output" >"$evidence/${label}-launch.txt"
    echo "${label}_LAUNCH FAIL"
    return 1
  fi
  printf '%s\n' "$output" >"$evidence/${label}-launch.txt"
  if [[ "$output" != *"Status: ok"* ]]; then
    echo "${label}_LAUNCH INCONCLUSIVE"
    return
  fi
  sleep 5
  adb -s "$device" logcat -d >"$evidence/${label}-logcat.txt"
  echo "${label}_LAUNCH_ONLY PASS"
}

for pkg in "${app_pkgs[@]}"; do
  label="$(echo "$pkg" | sed 's/\./_/g; s/^//' | tr '[:lower:]' '[:upper:]')"
  # Simpler: use the package name as label.
  label="${pkg//./_}"
  launch_and_record "$pkg" "$label"
done

# Capture final server log.
adb -s "$device" shell cat "$server_log" >"$evidence/server-final.log"
stop_hybrid_server "$device"

echo "THIRD_PARTY_PREFLIGHT_ONLY evidence=$evidence"
echo "No third-party privileged feature is marked PASS by this preflight."
