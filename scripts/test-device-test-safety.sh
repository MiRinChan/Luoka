#!/usr/bin/env bash
set -euo pipefail

third_party="scripts/device-test-third-party-preflight-api37.sh"
platform="scripts/device-test-platform-api37.sh"
provider_grants="scripts/device-test-provider-grants-api37.sh"
user_service="scripts/device-test-user-service-api37.sh"
rish_termux="scripts/device-test-rish-termux-api37.sh"

for pattern in \
  'device_state_begin "$device"' \
  'device_state_restore 0 "$cleanup_failed" defer' \
  'refusing to replace a running LibreLuoka server' \
  '[[ "$sdk" == 37 ]]' \
  'THIRD_PARTY_PREFLIGHT_ONLY' \
  'No third-party privileged feature is marked PASS'; do
  rg -Fq "$pattern" "$third_party" || {
    echo "missing third-party safety pattern: $pattern" >&2
    exit 1
  }
done

for pattern in \
  '[[ "$sdk" == 37 ]]' \
  'device_state_begin "$device"' \
  'device_state_restore 0 "$cleanup_failed" defer' \
  'original_size_override=' \
  'original_density_override=' \
  'original_accelerometer_rotation=' \
  'original_user_rotation=' \
  'refusing to replace a running LibreLuoka server' \
  'PLATFORM_WINDOWING_CAPTURED_REQUIRES_REVIEW' \
  'PLATFORM_WINDOWING_SPLIT_CAPTURED_REQUIRES_REVIEW' \
  'PLATFORM_API37_EVIDENCE_CAPTURED'; do
  rg -Fq "$pattern" "$platform" || {
    echo "missing platform safety pattern: $pattern" >&2
    exit 1
  }
done

for forbidden in \
  'PLATFORM_WINDOWING_BASIC_PASS' \
  'PLATFORM_WINDOWING_SPLIT_PASS' \
  'PLATFORM_API37_EVIDENCE PASS'; do
  if rg -Fq "$forbidden" "$platform"; then
    echo "unsafe platform PASS marker remains: $forbidden" >&2
    exit 1
  fi
done

for pattern in \
  'stop_hybrid_server "$device"' \
  'start_server 600000' \
  '-e autotest session-only'; do
  rg -Fq -- "$pattern" "$provider_grants" || {
    echo "missing provider session-only safety pattern: $pattern" >&2
    exit 1
  }
done

rg -Fq 'debug_keystore="$ANDROID_USER_HOME/debug.keystore"' "$user_service" || {
  echo "user-service fixture does not use the isolated Android debug keystore" >&2
  exit 1
}
if rg -Fq '$HOME/.android/debug.keystore' "$user_service"; then
  echo "user-service fixture still depends on the ambient HOME keystore" >&2
  exit 1
fi

for pattern in \
  'expected_termux_sha256=3550e61f4d9eb49b712fd1bd9519dc37085a4d8eb597c57a340f0a64859b7144' \
  'refusing to alter an existing Termux installation' \
  'device_state_snapshot_package "$device" "$terminal"' \
  'device_state_restore 0 "$cleanup_failed" defer' \
  'shell input text '\''./run-libreluoka-test.sh'\''' \
  'tty=7' \
  '== 37'; do
  rg -Fq "$pattern" "$rish_termux" || {
    echo "missing Termux rish safety pattern: $pattern" >&2
    exit 1
  }
done

if rg -n 'RishExportTestActivity|cache/rish-share|rish-capability\.xml' \
    scripts/device-test-rish-export-api37.sh "$rish_termux"; then
  echo "obsolete rish export flow in API 37 device tests" >&2
  exit 1
fi

# Reject incompatible devices and active servers before snapshots or writes.
preflight_dir="$(mktemp -d)"
trap 'rm -rf "$preflight_dir"' EXIT
export PREFLIGHT_UNEXPECTED="$preflight_dir/unexpected"
adb() {
  case "$*" in
    '-s fixture shell getprop ro.build.version.sdk')
      printf '%s\n' "$PREFLIGHT_SDK" ;;
    *'pidof app_process'*)
      printf '%s\n' "$PREFLIGHT_SERVER" ;;
    *)
      printf '%s\n' "$*" >>"$PREFLIGHT_UNEXPECTED"
      return 99 ;;
  esac
}
export -f adb
for gate in provider-locked permission-semantics binder-contract user-service provider-grants remote-process platform third-party-preflight manager-identity start manager-list rish rish-export rish-termux root-boot state-restore all; do
for scenario in wrong-sdk active-server; do
  export PREFLIGHT_SDK=37 PREFLIGHT_SERVER=1234
  expected='refusing to replace a running LibreLuoka server'
  if [[ "$scenario" == wrong-sdk ]]; then
    export PREFLIGHT_SDK=36 PREFLIGHT_SERVER=''
    expected='API 37 required'
  fi
  gate_script="scripts/device-test-$gate-api37.sh"
  gate_args=(fixture x86_64)
  case "$gate" in
    provider-locked|rish-export|root-boot|state-restore) gate_args=(fixture) ;;
    rish-termux) gate_args=(fixture x86_64 missing-termux.apk) ;;
    all) gate_script=scripts/device-test-all.sh ;;
  esac
  if bash "$gate_script" "${gate_args[@]}" \
      >"$preflight_dir/$scenario.log" 2>&1; then
    echo "FAIL $gate gate accepted $scenario" >&2
    exit 1
  fi
  rg -Fq "$expected" "$preflight_dir/$scenario.log" || {
    cat "$preflight_dir/$scenario.log" >&2
    exit 1
  }
  [[ ! -e "$PREFLIGHT_UNEXPECTED" ]] || {
    echo "FAIL $gate gate accessed device state after failed preflight" >&2
    cat "$PREFLIGHT_UNEXPECTED" >&2
    exit 1
  }
