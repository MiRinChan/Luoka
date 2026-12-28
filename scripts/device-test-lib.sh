#!/usr/bin/env bash
set -euo pipefail

export ANDROID_USER_HOME="${ANDROID_USER_HOME:-$PWD/build/android-user-home}"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$PWD/build/gradle-home}"
mkdir -p "$ANDROID_USER_HOME" "$GRADLE_USER_HOME"

gradle_cmd() {
  if [[ -n "${GRADLE_CMD:-}" ]]; then
    read -r -a command_parts <<<"$GRADLE_CMD"
    "${command_parts[@]}" "$@"
  else
    ./gradlew "$@"
  fi
}

device_state_begin() {
  DEVICE_STATE_SERIAL="$1"
  device_test_preflight "$DEVICE_STATE_SERIAL" "${2:-37}" || return 1
  mkdir -p "$PWD/build/device-state-backups"
  DEVICE_STATE_DIR="$(mktemp -d "$PWD/build/device-state-backups/state.XXXXXXXX")"
  export DEVICE_STATE_SERIAL DEVICE_STATE_DIR
  adb -s "$DEVICE_STATE_SERIAL" shell pm list users >"$DEVICE_STATE_DIR/users.txt" || return 1
  adb -s "$DEVICE_STATE_SERIAL" shell settings get global libreluoka_provider_fault \
    >"$DEVICE_STATE_DIR/provider-fault.txt" || return 1
  for path in /data/local/tmp/libreluoka_hybrid.dex \
      /data/local/tmp/liblibreluoka_server_jni.so \
      /data/local/tmp/libreluoka_process_launcher \
      /data/local/tmp/libreluoka_server.log \
      /data/local/tmp/libreluoka-binder-contract.log \
      /data/local/tmp/libreluoka-user-service.log \
      /data/local/tmp/libreluoka-provider-grants.log \
      /data/local/tmp/libreluoka-platform-api37.log \
      /data/local/tmp/libreluoka-remote-process.log \
      /data/local/tmp/libreluoka-rish.log \
      /data/local/tmp/permission-server.log \
      /data/local/tmp/libreluoka_grants_persist.txt; do
    local name="${path##*/}" presence
    presence="$(adb -s "$DEVICE_STATE_SERIAL" shell \
      "if [ -e '$path' ]; then echo present; else echo absent; fi" | tr -d '\r')" || return 1
    if [[ "$presence" == present ]]; then
      adb -s "$DEVICE_STATE_SERIAL" pull "$path" "$DEVICE_STATE_DIR/$name" >/dev/null || return 1
      adb -s "$DEVICE_STATE_SERIAL" shell stat -c %a "$path" \
        >"$DEVICE_STATE_DIR/$name.meta" || return 1
    elif [[ "$presence" == absent ]]; then
      : >"$DEVICE_STATE_DIR/$name.absent"
    else
      echo "FAIL: cannot snapshot device path: $path" >&2
      return 1
    fi
  done
  trap device_state_restore EXIT INT TERM
}

