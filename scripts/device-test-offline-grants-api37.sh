#!/usr/bin/env bash
set -euo pipefail

device="${1:?expected device}"
abi="${2:?expected ABI}"
source scripts/device-test-lib.sh
pkg=moe.shizuku.privileged.api
client=io.github.libreluoka.testclient
pending=files/pending_offline_grants.json
evidence=".local-evidence/offline-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$evidence"
device_test_preflight "$device"
device_adb() { adb -s "$device" "$@"; }
[[ "$(device_adb shell getprop ro.boot.qemu.avd_name | tr -d '\r')" == LibreLuoka_R1_Debug ]]
if device_adb shell test -e /data/local/tmp/libreluoka_server.pid ||
   device_adb shell test -e /data/local/tmp/libreluoka_server.lock; then
  echo "Dedicated startup paths must be empty" >&2
  exit 1
fi
device_state_begin "$device"
cleanup() {
  local status=$? failed=0
  trap - EXIT INT TERM
  if [[ -n "${starter:-}" ]]; then
    device_adb shell "$starter" --stop || failed=1
  fi
  device_state_restore 0 "$failed" defer || failed=1
  device_state_finish_restore "$status" "$failed" || status=1
  exit "$status"
}
trap cleanup EXIT INT TERM
gradle_cmd -Pluoka.abis="$abi" :naruru:assembleDebug :testclient:assembleDebug
device_state_snapshot_package "$device" "$pkg"
device_state_snapshot_package "$device" "$client"
install_replace_or_reinstall "$device" "$pkg" naruru/build/outputs/apk/debug/naruru-debug.apk
install_replace_or_reinstall "$device" "$client" testclient/build/outputs/apk/debug/testclient-debug.apk
base="$(device_adb shell pm path "$pkg" | tr -d '\r' | sed -n '1s/^package://p')"
[[ "$base" == /*/base.apk ]]
starter="$(device_adb shell "ls '${base%/*}'/lib/*/libluoka_starter.so" | tr -d '\r')"
client_uid="$(package_uid_for_user "$device" 0 "$client")"
[[ "$client_uid" =~ ^[0-9]+$ ]]
manager() {
  device_adb shell "CLASSPATH=/data/local/tmp/libreluoka_hybrid.dex app_process /system/bin io.github.libreluoka.server.LibreLuokaManager $pkg.shizuku $*"
}
app_file() { device_adb shell run-as "$pkg" "$@"; }
# Use the real Compose accessibility tree, including the checked state and failure caption.
screen() {
  local name="$1"
  device_adb exec-out uiautomator dump /dev/tty >"$evidence/$name.xml"
  device_adb exec-out screencap -p >"$evidence/$name.png"
}
control() {
  local point
  point="$(python3 - "$evidence/$1.xml" "$2" <<'PY'
import re, sys, xml.etree.ElementTree as ET
root = ET.fromstring(open(sys.argv[1]).read().split('</hierarchy>')[0]+'</hierarchy>')
nodes = list(root.iter('node'))
mode = sys.argv[2]
if mode == 'open':
    node = next(n for n in nodes if n.get('clickable') == 'true'
                and any(m.get('text') == 'Luoka' for m in n.iter()))
else:
    node = next(n for n in nodes if n.get('checkable') == 'true'
                and any(m.get('content-desc') == 'Luoka Test' for m in n.iter()))
    assert node.get('checked') == ('false' if mode == 'denied' else 'true'), node.attrib
    assert node.get('enabled') == 'true' and node.get('clickable') == 'true', node.attrib
    assert not any(n.get('text') in ('Update failed', '更新失败', 'Updating…', '正在更新…')
                   for n in nodes), 'unexpected status caption'
x,y,r,b = map(int, re.findall(r'\d+',node.get('bounds')))
print((x+r)//2, (y+b)//2)
PY
)"
  if [[ "${3:-}" == tap || "${3:-}" == burst ]]; then
    local x y
    read -r x y <<<"$point"
    if [[ "$3" == burst ]]; then
      device_adb shell "for i in 1 2 3 4 5; do input tap $x $y; sleep 0.08; done"
    else
      device_adb shell input tap "$x" "$y"
    fi
    sleep 1
  fi
}
device_adb shell am start -W -n "$pkg/io.github.libreluoka.naruru.NaruruActivity" >/dev/null
device_adb shell "$starter"
manager grant "$client_uid"
for _ in $(seq 1 20); do
  if app_file cat files/cached_apps.json 2>/dev/null | grep -F "$client" >/dev/null; then break; fi
  sleep 1
done
app_file cat files/cached_apps.json | grep -F "$client"
device_adb shell "$starter" --stop
sleep 2
screen home
if ! grep -Fq 'content-desc="Luoka Test"' "$evidence/home.xml"; then
  control home open tap
fi
screen original
app_file mkdir "$pending"
control original allowed tap
screen error
control error allowed
device_adb logcat -d --pid="$(device_adb shell pidof "$pkg" | tr -d '\r')" -s OfflineGrants:E '*:S' |
  grep -F "Failed to persist grant for $client"
app_file rmdir "$pending"
echo "OFFLINE_WRITE_FAILURE PASS"
control error allowed tap
screen queued
control queued denied
app_file cat "$pending" | grep -F Denied
# Preserve the queued file, then make its deletion fail while the manager is
# alive. A subsequent scan must retry cleanup without a new user decision.
app_pid="$(device_adb shell pidof "$pkg" | tr -d '\r')"
[[ "$app_pid" =~ ^[0-9]+$ ]]
app_file mv "$pending" "$pending.saved"
app_file mkdir "$pending"
app_file touch "$pending/busy"
device_adb shell "$starter"
for _ in $(seq 1 20); do
  if device_adb logcat -d --pid="$app_pid" -s OfflineGrants:E '*:S' |
      grep -F 'CachedAppsStore.savePending' >/dev/null; then break; fi
  sleep 1
done
device_adb logcat -d --pid="$app_pid" -s OfflineGrants:E '*:S' |
  grep -F 'CachedAppsStore.savePending'
manager flags "$client_uid" | grep -F '(raw=4)'
app_file rm "$pending/busy"
app_file rmdir "$pending"
app_file mv "$pending.saved" "$pending"
for _ in $(seq 1 20); do
  if ! app_file test -e "$pending"; then break; fi
  sleep 1
done
app_file ls files >/dev/null
if app_file test -e "$pending"; then echo "Pending decision was not confirmed" >&2; exit 1; fi
manager flags "$client_uid" | grep -F '(raw=4)'
[[ "$(device_adb shell pidof "$pkg" | tr -d '\r')" == "$app_pid" ]]
echo "OFFLINE_DELETE_RETRY PASS"
screen synced
control synced denied
echo "OFFLINE_RETRY_SYNC PASS evidence=$evidence"
control synced denied burst
screen enabled
control enabled allowed
manager flags "$client_uid" | grep -F '(raw=2)'
control enabled allowed burst
screen disabled
control disabled denied
manager flags "$client_uid" | grep -F '(raw=4)'
echo "RAPID_GRANT_TOGGLES PASS"
