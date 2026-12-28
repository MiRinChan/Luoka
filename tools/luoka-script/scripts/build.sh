#!/usr/bin/env bash
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
studio_root="$(cd "$script_dir/.." && pwd)"
cd "$studio_root"

bash scripts/build-native.sh
npm run compile
npm test