done
done
unset -f adb

# The shared snapshot entry must reject occupied devices before any writes.
(
  source scripts/device-test-lib.sh
  for scenario in wrong-sdk active-server manager client adb-failure; do
    unexpected="$(mktemp)"
    adb() {
      case "$*" in
        *'shell getprop ro.build.version.sdk')
          if [[ "$scenario" == wrong-sdk ]]; then echo 36; else echo 37; fi ;;
        *'pidof app_process'*)
          if [[ "$scenario" == active-server ]]; then echo 1234; fi ;;
        *'shell pm list packages -u --user 0')
          case "$scenario" in
            manager) echo package:moe.shizuku.privileged.api ;;
            client) echo package:io.github.libreluoka.testclient ;;
            adb-failure) return 1 ;;
          esac ;;
        *) printf '%s\n' "$*" >>"$unexpected"; return 99 ;;
      esac
    }
    if device_state_begin fixture; then
      echo "FAIL: snapshot accepted $scenario" >&2
      exit 1
    fi
    [[ ! -s "$unexpected" ]] || {
      echo "FAIL: snapshot touched occupied device state for $scenario" >&2
      cat "$unexpected" >&2
      exit 1
    }
    rm -f "$unexpected"
  done
)

# A failed file query must not become an absent-file snapshot.
(
  source scripts/device-test-lib.sh
  query_root="$(mktemp -d)"
  trap 'rm -rf "$query_root"' EXIT
  cd "$query_root"
  adb() {
    case "$*" in
      *'getprop ro.build.version.sdk') echo 37 ;;
      *'settings get global libreluoka_provider_fault') echo null ;;
      *'if [ -e '*) return 1 ;;
      *) return 0 ;;
    esac
  }
  if device_state_begin fixture; then
    echo "FAIL: file snapshot accepted an adb failure" >&2
    exit 1
  fi
  [[ -d "$DEVICE_STATE_DIR" && ! -f "$DEVICE_STATE_DIR/libreluoka_hybrid.dex.absent" ]]
)

