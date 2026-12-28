#!/usr/bin/env bash
set -euo pipefail

device="${1:?usage: bash scripts/device-test-root-boot-api37.sh DEVICE}"
source scripts/device-test-lib.sh
device_test_preflight "$device"
ad() { timeout 45 adb -s "$device" "$@"; }
package=moe.shizuku.privileged.api
evidence="build/device-evidence/root-boot-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$evidence"
trap 'status=$?; echo "Preflight failed at line $LINENO (exit=$status)" >"$evidence/preflight-failure.txt"; exit "$status"' ERR
[[ "$(ad emu avd name | tr -d '\r' | head -1)" == LibreLuoka_RootBoot ]]
ad wait-for-device
ready=0
deadline=$((SECONDS + 180))
while (( SECONDS < deadline )); do
  if [[ "$(ad shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then ready=1; break; fi
  sleep 1
done
[[ "$ready" == 1 ]]
[[ "$(ad shell getprop ro.build.version.sdk | tr -d '\r')" == 37 ]]
[[ "$(ad shell id -u | tr -d '\r')" == 2000 ]]
device_test_preflight "$device"
ad shell pm list packages "$package" >"$evidence/manager-before.txt"
[[ ! -s "$evidence/manager-before.txt" ]] || {
  echo 'Refusing to replace an existing manager installation' >&2
  false
}
ad shell pm list packages | sort >"$evidence/packages-before.txt"
ad shell getprop >"$evidence/properties.txt"
installed=0
cleanup() {
  local status=$?
  trap - EXIT
  if [[ "$installed" == 1 ]]; then
    ad uninstall "$package" >"$evidence/uninstall.txt" || status=1
  fi
  ad shell pm list packages | sort >"$evidence/packages-after.txt" || status=1
  diff -u "$evidence/packages-before.txt" "$evidence/packages-after.txt" >"$evidence/package-diff.txt" || status=1
  echo "$status" >"$evidence/exit-code.txt"
  echo "Root boot evidence: $evidence (exit=$status)"
  exit "$status"
}
trap cleanup EXIT
ad install naruru/build/outputs/apk/debug/naruru-debug.apk >"$evidence/install.txt"
installed=1
ad shell am start -W -n "$package/.NaruruActivity" >"$evidence/activity.txt"
# This fixture seeds only the new test install's preference. It does not prove UI toggling.
ad shell run-as "$package" mkdir -p /data/user_de/0/"$package"/shared_prefs
printf '%s\n' '<map><boolean name="root_auto_start" value="true" /></map>' |
  ad shell "run-as $package sh -c 'cat > /data/user_de/0/$package/shared_prefs/root-startup.xml'"
ad shell run-as "$package" cat /data/user_de/0/"$package"/shared_prefs/root-startup.xml >"$evidence/seed.xml"
ad shell cat /proc/sys/kernel/random/boot_id >"$evidence/boot-before.txt"
ad reboot
ad wait-for-device
ready=0
deadline=$((SECONDS + 180))
while (( SECONDS < deadline )); do
  if [[ "$(ad shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then ready=1; break; fi
  sleep 1
done
[[ "$ready" == 1 ]]
ad shell cat /proc/sys/kernel/random/boot_id >"$evidence/boot-after.txt"
! cmp -s "$evidence/boot-before.txt" "$evidence/boot-after.txt"
finished=0
deadline=$((SECONDS + 90))
while (( SECONDS < deadline )); do
  ad logcat -d -s LuokaRootStartup:I '*:S' >"$evidence/startup-log.txt"
  if rg -q 'Automatic root startup failed:.*Root permission is unavailable' "$evidence/startup-log.txt"; then finished=1; break; fi
  sleep 1
done
[[ "$finished" == 1 ]]
for _ in $(seq 1 30); do
  ad shell dumpsys activity services "$package" >"$evidence/services.txt"
  if ! rg -q 'ServiceRecord.*RootStartupService' "$evidence/services.txt"; then break; fi
  sleep 1
done
! rg -q 'ServiceRecord.*RootStartupService' "$evidence/services.txt"
ad shell run-as "$package" ls /data/user_de/0/"$package"/files >"$evidence/files-after.txt"
! rg -q '^root-start-' "$evidence/files-after.txt"
ad shell run-as "$package" cat /data/user_de/0/"$package"/shared_prefs/root-startup.xml >"$evidence/result.xml"
rg -q 'Root permission is unavailable' "$evidence/result.xml"
[[ ! -e "$evidence/interrupted.txt" ]] || {
  echo 'FAIL: execution required external recovery; see interrupted.txt' >&2
  false
}
echo 'PASS: actual AVD reboot, root unavailable, persistent failure and cleanup; root success and UI unverified'