device_test_preflight() {
  local serial="$1" expected_sdk="${2:-37}" sdk pids packages package
  local -a protected_packages=(moe.shizuku.privileged.api io.github.libreluoka.testclient)
  if [[ $# -gt 2 ]]; then protected_packages+=("${@:3}"); fi
  sdk="$(adb -s "$serial" shell getprop ro.build.version.sdk | tr -d '\r')" || return 1
  [[ "$sdk" == "$expected_sdk" ]] || { echo "FAIL: API $expected_sdk required, got $sdk" >&2; return 1; }
  pids="$(hybrid_server_pids "$serial")" || return 1
  [[ -z "$pids" ]] || {
    echo "FAIL: refusing to replace a running LibreLuoka server: $pids" >&2
    return 1
  }
  packages="$(adb -s "$serial" shell pm list packages -u --user 0 | tr -d '\r')" || return 1
  for package in "${protected_packages[@]}"; do
    if printf '%s\n' "$packages" | rg -Fxq "package:$package"; then
      echo "FAIL: refusing to alter an existing $package installation; use a fresh dedicated device" >&2
      return 1
    fi
  done
}

device_state_restore() {
  local status="${1:-$?}"
  local restore_failed="${2:-0}"
  if [[ "$restore_failed" != 0 ]]; then status=1; fi
  trap - EXIT INT TERM
  for path in /data/local/tmp/libreluoka_hybrid.dex \
      /data/local/tmp/liblibreluoka_server_jni.so \
      /data/local/tmp/libreluoka_process_launcher \
      /data/local/tmp/libreluoka_server.log \
      /data/local/tmp/libreluoka-binder-contract.log \
      /data/local/tmp/libreluoka-user-service.log \
      /data/local/tmp/libreluoka-provider-grants.log \
      /data/local/tmp/libreluoka-platform-api37.log \
      /data/local/tmp/libreluoka-remote-process.log \
      /data/local/tmp/libreluoka-rish.log \
      /data/local/tmp/permission-server.log \
      /data/local/tmp/libreluoka_grants_persist.txt; do
    local name="${path##*/}"
    if [[ -f "$DEVICE_STATE_DIR/$name" ]]; then
      adb -s "$DEVICE_STATE_SERIAL" push "$DEVICE_STATE_DIR/$name" "$path" >/dev/null </dev/null || { status=1; restore_failed=1; }
      local mode
      mode="$(tr -d '\r\n' <"$DEVICE_STATE_DIR/$name.meta")"
      adb -s "$DEVICE_STATE_SERIAL" shell chmod "$mode" "$path" || { status=1; restore_failed=1; }
    elif [[ -f "$DEVICE_STATE_DIR/$name.absent" ]]; then
      adb -s "$DEVICE_STATE_SERIAL" shell rm -f "$path" || { status=1; restore_failed=1; }
    fi
  done
  local fault
  fault="$(tr -d '\r\n' <"$DEVICE_STATE_DIR/provider-fault.txt")"
  if [[ "$fault" == "null" || -z "$fault" ]]; then
    adb -s "$DEVICE_STATE_SERIAL" shell settings delete global libreluoka_provider_fault >/dev/null \
      || { status=1; restore_failed=1; }
  else
    adb -s "$DEVICE_STATE_SERIAL" shell settings put global libreluoka_provider_fault "$fault" \
      || { status=1; restore_failed=1; }
  fi
  if [[ -f "$DEVICE_STATE_DIR/package-snapshots.txt" ]]; then
    while read -r package_name key state; do
      device_state_restore_package "$DEVICE_STATE_SERIAL" \
        "$package_name" "$key" "$state" </dev/null || { status=1; restore_failed=1; echo "FAIL: package restore failed: $package_name" >&2; }
    done <"$DEVICE_STATE_DIR/package-snapshots.txt"
  fi
  if [[ -f "$DEVICE_STATE_DIR/package-users.txt" ]]; then
    while read -r user_id package_name state; do
      local user_uid
      if ! user_uid="$(package_uid_for_user "$DEVICE_STATE_SERIAL" "$user_id" "$package_name" </dev/null)"; then
        status=1; restore_failed=1
        echo "FAIL: package-user query failed: $package_name user=$user_id" >&2
        continue
      fi
      if [[ "$state" == "absent" ]]; then
        if [[ -n "$user_uid" ]]; then
          adb -s "$DEVICE_STATE_SERIAL" shell pm uninstall --user "$user_id" "$package_name" \
            >/dev/null </dev/null || { status=1; restore_failed=1; echo "FAIL: package-user removal failed: $package_name user=$user_id" >&2; }
        fi
      elif [[ -z "$user_uid" ]]; then
        adb -s "$DEVICE_STATE_SERIAL" shell cmd package install-existing \
          --user "$user_id" "$package_name" >/dev/null </dev/null || { status=1; restore_failed=1; echo "FAIL: package-user installation failed: $package_name user=$user_id" >&2; }
      fi
    done <"$DEVICE_STATE_DIR/package-users.txt"
  fi
  if [[ -f "$DEVICE_STATE_DIR/user-states.txt" ]]; then
    while read -r user_id was_running; do
      if [[ "$was_running" == "true" ]]; then
        adb -s "$DEVICE_STATE_SERIAL" shell am start-user -w "$user_id" >/dev/null </dev/null || { status=1; restore_failed=1; echo "FAIL: user start failed: $user_id" >&2; }
      else
        adb -s "$DEVICE_STATE_SERIAL" shell am stop-user -w -f "$user_id" >/dev/null </dev/null || { status=1; restore_failed=1; echo "FAIL: user stop failed: $user_id" >&2; }
      fi
    done <"$DEVICE_STATE_DIR/user-states.txt"
  fi
  if [[ "$restore_failed" == 0 ]]; then
    if [[ "${3:-}" != defer ]]; then rm -rf "$DEVICE_STATE_DIR"; fi
  else
    echo "FAIL: device restoration incomplete; backup retained at $DEVICE_STATE_DIR" >&2
  fi
  return "$status"
}

device_state_finish_restore() {
  local cleanup_failed="${2:-0}"
  if [[ "$cleanup_failed" != 0 ]]; then
    echo "FAIL: device cleanup incomplete; backup retained at $DEVICE_STATE_DIR" >&2
    return 1
  fi
  rm -rf "$DEVICE_STATE_DIR" || return 1
  return 0
}

device_state_restore_package() {
  local serial="$1" package_name="$2" key="$3" state="$4"
  if [[ "$state" == "absent" ]]; then
    local packages
    packages="$(adb -s "$serial" shell pm list packages --user 0 "$package_name" | tr -d '\r')" || return 1
    if printf '%s\n' "$packages" | rg -Fxq "package:$package_name"; then
      adb -s "$serial" uninstall "$package_name" >/dev/null || return 1
      wait_for_package_manager "$serial" || return 1
    fi
    return
  fi
  local apks
  mapfile -t apks < <(find "$DEVICE_STATE_DIR" -maxdepth 1 \
    -type f -name "$key.*.apk" | sort)
  [[ "${#apks[@]}" -gt 0 ]] || return 1
  if ! adb -s "$serial" install-multiple -r "${apks[@]}" >/dev/null; then
    wait_for_package_manager "$serial" || return 1
    adb -s "$serial" install-multiple -r "${apks[@]}" >/dev/null || return 1
  fi
  wait_for_package_manager "$serial"
}

wait_for_package_manager() {
  local serial="$1"
  adb -s "$serial" shell cmd package wait-for-handler --timeout 30000 >/dev/null
}

device_state_snapshot_package() {
  local serial="$1" package_name="$2" key="${2//./_}"
  local paths_file="$DEVICE_STATE_DIR/$key.paths"
  if grep -Fq "$package_name " "$DEVICE_STATE_DIR/package-snapshots.txt" 2>/dev/null; then
    return
  fi
  local packages
  packages="$(adb -s "$serial" shell pm list packages --user 0 "$package_name" | tr -d '\r')" || return 1
  if ! printf '%s\n' "$packages" | rg -Fxq "package:$package_name"; then
    printf '%s %s absent\n' "$package_name" "$key" \
      >>"$DEVICE_STATE_DIR/package-snapshots.txt"
    return
  fi
  adb -s "$serial" shell pm path "$package_name" \
    | sed 's/^package://' | tr -d '\r' >"$paths_file" || return 1
  [[ -s "$paths_file" ]] || return 1
  local path index=0
  while IFS= read -r path; do
    adb -s "$serial" pull "$path" "$DEVICE_STATE_DIR/$key.$index.apk" >/dev/null </dev/null || return 1
    index=$((index + 1))
  done <"$paths_file"
  printf '%s %s present\n' "$package_name" "$key" \
    >>"$DEVICE_STATE_DIR/package-snapshots.txt"
}

device_state_record_user_state() {
  local serial="$1" user_id="$2" running="false" state
  if [[ -f "$DEVICE_STATE_DIR/user-states.txt" ]] \
      && awk -v user="$user_id" '$1 == user { found=1 } END { exit !found }' "$DEVICE_STATE_DIR/user-states.txt"; then
    return
  fi
  state="$(adb -s "$serial" shell am get-started-user-state "$user_id" </dev/null | tr -d '\r')" || return 1
  if [[ "$state" == RUNNING* ]]; then
    running="true"
  elif [[ "$state" != "User is not started: $user_id" && "$state" != SHUTDOWN ]]; then
    echo "FAIL: user $user_id state cannot be restored: $state" >&2
    return 1
  fi
  printf '%s %s\n' "$user_id" "$running" \
    >>"$DEVICE_STATE_DIR/user-states.txt"
}

device_state_record_package_user() {
  local serial="$1" user_id="$2" package_name="$3" state="absent" uid
  local key="${3//./_}"
  if rg -Fxq "$package_name $key absent" "$DEVICE_STATE_DIR/package-snapshots.txt" 2>/dev/null; then
    printf '%s %s absent\n' "$user_id" "$package_name" >>"$DEVICE_STATE_DIR/package-users.txt"
    return
  fi
  uid="$(package_uid_for_user "$serial" "$user_id" "$package_name")" || return 1
  if [[ -n "$uid" ]]; then
    state="present"
  fi
  printf '%s %s %s\n' "$user_id" "$package_name" "$state" \
    >>"$DEVICE_STATE_DIR/package-users.txt"
}

install_replace_or_reinstall() {
  local serial="$1" package_name="$2" apk="$3"
  local output
  if output="$(adb -s "$serial" install -r "$apk" 2>&1)"; then
    printf '%s\n' "$output"
    wait_for_package_manager "$serial"
    return
  fi
  if [[ "$output" == *INSTALL_FAILED_DUPLICATE_PACKAGE* ]]; then
    wait_for_package_manager "$serial"
    if output="$(adb -s "$serial" install -r "$apk" 2>&1)"; then
      printf '%s\n' "$output"
      wait_for_package_manager "$serial"
      return
    fi
  fi
  printf '%s\n' "$output" >&2
  if [[ "$output" == *INSTALL_FAILED_UPDATE_INCOMPATIBLE* ]]; then
    echo "FAIL: $package_name has a different signing key; refusing to uninstall it" >&2
  fi
  return 1
}

wait_for_device_marker() {
  local serial="$1" path="$2" marker="$3" attempts="${4:-30}"
  local attempt
  for attempt in $(seq 1 "$attempts"); do
    if adb -s "$serial" shell cat "$path" 2>/dev/null | tr -d '\r' | grep -F "$marker" >/dev/null; then
      return 0
    fi
    sleep 1
  done
  echo "FAIL: timed out waiting for '$marker' in $path" >&2
  adb -s "$serial" shell cat "$path" 2>/dev/null >&2 || true
  return 1
}

stop_hybrid_server() {
  local serial="$1"
  adb -s "$serial" shell '
for pid in $(pidof app_process 2>/dev/null); do
  cmdline="$(tr "\0" " " < "/proc/$pid/cmdline")" || exit 1
  case "$cmdline" in
    *LibreLuokaHybridServer*) kill "$pid" || exit 1 ;;
  esac
done
' >/dev/null
}

hybrid_server_pids() {
  local serial="$1"
  adb -s "$serial" shell '
for pid in $(pidof app_process 2>/dev/null); do
  cmdline="$(tr "\0" " " < "/proc/$pid/cmdline")" || exit 1
  case "$cmdline" in
    *LibreLuokaHybridServer*) echo "$pid" ;;
  esac
done
' | tr -d '\r'
}

package_uid_for_user() {
  local serial="$1" user_id="$2" package_name="$3"
  adb -s "$serial" shell cmd package list packages -U --user "$user_id" "$package_name" </dev/null \
    | tr -d '\r' | awk -v package="package:$package_name" '$1 == package { sub(/^uid:/, "", $2); print $2 }'
}

apk_signing_digest() {
  local apk="$1" apksigner output digest
  apksigner="$(find "$ANDROID_HOME/build-tools" -type f -name apksigner | sort -V | tail -n1)"
  [[ -n "$apksigner" ]] || return 1
  output="$(bash "$apksigner" verify --print-certs "$apk")" || return 1
  digest="$(printf '%s\n' "$output" \
    | sed -n 's/.*certificate SHA-256 digest: //p' | head -n1)"
  [[ "$digest" =~ ^[0-9a-fA-F]{64}$ ]] || return 1
  printf 'sha256:%s\n' "${digest,,}"
}
