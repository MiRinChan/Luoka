#!/usr/bin/env bash
set -euo pipefail

build_script="scripts/build-hybrid.sh"
rg -Fq 'SERVER_MIN_API=36' "$build_script"
rg -Fq -- '--min-api "$SERVER_MIN_API"' "$build_script"

for gradle_file in naruru/build.gradle testclient/build.gradle; do
  rg -Fq 'minSdk = 36' "$gradle_file"
  ! rg -Fq 'minSdk = 30' "$gradle_file"
done
rg -Fq 'android:minSdkVersion="36"' scripts/fixtures/user-service-split/AndroidManifest.xml
echo "hybrid minimum API source checks passed"