# A failed restore must preserve its backup and still attempt later resources.
(
  source scripts/device-test-lib.sh
  restore_root="$(mktemp -d)"
  trap 'rm -rf "$restore_root"' EXIT
  export DEVICE_STATE_SERIAL=fixture
  # An absent package is a valid snapshot state. Android's `pm path` may
  # return nonzero for it, which must not trip a caller's `set -e`.
  export DEVICE_STATE_DIR="$restore_root/absent-package"
  mkdir -p "$DEVICE_STATE_DIR"
  : >"$DEVICE_STATE_DIR/package-snapshots.txt"
  adb() {
    [[ "$*" == *'shell pm list packages --user 0 io.github.libreluoka.missing'* ]] && return 0
    return 99
  }
  device_state_snapshot_package fixture io.github.libreluoka.missing
  rg -Fxq 'io.github.libreluoka.missing io_github_libreluoka_missing absent' \
    "$DEVICE_STATE_DIR/package-snapshots.txt"
  # A transport error must not become an absent-package snapshot.
  adb() { return 1; }
  if device_state_snapshot_package fixture io.github.libreluoka.offline; then
    echo "FAIL: package snapshot accepted an adb failure" >&2
    exit 1
  fi
  if rg -Fq 'io.github.libreluoka.offline' "$DEVICE_STATE_DIR/package-snapshots.txt"; then
    echo "FAIL: package snapshot recorded an offline device as absent" >&2
    exit 1
  fi
  for failure in push chmod settings none; do
    export DEVICE_STATE_DIR="$restore_root/$failure"
    mkdir -p "$DEVICE_STATE_DIR"
    printf 'original bytes\n' >"$DEVICE_STATE_DIR/libreluoka_hybrid.dex"
    printf '444\n' >"$DEVICE_STATE_DIR/libreluoka_hybrid.dex.meta"
    printf 'null\n' >"$DEVICE_STATE_DIR/provider-fault.txt"
    : >"$restore_root/calls"
    adb() {
      printf '%s\n' "$*" >>"$restore_root/calls"
      case "$failure:$*" in
        push:*push*|chmod:*chmod*|settings:*settings*) return 1 ;;
      esac
      return 0
    }
    result=0
    device_state_restore 0 || result=$?
    if [[ "$failure" == none ]]; then
      [[ "$result" == 0 && ! -e "$DEVICE_STATE_DIR" ]]
    else
      [[ "$result" != 0 && -f "$DEVICE_STATE_DIR/libreluoka_hybrid.dex" ]]
      rg -Fq 'settings delete global libreluoka_provider_fault' "$restore_root/calls"
      failure=none
      device_state_restore 0
      [[ ! -e "$DEVICE_STATE_DIR" ]]
    fi
  done
  # adb may consume stdin; each manifest row must still be restored.
  DEVICE_STATE_DIR="$restore_root/packages"
  mkdir -p "$DEVICE_STATE_DIR"
  printf 'null\n' >"$DEVICE_STATE_DIR/provider-fault.txt"
  printf 'first first present\nsecond second present\n' \
    >"$DEVICE_STATE_DIR/package-snapshots.txt"
  : >"$DEVICE_STATE_DIR/first.0.apk"
  : >"$DEVICE_STATE_DIR/second.0.apk"
  : >"$restore_root/calls"
  adb() {
    printf '%s\n' "$*" >>"$restore_root/calls"
    cat >/dev/null
  }
  device_state_restore 0 </dev/null
  [[ "$(rg -c 'install-multiple' "$restore_root/calls")" == 2 ]]
  # Package operations run in a conditional cleanup call. Do not let a later
  # successful wait hide a failed uninstall or install retry.
  for failure in uninstall install; do
    DEVICE_STATE_DIR="$restore_root/package-$failure"
    mkdir -p "$DEVICE_STATE_DIR"
    printf 'null\n' >"$DEVICE_STATE_DIR/provider-fault.txt"
    state=absent
    if [[ "$failure" == install ]]; then
      state=present
      : >"$DEVICE_STATE_DIR/first.0.apk"
    fi
    printf 'first first %s\n' "$state" >"$DEVICE_STATE_DIR/package-snapshots.txt"
    adb() {
      case "$*" in
        *'shell pm list packages --user 0 first') printf 'package:first\n' ;;
        *'uninstall first'|*'install-multiple'*) return 1 ;;
        *) return 0 ;;
      esac
    }
    result=0
    device_state_restore 0 || result=$?
    [[ "$result" != 0 && -d "$DEVICE_STATE_DIR" ]] || {
      echo "FAIL: package $failure failure lost its backup" >&2
      exit 1
    }
    adb() { return 0; }
    device_state_restore 0
    [[ ! -e "$DEVICE_STATE_DIR" ]]
  done
  # Package filters are substring filters. Select only the exact package.
  adb() { printf 'package:fixture.other uid:12001\npackage:fixture uid:12002\n'; }
  [[ "$(package_uid_for_user fixture 10 fixture)" == 12002 ]]
  DEVICE_STATE_DIR="$restore_root/created-package-user"
  mkdir -p "$DEVICE_STATE_DIR"
  printf 'fixture fixture absent\n' >"$DEVICE_STATE_DIR/package-snapshots.txt"
  device_state_record_package_user fixture 10 fixture
  rg -Fxq '10 fixture absent' "$DEVICE_STATE_DIR/package-users.txt"
  DEVICE_STATE_DIR="$restore_root/user-query-failure"
  mkdir -p "$DEVICE_STATE_DIR"
  printf 'null\n' >"$DEVICE_STATE_DIR/provider-fault.txt"
  adb() { return 1; }
  if device_state_record_package_user fixture 10 fixture; then
    echo "FAIL: package-user snapshot accepted an adb failure" >&2
    exit 1
  fi
  if device_state_record_user_state fixture 10; then
    echo "FAIL: user-state snapshot accepted an adb failure" >&2
    exit 1
  fi
  [[ ! -f "$DEVICE_STATE_DIR/package-users.txt" && ! -f "$DEVICE_STATE_DIR/user-states.txt" ]]
  printf '10 fixture absent\n' >"$DEVICE_STATE_DIR/package-users.txt"
  adb() {
    [[ "$*" != *'cmd package list packages -U'* ]]
  }
  result=0
  device_state_restore 0 || result=$?
  [[ "$result" != 0 && -d "$DEVICE_STATE_DIR" ]]
  adb() { return 0; }
  device_state_restore 0
  DEVICE_STATE_DIR="$restore_root/first-user-state"
  mkdir -p "$DEVICE_STATE_DIR"
  adb() { echo 'User is not started: 10'; }
  device_state_record_user_state fixture 10
  adb() { echo RUNNING_UNLOCKED; }
  device_state_record_user_state fixture 10
  [[ "$(cat "$DEVICE_STATE_DIR/user-states.txt")" == '10 false' ]]
  DEVICE_STATE_DIR="$restore_root/user-manifest-stdin"
  mkdir -p "$DEVICE_STATE_DIR"
  printf '0\n10\n11\n' >"$restore_root/user-ids"
  adb() { echo RUNNING_UNLOCKED; cat >/dev/null; }
  while read -r user; do
    device_state_record_user_state fixture "$user"
  done <"$restore_root/user-ids"
  [[ "$(wc -l <"$DEVICE_STATE_DIR/user-states.txt")" == 3 ]]
  # A private-data or settings restore can fail before the shared restore.
  DEVICE_STATE_DIR="$restore_root/prior-restore-failure"
  mkdir -p "$DEVICE_STATE_DIR"
  printf 'null\n' >"$DEVICE_STATE_DIR/provider-fault.txt"
  printf 'private backup\n' >"$DEVICE_STATE_DIR/private-data-before"
  adb() { return 0; }
  result=0
  device_state_restore 0 1 || result=$?
  [[ "$result" != 0 && -f "$DEVICE_STATE_DIR/private-data-before" ]]
  device_state_restore 0
  [[ ! -e "$DEVICE_STATE_DIR" ]]
  # Keep backups until a caller completes package/user cleanup and checks.
  DEVICE_STATE_DIR="$restore_root/deferred-restore"
  mkdir -p "$DEVICE_STATE_DIR"
  printf 'null\n' >"$DEVICE_STATE_DIR/provider-fault.txt"
  adb() { return 0; }
  device_state_restore 0 0 defer
  [[ -d "$DEVICE_STATE_DIR" ]]
  result=0
  device_state_finish_restore 0 1 || result=$?
  [[ "$result" != 0 && -d "$DEVICE_STATE_DIR" ]]
  result=17
  device_state_finish_restore "$result" 0 || result=1
  [[ "$result" == 17 && ! -e "$DEVICE_STATE_DIR" ]]
  # Preserve the test failure status even when restoration itself succeeds.
  DEVICE_STATE_DIR="$restore_root/test-failed"
  mkdir -p "$DEVICE_STATE_DIR"
  printf 'null\n' >"$DEVICE_STATE_DIR/provider-fault.txt"
  result=0
  device_state_restore 17 || result=$?
  [[ "$result" == 17 && ! -e "$DEVICE_STATE_DIR" ]]
  rm -rf "$restore_root"
)

