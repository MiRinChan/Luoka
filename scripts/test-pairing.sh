#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
cmake -S tests/pairing -B build/pairing-ninja -G Ninja
cmake --build build/pairing-ninja --target test_pairing_crypto --parallel 4
ctest --test-dir build/pairing-ninja --output-on-failure
