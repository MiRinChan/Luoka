#!/usr/bin/env bash
set -euo pipefail
trap 'echo "FAIL: line $LINENO: $BASH_COMMAND" >&2' ERR

if [[ $# -ne 3 ]]; then
  echo "usage: $0 DEVICE ABI TERMUX_APK" >&2
  exit 2
fi
device="$1"
abi="$2"
termux_apk="$3"
source scripts/device-test-lib.sh

manager=moe.shizuku.privileged.api
terminal=com.termux
authority="$manager.shizuku"
expected_termux_sha256=3550e61f4d9eb49b712fd1bd9519dc37085a4d8eb597c57a340f0a64859b7144
expected_sdk="${RISH_TERMUX_EXPECTED_SDK:-37}"
device_test_preflight "$device" "$expected_sdk" com.termux
expected_avd="${RISH_TERMUX_EXPECTED_AVD:-LibreLuoka_R1_Debug}"
run_id="$(date +%s)-$$"
server_log="/data/local/tmp/libreluoka-rish-termux-$run_id.log"
window_dump="/data/local/tmp/libreluoka-termux-window-$run_id.xml"
device_stage="/data/local/tmp/libreluoka-termux-rish-$run_id"
result_file="/data/local/tmp/libreluoka-termux-rish-result-$run_id"
evidence="build/device-evidence/rish-termux-$(date -u +%Y%m%dT%H%M%SZ)"
temporary_zip="$(mktemp /tmp/libreluoka-rish-termux.XXXXXXXX.zip)"
unpacked_dir="$(mktemp -d /tmp/libreluoka-rish-termux.XXXXXXXX)"
logcat_since=""
mkdir -p "$evidence"

fail() { echo "FAIL: $*" >&2; exit 1; }

source scripts/device-test-rish-export-api37.sh

cleanup() {
  local status=$?
  local cleanup_failed=0
  trap - EXIT INT TERM
  if [[ -n "$logcat_since" ]]; then
    adb -s "$device" logcat -d -v threadtime -T "$logcat_since" \
      >"$evidence/logcat.txt" 2>/dev/null || true
  fi
  if adb -s "$device" shell test -e "$server_log" 2>/dev/null; then
    adb -s "$device" shell cat "$server_log" \
      >"$evidence/server-log-final.txt" 2>/dev/null || true
  fi
  if adb -s "$device" shell pm path "$terminal" 2>/dev/null | grep -Fq 'package:'; then
    if [[ ! -f "$evidence/termux-screen.png" ]]; then
      adb -s "$device" exec-out screencap -p \
        >"$evidence/termux-screen.png" 2>/dev/null || true
    fi
    adb -s "$device" shell uiautomator dump "$window_dump" \
      >"$evidence/uiautomator-final.txt" 2>&1 || true
    adb -s "$device" pull "$window_dump" "$evidence/window-final.xml" \
      >/dev/null 2>&1 || true
  fi
  dismiss_created_chooser || { status=1; cleanup_failed=1; }
  adb -s "$device" shell am force-stop "$terminal" || { status=1; cleanup_failed=1; }
  adb -s "$device" shell am force-stop "$manager" || { status=1; cleanup_failed=1; }
  stop_hybrid_server "$device" || { status=1; cleanup_failed=1; }
  case "$device_stage" in
    /data/local/tmp/libreluoka-termux-rish-*)
      adb -s "$device" shell rm -rf "$device_stage" || { status=1; cleanup_failed=1; }
      ;;
    *)
      echo "FAIL: refusing to remove unexpected device staging path: $device_stage" >&2
      { status=1; cleanup_failed=1; }
      ;;
  esac
  adb -s "$device" shell rm -f "$result_file" "$server_log" "$window_dump" || { status=1; cleanup_failed=1; }
  cleanup_rish_share || { status=1; cleanup_failed=1; }
  rm -f "$temporary_zip"
  case "$unpacked_dir" in
    /tmp/libreluoka-rish-termux.*) rm -rf "$unpacked_dir" ;;
    *)
      echo "FAIL: refusing to remove unexpected host staging path: $unpacked_dir" >&2
      { status=1; cleanup_failed=1; }
      ;;
  esac
  if ! device_state_restore 0 "$cleanup_failed" defer; then { status=1; cleanup_failed=1; }; fi
  adb -s "$device" shell pm list packages | sort >"$evidence/packages-after.txt" \
    || { status=1; cleanup_failed=1; }
  diff -u "$evidence/packages-before.txt" "$evidence/packages-after.txt" \
    >"$evidence/package-diff.txt" || { status=1; cleanup_failed=1; }
  printf '%s\n' "$status" >"$evidence/exit-code.txt"
  echo "Termux rish evidence: $evidence (exit=$status)"
  device_state_finish_restore "$status" "$cleanup_failed" || status=1
  exit "$status"
}

