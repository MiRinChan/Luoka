#!/usr/bin/env bash
set -euo pipefail

scripts/test-java.sh
scripts/test-host.sh
scripts/test-pairing.sh
scripts/test-process-launcher.sh build/host-ninja/libreluoka_process_launcher_host
./gradlew :naruru:testDebugUnitTest

# Rebuild both the native runner and TypeScript before exercising the extension.
if [[ ! -x tools/luoka-script/node_modules/.bin/tsc ]]; then
  echo "Luoka Script dependencies missing. Run npm --prefix tools/luoka-script ci first." >&2
  exit 1
fi
npm --prefix tools/luoka-script run build
echo "all host tests passed"
