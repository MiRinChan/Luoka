#!/usr/bin/env bash
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
studio_root="$(cd "$script_dir/.." && pwd)"

cmake -S "$studio_root/native" -B "$studio_root/build/native" -G Ninja
cmake --build "$studio_root/build/native"
mkdir -p "$studio_root/bin"
cp "$studio_root/build/native/luoka_studio_runner" "$studio_root/bin/luoka_studio_runner"
chmod +x "$studio_root/bin/luoka_studio_runner"
echo "Built native runner: $studio_root/bin/luoka_studio_runner"
