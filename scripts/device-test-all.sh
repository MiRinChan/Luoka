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
evidence="build/device-evidence/$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$evidence"
git rev-parse HEAD | tee "$evidence/commit.txt"
git status --short >"$evidence/worktree-status.txt"
git diff --binary >"$evidence/worktree.patch"
sha256sum "$evidence/worktree.patch" >"$evidence/worktree-patch.sha256"
printf '%s\n' "$device" >"$evidence/device.txt"
printf '%s\n' "$abi" >"$evidence/abi.txt"
adb -s "$device" shell getprop ro.build.version.sdk | tee "$evidence/sdk.txt"
adb -s "$device" shell getprop ro.build.fingerprint | tee "$evidence/fingerprint.txt"
overall=0
run_gate() {
  local log="$1"
  shift
  printf '%q ' "$@" >>"$evidence/commands.txt"
  printf '\n' >>"$evidence/commands.txt"
  set +e
  "$@" 2>&1 | tee "$evidence/$log"
  local result="${PIPESTATUS[0]}"
  set -e
  printf '%s %s\n' "$log" "$result" >>"$evidence/exit-codes.txt"
  if [[ "$result" -ne 0 ]]; then overall=1; fi
}

run_gate hidden-api.log scripts/check-hidden-api.sh
run_gate java.log scripts/test-java.sh
run_gate host.log scripts/test-host.sh
run_gate platform.log scripts/device-test-platform-api37.sh "$device" "$abi"
run_gate provider-grants.log scripts/device-test-provider-grants-api37.sh "$device" "$abi"
run_gate binder-contract.log scripts/device-test-binder-contract-api37.sh "$device" "$abi"
run_gate remote-process.log scripts/device-test-remote-process-api37.sh "$device" "$abi"
run_gate permission-semantics.log scripts/device-test-permission-semantics-api37.sh "$device" "$abi"
run_gate user-service.log scripts/device-test-user-service-api37.sh "$device" "$abi"

for apk in naruru/build/outputs/apk/debug/naruru-debug.apk \
    testclient/build/outputs/apk/debug/testclient-debug.apk; do
  [[ -f "$apk" ]] && sha256sum "$apk" >>"$evidence/apk-sha256.txt"
done
adb -s "$device" shell dumpsys package moe.shizuku.privileged.api \
  | sed -n 's/^[[:space:]]*versionName=/naruru /p' >"$evidence/app-versions.txt"
adb -s "$device" shell dumpsys package io.github.libreluoka.testclient \
  | sed -n 's/^[[:space:]]*versionName=/testclient /p' >>"$evidence/app-versions.txt"

if [[ "$overall" -ne 0 ]]; then
  echo "API37_AGGREGATE INCOMPLETE evidence=$evidence" >&2
  exit 1
fi
echo "API37_AGGREGATE_EVIDENCE_CAPTURED evidence=$evidence"