[[ -f "$termux_apk" ]] || fail "Termux APK not found: $termux_apk"
[[ "$abi" == x86_64 ]] || fail "official Termux fixture is registered for x86_64 only"
[[ "$(adb -s "$device" shell getprop ro.build.version.sdk | tr -d '\r')" \
    == "$expected_sdk" ]] || fail "API $expected_sdk device required"
[[ "$(adb -s "$device" shell getprop ro.boot.qemu.avd_name | tr -d '\r')" \
    == "$expected_avd" ]] || fail "dedicated $expected_avd AVD required"
[[ "$(adb -s "$device" shell getprop ro.product.cpu.abi | tr -d '\r')" == x86_64 ]] \
  || fail "x86_64 device required"
[[ "$(adb -s "$device" shell id -u | tr -d '\r')" == 2000 ]] \
  || fail "shell adbd required"
[[ -z "$(hybrid_server_pids "$device")" ]] || fail "refusing to replace an existing server"
[[ -z "$(manager_chooser_task)" ]] || fail "refusing to replace an existing Naruru share chooser"
if adb -s "$device" shell pm path "$terminal" 2>/dev/null | grep -Fq 'package:'; then
  fail "refusing to alter an existing Termux installation"
fi

actual_termux_sha256="$(sha256sum "$termux_apk" | cut -d ' ' -f1)"
[[ "$actual_termux_sha256" == "$expected_termux_sha256" ]] \
  || fail "Termux APK SHA-256 mismatch"
sha256sum "$termux_apk" >"$evidence/termux-apk-sha256.txt"
termux_signer="$(apk_signing_digest "$termux_apk")"
[[ -n "$termux_signer" ]] || fail "Termux signer digest unavailable"
printf '%s\n' "$termux_signer" >"$evidence/termux-signer.txt"
aapt="$(find "$ANDROID_HOME/build-tools" -type f -name aapt | sort -V | tail -n1)"
[[ -n "$aapt" ]] || fail "aapt unavailable"
"$aapt" dump badging "$termux_apk" >"$evidence/termux-badging.txt"
grep -F "package: name='com.termux' versionCode='1002' versionName='0.118.3'" \
  "$evidence/termux-badging.txt" >/dev/null || fail "unexpected Termux package metadata"

adb -s "$device" shell pm list packages | sort >"$evidence/packages-before.txt"
adb -s "$device" shell getprop ro.build.fingerprint >"$evidence/fingerprint.txt"
adb -s "$device" shell getconf PAGE_SIZE >"$evidence/page-size.txt"
logcat_since="$(adb -s "$device" shell date +%m-%d_%H:%M:%S.000 \
  | tr -d '\r' | tr _ ' ')"
device_state_begin "$device" "$expected_sdk"
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
device_state_snapshot_package "$device" "$manager"
device_state_snapshot_package "$device" "$terminal"

