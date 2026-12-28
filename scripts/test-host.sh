#!/usr/bin/env bash
set -euo pipefail

cmake -S . -B build/host-ninja -G Ninja
cmake --build build/host-ninja
ctest --test-dir build/host-ninja --output-on-failure
