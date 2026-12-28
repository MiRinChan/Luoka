#!/usr/bin/env bash
set -euo pipefail

script="scripts/wireless-adb-start.sh"
[[ -x "$script" ]] || {
  echo "wireless adb helper must be executable" >&2
  exit 1
}

invalid_output="$(bash "$script" 127.0.0.1 2>&1 || true)"
[[ "$invalid_output" == *"HOST:PORT"* ]] || {
  echo "wireless adb helper did not reject a malformed endpoint" >&2
  exit 1
}

unknown_output="$(bash "$script" 127.0.0.1:5555 --unknown 2>&1 || true)"
[[ "$unknown_output" == *"unknown option"* ]] || {
  echo "wireless adb helper did not reject an unknown option" >&2
  exit 1
}

echo "wireless adb helper checks passed"