scripts/build-hybrid.sh "$abi" >"$evidence/build-hybrid.txt"
scripts/build-rish.sh all >"$evidence/build-rish.txt"
gradle_cmd :naruru:assembleDebug >"$evidence/build-manager.txt"
install_replace_or_reinstall "$device" "$manager" \
  naruru/build/outputs/apk/debug/naruru-debug.apk >"$evidence/install-manager.txt"

export_rish
verify_rish_export
unzip -t "$temporary_zip" >"$evidence/zip-test.txt"
unzip -l "$temporary_zip" >"$evidence/zip-list.txt"
sha256sum "$temporary_zip" >"$evidence/archive-sha256.txt"
unzip -q "$temporary_zip" -d "$unpacked_dir"

install_replace_or_reinstall "$device" "$terminal" "$termux_apk" \
  >"$evidence/install-termux.txt"
adb -s "$device" shell pm grant "$terminal" android.permission.POST_NOTIFICATIONS \
  >"$evidence/notification-grant.txt" 2>&1 || true
adb -s "$device" shell am start -W -n "$terminal/.app.TermuxActivity" \
  >"$evidence/termux-first-launch.txt"
bootstrap_ready=0
for _ in $(seq 1 60); do
  if adb -s "$device" shell run-as "$terminal" test -x files/usr/bin/bash; then
    bootstrap_ready=1
    break
  fi
  sleep 1
done
[[ "$bootstrap_ready" == 1 ]] || fail "Termux bootstrap did not finish"
if ! adb -s "$device" shell "run-as '$terminal' \
    files/usr/bin/bash -lc 'printf TERMUX_BOOTSTRAP_OK'" \
    >"$evidence/termux-bootstrap.txt" 2>&1; then
  fail "Termux bootstrap cannot execute on this device"
fi
grep -F TERMUX_BOOTSTRAP_OK "$evidence/termux-bootstrap.txt" >/dev/null \
  || fail "Termux bootstrap execution marker missing"

adb -s "$device" shell mkdir -p "$device_stage"
adb -s "$device" push "$unpacked_dir/." "$device_stage/" \
  >"$evidence/push-rish.txt"
adb -s "$device" shell chmod -R a+rX "$device_stage"
adb -s "$device" shell "run-as '$terminal' sh -c \
  'mkdir -p files/home/libreluoka-rish; \
  cp \"$device_stage/rish\" \"$device_stage/rish_shizuku.dex\" files/home/libreluoka-rish/ && \
  chmod 700 files/home/libreluoka-rish/rish && \
  chmod 400 files/home/libreluoka-rish/rish_shizuku.dex'"
wrapper="#!/data/data/com.termux/files/usr/bin/bash
cd \"\$HOME/libreluoka-rish\" || exit 90
./rish -c 'if [ -t 0 ] && [ -t 1 ] && [ -t 2 ]; then /system/bin/toybox stty size && /system/bin/toybox printf TERMUX_RISH_TTY_UID: > $result_file && /system/bin/id -u >> $result_file || exit 92; else exit 91; fi; echo TERMUX_RISH_OK; exit 37'
status=\$?
printf '%s\\n' \"\$status\" > \"\$HOME/libreluoka-rish-exit\"
printf 'TERMUX_RISH_EXIT:%s\\n' \"\$status\"
"
wrapper_encoded="$(printf '%s' "$wrapper" | base64 -w0)"
adb -s "$device" shell "run-as '$terminal' sh -c \
  'printf %s '$wrapper_encoded' | base64 -d > files/home/run-libreluoka-test.sh; \
  chmod 700 files/home/run-libreluoka-test.sh'"

adb -s "$device" push "build/server-$abi/liblibreluoka_server_jni.so" \
  /data/local/tmp/liblibreluoka_server_jni.so >/dev/null
adb -s "$device" push "build/server-$abi/libreluoka_process_launcher" \
  /data/local/tmp/libreluoka_process_launcher >/dev/null
adb -s "$device" push build/hybrid/classes.dex \
  /data/local/tmp/libreluoka_hybrid.dex >/dev/null