# Exercise the real selector with synthetic UI dumps and no device access.
(
  source <(sed -n '/^rish_ui_target() {$/,/^}$/p' scripts/device-test-rish-export-api37.sh)
  evidence="$(mktemp -d)"
  trap 'rm -rf -- "$evidence"' EXIT
  manager=moe.shizuku.privileged.api
  device=fixture
  adb() { printf '<hierarchy>%s</hierarchy>' "$fixture"; }
  fixture_node() {
    printf '<node package="%s" text="%s" bounds="[%d,%d][%d,%d]" enabled="%s"/>' \
      "$manager" "$1" "$2" "$3" "$(($2 + 10))" "$(($3 + 10))" "${4:-true}"
  }
  for label in '1 scripts &amp; apps' '总 1 项脚本与应用' '1 items' '1 项' \
      'Scripts &amp; apps' '脚本与应用' Apps 应用; do
    fixture="$(fixture_node "$label" 20 300)$(fixture_node Apps 10 10)"
    [[ "$(rish_ui_target home)" == 'home 25 305' ]]
  done
  row="$(fixture_node io.github.libreluoka.rish 10 50)"
  next="$(fixture_node other.app 10 150)$(fixture_node Open 20 200)"
  for step in home open; do
    for label in Open 打开; do
      details=Details
      if [[ "$label" == 打开 ]]; then details=详情; fi
      button="$(fixture_node "$label" 90 100)"
      info="$(fixture_node "$details" 10 100)"
      for actions in "$button$info" "$info$button"; do
        fixture="$row$actions$next"
        [[ "$(rish_ui_target "$step")" == 'open 95 105' ]]
      done
      fixture="$row$info$(fixture_node "$label" 90 100 false)$next"
      if rish_ui_target "$step"; then
        echo "Selected disabled or unrelated Open button" >&2
        exit 1
      fi
    done
  done
)

echo "device test safety checks passed"
