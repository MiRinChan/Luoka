#!/usr/bin/env bash
set -euo pipefail

scripts/test-java.sh
scripts/test-host.sh
scripts/test-pairing.sh
launcher="build/host-ninja/libreluoka_process_launcher_host"
if [[ -x "$launcher" ]]; then
  scripts/test-process-launcher.sh "$launcher"
else
  echo "INFO: skipping test-process-launcher.sh ($launcher not built)" >&2
fi
./gradlew :naruru:testDebugUnitTest
if [[ -f tools/luoka-script/out/manifest.js ]]; then
  npm --prefix tools/luoka-script test
else
  echo "INFO: skipping luoka-script npm test (tools/luoka-script/out/manifest.js not built)" >&2
fi
echo "all host tests passed"