adb -s "$device" shell chmod 0444 /data/local/tmp/liblibreluoka_server_jni.so \
  /data/local/tmp/libreluoka_hybrid.dex
adb -s "$device" shell chmod 0555 /data/local/tmp/libreluoka_process_launcher
adb -s "$device" shell rm -f "$server_log" "$result_file"
adb -s "$device" shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex \
  app_process /system/bin io.github.libreluoka.server.LibreLuokaHybridServer --authority='$authority' \
  --redeliver-ms=1000 >'$server_log' 2>&1 &"
wait_for_device_marker "$device" "$server_log" "server running; pid=" 30
wait_for_device_marker "$device" "$server_log" "sendBinder OK to $authority user=0" 30

termux_uid="$(package_uid_for_user "$device" 0 "$terminal")"
[[ "$termux_uid" =~ ^[0-9]+$ ]] || fail "Termux uid unavailable"
printf 'package=%s\nuid=%s\nsigner=%s\n' \
  "$terminal" "$termux_uid" "$termux_signer" >"$evidence/termux-identity.txt"
adb -s "$device" shell am force-stop "$terminal"
adb -s "$device" shell am start -W -n "$terminal/.app.TermuxActivity" \
  >"$evidence/termux-test-launch.txt"
sleep 2
adb -s "$device" shell input text './run-libreluoka-test.sh'
adb -s "$device" shell input keyevent KEYCODE_ENTER

finished=0
permission_tapped=0
for _ in $(seq 1 45); do
  if adb -s "$device" shell run-as "$terminal" test -s \
      files/home/libreluoka-rish-exit; then
    finished=1
    break
  fi
  if [[ "$permission_tapped" == 0 ]] &&
      adb -s "$device" shell dumpsys activity activities |
        grep -F "$manager/" | grep -E '(topResumedActivity|mResumedActivity).*(RequestPermissionActivity|PermissionDialogActivity)' >/dev/null &&
      read -r action x y < <(rish_ui_target allow); then
    adb -s "$device" shell input tap "$x" "$y"
    permission_tapped=1
  fi
  sleep 1
done
[[ "$finished" == 1 ]] || fail "Termux UI command did not finish"
adb -s "$device" exec-out run-as "$terminal" cat \
  files/home/libreluoka-rish-exit >"$evidence/termux-exit.txt"
[[ "$(tr -d '\r\n' <"$evidence/termux-exit.txt")" == 37 ]] \
  || fail "rish exit status was not preserved through Termux"
adb -s "$device" shell cat "$result_file" | tr -d '\r' \
  >"$evidence/termux-result.txt"
grep -Fx TERMUX_RISH_TTY_UID:2000 "$evidence/termux-result.txt" >/dev/null \
  || fail "full PTY or privileged Termux identity marker missing"
sleep 2
adb -s "$device" shell cat "$server_log" >"$evidence/server-log.txt"
grep -E "rish create caller=$termux_uid:[0-9]+ tty=7 " \
  "$evidence/server-log.txt" >/dev/null || fail "Termux did not provide a full PTY"
grep -E "rish cleanup reason=natural caller=$termux_uid:[0-9]+" \
  "$evidence/server-log.txt" >/dev/null || fail "Termux rish child did not exit naturally"
launchers="$( { adb -s "$device" shell pidof libreluoka_process_launcher 2>/dev/null \
  || true; } | tr -d '\r' | wc -w | tr -d ' ')"
[[ "$launchers" == 0 ]] || fail "$launchers rish launcher processes remain"
adb -s "$device" shell uiautomator dump "$window_dump" \
  >"$evidence/uiautomator-command.txt" 2>&1 || true
adb -s "$device" pull "$window_dump" "$evidence/window.xml" >/dev/null 2>&1 || true
adb -s "$device" shell rm -f "$window_dump"
adb -s "$device" exec-out screencap -p >"$evidence/termux-screen.png"

echo "PASS: official unmodified Termux v0.118.3 launched Naruru-exported rish with a full PTY, privileged command, and preserved exit status"
